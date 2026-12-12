package com.ytdl.nas.staging;

import com.sun.net.httpserver.HttpServer;
import com.ytdl.download.ConflictPolicy;
import com.ytdl.download.DownloadControl;
import com.ytdl.download.DownloadPausedException;
import com.ytdl.gui.DownloadTask;
import com.ytdl.gui.DownloadTaskManager;
import com.ytdl.gui.GuiConfig;
import com.ytdl.gui.TaskStore;
import com.ytdl.nas.NasConfig;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

public class LocalStagingAndRecoveryTest {

    @Rule
    public TemporaryFolder tempFolder = new TemporaryFolder();

    // ==================== 1. StorageTargetClassifier ====================

    @Test
    public void testClassifierLayer0PoliciesAndLayer1UncLexicalDetection() {
        StorageTargetClassifier classifier = new StorageTargetClassifier(
                true,
                path -> new StorageTargetClassifier.FileStoreInfo("NTFS", "LocalDisk", "C:"),
                drive -> null);

        NasConfig autoCfg = new NasConfig();
        autoCfg.setStagingMode(NasConfig.StagingMode.AUTO);

        // UNC variants
        assertTrue(classifier.classify("\\\\192.168.1.10\\video\\movies", autoCfg).requiresLocalStaging());
        assertEquals(StorageTargetClassifier.TargetKind.NAS_UNC,
                classifier.classify("\\\\192.168.1.10\\video\\movies", autoCfg).getKind());
        assertTrue(classifier.classify("//synology.local/downloads", autoCfg).requiresLocalStaging());
        assertTrue(classifier.classify("\\\\?\\UNC\\192.168.1.10\\media", autoCfg).requiresLocalStaging());
        assertTrue(classifier.classify("\\\\.\\UNC\\nas\\share", autoCfg).requiresLocalStaging());

        // Non-UNC Windows extended local path must NOT be misclassified as UNC
        assertFalse(classifier.classify("\\\\?\\C:\\Downloads", autoCfg).requiresLocalStaging());
        assertFalse(classifier.classify("C:\\Users\\demo\\Downloads", autoCfg).requiresLocalStaging());

        // StagingMode.ALWAYS forces staging even for local dir
        NasConfig alwaysCfg = new NasConfig();
        alwaysCfg.setStagingMode(NasConfig.StagingMode.ALWAYS);
        StorageTargetClassifier.Classification forced = classifier.classify("C:\\Downloads", alwaysCfg);
        assertTrue(forced.requiresLocalStaging());
        assertEquals(StorageTargetClassifier.TargetKind.USER_FORCED_NAS, forced.getKind());

        // StagingMode.DISABLED disables staging even for UNC
        NasConfig disabledCfg = new NasConfig();
        disabledCfg.setStagingMode(NasConfig.StagingMode.DISABLED);
        assertFalse(classifier.classify("\\\\192.168.1.10\\video", disabledCfg).requiresLocalStaging());

        // Custom additionalNasPaths prefix
        NasConfig prefixCfg = new NasConfig();
        prefixCfg.setStagingMode(NasConfig.StagingMode.AUTO);
        prefixCfg.setAdditionalNasPaths(Collections.singletonList("D:\\MountedNas"));
        assertTrue(classifier.classify("D:\\MountedNas\\Series\\S01", prefixCfg).requiresLocalStaging());
        assertFalse(classifier.classify("D:\\OtherLocal\\Series", prefixCfg).requiresLocalStaging());
    }

    @Test
    public void testClassifierLayer2FileStoreAndLayer3MappedDriveCache() {
        // Layer 2: Linux/macOS SMB/CIFS/NFS mounts
        StorageTargetClassifier unixCifs = new StorageTargetClassifier(
                false,
                path -> new StorageTargetClassifier.FileStoreInfo("cifs", "//nas/video", "/mnt/nas"),
                drive -> null);
        NasConfig autoCfg = new NasConfig();
        autoCfg.setStagingMode(NasConfig.StagingMode.AUTO);
        StorageTargetClassifier.Classification cifsRes = unixCifs.classify("/mnt/nas/movies", autoCfg);
        assertTrue(cifsRes.requiresLocalStaging());
        assertEquals(StorageTargetClassifier.TargetKind.NAS_UNIX_MOUNT, cifsRes.getKind());

        // Layer 3: Windows mapped Samba drive falsely reporting NTFS -> detected via probe and cached
        AtomicInteger probeCalls = new AtomicInteger(0);
        StorageTargetClassifier winMapped = new StorageTargetClassifier(
                true,
                path -> new StorageTargetClassifier.FileStoreInfo("NTFS", "video", "Z:"),
                drive -> {
                    probeCalls.incrementAndGet();
                    return (drive == 'Z') ? "\\\\192.168.1.88\\video" : null;
                });

        StorageTargetClassifier.Classification z1 = winMapped.classify("Z:\\Movies\\2026", autoCfg);
        StorageTargetClassifier.Classification z2 = winMapped.classify("Z:\\Shows\\S02", autoCfg);
        assertTrue(z1.requiresLocalStaging());
        assertEquals(StorageTargetClassifier.TargetKind.NAS_MAPPED_DRIVE, z1.getKind());
        assertTrue(z2.requiresLocalStaging());
        assertEquals("Mapped drive probe must be cached within 60s TTL", 1, probeCalls.get());
    }

    // ==================== 2. NasSequentialTransfer Single File ====================

    @Test
    public void testSingleFileTransferPauseResumeAndCorruptionRewind() throws Exception {
        Path stagingDir = tempFolder.newFolder("stage-single").toPath();
        Path nasDir = tempFolder.newFolder("nas-single").toPath();

        // 1.5 MB deterministic payload
        byte[] payload = randomBytes(1536 * 1024, 42L);
        Path localFile = stagingDir.resolve("video.mp4");
        Files.write(localFile, payload);

        NasSequentialTransfer transfer = new NasSequentialTransfer(new long[]{10L, 20L}, new long[]{10L, 20L});
        String taskId = "task-resume-01";

        // First attempt: pause after first progress tick (> 0 bytes)
        DownloadControl pauseControl = new DownloadControl();
        AtomicLong lastReported = new AtomicLong(-1L);
        try {
            transfer.transferSingleFile(
                    localFile, nasDir, "video.mp4", taskId,
                    ConflictPolicy.OVERWRITE,
                    NasConfig.VerifyMode.FULL_SHA256,
                    256, // 256 KB buffer -> multiple iterations over 1.5 MB
                    false,
                    pauseControl,
                    (transferred, total, speed, eta) -> {
                        assertTrue("Progress must be monotonic", transferred >= lastReported.get());
                        lastReported.set(transferred);
                        if (transferred >= 256 * 1024L) {
                            pauseControl.pause();
                        }
                    });
            fail("Expected DownloadPausedException");
        } catch (DownloadPausedException expected) {
            // Expected pause
        }

        Path tmpOnNas = nasDir.resolve(NasSequentialTransfer.buildShortTempFileName(taskId));
        assertTrue("Short temp file must remain on NAS after pause", Files.exists(tmpOnNas));
        assertTrue("Partial temp file must contain written bytes", Files.size(tmpOnNas) >= 256 * 1024L);
        assertFalse("Final file must not exist before promotion", Files.exists(nasDir.resolve("video.mp4")));

        // Second attempt: resume cleanly from existing .tmp
        NasSequentialTransfer.TransferResult resumed = transfer.transferSingleFile(
                localFile, nasDir, "video.mp4", taskId,
                ConflictPolicy.OVERWRITE,
                NasConfig.VerifyMode.FULL_SHA256,
                256,
                false,
                DownloadControl.NONE,
                null);
        assertTrue("Should resume from verified tail", resumed.isResumed());
        assertFalse(resumed.isSkipped());
        assertEquals(nasDir.resolve("video.mp4"), resumed.getFinalPath());
        assertFalse("Temp file must be promoted/removed", Files.exists(tmpOnNas));
        assertArrayEquals("Final file bytes must match source", payload, Files.readAllBytes(resumed.getFinalPath()));

        // Third scenario: corrupted tail in pre-existing .tmp triggers clean rewind
        String corruptTaskId = "task-corrupt-02";
        Path corruptTmp = nasDir.resolve(NasSequentialTransfer.buildShortTempFileName(corruptTaskId));
        byte[] garbage = Arrays.copyOf(payload, 512 * 1024);
        garbage[garbage.length - 1] ^= 0x5A; // flip last byte so 64 KB tail verification fails
        Files.write(corruptTmp, garbage);

        NasSequentialTransfer.TransferResult rewound = transfer.transferSingleFile(
                localFile, nasDir, "rewound.mp4", corruptTaskId,
                ConflictPolicy.OVERWRITE,
                NasConfig.VerifyMode.HEAD_TAIL_HASH,
                256,
                false,
                DownloadControl.NONE,
                null);
        assertFalse("Corrupted tail must trigger clean rewind instead of resume", rewound.isResumed());
        assertArrayEquals("Rewound output must match original payload", payload, Files.readAllBytes(rewound.getFinalPath()));
    }

    @Test
    public void testSingleFileConflictPoliciesAutoRenameSkipOverwrite() throws Exception {
        Path stagingDir = tempFolder.newFolder("stage-conflict").toPath();
        Path nasDir = tempFolder.newFolder("nas-conflict").toPath();
        NasSequentialTransfer transfer = new NasSequentialTransfer(new long[]{10L}, new long[]{10L});

        byte[] v1 = "version-one-content".getBytes(StandardCharsets.UTF_8);
        byte[] v2 = "version-two-content-longer".getBytes(StandardCharsets.UTF_8);
        Path localV2 = stagingDir.resolve("archive.tar.gz");
        Files.write(localV2, v2);
        Files.write(nasDir.resolve("archive.tar.gz"), v1);

        // SKIP leaves existing untouched
        NasSequentialTransfer.TransferResult skipped = transfer.transferSingleFile(
                localV2, nasDir, "archive.tar.gz", "c-skip",
                ConflictPolicy.SKIP, NasConfig.VerifyMode.SIZE_ONLY, 256, false, DownloadControl.NONE, null);
        assertTrue(skipped.isSkipped());
        assertArrayEquals(v1, Files.readAllBytes(nasDir.resolve("archive.tar.gz")));

        // AUTO_RENAME preserves compound extension (.tar.gz) -> archive (1).tar.gz
        NasSequentialTransfer.TransferResult renamed = transfer.transferSingleFile(
                localV2, nasDir, "archive.tar.gz", "c-rename",
                ConflictPolicy.AUTO_RENAME, NasConfig.VerifyMode.SIZE_ONLY, 256, false, DownloadControl.NONE, null);
        assertFalse(renamed.isSkipped());
        assertEquals("archive (1).tar.gz", renamed.getFinalPath().getFileName().toString());
        assertArrayEquals(v2, Files.readAllBytes(renamed.getFinalPath()));

        // OVERWRITE replaces existing file
        NasSequentialTransfer.TransferResult overwritten = transfer.transferSingleFile(
                localV2, nasDir, "archive.tar.gz", "c-overwrite",
                ConflictPolicy.OVERWRITE, NasConfig.VerifyMode.SIZE_ONLY, 256, false, DownloadControl.NONE, null);
        assertFalse(overwritten.isSkipped());
        assertEquals("archive.tar.gz", overwritten.getFinalPath().getFileName().toString());
        assertArrayEquals(v2, Files.readAllBytes(overwritten.getFinalPath()));
    }

    // ==================== 3. Multi-File Directory Tree (BT Staging) ====================

    @Test
    public void testDirectoryTreeTransferSkipsJunkSanitizesAndResumesViaManifest() throws Exception {
        Path stagingRoot = tempFolder.newFolder("stage-tree").toPath();
        Path btFolder = stagingRoot.resolve("MyTorrent");
        Files.createDirectories(btFolder.resolve("Season 01"));
        Files.createDirectories(btFolder.resolve(".pad"));
        Files.createDirectories(btFolder.resolve("@eaDir"));
        Files.createDirectories(btFolder.resolve("#recycle"));

        byte[] ep1 = randomBytes(300 * 1024, 101L);
        byte[] ep2 = randomBytes(300 * 1024, 202L);
        Files.write(btFolder.resolve("Season 01/Ep01 Cafe\u0301.mkv"), ep1);
        Files.write(btFolder.resolve("Season 01/Ep02.mkv"), ep2);
        // Junk entries that must be filtered out
        Files.write(btFolder.resolve(".pad/0000"), new byte[128]);
        Files.write(btFolder.resolve("@eaDir/thumb.jpg"), new byte[64]);
        Files.write(btFolder.resolve("#recycle/old.bin"), new byte[64]);
        Files.write(btFolder.resolve(".DS_Store"), new byte[32]);

        Path nasDir = tempFolder.newFolder("nas-tree").toPath();
        Path manifestFile = stagingRoot.resolve("transfer_manifest.json");
        String taskId = "bt-tree-01";
        NasSequentialTransfer transfer = new NasSequentialTransfer(new long[]{10L}, new long[]{10L});

        // Pause after first file is finished (> 300 KB transferred)
        DownloadControl pauseCtrl = new DownloadControl();
        try {
            transfer.transferDirectoryTree(
                    btFolder, nasDir, "MyTorrent", taskId, manifestFile,
                    ConflictPolicy.OVERWRITE, NasConfig.VerifyMode.HEAD_TAIL_HASH,
                    256, false, pauseCtrl,
                    (transferred, total, speed, eta) -> {
                        if (transferred >= ep1.length) {
                            pauseCtrl.pause();
                        }
                    });
            fail("Expected DownloadPausedException mid-tree");
        } catch (DownloadPausedException expected) {
            // Expected
        }

        assertTrue("Manifest must be persisted on pause", Files.exists(manifestFile));
        String manifestJson = new String(Files.readAllBytes(manifestFile), StandardCharsets.UTF_8);
        assertTrue("Manifest should mark at least one completed file", manifestJson.contains("\"done\": true"));

        // Resume and complete remaining files
        NasSequentialTransfer.TransferResult done = transfer.transferDirectoryTree(
                btFolder, nasDir, "MyTorrent", taskId, manifestFile,
                ConflictPolicy.OVERWRITE, NasConfig.VerifyMode.HEAD_TAIL_HASH,
                256, false, DownloadControl.NONE, null);
        assertTrue("Should indicate resumed tree transfer", done.isResumed());
        Path finalDir = done.getFinalPath();
        assertTrue(Files.isDirectory(finalDir));
        assertFalse("Temp staging dir on NAS must be promoted",
                Files.exists(nasDir.resolve(NasSequentialTransfer.buildShortTempDirName(taskId))));

        // Valid files exist with NFC normalization and identical content
        assertArrayEquals(ep1, Files.readAllBytes(finalDir.resolve("Season 01/Ep01 Caf\u00e9.mkv")));
        assertArrayEquals(ep2, Files.readAllBytes(finalDir.resolve("Season 01/Ep02.mkv")));
        // Junk entries were skipped
        assertFalse(Files.exists(finalDir.resolve(".pad")));
        assertFalse(Files.exists(finalDir.resolve("@eaDir")));
        assertFalse(Files.exists(finalDir.resolve("#recycle")));
        assertFalse(Files.exists(finalDir.resolve(".DS_Store")));
    }

    // ==================== 4. Orphan Staging GC & Temp Cleanup ====================

    @Test
    public void testOrphanStagingGcAndNasTempCleanup() throws Exception {
        Path stagingRoot = tempFolder.newFolder("staging-gc").toPath();
        Path activeDir = Files.createDirectories(stagingRoot.resolve("active-task"));
        Path freshOrphan = Files.createDirectories(stagingRoot.resolve("fresh-orphan"));
        Path oldOrphan = Files.createDirectories(stagingRoot.resolve("old-orphan"));
        Files.write(oldOrphan.resolve("leftover.bin"), new byte[128]);

        // Backdate both activeDir and oldOrphan by 48 hours
        FileTime twoDaysAgo = FileTime.fromMillis(System.currentTimeMillis() - 48L * 3600_000L);
        Files.setLastModifiedTime(activeDir, twoDaysAgo);
        Files.setLastModifiedTime(oldOrphan, twoDaysAgo);

        Set<String> activeIds = new HashSet<String>(Collections.singletonList("active-task"));
        int removed = NasStagingPipeline.cleanupOrphanStagingDirs(
                stagingRoot, activeIds, NasStagingPipeline.DEFAULT_ORPHAN_MAX_AGE_MS);

        assertEquals(1, removed);
        assertTrue("Active task staging dir must be preserved", Files.exists(activeDir));
        assertTrue("Fresh orphan (<24h) must be preserved", Files.exists(freshOrphan));
        assertFalse("Old unreferenced orphan (>24h) must be deleted", Files.exists(oldOrphan));

        // Verify NAS temp artifact cleanup
        Path nasDir = tempFolder.newFolder("nas-cleanup").toPath();
        Path tmpFile = nasDir.resolve(NasSequentialTransfer.buildShortTempFileName("abcd1234"));
        Path tmpDir = Files.createDirectories(nasDir.resolve(NasSequentialTransfer.buildShortTempDirName("abcd1234")));
        Files.write(tmpFile, new byte[64]);
        Files.write(tmpDir.resolve("inner.bin"), new byte[64]);

        NasStagingPipeline.cleanupNasTempArtifacts(nasDir, "abcd1234");
        assertFalse(Files.exists(tmpFile));
        assertFalse(Files.exists(tmpDir));
    }

    // ==================== 5. End-to-End DownloadTaskManager + Crash Recovery ====================

    @Test
    public void testEndToEndStagedDirectDownloadAndCrashRecoveryZeroRedownload() throws Exception {
        byte[] payload = randomBytes(512 * 1024, 999L);
        String expectedSha256 = sha256Hex(payload);
        AtomicInteger httpHits = new AtomicInteger(0);

        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/files/test.bin", exchange -> {
            httpHits.incrementAndGet();
            String method = exchange.getRequestMethod();
            exchange.getResponseHeaders().set("Accept-Ranges", "bytes");
            exchange.getResponseHeaders().set("Content-Type", "application/octet-stream");
            exchange.getResponseHeaders().set("ETag", "\"etag-m1-test\"");
            if ("HEAD".equalsIgnoreCase(method)) {
                exchange.sendResponseHeaders(200, -1);
                exchange.close();
                return;
            }
            String range = exchange.getRequestHeaders().getFirst("Range");
            if (range != null && range.startsWith("bytes=")) {
                String[] parts = range.substring(6).split("-");
                int start = Integer.parseInt(parts[0]);
                int end = (parts.length > 1 && !parts[1].isEmpty())
                        ? Math.min(Integer.parseInt(parts[1]), payload.length - 1)
                        : payload.length - 1;
                int len = end - start + 1;
                exchange.getResponseHeaders().set("Content-Range",
                        "bytes " + start + "-" + end + "/" + payload.length);
                exchange.sendResponseHeaders(206, len);
                try (OutputStream os = exchange.getResponseBody()) {
                    os.write(payload, start, len);
                }
            } else {
                exchange.sendResponseHeaders(200, payload.length);
                try (OutputStream os = exchange.getResponseBody()) {
                    os.write(payload);
                }
            }
        });
        server.start();

        Path stagingRoot = tempFolder.newFolder("e2e-staging").toPath();
        Path nasDir = tempFolder.newFolder("e2e-nas").toPath();
        File storeFile = new File(tempFolder.getRoot(), "e2e_tasks.json");

        DownloadTaskManager manager1 = null;
        DownloadTaskManager manager2 = null;
        try {
            int port = server.getAddress().getPort();
            String url = "http://127.0.0.1:" + port + "/files/test.bin";

            GuiConfig cfg = new GuiConfig();
            cfg.setProxyMode(GuiConfig.ProxyMode.DIRECT);
            cfg.setThreads(2);
            cfg.setMaxConcurrentTasks(1);
            cfg.setOutputDir(nasDir.toString());
            cfg.getNas().setStagingMode(NasConfig.StagingMode.ALWAYS);
            cfg.getNas().setLocalStagingDir(stagingRoot.toString());
            cfg.getNas().setVerifyAfterNasTransfer(NasConfig.VerifyMode.FULL_SHA256);
            cfg.getNas().setNasTransferBufferKB(256);

            // Part A: Full staged direct download -> lands in NAS dir, staging cleaned up
            manager1 = new DownloadTaskManager(cfg, new TaskStore(storeFile));
            CountDownLatch doneLatch = new CountDownLatch(1);
            AtomicBoolean failed = new AtomicBoolean(false);
            manager1.addListener(new DownloadTaskManager.TaskListener() {
                @Override
                public void onTaskListChanged() {
                }

                @Override
                public void onTaskUpdated(DownloadTask task) {
                    if (task.getStatus() == DownloadTask.Status.COMPLETED) {
                        doneLatch.countDown();
                    } else if (task.getStatus() == DownloadTask.Status.FAILED) {
                        failed.set(true);
                        doneLatch.countDown();
                    }
                }

                @Override
                public void onLog(String message) {
                }
            });

            DownloadTask task = manager1.enqueueDirect(url, null, "test.bin", null, null, nasDir.toString());

            assertTrue("Staged download timed out", doneLatch.await(15, TimeUnit.SECONDS));
            assertFalse("Staged download failed: " + task.getErrorMessage(), failed.get());
            assertEquals(DownloadTask.Status.COMPLETED, task.getStatus());
            assertTrue(task.isNasStaged());
            assertTrue(task.isDownloadPhaseCompleted());
            assertTrue(task.isNasTransferCompleted());

            Path landedFile = nasDir.resolve("test.bin");
            assertTrue("Final file must exist in NAS dir", Files.exists(landedFile));
            assertEquals(expectedSha256, sha256Hex(Files.readAllBytes(landedFile)));
            assertFalse("Local task staging dir must be cleaned up after promotion",
                    Files.exists(stagingRoot.resolve(task.getId())));

            manager1.shutdown();
            manager1 = null;

            // Part B: Simulate crash during TRANSFERRING_TO_NAS -> resume with ZERO HTTP requests
            int hitsBeforeRecovery = httpHits.get();
            File recoveryStoreFile = new File(tempFolder.getRoot(), "recovery_tasks.json");
            TaskStore recoveryStore = new TaskStore(recoveryStoreFile);

            DownloadTask crashed = new DownloadTask(
                    url, "recovered.bin", "127.0.0.1", "HTTP", "direct", null, "BIN",
                    nasDir.toString(), nasDir.resolve("recovered.bin").toString());
            String crashedTaskId = crashed.getId();
            Path crashedStageDir = Files.createDirectories(stagingRoot.resolve(crashedTaskId));
            Path crashedPayload = crashedStageDir.resolve("recovered.bin");
            Files.write(crashedPayload, payload);

            crashed.setSourceType(DownloadTask.SourceType.DIRECT);
            crashed.setPreferredFilename("recovered.bin");
            crashed.setStatus(DownloadTask.Status.TRANSFERRING_TO_NAS);
            crashed.setNasStaged(true);
            crashed.setDownloadPhaseCompleted(true);
            crashed.setNasTransferCompleted(false);
            crashed.setStagingDir(crashedStageDir.toString());
            crashed.setStagingPayloadPath(crashedPayload.toString());
            crashed.setNasFinalTargetPath(nasDir.resolve("recovered.bin").toString());
            crashed.setStagedPayloadBytes(payload.length);
            crashed.setNasTotalBytes(payload.length);
            crashed.setDownloadedBytes(payload.length);
            crashed.setTotalBytes(payload.length);
            recoveryStore.saveTasks(Collections.singletonList(crashed));

            manager2 = new DownloadTaskManager(cfg, recoveryStore);
            assertEquals(1, manager2.getTasks().size());
            DownloadTask restored = manager2.getTasks().get(0);
            assertEquals("Interrupted NAS transfer must restore as STAGED_PENDING_NAS",
                    DownloadTask.Status.STAGED_PENDING_NAS, restored.getStatus());

            CountDownLatch recoveryLatch = new CountDownLatch(1);
            AtomicBoolean recoveryFailed = new AtomicBoolean(false);
            manager2.addListener(new DownloadTaskManager.TaskListener() {
                @Override
                public void onTaskListChanged() {
                }

                @Override
                public void onTaskUpdated(DownloadTask t) {
                    if (t.getStatus() == DownloadTask.Status.COMPLETED) {
                        recoveryLatch.countDown();
                    } else if (t.getStatus() == DownloadTask.Status.FAILED) {
                        recoveryFailed.set(true);
                        recoveryLatch.countDown();
                    }
                }

                @Override
                public void onLog(String message) {
                }
            });

            manager2.resumeTask(restored);
            assertTrue("Recovery NAS write timed out", recoveryLatch.await(15, TimeUnit.SECONDS));
            assertFalse("Recovery NAS write failed: " + restored.getErrorMessage(), recoveryFailed.get());
            assertEquals(DownloadTask.Status.COMPLETED, restored.getStatus());
            assertTrue(restored.isNasTransferCompleted());
            assertEquals("Crash recovery MUST make zero HTTP requests",
                    hitsBeforeRecovery, httpHits.get());
            assertEquals(expectedSha256, sha256Hex(Files.readAllBytes(nasDir.resolve("recovered.bin"))));
            assertFalse("Crashed staging dir must be removed after successful promotion",
                    Files.exists(crashedStageDir));
            assertNotEquals(0, hitsBeforeRecovery);
        } finally {
            if (manager1 != null) {
                manager1.shutdown();
            }
            if (manager2 != null) {
                manager2.shutdown();
            }
            server.stop(0);
        }
    }

    private static byte[] randomBytes(int size, long seed) {
        byte[] data = new byte[size];
        new Random(seed).nextBytes(data);
        return data;
    }

    private static String sha256Hex(byte[] data) throws Exception {
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        byte[] digest = md.digest(data);
        StringBuilder sb = new StringBuilder(digest.length * 2);
        for (byte b : digest) {
            sb.append(String.format("%02x", b & 0xFF));
        }
        return sb.toString();
    }
}
