package com.ytdl.download;

import com.ytdl.net.HttpHelper;
import com.ytdl.youtube.StreamFormat;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.RandomAccessFile;
import java.net.HttpURLConnection;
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
 * High-speed multi-threaded range-chunked media stream downloader.
 * Uses YouTube's &range=start-end chunking on googlevideo.com URLs to avoid playback-rate throttling,
 * and standard HTTP Range requests on generic HTTP servers.
 */
public final class ChunkedDownloader {

    private static final long SMALL_CHUNK_SIZE = 2L * 1024L * 1024L;  // 2 MB
    private static final long LARGE_CHUNK_SIZE = 4L * 1024L * 1024L;  // 4 MB
    private static final long LARGE_FILE_THRESHOLD = 40L * 1024L * 1024L; // 40 MB
    private static final int IO_BUFFER_SIZE = 64 * 1024; // 64 KB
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
        downloadUrl(
                format.getUrl(),
                format.getContentLength(),
                format.getClientUserAgent(),
                format.getRequestHeaders(),
                format.getBackupUrls(),
                outputFile,
                label,
                listener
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
        downloadUrl(url, knownContentLength, userAgent, null, null, outputFile, label, listener);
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
            String candidateUrl = candidates.get(i);
            try {
                downloadSingleCandidate(candidateUrl, knownContentLength, userAgent, extraHeaders,
                        outputFile, label, listener);
                return;
            } catch (IOException e) {
                lastError = e;
                if (Thread.currentThread().isInterrupted()) {
                    throw e;
                }
            }
        }
        throw lastError;
    }

    private void downloadSingleCandidate(String url,
                                         long knownContentLength,
                                         String userAgent,
                                         Map<String, String> extraHeaders,
                                         File outputFile,
                                         String label,
                                         ProgressListener listener) throws IOException {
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
        boolean success = false;
        try {
            if (totalLength > 0) {
                downloadChunked(url, totalLength, baseHeaders, partFile, label, cb);
            } else {
                downloadSingleStream(url, baseHeaders, partFile, label, cb);
            }
            Files.move(partFile.toPath(), outputFile.toPath(), StandardCopyOption.REPLACE_EXISTING);
            success = true;
        } finally {
            if (!success && partFile.exists()) {
                // Clean up partial temp file on error/cancellation
                partFile.delete();
            }
        }
    }

    private void downloadChunked(final String baseUrl,
                                 final long totalLength,
                                 final Map<String, String> baseHeaders,
                                 final File partFile,
                                 final String label,
                                 final ProgressListener listener) throws IOException {
        // Pre-allocate destination file
        RandomAccessFile initRaf = new RandomAccessFile(partFile, "rw");
        try {
            initRaf.setLength(totalLength);
        } finally {
            initRaf.close();
        }

        final boolean useQueryRange = isGoogleVideoUrl(baseUrl);
        long chunkSize = chunkSizeOverride > 0
                ? chunkSizeOverride
                : (totalLength >= LARGE_FILE_THRESHOLD ? LARGE_CHUNK_SIZE : SMALL_CHUNK_SIZE);

        List<long[]> chunks = new ArrayList<long[]>();
        for (long start = 0; start < totalLength; start += chunkSize) {
            long end = Math.min(start + chunkSize - 1L, totalLength - 1L);
            chunks.add(new long[]{start, end});
        }

        listener.onStart(label, totalLength);
        final AtomicLong totalDownloaded = new AtomicLong(0L);
        final AtomicBoolean failed = new AtomicBoolean(false);

        int workerCount = Math.min(threads, chunks.size());
        if (workerCount <= 1) {
            for (long[] range : chunks) {
                downloadChunkWithRetry(baseUrl, baseHeaders, partFile, range[0], range[1],
                        useQueryRange, totalDownloaded, totalLength, label, listener, failed);
            }
            listener.onComplete(label, totalLength);
            return;
        }

        ExecutorService pool = Executors.newFixedThreadPool(workerCount);
        try {
            List<Future<Void>> futures = new ArrayList<Future<Void>>(chunks.size());
            for (final long[] range : chunks) {
                futures.add(pool.submit(new Callable<Void>() {
                    @Override
                    public Void call() throws Exception {
                        downloadChunkWithRetry(baseUrl, baseHeaders, partFile, range[0], range[1],
                                useQueryRange, totalDownloaded, totalLength, label, listener, failed);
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
                        firstError = new IOException("Download interrupted", e);
                    }
                } catch (ExecutionException e) {
                    failed.set(true);
                    Throwable cause = e.getCause();
                    if (firstError == null) {
                        if (cause instanceof IOException) {
                            firstError = (IOException) cause;
                        } else {
                            firstError = new IOException("Chunk download failed: " + (cause != null ? cause.getMessage() : e.getMessage()), cause);
                        }
                    }
                }
            }
            if (firstError != null) {
                throw firstError;
            }
            listener.onComplete(label, totalLength);
        } finally {
            pool.shutdownNow();
        }
    }

    private void downloadChunkWithRetry(String baseUrl,
                                        Map<String, String> baseHeaders,
                                        File partFile,
                                        long start,
                                        long end,
                                        boolean useQueryRange,
                                        AtomicLong totalDownloaded,
                                        long totalLength,
                                        String label,
                                        ProgressListener listener,
                                        AtomicBoolean globalFailed) throws IOException {
        long expectedLen = end - start + 1L;
        IOException lastEx = null;

        for (int attempt = 1; attempt <= MAX_RETRIES; attempt++) {
            if (globalFailed.get() || Thread.currentThread().isInterrupted()) {
                throw new IOException("Download cancelled");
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

                InputStream in = conn.getInputStream();
                RandomAccessFile raf = new RandomAccessFile(partFile, "rw");
                try {
                    raf.seek(start);
                    byte[] buffer = new byte[IO_BUFFER_SIZE];
                    int read;
                    while ((read = in.read(buffer)) != -1) {
                        if (globalFailed.get() || Thread.currentThread().isInterrupted()) {
                            throw new IOException("Download cancelled");
                        }
                        long remaining = expectedLen - writtenThisAttempt;
                        if (remaining <= 0) {
                            break;
                        }
                        int toWrite = (int) Math.min(read, remaining);
                        raf.write(buffer, 0, toWrite);
                        writtenThisAttempt += toWrite;
                        long currentTotal = totalDownloaded.addAndGet(toWrite);
                        listener.onProgress(label, Math.min(currentTotal, totalLength), totalLength);
                    }
                } finally {
                    try {
                        raf.close();
                    } catch (IOException ignored) {
                    }
                    try {
                        in.close();
                    } catch (IOException ignored) {
                    }
                }

                if (writtenThisAttempt != expectedLen) {
                    throw new IOException("Incomplete chunk size: expected " + expectedLen + " bytes, got " + writtenThisAttempt + " bytes");
                }
                return; // Chunk completed cleanly!

            } catch (IOException e) {
                // Roll back byte count contributed by this failed attempt so progress remains accurate
                if (writtenThisAttempt > 0) {
                    totalDownloaded.addAndGet(-writtenThisAttempt);
                }
                lastEx = e;
                if (globalFailed.get() || Thread.currentThread().isInterrupted()) {
                    throw e;
                }
                if (attempt < MAX_RETRIES) {
                    long backoffMs = 500L * (1L << (attempt - 1));
                    try {
                        Thread.sleep(backoffMs);
                    } catch (InterruptedException ie) {
                        Thread.currentThread().interrupt();
                        throw new IOException("Download interrupted", ie);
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

    private void downloadSingleStream(String url,
                                      Map<String, String> headers,
                                      File partFile,
                                      String label,
                                      ProgressListener listener) throws IOException {
        IOException lastEx = null;
        for (int attempt = 1; attempt <= MAX_RETRIES; attempt++) {
            HttpURLConnection conn = null;
            try {
                conn = http.openGet(url, headers);
                int status = conn.getResponseCode();
                if (status != 200 && status != 206) {
                    throw new IOException("HTTP " + status);
                }
                long total = conn.getContentLengthLong();
                listener.onStart(label, total);

                long downloaded = 0L;
                InputStream in = conn.getInputStream();
                FileOutputStream fos = new FileOutputStream(partFile);
                try {
                    byte[] buffer = new byte[IO_BUFFER_SIZE];
                    int read;
                    while ((read = in.read(buffer)) != -1) {
                        if (Thread.currentThread().isInterrupted()) {
                            throw new IOException("Download cancelled");
                        }
                        fos.write(buffer, 0, read);
                        downloaded += read;
                        listener.onProgress(label, downloaded, total);
                    }
                    fos.flush();
                } finally {
                    try {
                        fos.close();
                    } catch (IOException ignored) {
                    }
                    try {
                        in.close();
                    } catch (IOException ignored) {
                    }
                }
                listener.onComplete(label, total > 0 ? total : downloaded);
                return;
            } catch (IOException e) {
                lastEx = e;
                if (attempt < MAX_RETRIES) {
                    try {
                        Thread.sleep(500L * (1L << (attempt - 1)));
                    } catch (InterruptedException ie) {
                        Thread.currentThread().interrupt();
                        throw new IOException("Download interrupted", ie);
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
