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
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

public class ChunkedDownloaderTest {

    @Rule
    public TemporaryFolder tempFolder = new TemporaryFolder();

    private HttpServer server;
    private byte[] payload;
    private final AtomicBoolean failFirstChunkOnce = new AtomicBoolean(true);

    @Before
    public void setUp() throws IOException {
        payload = new byte[300 * 1024]; // 300 KB deterministic test payload
        new Random(42L).nextBytes(payload);

        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.setExecutor(Executors.newFixedThreadPool(4));

        // Range-capable endpoint that injects one transient 503 failure to verify retry + byte integrity
        server.createContext("/video", new HttpHandler() {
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
                        String[] parts = rangeHeader.substring("bytes=".length()).split("-");
                        int start = Integer.parseInt(parts[0]);
                        int end = Math.min(Integer.parseInt(parts[1]), payload.length - 1);

                        if (start > 0 && failFirstChunkOnce.compareAndSet(true, false)) {
                            exchange.sendResponseHeaders(503, -1);
                            return;
                        }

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

        // Streaming endpoint without Content-Length
        server.createContext("/stream-unknown", new HttpHandler() {
            @Override
            public void handle(HttpExchange exchange) throws IOException {
                try {
                    if ("HEAD".equalsIgnoreCase(exchange.getRequestMethod())) {
                        exchange.sendResponseHeaders(405, -1);
                        return;
                    }
                    exchange.sendResponseHeaders(200, 0); // chunked transfer encoding
                    OutputStream os = exchange.getResponseBody();
                    os.write(payload);
                    os.close();
                } finally {
                    exchange.close();
                }
            }
        });

        // Endpoint requiring Referer header (simulating Bilibili CDN anti-hotlink)
        server.createContext("/referer-protected", new HttpHandler() {
            @Override
            public void handle(HttpExchange exchange) throws IOException {
                try {
                    String referer = exchange.getRequestHeaders().getFirst("Referer");
                    if (!"https://www.bilibili.com/".equals(referer)) {
                        exchange.sendResponseHeaders(403, -1);
                        return;
                    }
                    if ("HEAD".equalsIgnoreCase(exchange.getRequestMethod())) {
                        exchange.getResponseHeaders().add("Content-Length", String.valueOf(payload.length));
                        exchange.sendResponseHeaders(200, -1);
                        return;
                    }
                    String rangeHeader = exchange.getRequestHeaders().getFirst("Range");
                    if (rangeHeader != null && rangeHeader.startsWith("bytes=")) {
                        String[] parts = rangeHeader.substring("bytes=".length()).split("-");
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

        // Broken primary endpoint that always returns 403 (tests backup URL failover)
        server.createContext("/always-403", new HttpHandler() {
            @Override
            public void handle(HttpExchange exchange) throws IOException {
                try {
                    exchange.sendResponseHeaders(403, -1);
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
    public void testMultiThreadedChunkedDownloadWithRetry() throws IOException {
        HttpHelper http = new HttpHelper(ProxyConfig.direct(), 5000, 5000);
        ChunkedDownloader downloader = new ChunkedDownloader(http, 4, 64 * 1024);

        File out = new File(tempFolder.getRoot(), "chunked.bin");
        String url = "http://127.0.0.1:" + server.getAddress().getPort() + "/video";
        downloader.downloadUrl(url, -1L, "TestAgent/1.0", out, "test", ProgressListener.NOOP);

        assertTrue(out.isFile());
        byte[] actual = Files.readAllBytes(out.toPath());
        assertEquals(payload.length, actual.length);
        assertArrayEquals(payload, actual);
    }

    @Test
    public void testUnknownLengthSingleStreamFallback() throws IOException {
        HttpHelper http = new HttpHelper(ProxyConfig.direct(), 5000, 5000);
        ChunkedDownloader downloader = new ChunkedDownloader(http, 4);

        File out = new File(tempFolder.getRoot(), "unknown.bin");
        String url = "http://127.0.0.1:" + server.getAddress().getPort() + "/stream-unknown";
        downloader.downloadUrl(url, -1L, "TestAgent/1.0", out, "test", ProgressListener.NOOP);

        assertTrue(out.isFile());
        byte[] actual = Files.readAllBytes(out.toPath());
        assertArrayEquals(payload, actual);
    }

    @Test
    public void testRefererHeaderAndBackupUrlFailover() throws IOException {
        HttpHelper http = new HttpHelper(ProxyConfig.direct(), 5000, 5000);
        ChunkedDownloader downloader = new ChunkedDownloader(http, 4, 64 * 1024);

        int port = server.getAddress().getPort();
        String brokenPrimary = "http://127.0.0.1:" + port + "/always-403";
        String workingBackup = "http://127.0.0.1:" + port + "/referer-protected";

        Map<String, String> extraHeaders = new LinkedHashMap<String, String>();
        extraHeaders.put("Referer", "https://www.bilibili.com/");

        File out = new File(tempFolder.getRoot(), "bilibili_failover.bin");
        downloader.downloadUrl(brokenPrimary, -1L, "TestAgent/1.0", extraHeaders,
                Collections.singletonList(workingBackup), out, "test", ProgressListener.NOOP);

        assertTrue(out.isFile());
        byte[] actual = Files.readAllBytes(out.toPath());
        assertArrayEquals(payload, actual);
    }

    @Test
    public void testAppendRangeQueryHelper() {
        assertEquals("https://rr1.googlevideo.com/videoplayback?id=1&range=0-99",
                ChunkedDownloader.appendRangeQuery("https://rr1.googlevideo.com/videoplayback?id=1", 0, 99));
        assertEquals("https://rr1.googlevideo.com/videoplayback?id=1&range=100-199",
                ChunkedDownloader.appendRangeQuery("https://rr1.googlevideo.com/videoplayback?id=1&range=0-99", 100, 199));
    }
}
