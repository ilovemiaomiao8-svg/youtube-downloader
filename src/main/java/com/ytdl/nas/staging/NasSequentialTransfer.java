package com.ytdl.nas.staging;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.ytdl.download.ChecksumVerifier;
import com.ytdl.download.ConflictPolicy;
import com.ytdl.download.DownloadCancelledException;
import com.ytdl.download.DownloadControl;
import com.ytdl.download.DownloadPausedException;
import com.ytdl.nas.NasConfig;
import com.ytdl.util.FilenameSanitizer;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.AccessDeniedException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Stream;

/**
 * Controlled single-stream sequential writer from local fast staging storage to SMB/UNC/NAS
 * destinations, featuring:
 * <ul>
 *   <li>1–4 MB direct ByteBuffer streaming (default 2 MB, aligned with SMB2/3 Large MTU)</li>
 *   <li>Short temporary filenames ({@code .ytdl-nas-<shortId>.tmp}) immune to MAX_PATH & eCryptfs limits</li>
 *   <li>Safe resume after transient SMB disconnects via trailing 64 KB byte-equality verification</li>
 *   <li>Single {@code force(true)} flush at EOF + size / sampled / full SHA-256 verification</li>
 *   <li>5-stage backoff same-volume atomic rename to defeat Synology {@code synoindexd} / AV locks</li>
 *   <li>Manifest-backed resumable directory tree transfer with atomic folder promotion for BitTorrent</li>
 * </ul>
 */
public final class NasSequentialTransfer {

    public static final int TAIL_VERIFY_BYTES = 64 * 1024; // 64 KB
    public static final int SAMPLE_BLOCK_BYTES = 1024 * 1024; // 1 MB head/mid/tail sampling
    private static final long PROGRESS_THROTTLE_MS = 50L;

    private static final long[] DEFAULT_TRANSIENT_RETRY_BACKOFF_MS = {
            1_000L, 2_000L, 4_000L, 8_000L, 15_000L, 30_000L
    };
    private static final long[] DEFAULT_RENAME_RETRY_BACKOFF_MS = {
            50L, 150L, 300L, 600L, 1_200L
    };
    private static final String[] COMPOUND_EXTENSIONS = {
            ".tar.gz", ".tar.bz2", ".tar.xz", ".tar.zst", ".tar.lz4", ".user.js", ".d.ts"
    };
    private static final Object PROMOTE_LOCK = new Object();
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

    public interface TransferProgressListener {
        void onProgress(long transferredBytes, long totalBytes, double speedBytesPerSec, long etaSeconds);
    }

    public static final class TransferResult {
        private final Path finalPath;
        private final long bytesTransferred;
        private final boolean skipped;
        private final boolean resumed;

        public TransferResult(Path finalPath, long bytesTransferred, boolean skipped, boolean resumed) {
            this.finalPath = finalPath;
            this.bytesTransferred = bytesTransferred;
            this.skipped = skipped;
            this.resumed = resumed;
        }

        public Path getFinalPath() {
            return finalPath;
        }

        public long getBytesTransferred() {
            return bytesTransferred;
        }

        public boolean isSkipped() {
            return skipped;
        }

        public boolean isResumed() {
            return resumed;
        }
    }

    private final long[] transientRetryBackoffMs;
    private final long[] renameRetryBackoffMs;

    public NasSequentialTransfer() {
        this(DEFAULT_TRANSIENT_RETRY_BACKOFF_MS, DEFAULT_RENAME_RETRY_BACKOFF_MS);
    }

    public NasSequentialTransfer(long[] transientRetryBackoffMs, long[] renameRetryBackoffMs) {
        this.transientRetryBackoffMs = transientRetryBackoffMs != null
                ? Arrays.copyOf(transientRetryBackoffMs, transientRetryBackoffMs.length)
                : DEFAULT_TRANSIENT_RETRY_BACKOFF_MS;
        this.renameRetryBackoffMs = renameRetryBackoffMs != null
                ? Arrays.copyOf(renameRetryBackoffMs, renameRetryBackoffMs.length)
                : DEFAULT_RENAME_RETRY_BACKOFF_MS;
    }

    public static String buildShortTempFileName(String taskId) {
        return ".ytdl-nas-" + shortTaskId(taskId) + ".tmp";
    }

    public static String buildShortTempDirName(String taskId) {
        return ".ytdl-nas-tmp-" + shortTaskId(taskId);
    }

    private static String shortTaskId(String taskId) {
        if (taskId == null || taskId.trim().isEmpty()) {
            return "task0000";
        }
        String clean = taskId.replaceAll("[^a-zA-Z0-9]", "");
        if (clean.length() >= 8) {
            return clean.substring(0, 8).toLowerCase(Locale.ROOT);
        }
        return clean.isEmpty() ? "task0000" : clean.toLowerCase(Locale.ROOT);
    }

    /**
     * Transfers a completed local single file sequentially to {@code nasTargetDir} using a short
     * temporary file, verifies integrity, and atomically promotes it to {@code finalFileName}
     * according to {@code conflictPolicy}.
     */
    public TransferResult transferSingleFile(Path localFile,
                                             Path nasTargetDir,
                                             String finalFileName,
                                             String taskId,
                                             ConflictPolicy conflictPolicy,
                                             NasConfig.VerifyMode verifyMode,
                                             int bufferKB,
                                             boolean encryptedShareMode,
                                             DownloadControl control,
                                             TransferProgressListener listener) throws IOException {
        if (localFile == null || !Files.isRegularFile(localFile)) {
            throw new IOException("Local staged file does not exist: " + localFile);
        }
        if (nasTargetDir == null) {
            throw new IllegalArgumentException("nasTargetDir cannot be null");
        }
        DownloadControl ctrl = control != null ? control : DownloadControl.NONE;
        ConflictPolicy policy = conflictPolicy != null ? conflictPolicy : ConflictPolicy.AUTO_RENAME;
        NasConfig.VerifyMode verify = verifyMode != null ? verifyMode : NasConfig.VerifyMode.SIZE_ONLY;
        int bufBytes = clampBufferBytes(bufferKB);

        int byteLimit = encryptedShareMode
                ? FilenameSanitizer.MAX_SYNOLOGY_ECRYPTFS_BYTES
                : FilenameSanitizer.MAX_UTF8_COMPONENT_BYTES;
        String safeFinalName = FilenameSanitizer.sanitizePreservingExtension(
                finalFileName != null ? finalFileName : localFile.getFileName().toString(),
                nasTargetDir,
                "download",
                true,
                byteLimit);

        Files.createDirectories(nasTargetDir);
        Path desiredFinal = nasTargetDir.resolve(safeFinalName);
        if (policy == ConflictPolicy.SKIP && Files.exists(desiredFinal)) {
            return new TransferResult(desiredFinal, 0L, true, false);
        }

        long localSize = Files.size(localFile);
        Path nasTmp = nasTargetDir.resolve(buildShortTempFileName(taskId));
        boolean resumed = copyFileWithRetries(localFile, nasTmp, nasTargetDir, localSize, bufBytes,
                0L, localSize, ctrl, listener);

        verifyCopiedFile(localFile, nasTmp, localSize, verify, ctrl);
        Path promoted = promoteFileAtomically(nasTmp, nasTargetDir, safeFinalName, policy);
        if (listener != null) {
            listener.onProgress(localSize, localSize, 0.0, 0L);
        }
        return new TransferResult(promoted, localSize, false, resumed);
    }

    /**
     * Transfers a multi-file directory tree (e.g. BitTorrent output) sequentially to
     * {@code nasOutputDir} via a manifest-backed hidden temporary directory and performs a single
     * atomic directory promotion when all files are verified.
     */
    public TransferResult transferDirectoryTree(Path localRootDir,
                                                Path nasOutputDir,
                                                String rootFolderName,
                                                String taskId,
                                                Path manifestFile,
                                                ConflictPolicy conflictPolicy,
                                                NasConfig.VerifyMode verifyMode,
                                                int bufferKB,
                                                boolean encryptedShareMode,
                                                DownloadControl control,
                                                TransferProgressListener listener) throws IOException {
        if (localRootDir == null || !Files.isDirectory(localRootDir)) {
            throw new IOException("Local staged directory does not exist: " + localRootDir);
        }
        DownloadControl ctrl = control != null ? control : DownloadControl.NONE;
        ConflictPolicy policy = conflictPolicy != null ? conflictPolicy : ConflictPolicy.AUTO_RENAME;
        NasConfig.VerifyMode verify = verifyMode != null ? verifyMode : NasConfig.VerifyMode.SIZE_ONLY;
        int bufBytes = clampBufferBytes(bufferKB);

        int byteLimit = encryptedShareMode
                ? FilenameSanitizer.MAX_SYNOLOGY_ECRYPTFS_BYTES
                : FilenameSanitizer.MAX_UTF8_COMPONENT_BYTES;
        String safeRootName = FilenameSanitizer.sanitizePreservingExtension(
                rootFolderName != null ? rootFolderName : localRootDir.getFileName().toString(),
                nasOutputDir,
                "torrent",
                true,
                byteLimit);

        Files.createDirectories(nasOutputDir);
        Path desiredFinalDir = nasOutputDir.resolve(safeRootName);
        if (policy == ConflictPolicy.SKIP && Files.exists(desiredFinalDir)) {
            return new TransferResult(desiredFinalDir, 0L, true, false);
        }

        // Load or build manifest of valid payload files
        TransferManifest manifest = loadOrBuildManifest(localRootDir, manifestFile, encryptedShareMode);
        long grandTotal = 0L;
        long alreadyDoneBytes = 0L;
        boolean resumedAny = false;
        for (ManifestEntry e : manifest.entries) {
            grandTotal += e.size;
            if (e.done) {
                alreadyDoneBytes += e.size;
                resumedAny = true;
            }
        }

        Path nasTmpRoot = nasOutputDir.resolve(buildShortTempDirName(taskId));
        Files.createDirectories(nasTmpRoot);

        long completedBeforeCurrent = alreadyDoneBytes;
        for (ManifestEntry entry : manifest.entries) {
            checkControl(ctrl);
            Path srcFile = localRootDir.resolve(entry.sourceRelativePath);
            if (!Files.isRegularFile(srcFile)) {
                continue;
            }
            Path dstFile = resolveSanitizedTargetPath(nasTmpRoot, entry.sanitizedSegments);
            if (entry.done && Files.isRegularFile(dstFile) && Files.size(dstFile) == entry.size) {
                continue;
            }
            if (entry.done) {
                // Marked done in manifest but missing/size mismatch on NAS -> re-copy
                completedBeforeCurrent = Math.max(0L, completedBeforeCurrent - entry.size);
                entry.done = false;
            }
            Path dstParent = dstFile.getParent();
            if (dstParent != null) {
                Files.createDirectories(dstParent);
            }
            Path fileTmp = dstParent.resolve(".ytdl-f-" + shortTaskId(taskId) + ".tmp");
            boolean fileResumed = copyFileWithRetries(srcFile, fileTmp, nasOutputDir, entry.size, bufBytes,
                    completedBeforeCurrent, grandTotal, ctrl, listener);
            if (fileResumed) {
                resumedAny = true;
            }
            verifyCopiedFile(srcFile, fileTmp, entry.size, verify, ctrl);
            moveOnNasWithRetry(fileTmp, dstFile, true);

            entry.done = true;
            completedBeforeCurrent += entry.size;
            saveManifest(manifestFile, manifest);
            if (listener != null) {
                listener.onProgress(completedBeforeCurrent, grandTotal, 0.0, 0L);
            }
        }

        Path promotedDir = promoteDirectoryAtomically(nasTmpRoot, nasOutputDir, safeRootName, policy);
        if (listener != null) {
            listener.onProgress(grandTotal, grandTotal, 0.0, 0L);
        }
        return new TransferResult(promotedDir, grandTotal, false, resumedAny);
    }

    private boolean copyFileWithRetries(Path localFile,
                                        Path nasTmp,
                                        Path nasReachabilityDir,
                                        long localSize,
                                        int bufBytes,
                                        long baseProgressOffset,
                                        long totalProgressSize,
                                        DownloadControl control,
                                        TransferProgressListener listener) throws IOException {
        boolean resumedAny = false;
        int attempt = 0;
        while (true) {
            checkControl(control);
            try {
                boolean resumed = copySingleAttempt(localFile, nasTmp, localSize, bufBytes,
                        baseProgressOffset, totalProgressSize, control, listener);
                return resumedAny || resumed;
            } catch (DownloadPausedException e) {
                // Preserve .tmp for lossless resume
                throw e;
            } catch (DownloadCancelledException e) {
                deleteQuietly(nasTmp);
                throw e;
            } catch (IOException e) {
                if (control.isPaused()) {
                    throw new DownloadPausedException("NAS transfer paused");
                }
                if (control.isCancelled()) {
                    deleteQuietly(nasTmp);
                    throw new DownloadCancelledException("NAS transfer cancelled");
                }
                if (isNonRetryableIoError(e) || attempt >= transientRetryBackoffMs.length) {
                    throw e;
                }
                resumedAny = true;
                long delayMs = transientRetryBackoffMs[attempt++];
                sleepInterruptibly(delayMs, control);
                // Probe reachability quietly before reopening channels
                try {
                    Files.isDirectory(nasReachabilityDir);
                } catch (Exception ignored) {
                }
            }
        }
    }

    private boolean copySingleAttempt(Path localFile,
                                      Path nasTmp,
                                      long localSize,
                                      int bufBytes,
                                      long baseProgressOffset,
                                      long totalProgressSize,
                                      DownloadControl control,
                                      TransferProgressListener listener) throws IOException {
        long startOffset = 0L;
        boolean resumed = false;

        if (Files.isRegularFile(nasTmp)) {
            long existingLen = Files.size(nasTmp);
            if (existingLen > 0L && existingLen <= localSize) {
                if (verifyTailMatches(localFile, nasTmp, existingLen)) {
                    startOffset = existingLen;
                    resumed = true;
                } else {
                    // Tail mismatch (e.g. unflushed SMB cache on disconnect): rewind cleanly to 0
                    startOffset = 0L;
                }
            }
        }

        ByteBuffer buffer = ByteBuffer.allocateDirect(bufBytes);
        long copied = startOffset;
        long lastReportTimeMs = System.currentTimeMillis();
        long lastSpeedSampleMs = lastReportTimeMs;
        long lastSpeedBytes = copied;
        double emaSpeed = 0.0;

        if (listener != null) {
            listener.onProgress(baseProgressOffset + copied, totalProgressSize, 0.0, -1L);
        }

        try (FileChannel in = FileChannel.open(localFile, StandardOpenOption.READ);
             FileChannel out = FileChannel.open(nasTmp,
                     StandardOpenOption.CREATE, StandardOpenOption.WRITE)) {
            if (startOffset == 0L) {
                out.truncate(0L);
            } else {
                in.position(startOffset);
                out.position(startOffset);
            }

            while (copied < localSize) {
                checkControl(control);
                buffer.clear();
                int read = in.read(buffer);
                if (read < 0) {
                    break;
                }
                buffer.flip();
                while (buffer.hasRemaining()) {
                    checkControl(control);
                    int written = out.write(buffer);
                    if (written > 0) {
                        copied += written;
                    }
                }

                long now = System.currentTimeMillis();
                long speedDeltaMs = now - lastSpeedSampleMs;
                if (speedDeltaMs >= 200L) {
                    long deltaBytes = Math.max(0L, copied - lastSpeedBytes);
                    double instSpeed = (deltaBytes * 1000.0) / speedDeltaMs;
                    emaSpeed = emaSpeed <= 0.0 ? instSpeed : (0.3 * instSpeed + 0.7 * emaSpeed);
                    lastSpeedSampleMs = now;
                    lastSpeedBytes = copied;
                }
                if (listener != null && (now - lastReportTimeMs >= PROGRESS_THROTTLE_MS || copied >= localSize)) {
                    long overallDone = baseProgressOffset + copied;
                    long remaining = Math.max(0L, totalProgressSize - overallDone);
                    long eta = (emaSpeed > 1.0) ? (long) Math.ceil(remaining / emaSpeed) : -1L;
                    listener.onProgress(overallDone, totalProgressSize, emaSpeed, eta);
                    lastReportTimeMs = now;
                }
            }

            // Single fsync at EOF before close & atomic rename
            out.force(true);
        }

        return resumed;
    }

    /**
     * Verifies the trailing {@code min(64 KB, existingLen)} bytes of {@code nasTmp} against
     * {@code localFile} at the exact same offset to guarantee safe SMB resume.
     */
    static boolean verifyTailMatches(Path localFile, Path nasTmp, long existingLen) throws IOException {
        int checkLen = (int) Math.min(TAIL_VERIFY_BYTES, existingLen);
        if (checkLen <= 0) {
            return false;
        }
        long offset = existingLen - checkLen;
        byte[] localBuf = readExactSlice(localFile, offset, checkLen);
        byte[] nasBuf = readExactSlice(nasTmp, offset, checkLen);
        return localBuf != null && nasBuf != null && Arrays.equals(localBuf, nasBuf);
    }

    private static byte[] readExactSlice(Path file, long offset, int len) throws IOException {
        byte[] arr = new byte[len];
        ByteBuffer bb = ByteBuffer.wrap(arr);
        try (FileChannel ch = FileChannel.open(file, StandardOpenOption.READ)) {
            ch.position(offset);
            while (bb.hasRemaining()) {
                int r = ch.read(bb);
                if (r < 0) {
                    return null;
                }
            }
        }
        return arr;
    }

    private static void verifyCopiedFile(Path localFile,
                                         Path nasTmp,
                                         long expectedSize,
                                         NasConfig.VerifyMode verifyMode,
                                         DownloadControl control) throws IOException {
        long actualSize = Files.size(nasTmp);
        if (actualSize != expectedSize) {
            throw new IOException("NAS file size mismatch after transfer: expected "
                    + expectedSize + " bytes, got " + actualSize);
        }
        if (verifyMode == NasConfig.VerifyMode.SIZE_ONLY || expectedSize == 0L) {
            return;
        }
        if (verifyMode == NasConfig.VerifyMode.FULL_SHA256) {
            String localHash = ChecksumVerifier.computeFileHash(localFile, ChecksumVerifier.Algorithm.SHA256, control);
            String nasHash = ChecksumVerifier.computeFileHash(nasTmp, ChecksumVerifier.Algorithm.SHA256, control);
            if (!localHash.equalsIgnoreCase(nasHash)) {
                throw new IOException("NAS SHA-256 verification failed: expected " + localHash + ", got " + nasHash);
            }
            return;
        }
        if (verifyMode == NasConfig.VerifyMode.HEAD_TAIL_HASH) {
            String localSample = computeSampledSha256(localFile, expectedSize);
            String nasSample = computeSampledSha256(nasTmp, expectedSize);
            if (!localSample.equalsIgnoreCase(nasSample)) {
                throw new IOException("NAS sampled hash verification failed");
            }
        }
    }

    private static String computeSampledSha256(Path file, long fileSize) throws IOException {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            int block = (int) Math.min(SAMPLE_BLOCK_BYTES, fileSize);
            long[] offsets;
            if (fileSize <= (long) SAMPLE_BLOCK_BYTES * 3L) {
                offsets = new long[]{0L};
                block = (int) fileSize;
            } else {
                offsets = new long[]{0L, (fileSize - block) / 2L, fileSize - block};
            }
            for (long off : offsets) {
                byte[] slice = readExactSlice(file, off, block);
                if (slice == null) {
                    throw new IOException("Unexpected EOF while verifying " + file);
                }
                md.update(slice);
            }
            byte[] digest = md.digest();
            StringBuilder sb = new StringBuilder(64);
            for (byte b : digest) {
                sb.append(String.format(Locale.ROOT, "%02x", b & 0xFF));
            }
            return sb.toString();
        } catch (NoSuchAlgorithmException e) {
            throw new IOException("SHA-256 unavailable", e);
        }
    }

    private Path promoteFileAtomically(Path nasTmp,
                                       Path nasTargetDir,
                                       String safeFinalName,
                                       ConflictPolicy policy) throws IOException {
        synchronized (PROMOTE_LOCK) {
            if (policy == ConflictPolicy.OVERWRITE) {
                Path target = nasTargetDir.resolve(safeFinalName);
                moveOnNasWithRetry(nasTmp, target, true);
                return target;
            }
            if (policy == ConflictPolicy.SKIP) {
                Path target = nasTargetDir.resolve(safeFinalName);
                if (Files.exists(target)) {
                    deleteQuietly(nasTmp);
                    return target;
                }
                moveOnNasWithRetry(nasTmp, target, false);
                return target;
            }
            // AUTO_RENAME (and RESUME_IF_MATCH at promotion stage)
            String[] split = splitStemAndExtension(safeFinalName);
            String stem = split[0];
            String ext = split[1];
            for (int counter = 0; counter < 10_000; counter++) {
                String candidateName = (counter == 0)
                        ? safeFinalName
                        : (stem + " (" + counter + ")" + ext);
                Path candidate = nasTargetDir.resolve(candidateName);
                if (Files.exists(candidate)) {
                    continue;
                }
                try {
                    moveOnNasWithRetry(nasTmp, candidate, false);
                    return candidate;
                } catch (FileAlreadyExistsException race) {
                    // Another writer created the same file on the shared NAS; advance counter
                }
            }
            throw new IOException("Unable to allocate unique destination filename on NAS for " + safeFinalName);
        }
    }

    private Path promoteDirectoryAtomically(Path nasTmpRoot,
                                            Path nasOutputDir,
                                            String safeRootName,
                                            ConflictPolicy policy) throws IOException {
        synchronized (PROMOTE_LOCK) {
            if (policy == ConflictPolicy.OVERWRITE) {
                Path target = nasOutputDir.resolve(safeRootName);
                if (Files.exists(target)) {
                    NasStagingPipeline.deleteRecursivelyQuietly(target);
                }
                moveOnNasWithRetry(nasTmpRoot, target, true);
                return target;
            }
            for (int counter = 0; counter < 10_000; counter++) {
                String name = (counter == 0) ? safeRootName : (safeRootName + " (" + counter + ")");
                Path candidate = nasOutputDir.resolve(name);
                if (Files.exists(candidate)) {
                    continue;
                }
                try {
                    moveOnNasWithRetry(nasTmpRoot, candidate, false);
                    return candidate;
                } catch (FileAlreadyExistsException race) {
                    // Concurrent NAS writer collision; try next index
                }
            }
            throw new IOException("Unable to allocate unique directory name on NAS for " + safeRootName);
        }
    }

    /**
     * Same-volume SMB rename with 5-level backoff to survive transient Synology {@code synoindexd}
     * or Windows Defender file locks.
     */
    public void moveOnNasWithRetry(Path source, Path target, boolean replaceExisting) throws IOException {
        IOException lastError = null;
        for (int i = 0; i <= renameRetryBackoffMs.length; i++) {
            try {
                if (replaceExisting) {
                    try {
                        Files.move(source, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
                    } catch (AtomicMoveNotSupportedException e) {
                        Files.move(source, target, StandardCopyOption.REPLACE_EXISTING);
                    }
                } else {
                    try {
                        Files.move(source, target, StandardCopyOption.ATOMIC_MOVE);
                    } catch (AtomicMoveNotSupportedException e) {
                        Files.move(source, target);
                    }
                }
                return;
            } catch (FileAlreadyExistsException faee) {
                throw faee;
            } catch (IOException e) {
                lastError = e;
                if (i == renameRetryBackoffMs.length) {
                    break;
                }
                try {
                    Thread.sleep(renameRetryBackoffMs[i]);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    throw new IOException("Interrupted while retrying NAS rename", ie);
                }
            }
        }
        throw lastError != null ? lastError : new IOException("Failed to rename on NAS: " + source + " -> " + target);
    }

    private static TransferManifest loadOrBuildManifest(Path localRootDir,
                                                        Path manifestFile,
                                                        boolean encryptedShareMode) throws IOException {
        if (manifestFile != null && Files.isRegularFile(manifestFile)) {
            try {
                String json = new String(Files.readAllBytes(manifestFile), StandardCharsets.UTF_8);
                TransferManifest loaded = GSON.fromJson(json, TransferManifest.class);
                if (loaded != null && loaded.entries != null && !loaded.entries.isEmpty()) {
                    return loaded;
                }
            } catch (Exception ignored) {
            }
        }

        List<Path> regularFiles = new ArrayList<Path>();
        try (Stream<Path> walk = Files.walk(localRootDir)) {
            walk.filter(Files::isRegularFile).forEach(regularFiles::add);
        }
        regularFiles.sort(Comparator.comparing(p -> localRootDir.relativize(p).toString()));

        TransferManifest manifest = new TransferManifest();
        for (Path p : regularFiles) {
            Path rel = localRootDir.relativize(p);
            if (shouldSkipPayloadFile(rel)) {
                continue;
            }
            String relStr = rel.toString().replace('\\', '/');
            List<String> sanitized = FilenameSanitizer.sanitizeRelativePathSegmentsForNas(relStr, encryptedShareMode);
            if (sanitized.isEmpty()) {
                continue;
            }
            ManifestEntry entry = new ManifestEntry();
            entry.sourceRelativePath = relStr;
            entry.sanitizedSegments = sanitized;
            entry.size = Files.size(p);
            entry.done = false;
            manifest.entries.add(entry);
        }
        saveManifest(manifestFile, manifest);
        return manifest;
    }

    private static boolean shouldSkipPayloadFile(Path relativePath) {
        for (Path seg : relativePath) {
            String name = seg.toString();
            String lower = name.toLowerCase(Locale.ROOT);
            if (FilenameSanitizer.isSynologySystemEntry(name)
                    || ".pad".equals(lower)
                    || lower.endsWith(".parts")
                    || lower.startsWith(".ytdl")) {
                return true;
            }
        }
        return false;
    }

    private static Path resolveSanitizedTargetPath(Path root, List<String> segments) {
        Path current = root;
        for (String seg : segments) {
            current = current.resolve(seg);
        }
        Path normalizedRoot = root.toAbsolutePath().normalize();
        Path normalizedTarget = current.toAbsolutePath().normalize();
        if (!normalizedTarget.startsWith(normalizedRoot)) {
            throw new SecurityException("Blocked path traversal in NAS directory tree: " + segments);
        }
        return normalizedTarget;
    }

    private static void saveManifest(Path manifestFile, TransferManifest manifest) {
        if (manifestFile == null) {
            return;
        }
        try {
            Path parent = manifestFile.getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            Path tmp = manifestFile.resolveSibling(manifestFile.getFileName().toString() + ".tmp");
            Files.write(tmp, GSON.toJson(manifest).getBytes(StandardCharsets.UTF_8));
            try {
                Files.move(tmp, manifestFile, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (IOException e) {
                Files.move(tmp, manifestFile, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException ignored) {
        }
    }

    private static boolean isNonRetryableIoError(IOException e) {
        if (e instanceof AccessDeniedException) {
            return true;
        }
        String msg = e.getMessage() != null ? e.getMessage().toLowerCase(Locale.ROOT) : "";
        return msg.contains("no space left")
                || msg.contains("not enough space")
                || msg.contains("disk full")
                || msg.contains("空间不足");
    }

    private static void checkControl(DownloadControl control) throws IOException {
        if (control.isCancelled()) {
            throw new DownloadCancelledException("NAS transfer cancelled");
        }
        if (control.isPaused()) {
            throw new DownloadPausedException("NAS transfer paused");
        }
    }

    private static void sleepInterruptibly(long millis, DownloadControl control) throws IOException {
        long deadline = System.currentTimeMillis() + millis;
        while (System.currentTimeMillis() < deadline) {
            checkControl(control);
            long step = Math.min(100L, Math.max(1L, deadline - System.currentTimeMillis()));
            try {
                Thread.sleep(step);
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
                if (control.isPaused()) {
                    throw new DownloadPausedException("NAS transfer paused");
                }
                throw new DownloadCancelledException("NAS transfer interrupted");
            }
        }
    }

    private static int clampBufferBytes(int bufferKB) {
        int kb = Math.max(NasConfig.MIN_TRANSFER_BUFFER_KB,
                Math.min(NasConfig.MAX_TRANSFER_BUFFER_KB,
                        bufferKB > 0 ? bufferKB : NasConfig.DEFAULT_TRANSFER_BUFFER_KB));
        return kb * 1024;
    }

    private static String[] splitStemAndExtension(String filename) {
        String lower = filename.toLowerCase(Locale.ROOT);
        for (String compound : COMPOUND_EXTENSIONS) {
            if (lower.endsWith(compound) && filename.length() > compound.length()) {
                int cut = filename.length() - compound.length();
                return new String[]{filename.substring(0, cut), filename.substring(cut)};
            }
        }
        int dot = filename.lastIndexOf('.');
        if (dot > 0 && dot < filename.length() - 1) {
            return new String[]{filename.substring(0, dot), filename.substring(dot)};
        }
        return new String[]{filename, ""};
    }

    private static void deleteQuietly(Path p) {
        if (p != null) {
            try {
                Files.deleteIfExists(p);
            } catch (Exception ignored) {
            }
        }
    }

    static final class TransferManifest {
        List<ManifestEntry> entries = new ArrayList<ManifestEntry>();
    }

    static final class ManifestEntry {
        String sourceRelativePath;
        List<String> sanitizedSegments;
        long size;
        boolean done;
    }
}
