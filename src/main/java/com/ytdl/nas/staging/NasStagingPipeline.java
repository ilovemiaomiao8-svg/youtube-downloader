package com.ytdl.nas.staging;

import com.ytdl.download.ConflictPolicy;
import com.ytdl.download.DownloadCancelledException;
import com.ytdl.download.DownloadControl;
import com.ytdl.download.DownloadPausedException;
import com.ytdl.download.InsufficientDiskSpaceException;
import com.ytdl.nas.NasConfig;

import java.io.IOException;
import java.nio.file.FileStore;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.Set;
import java.util.concurrent.Semaphore;
import java.util.function.Consumer;
import java.util.stream.Stream;

/**
 * Coordinates Stage 0–3 of the Local Staging -> Sequential Transfer -> Atomic Promote pipeline
 * for SMB/UNC/NAS targets:
 * <ul>
 *   <li>Classifies targets via {@link StorageTargetClassifier}</li>
 *   <li>Performs dual-end {@link FileStore#getUsableSpace()} preflight checks</li>
 *   <li>Serializes concurrent NAS writes via a fair {@link Semaphore} (default 1, max 2)</li>
 *   <li>Delegates single-file and multi-file directory transfers to {@link NasSequentialTransfer}</li>
 *   <li>Provides safe staging directory cleanup and 24-hour orphan staging GC</li>
 * </ul>
 */
public final class NasStagingPipeline {

    public static final long DEFAULT_RESERVE_BYTES = 256L * 1024L * 1024L; // 256 MB safety headroom
    public static final long DEFAULT_ORPHAN_MAX_AGE_MS = 24L * 60L * 60L * 1000L; // 24 hours

    private final StorageTargetClassifier classifier;
    private final NasSequentialTransfer transfer;
    private volatile int maxConcurrentTransfers;
    private volatile Semaphore transferSemaphore;

    public NasStagingPipeline() {
        this(new StorageTargetClassifier(), new NasSequentialTransfer(), 1);
    }

    public NasStagingPipeline(StorageTargetClassifier classifier,
                              NasSequentialTransfer transfer,
                              int maxConcurrentTransfers) {
        this.classifier = classifier != null ? classifier : new StorageTargetClassifier();
        this.transfer = transfer != null ? transfer : new NasSequentialTransfer();
        this.maxConcurrentTransfers = Math.max(1, Math.min(2, maxConcurrentTransfers));
        this.transferSemaphore = new Semaphore(this.maxConcurrentTransfers, true);
    }

    public StorageTargetClassifier getClassifier() {
        return classifier;
    }

    public NasSequentialTransfer getTransfer() {
        return transfer;
    }

    public synchronized void updateMaxConcurrentTransfers(int newMax) {
        int clamped = Math.max(1, Math.min(2, newMax));
        if (clamped != this.maxConcurrentTransfers) {
            this.maxConcurrentTransfers = clamped;
            this.transferSemaphore = new Semaphore(clamped, true);
        }
    }

    public StorageTargetClassifier.Classification classify(String targetPath, NasConfig nasConfig) {
        return classifier.classify(targetPath, nasConfig);
    }

    public Path resolveTaskStagingDir(NasConfig nasConfig, String taskId) {
        Path root = (nasConfig != null ? nasConfig : new NasConfig()).resolveLocalStagingDir();
        String safeId = (taskId != null && !taskId.trim().isEmpty())
                ? taskId.replaceAll("[^a-zA-Z0-9_-]", "_")
                : ("task_" + System.currentTimeMillis());
        return root.resolve(safeId).toAbsolutePath().normalize();
    }

    /**
     * Preflight disk space check on BOTH the local staging volume and the NAS target volume.
     *
     * @param localStagingDir   local staging directory (or its parent if not yet created)
     * @param localRequiredBytes estimated peak bytes needed on local staging (use 2.05x for muxed streams)
     * @param nasTargetDir      final NAS directory
     * @param nasRequiredBytes  estimated final bytes needed on NAS
     * @param warningSink       optional logger for non-fatal quota/probe warnings
     */
    public void checkDualDiskSpace(Path localStagingDir,
                                   long localRequiredBytes,
                                   Path nasTargetDir,
                                   long nasRequiredBytes,
                                   Consumer<String> warningSink) throws InsufficientDiskSpaceException {
        if (localRequiredBytes > 0L && localStagingDir != null) {
            long localUsable = queryUsableSpace(localStagingDir);
            long needed = localRequiredBytes + DEFAULT_RESERVE_BYTES;
            if (localUsable >= 0L && localUsable < needed) {
                throw new InsufficientDiskSpaceException(needed, localUsable, localStagingDir);
            }
        }
        if (nasRequiredBytes > 0L && nasTargetDir != null) {
            long nasUsable = queryUsableSpace(nasTargetDir);
            if (nasUsable < 0L) {
                if (warningSink != null) {
                    warningSink.accept("无法预先查询 NAS 目录剩余空间，将在写入阶段按实际磁盘情况处理: " + nasTargetDir);
                }
            } else {
                long needed = nasRequiredBytes + DEFAULT_RESERVE_BYTES;
                if (nasUsable < needed) {
                    throw new InsufficientDiskSpaceException(needed, nasUsable, nasTargetDir);
                }
            }
        }
    }

    /**
     * Acquires the global NAS transfer semaphore (respecting pause/cancel while waiting), transfers
     * either a single file or a multi-file directory tree to the NAS destination, and releases the permit.
     */
    public NasSequentialTransfer.TransferResult deliverPayloadToNas(
            Path stagedPayload,
            Path nasTargetDir,
            String finalName,
            String taskId,
            Path manifestFile,
            ConflictPolicy conflictPolicy,
            NasConfig nasConfig,
            DownloadControl control,
            NasSequentialTransfer.TransferProgressListener listener) throws IOException {
        NasConfig cfg = nasConfig != null ? nasConfig : new NasConfig();
        DownloadControl ctrl = control != null ? control : DownloadControl.NONE;

        Semaphore sem = this.transferSemaphore;
        boolean acquired = false;
        try {
            while (!acquired) {
                if (ctrl.isCancelled()) {
                    throw new DownloadCancelledException("NAS transfer cancelled while waiting in queue");
                }
                if (ctrl.isPaused()) {
                    throw new DownloadPausedException("NAS transfer paused while waiting in queue");
                }
                try {
                    acquired = sem.tryAcquire(100L, java.util.concurrent.TimeUnit.MILLISECONDS);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    if (ctrl.isPaused()) {
                        throw new DownloadPausedException("NAS transfer paused");
                    }
                    throw new DownloadCancelledException("NAS transfer interrupted");
                }
            }

            if (Files.isDirectory(stagedPayload)) {
                return transfer.transferDirectoryTree(
                        stagedPayload,
                        nasTargetDir,
                        finalName,
                        taskId,
                        manifestFile,
                        conflictPolicy,
                        cfg.getVerifyAfterNasTransfer(),
                        cfg.getNasTransferBufferKB(),
                        cfg.isSynologyEncryptedMode(),
                        ctrl,
                        listener);
            } else {
                return transfer.transferSingleFile(
                        stagedPayload,
                        nasTargetDir,
                        finalName,
                        taskId,
                        conflictPolicy,
                        cfg.getVerifyAfterNasTransfer(),
                        cfg.getNasTransferBufferKB(),
                        cfg.isSynologyEncryptedMode(),
                        ctrl,
                        listener);
            }
        } finally {
            if (acquired) {
                sem.release();
            }
        }
    }

    /**
     * Cleans up any temporary NAS staging artifact ({@code .ytdl-nas-<shortId>.tmp} or
     * {@code .ytdl-nas-tmp-<shortId>/}) left in {@code nasTargetDir} when a task is removed.
     */
    public static void cleanupNasTempArtifacts(Path nasTargetDir, String taskId) {
        if (nasTargetDir == null || taskId == null || taskId.trim().isEmpty()) {
            return;
        }
        try {
            Path tmpFile = nasTargetDir.resolve(NasSequentialTransfer.buildShortTempFileName(taskId));
            Files.deleteIfExists(tmpFile);
        } catch (Exception ignored) {
        }
        try {
            Path tmpDir = nasTargetDir.resolve(NasSequentialTransfer.buildShortTempDirName(taskId));
            if (Files.exists(tmpDir)) {
                deleteRecursivelyQuietly(tmpDir);
            }
        } catch (Exception ignored) {
        }
    }

    /**
     * Startup garbage collector: removes orphaned subdirectories under {@code stagingRoot} whose
     * directory name is NOT in {@code activeTaskIds} and whose last-modified timestamp is older
     * than {@code maxAgeMs} (default 24 hours).
     *
     * @return number of orphaned staging directories removed
     */
    public static int cleanupOrphanStagingDirs(Path stagingRoot, Set<String> activeTaskIds, long maxAgeMs) {
        if (stagingRoot == null || !Files.isDirectory(stagingRoot)) {
            return 0;
        }
        long now = System.currentTimeMillis();
        int removed = 0;
        try (Stream<Path> children = Files.list(stagingRoot)) {
            for (Path child : (Iterable<Path>) children::iterator) {
                if (!Files.isDirectory(child)) {
                    continue;
                }
                String dirName = child.getFileName().toString();
                if (activeTaskIds != null && activeTaskIds.contains(dirName)) {
                    continue;
                }
                try {
                    long mtime = Files.getLastModifiedTime(child).toMillis();
                    if ((now - mtime) >= Math.max(0L, maxAgeMs)) {
                        deleteRecursivelyQuietly(child);
                        removed++;
                    }
                } catch (Exception ignored) {
                }
            }
        } catch (Exception ignored) {
        }
        return removed;
    }

    public static void deleteRecursivelyQuietly(Path root) {
        if (root == null || !Files.exists(root)) {
            return;
        }
        try (Stream<Path> walk = Files.walk(root)) {
            walk.sorted(Comparator.reverseOrder()).forEach(p -> {
                try {
                    Files.deleteIfExists(p);
                } catch (Exception ignored) {
                }
            });
        } catch (Exception ignored) {
        }
    }

    private static long queryUsableSpace(Path path) {
        try {
            Path probe = path.toAbsolutePath().normalize();
            while (probe != null && !Files.exists(probe)) {
                probe = probe.getParent();
            }
            if (probe == null) {
                return -1L;
            }
            return Files.getFileStore(probe).getUsableSpace();
        } catch (Exception ignored) {
            return -1L;
        }
    }
}
