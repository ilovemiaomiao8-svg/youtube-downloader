package com.ytdl.download;

import com.ytdl.net.HttpHelper;
import com.ytdl.youtube.StreamFormat;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.RandomAccessFile;
import java.net.HttpURLConnection;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

/**
 * High-speed multi-threaded range-chunked media stream downloader with NIO lock-free
 * positional disk writes and persistent chunk-level resume support (断点续传).
 * Uses YouTube's &range=start-end chunking on googlevideo.com URLs to avoid playback-rate throttling,
 * and standard HTTP Range requests on generic HTTP servers.
 */
public final class ChunkedDownloader {

    private static final long SMALL_CHUNK_SIZE = 2L * 1024L * 1024L;     // 2 MB
    private static final long LARGE_CHUNK_SIZE = 4L * 1024L * 1024L;     // 4 MB
    private static final long LARGE_FILE_THRESHOLD = 40L * 1024L * 1024L; // 40 MB
    private static final int IO_BUFFER_SIZE = 128 * 1024;                // 128 KB
    private static final long PROGRESS_THROTTLE_NS = 50_000_000L;        // 50 ms (~20 updates/sec max)
    private static final int MAX_RETRIES = 4;

    private final HttpHelper http;
    private final int threads;
    private final long chunkSizeOverride;

    public ChunkedDownloader(HttpHelper http, int threads) {
        this(http, threads, -1L);
    }

    public ChunkedDownloader(HttpHelper http, int threads, long chunkSizeOverride) {
        this.http = http;
        this.threads = Math.max(1, Math.min(threads, 16));
        this.chunkSizeOverride = chunkSizeOverride;
    }

    /**
     * Downloads the given media stream into outputFile via a temporary .part file.
     * Supports extra stream headers (e.g. Referer/Origin for Bilibili CDN) and backup URL failover.
     */
    public void download(StreamFormat format, File outputFile, String label, ProgressListener listener)
            throws IOException {
        download(format, outputFile, label, listener, DownloadControl.NONE, false);
    }

    /**
     * Downloads the given media stream with optional pause/cancel control and persistent resume support.
     */
    public void download(StreamFormat format,
                         File outputFile,
                         String label,
                         ProgressListener listener,
                         DownloadControl control,
                         boolean resumable) throws IOException {
        downloadUrl(
                format.getUrl(),
                format.getContentLength(),
                format.getClientUserAgent(),
                format.getRequestHeaders(),
                format.getBackupUrls(),
                outputFile,
                label,
                listener,
                control,
                resumable
        );
    }

    /**
     * Downloads an arbitrary media URL (with optional known contentLength) into outputFile.
     */
    public void downloadUrl(String url,
                            long knownContentLength,
                            String userAgent,
                            File outputFile,
                            String label,
                            ProgressListener listener) throws IOException {
        downloadUrl(url, knownContentLength, userAgent, null, null, outputFile, label, listener,
                DownloadControl.NONE, false);
    }

    /**
     * Downloads an arbitrary media URL with optional custom headers and backup fallback URLs.
     */
    public void downloadUrl(String url,
                            long knownContentLength,
                            String userAgent,
                            Map<String, String> extraHeaders,
                            List<String> backupUrls,
                            File outputFile,
                            String label,
                            ProgressListener listener) throws IOException {
        downloadUrl(url, knownContentLength, userAgent, extraHeaders, backupUrls, outputFile, label, listener,
                DownloadControl.NONE, false);
    }

    /**
     * Downloads an arbitrary media URL with custom headers, backup URLs, pause/cancel control,
     * and optional persistent chunk-level resumable checkpointing.
     */
    public void downloadUrl(String url,
                            long knownContentLength,
                            String userAgent,
                            Map<String, String> extraHeaders,
                            List<String> backupUrls,
                            File outputFile,
                            String label,
                            ProgressListener listener,
                            DownloadControl control,
                            boolean resumable) throws IOException {
        DownloadControl ctrl = control != null ? control : DownloadControl.NONE;
        List<String> candidates = new ArrayList<String>();
        if (url != null && !url.trim().isEmpty()) {
            candidates.add(url.trim());
        }
        if (backupUrls != null) {
            for (String backup : backupUrls) {
                if (backup != null && !backup.trim().isEmpty() && !candidates.contains(backup.trim())) {
                    candidates.add(backup.trim());
                }
            }
        }
        if (candidates.isEmpty()) {
            throw new IOException("No stream URL available to download");
        }

        IOException lastError = null;
        for (int i = 0; i < candidates.size(); i++) {
            checkControl(ctrl);
            String candidateUrl = candidates.get(i);
            try {
                downloadSingleCandidate(candidateUrl, knownContentLength, userAgent, extraHeaders,
                        outputFile, label, listener, ctrl, resumable);
                return;
            } catch (DownloadPausedException e) {
                throw e;
            } catch (DownloadCancelledException e) {
                throw e;
            } catch (IOException e) {
                lastError = e;
                if (ctrl.isStopped() || Thread.currentThread().isInterrupted()) {
                    throw e;
                }
            }
        }
        throw lastError;
    }

    /**
     * Removes any leftover partial data and checkpoint metadata for the given output file.
     */
    public static void cleanupResumeFiles(File outputFile) {
        if (outputFile == null) {
            return;
        }
        File partFile = new File(outputFile.getAbsolutePath() + ".part");
        File metaFile = ResumeCheckpoint.metaFileForPart(partFile);
        File metaTmp = new File(metaFile.getAbsolutePath() + ".tmp");
        deleteQuietly(partFile);
        deleteQuietly(metaFile);
        deleteQuietly(metaTmp);
    }

    private void downloadSingleCandidate(String url,
                                         long knownContentLength,
                                         String userAgent,
                                         Map<String, String> extraHeaders,
                                         File outputFile,
                                         String label,
                                         ProgressListener listener,
                                         DownloadControl control,
                                         boolean resumable) throws IOException {
        ProgressListener cb = listener != null ? listener : ProgressListener.NOOP;
        File parent = outputFile.getAbsoluteFile().getParentFile();
        if (parent != null && !parent.exists() && !parent.mkdirs()) {
            throw new IOException("Failed to create output directory: " + parent.getAbsolutePath());
        }

        Map<String, String> baseHeaders = new LinkedHashMap<String, String>();
        if (userAgent != null && !userAgent.isEmpty()) {
            baseHeaders.put("User-Agent", userAgent);
        }
        if (extraHeaders != null) {
            for (Map.Entry<String, String> entry : extraHeaders.entrySet()) {
                if (entry.getKey() != null && entry.getValue() != null) {
                    baseHeaders.put(entry.getKey(), entry.getValue());
                }
            }
        }
        baseHeaders.put("Accept", "*/*");
        baseHeaders.put("Accept-Encoding", "identity");

        long totalLength = knownContentLength;
        if (totalLength <= 0) {
            totalLength = http.probeContentLength(url, baseHeaders);
        }

        File partFile = new File(outputFile.getAbsolutePath() + ".part");
        File metaFile = ResumeCheckpoint.metaFileForPart(partFile);
        boolean success = false;
        boolean keepPartial = false;
        try {
            if (totalLength > 0) {
                downloadChunked(url, totalLength, baseHeaders, partFile, label, cb, control, resumable);
            } else {
                downloadSingleStream(url, baseHeaders, partFile, label, cb, control, resumable);
            }
            Files.move(partFile.toPath(), outputFile.toPath(), StandardCopyOption.REPLACE_EXISTING);
            deleteQuietly(metaFile);
            deleteQuietly(new File(metaFile.getAbsolutePath() + ".tmp"));
            success = true;
        } catch (DownloadPausedException e) {
            keepPartial = true;
            throw e;
        } catch (DownloadCancelledException e) {
            keepPartial = false;
            throw e;
        } catch (IOException e) {
            keepPartial = resumable && !control.isCancelled();
            throw e;
        } finally {
            if (!success && !keepPartial) {
                deleteQuietly(partFile);
                deleteQuietly(metaFile);
                deleteQuietly(new File(metaFile.getAbsolutePath() + ".tmp"));
            }
        }
    }

    private void downloadChunked(final String baseUrl,
                                 final long totalLength,
                                 final Map<String, String> baseHeaders,
                                 final File partFile,
                                 final String label,
                                 final ProgressListener listener,
                                 final DownloadControl control,
                                 final boolean resumable) throws IOException {
        final boolean useQueryRange = isGoogleVideoUrl(baseUrl);
        long defaultChunkSize = chunkSizeOverride > 0
                ? chunkSizeOverride
                : (totalLength >= LARGE_FILE_THRESHOLD ? LARGE_CHUNK_SIZE : SMALL_CHUNK_SIZE);

        final ResumeCheckpoint checkpoint = resumable
                ? ResumeCheckpoint.loadOrCreate(partFile, totalLength, defaultChunkSize)
                : new ResumeCheckpoint(
                        ResumeCheckpoint.metaFileForPart(partFile),
                        totalLength,
                        defaultChunkSize,
                        (int) ((totalLength + defaultChunkSize - 1L) / defaultChunkSize),
                        null);

        // Pre-allocate destination file (only extend/create if not already exact size)
        try (RandomAccessFile raf = new RandomAccessFile(partFile, "rw")) {
            if (raf.length() != totalLength) {
                raf.setLength(totalLength);
            }
            if (resumable) {
                checkpoint.saveQuietly();
            }

            List<Integer> pendingChunks = new ArrayList<Integer>();
            for (int idx = 0; idx < checkpoint.getTotalChunks(); idx++) {
                if (!checkpoint.isChunkCompleted(idx)) {
                    pendingChunks.add(idx);
                }
            }

            long alreadyDownloaded = checkpoint.getCompletedBytes();
            listener.onStart(label, totalLength);
            if (alreadyDownloaded > 0) {
                listener.onProgress(label, alreadyDownloaded, totalLength);
            }

            if (pendingChunks.isEmpty()) {
                listener.onComplete(label, totalLength);
                return;
            }

            final FileChannel channel = raf.getChannel();
            final AtomicLong totalDownloaded = new AtomicLong(alreadyDownloaded);
            final AtomicLong lastProgressNs = new AtomicLong(0L);
            final AtomicBoolean failed = new AtomicBoolean(false);

            int workerCount = Math.min(threads, pendingChunks.size());
            if (workerCount <= 1) {
                for (int chunkIdx : pendingChunks) {
                    checkControl(control);
                    downloadChunkWithRetry(baseUrl, baseHeaders, channel, checkpoint, chunkIdx,
                            useQueryRange, totalDownloaded, lastProgressNs, totalLength,
                            label, listener, failed, control, resumable);
                }
                channel.force(false);
                listener.onComplete(label, totalLength);
                return;
            }

            ExecutorService pool = Executors.newFixedThreadPool(workerCount);
            try {
                List<Future<Void>> futures = new ArrayList<Future<Void>>(pendingChunks.size());
                for (final int chunkIdx : pendingChunks) {
                    futures.add(pool.submit(new Callable<Void>() {
                        @Override
                        public Void call() throws Exception {
                            downloadChunkWithRetry(baseUrl, baseHeaders, channel, checkpoint, chunkIdx,
                                    useQueryRange, totalDownloaded, lastProgressNs, totalLength,
                                    label, listener, failed, control, resumable);
                            return null;
                        }
                    }));
                }

                IOException firstError = null;
                for (Future<Void> f : futures) {
                    try {
                        f.get();
                    } catch (InterruptedException e) {
                        failed.set(true);
                        Thread.currentThread().interrupt();
                        if (firstError == null) {
                            firstError = control.isPaused()
                                    ? new DownloadPausedException()
                                    : (control.isCancelled()
                                            ? new DownloadCancelledException()
                                            : new IOException("Download interrupted", e));
                        }
                    } catch (ExecutionException e) {
                        failed.set(true);
                        Throwable cause = e.getCause();
                        if (firstError == null) {
                            if (cause instanceof IOException) {
                                firstError = (IOException) cause;
                            } else {
                                firstError = new IOException("Chunk download failed: "
                                        + (cause != null ? cause.getMessage() : e.getMessage()), cause);
                            }
                        } else if (cause instanceof DownloadPausedException && !(firstError instanceof DownloadPausedException)) {
                            firstError = (DownloadPausedException) cause;
                        } else if (cause instanceof DownloadCancelledException && !(firstError instanceof DownloadCancelledException)) {
                            firstError = (DownloadCancelledException) cause;
                        }
                    }
                }

                if (control.isCancelled()) {
                    throw new DownloadCancelledException();
                }
                if (control.isPaused()) {
                    throw new DownloadPausedException();
                }
                if (firstError != null) {
                    throw firstError;
                }
                channel.force(false);
                listener.onComplete(label, totalLength);
            } finally {
                pool.shutdownNow();
            }
        }
    }

    private void downloadChunkWithRetry(String baseUrl,
                                        Map<String, String> baseHeaders,
                                        FileChannel channel,
                                        ResumeCheckpoint checkpoint,
                                        int chunkIndex,
                                        boolean useQueryRange,
                                        AtomicLong totalDownloaded,
                                        AtomicLong lastProgressNs,
                                        long totalLength,
                                        String label,
                                        ProgressListener listener,
                                        AtomicBoolean globalFailed,
                                        DownloadControl control,
                                        boolean resumable) throws IOException {
        long start = checkpoint.getChunkStart(chunkIndex);
        long end = checkpoint.getChunkEnd(chunkIndex);
        long expectedLen = end - start + 1L;
        IOException lastEx = null;

        for (int attempt = 1; attempt <= MAX_RETRIES; attempt++) {
            checkControl(control);
            if (globalFailed.get() || Thread.currentThread().isInterrupted()) {
                throw stopException(control);
            }
            long writtenThisAttempt = 0L;
            HttpURLConnection conn = null;
            try {
                Map<String, String> reqHeaders = new LinkedHashMap<String, String>(baseHeaders);
                String targetUrl = baseUrl;
                if (useQueryRange) {
                    targetUrl = appendRangeQuery(baseUrl, start, end);
                } else {
                    reqHeaders.put("Range", "bytes=" + start + "-" + end);
                }

                conn = http.openGet(targetUrl, reqHeaders);
                int status = conn.getResponseCode();
                if (status != 200 && status != 206) {
                    throw new IOException("HTTP " + status + " (range " + start + "-" + end + ")");
                }

                try (InputStream in = conn.getInputStream()) {
                    byte[] buffer = new byte[IO_BUFFER_SIZE];
                    int read;
                    while ((read = in.read(buffer)) != -1) {
                        if (control.isStopped() || globalFailed.get() || Thread.currentThread().isInterrupted()) {
                            throw stopException(control);
                        }
                        long remaining = expectedLen - writtenThisAttempt;
                        if (remaining <= 0) {
                            break;
                        }
                        int toWrite = (int) Math.min(read, remaining);
                        writeFullyAt(channel, buffer, toWrite, start + writtenThisAttempt);
                        writtenThisAttempt += toWrite;
                        long currentTotal = totalDownloaded.addAndGet(toWrite);
                        reportProgressThrottled(listener, label, Math.min(currentTotal, totalLength),
                                totalLength, lastProgressNs, false);
                    }
                }

                if (writtenThisAttempt != expectedLen) {
                    throw new IOException("Incomplete chunk size: expected " + expectedLen
                            + " bytes, got " + writtenThisAttempt + " bytes");
                }
                if (resumable) {
                    checkpoint.markChunkCompleted(chunkIndex);
                }
                reportProgressThrottled(listener, label, Math.min(totalDownloaded.get(), totalLength),
                        totalLength, lastProgressNs, true);
                return; // Chunk completed cleanly!

            } catch (IOException e) {
                // Roll back byte count contributed by this failed/interrupted attempt so progress remains accurate
                if (writtenThisAttempt > 0) {
                    totalDownloaded.addAndGet(-writtenThisAttempt);
                }
                lastEx = e;
                if (control.isPaused()) {
                    throw new DownloadPausedException();
                }
                if (control.isCancelled()) {
                    throw new DownloadCancelledException();
                }
                if (globalFailed.get() || Thread.currentThread().isInterrupted()) {
                    throw e;
                }
                if (attempt < MAX_RETRIES) {
                    long backoffMs = 500L * (1L << (attempt - 1));
                    try {
                        Thread.sleep(backoffMs);
                    } catch (InterruptedException ie) {
                        Thread.currentThread().interrupt();
                        throw stopException(control);
                    }
                }
            } finally {
                if (conn != null) {
                    conn.disconnect();
                }
            }
        }
        throw new IOException("Chunk (" + start + "-" + end + ") failed after " + MAX_RETRIES + " retries: "
                + (lastEx != null ? lastEx.getMessage() : "Unknown error"), lastEx);
    }

    private static void writeFullyAt(FileChannel channel, byte[] data, int length, long position) throws IOException {
        ByteBuffer buf = ByteBuffer.wrap(data, 0, length);
        long pos = position;
        while (buf.hasRemaining()) {
            int written = channel.write(buf, pos);
            if (written <= 0) {
                throw new IOException("Failed to write bytes to output channel at position " + pos);
            }
            pos += written;
        }
    }

    private void downloadSingleStream(String url,
                                      Map<String, String> headers,
                                      File partFile,
                                      String label,
                                      ProgressListener listener,
                                      DownloadControl control,
                                      boolean resumable) throws IOException {
        IOException lastEx = null;
        final AtomicLong lastProgressNs = new AtomicLong(0L);

        for (int attempt = 1; attempt <= MAX_RETRIES; attempt++) {
            checkControl(control);
            HttpURLConnection conn = null;
            try {
                long existingOffset = (resumable && partFile.isFile()) ? partFile.length() : 0L;
                Map<String, String> reqHeaders = new LinkedHashMap<String, String>(headers);
                if (existingOffset > 0) {
                    reqHeaders.put("Range", "bytes=" + existingOffset + "-");
                }

                conn = http.openGet(url, reqHeaders);
                int status = conn.getResponseCode();
                if (status != 200 && status != 206) {
                    throw new IOException("HTTP " + status);
                }

                boolean append = (existingOffset > 0 && status == 206);
                long downloaded = append ? existingOffset : 0L;
                long contentLen = conn.getContentLengthLong();
                long total = (contentLen > 0) ? (append ? existingOffset + contentLen : contentLen) : -1L;

                listener.onStart(label, total);
                if (downloaded > 0) {
                    listener.onProgress(label, downloaded, total);
                }

                try (InputStream in = conn.getInputStream();
                     FileOutputStream fos = new FileOutputStream(partFile, append)) {
                    byte[] buffer = new byte[IO_BUFFER_SIZE];
                    int read;
                    while ((read = in.read(buffer)) != -1) {
                        if (control.isStopped() || Thread.currentThread().isInterrupted()) {
                            fos.flush();
                            throw stopException(control);
                        }
                        fos.write(buffer, 0, read);
                        downloaded += read;
                        reportProgressThrottled(listener, label, downloaded, total, lastProgressNs, false);
                    }
                    fos.flush();
                }
                listener.onComplete(label, total > 0 ? total : downloaded);
                return;
            } catch (DownloadPausedException e) {
                throw e;
            } catch (DownloadCancelledException e) {
                throw e;
            } catch (IOException e) {
                lastEx = e;
                if (control.isPaused()) {
                    throw new DownloadPausedException();
                }
                if (control.isCancelled()) {
                    throw new DownloadCancelledException();
                }
                if (attempt < MAX_RETRIES) {
                    try {
                        Thread.sleep(500L * (1L << (attempt - 1)));
                    } catch (InterruptedException ie) {
                        Thread.currentThread().interrupt();
                        throw stopException(control);
                    }
                }
            } finally {
                if (conn != null) {
                    conn.disconnect();
                }
            }
        }
        throw new IOException("Download failed: " + (lastEx != null ? lastEx.getMessage() : "Unknown error"), lastEx);
    }

    private static void reportProgressThrottled(ProgressListener listener,
                                                String label,
                                                long downloaded,
                                                long total,
                                                AtomicLong lastProgressNs,
                                                boolean force) {
        long now = System.nanoTime();
        long prev = lastProgressNs.get();
        if (force || (now - prev) >= PROGRESS_THROTTLE_NS) {
            if (force || lastProgressNs.compareAndSet(prev, now)) {
                listener.onProgress(label, downloaded, total);
            }
        }
    }

    private static void checkControl(DownloadControl control) throws IOException {
        if (control.isCancelled()) {
            throw new DownloadCancelledException();
        }
        if (control.isPaused()) {
            throw new DownloadPausedException();
        }
    }

    private static IOException stopException(DownloadControl control) {
        if (control.isPaused()) {
            return new DownloadPausedException();
        }
        return new DownloadCancelledException();
    }

    private static void deleteQuietly(File file) {
        if (file != null && file.exists()) {
            file.delete();
        }
    }

    static boolean isGoogleVideoUrl(String url) {
        if (url == null) {
            return false;
        }
        String lower = url.toLowerCase(Locale.ROOT);
        return lower.contains(".googlevideo.com/");
    }

    static String appendRangeQuery(String url, long start, long end) {
        // Strip existing range= parameter if present
        String cleaned = url.replaceAll("([?&])range=[^&]*&?", "$1");
        if (cleaned.endsWith("?") || cleaned.endsWith("&")) {
            cleaned = cleaned.substring(0, cleaned.length() - 1);
        }
        String sep = cleaned.contains("?") ? "&" : "?";
        return cleaned + sep + "range=" + start + "-" + end;
    }
}
