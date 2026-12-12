package com.ytdl.download;

import com.ytdl.net.DirectFileMetadata;
import com.ytdl.net.DirectFileProbe;
import com.ytdl.net.HttpHelper;
import com.ytdl.net.HttpStatusException;
import com.ytdl.util.FilenameSanitizer;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.locks.ReentrantLock;

/**
 * Facade service for generic HTTP/HTTPS direct file downloads.
 *
 * <p>Coordinates metadata probing ({@link DirectFileProbe}), safe output path resolution and
 * atomic {@link ConflictPolicy} claiming, disk space pre-checks, multi-threaded resumable
 * downloading ({@link ChunkedDownloader#downloadDirect}), expired signed URL verification and
 * resume refresh, and partial file cleanup.</p>
 */
public final class DirectFileService {

    private static final int MAX_AUTO_RENAME_ATTEMPTS = 9999;
    private static final int HEAD_COMPARE_BYTES = 4096;
    private static final String[] COMPOUND_EXTENSIONS = {
            ".tar.gz", ".tar.bz2", ".tar.xz", ".tar.zst", ".tar.lz", ".tar.lz4", ".user.js"
    };

    /** Process-wide short lock serializing atomic filename conflict claiming across concurrent tasks. */
    private static final ReentrantLock FILE_CLAIM_LOCK = new ReentrantLock();

    private final HttpHelper http;
    private final DirectFileProbe probe;
    private final ChunkedDownloader downloader;
    private final TokenBucketRateLimiter globalRateLimiter;

    public DirectFileService(HttpHelper http, int threads) {
        this(http, threads, -1L, null);
    }

    public DirectFileService(HttpHelper http,
                             int threads,
                             long chunkSizeOverride,
                             TokenBucketRateLimiter globalRateLimiter) {
        if (http == null) {
            throw new IllegalArgumentException("HttpHelper cannot be null");
        }
        this.http = http;
        this.probe = new DirectFileProbe(http);
        this.downloader = new ChunkedDownloader(http, threads, chunkSizeOverride);
        this.globalRateLimiter = globalRateLimiter;
    }

    public HttpHelper getHttpHelper() {
        return http;
    }

    public TokenBucketRateLimiter getGlobalRateLimiter() {
        return globalRateLimiter;
    }

    /**
     * Probes a direct file URL for size, Range support, filename, MIME, validators, and digest.
     */
    public DirectFileMetadata probe(String url, Map<String, String> headers) throws IOException {
        return probe.probe(url, headers);
    }

    public DirectFileMetadata probe(String url, Map<String, String> headers, Path cookieFile) throws IOException {
        return probe.probe(url, headers, cookieFile);
    }

    /**
     * Resolves an output target path from a user-supplied file or directory path and applies the
     * requested {@link ConflictPolicy} atomically to prevent concurrent same-name races.
     *
     * <p>Directory detection follows explicit filesystem/syntax rules: {@code outputOrDir} is treated
     * as a directory iff it already exists as a directory or {@code rawOutputArg} ends with
     * {@code '/'} or {@code '\\'}; otherwise it is treated as an explicit target file path.</p>
     */
    public ResolvedTarget resolveTargetPath(Path outputOrDir,
                                            String rawOutputArg,
                                            DirectFileMetadata metadata,
                                            ConflictPolicy policy) throws IOException {
        if (outputOrDir == null) {
            throw new IllegalArgumentException("outputOrDir cannot be null");
        }
        ConflictPolicy effectivePolicy = policy != null ? policy : ConflictPolicy.AUTO_RENAME;

        boolean isDir = Files.isDirectory(outputOrDir)
                || (rawOutputArg != null && (rawOutputArg.endsWith("/") || rawOutputArg.endsWith("\\")));

        Path baseCandidate;
        if (isDir) {
            Path dir = outputOrDir.toAbsolutePath().normalize();
            Files.createDirectories(dir);
            String suggested = metadata != null ? metadata.getSuggestedFilename() : null;
            baseCandidate = FilenameSanitizer.resolveSafeChildPath(dir, suggested, "download");
        } else {
            baseCandidate = outputOrDir.toAbsolutePath().normalize();
            Path parent = baseCandidate.getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
        }

        return claimTargetWithPolicy(baseCandidate, metadata, effectivePolicy);
    }

    /**
     * Resolves a safe child target inside {@code downloadDir} using {@code rawFilename} and applies
     * the requested {@link ConflictPolicy} atomically.
     */
    public ResolvedTarget resolveTargetInDirectory(Path downloadDir,
                                                   String rawFilename,
                                                   DirectFileMetadata metadata,
                                                   ConflictPolicy policy) throws IOException {
        if (downloadDir == null) {
            throw new IllegalArgumentException("downloadDir cannot be null");
        }
        Path dir = downloadDir.toAbsolutePath().normalize();
        Files.createDirectories(dir);
        String nameToUse = (rawFilename != null && !rawFilename.trim().isEmpty())
                ? rawFilename
                : (metadata != null ? metadata.getSuggestedFilename() : "download");
        Path baseCandidate = FilenameSanitizer.resolveSafeChildPath(dir, nameToUse, "download");
        return claimTargetWithPolicy(baseCandidate, metadata, policy != null ? policy : ConflictPolicy.AUTO_RENAME);
    }

    /**
     * Executes a full direct download: probes metadata if not supplied, resolves conflicts per
     * {@link ConflictPolicy}, verifies disk space, downloads with resume/retry/rate-limit/checksum,
     * and returns a structured {@link DirectDownloadResult}.
     */
    public DirectDownloadResult download(DirectDownloadRequest request,
                                         ProgressListener listener,
                                         DownloadControl control) throws IOException {
        return download(request, null, listener, control);
    }

    /**
     * Executes a direct download with an optional {@code rawOutputArg} hint for directory detection
     * (e.g. CLI {@code -o /path/to/dir/}).
     */
    public DirectDownloadResult download(DirectDownloadRequest request,
                                         String rawOutputArg,
                                         ProgressListener listener,
                                         DownloadControl control) throws IOException {
        if (request == null) {
            throw new IllegalArgumentException("DirectDownloadRequest cannot be null");
        }
        if (request.getOutputFile() == null) {
            throw new IllegalArgumentException("DirectDownloadRequest.outputFile cannot be null");
        }
        DownloadControl ctrl = control != null ? control : DownloadControl.NONE;

        DirectFileMetadata metadata = request.getMetadata();
        if (metadata == null) {
            checkControl(ctrl);
            metadata = probe.probe(request.getUrl(), request.getHeaders(), request.getCookieFile());
        }

        ResolvedTarget resolved = resolveTargetPath(
                request.getOutputFile().toPath(),
                rawOutputArg,
                metadata,
                request.getConflictPolicy());

        if (resolved.isSkipped()) {
            long existingSize = Files.isRegularFile(resolved.getTargetPath())
                    ? Files.size(resolved.getTargetPath())
                    : 0L;
            return new DirectDownloadResult(resolved.getTargetFile(), metadata, existingSize, true, false);
        }

        TokenBucketRateLimiter effectiveGlobal = request.getGlobalRateLimiter() != null
                ? request.getGlobalRateLimiter()
                : this.globalRateLimiter;

        String resolvedLabel = request.getLabel();
        if (resolvedLabel == null
                || (request.getOutputFile() != null
                && resolvedLabel.equals(request.getOutputFile().getName())
                && !resolved.getTargetFile().equals(request.getOutputFile()))) {
            resolvedLabel = resolved.getTargetFile().getName();
        }

        DirectDownloadRequest effectiveRequest = request.toBuilder()
                .outputFile(resolved.getTargetFile())
                .metadata(metadata)
                .label(resolvedLabel)
                .globalRateLimiter(effectiveGlobal)
                .build();

        try {
            DirectFileMetadata finalMetadata = downloader.downloadDirect(effectiveRequest, listener, ctrl);
            long finalSize = resolved.getTargetFile().isFile() ? resolved.getTargetFile().length() : 0L;
            return new DirectDownloadResult(
                    resolved.getTargetFile(),
                    finalMetadata,
                    finalSize,
                    false,
                    resolved.isResuming());
        } catch (InsufficientDiskSpaceException | IllegalArgumentException e) {
            // If we created an empty 0-byte .part placeholder before preflight failed, remove it cleanly
            if (resolved.isCreatedPlaceholder()) {
                File partFile = partFileFor(resolved.getTargetPath()).toFile();
                if (partFile.isFile() && partFile.length() == 0L
                        && !ResumeCheckpoint.metaFileForPart(partFile).exists()) {
                    ChunkedDownloader.deleteWithRetry(partFile);
                }
            }
            throw e;
        }
    }

    /**
     * Validates a refreshed download URL (after an expired {@code 401}/{@code 403} pause) against
     * the existing {@code .part} and {@code .part.meta} files, updating the checkpoint URLs so
     * downloading can resume safely without redownloading already-completed chunks.
     *
     * <p>Validation rules:
     * <ol>
     *   <li>Remote {@code Content-Length} must be known and strictly equal to the existing checkpoint totalLength.</li>
     *   <li>If both local checkpoint and refreshed metadata have a strong ETag, they must match.</li>
     *   <li>Otherwise, if the existing {@code .part} already has the beginning of the file (chunk 0
     *       completed or non-empty single-stream prefix), fetches {@code bytes=0-4095} from the new
     *       URL and verifies a byte-for-byte match against {@code .part}.</li>
     * </ol></p>
     */
    public DirectFileMetadata verifyAndRefreshExpiredUrl(File targetFile,
                                                         String newUrl,
                                                         Map<String, String> headers,
                                                         Path cookieFile) throws IOException {
        if (targetFile == null) {
            throw new IllegalArgumentException("targetFile cannot be null");
        }
        if (newUrl == null || newUrl.trim().isEmpty()) {
            throw new IllegalArgumentException("newUrl cannot be empty");
        }

        File partFile = new File(targetFile.getAbsolutePath() + ".part");
        if (!partFile.isFile()) {
            throw new IOException("No partial download file found to resume: " + partFile.getAbsolutePath());
        }

        ResumeCheckpoint checkpoint = ResumeCheckpoint.loadExisting(partFile);
        DirectFileMetadata newMeta = probe.probe(newUrl.trim(), headers, cookieFile);
        if (!newMeta.isKnownLength()) {
            throw new IOException("Refreshed URL does not report a known Content-Length; cannot safely verify resume");
        }

        if (checkpoint != null) {
            if (checkpoint.getTotalLength() != newMeta.getContentLength()) {
                throw new IOException("Refreshed URL size (" + newMeta.getContentLength()
                        + ") does not match existing partial download size (" + checkpoint.getTotalLength() + ")");
            }

            boolean localStrongEtag = hasText(checkpoint.getEtag()) && !checkpoint.isEtagWeak();
            boolean remoteStrongEtag = hasText(newMeta.getEtag()) && !newMeta.isEtagWeak();

            if (localStrongEtag && remoteStrongEtag) {
                if (!checkpoint.getEtag().equals(newMeta.getEtag())) {
                    throw new IOException("Refreshed URL ETag (" + newMeta.getEtag()
                            + ") does not match existing download ETag (" + checkpoint.getEtag() + ")");
                }
            } else {
                // No strong ETag pair available: verify leading 4KB bytes if chunk 0 or prefix is present on disk
                boolean hasValidPrefixOnDisk = (checkpoint.getTotalChunks() > 0 && checkpoint.isChunkCompleted(0))
                        || (checkpoint.getTotalChunks() <= 1 && partFile.length() > 0L);
                if (hasValidPrefixOnDisk && newMeta.getContentLength() > 0L) {
                    int compareLen = (int) Math.min(HEAD_COMPARE_BYTES,
                            Math.min(partFile.length(), newMeta.getContentLength()));
                    verifyLeadingBytesMatch(partFile.toPath(), newMeta.getFinalUrl(), headers, cookieFile, compareLen);
                }
            }

            checkpoint.updateUrls(newUrl.trim(), newMeta.getFinalUrl());
            checkpoint.save();
        } else {
            // Single-stream without checkpoint sidecar: verify leading bytes against existing .part
            if (partFile.length() > newMeta.getContentLength()) {
                throw new IOException("Existing partial file (" + partFile.length()
                        + ") is larger than refreshed URL size (" + newMeta.getContentLength() + ")");
            }
            if (partFile.length() > 0L && newMeta.getContentLength() > 0L) {
                int compareLen = (int) Math.min(HEAD_COMPARE_BYTES, partFile.length());
                verifyLeadingBytesMatch(partFile.toPath(), newMeta.getFinalUrl(), headers, cookieFile, compareLen);
            }
        }

        return newMeta;
    }

    /**
     * Verifies disk space availability on the file store containing {@code directory}.
     */
    public static void checkDiskSpace(Path directory, long neededBytes, long reserveBytes) throws IOException {
        ChunkedDownloader.ensureSufficientDiskSpace(directory, neededBytes, reserveBytes);
    }

    /**
     * Deletes any {@code .part}, {@code .part.meta}, and {@code .part.meta.tmp} files for {@code targetFile}.
     */
    public static void cleanupResumeFiles(File targetFile) {
        ChunkedDownloader.cleanupResumeFiles(targetFile);
    }

    // =========================================================================
    // Internal Conflict Claiming & Prefix Verification
    // =========================================================================

    private static ResolvedTarget claimTargetWithPolicy(Path baseCandidate,
                                                        DirectFileMetadata metadata,
                                                        ConflictPolicy policy) throws IOException {
        FILE_CLAIM_LOCK.lock();
        try {
            Path basePart = partFileFor(baseCandidate);

            if (policy == ConflictPolicy.SKIP) {
                if (Files.exists(baseCandidate)) {
                    return new ResolvedTarget(baseCandidate, true, false, false);
                }
                boolean created = tryCreateEmptyPlaceholder(basePart);
                return new ResolvedTarget(baseCandidate, false, false, created);
            }

            if (policy == ConflictPolicy.OVERWRITE) {
                // Keep any existing final file untouched until atomic replace at completion
                boolean created = tryCreateEmptyPlaceholder(basePart);
                return new ResolvedTarget(baseCandidate, false, false, created);
            }

            if (policy == ConflictPolicy.RESUME_IF_MATCH) {
                if (!Files.exists(baseCandidate)) {
                    if (Files.exists(basePart)) {
                        ResumeCheckpoint existing = ResumeCheckpoint.loadExisting(basePart.toFile());
                        if (existing != null) {
                            boolean compatible = (metadata == null) || existing.isCompatibleWith(metadata);
                            if (compatible) {
                                return new ResolvedTarget(baseCandidate, false, true, false);
                            }
                            // Metadata changed -> still reuse target path (downloadDirect Stage A will reset)
                            return new ResolvedTarget(baseCandidate, false, false, false);
                        }
                        // Single-stream .part without .meta (or 0-byte placeholder)
                        return new ResolvedTarget(baseCandidate, false, Files.size(basePart) > 0L, false);
                    }
                    boolean created = tryCreateEmptyPlaceholder(basePart);
                    return new ResolvedTarget(baseCandidate, false, false, created);
                }
                // Target file already exists in full -> fall through to AUTO_RENAME to avoid overwriting
            }

            // AUTO_RENAME: atomically find and claim a free (target, .part) pair via CREATE_NEW
            Path parent = baseCandidate.getParent();
            String fileName = baseCandidate.getFileName().toString();
            String[] split = splitStemAndExtension(fileName);
            String stem = split[0];
            String ext = split[1];

            for (int attempt = 0; attempt <= MAX_AUTO_RENAME_ATTEMPTS; attempt++) {
                String candidateName = (attempt == 0) ? fileName : (stem + " (" + attempt + ")" + ext);
                Path candidatePath = parent != null ? parent.resolve(candidateName) : baseCandidate.resolveSibling(candidateName);
                Path partPath = partFileFor(candidatePath);

                if (Files.exists(candidatePath) || Files.exists(partPath)) {
                    continue;
                }
                try {
                    Files.createFile(partPath);
                    if (Files.exists(candidatePath)) {
                        Files.deleteIfExists(partPath);
                        continue;
                    }
                    return new ResolvedTarget(candidatePath, false, false, true);
                } catch (FileAlreadyExistsException ignored) {
                    // Another process claimed this slot concurrently; try next suffix
                }
            }

            // Fallback after 9999 collisions: timestamp suffix
            String tsName = stem + "_" + System.currentTimeMillis() + ext;
            Path tsPath = parent != null ? parent.resolve(tsName) : baseCandidate.resolveSibling(tsName);
            Path tsPart = partFileFor(tsPath);
            boolean created = tryCreateEmptyPlaceholder(tsPart);
            return new ResolvedTarget(tsPath, false, false, created);
        } finally {
            FILE_CLAIM_LOCK.unlock();
        }
    }

    private static boolean tryCreateEmptyPlaceholder(Path partPath) throws IOException {
        if (Files.exists(partPath)) {
            return false;
        }
        try {
            Files.createFile(partPath);
            return true;
        } catch (FileAlreadyExistsException e) {
            return false;
        }
    }

    private void verifyLeadingBytesMatch(Path partPath,
                                         String remoteUrl,
                                         Map<String, String> headers,
                                         Path cookieFile,
                                         int compareLen) throws IOException {
        byte[] localHead = readLocalPrefix(partPath, compareLen);

        Map<String, String> reqHeaders = new LinkedHashMap<String, String>();
        if (headers != null) {
            reqHeaders.putAll(headers);
        }
        reqHeaders.put("Range", "bytes=0-" + (compareLen - 1));
        reqHeaders.put("Accept-Encoding", "identity");

        byte[] remoteHead;
        try (HttpHelper.OpenedConnection opened = http.openRequest("GET", remoteUrl, reqHeaders, cookieFile)) {
            HttpURLConnection conn = opened.getConnection();
            int status = opened.getStatusCode();
            if (status != 206 && status != 200) {
                String snippet = HttpHelper.drainErrorStreamSnippet(conn);
                throw new HttpStatusException(status, opened.getFinalUrl(), conn.getHeaderFields(), snippet);
            }
            try (InputStream in = conn.getInputStream()) {
                remoteHead = readUpTo(in, compareLen);
            }
        }

        if (remoteHead.length != compareLen || !Arrays.equals(localHead, remoteHead)) {
            throw new IOException("Refreshed URL content does not match existing partial download (first "
                    + compareLen + " bytes differ)");
        }
    }

    private static byte[] readLocalPrefix(Path partPath, int length) throws IOException {
        byte[] buf = new byte[length];
        ByteBuffer bb = ByteBuffer.wrap(buf);
        try (FileChannel ch = FileChannel.open(partPath, StandardOpenOption.READ)) {
            while (bb.hasRemaining()) {
                int n = ch.read(bb);
                if (n < 0) {
                    throw new IOException("Partial file shorter than expected prefix length " + length);
                }
            }
        }
        return buf;
    }

    private static byte[] readUpTo(InputStream in, int length) throws IOException {
        ByteArrayOutputStream baos = new ByteArrayOutputStream(length);
        byte[] buf = new byte[Math.min(4096, length)];
        int remaining = length;
        while (remaining > 0) {
            int n = in.read(buf, 0, Math.min(buf.length, remaining));
            if (n < 0) {
                break;
            }
            baos.write(buf, 0, n);
            remaining -= n;
        }
        return baos.toByteArray();
    }

    static String[] splitStemAndExtension(String filename) {
        String lower = filename.toLowerCase(Locale.ROOT);
        for (String compound : COMPOUND_EXTENSIONS) {
            if (lower.endsWith(compound) && filename.length() > compound.length()) {
                int cut = filename.length() - compound.length();
                return new String[]{filename.substring(0, cut), filename.substring(cut)};
            }
        }
        int dot = filename.lastIndexOf('.');
        if (dot > 0 && dot < filename.length() - 1) {
            String ext = filename.substring(dot);
            if (ext.length() <= 16 && ext.indexOf(' ') < 0) {
                return new String[]{filename.substring(0, dot), ext};
            }
        }
        return new String[]{filename, ""};
    }

    private static Path partFileFor(Path targetPath) {
        return targetPath.resolveSibling(targetPath.getFileName().toString() + ".part");
    }

    private static boolean hasText(String s) {
        return s != null && !s.trim().isEmpty();
    }

    private static void checkControl(DownloadControl control) throws IOException {
        if (control.isCancelled()) {
            throw new DownloadCancelledException();
        }
        if (control.isPaused()) {
            throw new DownloadPausedException();
        }
    }

    // =========================================================================
    // Result Types
    // =========================================================================

    public static final class ResolvedTarget {
        private final Path targetPath;
        private final boolean skipped;
        private final boolean resuming;
        private final boolean createdPlaceholder;

        public ResolvedTarget(Path targetPath, boolean skipped, boolean resuming, boolean createdPlaceholder) {
            this.targetPath = targetPath;
            this.skipped = skipped;
            this.resuming = resuming;
            this.createdPlaceholder = createdPlaceholder;
        }

        public Path getTargetPath() {
            return targetPath;
        }

        public File getTargetFile() {
            return targetPath.toFile();
        }

        public boolean isSkipped() {
            return skipped;
        }

        public boolean isResuming() {
            return resuming;
        }

        boolean isCreatedPlaceholder() {
            return createdPlaceholder;
        }
    }

    public static final class DirectDownloadResult {
        private final File outputFile;
        private final DirectFileMetadata metadata;
        private final long bytesDownloaded;
        private final boolean skipped;
        private final boolean resumed;

        public DirectDownloadResult(File outputFile,
                                    DirectFileMetadata metadata,
                                    long bytesDownloaded,
                                    boolean skipped,
                                    boolean resumed) {
            this.outputFile = outputFile;
            this.metadata = metadata;
            this.bytesDownloaded = bytesDownloaded;
            this.skipped = skipped;
            this.resumed = resumed;
        }

        public File getOutputFile() {
            return outputFile;
        }

        public DirectFileMetadata getMetadata() {
            return metadata;
        }

        public long getBytesDownloaded() {
            return bytesDownloaded;
        }

        public boolean isSkipped() {
            return skipped;
        }

        public boolean isResumed() {
            return resumed;
        }
    }
}
