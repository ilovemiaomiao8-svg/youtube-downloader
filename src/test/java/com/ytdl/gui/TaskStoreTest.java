package com.ytdl.gui;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class TaskStoreTest {

    @Rule
    public TemporaryFolder tempFolder = new TemporaryFolder();

    @Test
    public void testSaveAndRestoreConvertsInFlightToPaused() {
        File storeFile = new File(tempFolder.getRoot(), "gui_tasks.json");
        TaskStore store = new TaskStore(storeFile);

        DownloadTask active = new DownloadTask(
                "https://www.youtube.com/watch?v=dQw4w9WgXcQ",
                "Active Video", "Author", "YouTube", "1080p", null, "1080p H.264+AAC",
                "downloads", "downloads/Active Video.mp4");
        active.setStatus(DownloadTask.Status.DOWNLOADING);
        active.setDownloadedBytes(10_000_000L);
        active.setTotalBytes(25_000_000L);

        DownloadTask done = new DownloadTask(
                "https://www.bilibili.com/video/BV1xx411c7mD",
                "Done Video", "UP", "Bilibili", "best", null, "1080p",
                "downloads", "downloads/Done Video.mp4");
        done.setStatus(DownloadTask.Status.COMPLETED);
        done.setDownloadedBytes(12_000_000L);
        done.setTotalBytes(12_000_000L);

        store.saveTasks(Arrays.asList(active, done));

        List<DownloadTask> loaded = store.loadTasks();
        assertEquals(2, loaded.size());

        DownloadTask restoredActive = loaded.get(0);
        assertEquals(DownloadTask.Status.PAUSED, restoredActive.getStatus());
        assertEquals(10_000_000L, restoredActive.getDownloadedBytes());
        assertEquals(25_000_000L, restoredActive.getTotalBytes());
        assertTrue(restoredActive.isResumed());
        assertEquals("downloads/Active Video.mp4", restoredActive.getTargetFilePath());

        DownloadTask restoredDone = loaded.get(1);
        assertEquals(DownloadTask.Status.COMPLETED, restoredDone.getStatus());
    }

    @Test
    public void testSaveAndRestoreBtTaskFieldsAndSeedingCompletion() {
        File storeFile = new File(tempFolder.getRoot(), "gui_bt_tasks.json");
        TaskStore store = new TaskStore(storeFile);

        DownloadTask seeding = new DownloadTask(
                "magnet:?xt=urn:btih:0123456789abcdef0123456789abcdef01234567",
                "Ubuntu ISO", "BitTorrent", "BT", "bt", null, "BT · 已选 2 个文件",
                "downloads", "downloads/Ubuntu ISO");
        seeding.setStatus(DownloadTask.Status.SEEDING);
        seeding.setBtSelectedFiles("0,2");
        seeding.setBtInfoHash("0123456789abcdef0123456789abcdef01234567");
        seeding.setDownloadedBytes(100_000L);
        seeding.setTotalBytes(100_000L);
        seeding.setTotalUploadedBytes(50_000L);

        store.saveTasks(Arrays.asList(seeding));

        List<DownloadTask> loaded = store.loadTasks();
        assertEquals(1, loaded.size());
        DownloadTask restored = loaded.get(0);
        assertTrue(restored.isBtTask());
        assertEquals(DownloadTask.Status.COMPLETED, restored.getStatus());
        assertEquals("0,2", restored.getBtSelectedFiles());
        assertEquals("0123456789abcdef0123456789abcdef01234567", restored.getBtInfoHash());
        assertEquals(50_000L, restored.getTotalUploadedBytes());
    }

    @Test
    public void testSaveAndRestoreDirectTaskFields() {
        File storeFile = new File(tempFolder.getRoot(), "gui_direct_tasks.json");
        TaskStore store = new TaskStore(storeFile);

        DownloadTask direct = new DownloadTask(
                "https://cdn.example.com/file.zip?sig=old",
                "file.zip", "cdn.example.com", "HTTP", "direct", null, "ZIP · 多线程",
                "downloads", "downloads/file.zip");
        direct.setSourceType(DownloadTask.SourceType.DIRECT);
        direct.setPreferredFilename("custom.zip");
        direct.setFinalUrl("https://edge.example.com/file.zip");
        direct.setContentType("application/zip");
        direct.setEtag("\"abc-123\"");
        direct.setLastModified("Wed, 21 Oct 2015 07:28:00 GMT");
        direct.setSupportsRange(true);
        Map<String, String> hdrs = new LinkedHashMap<String, String>();
        hdrs.put("Referer", "https://example.com/");
        direct.setCustomHeaders(hdrs);
        direct.setExpectedChecksum("md5:0123456789abcdef0123456789abcdef");
        direct.setAuthExpired(true);
        direct.setStatus(DownloadTask.Status.PAUSED);
        direct.setStageLabel("链接/鉴权已过期 (HTTP 403)，请点击「更新链接」续传");
        direct.setDownloadedBytes(2048L);
        direct.setTotalBytes(8192L);

        store.saveTasks(Collections.singletonList(direct));

        List<DownloadTask> loaded = store.loadTasks();
        assertEquals(1, loaded.size());
        DownloadTask r = loaded.get(0);
        assertTrue(r.isDirectTask());
        assertEquals(DownloadTask.SourceType.DIRECT, r.getSourceType());
        assertEquals("custom.zip", r.getPreferredFilename());
        assertEquals("https://edge.example.com/file.zip", r.getFinalUrl());
        assertEquals("application/zip", r.getContentType());
        assertEquals("\"abc-123\"", r.getEtag());
        assertEquals("Wed, 21 Oct 2015 07:28:00 GMT", r.getLastModified());
        assertTrue(r.isSupportsRange());
        assertEquals("https://example.com/", r.getCustomHeaders().get("Referer"));
        assertEquals("md5:0123456789abcdef0123456789abcdef", r.getExpectedChecksum());
        assertTrue(r.isAuthExpired());
        assertEquals(DownloadTask.Status.PAUSED, r.getStatus());
        assertTrue(r.getStageLabel().contains("更新链接"));
    }

    @Test
    public void testLoadsLegacyV1JsonWithoutSourceType() throws Exception {
        File storeFile = new File(tempFolder.getRoot(), "legacy_v1_tasks.json");
        String legacyJson = "[\n"
                + "  {\n"
                + "    \"id\": \"legacy-1\",\n"
                + "    \"url\": \"https://www.bilibili.com/video/BV1xx411c7mD\",\n"
                + "    \"title\": \"Legacy Bili\",\n"
                + "    \"author\": \"UP\",\n"
                + "    \"platform\": \"Bilibili\",\n"
                + "    \"quality\": \"1080p\",\n"
                + "    \"formatSummary\": \"1080p\",\n"
                + "    \"outputDir\": \"downloads\",\n"
                + "    \"status\": \"COMPLETED\",\n"
                + "    \"downloadedBytes\": 1234,\n"
                + "    \"totalBytes\": 1234,\n"
                + "    \"createdAtMs\": 1700000000000\n"
                + "  }\n"
                + "]";
        Files.write(storeFile.toPath(), legacyJson.getBytes(StandardCharsets.UTF_8));

        TaskStore store = new TaskStore(storeFile);
        List<DownloadTask> loaded = store.loadTasks();
        assertEquals(1, loaded.size());
        DownloadTask t = loaded.get(0);
        assertEquals(DownloadTask.SourceType.BILIBILI, t.getSourceType());
        assertFalse(t.isDirectTask());
        assertFalse(t.isBtTask());
        assertTrue(t.getCustomHeaders().isEmpty());
        assertFalse(t.isAuthExpired());
        assertFalse(t.isNasStaged());
    }

    @Test
    public void testNasCrashRecoveryToStagedPendingAndAutoHealCompleted() throws Exception {
        File storeFile = new File(tempFolder.getRoot(), "nas_recovery_tasks.json");
        TaskStore store = new TaskStore(storeFile);

        // Case 1: Interrupted during TRANSFERRING_TO_NAS with local staged file still intact -> STAGED_PENDING_NAS
        File stagedDir = tempFolder.newFolder("stage-1");
        File stagedPayload = new File(stagedDir, "archive.bin");
        Files.write(stagedPayload.toPath(), new byte[4096]);
        File nasDir = tempFolder.newFolder("nas-1");
        File nasTarget1 = new File(nasDir, "archive.bin");

        DownloadTask pendingNas = new DownloadTask(
                "https://cdn.example.com/archive.bin",
                "archive.bin", "cdn.example.com", "HTTP", "direct", null, "BIN",
                nasDir.getAbsolutePath(), nasTarget1.getAbsolutePath());
        pendingNas.setSourceType(DownloadTask.SourceType.DIRECT);
        pendingNas.setStatus(DownloadTask.Status.TRANSFERRING_TO_NAS);
        pendingNas.setNasStaged(true);
        pendingNas.setDownloadPhaseCompleted(true);
        pendingNas.setNasTransferCompleted(false);
        pendingNas.setStagingDir(stagedDir.getAbsolutePath());
        pendingNas.setStagingPayloadPath(stagedPayload.getAbsolutePath());
        pendingNas.setNasFinalTargetPath(nasTarget1.getAbsolutePath());
        pendingNas.setStagedPayloadBytes(4096L);
        pendingNas.setNasTotalBytes(4096L);
        pendingNas.setNasTransferredBytes(1024L);

        // Case 2: Staged file already gone, but NAS final file exists with matching size -> auto-heals to COMPLETED
        File nasTarget2 = new File(nasDir, "already_promoted.bin");
        Files.write(nasTarget2.toPath(), new byte[2048]);
        DownloadTask promoted = new DownloadTask(
                "https://cdn.example.com/already_promoted.bin",
                "already_promoted.bin", "cdn.example.com", "HTTP", "direct", null, "BIN",
                nasDir.getAbsolutePath(), nasTarget2.getAbsolutePath());
        promoted.setSourceType(DownloadTask.SourceType.DIRECT);
        promoted.setStatus(DownloadTask.Status.TRANSFERRING_TO_NAS);
        promoted.setNasStaged(true);
        promoted.setDownloadPhaseCompleted(true);
        promoted.setNasTransferCompleted(false);
        promoted.setStagingDir(new File(tempFolder.getRoot(), "deleted-stage").getAbsolutePath());
        promoted.setStagingPayloadPath(new File(tempFolder.getRoot(), "deleted-stage/already_promoted.bin").getAbsolutePath());
        promoted.setNasFinalTargetPath(nasTarget2.getAbsolutePath());
        promoted.setStagedPayloadBytes(2048L);
        promoted.setNasTotalBytes(2048L);

        store.saveTasks(Arrays.asList(pendingNas, promoted));

        List<DownloadTask> loaded = store.loadTasks();
        assertEquals(2, loaded.size());

        DownloadTask r1 = loaded.get(0);
        assertEquals(DownloadTask.Status.STAGED_PENDING_NAS, r1.getStatus());
        assertTrue(r1.isNasStaged());
        assertTrue(r1.isDownloadPhaseCompleted());
        assertFalse(r1.isNasTransferCompleted());
        assertEquals(stagedPayload.getAbsolutePath(), r1.getStagingPayloadPath());

        DownloadTask r2 = loaded.get(1);
        assertEquals(DownloadTask.Status.COMPLETED, r2.getStatus());
        assertTrue(r2.isNasTransferCompleted());
        assertEquals(2048L, r2.getNasTransferredBytes());
    }
}
