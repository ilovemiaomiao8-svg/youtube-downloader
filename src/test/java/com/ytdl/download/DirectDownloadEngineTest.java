package com.ytdl.download;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import com.ytdl.net.DirectFileMetadata;
import com.ytdl.net.HttpHelper;
import com.ytdl.net.HttpStatusException;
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
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Deterministic local HttpServer integration tests for Milestone 2:
 * ChunkedDownloader.downloadDirect, Piece-Span work stealing, strict Range / If-Range,
 * 0-byte / 416 / 429 / 403 / 404 / TCP RST / Stall Watchdog / ms-pause-cancel /
 * checksum verification / ConflictPolicy / expired URL refresh.
 */
public class DirectDownloadEngineTest {

    @Rule
    public TemporaryFolder tempFolder = new TemporaryFolder();

    private HttpServer server;
    private ExecutorService serverExecutor;
    private HttpHelper http;
    private String baseUrl;

    @Before
    public void setUp() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        serverExecutor = Executors.newCachedThreadPool();
        server.setExecutor(serverExecutor);
        server.start();
        baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();
        http = new HttpHelper(ProxyConfig.direct(), 5000, 5000);
    }

    @After
    public void tearDown() {
        if (server != null) {
            server.stop(0);
        }
        if (serverExecutor != null) {
            serverExecutor.shutdownNow();
        }
    }

    @Test
    public void testT1_MultiThread206WithPieceSpanWorkStealing() throws Exception {
        // Non-aligned payload (> 2 * 64KB + 137) = 512KB + 137 bytes
        final byte[] payload = randomPayload(42L, 512 * 1024 + 137);
        final String expectedSha256 = sha256Hex(payload);
        final AtomicInteger range206Requests = new AtomicInteger(0);
        final AtomicBoolean firstSpanDelayed = new AtomicBoolean(false);

        server.createContext("/t1/file.bin", exchange -> {
            try {
                String range = exchange.getRequestHeaders().getFirst("Range");
                if (range != null && range.startsWith("bytes=")) {
                    int[] bounds = parseRange(range, payload.length);
                    int start = bounds[0];
                    int end = bounds[1];
                    int len = end - start + 1;
                    if (!(start == 0 && end == 0)) {
                        range206Requests.incrementAndGet();
                    }
                    exchange.getResponseHeaders().add("ETag", "\"t1-strong-etag\"");
                    exchange.getResponseHeaders().add("Content-Range", "bytes " + start + "-" + end + "/" + payload.length);
                    exchange.sendResponseHeaders(206, len);
                    try (OutputStream os = exchange.getResponseBody()) {
                        // Intentionally slow down one span slightly to exercise dynamic work stealing
                        if (len > 1 && start == 0 && firstSpanDelayed.compareAndSet(false, true)) {
                            int pos = start;
                            while (pos <= end) {
                                int step = Math.min(16 * 1024, end - pos + 1);
                                os.write(payload, pos, step);
                                os.flush();
                                pos += step;
                                try {
                                    Thread.sleep(15);
                                } catch (InterruptedException ie) {
                                    Thread.currentThread().interrupt();
                                    break;
                                }
                            }
                        } else {
                            os.write(payload, start, len);
                        }
                    }
                } else {
                    exchange.sendResponseHeaders(200, payload.length);
                    try (OutputStream os = exchange.getResponseBody()) {
                        os.write(payload);
                    }
                }
            } finally {
                exchange.close();
            }
        });

        File out = new File(tempFolder.getRoot(), "t1_out.bin");
        ChunkedDownloader downloader = new ChunkedDownloader(http, 4, 64 * 1024);
        DirectDownloadRequest req = DirectDownloadRequest.builder(baseUrl + "/t1/file.bin", out)
                .expectedChecksum("sha256:" + expectedSha256)
                .build();

        downloader.downloadDirect(req, ProgressListener.NOOP, DownloadControl.NONE);

        assertTrue(out.isFile());
        assertEquals(expectedSha256, sha256Hex(Files.readAllBytes(out.toPath())));
        assertTrue("Expected multi-request 206 transfers, got " + range206Requests.get(),
                range206Requests.get() >= 2);
        assertFalse(new File(out.getAbsolutePath() + ".part").exists());
        assertFalse(ResumeCheckpoint.metaFileForPart(new File(out.getAbsolutePath() + ".part")).exists());
    }

    @Test
    public void testT2_ServerIgnoresRangeReturns200SafeFallback() throws Exception {
        final byte[] payload = randomPayload(99L, 300 * 1024 + 55);
        final String expectedSha256 = sha256Hex(payload);
        final List<String> stages = new CopyOnWriteArrayList<String>();

        // Server lies in metadata or starts ignoring Range mid-download by returning 200 OK
        server.createContext("/t2/no-range.bin", exchange -> {
            try {
                exchange.getResponseHeaders().add("Content-Type", "application/octet-stream");
                exchange.sendResponseHeaders(200, payload.length);
                try (OutputStream os = exchange.getResponseBody()) {
                    os.write(payload);
                }
            } finally {
                exchange.close();
            }
        });

        // Pre-supply metadata claiming supportsRange=true to specifically test ChunkedDownloader's
        // strictRangeCheck refusal to write 200 at non-zero offsets and automatic single-stream fallback!
        DirectFileMetadata lyingMeta = DirectFileMetadata.builder(baseUrl + "/t2/no-range.bin")
                .finalUrl(baseUrl + "/t2/no-range.bin")
                .contentLength(payload.length)
                .supportsRange(true)
                .build();

        File out = new File(tempFolder.getRoot(), "t2_out.bin");
        ChunkedDownloader downloader = new ChunkedDownloader(http, 4, 64 * 1024);
        DirectDownloadRequest req = DirectDownloadRequest.builder(baseUrl + "/t2/no-range.bin", out)
                .metadata(lyingMeta)
                .strictRangeCheck(true)
                .build();

        downloader.downloadDirect(req, new ProgressListener() {
            @Override
            public void onStart(String label, long totalBytes) {
            }

            @Override
            public void onProgress(String label, long downloadedBytes, long totalBytes) {
            }

            @Override
            public void onComplete(String label, long totalBytes) {
            }

            @Override
            public void onStage(String label, String stage) {
                stages.add(stage);
            }
        }, DownloadControl.NONE);

        assertTrue("Should have triggered FALLBACK_SINGLE_STREAM", stages.contains("FALLBACK_SINGLE_STREAM"));
        assertEquals(expectedSha256, sha256Hex(Files.readAllBytes(out.toPath())));
    }

    @Test
    public void testT3_UnknownLengthChunkedStream() throws Exception {
        final byte[] payload = randomPayload(7L, 180 * 1024 + 31);
        final String expectedSha256 = sha256Hex(payload);
        final AtomicLong reportedTotalOnStart = new AtomicLong(999L);

        server.createContext("/t3/chunked", exchange -> {
            try {
                if ("HEAD".equalsIgnoreCase(exchange.getRequestMethod())) {
                    exchange.sendResponseHeaders(405, -1);
                    return;
                }
                // 0 => Transfer-Encoding: chunked (no Content-Length)
                exchange.sendResponseHeaders(200, 0);
                try (OutputStream os = exchange.getResponseBody()) {
                    os.write(payload);
                }
            } finally {
                exchange.close();
            }
        });

        File out = new File(tempFolder.getRoot(), "t3_chunked.bin");
        ChunkedDownloader downloader = new ChunkedDownloader(http, 4, 64 * 1024);
        DirectDownloadRequest req = DirectDownloadRequest.builder(baseUrl + "/t3/chunked", out).build();

        downloader.downloadDirect(req, new ProgressListener() {
            @Override
            public void onStart(String label, long totalBytes) {
                reportedTotalOnStart.set(totalBytes);
            }

            @Override
            public void onProgress(String label, long downloadedBytes, long totalBytes) {
            }

            @Override
            public void onComplete(String label, long totalBytes) {
            }
        }, DownloadControl.NONE);

        assertEquals(-1L, reportedTotalOnStart.get());
        assertEquals(expectedSha256, sha256Hex(Files.readAllBytes(out.toPath())));
    }

    @Test
    public void testT4_ZeroByteEmptyFileVariants() throws Exception {
        final List<String> receivedRanges = new CopyOnWriteArrayList<String>();

        server.createContext("/t4/empty-416", exchange -> {
            try {
                String range = exchange.getRequestHeaders().getFirst("Range");
                if (range != null) {
                    receivedRanges.add(range);
                    exchange.getResponseHeaders().add("Content-Range", "bytes */0");
                    exchange.sendResponseHeaders(416, -1);
                } else {
                    exchange.sendResponseHeaders(200, -1);
                }
            } finally {
                exchange.close();
            }
        });

        server.createContext("/t4/empty-200", exchange -> {
            try {
                String range = exchange.getRequestHeaders().getFirst("Range");
                if (range != null) {
                    receivedRanges.add(range);
                }
                exchange.getResponseHeaders().add("Content-Length", "0");
                exchange.sendResponseHeaders(200, -1);
            } finally {
                exchange.close();
            }
        });

        ChunkedDownloader downloader = new ChunkedDownloader(http, 4, 64 * 1024);
        String emptySha256 = sha256Hex(new byte[0]);

        File out1 = new File(tempFolder.getRoot(), "empty1.bin");
        downloader.downloadDirect(
                DirectDownloadRequest.builder(baseUrl + "/t4/empty-416", out1)
                        .expectedChecksum("sha256:" + emptySha256)
                        .build(),
                ProgressListener.NOOP, DownloadControl.NONE);
        assertTrue(out1.isFile());
        assertEquals(0L, out1.length());

        File out2 = new File(tempFolder.getRoot(), "empty2.bin");
        downloader.downloadDirect(
                DirectDownloadRequest.builder(baseUrl + "/t4/empty-200", out2).build(),
                ProgressListener.NOOP, DownloadControl.NONE);
        assertTrue(out2.isFile());
        assertEquals(0L, out2.length());

        for (String r : receivedRanges) {
            assertFalse("Must never send invalid negative Range: " + r, r.contains("0--1"));
        }
    }

    @Test
    public void testT7_IfRangeDetectsRemoteChangeAndWeakEtagNotSent() throws Exception {
        final byte[] payloadV1 = randomPayload(101L, 256 * 1024);
        final byte[] payloadV2 = randomPayload(202L, 256 * 1024 + 77);
        final AtomicReference<byte[]> activePayload = new AtomicReference<byte[]>(payloadV1);
        final AtomicReference<String> activeEtag = new AtomicReference<String>("\"etag-v1\"");
        final List<String> seenIfRanges = new CopyOnWriteArrayList<String>();

        server.createContext("/t7/evolving.bin", exchange -> {
            try {
                byte[] cur = activePayload.get();
                String etag = activeEtag.get();
                String ifRange = exchange.getRequestHeaders().getFirst("If-Range");
                if (ifRange != null) {
                    seenIfRanges.add(ifRange);
                }
                String range = exchange.getRequestHeaders().getFirst("Range");
                exchange.getResponseHeaders().add("ETag", etag);

                boolean ifRangeMatches = (ifRange == null || ifRange.equals(etag));
                if (range != null && range.startsWith("bytes=") && ifRangeMatches) {
                    int[] bounds = parseRange(range, cur.length);
                    int len = bounds[1] - bounds[0] + 1;
                    exchange.getResponseHeaders().add("Content-Range",
                            "bytes " + bounds[0] + "-" + bounds[1] + "/" + cur.length);
                    exchange.sendResponseHeaders(206, len);
                    try (OutputStream os = exchange.getResponseBody()) {
                        os.write(cur, bounds[0], len);
                    }
                } else {
                    // RFC 9110: If-Range mismatch -> ignore Range and return full 200 OK
                    exchange.sendResponseHeaders(200, cur.length);
                    try (OutputStream os = exchange.getResponseBody()) {
                        os.write(cur);
                    }
                }
            } finally {
                exchange.close();
            }
        });

        File out = new File(tempFolder.getRoot(), "evolving.bin");
        ChunkedDownloader singleThreadDownloader = new ChunkedDownloader(http, 1, 64 * 1024);
        final DownloadControl pauseControl = new DownloadControl();

        // Phase 1: download first ~2 chunks of V1 then pause
        try {
            singleThreadDownloader.downloadDirect(
                    DirectDownloadRequest.builder(baseUrl + "/t7/evolving.bin", out).build(),
                    new ProgressListener() {
                        @Override
                        public void onStart(String label, long totalBytes) {
                        }

                        @Override
                        public void onProgress(String label, long downloadedBytes, long totalBytes) {
                            if (downloadedBytes >= 128 * 1024) {
                                pauseControl.pause();
                            }
                        }

                        @Override
                        public void onComplete(String label, long totalBytes) {
                        }
                    },
                    pauseControl);
            fail("Expected DownloadPausedException");
        } catch (DownloadPausedException expected) {
        }

        assertTrue("Expected If-Range to carry strong ETag", seenIfRanges.contains("\"etag-v1\""));

        // Swap remote file to V2 with new strong ETag
        activePayload.set(payloadV2);
        activeEtag.set("\"etag-v2\"");

        // Phase 2: resume with stale metadata (simulating mid-flight change on If-Range)
        DirectFileMetadata staleMeta = DirectFileMetadata.builder(baseUrl + "/t7/evolving.bin")
                .finalUrl(baseUrl + "/t7/evolving.bin")
                .contentLength(payloadV1.length)
                .supportsRange(true)
                .etag("\"etag-v1\"")
                .build();

        ChunkedDownloader resumeDownloader = new ChunkedDownloader(http, 4, 64 * 1024);
        resumeDownloader.downloadDirect(
                DirectDownloadRequest.builder(baseUrl + "/t7/evolving.bin", out)
                        .metadata(staleMeta)
                        .build(),
                ProgressListener.NOOP,
                DownloadControl.NONE);

        assertEquals(sha256Hex(payloadV2), sha256Hex(Files.readAllBytes(out.toPath())));

        // Also verify weak ETag is NEVER sent in If-Range
        final List<String> weakIfRanges = new CopyOnWriteArrayList<String>();
        server.createContext("/t7/weak.bin", exchange -> {
            try {
                String ir = exchange.getRequestHeaders().getFirst("If-Range");
                if (ir != null) {
                    weakIfRanges.add(ir);
                }
                exchange.getResponseHeaders().add("ETag", "W/\"weak-123\"");
                String range = exchange.getRequestHeaders().getFirst("Range");
                if (range != null && range.startsWith("bytes=")) {
                    int[] bounds = parseRange(range, payloadV1.length);
                    int len = bounds[1] - bounds[0] + 1;
                    exchange.getResponseHeaders().add("Content-Range",
                            "bytes " + bounds[0] + "-" + bounds[1] + "/" + payloadV1.length);
                    exchange.sendResponseHeaders(206, len);
                    try (OutputStream os = exchange.getResponseBody()) {
                        os.write(payloadV1, bounds[0], len);
                    }
                } else {
                    exchange.sendResponseHeaders(200, payloadV1.length);
                    try (OutputStream os = exchange.getResponseBody()) {
                        os.write(payloadV1);
                    }
                }
            } finally {
                exchange.close();
            }
        });

        File weakOut = new File(tempFolder.getRoot(), "weak.bin");
        resumeDownloader.downloadDirect(
                DirectDownloadRequest.builder(baseUrl + "/t7/weak.bin", weakOut).build(),
                ProgressListener.NOOP,
                DownloadControl.NONE);
        assertTrue("Weak ETag must NEVER be sent in If-Range, saw: " + weakIfRanges, weakIfRanges.isEmpty());
        assertEquals(sha256Hex(payloadV1), sha256Hex(Files.readAllBytes(weakOut.toPath())));
    }

    @Test
    public void testT8_Http416ResetsOnceAndCompletesCleanly() throws Exception {
        final byte[] payload = randomPayload(88L, 100 * 1024);
        final AtomicInteger hits = new AtomicInteger(0);

        server.createContext("/t8/shrunk.bin", exchange -> {
            try {
                hits.incrementAndGet();
                String range = exchange.getRequestHeaders().getFirst("Range");
                if (range != null && range.startsWith("bytes=")) {
                    String spec = range.substring("bytes=".length());
                    int dash = spec.indexOf('-');
                    int start = Integer.parseInt(spec.substring(0, dash));
                    if (start >= payload.length) {
                        exchange.getResponseHeaders().add("Content-Range", "bytes */" + payload.length);
                        exchange.sendResponseHeaders(416, -1);
                        return;
                    }
                    int end = (dash + 1 < spec.length())
                            ? Math.min(Integer.parseInt(spec.substring(dash + 1)), payload.length - 1)
                            : payload.length - 1;
                    int len = end - start + 1;
                    exchange.getResponseHeaders().add("Content-Range",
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
            } finally {
                exchange.close();
            }
        });

        File out = new File(tempFolder.getRoot(), "shrunk.bin");
        File part = new File(out.getAbsolutePath() + ".part");
        // Pre-seed oversized .part (150KB > actual 100KB) with stale metadata claiming 150KB
        Files.write(part.toPath(), new byte[150 * 1024]);
        DirectFileMetadata staleSingleMeta = DirectFileMetadata.builder(baseUrl + "/t8/shrunk.bin")
                .finalUrl(baseUrl + "/t8/shrunk.bin")
                .contentLength(150 * 1024)
                .supportsRange(true)
                .build();

        // Single-stream path triggers 416 or oversized reset -> re-probes -> downloads actual 100KB cleanly
        ChunkedDownloader downloader = new ChunkedDownloader(http, 2); // default chunk threshold 2MB -> single stream
        downloader.downloadDirect(
                DirectDownloadRequest.builder(baseUrl + "/t8/shrunk.bin", out)
                        .metadata(staleSingleMeta)
                        .build(),
                ProgressListener.NOOP,
                DownloadControl.NONE);

        assertEquals(sha256Hex(payload), sha256Hex(Files.readAllBytes(out.toPath())));
        assertTrue("Should not loop on 416 (hits=" + hits.get() + ")", hits.get() <= 5);
    }

    @Test
    public void testT9_RateLimit429FailFast404AndAuthExpired403RefreshResume() throws Exception {
        final byte[] payload = randomPayload(909L, 256 * 1024);

        // Endpoint A: two 429 responses (Retry-After: 1) then succeeds
        final AtomicInteger hits429 = new AtomicInteger(0);
        server.createContext("/t9/rate-limited", exchange -> {
            try {
                int n = hits429.incrementAndGet();
                String range = exchange.getRequestHeaders().getFirst("Range");
                // Allow initial 0-0 probe to succeed, then return 429 twice on actual data requests
                if ("bytes=0-0".equals(range)) {
                    exchange.getResponseHeaders().add("Content-Range", "bytes 0-0/" + payload.length);
                    exchange.sendResponseHeaders(206, 1);
                    try (OutputStream os = exchange.getResponseBody()) {
                        os.write(payload, 0, 1);
                    }
                    return;
                }
                if (n <= 3) {
                    exchange.getResponseHeaders().add("Retry-After", "1");
                    exchange.sendResponseHeaders(429, -1);
                    return;
                }
                if (range != null && range.startsWith("bytes=")) {
                    int[] b = parseRange(range, payload.length);
                    int len = b[1] - b[0] + 1;
                    exchange.getResponseHeaders().add("Content-Range", "bytes " + b[0] + "-" + b[1] + "/" + payload.length);
                    exchange.sendResponseHeaders(206, len);
                    try (OutputStream os = exchange.getResponseBody()) {
                        os.write(payload, b[0], len);
                    }
                } else {
                    exchange.sendResponseHeaders(200, payload.length);
                    try (OutputStream os = exchange.getResponseBody()) {
                        os.write(payload);
                    }
                }
            } finally {
                exchange.close();
            }
        });

        // Endpoint B: 404 fail-fast (must make exactly 1 data request, no retries)
        final AtomicInteger hits404 = new AtomicInteger(0);
        server.createContext("/t9/not-found", exchange -> {
            try {
                hits404.incrementAndGet();
                exchange.sendResponseHeaders(404, -1);
            } finally {
                exchange.close();
            }
        });

        // Endpoint C: expires with 403 after chunk 0 & chunk 1 complete; Endpoint C2 is refreshed signed URL (no ETag!)
        final AtomicInteger expiredUrlHits = new AtomicInteger(0);
        final AtomicInteger refreshedChunk0Hits = new AtomicInteger(0);
        server.createContext("/t9/signed-old", exchange -> {
            try {
                String range = exchange.getRequestHeaders().getFirst("Range");
                if (range != null && range.startsWith("bytes=")) {
                    int[] b = parseRange(range, payload.length);
                    if (b[0] >= 128 * 1024) {
                        exchange.sendResponseHeaders(403, -1);
                        return;
                    }
                    expiredUrlHits.incrementAndGet();
                    int len = b[1] - b[0] + 1;
                    exchange.getResponseHeaders().add("Content-Range", "bytes " + b[0] + "-" + b[1] + "/" + payload.length);
                    exchange.sendResponseHeaders(206, len);
                    try (OutputStream os = exchange.getResponseBody()) {
                        os.write(payload, b[0], len);
                    }
                }
            } finally {
                exchange.close();
            }
        });
        server.createContext("/t9/signed-new", exchange -> {
            try {
                String range = exchange.getRequestHeaders().getFirst("Range");
                if (range != null && range.startsWith("bytes=")) {
                    int[] b = parseRange(range, payload.length);
                    if (b[0] == 0 && b[1] >= 65535) {
                        refreshedChunk0Hits.incrementAndGet();
                    }
                    int len = b[1] - b[0] + 1;
                    exchange.getResponseHeaders().add("Content-Range", "bytes " + b[0] + "-" + b[1] + "/" + payload.length);
                    exchange.sendResponseHeaders(206, len);
                    try (OutputStream os = exchange.getResponseBody()) {
                        os.write(payload, b[0], len);
                    }
                }
            } finally {
                exchange.close();
            }
        });

        // A: 429 succeeds
        File outA = new File(tempFolder.getRoot(), "t9_a.bin");
        ChunkedDownloader dlA = new ChunkedDownloader(http, 2, 64 * 1024);
        dlA.downloadDirect(DirectDownloadRequest.builder(baseUrl + "/t9/rate-limited", outA).build(),
                ProgressListener.NOOP, DownloadControl.NONE);
        assertEquals(sha256Hex(payload), sha256Hex(Files.readAllBytes(outA.toPath())));

        // B: 404 fails fast with exactly 1 request (supply pre-built metadata so probe doesn't double-count)
        File outB = new File(tempFolder.getRoot(), "t9_b.bin");
        DirectFileMetadata meta404 = DirectFileMetadata.builder(baseUrl + "/t9/not-found")
                .finalUrl(baseUrl + "/t9/not-found")
                .contentLength(1024)
                .supportsRange(false)
                .build();
        try {
            dlA.downloadDirect(DirectDownloadRequest.builder(baseUrl + "/t9/not-found", outB).metadata(meta404).build(),
                    ProgressListener.NOOP, DownloadControl.NONE);
            fail("Expected HttpStatusException for 404");
        } catch (HttpStatusException e) {
            assertEquals(404, e.getStatusCode());
            assertEquals("404 must fail fast with 1 request", 1, hits404.get());
        }

        // C: 403 preserves .part/.meta, refresh verifies 4KB prefix and resumes without re-downloading chunks 0 & 1
        File outC = new File(tempFolder.getRoot(), "t9_c.bin");
        File partC = new File(outC.getAbsolutePath() + ".part");
        File metaC = ResumeCheckpoint.metaFileForPart(partC);
        ChunkedDownloader dlStatic = new ChunkedDownloader(http, 1, 64 * 1024);
        try {
            dlStatic.downloadDirect(
                    DirectDownloadRequest.builder(baseUrl + "/t9/signed-old", outC)
                            .dynamicWorkStealing(false)
                            .build(),
                    ProgressListener.NOOP,
                    DownloadControl.NONE);
            fail("Expected DownloadAuthExpiredException");
        } catch (DownloadAuthExpiredException e) {
            assertEquals(403, e.getStatusCode());
        }
        assertTrue(".part must be preserved on 403", partC.isFile());
        assertTrue(".part.meta must be preserved on 403", metaC.isFile());
        ResumeCheckpoint cpBefore = ResumeCheckpoint.loadExisting(partC);
        assertNotNull(cpBefore);
        assertEquals(2, cpBefore.getCompletedChunkCount());

        DirectFileService service = new DirectFileService(http, 2, 64 * 1024, null);
        DirectFileMetadata refreshedMeta = service.verifyAndRefreshExpiredUrl(
                outC, baseUrl + "/t9/signed-new", Collections.<String, String>emptyMap(), null);
        assertEquals(payload.length, refreshedMeta.getContentLength());

        // Resume using refreshed URL & metadata
        service.download(
                DirectDownloadRequest.builder(baseUrl + "/t9/signed-new", outC)
                        .metadata(refreshedMeta)
                        .conflictPolicy(ConflictPolicy.RESUME_IF_MATCH)
                        .build(),
                ProgressListener.NOOP,
                DownloadControl.NONE);

        assertEquals(sha256Hex(payload), sha256Hex(Files.readAllBytes(outC.toPath())));
        assertEquals("Already completed chunk 0 must NOT be re-downloaded after URL refresh",
                0, refreshedChunk0Hits.get());
    }

    @Test
    public void testT10_MidStreamTcpRstRecoversWithoutRedownloadingCompletedPieces() throws Exception {
        final byte[] payload = randomPayload(1010L, 256 * 1024);
        final AtomicBoolean rstInjected = new AtomicBoolean(false);
        final AtomicInteger chunk0Requests = new AtomicInteger(0);

        server.createContext("/t10/rst.bin", exchange -> {
            try {
                String range = exchange.getRequestHeaders().getFirst("Range");
                if (range != null && range.startsWith("bytes=")) {
                    int[] b = parseRange(range, payload.length);
                    if (b[0] == 0 && b[1] > 0) {
                        chunk0Requests.incrementAndGet();
                    }
                    int len = b[1] - b[0] + 1;
                    exchange.getResponseHeaders().add("Content-Range", "bytes " + b[0] + "-" + b[1] + "/" + payload.length);
                    exchange.sendResponseHeaders(206, len);
                    OutputStream os = exchange.getResponseBody();
                    if (b[0] == 0 && b[1] >= 128 * 1024 && rstInjected.compareAndSet(false, true)) {
                        // Write piece 0 completely + half of piece 1, then abruptly close socket!
                        os.write(payload, 0, 64 * 1024 + 16 * 1024);
                        os.flush();
                        exchange.close();
                        return;
                    }
                    os.write(payload, b[0], len);
                    os.close();
                }
            } finally {
                exchange.close();
            }
        });

        File out = new File(tempFolder.getRoot(), "t10_rst.bin");
        // Single worker with Piece-Span: piece 0 completes before RST in piece 1; retry starts from piece 1!
        ChunkedDownloader downloader = new ChunkedDownloader(http, 1, 64 * 1024);
        downloader.downloadDirect(DirectDownloadRequest.builder(baseUrl + "/t10/rst.bin", out).build(),
                ProgressListener.NOOP, DownloadControl.NONE);

        assertTrue(rstInjected.get());
        assertEquals("Piece 0 must only be requested once even after mid-span RST", 1, chunk0Requests.get());
        assertEquals(sha256Hex(payload), sha256Hex(Files.readAllBytes(out.toPath())));
    }

    @Test
    public void testT11_MillisecondPauseCancelAndWindowsHandleCleanup() throws Exception {
        final byte[] payload = randomPayload(1111L, 512 * 1024);

        server.createContext("/t11/slow.bin", exchange -> {
            try {
                String range = exchange.getRequestHeaders().getFirst("Range");
                int start = 0;
                int end = payload.length - 1;
                if (range != null && range.startsWith("bytes=")) {
                    int[] b = parseRange(range, payload.length);
                    start = b[0];
                    end = b[1];
                    exchange.getResponseHeaders().add("Content-Range", "bytes " + start + "-" + end + "/" + payload.length);
                    exchange.sendResponseHeaders(206, end - start + 1);
                } else {
                    exchange.sendResponseHeaders(200, payload.length);
                }
                if (start == 0 && end == 0) {
                    try (OutputStream os = exchange.getResponseBody()) {
                        os.write(payload, 0, 1);
                    }
                    return;
                }
                try (OutputStream os = exchange.getResponseBody()) {
                    int pos = start;
                    while (pos <= end) {
                        int step = Math.min(4096, end - pos + 1);
                        os.write(payload, pos, step);
                        os.flush();
                        pos += step;
                        Thread.sleep(60);
                    }
                } catch (IOException | InterruptedException ignored) {
                }
            } finally {
                exchange.close();
            }
        });

        File out = new File(tempFolder.getRoot(), "t11_cancel.bin");
        File part = new File(out.getAbsolutePath() + ".part");
        File meta = ResumeCheckpoint.metaFileForPart(part);

        // Long read timeout (30s) proves cancel works via DownloadControl.register, NOT socket timeout!
        HttpHelper slowTimeoutHttp = new HttpHelper(ProxyConfig.direct(), 5000, 30_000);
        ChunkedDownloader downloader = new ChunkedDownloader(slowTimeoutHttp, 4, 64 * 1024);
        DownloadControl cancelControl = new DownloadControl();

        Executors.newSingleThreadScheduledExecutor().schedule(cancelControl::cancel, 250L, TimeUnit.MILLISECONDS);
        long t0 = System.nanoTime();
        try {
            downloader.downloadDirect(DirectDownloadRequest.builder(baseUrl + "/t11/slow.bin", out).build(),
                    ProgressListener.NOOP, cancelControl);
            fail("Expected DownloadCancelledException");
        } catch (DownloadCancelledException expected) {
        }
        long elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - t0);

        assertTrue("Cancel must interrupt blocked sockets quickly (<2500ms), got " + elapsedMs + "ms",
                elapsedMs < 2500L);
        assertFalse("Final file must not exist after cancel", out.exists());
        assertFalse(".part must be completely deleted after cancel on Windows", part.exists());
        assertFalse(".part.meta must be completely deleted after cancel on Windows", meta.exists());
    }

    @Test
    public void testT12_StallWatchdogDisconnectsHungStreamAndRecovers() throws Exception {
        final byte[] payload = randomPayload(1212L, 64 * 1024);
        final AtomicInteger dataAttempts = new AtomicInteger(0);

        server.createContext("/t12/hang-once.bin", exchange -> {
            try {
                String range = exchange.getRequestHeaders().getFirst("Range");
                if ("bytes=0-0".equals(range)) {
                    exchange.getResponseHeaders().add("Content-Range", "bytes 0-0/" + payload.length);
                    exchange.sendResponseHeaders(206, 1);
                    try (OutputStream os = exchange.getResponseBody()) {
                        os.write(payload, 0, 1);
                    }
                    return;
                }
                int attempt = dataAttempts.incrementAndGet();
                exchange.sendResponseHeaders(200, payload.length);
                if (attempt == 1) {
                    // Send headers then hang without writing body until watchdog disconnects us
                    try {
                        Thread.sleep(10_000);
                    } catch (InterruptedException ignored) {
                    }
                    return;
                }
                try (OutputStream os = exchange.getResponseBody()) {
                    os.write(payload);
                }
            } finally {
                exchange.close();
            }
        });

        // 15s readTimeout so only the 300ms StallWatchdog can rescue attempt 1 quickly!
        HttpHelper longReadHttp = new HttpHelper(ProxyConfig.direct(), 5000, 15_000);
        ChunkedDownloader downloader = new ChunkedDownloader(longReadHttp, 2);
        File out = new File(tempFolder.getRoot(), "t12_recovered.bin");

        long t0 = System.nanoTime();
        downloader.downloadDirect(
                DirectDownloadRequest.builder(baseUrl + "/t12/hang-once.bin", out)
                        .stallTimeoutMs(300L)
                        .build(),
                ProgressListener.NOOP,
                DownloadControl.NONE);
        long elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - t0);

        assertTrue("Watchdog must recover far faster than 15s readTimeout, took " + elapsedMs + "ms",
                elapsedMs < 6000L);
        assertEquals(2, dataAttempts.get());
        assertEquals(sha256Hex(payload), sha256Hex(Files.readAllBytes(out.toPath())));

        // Variant 2: trickle-stall (16 bytes every 80ms = ~200 B/s < minStallBytesPerSec 1024 B/s)
        // Socket readTimeout (300ms) never fires, yet StallWatchdog aborts & attempt 2 finishes fast!
        final AtomicInteger trickleAttempts = new AtomicInteger(0);
        server.createContext("/t12/trickle-once.bin", exchange -> {
            try {
                String range = exchange.getRequestHeaders().getFirst("Range");
                if ("bytes=0-0".equals(range)) {
                    exchange.getResponseHeaders().add("Content-Range", "bytes 0-0/" + payload.length);
                    exchange.sendResponseHeaders(206, 1);
                    try (OutputStream os = exchange.getResponseBody()) {
                        os.write(payload, 0, 1);
                    }
                    return;
                }
                int attempt = trickleAttempts.incrementAndGet();
                exchange.sendResponseHeaders(200, payload.length);
                try (OutputStream os = exchange.getResponseBody()) {
                    if (attempt == 1) {
                        for (int pos = 0; pos < payload.length; pos += 16) {
                            os.write(payload, pos, Math.min(16, payload.length - pos));
                            os.flush();
                            Thread.sleep(80);
                        }
                    } else {
                        os.write(payload);
                    }
                } catch (IOException | InterruptedException ignored) {
                }
            } finally {
                exchange.close();
            }
        });

        File outTrickle = new File(tempFolder.getRoot(), "t12_trickle_recovered.bin");
        long t1 = System.nanoTime();
        downloader.downloadDirect(
                DirectDownloadRequest.builder(baseUrl + "/t12/trickle-once.bin", outTrickle)
                        .stallTimeoutMs(300L)
                        .minStallBytesPerSec(1024L)
                        .build(),
                ProgressListener.NOOP,
                DownloadControl.NONE);
        long trickleElapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - t1);

        assertTrue("Trickle stall must recover quickly (<6000ms), took " + trickleElapsedMs + "ms",
                trickleElapsedMs < 6000L);
        assertEquals(2, trickleAttempts.get());
        assertEquals(sha256Hex(payload), sha256Hex(Files.readAllBytes(outTrickle.toPath())));
    }

    @Test
    public void testT13_ConflictPoliciesChecksumFailureAndDiskSpaceCheck() throws Exception {
        final byte[] payload = randomPayload(1313L, 32 * 1024);
        final String expectedSha256 = sha256Hex(payload);

        server.createContext("/t13/pkg.tar.gz", exchange -> {
            try {
                exchange.getResponseHeaders().add("Content-Disposition", "attachment; filename=\"pkg.tar.gz\"");
                exchange.sendResponseHeaders(200, payload.length);
                try (OutputStream os = exchange.getResponseBody()) {
                    os.write(payload);
                }
            } finally {
                exchange.close();
            }
        });

        DirectFileService service = new DirectFileService(http, 2);
        Path dir = tempFolder.newFolder("conflicts").toPath();

        // 1. Concurrent AUTO_RENAME claiming must never collide and must preserve .tar.gz compound ext
        DirectFileMetadata meta = service.probe(baseUrl + "/t13/pkg.tar.gz", null);
        ExecutorService pool = Executors.newFixedThreadPool(6);
        Set<String> claimedNames = new HashSet<String>();
        try {
            List<Future<DirectFileService.ResolvedTarget>> futures = new ArrayList<Future<DirectFileService.ResolvedTarget>>();
            for (int i = 0; i < 6; i++) {
                futures.add(pool.submit(new Callable<DirectFileService.ResolvedTarget>() {
                    @Override
                    public DirectFileService.ResolvedTarget call() throws Exception {
                        return service.resolveTargetPath(dir, null, meta, ConflictPolicy.AUTO_RENAME);
                    }
                }));
            }
            for (Future<DirectFileService.ResolvedTarget> f : futures) {
                String name = f.get().getTargetPath().getFileName().toString();
                assertTrue("Duplicate claimed filename: " + name, claimedNames.add(name));
                assertTrue("Compound extension .tar.gz must be preserved: " + name, name.endsWith(".tar.gz"));
            }
        } finally {
            pool.shutdownNow();
        }
        assertEquals(6, claimedNames.size());
        assertTrue(claimedNames.contains("pkg.tar.gz"));
        assertTrue(claimedNames.contains("pkg (1).tar.gz"));

        // 2. SKIP skips when target already exists
        File skipTarget = new File(tempFolder.getRoot(), "existing.bin");
        Files.write(skipTarget.toPath(), "original".getBytes("UTF-8"));
        DirectFileService.DirectDownloadResult skipRes = service.download(
                DirectDownloadRequest.builder(baseUrl + "/t13/pkg.tar.gz", skipTarget)
                        .conflictPolicy(ConflictPolicy.SKIP)
                        .build(),
                ProgressListener.NOOP, DownloadControl.NONE);
        assertTrue(skipRes.isSkipped());
        assertEquals("original", new String(Files.readAllBytes(skipTarget.toPath()), "UTF-8"));

        // 3. OVERWRITE replaces atomically on success; preserves original file on checksum failure
        File overwriteTarget = new File(tempFolder.getRoot(), "overwrite.bin");
        Files.write(overwriteTarget.toPath(), "old-content".getBytes("UTF-8"));
        try {
            service.download(
                    DirectDownloadRequest.builder(baseUrl + "/t13/pkg.tar.gz", overwriteTarget)
                            .conflictPolicy(ConflictPolicy.OVERWRITE)
                            .expectedChecksum("sha256:" + repeat('0', 64))
                            .build(),
                    ProgressListener.NOOP, DownloadControl.NONE);
            fail("Expected ChecksumMismatchException");
        } catch (ChecksumMismatchException e) {
            assertEquals("Original file must be untouched on failed OVERWRITE",
                    "old-content", new String(Files.readAllBytes(overwriteTarget.toPath()), "UTF-8"));
            assertTrue(".part must be preserved on checksum mismatch",
                    new File(overwriteTarget.getAbsolutePath() + ".part").isFile());
        }

        // Now OVERWRITE with correct checksum succeeds
        service.download(
                DirectDownloadRequest.builder(baseUrl + "/t13/pkg.tar.gz", overwriteTarget)
                        .conflictPolicy(ConflictPolicy.OVERWRITE)
                        .expectedChecksum("sha256:" + expectedSha256)
                        .build(),
                ProgressListener.NOOP, DownloadControl.NONE);
        assertArrayEquals(payload, Files.readAllBytes(overwriteTarget.toPath()));

        // 4. InsufficientDiskSpaceException triggers before writing
        File diskTarget = new File(tempFolder.getRoot(), "no_space.bin");
        try {
            service.download(
                    DirectDownloadRequest.builder(baseUrl + "/t13/pkg.tar.gz", diskTarget)
                            .diskReserveBytes(Long.MAX_VALUE / 4L)
                            .build(),
                    ProgressListener.NOOP, DownloadControl.NONE);
            fail("Expected InsufficientDiskSpaceException");
        } catch (InsufficientDiskSpaceException e) {
            assertTrue(e.getRequiredBytes() > e.getAvailableBytes());
            assertFalse("Empty placeholder .part must be cleaned up on preflight disk failure",
                    new File(diskTarget.getAbsolutePath() + ".part").exists());
        }
    }

    private static int[] parseRange(String rangeHeader, int totalLen) {
        String spec = rangeHeader.substring("bytes=".length()).trim();
        int dash = spec.indexOf('-');
        int start = Integer.parseInt(spec.substring(0, dash));
        int end = (dash + 1 < spec.length())
                ? Math.min(Integer.parseInt(spec.substring(dash + 1)), totalLen - 1)
                : totalLen - 1;
        return new int[]{start, end};
    }

    private static byte[] randomPayload(long seed, int size) {
        byte[] data = new byte[size];
        new Random(seed).nextBytes(data);
        return data;
    }

    private static String sha256Hex(byte[] data) throws Exception {
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        byte[] digest = md.digest(data);
        StringBuilder sb = new StringBuilder(digest.length * 2);
        for (byte b : digest) {
            sb.append(String.format(Locale.ROOT, "%02x", b & 0xFF));
        }
        return sb.toString();
    }

    private static String repeat(char c, int count) {
        StringBuilder sb = new StringBuilder(count);
        for (int i = 0; i < count; i++) {
            sb.append(c);
        }
        return sb.toString();
    }
}
