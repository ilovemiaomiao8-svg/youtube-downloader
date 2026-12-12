package com.ytdl.nas.dsm;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import com.ytdl.download.DownloadAuthExpiredException;
import com.ytdl.download.DownloadControl;
import com.ytdl.nas.NasConfig;
import com.ytdl.nas.NasDownloadSpec;
import com.ytdl.nas.NasRemoteEntry;
import com.ytdl.nas.security.NasSecretStore;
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
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

public class SynologyDsmMockServerTest {

    @Rule
    public TemporaryFolder tempFolder = new TemporaryFolder();

    private HttpServer server;
    private NasConfig config;
    private NasSecretStore secretStore;

    private final AtomicInteger loginCalls = new AtomicInteger(0);
    private final AtomicBoolean require2fa = new AtomicBoolean(false);
    private final AtomicBoolean simulateIpBan407 = new AtomicBoolean(false);
    private final AtomicBoolean expireNextSid119 = new AtomicBoolean(false);
    private final AtomicReference<String> activeSid = new AtomicReference<String>("sid-v1");
    private final AtomicReference<String> lastUploadRawMultipart = new AtomicReference<String>("");
    private final AtomicReference<byte[]> lastUploadedFileBytes = new AtomicReference<byte[]>(new byte[0]);
    private final AtomicReference<String> lastUploadTransferEncoding = new AtomicReference<String>("");
    private final AtomicReference<String> lastUploadContentLength = new AtomicReference<String>("");
    private final AtomicReference<String> lastSynoTokenHeader = new AtomicReference<String>("");

    @Before
    public void setUp() throws Exception {
        secretStore = new NasSecretStore(tempFolder.getRoot().toPath().resolve("nas.key"), false);
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);

        // 1. Dynamic SYNO.API.Info discovery with non-default CGI names to prove zero hardcoding
        server.createContext("/webapi/query.cgi", exchange -> {
            String json = "{\"success\":true,\"data\":{"
                    + "\"SYNO.API.Auth\":{\"path\":\"custom_auth.cgi\",\"minVersion\":1,\"maxVersion\":7},"
                    + "\"SYNO.FileStation.List\":{\"path\":\"custom_entry.cgi\",\"minVersion\":1,\"maxVersion\":2},"
                    + "\"SYNO.FileStation.CreateFolder\":{\"path\":\"custom_entry.cgi\",\"minVersion\":1,\"maxVersion\":2},"
                    + "\"SYNO.FileStation.Upload\":{\"path\":\"custom_upload.cgi\",\"minVersion\":2,\"maxVersion\":3},"
                    + "\"SYNO.FileStation.Download\":{\"path\":\"custom_entry.cgi\",\"minVersion\":1,\"maxVersion\":2}"
                    + "}}";
            sendJson(exchange, 200, json);
        });

        // 2. Auth endpoint (strictly POST only)
        server.createContext("/webapi/custom_auth.cgi", exchange -> {
            if (!"POST".equalsIgnoreCase(exchange.getRequestMethod())) {
                sendJson(exchange, 405, "{\"success\":false,\"error\":{\"code\":103}}");
                return;
            }
            Map<String, String> form = parseForm(readAllBytes(exchange.getRequestBody()));
            String method = form.get("method");
            if ("logout".equals(method)) {
                sendJson(exchange, 200, "{\"success\":true}");
                return;
            }

            int callNo = loginCalls.incrementAndGet();
            if (simulateIpBan407.get()) {
                sendJson(exchange, 200, "{\"success\":false,\"error\":{\"code\":407}}");
                return;
            }
            if (!"demo".equals(form.get("account")) || !"secret123".equals(form.get("passwd"))) {
                sendJson(exchange, 200, "{\"success\":false,\"error\":{\"code\":400}}");
                return;
            }
            if (require2fa.get()) {
                String otp = form.get("otp_code");
                String did = form.get("device_id");
                if ("trusted-did-xyz".equals(did)) {
                    // Trusted device bypasses OTP!
                } else if ("123456".equals(otp)) {
                    assertEquals("yes", form.get("enable_device_token"));
                } else {
                    sendJson(exchange, 200, "{\"success\":false,\"error\":{\"code\":403}}");
                    return;
                }
            }
            String newSid = "sid-v" + callNo;
            activeSid.set(newSid);
            String extraDid = "123456".equals(form.get("otp_code")) ? ",\"did\":\"trusted-did-xyz\"" : "";
            sendJson(exchange, 200, "{\"success\":true,\"data\":{\"sid\":\"" + newSid
                    + "\",\"synotoken\":\"tok-" + callNo + "\"" + extraDid + "}}");
        });

        // 3. FileStation List / CreateFolder / Download
        server.createContext("/webapi/custom_entry.cgi", exchange -> {
            Map<String, String> params = new LinkedHashMap<String, String>();
            params.putAll(parseForm(exchange.getRequestURI().getRawQuery()));
            if ("POST".equalsIgnoreCase(exchange.getRequestMethod())) {
                params.putAll(parseForm(readAllBytes(exchange.getRequestBody())));
            }

            lastSynoTokenHeader.set(exchange.getRequestHeaders().getFirst("X-SYNO-TOKEN"));

            if (expireNextSid119.compareAndSet(true, false)) {
                sendJson(exchange, 200, "{\"success\":false,\"error\":{\"code\":119}}");
                return;
            }

            String api = params.get("api");
            String method = params.get("method");
            if ("SYNO.FileStation.List".equals(api) && "list_share".equals(method)) {
                sendJson(exchange, 200, "{\"success\":true,\"data\":{\"shares\":["
                        + "{\"name\":\"downloads\",\"path\":\"/downloads\",\"isdir\":true},"
                        + "{\"name\":\"@eaDir\",\"path\":\"/@eaDir\",\"isdir\":true}"
                        + "]}}");
            } else if ("SYNO.FileStation.List".equals(api) && "list".equals(method)) {
                String folder = params.get("folder_path");
                if ("/downloads".equals(folder)) {
                    sendJson(exchange, 200, "{\"success\":true,\"data\":{\"files\":["
                            + "{\"name\":\"existing.mp4\",\"path\":\"/downloads/existing.mp4\",\"isdir\":false,\"additional\":{\"size\":1024,\"time\":{\"mtime\":1700000000}}},"
                            + "{\"name\":\"sub\",\"path\":\"/downloads/sub\",\"isdir\":true},"
                            + "{\"name\":\"#recycle\",\"path\":\"/downloads/#recycle\",\"isdir\":true}"
                            + "]}}");
                } else if ("/downloads/sub".equals(folder)) {
                    sendJson(exchange, 200, "{\"success\":true,\"data\":{\"files\":["
                            + "{\"name\":\"nested.mkv\",\"path\":\"/downloads/sub/nested.mkv\",\"isdir\":false,\"additional\":{\"size\":2048}}"
                            + "]}}");
                } else {
                    sendJson(exchange, 200, "{\"success\":true,\"data\":{\"files\":[]}}");
                }
            } else if ("SYNO.FileStation.CreateFolder".equals(api) && "create".equals(method)) {
                String parent = params.get("folder_path");
                String name = params.get("name");
                sendJson(exchange, 200, "{\"success\":true,\"data\":{\"folders\":["
                        + "{\"name\":\"" + name + "\",\"path\":\"" + parent + "/" + name + "\",\"isdir\":true}"
                        + "]}}");
            } else {
                sendJson(exchange, 404, "{\"success\":false,\"error\":{\"code\":102}}");
            }
        });

        // 4. FileStation Upload (verifies non-chunked fixed Content-Length & file part strictly last)
        server.createContext("/webapi/custom_upload.cgi", exchange -> {
            lastUploadTransferEncoding.set(exchange.getRequestHeaders().getFirst("Transfer-Encoding"));
            lastUploadContentLength.set(exchange.getRequestHeaders().getFirst("Content-Length"));
            lastSynoTokenHeader.set(exchange.getRequestHeaders().getFirst("X-SYNO-TOKEN"));

            byte[] rawBody = readAllBytes(exchange.getRequestBody());
            String contentType = exchange.getRequestHeaders().getFirst("Content-Type");
            String boundary = contentType.substring(contentType.indexOf("boundary=") + 9).trim();
            lastUploadRawMultipart.set(new String(rawBody, StandardCharsets.ISO_8859_1));
            lastUploadedFileBytes.set(extractMultipartFileBytes(rawBody, boundary));
            sendJson(exchange, 200, "{\"success\":true,\"data\":{\"blSkip\":false}}");
        });

        server.start();

        config = new NasConfig();
        config.setHost("127.0.0.1");
        config.setPort(server.getAddress().getPort());
        config.setUseHttps(false);
        config.setUsername("demo");
        config.setEncryptedSecret(secretStore.encrypt("secret123"));
    }

    @After
    public void tearDown() {
        if (server != null) {
            server.stop(0);
        }
    }

    @Test
    public void test2faOtpAndTrustedDidReuseAnd407CircuitBreaker() throws Exception {
        SynologyApiRegistry registry = new SynologyApiRegistry();
        SynologyAuthClient auth = new SynologyAuthClient(registry, secretStore);

        // 1. Error 407 circuit breaker: MUST fail immediately with strictly 1 call (zero auto-retry)
        simulateIpBan407.set(true);
        try {
            auth.login(config, "secret123", null, null);
            fail("Expected 407 SynologyApiException");
        } catch (SynologyApiException e) {
            assertEquals(407, e.getErrorCode());
            assertTrue(e.isAuthCircuitBreaker());
            assertEquals("Error 407 must never be retried automatically", 1, loginCalls.get());
        }
        simulateIpBan407.set(false);
        loginCalls.set(0);

        // 2. 2FA required -> returns 403 -> user supplies OTP -> receives trusted did
        require2fa.set(true);
        try {
            auth.login(config, "secret123", null, null);
            fail("Expected 403 OTP required");
        } catch (SynologyApiException e) {
            assertEquals(403, e.getErrorCode());
            assertTrue(e.isOtpRequired());
        }

        SynologySession otpSession = auth.login(config, "secret123", "123456", null);
        assertEquals("trusted-did-xyz", otpSession.getDeviceId());
        assertTrue(otpSession.hasSynoToken());

        // 3. Subsequent login with saved did succeeds WITHOUT OTP
        auth.invalidateSession();
        SynologySession didSession = auth.login(config, "secret123", null, otpSession.getDeviceId());
        assertFalse(didSession.getSid().isEmpty());
        assertEquals(7, didSession.getAuthVersion());
    }

    @Test
    public void testSessionExpiration119SingleSilentRetryAndFileStationListCreate() throws Exception {
        SynologyApiRegistry registry = new SynologyApiRegistry();
        SynologyAuthClient auth = new SynologyAuthClient(registry, secretStore);
        SynologyFileStationClient fs = new SynologyFileStationClient(auth);

        // First login succeeds; next API call simulates expired SID 119 -> auto-refreshes once!
        auth.ensureSession(config, null, null);
        assertEquals(1, loginCalls.get());

        expireNextSid119.set(true);
        List<NasRemoteEntry> shares = fs.listShares(config, null);
        assertEquals("Expired SID 119 should trigger 1 silent re-login", 2, loginCalls.get());
        assertEquals("System entry @eaDir must be filtered out", 1, shares.size());
        assertEquals("downloads", shares.get(0).getName());
        assertNotNull("X-SYNO-TOKEN header must be sent", lastSynoTokenHeader.get());

        // Recursive flattening returns both direct and nested files while skipping #recycle
        List<NasRemoteEntry> flat = fs.listDirectoryRecursiveFiles(config, null, "/downloads");
        assertEquals(2, flat.size());
        assertEquals("/downloads/existing.mp4", flat.get(0).getPath());
        assertEquals("/downloads/sub/nested.mkv", flat.get(1).getPath());

        // Create folder
        NasRemoteEntry created = fs.createFolder(config, null, "/downloads", "New Album", true);
        assertEquals("/downloads/New Album", created.getPath());
        assertTrue(created.isDirectory());
    }

    @Test
    public void testFileStationStreamingUploadWireFormatAndConflictPolicies() throws Exception {
        SynologyApiRegistry registry = new SynologyApiRegistry();
        SynologyAuthClient auth = new SynologyAuthClient(registry, secretStore);
        SynologyFileStationClient fs = new SynologyFileStationClient(auth);

        byte[] payload = new byte[320 * 1024];
        new Random(77L).nextBytes(payload);
        Path localFile = tempFolder.getRoot().toPath().resolve("existing.mp4");
        Files.write(localFile, payload);

        // 1. SKIP skips existing.mp4 without uploading
        SynologyFileStationClient.UploadResult skipped = fs.uploadFile(
                config, null, localFile, "/downloads", "existing.mp4",
                NasConfig.RemoteConflictPolicy.SKIP, DownloadControl.NONE, null);
        assertTrue(skipped.isSkipped());

        // 2. AUTO_RENAME renames existing.mp4 -> existing (1).mp4 and streams with fixed Content-Length
        SynologyFileStationClient.UploadResult uploaded = fs.uploadFile(
                config, null, localFile, "/downloads", "existing.mp4",
                NasConfig.RemoteConflictPolicy.AUTO_RENAME, DownloadControl.NONE, null);
        assertFalse(uploaded.isSkipped());
        assertEquals("/downloads/existing (1).mp4", uploaded.getRemotePath());
        assertEquals(payload.length, uploaded.getBytesUploaded());

        // Strict DSM upload wire invariants
        assertFalse("Upload MUST NOT use chunked transfer encoding (DSM Error 1800)",
                "chunked".equalsIgnoreCase(lastUploadTransferEncoding.get()));
        assertNotNull("Upload MUST send explicit Content-Length", lastUploadContentLength.get());
        assertTrue(Long.parseLong(lastUploadContentLength.get()) > payload.length);

        String rawMp = lastUploadRawMultipart.get();
        int idxPath = rawMp.indexOf("name=\"path\"");
        int idxCreate = rawMp.indexOf("name=\"create_parents\"");
        int idxOverwrite = rawMp.indexOf("name=\"overwrite\"");
        int idxFile = rawMp.indexOf("name=\"file\"");
        assertTrue(idxPath >= 0 && idxCreate > idxPath && idxOverwrite > idxCreate);
        assertTrue("file multipart field MUST be strictly last", idxFile > idxOverwrite);
        assertTrue("filename should be renamed to existing (1).mp4",
                rawMp.contains("filename=\"existing (1).mp4\""));
        assertArrayEquals("Uploaded binary bytes must match local file exactly",
                payload, lastUploadedFileBytes.get());
    }

    @Test
    public void testDownloadSpecAndFakeHttp200JsonErrorInterception() throws Exception {
        SynologyApiRegistry registry = new SynologyApiRegistry();
        SynologyAuthClient auth = new SynologyAuthClient(registry, secretStore);
        SynologyFileStationClient fs = new SynologyFileStationClient(auth);

        NasDownloadSpec spec = fs.buildDownloadSpec(config, null, "/downloads/existing.mp4");
        assertTrue(spec.isDsmFileStation());
        assertTrue(spec.getUrl().contains("SYNO.FileStation.Download"));
        assertTrue(spec.getUrl().contains("mode=download"));
        assertTrue(spec.getHeaders().containsKey("X-SYNO-TOKEN"));

        // Fake HTTP 200 + JSON {"success":false,"error":{"code":119}} -> DownloadAuthExpiredException
        byte[] fake200Sid = "{\"error\":{\"code\":119},\"success\":false}".getBytes(StandardCharsets.UTF_8);
        try {
            SynologyFileStationClient.verifyNotFake200JsonError(200, "application/json; charset=UTF-8", fake200Sid);
            fail("Expected DownloadAuthExpiredException on fake HTTP 200 code 119");
        } catch (DownloadAuthExpiredException expected) {
            assertEquals(401, expected.getStatusCode());
        }

        // Genuine JSON file downloaded from NAS must NOT trigger false alarm
        byte[] realJsonFile = "{\"hello\":\"world\",\"items\":[1,2,3]}".getBytes(StandardCharsets.UTF_8);
        SynologyFileStationClient.verifyNotFake200JsonError(200, "application/json", realJsonFile);
    }

    private static void sendJson(HttpExchange exchange, int status, String json) throws IOException {
        byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json; charset=UTF-8");
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream os = exchange.getResponseBody()) {
            os.write(bytes);
        }
    }

    private static byte[] readAllBytes(InputStream in) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) != -1) {
            out.write(buf, 0, n);
        }
        return out.toByteArray();
    }

    private static Map<String, String> parseForm(byte[] body) {
        return parseForm(new String(body, StandardCharsets.UTF_8));
    }

    private static Map<String, String> parseForm(String raw) {
        Map<String, String> map = new LinkedHashMap<String, String>();
        if (raw == null || raw.isEmpty()) {
            return map;
        }
        for (String pair : raw.split("&")) {
            int eq = pair.indexOf('=');
            if (eq > 0) {
                try {
                    String k = URLDecoder.decode(pair.substring(0, eq), StandardCharsets.UTF_8.name());
                    String v = URLDecoder.decode(pair.substring(eq + 1), StandardCharsets.UTF_8.name());
                    map.put(k, v);
                } catch (Exception ignored) {
                }
            }
        }
        return map;
    }

    private static byte[] extractMultipartFileBytes(byte[] rawBody, String boundary) {
        byte[] marker = "Content-Type: application/octet-stream\r\n\r\n".getBytes(StandardCharsets.ISO_8859_1);
        byte[] endMarker = ("\r\n--" + boundary + "--").getBytes(StandardCharsets.ISO_8859_1);
        int start = indexOf(rawBody, marker, 0);
        if (start < 0) {
            return new byte[0];
        }
        start += marker.length;
        int end = indexOf(rawBody, endMarker, start);
        if (end < 0) {
            return new byte[0];
        }
        return Arrays.copyOfRange(rawBody, start, end);
    }

    private static int indexOf(byte[] haystack, byte[] needle, int fromIndex) {
        outer:
        for (int i = fromIndex; i <= haystack.length - needle.length; i++) {
            for (int j = 0; j < needle.length; j++) {
                if (haystack[i + j] != needle[j]) {
                    continue outer;
                }
            }
            return i;
        }
        return -1;
    }
}
