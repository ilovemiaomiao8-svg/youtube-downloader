package com.ytdl.download;

import com.ytdl.net.DirectFileMetadata;
import com.ytdl.net.DirectFileProbe;
import com.ytdl.net.HttpHelper;
import com.ytdl.net.HttpStatusException;
import com.ytdl.youtube.StreamFormat;

import java.io.EOFException;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.RandomAccessFile;
import java.net.HttpURLConnection;
import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.FileStore;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.ReentrantLock;

/**
 * High-speed multi-threaded range-chunked downloader with NIO lock-free positional disk writes,
 * crash-safe persistent resume checkpoints, Piece-Span dynamic work stealing, strict RFC 9110
 * {@code If-Range} validation, coordinated {@code 429 Retry-After} backoff, stall watchdog,
 * token-bucket rate limiting, and optional integrity verification.
 *
 * <p>Legacy {@link #download} / {@link #downloadUrl} methods preserve YouTube {@code &range=}
 * and Bilibili media stream behavior, while {@link #downloadDirect} implements the hardened
 * generic HTTP/HTTPS file download engine.</p>
 */
public final class ChunkedDownloader {

    private static final long SMALL_CHUNK_SIZE = 2L * 1024L * 1024L;     // 2 MB (legacy)
    private static final long LARGE_CHUNK_SIZE = 4L * 1024L * 1024L;     // 4 MB (legacy)
    private static final long LARGE_FILE_THRESHOLD = 40L * 1024L * 1024L; // 40 MB (legacy)

    // Direct download adaptive thresholds (per architecture spec)
    private static final long SINGLE_STREAM_THRESHOLD = 2L * 1024L * 1024L; // < 2 MB -> 1 thread
    private static final long SPARSE_FILE_THRESHOLD = 64L * 1024L * 1024L;  // >= 64 MB -> SPARSE
    private static final long SINGLE_STREAM_SYNC_INTERVAL = 4L * 1024L * 1024L; // 4 MB fsync
    private static final long UNKNOWN_LEN_DISK_CHECK_INTERVAL = 32L * 1024L * 1024L; // 32 MB

    private static final int IO_BUFFER_SIZE = 128 * 1024;                // 128 KB heap buffer
    private static final long PROGRESS_THROTTLE_NS = 50_000_000L;        // 50 ms (~20 updates/sec max)
    private static final int LEGACY_MAX_RETRIES = 4;
    private static final int DIRECT_MAX_RETRIES = 5;
    private static final long MAX_BACKOFF_MS = 16_000L;
    private static final long SLEEP_SLICE_MS = 50L;
    private static final long POOL_SHUTDOWN_WAIT_SEC = 3L;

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

    public int getThreads() {
        return threads;
    }

    public long getChunkSizeOverride() {
        return chunkSizeOverride;
    }

    // =========================================================================
    // Direct HTTP/HTTPS Generic File Download Engine
    // =========================================================================

    /**
     * Downloads a generic HTTP/HTTPS direct file using strict Range / If-Range safety,
     * Piece-Span dynamic work stealing, coordinated 429/5xx backoff, stall watchdog,
     * disk space pre-checks, rate limiting, and optional checksum verification.
     *
     * @return the effective {@link DirectFileMetadata} used for the completed download
     */
    public DirectFileMetadata downloadDirect(DirectDownloadRequest request,
                                             ProgressListener listener,
                                             DownloadControl control) throws IOException {
        if (request == null) {
            throw new IllegalArgumentException("DirectDownloadRequest cannot be null");
        }
        File outputFile = request.getOutputFile();
        if (outputFile == null) {
            throw new IllegalArgumentException("DirectDownloadRequest.outputFile cannot be null");
        }

        DownloadControl ctrl = control != null ? control : DownloadControl.NONE;
        ProgressListener cb = listener != null ? listener : ProgressListener.NOOP;
        String label = request.getLabel();

        // Validate explicit user checksum upfront before hitting network
        ChecksumVerifier.ChecksumSpec explicitChecksum = ChecksumVerifier.parseSpec(request.getExpectedChecksum());

        File parent = outputFile.getAbsoluteFile().getParentFile();
        if (parent != null && !parent.exists() && !parent.mkdirs()) {
            throw new IOException("Failed to create output directory: " + parent.getAbsolutePath());
        }

        Map<String, String> baseHeaders = buildDirectHeaders(request.getHeaders());
        DirectFileProbe probe = new DirectFileProbe(http);
        DirectFileMetadata metadata = request.getMetadata();
        if (metadata == null) {
            checkControl(ctrl);
            metadata = probe.probe(request.getUrl(), baseHeaders, request.getCookieFile());
        }

        TokenBucketRateLimiter.Composite rateLimiter =
                new TokenBucketRateLimiter.Composite(request.getGlobalRateLimiter(), request.getTaskRateLimiter());

        File partFile = new File(outputFile.getAbsolutePath() + ".part");
        File metaFile = ResumeCheckpoint.metaFileForPart(partFile);
        boolean forceSingleStream = false;
        int resetsRemaining = 1; // At most 1 automatic reset on remote file change or 416

        while (true) {
            checkControl(ctrl);
            ChecksumVerifier.ChecksumSpec effectiveChecksum = resolveEffectiveChecksum(explicitChecksum, metadata);

            // 0-byte empty file short-circuit: never send Range: bytes=0--1
            if (metadata.isEmptyFile()) {
                handleEmptyFileDownload(outputFile, partFile, metaFile, label, effectiveChecksum, cb, ctrl);
                return metadata;
            }

            // Prepare effective request URL & origin-safe headers
            String effectiveUrl = (metadata.getFinalUrl() != null && !metadata.getFinalUrl().isEmpty())
                    ? metadata.getFinalUrl()
                    : request.getUrl();
            Map<String, String> effectiveHeaders = sanitizeHeadersForTarget(request.getUrl(), effectiveUrl, baseHeaders);

            long totalLength = metadata.getContentLength();
            boolean hasExistingMultiChunkCheckpoint = false;
            if (request.isResumable() && partFile.isFile() && metaFile.isFile()) {
                ResumeCheckpoint probeCp = ResumeCheckpoint.loadExisting(partFile);
                if (probeCp != null && probeCp.getTotalChunks() > 1) {
                    hasExistingMultiChunkCheckpoint = true;
                }
            }
            boolean useChunked = !forceSingleStream
                    && metadata.isKnownLength()
                    && totalLength > 0L
                    && metadata.isSupportsRange()
                    && (shouldUseMultiChunk(totalLength) || hasExistingMultiChunkCheckpoint);

            // Pre-download disk space check
            long existingPartSize = (request.isResumable() && partFile.isFile()) ? partFile.length() : 0L;
            long neededBytes = totalLength > 0L ? Math.max(0L, totalLength - existingPartSize) : 0L;
            ensureSufficientDiskSpace(parent != null ? parent.toPath() : outputFile.toPath().toAbsolutePath().getParent(),
                    neededBytes, request.getDiskReserveBytes());

            boolean success = false;
            boolean keepPartial = false;
            try {
                if (useChunked) {
                    downloadDirectChunked(
                            effectiveUrl,
                            effectiveHeaders,
                            request.getCookieFile(),
                            metadata,
                            partFile,
                            label,
                            cb,
                            ctrl,
                            request.isResumable(),
                            request.isStrictRangeCheck(),
                            request.isDynamicWorkStealing(),
                            effectiveChecksum,
                            rateLimiter,
                            request.getStallTimeoutMs(),
                            request.getMinStallBytesPerSec()
                    );
                    // Verify checksum sequentially after FileChannel is cleanly closed
                    if (effectiveChecksum != null) {
                        cb.onStage(label, "VERIFYING");
                        ChecksumVerifier.verifyFile(partFile.toPath(), effectiveChecksum, ctrl);
                    }
                    ResumeCheckpoint.moveWithWindowsRetry(partFile.toPath(), outputFile.toPath());
                    deleteWithRetry(metaFile);
                    deleteWithRetry(new File(metaFile.getAbsolutePath() + ".tmp"));
                    cb.onComplete(label, totalLength);
                    success = true;
                    return metadata;
                } else {
                    long downloadedBytes = downloadDirectSingleStream(
                            effectiveUrl,
                            effectiveHeaders,
                            request.getCookieFile(),
                            metadata,
                            partFile,
                            metaFile,
                            label,
                            cb,
                            ctrl,
                            request.isResumable(),
                            effectiveChecksum,
                            rateLimiter,
                            request.getStallTimeoutMs(),
                            request.getMinStallBytesPerSec(),
                            request.getDiskReserveBytes(),
                            parent != null ? parent.toPath() : outputFile.toPath().toAbsolutePath().getParent()
                    );
                    ResumeCheckpoint.moveWithWindowsRetry(partFile.toPath(), outputFile.toPath());
                    deleteWithRetry(metaFile);
                    deleteWithRetry(new File(metaFile.getAbsolutePath() + ".tmp"));
                    cb.onComplete(label, totalLength > 0L ? totalLength : downloadedBytes);
                    success = true;
                    return metadata;
                }
            } catch (RemoteFileChangedException changed) {
                // FileChannel & worker pool are already closed before we reach here
                cleanupResumeFiles(outputFile);
                if (resetsRemaining <= 0) {
                    throw new IOException("Remote file changed repeatedly during download: " + changed.getMessage(), changed);
                }
                resetsRemaining--;
                cb.onStage(label, "REMOTE_CHANGED");
                metadata = probe.probe(request.getUrl(), baseHeaders, request.getCookieFile());
                keepPartial = false;
                continue;
            } catch (RangeResetRequiredException reset) {
                cleanupResumeFiles(outputFile);
                if (resetsRemaining <= 0) {
                    throw new IOException("Range request remained unsatisfiable after reset: " + reset.getMessage(), reset);
                }
                resetsRemaining--;
                metadata = probe.probe(request.getUrl(), baseHeaders, request.getCookieFile());
                keepPartial = false;
                continue;
            } catch (RangeNotSupportedException fallback) {
                cleanupResumeFiles(outputFile);
                if (forceSingleStream) {
                    throw new IOException("Server does not support Range requests: " + fallback.getMessage(), fallback);
                }
                cb.onStage(label, "FALLBACK_SINGLE_STREAM");
                forceSingleStream = true;
                keepPartial = false;
                continue;
            } catch (DownloadPausedException e) {
                keepPartial = true;
                throw e;
            } catch (DownloadAuthExpiredException e) {
                // Always preserve .part and .part.meta on 401/403 so user can refresh URL and resume
                keepPartial = !ctrl.isCancelled();
                throw e;
            } catch (InsufficientDiskSpaceException e) {
                keepPartial = !ctrl.isCancelled();
                throw e;
            } catch (ChecksumMismatchException e) {
                // Intentionally keep .part on disk for inspection / user decision
                keepPartial = !ctrl.isCancelled();
                throw e;
            } catch (DownloadCancelledException e) {
                keepPartial = false;
                throw e;
            } catch (IOException e) {
                keepPartial = request.isResumable() && !ctrl.isCancelled();
                throw e;
            } finally {
                if (!success && !keepPartial) {
                    cleanupResumeFiles(outputFile);
                }
            }
        }
    }

    private void handleEmptyFileDownload(File outputFile,
                                         File partFile,
                                         File metaFile,
                                         String label,
                                         ChecksumVerifier.ChecksumSpec checksumSpec,
                                         ProgressListener listener,
                                         DownloadControl control) throws IOException {
        checkControl(control);
        listener.onStart(label, 0L);
        boolean success = false;
        boolean keepPartial = false;
        try {
            Files.write(partFile.toPath(), new byte[0]);
            if (checksumSpec != null) {
                listener.onStage(label, "VERIFYING");
                ChecksumVerifier.verifyFile(partFile.toPath(), checksumSpec, control);
            }
            ResumeCheckpoint.moveWithWindowsRetry(partFile.toPath(), outputFile.toPath());
            deleteWithRetry(metaFile);
            deleteWithRetry(new File(metaFile.getAbsolutePath() + ".tmp"));
            listener.onComplete(label, 0L);
            success = true;
        } catch (ChecksumMismatchException e) {
            keepPartial = !control.isCancelled();
            throw e;
        } finally {
            if (!success && !keepPartial) {
                cleanupResumeFiles(outputFile);
            }
        }
    }

    private void downloadDirectChunked(final String targetUrl,
                                       final Map<String, String> baseHeaders,
                                       final Path cookieFile,
                                       final DirectFileMetadata metadata,
                                       final File partFile,
                                       final String label,
                                       final ProgressListener listener,
                                       final DownloadControl control,
                                       final boolean resumable,
                                       final boolean strictRangeCheck,
                                       final boolean dynamicWorkStealing,
                                       final ChecksumVerifier.ChecksumSpec checksumSpec,
                                       final TokenBucketRateLimiter.Composite rateLimiter,
                                       final long stallTimeoutMs,
                                       final long minStallBytesPerSec) throws IOException {
        final long totalLength = metadata.getContentLength();
        final long defaultChunkSize = selectAdaptiveChunkSize(totalLength);
        final String checksumStr = checksumSpec != null ? checksumSpec.toNormalizedString() : null;
        final String ifRangeValidator = metadata.getStrongIfRangeValidator();

        // Stage A: pre-resume compatibility check
        boolean freshCreate = true;
        ResumeCheckpoint checkpoint;
        if (resumable) {
            ResumeCheckpoint existing = ResumeCheckpoint.loadExisting(partFile);
            if (existing != null) {
                if (partFile.isFile() && partFile.length() == totalLength && existing.isCompatibleWith(metadata)) {
                    existing.applyMetadataUpdates(metadata, checksumStr);
                    checkpoint = existing;
                    freshCreate = false;
                } else {
                    // Remote file changed or partial file size mismatch -> discard and start fresh
                    listener.onStage(label, "REMOTE_CHANGED");
                    deleteWithRetry(partFile);
                    existing.deleteQuietly();
                    checkpoint = ResumeCheckpoint.createFreshForDirect(partFile, metadata, defaultChunkSize, checksumStr);
                }
            } else {
                if (partFile.exists()) {
                    deleteWithRetry(partFile);
                }
                checkpoint = ResumeCheckpoint.createFreshForDirect(partFile, metadata, defaultChunkSize, checksumStr);
            }
        } else {
            if (partFile.exists()) {
                deleteWithRetry(partFile);
            }
            checkpoint = ResumeCheckpoint.createFreshForDirect(partFile, metadata, defaultChunkSize, checksumStr);
        }

        final List<int[]> pendingRuns = buildUncompletedRuns(checkpoint);
        final int pendingPieceCount = countPieces(pendingRuns);
        final long alreadyDownloaded = checkpoint.getCompletedBytes();

        // Open FileChannel (with SPARSE for >=64MB fresh files on NTFS/ext4)
        try (FileChannel channel = openPartFileChannel(partFile, totalLength, freshCreate)) {
            if (resumable) {
                checkpoint.saveQuietly();
            }

            listener.onStart(label, totalLength);
            if (alreadyDownloaded > 0L) {
                listener.onProgress(label, alreadyDownloaded, totalLength);
            }

            if (pendingPieceCount == 0) {
                channel.force(false);
                return;
            }

            final int effectiveThreads = selectAdaptiveThreadCount(totalLength, checkpoint.getChunkSize(), pendingPieceCount);
            final AtomicLong totalDownloaded = new AtomicLong(alreadyDownloaded);
            final AtomicLong lastProgressNs = new AtomicLong(0L);
            final AtomicBoolean globalFailed = new AtomicBoolean(false);
            final RateLimitCoordinator coordinator = new RateLimitCoordinator(effectiveThreads);
            final HttpHelper dataHttp = effectiveDataHttp(stallTimeoutMs);

            ExecutorService pool = Executors.newFixedThreadPool(effectiveThreads, new ThreadFactory() {
                private final AtomicInteger seq = new AtomicInteger(1);

                @Override
                public Thread newThread(Runnable r) {
                    Thread t = new Thread(r, "ytdl-direct-worker-" + seq.getAndIncrement());
                    t.setDaemon(true);
                    return t;
                }
            });

            StallWatchdog.Session watchdog = StallWatchdog.startSession(stallTimeoutMs, minStallBytesPerSec);
            try {
                List<Future<Void>> futures = new ArrayList<Future<Void>>(effectiveThreads);
                if (dynamicWorkStealing) {
                    final SpanScheduler scheduler = new SpanScheduler(pendingRuns, effectiveThreads);
                    for (int i = 0; i < effectiveThreads; i++) {
                        final ActiveSpan initialSpan = scheduler.initialSpanForWorker(i);
                        if (initialSpan == null) {
                            continue;
                        }
                        futures.add(pool.submit(new Callable<Void>() {
                            @Override
                            public Void call() throws Exception {
                                runSpanWorker(
                                        dataHttp, targetUrl, baseHeaders, cookieFile, ifRangeValidator,
                                        channel, checkpoint, scheduler, initialSpan,
                                        totalDownloaded, lastProgressNs, totalLength,
                                        label, listener, globalFailed, control,
                                        resumable, strictRangeCheck, rateLimiter, coordinator, watchdog);
                                return null;
                            }
                        }));
                    }
                } else {
                    final List<Integer> pendingPieces = flattenRuns(pendingRuns);
                    final AtomicInteger cursor = new AtomicInteger(0);
                    for (int i = 0; i < effectiveThreads; i++) {
                        futures.add(pool.submit(new Callable<Void>() {
                            @Override
                            public Void call() throws Exception {
                                runStaticPieceWorker(
                                        dataHttp, targetUrl, baseHeaders, cookieFile, ifRangeValidator,
                                        channel, checkpoint, pendingPieces, cursor,
                                        totalDownloaded, lastProgressNs, totalLength,
                                        label, listener, globalFailed, control,
                                        resumable, strictRangeCheck, rateLimiter, coordinator, watchdog);
                                return null;
                            }
                        }));
                    }
                }

                IOException firstError = awaitAllWorkers(futures, globalFailed, control);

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
                if (resumable) {
                    checkpoint.flushQuietly();
                }
            } finally {
                // Strict Windows handle cleanup order:
                // 1. Stop watchdog -> 2. Interrupt & await pool -> 3. Flush checkpoint -> 4. Close channel
                watchdog.close();
                pool.shutdownNow();
                try {
                    pool.awaitTermination(POOL_SHUTDOWN_WAIT_SEC, TimeUnit.SECONDS);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                }
                if (resumable && !control.isCancelled()) {
                    checkpoint.flushQuietly();
                }
            }
        }
    }

    private void runSpanWorker(HttpHelper dataHttp,
                               String targetUrl,
                               Map<String, String> baseHeaders,
                               Path cookieFile,
                               String ifRangeValidator,
                               FileChannel channel,
                               ResumeCheckpoint checkpoint,
                               SpanScheduler scheduler,
                               ActiveSpan initialSpan,
                               AtomicLong totalDownloaded,
                               AtomicLong lastProgressNs,
                               long totalLength,
                               String label,
                               ProgressListener listener,
                               AtomicBoolean globalFailed,
                               DownloadControl control,
                               boolean resumable,
                               boolean strictRangeCheck,
                               TokenBucketRateLimiter.Composite rateLimiter,
                               RateLimitCoordinator coordinator,
                               StallWatchdog.Session watchdog) throws IOException {
        byte[] buffer = new byte[IO_BUFFER_SIZE]; // Hoisted & reused across attempts/spans
        StallWatchdog.WorkerTrack track = watchdog.newTrack();
        ActiveSpan currentSpan = initialSpan;
        try {
            while (currentSpan != null) {
                try {
                    streamSpanWithRetry(
                            dataHttp, targetUrl, baseHeaders, cookieFile, ifRangeValidator,
                            channel, checkpoint, currentSpan, buffer,
                            totalDownloaded, lastProgressNs, totalLength,
                            label, listener, globalFailed, control,
                            resumable, strictRangeCheck, rateLimiter, coordinator, track);
                } finally {
                    scheduler.markSpanInactive(currentSpan);
                }
                if (control.isStopped() || globalFailed.get() || Thread.currentThread().isInterrupted()) {
                    return;
                }
                currentSpan = scheduler.acquireNextOrSteal();
            }
        } finally {
            watchdog.removeTrack(track);
        }
    }

    private void streamSpanWithRetry(HttpHelper dataHttp,
                                     String targetUrl,
                                     Map<String, String> baseHeaders,
                                     Path cookieFile,
                                     String ifRangeValidator,
                                     FileChannel channel,
                                     ResumeCheckpoint checkpoint,
                                     ActiveSpan span,
                                     byte[] buffer,
                                     AtomicLong totalDownloaded,
                                     AtomicLong lastProgressNs,
                                     long totalLength,
                                     String label,
                                     ProgressListener listener,
                                     AtomicBoolean globalFailed,
                                     DownloadControl control,
                                     boolean resumable,
                                     boolean strictRangeCheck,
                                     TokenBucketRateLimiter.Composite rateLimiter,
                                     RateLimitCoordinator coordinator,
                                     StallWatchdog.WorkerTrack track) throws IOException {
        IOException lastEx = null;
        int attempt = 0;

        while (attempt < DIRECT_MAX_RETRIES) {
            int[] bounds = span.snapshotBounds();
            int startPiece = bounds[0];
            int endPieceExclusive = bounds[1];
            if (startPiece >= endPieceExclusive) {
                return; // Completed or fully stolen
            }

            attempt++;
            checkControl(control);
            if (globalFailed.get() || Thread.currentThread().isInterrupted()) {
                throw stopException(control);
            }

            long rangeStart = checkpoint.getChunkStart(startPiece);
            long rangeEnd = checkpoint.getChunkEnd(endPieceExclusive - 1);
            long writtenInCurrentPiece = 0L;
            boolean madePieceProgress = false;
            boolean slotAcquired = false;
            HttpURLConnection conn = null;
            AutoCloseable disconnectHook = null;

            try {
                coordinator.acquireSlotAndWait(control);
                slotAcquired = true;

                Map<String, String> reqHeaders = new LinkedHashMap<String, String>(baseHeaders);
                reqHeaders.put("Range", "bytes=" + rangeStart + "-" + rangeEnd);
                if (ifRangeValidator != null) {
                    reqHeaders.put("If-Range", ifRangeValidator);
                }

                HttpHelper.OpenedConnection opened = dataHttp.openRequest("GET", targetUrl, reqHeaders, cookieFile);
                conn = opened.getConnection();
                final HttpURLConnection activeConn = conn;
                disconnectHook = activeConn::disconnect;
                control.register(disconnectHook);
                track.attachConnection(activeConn);

                int status = opened.getStatusCode();
                if (status == 200) {
                    HttpHelper.closeResponseQuietly(conn);
                    if (strictRangeCheck) {
                        if (ifRangeValidator != null) {
                            throw new RemoteFileChangedException(
                                    "Server returned 200 OK for If-Range request (remote file changed)");
                        }
                        throw new RangeNotSupportedException(
                                "Server ignored Range header and returned 200 OK (range " + rangeStart + "-" + rangeEnd + ")");
                    }
                    if (rangeStart > 0L) {
                        throw new RangeNotSupportedException(
                                "Refusing to write HTTP 200 response at non-zero offset " + rangeStart);
                    }
                } else if (status == 206) {
                    validatePartialContentResponse(conn, rangeStart, totalLength, ifRangeValidator);
                } else {
                    handleNonSuccessStatus(status, opened.getFinalUrl(), conn, coordinator);
                }

                coordinator.onRequestSucceeded();

                int currentPiece = startPiece;
                long currentPieceStart = checkpoint.getChunkStart(currentPiece);
                long currentPieceLen = checkpoint.getChunkLength(currentPiece);

                try (InputStream in = conn.getInputStream()) {
                    boolean spanDone = false;
                    while (!spanDone) {
                        if (control.isStopped() || globalFailed.get() || Thread.currentThread().isInterrupted()) {
                            throw stopException(control);
                        }
                        int maxRead = rateLimiter.recommendedReadSize(buffer.length);
                        int read = in.read(buffer, 0, maxRead);
                        if (track.isStalled()) {
                            throw new IOException("Connection stalled below minimum throughput");
                        }
                        if (read == -1) {
                            break;
                        }
                        if (read == 0) {
                            continue;
                        }
                        track.recordProgress(read);

                        if (!rateLimiter.isUnlimited()) {
                            track.setPausedByLimiter(true);
                            try {
                                rateLimiter.acquire(read, control);
                            } finally {
                                track.setPausedByLimiter(false);
                            }
                        }

                        int bufOff = 0;
                        int bufRem = read;
                        while (bufRem > 0) {
                            if (control.isStopped() || globalFailed.get() || Thread.currentThread().isInterrupted()) {
                                throw stopException(control);
                            }
                            long pieceRem = currentPieceLen - writtenInCurrentPiece;
                            int toWrite = (int) Math.min(bufRem, pieceRem);
                            writeFullyAt(channel, buffer, bufOff, toWrite, currentPieceStart + writtenInCurrentPiece);
                            bufOff += toWrite;
                            bufRem -= toWrite;
                            writtenInCurrentPiece += toWrite;
                            long currentTotal = totalDownloaded.addAndGet(toWrite);
                            reportProgressThrottled(listener, label, Math.min(currentTotal, totalLength),
                                    totalLength, lastProgressNs, false);

                            if (writtenInCurrentPiece == currentPieceLen) {
                                if (resumable) {
                                    checkpoint.markChunkCompleted(currentPiece);
                                }
                                madePieceProgress = true;
                                writtenInCurrentPiece = 0L;
                                reportProgressThrottled(listener, label, Math.min(totalDownloaded.get(), totalLength),
                                        totalLength, lastProgressNs, true);

                                int next = span.advanceAndCheckContinue();
                                if (next < 0) {
                                    // Finished all pieces up to (possibly shrunk) endPieceExclusive
                                    spanDone = true;
                                    break;
                                }
                                currentPiece = next;
                                currentPieceStart = checkpoint.getChunkStart(currentPiece);
                                currentPieceLen = checkpoint.getChunkLength(currentPiece);
                            }
                        }
                    }
                }

                // Check whether we completed the span cleanly
                if (span.isExhausted()) {
                    return;
                }
                throw new EOFException("Premature EOF in piece " + currentPiece
                        + " (received " + writtenInCurrentPiece + "/" + currentPieceLen + " bytes)");

            } catch (RemoteFileChangedException | RangeNotSupportedException | RangeResetRequiredException
                     | DownloadAuthExpiredException | DownloadPausedException | DownloadCancelledException fatal) {
                rollbackPartialBytes(totalDownloaded, writtenInCurrentPiece);
                globalFailed.set(true);
                throw fatal;
            } catch (HttpStatusException hse) {
                rollbackPartialBytes(totalDownloaded, writtenInCurrentPiece);
                lastEx = hse;
                if (hse.isPermanentClientError() || !hse.isRetryable()) {
                    globalFailed.set(true);
                    throw hse;
                }
                if (control.isPaused()) {
                    throw new DownloadPausedException();
                }
                if (control.isCancelled()) {
                    throw new DownloadCancelledException();
                }
                if (globalFailed.get() || Thread.currentThread().isInterrupted()) {
                    throw hse;
                }
                if (madePieceProgress) {
                    attempt = 0; // Reset retry budget because forward piece progress was committed
                }
                if (hse.getStatusCode() == 429) {
                    // Coordinator already updated shared nextAllowedRequestNs and halved concurrency
                    coordinator.waitUntilAllowed(control);
                } else if (attempt < DIRECT_MAX_RETRIES) {
                    sleepWithFullJitter(attempt, control);
                }
            } catch (IOException e) {
                rollbackPartialBytes(totalDownloaded, writtenInCurrentPiece);
                if (control.isPaused()) {
                    throw new DownloadPausedException();
                }
                if (control.isCancelled()) {
                    throw new DownloadCancelledException();
                }
                if (globalFailed.get() || Thread.currentThread().isInterrupted()) {
                    throw e;
                }
                lastEx = track.isStalled()
                        ? new IOException("Connection stalled (no progress for " + stallTimeoutMsMessage(e) + ")", e)
                        : e;
                if (madePieceProgress) {
                    attempt = 0;
                }
                if (attempt < DIRECT_MAX_RETRIES) {
                    sleepWithFullJitter(attempt, control);
                }
            } finally {
                track.detachConnection();
                if (disconnectHook != null) {
                    control.unregister(disconnectHook);
                }
                if (conn != null) {
                    conn.disconnect();
                }
                if (slotAcquired) {
                    coordinator.releaseSlot();
                }
            }
        }

        throw new IOException("Download span failed after " + DIRECT_MAX_RETRIES + " attempts: "
                + (lastEx != null ? lastEx.getMessage() : "Unknown error"), lastEx);
    }

    private void runStaticPieceWorker(HttpHelper dataHttp,
                                      String targetUrl,
                                      Map<String, String> baseHeaders,
                                      Path cookieFile,
                                      String ifRangeValidator,
                                      FileChannel channel,
                                      ResumeCheckpoint checkpoint,
                                      List<Integer> pendingPieces,
                                      AtomicInteger cursor,
                                      AtomicLong totalDownloaded,
                                      AtomicLong lastProgressNs,
                                      long totalLength,
                                      String label,
                                      ProgressListener listener,
                                      AtomicBoolean globalFailed,
                                      DownloadControl control,
                                      boolean resumable,
                                      boolean strictRangeCheck,
                                      TokenBucketRateLimiter.Composite rateLimiter,
                                      RateLimitCoordinator coordinator,
                                      StallWatchdog.Session watchdog) throws IOException {
        byte[] buffer = new byte[IO_BUFFER_SIZE];
        StallWatchdog.WorkerTrack track = watchdog.newTrack();
        ReentrantLock localLock = new ReentrantLock();
        try {
            while (true) {
                if (control.isStopped() || globalFailed.get() || Thread.currentThread().isInterrupted()) {
                    return;
                }
                int pos = cursor.getAndIncrement();
                if (pos >= pendingPieces.size()) {
                    return;
                }
                int pieceIdx = pendingPieces.get(pos);
                ActiveSpan singlePieceSpan = new ActiveSpan(pieceIdx, pieceIdx + 1, localLock);
                streamSpanWithRetry(
                        dataHttp, targetUrl, baseHeaders, cookieFile, ifRangeValidator,
                        channel, checkpoint, singlePieceSpan, buffer,
                        totalDownloaded, lastProgressNs, totalLength,
                        label, listener, globalFailed, control,
                        resumable, strictRangeCheck, rateLimiter, coordinator, track);
            }
        } finally {
            watchdog.removeTrack(track);
        }
    }

    private long downloadDirectSingleStream(String targetUrl,
                                            Map<String, String> baseHeaders,
                                            Path cookieFile,
                                            DirectFileMetadata metadata,
                                            File partFile,
                                            File metaFile,
                                            String label,
                                            ProgressListener listener,
                                            DownloadControl control,
                                            boolean resumable,
                                            ChecksumVerifier.ChecksumSpec checksumSpec,
                                            TokenBucketRateLimiter.Composite rateLimiter,
                                            long stallTimeoutMs,
                                            long minStallBytesPerSec,
                                            long diskReserveBytes,
                                            Path targetDir) throws IOException {
        final String ifRangeValidator = metadata.getStrongIfRangeValidator();
        final AtomicLong lastProgressNs = new AtomicLong(0L);
        final RateLimitCoordinator coordinator = new RateLimitCoordinator(1);
        final HttpHelper dataHttp = effectiveDataHttp(stallTimeoutMs);
        final byte[] buffer = new byte[IO_BUFFER_SIZE];
        IOException lastEx = null;

        // Pre-resume validator check if a v2 checkpoint exists alongside .part
        if (resumable && partFile.isFile() && metaFile.isFile()) {
            ResumeCheckpoint existing = ResumeCheckpoint.loadExisting(partFile);
            if (existing != null && existing.getTotalChunks() > 1) {
                // Multi-chunk pre-allocated .part cannot be resumed by sequential append; restart cleanly
                deleteWithRetry(partFile);
                existing.deleteQuietly();
            } else if (existing != null && metadata.isKnownLength() && !existing.isCompatibleWith(metadata)) {
                listener.onStage(label, "REMOTE_CHANGED");
                deleteWithRetry(partFile);
                existing.deleteQuietly();
            }
        }

        // Save lightweight metadata sidecar for resumable known-length single-stream downloads
        if (resumable && metadata.isKnownLength() && metadata.getContentLength() > 0L) {
            ResumeCheckpoint singleMeta = ResumeCheckpoint.createFreshForDirect(
                    partFile, metadata, metadata.getContentLength(),
                    checksumSpec != null ? checksumSpec.toNormalizedString() : null);
            singleMeta.saveQuietly();
        }

        try (StallWatchdog.Session watchdog = StallWatchdog.startSession(stallTimeoutMs, minStallBytesPerSec)) {
            StallWatchdog.WorkerTrack track = watchdog.newTrack();

            for (int attempt = 1; attempt <= DIRECT_MAX_RETRIES; attempt++) {
                checkControl(control);
                coordinator.waitUntilAllowed(control);

                long existingOffset = (resumable && metadata.isSupportsRange() && partFile.isFile())
                        ? partFile.length()
                        : 0L;
                // Guard against pre-existing oversized .part when remote size is known
                if (existingOffset > 0L && metadata.isKnownLength() && existingOffset > metadata.getContentLength()) {
                    throw new RangeResetRequiredException("Local .part (" + existingOffset
                            + ") exceeds remote Content-Length (" + metadata.getContentLength() + ")");
                }

                HttpURLConnection conn = null;
                AutoCloseable disconnectHook = null;
                try {
                    Map<String, String> reqHeaders = new LinkedHashMap<String, String>(baseHeaders);
                    boolean sentRange = false;
                    if (existingOffset > 0L) {
                        reqHeaders.put("Range", "bytes=" + existingOffset + "-");
                        sentRange = true;
                        if (ifRangeValidator != null) {
                            reqHeaders.put("If-Range", ifRangeValidator);
                        }
                    }

                    HttpHelper.OpenedConnection opened = dataHttp.openRequest("GET", targetUrl, reqHeaders, cookieFile);
                    conn = opened.getConnection();
                    final HttpURLConnection activeConn = conn;
                    disconnectHook = activeConn::disconnect;
                    control.register(disconnectHook);
                    track.attachConnection(activeConn);

                    int status = opened.getStatusCode();
                    if (status == 416) {
                        String crHeader = conn.getHeaderField("Content-Range");
                        HttpHelper.drainErrorStreamSnippet(conn);
                        DirectFileProbe.ContentRangeInfo cr = DirectFileProbe.parseContentRange(crHeader);
                        if (cr != null && cr.isUnsatisfied() && cr.getTotalLength() == existingOffset) {
                            // Partial file is already 100% complete
                            if (checksumSpec != null) {
                                listener.onStage(label, "VERIFYING");
                                ChecksumVerifier.verifyFile(partFile.toPath(), checksumSpec, control);
                            }
                            listener.onStart(label, existingOffset);
                            listener.onProgress(label, existingOffset, existingOffset);
                            return existingOffset;
                        }
                        throw new RangeResetRequiredException("HTTP 416 Range Not Satisfiable (Content-Range: " + crHeader + ")");
                    }

                    if (status != 200 && status != 206) {
                        handleNonSuccessStatus(status, opened.getFinalUrl(), conn, coordinator);
                    }
                    coordinator.onRequestSucceeded();

                    boolean append = (sentRange && status == 206);
                    if (append) {
                        DirectFileProbe.ContentRangeInfo cr = DirectFileProbe.parseContentRange(conn.getHeaderField("Content-Range"));
                        if (cr != null && (cr.isUnsatisfied() || cr.getStart() != existingOffset)) {
                            throw new RangeResetRequiredException("Server returned mismatched Content-Range on single-stream resume");
                        }
                    } else if (sentRange && status == 200 && ifRangeValidator != null) {
                        // Server ignored Range because If-Range detected remote change: cleanly take over 200 from 0
                        listener.onStage(label, "REMOTE_CHANGED");
                    }

                    long downloaded = append ? existingOffset : 0L;
                    String enc = conn.getContentEncoding();
                    boolean encoded = enc != null && !enc.trim().isEmpty() && !"identity".equalsIgnoreCase(enc.trim());
                    long contentLen = encoded ? -1L : conn.getContentLengthLong();
                    long total;
                    if (contentLen > 0L) {
                        total = append ? (existingOffset + contentLen) : contentLen;
                    } else if (metadata.isKnownLength() && !encoded && !sentRange) {
                        total = metadata.getContentLength();
                    } else {
                        total = -1L;
                    }
                    long expectedRemaining = contentLen > 0L ? contentLen : -1L;

                    listener.onStart(label, total);
                    if (downloaded > 0L) {
                        listener.onProgress(label, downloaded, total);
                    }

                    // Inline streaming hasher when downloading cleanly from offset 0 (zero double-read!)
                    ChecksumVerifier.StreamHasher inlineHasher =
                            (!append && checksumSpec != null) ? ChecksumVerifier.newHasher(checksumSpec.getAlgorithm()) : null;

                    long bytesReadThisAttempt = 0L;
                    long bytesSinceSync = 0L;
                    long bytesSinceDiskCheck = 0L;

                    try (InputStream in = conn.getInputStream();
                         FileOutputStream fos = new FileOutputStream(partFile, append)) {
                        while (true) {
                            if (control.isStopped() || Thread.currentThread().isInterrupted()) {
                                fos.flush();
                                syncQuietly(fos);
                                throw stopException(control);
                            }
                            int maxRead = rateLimiter.recommendedReadSize(buffer.length);
                            int read = in.read(buffer, 0, maxRead);
                            if (track.isStalled()) {
                                fos.flush();
                                syncQuietly(fos);
                                throw new IOException("Connection stalled below minimum throughput");
                            }
                            if (read == -1) {
                                break;
                            }
                            if (read == 0) {
                                continue;
                            }
                            track.recordProgress(read);

                            if (!rateLimiter.isUnlimited()) {
                                track.setPausedByLimiter(true);
                                try {
                                    rateLimiter.acquire(read, control);
                                } finally {
                                    track.setPausedByLimiter(false);
                                }
                            }

                            fos.write(buffer, 0, read);
                            if (inlineHasher != null) {
                                inlineHasher.update(buffer, 0, read);
                            }
                            downloaded += read;
                            bytesReadThisAttempt += read;
                            bytesSinceSync += read;
                            bytesSinceDiskCheck += read;

                            if (bytesSinceSync >= SINGLE_STREAM_SYNC_INTERVAL) {
                                fos.flush();
                                syncQuietly(fos);
                                bytesSinceSync = 0L;
                            }
                            if (total <= 0L && bytesSinceDiskCheck >= UNKNOWN_LEN_DISK_CHECK_INTERVAL) {
                                bytesSinceDiskCheck = 0L;
                                if (!hasSufficientDiskSpace(targetDir, 0L, diskReserveBytes)) {
                                    fos.flush();
                                    syncQuietly(fos);
                                    long avail = getUsableSpaceQuietly(targetDir);
                                    throw new InsufficientDiskSpaceException(diskReserveBytes, avail, targetDir);
                                }
                            }

                            reportProgressThrottled(listener, label, downloaded, total, lastProgressNs, false);
                        }
                        fos.flush();
                        syncQuietly(fos);
                    }

                    if (expectedRemaining > 0L && bytesReadThisAttempt < expectedRemaining) {
                        throw new EOFException("Premature EOF in single stream: expected "
                                + expectedRemaining + " bytes, received " + bytesReadThisAttempt);
                    }

                    reportProgressThrottled(listener, label, downloaded, total, lastProgressNs, true);

                    // Verify integrity before caller renames .part -> outputFile
                    if (checksumSpec != null) {
                        if (inlineHasher != null) {
                            ChecksumVerifier.verifyDigestValue(checksumSpec, inlineHasher.finishHex(), partFile.toPath());
                        } else {
                            listener.onStage(label, "VERIFYING");
                            ChecksumVerifier.verifyFile(partFile.toPath(), checksumSpec, control);
                        }
                    }
                    return downloaded;

                } catch (DownloadPausedException | DownloadCancelledException
                         | DownloadAuthExpiredException | InsufficientDiskSpaceException
                         | ChecksumMismatchException | RangeResetRequiredException fatal) {
                    throw fatal;
                } catch (HttpStatusException hse) {
                    lastEx = hse;
                    if (hse.isPermanentClientError() || !hse.isRetryable()) {
                        throw hse;
                    }
                    if (control.isPaused()) {
                        throw new DownloadPausedException();
                    }
                    if (control.isCancelled()) {
                        throw new DownloadCancelledException();
                    }
                    if (hse.getStatusCode() == 429) {
                        coordinator.waitUntilAllowed(control);
                    } else if (attempt < DIRECT_MAX_RETRIES) {
                        sleepWithFullJitter(attempt, control);
                    }
                } catch (IOException e) {
                    lastEx = track.isStalled()
                            ? new IOException("Connection stalled (" + stallTimeoutMsMessage(e) + ")", e)
                            : e;
                    if (control.isPaused()) {
                        throw new DownloadPausedException();
                    }
                    if (control.isCancelled()) {
                        throw new DownloadCancelledException();
                    }
                    if (attempt < DIRECT_MAX_RETRIES) {
                        sleepWithFullJitter(attempt, control);
                    }
                } finally {
                    track.detachConnection();
                    if (disconnectHook != null) {
                        control.unregister(disconnectHook);
                    }
                    if (conn != null) {
                        conn.disconnect();
                    }
                }
            }
        }

        throw new IOException("Direct download failed after " + DIRECT_MAX_RETRIES + " attempts: "
                + (lastEx != null ? lastEx.getMessage() : "Unknown error"), lastEx);
    }

    private HttpHelper effectiveDataHttp(long stallTimeoutMs) {
        if (stallTimeoutMs > 0L && stallTimeoutMs < http.getReadTimeoutMs()) {
            int bounded = (int) Math.min(Integer.MAX_VALUE, Math.max(100L, stallTimeoutMs));
            return http.withReadTimeoutMs(bounded);
        }
        return http;
    }

    private void validatePartialContentResponse(HttpURLConnection conn,
                                                long expectedStart,
                                                long expectedTotalLength,
                                                String ifRangeValidator) throws IOException {
        String enc = conn.getContentEncoding();
        if (enc != null && !enc.trim().isEmpty() && !"identity".equalsIgnoreCase(enc.trim())) {
            HttpHelper.closeResponseQuietly(conn);
            throw new RangeNotSupportedException("Server returned non-identity Content-Encoding on 206: " + enc);
        }
        String crHeader = conn.getHeaderField("Content-Range");
        if (crHeader != null && !crHeader.trim().isEmpty()) {
            DirectFileProbe.ContentRangeInfo cr = DirectFileProbe.parseContentRange(crHeader);
            if (cr == null || cr.isUnsatisfied() || cr.getStart() != expectedStart) {
                HttpHelper.closeResponseQuietly(conn);
                throw new RangeNotSupportedException("Unexpected Content-Range '" + crHeader
                        + "' for requested start " + expectedStart);
            }
            if (cr.getTotalLength() > 0L && cr.getTotalLength() != expectedTotalLength) {
                HttpHelper.closeResponseQuietly(conn);
                if (ifRangeValidator != null) {
                    throw new RemoteFileChangedException("Content-Range total changed from "
                            + expectedTotalLength + " to " + cr.getTotalLength());
                }
                throw new RemoteFileChangedException("Remote file length changed from "
                        + expectedTotalLength + " to " + cr.getTotalLength());
            }
        }
    }

    private void handleNonSuccessStatus(int status,
                                        String resolvedUrl,
                                        HttpURLConnection conn,
                                        RateLimitCoordinator coordinator) throws IOException {
        String snippet = HttpHelper.drainErrorStreamSnippet(conn);
        HttpStatusException hse = new HttpStatusException(status, resolvedUrl, conn.getHeaderFields(), snippet);
        if (status == 401 || status == 403) {
            throw new DownloadAuthExpiredException(status, resolvedUrl,
                    "HTTP " + status + " authentication or signed URL expired", hse);
        }
        if (status == 416) {
            throw new RangeResetRequiredException("HTTP 416 Range Not Satisfiable for " + resolvedUrl);
        }
        if (status == 429) {
            coordinator.onRateLimited(hse.parseRetryAfterSeconds());
        } else if (status == 503) {
            coordinator.onServiceUnavailable(hse.parseRetryAfterSeconds());
        }
        throw hse;
    }

    // =========================================================================
    // Adaptive Sizing & Disk Space Helpers
    // =========================================================================

    boolean shouldUseMultiChunk(long totalLength) {
        if (totalLength <= 0L) {
            return false;
        }
        if (chunkSizeOverride > 0L) {
            return totalLength > chunkSizeOverride;
        }
        return totalLength >= SINGLE_STREAM_THRESHOLD;
    }

    long selectAdaptiveChunkSize(long totalLength) {
        if (chunkSizeOverride > 0L) {
            long minSafe = Math.max(1L, (totalLength + ResumeCheckpoint.MAX_TOTAL_CHUNKS - 1L) / ResumeCheckpoint.MAX_TOTAL_CHUNKS);
            return Math.max(chunkSizeOverride, minSafe);
        }
        long chosen;
        if (totalLength < 64L * 1024L * 1024L) {
            chosen = 1L * 1024L * 1024L;         // 2 MB .. < 64 MB -> 1 MB
        } else if (totalLength < 256L * 1024L * 1024L) {
            chosen = 2L * 1024L * 1024L;         // 64 MB .. < 256 MB -> 2 MB
        } else if (totalLength < 1024L * 1024L * 1024L) {
            chosen = 4L * 1024L * 1024L;         // 256 MB .. < 1 GB -> 4 MB
        } else if (totalLength < 4L * 1024L * 1024L * 1024L) {
            chosen = 8L * 1024L * 1024L;         // 1 GB .. < 4 GB -> 8 MB
        } else {
            chosen = 16L * 1024L * 1024L;        // >= 4 GB -> 16 MB
        }
        long minSafe = Math.max(1L, (totalLength + ResumeCheckpoint.MAX_TOTAL_CHUNKS - 1L) / ResumeCheckpoint.MAX_TOTAL_CHUNKS);
        return Math.max(chosen, minSafe);
    }

    int selectAdaptiveThreadCount(long totalLength, long chunkSize, int pendingPieces) {
        int maxByPieces = Math.max(1, pendingPieces);
        int limit = Math.min(threads, maxByPieces);
        if (chunkSizeOverride <= 0L && totalLength < 64L * 1024L * 1024L) {
            int maxBySize = (int) Math.max(1L, (totalLength + SINGLE_STREAM_THRESHOLD - 1L) / SINGLE_STREAM_THRESHOLD);
            limit = Math.min(limit, maxBySize);
        }
        return Math.max(1, limit);
    }

    static FileChannel openPartFileChannel(File partFile, long totalLength, boolean freshCreate) throws IOException {
        Path path = partFile.toPath();
        FileChannel channel = null;
        if (freshCreate && totalLength >= SPARSE_FILE_THRESHOLD) {
            try {
                Files.deleteIfExists(path);
                channel = FileChannel.open(path,
                        StandardOpenOption.CREATE_NEW,
                        StandardOpenOption.READ,
                        StandardOpenOption.WRITE,
                        StandardOpenOption.SPARSE);
            } catch (UnsupportedOperationException | IOException ignored) {
                channel = null;
            }
        }
        if (channel == null) {
            channel = FileChannel.open(path,
                    StandardOpenOption.CREATE,
                    StandardOpenOption.READ,
                    StandardOpenOption.WRITE);
        }
        try {
            long currentSize = channel.size();
            if (currentSize > totalLength) {
                channel.truncate(totalLength);
            } else if (currentSize < totalLength && totalLength > 0L) {
                writeFullyAt(channel, new byte[]{0}, 0, 1, totalLength - 1L);
            }
            return channel;
        } catch (IOException e) {
            try {
                channel.close();
            } catch (IOException closeEx) {
                e.addSuppressed(closeEx);
            }
            throw e;
        }
    }

    static void ensureSufficientDiskSpace(Path directory, long neededBytes, long reserveBytes) throws IOException {
        if (directory == null) {
            return;
        }
        long required = Math.max(0L, neededBytes) + Math.max(0L, reserveBytes);
        if (required <= 0L) {
            return;
        }
        long usable = getUsableSpaceQuietly(directory);
        if (usable >= 0L && usable < required) {
            throw new InsufficientDiskSpaceException(required, usable, directory);
        }
    }

    private static boolean hasSufficientDiskSpace(Path directory, long neededBytes, long reserveBytes) {
        long required = Math.max(0L, neededBytes) + Math.max(0L, reserveBytes);
        long usable = getUsableSpaceQuietly(directory);
        return usable < 0L || usable >= required;
    }

    private static long getUsableSpaceQuietly(Path directory) {
        if (directory == null) {
            return -1L;
        }
        try {
            Path probe = directory;
            while (probe != null && !Files.exists(probe)) {
                probe = probe.getParent();
            }
            if (probe == null) {
                return -1L;
            }
            FileStore store = Files.getFileStore(probe);
            return store.getUsableSpace();
        } catch (IOException e) {
            return -1L;
        }
    }

    // =========================================================================
    // Legacy Media Stream Download API (YouTube / Bilibili - 100% compatible)
    // =========================================================================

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
        deleteWithRetry(partFile);
        deleteWithRetry(metaFile);
        deleteWithRetry(metaTmp);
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
            ResumeCheckpoint.moveWithWindowsRetry(partFile.toPath(), outputFile.toPath());
            deleteWithRetry(metaFile);
            deleteWithRetry(new File(metaFile.getAbsolutePath() + ".tmp"));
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
                deleteWithRetry(partFile);
                deleteWithRetry(metaFile);
                deleteWithRetry(new File(metaFile.getAbsolutePath() + ".tmp"));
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
                        ResumeCheckpoint.computeTotalChunks(totalLength, defaultChunkSize),
                        null);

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
                byte[] buffer = new byte[IO_BUFFER_SIZE];
                try {
                    for (int chunkIdx : pendingChunks) {
                        checkControl(control);
                        downloadChunkWithRetry(baseUrl, baseHeaders, channel, checkpoint, chunkIdx,
                                useQueryRange, buffer, totalDownloaded, lastProgressNs, totalLength,
                                label, listener, failed, control, resumable);
                    }
                    channel.force(false);
                    if (resumable) {
                        checkpoint.flushQuietly();
                    }
                    listener.onComplete(label, totalLength);
                    return;
                } finally {
                    if (resumable && !control.isCancelled()) {
                        checkpoint.flushQuietly();
                    }
                }
            }

            ExecutorService pool = Executors.newFixedThreadPool(workerCount);
            try {
                final AtomicInteger nextIndex = new AtomicInteger(0);
                List<Future<Void>> futures = new ArrayList<Future<Void>>(workerCount);
                for (int w = 0; w < workerCount; w++) {
                    futures.add(pool.submit(new Callable<Void>() {
                        @Override
                        public Void call() throws Exception {
                            byte[] buffer = new byte[IO_BUFFER_SIZE];
                            while (true) {
                                int pos = nextIndex.getAndIncrement();
                                if (pos >= pendingChunks.size()) {
                                    return null;
                                }
                                int chunkIdx = pendingChunks.get(pos);
                                downloadChunkWithRetry(baseUrl, baseHeaders, channel, checkpoint, chunkIdx,
                                        useQueryRange, buffer, totalDownloaded, lastProgressNs, totalLength,
                                        label, listener, failed, control, resumable);
                            }
                        }
                    }));
                }

                IOException firstError = awaitAllWorkers(futures, failed, control);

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
                if (resumable) {
                    checkpoint.flushQuietly();
                }
                listener.onComplete(label, totalLength);
            } finally {
                // Ensure worker threads exit BEFORE try-with-resources closes RandomAccessFile/FileChannel
                pool.shutdownNow();
                try {
                    pool.awaitTermination(POOL_SHUTDOWN_WAIT_SEC, TimeUnit.SECONDS);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                }
                if (resumable && !control.isCancelled()) {
                    checkpoint.flushQuietly();
                }
            }
        }
    }

    private void downloadChunkWithRetry(String baseUrl,
                                        Map<String, String> baseHeaders,
                                        FileChannel channel,
                                        ResumeCheckpoint checkpoint,
                                        int chunkIndex,
                                        boolean useQueryRange,
                                        byte[] buffer,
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

        for (int attempt = 1; attempt <= LEGACY_MAX_RETRIES; attempt++) {
            checkControl(control);
            if (globalFailed.get() || Thread.currentThread().isInterrupted()) {
                throw stopException(control);
            }
            long writtenThisAttempt = 0L;
            HttpURLConnection conn = null;
            AutoCloseable disconnectHook = null;
            try {
                Map<String, String> reqHeaders = new LinkedHashMap<String, String>(baseHeaders);
                String targetUrl = baseUrl;
                if (useQueryRange) {
                    targetUrl = appendRangeQuery(baseUrl, start, end);
                } else {
                    reqHeaders.put("Range", "bytes=" + start + "-" + end);
                }

                conn = http.openGet(targetUrl, reqHeaders);
                final HttpURLConnection activeConn = conn;
                disconnectHook = activeConn::disconnect;
                control.register(disconnectHook);

                int status = conn.getResponseCode();
                if (status != 200 && status != 206) {
                    HttpHelper.drainErrorStreamSnippet(conn);
                    throw new IOException("HTTP " + status + " (range " + start + "-" + end + ")");
                }

                try (InputStream in = conn.getInputStream()) {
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
                        writeFullyAt(channel, buffer, 0, toWrite, start + writtenThisAttempt);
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
                return;

            } catch (IOException e) {
                rollbackPartialBytes(totalDownloaded, writtenThisAttempt);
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
                if (attempt < LEGACY_MAX_RETRIES) {
                    sleepWithFullJitter(attempt, control);
                }
            } finally {
                if (disconnectHook != null) {
                    control.unregister(disconnectHook);
                }
                if (conn != null) {
                    conn.disconnect();
                }
            }
        }
        throw new IOException("Chunk (" + start + "-" + end + ") failed after " + LEGACY_MAX_RETRIES + " retries: "
                + (lastEx != null ? lastEx.getMessage() : "Unknown error"), lastEx);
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
        final byte[] buffer = new byte[IO_BUFFER_SIZE];

        for (int attempt = 1; attempt <= LEGACY_MAX_RETRIES; attempt++) {
            checkControl(control);
            HttpURLConnection conn = null;
            AutoCloseable disconnectHook = null;
            try {
                long existingOffset = (resumable && partFile.isFile()) ? partFile.length() : 0L;
                Map<String, String> reqHeaders = new LinkedHashMap<String, String>(headers);
                if (existingOffset > 0) {
                    reqHeaders.put("Range", "bytes=" + existingOffset + "-");
                }

                conn = http.openGet(url, reqHeaders);
                final HttpURLConnection activeConn = conn;
                disconnectHook = activeConn::disconnect;
                control.register(disconnectHook);

                int status = conn.getResponseCode();
                if (status != 200 && status != 206) {
                    HttpHelper.drainErrorStreamSnippet(conn);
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
                    int read;
                    while ((read = in.read(buffer)) != -1) {
                        if (control.isStopped() || Thread.currentThread().isInterrupted()) {
                            fos.flush();
                            syncQuietly(fos);
                            throw stopException(control);
                        }
                        fos.write(buffer, 0, read);
                        downloaded += read;
                        reportProgressThrottled(listener, label, downloaded, total, lastProgressNs, false);
                    }
                    fos.flush();
                    syncQuietly(fos);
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
                if (attempt < LEGACY_MAX_RETRIES) {
                    sleepWithFullJitter(attempt, control);
                }
            } finally {
                if (disconnectHook != null) {
                    control.unregister(disconnectHook);
                }
                if (conn != null) {
                    conn.disconnect();
                }
            }
        }
        throw new IOException("Download failed: " + (lastEx != null ? lastEx.getMessage() : "Unknown error"), lastEx);
    }

    // =========================================================================
    // Piece-Span Work Stealing Scheduler
    // =========================================================================

    private static List<int[]> buildUncompletedRuns(ResumeCheckpoint checkpoint) {
        List<int[]> runs = new ArrayList<int[]>();
        int total = checkpoint.getTotalChunks();
        int runStart = -1;
        for (int i = 0; i < total; i++) {
            if (!checkpoint.isChunkCompleted(i)) {
                if (runStart < 0) {
                    runStart = i;
                }
            } else if (runStart >= 0) {
                runs.add(new int[]{runStart, i});
                runStart = -1;
            }
        }
        if (runStart >= 0) {
            runs.add(new int[]{runStart, total});
        }
        return runs;
    }

    private static int countPieces(List<int[]> runs) {
        int sum = 0;
        for (int[] run : runs) {
            sum += (run[1] - run[0]);
        }
        return sum;
    }

    private static List<Integer> flattenRuns(List<int[]> runs) {
        List<Integer> pieces = new ArrayList<Integer>();
        for (int[] run : runs) {
            for (int p = run[0]; p < run[1]; p++) {
                pieces.add(p);
            }
        }
        return pieces;
    }

    /**
     * Thread-safe Piece-Span scheduler distributing contiguous piece intervals across workers
     * and dynamically stealing half of the largest remaining span (when {@code rem >= 2}) when
     * fast workers finish early.
     */
    private static final class SpanScheduler {
        private final ReentrantLock lock = new ReentrantLock();
        private final List<ActiveSpan> activeSpans = new ArrayList<ActiveSpan>();
        private final Deque<int[]> queuedRuns = new ArrayDeque<int[]>();
        private final List<ActiveSpan> initialAssignments = new ArrayList<ActiveSpan>();

        SpanScheduler(List<int[]> pendingRuns, int workerCount) {
            int totalPieces = countPieces(pendingRuns);
            int targetWorkers = Math.max(1, Math.min(workerCount, totalPieces));

            // Split runs across workers so each worker starts with a roughly equal contiguous span
            List<int[]> chunks = new ArrayList<int[]>();
            if (pendingRuns.size() >= targetWorkers) {
                chunks.addAll(pendingRuns);
            } else {
                // Split largest runs until we have at least targetWorkers spans (if pieces permit)
                chunks.addAll(pendingRuns);
                while (chunks.size() < targetWorkers) {
                    int largestIdx = -1;
                    int largestLen = 1;
                    for (int i = 0; i < chunks.size(); i++) {
                        int len = chunks.get(i)[1] - chunks.get(i)[0];
                        if (len > largestLen) {
                            largestLen = len;
                            largestIdx = i;
                        }
                    }
                    if (largestIdx < 0) {
                        break;
                    }
                    int[] big = chunks.remove(largestIdx);
                    int mid = big[0] + (largestLen / 2);
                    chunks.add(largestIdx, new int[]{big[0], mid});
                    chunks.add(largestIdx + 1, new int[]{mid, big[1]});
                }
            }

            for (int i = 0; i < chunks.size(); i++) {
                int[] run = chunks.get(i);
                if (i < targetWorkers) {
                    ActiveSpan span = new ActiveSpan(run[0], run[1], lock);
                    activeSpans.add(span);
                    initialAssignments.add(span);
                } else {
                    queuedRuns.addLast(run);
                }
            }
        }

        ActiveSpan initialSpanForWorker(int workerIndex) {
            return workerIndex < initialAssignments.size() ? initialAssignments.get(workerIndex) : null;
        }

        void markSpanInactive(ActiveSpan span) {
            lock.lock();
            try {
                span.active = false;
                activeSpans.remove(span);
            } finally {
                lock.unlock();
            }
        }

        /**
         * Returns the next queued run or steals the second half of the active worker with the
         * largest remaining piece count (only when {@code remaining >= 2}).
         */
        ActiveSpan acquireNextOrSteal() {
            lock.lock();
            try {
                if (!queuedRuns.isEmpty()) {
                    int[] next = queuedRuns.pollFirst();
                    ActiveSpan span = new ActiveSpan(next[0], next[1], lock);
                    activeSpans.add(span);
                    return span;
                }

                ActiveSpan victim = null;
                int maxRem = 1; // Require rem >= 2 (aria2 2 * min-split-size anti-thrashing rule)
                for (ActiveSpan candidate : activeSpans) {
                    if (!candidate.active) {
                        continue;
                    }
                    int rem = candidate.endPieceExclusive - candidate.nextPiece;
                    if (rem > maxRem) {
                        maxRem = rem;
                        victim = candidate;
                    }
                }
                if (victim == null) {
                    return null;
                }

                int oldEnd = victim.endPieceExclusive;
                int mid = victim.nextPiece + Math.max(1, maxRem / 2);
                if (mid >= oldEnd) {
                    return null;
                }
                victim.endPieceExclusive = mid;
                ActiveSpan stolen = new ActiveSpan(mid, oldEnd, lock);
                activeSpans.add(stolen);
                return stolen;
            } finally {
                lock.unlock();
            }
        }
    }

    private static final class ActiveSpan {
        private final ReentrantLock lock;
        private int nextPiece;
        private int endPieceExclusive;
        private boolean active = true;

        ActiveSpan(int startPiece, int endPieceExclusive, ReentrantLock lock) {
            this.nextPiece = startPiece;
            this.endPieceExclusive = endPieceExclusive;
            this.lock = lock;
        }

        int[] snapshotBounds() {
            lock.lock();
            try {
                return new int[]{nextPiece, endPieceExclusive};
            } finally {
                lock.unlock();
            }
        }

        /**
         * Advances {@code nextPiece} after committing the completed piece and returns the new
         * piece index if more pieces remain in this span, or {@code -1} if this span is finished.
         */
        int advanceAndCheckContinue() {
            lock.lock();
            try {
                nextPiece++;
                return nextPiece < endPieceExclusive ? nextPiece : -1;
            } finally {
                lock.unlock();
            }
        }

        boolean isExhausted() {
            lock.lock();
            try {
                return nextPiece >= endPieceExclusive;
            } finally {
                lock.unlock();
            }
        }
    }

    // =========================================================================
    // Shared Low-Level Utilities
    // =========================================================================

    private static IOException awaitAllWorkers(List<Future<Void>> futures,
                                               AtomicBoolean failed,
                                               DownloadControl control) {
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
                IOException ioCause = (cause instanceof IOException)
                        ? (IOException) cause
                        : new IOException("Chunk download failed: "
                                + (cause != null ? cause.getMessage() : e.getMessage()), cause);
                firstError = prioritizeError(firstError, ioCause);
            }
        }
        return firstError;
    }

    private static IOException prioritizeError(IOException current, IOException candidate) {
        if (current == null) {
            return candidate;
        }
        return errorPriority(candidate) > errorPriority(current) ? candidate : current;
    }

    private static int errorPriority(IOException e) {
        if (e instanceof DownloadCancelledException) {
            return 100;
        }
        if (e instanceof DownloadPausedException) {
            return 90;
        }
        if (e instanceof RemoteFileChangedException
                || e instanceof RangeNotSupportedException
                || e instanceof RangeResetRequiredException) {
            return 80;
        }
        if (e instanceof DownloadAuthExpiredException || e instanceof InsufficientDiskSpaceException) {
            return 70;
        }
        if (e instanceof HttpStatusException) {
            return 60;
        }
        return 10;
    }

    private static Map<String, String> buildDirectHeaders(Map<String, String> userHeaders) {
        Map<String, String> headers = new LinkedHashMap<String, String>();
        if (userHeaders != null) {
            for (Map.Entry<String, String> entry : userHeaders.entrySet()) {
                if (entry.getKey() != null && entry.getValue() != null) {
                    headers.put(entry.getKey(), entry.getValue());
                }
            }
        }
        putIfAbsentIgnoreCase(headers, "Accept", "*/*");
        putIfAbsentIgnoreCase(headers, "Accept-Encoding", "identity");
        return headers;
    }

    /**
     * Strips sensitive credentials (Authorization, Proxy-Authorization, Cookie) when the probed
     * finalUrl resolved to a different origin than sourceUrl, and strips Referer on https->http
     * downgrades, matching HttpHelper's cross-origin redirect security policy.
     */
    private static Map<String, String> sanitizeHeadersForTarget(String sourceUrl,
                                                                String targetUrl,
                                                                Map<String, String> baseHeaders) {
        Map<String, String> copy = new LinkedHashMap<String, String>(baseHeaders);
        if (sourceUrl == null || targetUrl == null || sourceUrl.equals(targetUrl)) {
            return copy;
        }
        try {
            URI src = URI.create(sourceUrl);
            URI dst = URI.create(targetUrl);
            if (!isSameOrigin(src, dst)) {
                removeHeaderIgnoreCase(copy, "Authorization");
                removeHeaderIgnoreCase(copy, "Proxy-Authorization");
                removeHeaderIgnoreCase(copy, "Cookie");
            }
            if ("https".equalsIgnoreCase(src.getScheme()) && "http".equalsIgnoreCase(dst.getScheme())) {
                removeHeaderIgnoreCase(copy, "Referer");
            }
        } catch (Exception ignored) {
        }
        return copy;
    }

    private static boolean isSameOrigin(URI a, URI b) {
        if (a == null || b == null) {
            return false;
        }
        if (a.getScheme() == null || !a.getScheme().equalsIgnoreCase(b.getScheme())) {
            return false;
        }
        if (a.getHost() == null || !a.getHost().equalsIgnoreCase(b.getHost())) {
            return false;
        }
        return effectivePort(a) == effectivePort(b);
    }

    private static int effectivePort(URI uri) {
        int port = uri.getPort();
        if (port > 0) {
            return port;
        }
        return "https".equalsIgnoreCase(uri.getScheme()) ? 443 : 80;
    }

    private static void putIfAbsentIgnoreCase(Map<String, String> headers, String key, String value) {
        for (String existing : headers.keySet()) {
            if (existing != null && existing.equalsIgnoreCase(key)) {
                return;
            }
        }
        headers.put(key, value);
    }

    private static void removeHeaderIgnoreCase(Map<String, String> headers, String targetKey) {
        List<String> toRemove = new ArrayList<String>();
        for (String key : headers.keySet()) {
            if (key != null && key.equalsIgnoreCase(targetKey)) {
                toRemove.add(key);
            }
        }
        for (String key : toRemove) {
            headers.remove(key);
        }
    }

    private static ChecksumVerifier.ChecksumSpec resolveEffectiveChecksum(ChecksumVerifier.ChecksumSpec explicit,
                                                                          DirectFileMetadata metadata) {
        if (explicit != null) {
            return explicit;
        }
        if (metadata != null && metadata.getServerDigest() != null && !metadata.getServerDigest().trim().isEmpty()) {
            try {
                return ChecksumVerifier.parseSpec(metadata.getServerDigest());
            } catch (IllegalArgumentException ignored) {
                return null;
            }
        }
        return null;
    }

    private static void writeFullyAt(FileChannel channel,
                                     byte[] data,
                                     int offset,
                                     int length,
                                     long position) throws IOException {
        ByteBuffer buf = ByteBuffer.wrap(data, offset, length);
        long pos = position;
        while (buf.hasRemaining()) {
            int written = channel.write(buf, pos);
            if (written <= 0) {
                throw new IOException("Failed to write bytes to output channel at position " + pos);
            }
            pos += written;
        }
    }

    private static void rollbackPartialBytes(AtomicLong totalDownloaded, long written) {
        if (written > 0L) {
            totalDownloaded.addAndGet(-written);
        }
    }

    private static void sleepWithFullJitter(int attempt, DownloadControl control) throws IOException {
        long capMs = Math.min(MAX_BACKOFF_MS, 500L * (1L << Math.min(10, Math.max(0, attempt - 1))));
        long jitterMs = ThreadLocalRandom.current().nextLong(Math.max(1L, capMs + 1L));
        long deadlineNs = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(jitterMs);
        while (true) {
            checkControl(control);
            long remNs = deadlineNs - System.nanoTime();
            if (remNs <= 0L) {
                return;
            }
            long sliceMs = Math.min(SLEEP_SLICE_MS, Math.max(1L, TimeUnit.NANOSECONDS.toMillis(remNs)));
            try {
                Thread.sleep(sliceMs);
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
                throw stopException(control);
            }
        }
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
                listener.onProgress(label, Math.max(0L, downloaded), total);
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

    private static void syncQuietly(FileOutputStream fos) {
        try {
            fos.getFD().sync();
        } catch (IOException ignored) {
        }
    }

    static void deleteWithRetry(File file) {
        if (file == null || !file.exists()) {
            return;
        }
        long[] waits = {20L, 40L, 80L};
        for (int i = 0; i <= waits.length; i++) {
            if (file.delete() || !file.exists()) {
                return;
            }
            if (i < waits.length) {
                try {
                    Thread.sleep(waits[i]);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    return;
                }
            }
        }
    }

    private static String stallTimeoutMsMessage(IOException e) {
        return e.getMessage() != null ? e.getMessage() : "stalled socket";
    }

    static boolean isGoogleVideoUrl(String url) {
        if (url == null) {
            return false;
        }
        String lower = url.toLowerCase(Locale.ROOT);
        return lower.contains(".googlevideo.com/");
    }

    static String appendRangeQuery(String url, long start, long end) {
        String cleaned = url.replaceAll("([?&])range=[^&]*&?", "$1");
        if (cleaned.endsWith("?") || cleaned.endsWith("&")) {
            cleaned = cleaned.substring(0, cleaned.length() - 1);
        }
        String sep = cleaned.contains("?") ? "&" : "?";
        return cleaned + sep + "range=" + start + "-" + end;
    }

    // Internal control-flow exceptions for safe mode switching & reset
    private static final class RemoteFileChangedException extends IOException {
        RemoteFileChangedException(String message) {
            super(message);
        }
    }

    private static final class RangeNotSupportedException extends IOException {
        RangeNotSupportedException(String message) {
            super(message);
        }
    }

    private static final class RangeResetRequiredException extends IOException {
        RangeResetRequiredException(String message) {
            super(message);
        }
    }
}
