package com.ytdl.rpc;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import com.ytdl.cli.CliParser;
import com.ytdl.gui.DownloadTask;
import com.ytdl.gui.DownloadTaskManager;
import com.ytdl.gui.GuiConfig;
import com.ytdl.mcp.McpServer;
import com.ytdl.net.InputClassifier;
import com.ytdl.tools.ExternalToolsManager;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Localhost-only ({@code 127.0.0.1}) HTTP JSON RPC server powering browser extensions and local
 * automation clients. Enforces Bearer token authentication, Host header validation (DNS-rebinding
 * defense), extension-scoped CORS, and bounded JSON payloads.
 */
public final class LocalRpcServer {

    public static final int DEFAULT_PORT = 16890;
    private static final int MAX_BODY_BYTES = 256 * 1024;
    private static final Gson GSON = new GsonBuilder().disableHtmlEscaping().create();
    private static final SecureRandom RANDOM = new SecureRandom();

    private final GuiConfig config;
    private final DownloadTaskManager taskManager;
    private final McpServer mcpServer;
    private final int port;
    private final String bearerToken;

    private HttpServer server;
    private ExecutorService executor;

    public LocalRpcServer(GuiConfig config, DownloadTaskManager taskManager, int port, String bearerToken) {
        this.config = config;
        this.taskManager = taskManager;
        this.mcpServer = new McpServer(config, taskManager);
        this.port = port;
        this.bearerToken = bearerToken != null ? bearerToken : "";
    }

    /**
     * Generates a cryptographically strong 256-bit (64 lowercase hex characters) API token.
     */
    public static String generateToken() {
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        StringBuilder sb = new StringBuilder(64);
        for (byte b : bytes) {
            sb.append(String.format(Locale.ROOT, "%02x", b & 0xFF));
        }
        return sb.toString();
    }

    public synchronized void start() throws IOException {
        if (server != null) {
            return;
        }
        if (bearerToken.trim().isEmpty()) {
            throw new IOException("RPC Bearer token cannot be empty");
        }
        InetAddress loopback = InetAddress.getByName("127.0.0.1");
        server = HttpServer.create(new InetSocketAddress(loopback, port), 16);
        executor = Executors.newFixedThreadPool(4, r -> {
            Thread t = new Thread(r, "ytdl-local-rpc");
            t.setDaemon(true);
            return t;
        });
        server.setExecutor(executor);
        server.createContext("/api/v1/", this::handleApiRequest);
        server.start();
    }

    public synchronized void stop() {
        if (server != null) {
            server.stop(0);
            server = null;
        }
        if (executor != null) {
            executor.shutdownNow();
            executor = null;
        }
    }

    public synchronized boolean isRunning() {
        return server != null;
    }

    public synchronized int getBoundPort() {
        return server != null ? server.getAddress().getPort() : port;
    }

    public boolean matchesToken(String token) {
        return token != null && MessageDigest.isEqual(
                token.getBytes(StandardCharsets.UTF_8),
                bearerToken.getBytes(StandardCharsets.UTF_8));
    }

    private void handleApiRequest(HttpExchange ex) throws IOException {
        try {
            applyExtensionCorsHeaders(ex);

            // 1. DNS-rebinding defense: strictly require localhost / 127.0.0.1 Host header
            String hostHeader = ex.getRequestHeaders().getFirst("Host");
            if (!isAllowedLocalHostHeader(hostHeader)) {
                sendError(ex, 403, "Forbidden Host header");
                return;
            }

            String method = ex.getRequestMethod().toUpperCase(Locale.ROOT);
            if ("OPTIONS".equals(method)) {
                ex.sendResponseHeaders(204, -1);
                return;
            }

            // 2. Bearer token authentication (constant-time comparison)
            String auth = ex.getRequestHeaders().getFirst("Authorization");
            if (!isAuthorized(auth)) {
                sendError(ex, 401, "Unauthorized: valid Bearer token required");
                return;
            }

            String path = ex.getRequestURI().getPath();
            if ("/api/v1/health".equals(path) && "GET".equals(method)) {
                handleHealth(ex);
                return;
            }
            if ("/api/v1/tasks".equals(path)) {
                if ("GET".equals(method)) {
                    handleListTasks(ex);
                    return;
                }
                if ("POST".equals(method)) {
                    handleCreateTask(ex);
                    return;
                }
            }
            if (path.startsWith("/api/v1/tasks/")) {
                handleSingleTaskAction(ex, method, path.substring("/api/v1/tasks/".length()));
                return;
            }
            if ("/api/v1/nas/push".equals(path) && "POST".equals(method)) {
                handleNasPush(ex);
                return;
            }
            if ("/api/v1/mcp".equals(path) && "POST".equals(method)) {
                handleMcpRpc(ex);
                return;
            }

            sendError(ex, 404, "Unknown RPC endpoint: " + path);
        } catch (PayloadTooLargeException e) {
            sendError(ex, 413, "Request payload exceeds 256 KB limit");
        } catch (IllegalArgumentException e) {
            sendError(ex, 400, e.getMessage());
        } catch (Exception e) {
            String msg = e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName();
            sendError(ex, 500, msg);
        } finally {
            ex.close();
        }
    }

    private void handleHealth(HttpExchange ex) throws IOException {
        JsonObject obj = new JsonObject();
        obj.addProperty("ok", true);
        obj.addProperty("app", "DownloadStudio");
        obj.addProperty("version", CliParser.APP_VERSION);
        obj.addProperty("nasConfigured", config.getNas().isConfigured());
        obj.addProperty("activeTasks", countActiveTasks());
        sendJson(ex, 200, obj);
    }

    private void handleListTasks(HttpExchange ex) throws IOException {
        JsonArray arr = new JsonArray();
        List<DownloadTask> all = taskManager.getTasks();
        for (DownloadTask t : all) {
            JsonObject item = new JsonObject();
            item.addProperty("id", t.getId());
            item.addProperty("title", t.getTitle());
            item.addProperty("url", t.getUrl());
            item.addProperty("sourceType", t.getSourceType().name());
            item.addProperty("status", t.getStatus().name());
            item.addProperty("stageLabel", t.getStageLabel());
            item.addProperty("progressPercent", t.getProgressPercent());
            item.addProperty("downloadedBytes", t.getDownloadedBytes());
            item.addProperty("totalBytes", t.getTotalBytes());
            item.addProperty("speedBytesPerSec", Math.round(t.getSpeedBytesPerSec()));
            arr.add(item);
        }
        JsonObject resp = new JsonObject();
        resp.addProperty("ok", true);
        resp.add("tasks", arr);
        sendJson(ex, 200, resp);
    }

    private void handleCreateTask(HttpExchange ex) throws IOException {
        JsonObject body = readJsonObject(ex);
        String rawUrl = getString(body, "url");
        if (rawUrl.isEmpty()) {
            throw new IllegalArgumentException("Missing required field: url");
        }
        String quality = getString(body, "quality");
        if (quality.isEmpty()) {
            quality = "best";
        }
        String customFilename = getString(body, "filename");
        if (customFilename.isEmpty()) {
            customFilename = null;
        }
        String outputDir = getString(body, "outputDir");
        if (outputDir.isEmpty()) {
            outputDir = config.getOutputDir();
        }
        boolean uploadToNas = body.has("uploadToNas") && body.get("uploadToNas").isJsonPrimitive()
                && body.get("uploadToNas").getAsBoolean();

        InputClassifier.Result classified = InputClassifier.classify(rawUrl);
        if (classified.getType() == InputClassifier.InputType.UNKNOWN) {
            throw new IllegalArgumentException("Unsupported URL or input: " + classified.getReason());
        }
        String normalized = classified.getNormalizedInput();
        DownloadTask created;
        switch (classified.getType()) {
            case BITTORRENT:
                created = taskManager.enqueueBt(normalized, null, null, outputDir);
                break;
            case HLS_STREAM:
                created = taskManager.enqueueHls(normalized, customFilename, null, outputDir);
                break;
            case DIRECT_HTTP:
                if (config.isAutoYtDlpFallback()
                        && InputClassifier.isExternalMediaSiteUrl(normalized)
                        && ExternalToolsManager.resolveYtDlpExecutable() != null) {
                    created = taskManager.enqueueExternalMedia(normalized, quality, outputDir);
                } else {
                    created = taskManager.enqueueDirect(normalized, null, customFilename, null, null, outputDir);
                }
                break;
            default:
                created = taskManager.enqueue(normalized, null, quality, null, outputDir);
                break;
        }

        if (uploadToNas && created != null) {
            created.setUploadToNasAfterDownload(true);
            String nasDir = getString(body, "nasDir");
            created.setNasRemotePath(!nasDir.isEmpty() ? nasDir : config.getNas().getDefaultRemoteDir());
        }

        JsonObject resp = new JsonObject();
        resp.addProperty("ok", true);
        resp.addProperty("taskId", created.getId());
        resp.addProperty("title", created.getTitle());
        resp.addProperty("sourceType", created.getSourceType().name());
        sendJson(ex, 201, resp);
    }

    private void handleSingleTaskAction(HttpExchange ex, String method, String tail) throws IOException {
        String[] parts = tail.split("/");
        if (parts.length == 0 || parts[0].isEmpty()) {
            sendError(ex, 400, "Missing task id");
            return;
        }
        String taskId = parts[0];
        DownloadTask target = findTaskById(taskId);
        if (target == null) {
            sendError(ex, 404, "Task not found: " + taskId);
            return;
        }

        if (parts.length == 1 && "DELETE".equals(method)) {
            boolean deletePartial = target.getStatus() != DownloadTask.Status.COMPLETED;
            taskManager.removeTask(target, deletePartial);
            JsonObject resp = new JsonObject();
            resp.addProperty("ok", true);
            resp.addProperty("removed", taskId);
            sendJson(ex, 200, resp);
            return;
        }
        if (parts.length == 2 && "POST".equals(method)) {
            if ("pause".equals(parts[1])) {
                taskManager.pauseTask(target);
                JsonObject resp = new JsonObject();
                resp.addProperty("ok", true);
                resp.addProperty("status", target.getStatus().name());
                sendJson(ex, 200, resp);
                return;
            }
            if ("resume".equals(parts[1])) {
                taskManager.resumeTask(target);
                JsonObject resp = new JsonObject();
                resp.addProperty("ok", true);
                resp.addProperty("status", target.getStatus().name());
                sendJson(ex, 200, resp);
                return;
            }
        }
        sendError(ex, 405, "Unsupported action on task " + taskId);
    }

    private void handleNasPush(HttpExchange ex) throws IOException {
        JsonObject body = readJsonObject(ex);
        String rawUrl = getString(body, "url");
        if (rawUrl.isEmpty()) {
            throw new IllegalArgumentException("Missing required field: url");
        }
        if (!config.getNas().isConfigured()) {
            sendError(ex, 400, "Synology NAS is not configured in Settings");
            return;
        }
        String dest = getString(body, "destination");
        if (dest.isEmpty()) {
            dest = config.getNas().getDefaultRemoteDir();
        }
        taskManager.getNasFileService().pushUrlToDownloadStation(config.getNas(), null, rawUrl, dest);

        JsonObject resp = new JsonObject();
        resp.addProperty("ok", true);
        resp.addProperty("destination", dest);
        sendJson(ex, 201, resp);
    }

    private void handleMcpRpc(HttpExchange ex) throws IOException {
        JsonObject req = readJsonObject(ex);
        JsonObject resp = mcpServer.handleJsonRpc(req);
        if (resp == null) {
            ex.sendResponseHeaders(204, -1);
            return;
        }
        sendJson(ex, 200, resp);
    }

    private DownloadTask findTaskById(String taskId) {
        for (DownloadTask t : taskManager.getTasks()) {
            if (taskId.equals(t.getId())) {
                return t;
            }
        }
        return null;
    }

    private int countActiveTasks() {
        int active = 0;
        for (DownloadTask t : taskManager.getTasks()) {
            if (t.isActive()) {
                active++;
            }
        }
        return active;
    }

    private boolean isAuthorized(String authHeader) {
        if (authHeader == null || !authHeader.startsWith("Bearer ")) {
            return false;
        }
        String provided = authHeader.substring("Bearer ".length()).trim();
        return MessageDigest.isEqual(
                provided.getBytes(StandardCharsets.UTF_8),
                bearerToken.getBytes(StandardCharsets.UTF_8));
    }

    static boolean isAllowedLocalHostHeader(String hostHeader) {
        if (hostHeader == null || hostHeader.trim().isEmpty()) {
            return false;
        }
        String lower = hostHeader.trim().toLowerCase(Locale.ROOT);
        int colon = lower.indexOf(':');
        String hostOnly = colon > 0 ? lower.substring(0, colon) : lower;
        return "127.0.0.1".equals(hostOnly) || "localhost".equals(hostOnly);
    }

    private static void applyExtensionCorsHeaders(HttpExchange ex) {
        String origin = ex.getRequestHeaders().getFirst("Origin");
        if (origin != null) {
            String lower = origin.toLowerCase(Locale.ROOT);
            if (lower.startsWith("chrome-extension://")
                    || lower.startsWith("moz-extension://")
                    || lower.startsWith("extension://")
                    || lower.startsWith("http://127.0.0.1:")
                    || lower.startsWith("http://localhost:")) {
                ex.getResponseHeaders().set("Access-Control-Allow-Origin", origin);
                ex.getResponseHeaders().set("Vary", "Origin");
                ex.getResponseHeaders().set("Access-Control-Allow-Headers", "Authorization, Content-Type");
                ex.getResponseHeaders().set("Access-Control-Allow-Methods", "GET, POST, DELETE, OPTIONS");
            }
        }
    }

    private static JsonObject readJsonObject(HttpExchange ex) throws IOException {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        byte[] buf = new byte[4096];
        int total = 0;
        try (InputStream in = ex.getRequestBody()) {
            int n;
            while ((n = in.read(buf)) != -1) {
                total += n;
                if (total > MAX_BODY_BYTES) {
                    throw new PayloadTooLargeException();
                }
                baos.write(buf, 0, n);
            }
        }
        String raw = new String(baos.toByteArray(), StandardCharsets.UTF_8).trim();
        if (raw.isEmpty()) {
            return new JsonObject();
        }
        try {
            return JsonParser.parseString(raw).getAsJsonObject();
        } catch (Exception e) {
            throw new IllegalArgumentException("Invalid JSON request body");
        }
    }

    private static String getString(JsonObject obj, String key) {
        if (obj == null || !obj.has(key) || obj.get(key).isJsonNull()) {
            return "";
        }
        try {
            return obj.get(key).getAsString().trim();
        } catch (Exception e) {
            return "";
        }
    }

    private static void sendError(HttpExchange ex, int status, String message) throws IOException {
        JsonObject err = new JsonObject();
        err.addProperty("ok", false);
        err.addProperty("error", message != null ? message : "Error");
        sendJson(ex, status, err);
    }

    private static void sendJson(HttpExchange ex, int status, JsonObject obj) throws IOException {
        byte[] bytes = GSON.toJson(obj).getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().set("Content-Type", "application/json; charset=UTF-8");
        ex.sendResponseHeaders(status, bytes.length);
        try (OutputStream os = ex.getResponseBody()) {
            os.write(bytes);
        }
    }

    private static final class PayloadTooLargeException extends IOException {
    }
}
