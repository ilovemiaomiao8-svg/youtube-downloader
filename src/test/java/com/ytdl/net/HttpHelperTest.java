package com.ytdl.net;

import com.sun.net.httpserver.HttpServer;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.time.Instant;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

public class HttpHelperTest {

    @Rule
    public TemporaryFolder tempFolder = new TemporaryFolder();

    private HttpServer serverA;
    private HttpServer serverB;
    private ExecutorService executorA;
    private ExecutorService executorB;
    private String baseUrlA;
    private String baseUrlB;
    private HttpHelper http;

    @Before
    public void setUp() throws IOException {
        serverA = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        executorA = Executors.newCachedThreadPool();
        serverA.setExecutor(executorA);

        serverB = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        executorB = Executors.newCachedThreadPool();
        serverB.setExecutor(executorB);

        baseUrlA = "http://127.0.0.1:" + serverA.getAddress().getPort();
        baseUrlB = "http://127.0.0.1:" + serverB.getAddress().getPort();
        http = new HttpHelper(ProxyConfig.direct(), 5000, 5000);
    }

    @After
    public void tearDown() {
        if (serverA != null) {
            serverA.stop(0);
        }
        if (serverB != null) {
            serverB.stop(0);
        }
        if (executorA != null) {
            executorA.shutdownNow();
        }
        if (executorB != null) {
            executorB.shutdownNow();
        }
    }

    @Test
    public void testMultiHopRedirectEncodingAndCrossOriginCredentialStripping() throws IOException {
        final AtomicReference<String> serverBAuth = new AtomicReference<String>("NOT_HIT");
        final AtomicReference<String> serverBCookie = new AtomicReference<String>("NOT_HIT");
        final AtomicReference<String> serverBMethod = new AtomicReference<String>();
        final AtomicReference<String> serverBUa = new AtomicReference<String>();
        final AtomicReference<String> serverBEncoding = new AtomicReference<String>();

        serverA.createContext("/start", ex -> {
            // Relative redirect with unescaped spaces and brackets
            ex.getResponseHeaders().set("Location", "/step two [v1]");
            ex.sendResponseHeaders(302, -1);
            ex.close();
        });
        serverA.createContext("/step two [v1]", ex -> {
            // 307 cross-origin redirect to serverB (different port = different origin)
            ex.getResponseHeaders().set("Location", baseUrlB + "/final");
            ex.sendResponseHeaders(307, -1);
            ex.close();
        });
        serverB.createContext("/final", ex -> {
            serverBAuth.set(ex.getRequestHeaders().getFirst("Authorization"));
            serverBCookie.set(ex.getRequestHeaders().getFirst("Cookie"));
            serverBMethod.set(ex.getRequestMethod());
            serverBUa.set(ex.getRequestHeaders().getFirst("User-Agent"));
            serverBEncoding.set(ex.getRequestHeaders().getFirst("Accept-Encoding"));
            ex.sendResponseHeaders(200, -1);
            ex.close();
        });

        serverA.start();
        serverB.start();

        Map<String, String> headers = new LinkedHashMap<String, String>();
        headers.put("Authorization", "Bearer top-secret");
        headers.put("Cookie", "session=originA");

        try (HttpHelper.OpenedConnection opened = http.openRequest("HEAD", baseUrlA + "/start", headers)) {
            assertEquals(200, opened.getStatusCode());
            assertEquals(baseUrlB + "/final", opened.getFinalUrl());
            assertEquals(2, opened.getRedirectCount());
            assertEquals("HEAD", serverBMethod.get());
            assertNull("Authorization must be stripped on cross-origin redirect", serverBAuth.get());
            assertNull("Cookie must be stripped on cross-origin redirect", serverBCookie.get());
            assertEquals(HttpHelper.DEFAULT_USER_AGENT, serverBUa.get());
            assertEquals("identity", serverBEncoding.get());
        }
    }

    @Test
    public void testRedirectLoopAndMaxRedirectsRejected() throws IOException {
        serverA.createContext("/loop1", ex -> {
            ex.getResponseHeaders().set("Location", "/loop2");
            ex.sendResponseHeaders(302, -1);
            ex.close();
        });
        serverA.createContext("/loop2", ex -> {
            ex.getResponseHeaders().set("Location", "/loop1");
            ex.sendResponseHeaders(302, -1);
            ex.close();
        });
        for (int i = 0; i <= 11; i++) {
            final int next = i + 1;
            serverA.createContext("/hop" + i, ex -> {
                ex.getResponseHeaders().set("Location", "/hop" + next);
                ex.sendResponseHeaders(302, -1);
                ex.close();
            });
        }
        serverA.start();

        try (HttpHelper.OpenedConnection ignored = http.openRequest("GET", baseUrlA + "/loop1", null)) {
            fail("Expected redirect loop IOException");
        } catch (IOException expected) {
            assertTrue(expected.getMessage().toLowerCase().contains("loop"));
        }

        try (HttpHelper.OpenedConnection ignored = http.openRequest("GET", baseUrlA + "/hop0", null)) {
            fail("Expected too many redirects IOException");
        } catch (IOException expected) {
            assertTrue(expected.getMessage().toLowerCase().contains("too many redirects"));
        }
    }

    @Test
    public void testSchemeAllowlistHeaderInjectionAndBlockPrivateNet() throws IOException {
        try {
            http.openRequest("GET", "file:///etc/passwd", null);
            fail("Expected non-http scheme rejection");
        } catch (IOException expected) {
            assertTrue(expected.getMessage().contains("Unsupported URL scheme"));
        }

        try {
            http.openRequest("GET", baseUrlA + "/x", Collections.singletonMap("X-Test", "val\r\nInjected: 1"));
            fail("Expected header injection rejection");
        } catch (IOException expected) {
            assertTrue(expected.getMessage().contains("Illegal control character"));
        }

        HttpHelper strictHttp = http.withBlockPrivateNet(true);
        try {
            strictHttp.openRequest("GET", baseUrlA + "/x", null);
            fail("Expected private network block");
        } catch (IOException expected) {
            assertTrue(expected.getMessage().contains("private/local"));
        }
    }

    @Test
    public void testPrivateAndLocalAddressClassification() throws Exception {
        assertTrue(HttpHelper.isPrivateOrLocalAddress(InetAddress.getByName("127.0.0.1")));
        assertTrue(HttpHelper.isPrivateOrLocalAddress(InetAddress.getByName("10.0.0.1")));
        assertTrue(HttpHelper.isPrivateOrLocalAddress(InetAddress.getByName("172.16.5.1")));
        assertTrue(HttpHelper.isPrivateOrLocalAddress(InetAddress.getByName("192.168.1.10")));
        assertTrue(HttpHelper.isPrivateOrLocalAddress(InetAddress.getByName("169.254.169.254")));
        assertTrue(HttpHelper.isPrivateOrLocalAddress(InetAddress.getByName("100.64.0.1")));
        assertTrue(HttpHelper.isPrivateOrLocalAddress(InetAddress.getByName("0.0.0.0")));
        assertTrue(HttpHelper.isPrivateOrLocalAddress(InetAddress.getByName("::1")));
        assertTrue(HttpHelper.isPrivateOrLocalAddress(InetAddress.getByName("fc00::1")));
        assertTrue(HttpHelper.isPrivateOrLocalAddress(InetAddress.getByName("fe80::1")));
        assertTrue(HttpHelper.isPrivateOrLocalUri(URI.create("http://localhost:8080/a"), false));

        assertFalse(HttpHelper.isPrivateOrLocalAddress(InetAddress.getByName("8.8.8.8")));
        assertFalse(HttpHelper.isPrivateOrLocalAddress(InetAddress.getByName("1.1.1.1")));
        assertFalse(HttpHelper.isPrivateOrLocalAddress(InetAddress.getByName("172.32.0.1")));
    }

    @Test
    public void testCookieFileRecomputedOnRedirect() throws IOException {
        File cookieFile = tempFolder.newFile("redir_cookies.txt");
        String content = "127.0.0.1\tFALSE\t/target\tFALSE\t0\tredir_tok\tval999\n";
        Files.write(cookieFile.toPath(), content.getBytes(StandardCharsets.UTF_8));

        final AtomicReference<String> receivedCookie = new AtomicReference<String>();
        serverA.createContext("/go", ex -> {
            ex.getResponseHeaders().set("Location", baseUrlB + "/target/file.bin");
            ex.sendResponseHeaders(302, -1);
            ex.close();
        });
        serverB.createContext("/target/file.bin", ex -> {
            receivedCookie.set(ex.getRequestHeaders().getFirst("Cookie"));
            byte[] data = "ok".getBytes(StandardCharsets.UTF_8);
            ex.sendResponseHeaders(200, data.length);
            try (OutputStream os = ex.getResponseBody()) {
                os.write(data);
            }
        });
        serverA.start();
        serverB.start();

        try (HttpHelper.OpenedConnection opened = http.withCookieFile(cookieFile.toPath())
                .openRequest("GET", baseUrlA + "/go", null)) {
            assertEquals(200, opened.getStatusCode());
            assertEquals("redir_tok=val999", receivedCookie.get());
        }
    }

    @Test
    public void testHttpStatusExceptionClassificationAndRetryAfter() {
        Map<String, List<String>> h1 = Collections.singletonMap("Retry-After", Collections.singletonList("15"));
        HttpStatusException e429 = new HttpStatusException(429, "https://example.com/a", h1, "slow down");
        assertTrue(e429.isRetryable());
        assertFalse(e429.isPermanentClientError());
        assertEquals(15L, e429.parseRetryAfterSeconds());

        Instant base = Instant.parse("2026-12-12T00:00:00Z");
        assertEquals(30L, HttpStatusException.parseRetryAfterSeconds("Sat, 12 Dec 2026 00:00:30 GMT", base));

        HttpStatusException e403 = new HttpStatusException(403, "https://example.com/a", null, "expired");
        assertTrue(e403.isAuthExpired());
        assertFalse(e403.isRetryable());

        HttpStatusException e404 = new HttpStatusException(404, "https://example.com/a", null, "missing");
        assertTrue(e404.isPermanentClientError());
        assertNotNull(e404.getMessage());
    }
}
