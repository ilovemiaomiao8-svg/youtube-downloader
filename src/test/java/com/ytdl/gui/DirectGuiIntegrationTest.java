package com.ytdl.gui;

import com.sun.net.httpserver.HttpServer;
import com.ytdl.Main;
import com.ytdl.download.ChecksumVerifier;
import com.ytdl.download.ResumeCheckpoint;
import com.ytdl.net.DirectFileMetadata;
import com.ytdl.net.InputClassifier;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.util.Locale;
import java.util.Random;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * End-to-end integration tests for direct file downloads across GUI DownloadTaskManager
 * (including expired 403 link refresh & resume) and CLI Main entry point.
 */
public class DirectGuiIntegrationTest {

    @Rule
    public TemporaryFolder tempFolder = new TemporaryFolder();

    private HttpServer server;
    private int port;
    private byte[] payload;
    private String payloadSha256;
    private final AtomicBoolean oldTokenExpired = new AtomicBoolean(false);

    @Before
    public void setUp() throws Exception {
        payload = new byte[128 * 1024]; // 128 KB deterministic payload
        new Random(42L).nextBytes(payload);
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        byte[] digest = md.digest(payload);
        StringBuilder sb = new StringBuilder(64);
        for (byte b : digest) {
            sb.append(String.format(Locale.ROOT, "%02x", b & 0xFF));
        }
        payloadSha256 = sb.toString();

        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.setExecutor(Executors.newFixedThreadPool(4));
        port = server.getAddress().getPort();

        server.createContext("/archive.bin", exchange -> {
            String method = exchange.getRequestMethod();
            String query = exchange.getRequestURI().getQuery();
            boolean isOld = query != null && query.contains("token=old");
            if (isOld && oldTokenExpired.get()) {
                byte[] err = "Token expired".getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(403, err.length);
                try (OutputStream os = exchange.getResponseBody()) {
                    os.write(err);
                }
                return;
            }

            exchange.getResponseHeaders().add("Accept-Ranges", "bytes");
            exchange.getResponseHeaders().add("ETag", "\"etag-archive-v1\"");
            exchange.getResponseHeaders().add("Content-Type", "application/octet-stream");
            exchange.getResponseHeaders().add("Content-Disposition", "attachment; filename=\"archive.bin\"");

            String range = exchange.getRequestHeaders().getFirst("Range");
            if ("HEAD".equalsIgnoreCase(method)) {
                exchange.getResponseHeaders().add("Content-Length", String.valueOf(payload.length));
                exchange.sendResponseHeaders(200, -1);
                exchange.close();
                return;
            }

            if (range != null && range.startsWith("bytes=")) {
                String spec = range.substring("bytes=".length());
                String[] parts = spec.split("-", -1);
                int start = Integer.parseInt(parts[0]);
                int end = parts[1].isEmpty() ? (payload.length - 1) : Math.min(payload.length - 1, Integer.parseInt(parts[1]));
                int len = end - start + 1;
                exchange.getResponseHeaders().add("Content-Range", "bytes " + start + "-" + end + "/" + payload.length);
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
    }

    @After
    public void tearDown() {
        if (server != null) {
            server.stop(0);
        }
    }

    @Test
    public void testTaskManagerDirectDownloadCompletesAndVerifiesChecksum() throws Exception {
        File outDir = tempFolder.newFolder("gui-out");
        File storeFile = new File(tempFolder.getRoot(), "tasks.json");

        GuiConfig cfg = new GuiConfig();
        cfg.setOutputDir(outDir.getAbsolutePath());
        cfg.setProxyMode(GuiConfig.ProxyMode.DIRECT);
        cfg.setThreads(4);
        cfg.setMaxConcurrentTasks(2);

        DownloadTaskManager mgr = new DownloadTaskManager(cfg, new TaskStore(storeFile));
        try {
            String url = "http://127.0.0.1:" + port + "/archive.bin?token=new";
            DownloadTask task = mgr.enqueueDirect(url, null, "verified.bin", null,
                    "sha256:" + payloadSha256, outDir.getAbsolutePath());

            waitForStatus(task, DownloadTask.Status.COMPLETED, 10_000L);
            assertEquals(DownloadTask.Status.COMPLETED, task.getStatus());
            assertTrue(task.isDirectTask());
            assertEquals(payload.length, task.getTotalBytes());

            File saved = new File(task.getTargetFilePath());
            assertTrue(saved.isFile());
            assertEquals("verified.bin", saved.getName());
            assertArrayEquals(payload, Files.readAllBytes(saved.toPath()));
        } finally {
            mgr.shutdown();
        }
    }

    @Test
    public void testTaskManagerAuthExpiredAndRefreshDirectUrlResumesCleanly() throws Exception {
        File outDir = tempFolder.newFolder("gui-refresh-out");
        File storeFile = new File(tempFolder.getRoot(), "refresh_tasks.json");

        GuiConfig cfg = new GuiConfig();
        cfg.setOutputDir(outDir.getAbsolutePath());
        cfg.setProxyMode(GuiConfig.ProxyMode.DIRECT);
        cfg.setThreads(2);

        // Pre-seed a realistic half-downloaded .part + .part.meta checkpoint (chunk 0 done, chunk 1 pending)
        File target = new File(outDir, "resumed.bin");
        File part = new File(target.getAbsolutePath() + ".part");
        int half = payload.length / 2;
        byte[] halfBuf = new byte[payload.length];
        System.arraycopy(payload, 0, halfBuf, 0, half);
        Files.write(part.toPath(), halfBuf);

        String oldUrl = "http://127.0.0.1:" + port + "/archive.bin?token=old";
        DirectFileMetadata oldMeta = DirectFileMetadata.builder(oldUrl)
                .finalUrl(oldUrl)
                .contentLength(payload.length)
                .supportsRange(true)
                .etag("\"etag-archive-v1\"")
                .contentType("application/octet-stream", "application/octet-stream")
                .suggestedFilename("resumed.bin", DirectFileMetadata.FilenameSource.URL_PATH)
                .build();
        ResumeCheckpoint cp = ResumeCheckpoint.createFreshForDirect(part, oldMeta, half, null);
        cp.markChunkCompleted(0, true);
        cp.save();

        // Now mark old token as expired -> 403
        oldTokenExpired.set(true);

        DownloadTask task = new DownloadTask(
                oldUrl, "resumed.bin", "127.0.0.1", "HTTP", "direct", null, "BIN · 多线程",
                outDir.getAbsolutePath(), target.getAbsolutePath());
        task.setSourceType(DownloadTask.SourceType.DIRECT);
        task.setStatus(DownloadTask.Status.PAUSED);
        task.setDownloadedBytes(half);
        task.setTotalBytes(payload.length);
        new TaskStore(storeFile).saveTasks(java.util.Collections.singletonList(task));

        DownloadTaskManager mgr2 = new DownloadTaskManager(cfg, new TaskStore(storeFile));
        try {
            assertEquals(1, mgr2.getTasks().size());
            DownloadTask restored = mgr2.getTasks().get(0);
            mgr2.resumeTask(restored);

            // Should hit 403 -> pause with authExpired=true, preserving .part
            waitForCondition(() -> restored.getStatus() == DownloadTask.Status.PAUSED && restored.isAuthExpired(), 8000L);
            assertTrue(restored.isAuthExpired());
            assertTrue(part.isFile());

            // Refresh URL with valid token -> verifies & resumes to completion
            String newUrl = "http://127.0.0.1:" + port + "/archive.bin?token=new";
            mgr2.refreshDirectUrl(restored, newUrl);
            waitForStatus(restored, DownloadTask.Status.COMPLETED, 10_000L);

            assertFalse(restored.isAuthExpired());
            assertTrue(target.isFile());
            assertArrayEquals(payload, Files.readAllBytes(target.toPath()));
        } finally {
            mgr2.shutdown();
        }
    }

    @Test
    public void testCliDirectProbeAndDownloadAndBatchTxt() throws Exception {
        File outDir = tempFolder.newFolder("cli-out");
        String url = "http://127.0.0.1:" + port + "/archive.bin?token=new";

        // 1. Probe only (-i)
        int probeRc = invokeMainRun(new String[]{"--no-proxy", "-i", url});
        assertEquals(0, probeRc);

        // 2. Full download with checksum & explicit file path
        File explicitFile = new File(outDir, "cli-downloaded.bin");
        int dlRc = invokeMainRun(new String[]{
                "--no-proxy",
                "-t", "4",
                "--checksum", "sha256:" + payloadSha256,
                "-o", explicitFile.getAbsolutePath(),
                url
        });
        assertEquals(0, dlRc);
        assertTrue(explicitFile.isFile());
        assertArrayEquals(payload, Files.readAllBytes(explicitFile.toPath()));

        // 3. Batch .txt file containing one URL + comment lines
        File batchDir = tempFolder.newFolder("cli-batch-out");
        File batchTxt = tempFolder.newFile("batch.txt");
        Files.write(batchTxt.toPath(),
                ("# comment line\n\n" + url + "\n").getBytes(StandardCharsets.UTF_8));
        int batchRc = invokeMainRun(new String[]{
                "--no-proxy",
                "-o", batchDir.getAbsolutePath(),
                batchTxt.getAbsolutePath()
        });
        assertEquals(0, batchRc);
        File batchResult = new File(batchDir, "archive.bin");
        assertTrue(batchResult.isFile());
        assertEquals(payloadSha256,
                ChecksumVerifier.computeFileHash(batchResult.toPath(), ChecksumVerifier.Algorithm.SHA256, null));
    }

    @Test
    public void testGuiConfigDirectSettingsRoundTripAndSnailMode() throws Exception {
        File cfgFile = new File(tempFolder.getRoot(), "gui_config_test.json");
        GuiConfig cfg = new GuiConfig();
        cfg.setProxyMode(GuiConfig.ProxyMode.DIRECT);
        cfg.setDirectMaxDownBytesPerSec(2L * 1024L * 1024L);
        cfg.setBlockPrivateNet(true);
        cfg.saveToFile(cfgFile);

        GuiConfig loaded = GuiConfig.loadFromFile(cfgFile);
        assertEquals(2L * 1024L * 1024L, loaded.getDirectMaxDownBytesPerSec());
        assertTrue(loaded.isBlockPrivateNet());

        File storeFile = new File(tempFolder.getRoot(), "snail_tasks.json");
        DownloadTaskManager mgr = new DownloadTaskManager(loaded, new TaskStore(storeFile));
        try {
            assertFalse(mgr.isSnailModeEnabled());
            assertEquals(2L * 1024L * 1024L, mgr.getEffectiveDirectRateLimitBytesPerSec());

            // Enable Snail Mode -> capped to 512 KB/s while preserving saved config rate (2 MB/s)
            mgr.setSnailModeEnabled(true);
            assertTrue(mgr.isSnailModeEnabled());
            assertEquals(DownloadTaskManager.SNAIL_MODE_RATE_BYTES_PER_SEC, mgr.getEffectiveDirectRateLimitBytesPerSec());
            assertEquals(2L * 1024L * 1024L, loaded.getDirectMaxDownBytesPerSec());

            // If user lowers configured limit below 512 KB/s while Snail Mode is active, honor the lower limit
            mgr.setGlobalDirectRateLimitBytesPerSec(256L * 1024L);
            assertEquals(256L * 1024L, mgr.getEffectiveDirectRateLimitBytesPerSec());

            // Raise configured limit back to 5 MB/s while Snail Mode active -> still capped to 512 KB/s
            mgr.setGlobalDirectRateLimitBytesPerSec(5L * 1024L * 1024L);
            assertEquals(DownloadTaskManager.SNAIL_MODE_RATE_BYTES_PER_SEC, mgr.getEffectiveDirectRateLimitBytesPerSec());

            // Disable Snail Mode -> restores 5 MB/s
            mgr.setSnailModeEnabled(false);
            assertFalse(mgr.isSnailModeEnabled());
            assertEquals(5L * 1024L * 1024L, mgr.getEffectiveDirectRateLimitBytesPerSec());
        } finally {
            mgr.shutdown();
        }
    }

    @Test
    public void testTaskManagerBatchEnqueueDownloadsMultipleDirectFiles() throws Exception {
        File outDir = tempFolder.newFolder("gui-batch-out");
        File storeFile = new File(tempFolder.getRoot(), "batch_tasks.json");

        GuiConfig cfg = new GuiConfig();
        cfg.setOutputDir(outDir.getAbsolutePath());
        cfg.setProxyMode(GuiConfig.ProxyMode.DIRECT);
        cfg.setThreads(2);
        cfg.setMaxConcurrentTasks(2);

        String url1 = "http://127.0.0.1:" + port + "/archive.bin?batch=1";
        String url2 = "http://127.0.0.1:" + port + "/archive.bin?batch=2";
        String batchText = "# batch import test\n" + url1 + "\n\n" + url2 + "\ninvalid-entry\n" + url1 + "\n";
        java.util.List<InputClassifier.Result> items = InputClassifier.classifyBatchText(batchText, false);

        DownloadTaskManager mgr = new DownloadTaskManager(cfg, new TaskStore(storeFile));
        try {
            int count = mgr.enqueueBatch(items, "best", outDir.getAbsolutePath());
            assertEquals(2, count);
            assertEquals(2, mgr.getTasks().size());
            for (DownloadTask t : mgr.getTasks()) {
                waitForStatus(t, DownloadTask.Status.COMPLETED, 10_000L);
                File f = new File(t.getTargetFilePath());
                assertTrue(f.isFile());
                assertArrayEquals(payload, Files.readAllBytes(f.toPath()));
            }
        } finally {
            mgr.shutdown();
        }
    }

    private static int invokeMainRun(String[] args) throws Exception {
        java.lang.reflect.Method m = Main.class.getDeclaredMethod("run", String[].class);
        m.setAccessible(true);
        return (Integer) m.invoke(null, (Object) args);
    }

    private static void waitForStatus(DownloadTask task, DownloadTask.Status expected, long timeoutMs) throws Exception {
        waitForCondition(() -> task.getStatus() == expected || task.getStatus() == DownloadTask.Status.FAILED, timeoutMs);
        assertEquals("Unexpected task state (error=" + task.getErrorMessage() + ")", expected, task.getStatus());
    }

    private static void waitForCondition(java.util.function.BooleanSupplier cond, long timeoutMs) throws Exception {
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < deadline) {
            if (cond.getAsBoolean()) {
                return;
            }
            Thread.sleep(50L);
        }
    }
}
