package com.ytdl.rpc;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.ytdl.gui.DownloadTaskManager;
import com.ytdl.gui.GuiConfig;
import com.ytdl.gui.TaskStore;
import com.ytdl.nas.security.NasLogSanitizer;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * Security and end-to-end integration tests for {@link LocalRpcServer} (Bearer auth,
 * Host header DNS-rebinding defense, extension CORS, task CRUD, and payload limits).
 */
public class Phase3RpcServerTest {

    @Rule
    public TemporaryFolder tempFolder = new TemporaryFolder();

    private DownloadTaskManager taskManager;
    private LocalRpcServer rpcServer;
    private String token;
    private String baseUrl;

    @Before
    public void setUp() throws Exception {
        GuiConfig cfg = new GuiConfig();
        cfg.setOutputDir(tempFolder.newFolder("rpc-downloads").getAbsolutePath());
        File taskFile = new File(tempFolder.getRoot(), "rpc_tasks.json");
        taskManager = new DownloadTaskManager(cfg, new TaskStore(taskFile));
        token = LocalRpcServer.generateToken();
        assertEquals(64, token.length());
        rpcServer = new LocalRpcServer(cfg, taskManager, 0, token);
        rpcServer.start();
        baseUrl = "http://127.0.0.1:" + rpcServer.getBoundPort();
    }

    @After
    public void tearDown() {
        if (rpcServer != null) {
            rpcServer.stop();
        }
        if (taskManager != null) {
            taskManager.shutdown();
        }
    }

    @Test
    public void testRejectsMissingAndInvalidBearerToken() throws Exception {
        HttpResult noAuth = request("GET", "/api/v1/health", null, null, null);
        assertEquals(401, noAuth.status);

        HttpResult wrongAuth = request("GET", "/api/v1/health", "wrong-token", null, null);
        assertEquals(401, wrongAuth.status);
    }

    @Test
    public void testDnsRebindingHostValidationAndExtensionCors() throws Exception {
        assertTrue(LocalRpcServer.isAllowedLocalHostHeader("127.0.0.1:16890"));
        assertTrue(LocalRpcServer.isAllowedLocalHostHeader("localhost:16890"));
        assertFalse(LocalRpcServer.isAllowedLocalHostHeader("evil.example.com:16890"));
        assertFalse(LocalRpcServer.isAllowedLocalHostHeader("192.168.1.10:16890"));

        HttpClient client = HttpClient.newHttpClient();
        HttpRequest preflightReq = HttpRequest.newBuilder(URI.create(baseUrl + "/api/v1/tasks"))
                .method("OPTIONS", HttpRequest.BodyPublishers.noBody())
                .header("Origin", "chrome-extension://abcdefghijklmnop")
                .build();
        HttpResponse<String> preflight = client.send(preflightReq, HttpResponse.BodyHandlers.ofString());
        assertEquals(204, preflight.statusCode());
        assertEquals("chrome-extension://abcdefghijklmnop",
                preflight.headers().firstValue("Access-Control-Allow-Origin").orElse(null));

        HttpRequest evilOriginReq = HttpRequest.newBuilder(URI.create(baseUrl + "/api/v1/tasks"))
                .method("OPTIONS", HttpRequest.BodyPublishers.noBody())
                .header("Origin", "https://evil.example.com")
                .build();
        HttpResponse<String> evilResp = client.send(evilOriginReq, HttpResponse.BodyHandlers.ofString());
        assertFalse(evilResp.headers().firstValue("Access-Control-Allow-Origin").isPresent());
    }

    @Test
    public void testHealthAndTaskCreateListPauseDeleteLifecycle() throws Exception {
        HttpResult health = request("GET", "/api/v1/health", token, null, null);
        assertEquals(200, health.status);
        JsonObject hJson = JsonParser.parseString(health.body).getAsJsonObject();
        assertTrue(hJson.get("ok").getAsBoolean());
        assertEquals("DownloadStudio", hJson.get("app").getAsString());

        // Create a task via RPC
        String payload = "{\"url\":\"https://example.com/demo.zip\",\"filename\":\"rpc_demo.zip\"}";
        HttpResult created = request("POST", "/api/v1/tasks", token, payload, null);
        assertEquals(201, created.status);
        JsonObject cJson = JsonParser.parseString(created.body).getAsJsonObject();
        assertTrue(cJson.get("ok").getAsBoolean());
        String taskId = cJson.get("taskId").getAsString();
        assertFalse(taskId.isEmpty());

        // List tasks
        HttpResult listed = request("GET", "/api/v1/tasks", token, null, null);
        assertEquals(200, listed.status);
        assertTrue(listed.body.contains(taskId));

        // Pause task
        HttpResult paused = request("POST", "/api/v1/tasks/" + taskId + "/pause", token, "{}", null);
        assertEquals(200, paused.status);

        // Delete task
        HttpResult deleted = request("DELETE", "/api/v1/tasks/" + taskId, token, null, null);
        assertEquals(200, deleted.status);
    }

    @Test
    public void testRejectsOversizedPayloadAndSanitizesRpcTokenInLogs() throws Exception {
        StringBuilder huge = new StringBuilder("{\"url\":\"https://example.com/");
        for (int i = 0; i < 300_000; i++) {
            huge.append('a');
        }
        huge.append("\"}");
        HttpResult res = request("POST", "/api/v1/tasks", token, huge.toString(), null);
        assertEquals(413, res.status);

        String redacted = NasLogSanitizer.sanitize("{\"encryptedRpcToken\":\"dpapi:v1:SECRET_BLOB\"}");
        assertFalse(redacted.contains("SECRET_BLOB"));
        assertTrue(redacted.contains("***"));
    }

    private HttpResult request(String method, String path, String bearer, String jsonBody, String origin) throws Exception {
        HttpURLConnection conn = (HttpURLConnection) URI.create(baseUrl + path).toURL().openConnection();
        conn.setRequestMethod(method);
        conn.setConnectTimeout(3000);
        conn.setReadTimeout(3000);
        if (bearer != null) {
            conn.setRequestProperty("Authorization", "Bearer " + bearer);
        }
        if (origin != null) {
            conn.setRequestProperty("Origin", origin);
        }
        if (jsonBody != null) {
            conn.setDoOutput(true);
            conn.setRequestProperty("Content-Type", "application/json; charset=UTF-8");
            byte[] bytes = jsonBody.getBytes(StandardCharsets.UTF_8);
            try (OutputStream os = conn.getOutputStream()) {
                os.write(bytes);
            }
        }
        int status = conn.getResponseCode();
        InputStream stream = (status >= 200 && status < 400) ? conn.getInputStream() : conn.getErrorStream();
        String body = "";
        if (stream != null) {
            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = stream.read(buf)) != -1) {
                baos.write(buf, 0, n);
            }
            body = new String(baos.toByteArray(), StandardCharsets.UTF_8);
        }
        String corsOrigin = conn.getHeaderField("Access-Control-Allow-Origin");
        conn.disconnect();
        return new HttpResult(status, body, corsOrigin);
    }

    private static final class HttpResult {
        final int status;
        final String body;
        final String corsOrigin;

        HttpResult(int status, String body, String corsOrigin) {
            this.status = status;
            this.body = body;
            this.corsOrigin = corsOrigin;
        }
    }
}
