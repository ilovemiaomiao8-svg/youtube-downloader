package com.ytdl.nas.webdav;

import com.sun.net.httpserver.HttpServer;
import com.ytdl.download.DownloadControl;
import com.ytdl.nas.NasConfig;
import com.ytdl.nas.NasDownloadSpec;
import com.ytdl.nas.NasRemoteEntry;
import com.ytdl.nas.dsm.SynologyFileStationClient;
import com.ytdl.nas.security.NasHttpFactory;
import com.ytdl.nas.security.NasSecretStore;
import com.ytdl.net.HttpHelper;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

public class WebDavClientMockServerTest {

    @Rule
    public TemporaryFolder tempFolder = new TemporaryFolder();

    private HttpServer server;
    private NasConfig config;
    private NasSecretStore secretStore;
    private final Map<String, byte[]> storedFiles = new ConcurrentHashMap<String, byte[]>();
    private final Map<String, Boolean> createdDirs = new ConcurrentHashMap<String, Boolean>();
    private final AtomicReference<String> lastPutContentLength = new AtomicReference<String>("");
    private final AtomicReference<String> lastPutTransferEncoding = new AtomicReference<String>("");

    @Before
    public void setUp() throws Exception {
        secretStore = new NasSecretStore(tempFolder.getRoot().toPath().resolve("dav.key"), false);
        String expectedAuth = "Basic " + Base64.getEncoder()
                .encodeToString("davuser:davpass123".getBytes(StandardCharsets.UTF_8));

        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            String auth = exchange.getRequestHeaders().getFirst("Authorization");
            if (!expectedAuth.equals(auth)) {
                exchange.sendResponseHeaders(401, -1);
                exchange.close();
                return;
            }
            String method = exchange.getRequestMethod();
            String rawPath = exchange.getRequestURI().getRawPath();

            if ("PROPFIND".equalsIgnoreCase(method)) {
                String depth = exchange.getRequestHeaders().getFirst("Depth");
                String xml;
                if ("0".equals(depth)) {
                    xml = "<?xml version=\"1.0\" encoding=\"utf-8\"?>"
                            + "<D:multistatus xmlns:D=\"DAV:\">"
                            + "<D:response><D:href>/</D:href><D:propstat><D:prop>"
                            + "<D:resourcetype><D:collection/></D:resourcetype>"
                            + "</D:prop><D:status>HTTP/1.1 200 OK</D:status></D:propstat></D:response>"
                            + "</D:multistatus>";
                } else {
                    xml = "<?xml version=\"1.0\" encoding=\"utf-8\"?>"
                            + "<D:multistatus xmlns:D=\"DAV:\">"
                            + "<D:response><D:href>/downloads/</D:href><D:propstat><D:prop>"
                            + "<D:resourcetype><D:collection/></D:resourcetype>"
                            + "</D:prop><D:status>HTTP/1.1 200 OK</D:status></D:propstat></D:response>"
                            + "<D:response><D:href>/downloads/My%20Movie%204K.mkv</D:href><D:propstat><D:prop>"
                            + "<D:displayname>My Movie 4K.mkv</D:displayname>"
                            + "<D:getcontentlength>4096</D:getcontentlength>"
                            + "<D:getetag>\"etag-1\"</D:getetag>"
                            + "</D:prop><D:status>HTTP/1.1 200 OK</D:status></D:propstat></D:response>"
                            + "<D:response><D:href>/downloads/@eaDir/</D:href><D:propstat><D:prop>"
                            + "<D:resourcetype><D:collection/></D:resourcetype>"
                            + "</D:prop><D:status>HTTP/1.1 200 OK</D:status></D:propstat></D:response>"
                            + "<D:response><D:href>/downloads/Season%201/</D:href><D:propstat><D:prop>"
                            + "<D:resourcetype><D:collection/></D:resourcetype>"
                            + "</D:prop><D:status>HTTP/1.1 200 OK</D:status></D:propstat></D:response>"
                            + "</D:multistatus>";
                }
                byte[] bytes = xml.getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "application/xml; charset=utf-8");
                exchange.sendResponseHeaders(207, bytes.length);
                try (OutputStream os = exchange.getResponseBody()) {
                    os.write(bytes);
                }
            } else if ("MKCOL".equalsIgnoreCase(method)) {
                boolean already = createdDirs.putIfAbsent(rawPath, Boolean.TRUE) != null;
                exchange.sendResponseHeaders(already ? 405 : 201, -1);
                exchange.close();
            } else if ("PUT".equalsIgnoreCase(method)) {
                lastPutContentLength.set(exchange.getRequestHeaders().getFirst("Content-Length"));
                lastPutTransferEncoding.set(exchange.getRequestHeaders().getFirst("Transfer-Encoding"));
                byte[] body = readAll(exchange.getRequestBody());
                storedFiles.put(rawPath, body);
                exchange.sendResponseHeaders(201, -1);
                exchange.close();
            } else if ("GET".equalsIgnoreCase(method)) {
                byte[] data = storedFiles.get(rawPath);
                if (data == null) {
                    exchange.sendResponseHeaders(404, -1);
                    exchange.close();
                    return;
                }
                String range = exchange.getRequestHeaders().getFirst("Range");
                if (range != null && range.startsWith("bytes=")) {
                    String[] parts = range.substring(6).split("-");
                    int start = Integer.parseInt(parts[0]);
                    int end = (parts.length > 1 && !parts[1].isEmpty())
                            ? Math.min(Integer.parseInt(parts[1]), data.length - 1)
                            : data.length - 1;
                    int len = end - start + 1;
                    exchange.getResponseHeaders().set("Content-Range",
                            "bytes " + start + "-" + end + "/" + data.length);
                    exchange.sendResponseHeaders(206, len);
                    try (OutputStream os = exchange.getResponseBody()) {
                        os.write(data, start, len);
                    }
                } else {
                    exchange.sendResponseHeaders(200, data.length);
                    try (OutputStream os = exchange.getResponseBody()) {
                        os.write(data);
                    }
                }
            } else {
                exchange.sendResponseHeaders(405, -1);
                exchange.close();
            }
        });
        server.start();

        config = new NasConfig();
        config.setProtocol(NasConfig.NasProtocol.WEBDAV);
        config.setHost("127.0.0.1");
        config.setWebdavPort(server.getAddress().getPort());
        config.setUseHttps(false);
        config.setUsername("davuser");
        config.setEncryptedWebdavSecret(secretStore.encrypt("davpass123"));
    }

    @After
    public void tearDown() {
        if (server != null) {
            server.stop(0);
        }
    }

    @Test
    public void testPropfindMkcolFixedLengthPutAndRangeGet() throws Exception {
        SynologyWebDavClient dav = new SynologyWebDavClient(secretStore);

        // 1. Test connection (PROPFIND Depth: 0)
        dav.testConnection(config, null);

        // 2. List directory (filters self dir and @eaDir)
        List<NasRemoteEntry> entries = dav.listDirectory(config, null, "/downloads");
        assertEquals(2, entries.size());
        assertEquals("My Movie 4K.mkv", entries.get(0).getName());
        assertEquals("/downloads/My Movie 4K.mkv", entries.get(0).getPath());
        assertEquals(4096L, entries.get(0).getSizeBytes());
        assertFalse(entries.get(0).isDirectory());
        assertEquals("Season 1", entries.get(1).getName());
        assertTrue(entries.get(1).isDirectory());

        // 3. Recursive MKCOL
        dav.createDirectory(config, null, "/downloads/new/sub", true);
        assertTrue(createdDirs.containsKey("/downloads/"));
        assertTrue(createdDirs.containsKey("/downloads/new/"));
        assertTrue(createdDirs.containsKey("/downloads/new/sub/"));

        // 4. Streaming fixed-length PUT (300 KB) + AUTO_RENAME conflict handling
        byte[] payload = new byte[300 * 1024];
        new Random(55L).nextBytes(payload);
        Path local = tempFolder.getRoot().toPath().resolve("My Movie 4K.mkv");
        Files.write(local, payload);

        SynologyFileStationClient.UploadResult uploaded = dav.uploadFile(
                config, null, local, "/downloads", "My Movie 4K.mkv",
                NasConfig.RemoteConflictPolicy.AUTO_RENAME, DownloadControl.NONE, null);
        assertFalse(uploaded.isSkipped());
        assertEquals("/downloads/My Movie 4K (1).mkv", uploaded.getRemotePath());
        assertEquals(String.valueOf(payload.length), lastPutContentLength.get());
        assertFalse("WebDAV PUT must send fixed Content-Length instead of chunked",
                "chunked".equalsIgnoreCase(lastPutTransferEncoding.get()));
        byte[] stored = storedFiles.get("/downloads/My%20Movie%204K%20%281%29.mkv");
        assertNotNull("Uploaded file missing in mock WebDAV store, keys=" + storedFiles.keySet(), stored);
        assertArrayEquals(payload, stored);

        // 5. Range GET via NasDownloadSpec + isolated pull HttpHelper
        NasDownloadSpec spec = dav.buildDownloadSpec(config, null, uploaded.getRemotePath());
        assertFalse(spec.isDsmFileStation());
        assertTrue(spec.getHeaders().containsKey("Authorization"));

        HttpHelper pullHttp = NasHttpFactory.createPullHttpHelper(config, 5000, 5000);
        java.util.Map<String, String> rangeHdrs = new java.util.LinkedHashMap<String, String>(spec.getHeaders());
        rangeHdrs.put("Range", "bytes=1024-2047");
        try (HttpHelper.OpenedConnection opened = pullHttp.openRequest("GET", spec.getUrl(), rangeHdrs)) {
            assertEquals(206, opened.getStatusCode());
            byte[] slice = readAll(opened.getConnection().getInputStream());
            assertArrayEquals(Arrays.copyOfRange(payload, 1024, 2048), slice);
        }
    }

    @Test
    public void testXxePayloadIsStrictlyBlocked() {
        String maliciousXxe = "<?xml version=\"1.0\" encoding=\"utf-8\"?>"
                + "<!DOCTYPE foo [ <!ENTITY xxe SYSTEM \"file:///etc/passwd\"> ]>"
                + "<D:multistatus xmlns:D=\"DAV:\">"
                + "<D:response><D:href>/&xxe;</D:href></D:response>"
                + "</D:multistatus>";
        try {
            SynologyWebDavClient.parseMultiStatusXml(
                    maliciousXxe.getBytes(StandardCharsets.UTF_8), "/", "/");
            fail("XXE DOCTYPE declaration MUST be rejected");
        } catch (IOException expected) {
            assertTrue(expected.getMessage().contains("XML"));
        }
    }

    private static byte[] readAll(InputStream in) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) != -1) {
            out.write(buf, 0, n);
        }
        return out.toByteArray();
    }
}
