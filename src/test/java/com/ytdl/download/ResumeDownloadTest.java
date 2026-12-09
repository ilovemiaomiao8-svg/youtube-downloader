package com.ytdl.download;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;
import com.ytdl.net.HttpHelper;
import com.ytdl.net.ProxyConfig;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

public class ResumeDownloadTest {

    @Rule
    public TemporaryFolder tempFolder = new TemporaryFolder();

    private HttpServer server;
    private byte[] payload;
    private final Map<String, AtomicInteger> rangeHits = new ConcurrentHashMap<String, AtomicInteger>();

    @Before
    public void setUp() throws IOException {
        payload = new byte[512 * 1024]; // 512 KB -> 8 chunks of 64 KB
        new Random(12345L).nextBytes(payload);
        rangeHits.clear();

        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.setExecutor(Executors.newFixedThreadPool(4));
        server.createContext("/resumable", new HttpHandler() {
            @Override
            public void handle(HttpExchange exchange) throws IOException {
                try {
                    if ("HEAD".equalsIgnoreCase(exchange.getRequestMethod())) {
                        exchange.getResponseHeaders().add("Content-Length", String.valueOf(payload.length));
                        exchange.sendResponseHeaders(200, -1);
                        return;
                    }
                    String rangeHeader = exchange.getRequestHeaders().getFirst("Range");
                    if (rangeHeader != null && rangeHeader.startsWith("bytes=")) {
                        String spec = rangeHeader.substring("bytes=".length());
                        rangeHits.computeIfAbsent(spec, k -> new AtomicInteger()).incrementAndGet();

                        String[] parts = spec.split("-");
                        int start = Integer.parseInt(parts[0]);
                        int end = Math.min(Integer.parseInt(parts[1]), payload.length - 1);
                        int len = end - start + 1;
                        exchange.getResponseHeaders().add("Content-Range",
                                "bytes " + start + "-" + end + "/" + payload.length);
                        exchange.sendResponseHeaders(206, len);
                        OutputStream os = exchange.getResponseBody();
                        os.write(payload, start, len);
                        os.close();
                    } else {
                        exchange.sendResponseHeaders(200, payload.length);
                        OutputStream os = exchange.getResponseBody();
                        os.write(payload);
                        os.close();
                    }
                } finally {
                    exchange.close();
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
    public void testPauseAndResumeSkipsAlreadyCompletedChunks() throws IOException {
        HttpHelper http = new HttpHelper(ProxyConfig.direct(), 5000, 5000);
        // Single thread so chunks complete deterministically in order 0, 1, 2...
        ChunkedDownloader downloader = new ChunkedDownloader(http, 1, 64 * 1024);

        File out = new File(tempFolder.getRoot(), "video_resumed.bin");
        File part = new File(out.getAbsolutePath() + ".part");
        File meta = ResumeCheckpoint.metaFileForPart(part);
        String url = "http://127.0.0.1:" + server.getAddress().getPort() + "/resumable";

        // First run: pause as soon as at least 3 chunks (192 KB) have been downloaded
        final DownloadControl pauseControl = new DownloadControl();
        ProgressListener pausingListener = new ProgressListener() {
            @Override
            public void onStart(String label, long totalBytes) {
            }

            @Override
            public void onProgress(String label, long downloadedBytes, long totalBytes) {
                if (downloadedBytes >= 3L * 64 * 1024) {
                    pauseControl.pause();
                }
            }

            @Override
            public void onComplete(String label, long totalBytes) {
            }
        };

        try {
            downloader.downloadUrl(url, payload.length, "TestAgent/1.0", null, null,
                    out, "Video", pausingListener, pauseControl, true);
            fail("Expected DownloadPausedException");
        } catch (DownloadPausedException expected) {
            // Expected pause
        }

        // Verify partial file & checkpoint metadata were preserved
        assertFalse(out.exists());
        assertTrue(part.isFile());
        assertTrue(meta.isFile());

        ResumeCheckpoint saved = ResumeCheckpoint.loadOrCreate(part, payload.length, 64 * 1024);
        assertTrue("At least 3 chunks should be saved in checkpoint", saved.getCompletedChunkCount() >= 3);

        // Second run: resume with 4 threads
        ChunkedDownloader resumedDownloader = new ChunkedDownloader(http, 4, 64 * 1024);
        DownloadControl resumeControl = new DownloadControl();
        resumedDownloader.downloadUrl(url, payload.length, "TestAgent/1.0", null, null,
                out, "Video", ProgressListener.NOOP, resumeControl, true);

        // Verify final file integrity and cleanup of .part/.meta
        assertTrue(out.isFile());
        assertFalse(part.exists());
        assertFalse(meta.exists());
        assertArrayEquals(payload, Files.readAllBytes(out.toPath()));

        // Verify the first 3 chunks were NEVER re-requested during resume
        assertEquals(1, rangeHits.get("0-65535").get());
        assertEquals(1, rangeHits.get("65536-131071").get());
        assertEquals(1, rangeHits.get("131072-196607").get());
    }

    @Test
    public void testCancelCleansUpPartialAndMetaFiles() throws IOException {
        HttpHelper http = new HttpHelper(ProxyConfig.direct(), 5000, 5000);
        ChunkedDownloader downloader = new ChunkedDownloader(http, 1, 64 * 1024);

        File out = new File(tempFolder.getRoot(), "video_cancelled.bin");
        File part = new File(out.getAbsolutePath() + ".part");
        File meta = ResumeCheckpoint.metaFileForPart(part);
        String url = "http://127.0.0.1:" + server.getAddress().getPort() + "/resumable";

        final DownloadControl cancelControl = new DownloadControl();
        ProgressListener cancellingListener = new ProgressListener() {
            @Override
            public void onStart(String label, long totalBytes) {
            }

            @Override
            public void onProgress(String label, long downloadedBytes, long totalBytes) {
                if (downloadedBytes >= 64 * 1024) {
                    cancelControl.cancel();
                }
            }

            @Override
            public void onComplete(String label, long totalBytes) {
            }
        };

        try {
            downloader.downloadUrl(url, payload.length, "TestAgent/1.0", null, null,
                    out, "Video", cancellingListener, cancelControl, true);
            fail("Expected DownloadCancelledException");
        } catch (DownloadCancelledException expected) {
            // Expected cancel
        }

        assertFalse(out.exists());
        assertFalse(part.exists());
        assertFalse(meta.exists());
    }
}
