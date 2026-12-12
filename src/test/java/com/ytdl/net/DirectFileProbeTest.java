package com.ytdl.net;

import com.sun.net.httpserver.HttpServer;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Base64;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

public class DirectFileProbeTest {

    private HttpServer server;
    private ExecutorService executor;
    private String baseUrl;
    private DirectFileProbe probe;

    @Before
    public void setUp() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        executor = Executors.newCachedThreadPool();
        server.setExecutor(executor);
        baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();
        probe = new DirectFileProbe(new HttpHelper(ProxyConfig.direct(), 5000, 5000));
    }

    @After
    public void tearDown() {
        if (server != null) {
            server.stop(0);
        }
        if (executor != null) {
            executor.shutdownNow();
        }
    }

    @Test
    public void testProbe206RangeWithRfc8187FilenameAndValidators() throws Exception {
        byte[] sampleHash = MessageDigest.getInstance("SHA-256").digest("abc".getBytes(StandardCharsets.UTF_8));
        String b64Hash = Base64.getEncoder().encodeToString(sampleHash);

        server.createContext("/release", ex -> {
            assertEquals("GET", ex.getRequestMethod());
            assertEquals("bytes=0-0", ex.getRequestHeaders().getFirst("Range"));
            assertEquals("identity", ex.getRequestHeaders().getFirst("Accept-Encoding"));

            ex.getResponseHeaders().set("Content-Range", "bytes 0-0/10485760");
            ex.getResponseHeaders().set("Content-Disposition",
                    "attachment; filename=\"fallback.zip\"; filename*=UTF-8''%E5%AE%89%E8%A3%85%E5%8C%85.zip");
            ex.getResponseHeaders().set("Content-Type", "application/zip");
            ex.getResponseHeaders().set("ETag", "\"strong-etag-123\"");
            ex.getResponseHeaders().set("Last-Modified", "Fri, 11 Dec 2026 12:00:00 GMT");
            ex.getResponseHeaders().set("Date", "Sat, 12 Dec 2026 01:00:00 GMT");
            ex.getResponseHeaders().set("Repr-Digest", "sha-256=:" + b64Hash + ":");
            ex.sendResponseHeaders(206, 1);
            try (OutputStream os = ex.getResponseBody()) {
                os.write('X');
            }
        });
        server.start();

        DirectFileMetadata meta = probe.probe(baseUrl + "/release", null);
        assertEquals(206, meta.getProbeStatusCode());
        assertEquals(10485760L, meta.getContentLength());
        assertTrue(meta.isSupportsRange());
        assertEquals("\u5B89\u88C5\u5305.zip", meta.getSuggestedFilename());
        assertEquals(DirectFileMetadata.FilenameSource.CONTENT_DISPOSITION_STAR, meta.getFilenameSource());
        assertEquals("\"strong-etag-123\"", meta.getStrongIfRangeValidator());
        assertFalse(meta.isEtagWeak());
        assertNotNull(meta.getServerDigest());
        assertTrue(meta.getServerDigest().startsWith("sha256:"));
        assertFalse(meta.isHtmlWarning());
        assertFalse(meta.isTorrentContent());
    }

    @Test
    public void testProbe200FallbackKnownAndChunkedUnknownLength() throws IOException {
        server.createContext("/no-range.bin", ex -> {
            byte[] payload = new byte[128];
            ex.getResponseHeaders().set("Content-Type", "application/octet-stream");
            ex.sendResponseHeaders(200, payload.length);
            try (OutputStream os = ex.getResponseBody()) {
                os.write(payload);
            }
        });
        server.createContext("/chunked", ex -> {
            ex.getResponseHeaders().set("Content-Type", "application/pdf");
            ex.sendResponseHeaders(200, 0); // chunked, no Content-Length
            try (OutputStream os = ex.getResponseBody()) {
                os.write("PDF".getBytes(StandardCharsets.UTF_8));
            }
        });
        server.start();

        DirectFileMetadata known = probe.probe(baseUrl + "/no-range.bin", null);
        assertFalse(known.isSupportsRange());
        assertEquals(128L, known.getContentLength());
        assertEquals("no-range.bin", known.getSuggestedFilename());

        DirectFileMetadata unknown = probe.probe(baseUrl + "/chunked", null);
        assertFalse(unknown.isSupportsRange());
        assertEquals(-1L, unknown.getContentLength());
        assertEquals("chunked.pdf", unknown.getSuggestedFilename());
    }

    @Test
    public void testProbe206WithGzipEncodingForcesSingleStream() throws IOException {
        server.createContext("/gzipped.txt", ex -> {
            ex.getResponseHeaders().set("Content-Range", "bytes 0-0/5000");
            ex.getResponseHeaders().set("Content-Encoding", "gzip");
            ex.sendResponseHeaders(206, 1);
            try (OutputStream os = ex.getResponseBody()) {
                os.write(0);
            }
        });
        server.start();

        DirectFileMetadata meta = probe.probe(baseUrl + "/gzipped.txt", null);
        assertFalse("Compressed response must disable Range chunking", meta.isSupportsRange());
        assertEquals(-1L, meta.getContentLength());
    }

    @Test
    public void testProbe416EmptyFileConfirmed() throws IOException {
        server.createContext("/empty.dat", ex -> {
            ex.getResponseHeaders().set("Content-Range", "bytes */0");
            ex.sendResponseHeaders(416, -1);
            ex.close();
        });
        server.start();

        DirectFileMetadata meta = probe.probe(baseUrl + "/empty.dat", null);
        assertTrue(meta.isEmptyFile());
        assertEquals(0L, meta.getContentLength());
        assertFalse(meta.isSupportsRange());
        assertEquals("empty.dat", meta.getSuggestedFilename());
    }

    @Test
    public void testProbe405FallsBackToHead() throws IOException {
        final AtomicInteger headHits = new AtomicInteger();
        server.createContext("/head-only.iso", ex -> {
            if ("GET".equals(ex.getRequestMethod())) {
                ex.sendResponseHeaders(405, -1);
                ex.close();
                return;
            }
            headHits.incrementAndGet();
            ex.getResponseHeaders().set("Content-Length", "9876543");
            ex.getResponseHeaders().set("Content-Type", "application/x-iso9660-image");
            ex.sendResponseHeaders(200, -1);
            ex.close();
        });
        server.start();

        DirectFileMetadata meta = probe.probe(baseUrl + "/head-only.iso", null);
        assertEquals(1, headHits.get());
        assertEquals(9876543L, meta.getContentLength());
        assertFalse(meta.isSupportsRange());
        assertEquals("head-only.iso", meta.getSuggestedFilename());
    }

    @Test
    public void testProbeFailFast404AndHtmlWarningAndTorrentDetection() throws IOException {
        server.createContext("/missing", ex -> {
            byte[] err = "File not found".getBytes(StandardCharsets.UTF_8);
            ex.sendResponseHeaders(404, err.length);
            try (OutputStream os = ex.getResponseBody()) {
                os.write(err);
            }
        });
        server.createContext("/login", ex -> {
            byte[] html = "<html>login</html>".getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().set("Content-Type", "text/html; charset=UTF-8");
            ex.sendResponseHeaders(200, html.length);
            try (OutputStream os = ex.getResponseBody()) {
                os.write(html);
            }
        });
        server.createContext("/dynamic-bt", ex -> {
            ex.getResponseHeaders().set("Content-Type", "application/x-bittorrent");
            ex.getResponseHeaders().set("Content-Range", "bytes 0-0/2048");
            ex.sendResponseHeaders(206, 1);
            try (OutputStream os = ex.getResponseBody()) {
                os.write('d');
            }
        });
        server.start();

        try {
            probe.probe(baseUrl + "/missing", null);
            fail("Expected HttpStatusException for 404");
        } catch (HttpStatusException expected) {
            assertEquals(404, expected.getStatusCode());
            assertTrue(expected.isPermanentClientError());
            assertTrue(expected.getResponseSnippet().contains("File not found"));
        }

        DirectFileMetadata htmlMeta = probe.probe(baseUrl + "/login", null);
        assertTrue(htmlMeta.isHtmlWarning());

        DirectFileMetadata btMeta = probe.probe(baseUrl + "/dynamic-bt", null);
        assertTrue(btMeta.isTorrentContent());
        assertEquals("dynamic-bt.torrent", btMeta.getSuggestedFilename());
    }

    @Test
    public void testContentDispositionAndUrlFilenameParsers() {
        // Quoted semicolon and filename* precedence
        DirectFileProbe.ContentDispositionInfo cd1 = DirectFileProbe.parseContentDisposition(
                "attachment; filename=\"a;b.zip\"; filename*=UTF-8''my%20file+v1.zip");
        assertNotNull(cd1);
        assertTrue(cd1.isAttachment());
        assertTrue(cd1.isFromExtendedParam());
        assertEquals("my file+v1.zip", cd1.getFilename());

        // RFC 2047 Base64 UTF-8
        String b64 = Base64.getEncoder().encodeToString("测试文档.pdf".getBytes(StandardCharsets.UTF_8));
        DirectFileProbe.ContentDispositionInfo cd2 = DirectFileProbe.parseContentDisposition(
                "attachment; filename=\"=?UTF-8?B?" + b64 + "?=\"");
        assertEquals("测试文档.pdf", cd2.getFilename());

        // Raw UTF-8 bytes misread as ISO-8859-1 mojibake
        String mojibake = new String("中文包.7z".getBytes(StandardCharsets.UTF_8), StandardCharsets.ISO_8859_1);
        DirectFileProbe.ContentDispositionInfo cd3 = DirectFileProbe.parseContentDisposition(
                "attachment; filename=\"" + mojibake + "\"");
        assertEquals("中文包.7z", cd3.getFilename());

        // URL path preserves '+' literally
        assertEquals("c++_guide+v2.pdf",
                DirectFileProbe.extractFilenameFromUrl("https://example.com/files/c++_guide+v2.pdf?sig=1#top"));

        // S3/OSS response-content-disposition query param
        assertEquals("signed_pack.zip",
                DirectFileProbe.extractFilenameFromUrl(
                        "https://bucket.s3.amazonaws.com/opaque-id?response-content-disposition=attachment%3B%20filename%3D%22signed_pack.zip%22"));

        // Dynamic endpoint fallback to attname query param
        assertEquals("report 2026.xlsx",
                DirectFileProbe.extractFilenameFromUrl("https://cdn.example.com/download?attname=report%202026.xlsx"));

        // MIME mapping
        assertNull(DirectFileProbe.extensionForMimeType("application/octet-stream"));
        assertEquals(".zip", DirectFileProbe.extensionForMimeType("application/zip; charset=binary"));
    }

    @Test
    public void testIfRangeValidatorSelectionRfc9110() {
        // Weak ETag must NOT be used; falls back to Last-Modified when Date - Last-Modified >= 1s
        DirectFileMetadata weakWithStrongLm = DirectFileMetadata.builder("https://example.com/a")
                .etag("W/\"weak-1\"")
                .lastModified("Fri, 11 Dec 2026 12:00:00 GMT")
                .serverDate("Fri, 11 Dec 2026 12:00:05 GMT")
                .build();
        assertTrue(weakWithStrongLm.isEtagWeak());
        assertEquals("Fri, 11 Dec 2026 12:00:00 GMT", weakWithStrongLm.getStrongIfRangeValidator());

        // Weak ETag + same-second Last-Modified -> null (must not emit unsafe If-Range)
        DirectFileMetadata weakWithSameSecondLm = DirectFileMetadata.builder("https://example.com/a")
                .etag("W/\"weak-1\"")
                .lastModified("Fri, 11 Dec 2026 12:00:05 GMT")
                .serverDate("Fri, 11 Dec 2026 12:00:05 GMT")
                .build();
        assertNull(weakWithSameSecondLm.getStrongIfRangeValidator());
    }
}
