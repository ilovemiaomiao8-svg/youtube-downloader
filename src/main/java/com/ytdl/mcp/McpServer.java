package com.ytdl.mcp;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.ytdl.DownloadService;
import com.ytdl.bt.TorrentMetadata;
import com.ytdl.bt.search.TorrentSearchResult;
import com.ytdl.bt.search.TorrentSearchService;
import com.ytdl.cli.CliParser;
import com.ytdl.gui.DownloadTask;
import com.ytdl.gui.DownloadTaskManager;
import com.ytdl.gui.GuiConfig;
import com.ytdl.nas.NasRemoteEntry;
import com.ytdl.nas.SynologyPathUtil;
import com.ytdl.nas.security.NasLogSanitizer;
import com.ytdl.net.DirectFileMetadata;
import com.ytdl.net.InputClassifier;
import com.ytdl.tools.ExternalToolsManager;
import com.ytdl.util.FilenameSanitizer;
import com.ytdl.youtube.VideoInfo;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;

/**
 * Standard Model Context Protocol (MCP) JSON-RPC 2.0 server exposing download queue management,
 * URL inspection, torrent search, and Synology NAS automation to AI agents (Antigravity, Claude
 * Desktop, Cursor, etc.) via {@code --mcp-server} stdio transport or local authenticated HTTP RPC.
 *
 * <p>All outputs and error messages pass through {@link NasLogSanitizer#sanitize(String)} so
 * credentials, DSM session IDs, and API keys are never disclosed to AI clients.
 */
public final class McpServer {

    public static final String PROTOCOL_VERSION = "2024-11-05";
    public static final String SERVER_NAME = "download-studio-mcp";

    private static final Gson GSON = new GsonBuilder().disableHtmlEscaping().create();

    private final GuiConfig config;
    private final DownloadTaskManager taskManager;
    private final TorrentSearchService torrentSearchService;

    public McpServer(GuiConfig config, DownloadTaskManager taskManager) {
        this(config, taskManager, null);
    }

    public McpServer(GuiConfig config, DownloadTaskManager taskManager, TorrentSearchService torrentSearchService) {
        this.config = config != null ? config : new GuiConfig();
        this.taskManager = taskManager;
        this.torrentSearchService = torrentSearchService;
    }

    /**
     * Runs the standard MCP stdio transport loop (newline-delimited JSON-RPC 2.0) until EOF.
     */
    public void runStdio(InputStream in, OutputStream out) throws IOException {
        BufferedReader reader = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8));
        BufferedWriter writer = new BufferedWriter(new OutputStreamWriter(out, StandardCharsets.UTF_8));
        String line;
        while ((line = reader.readLine()) != null) {
            String trimmed = line.trim();
            if (trimmed.isEmpty()) {
                continue;
            }
            JsonObject response = handleRawJsonRpc(trimmed);
            if (response != null) {
                writer.write(GSON.toJson(response));
                writer.write('\n');
                writer.flush();
            }
        }
    }

    /**
     * Processes a single raw JSON-RPC 2.0 request string. Returns {@code null} for JSON-RPC
     * notifications (requests with no {@code id}) that require no response.
     */
    public JsonObject handleRawJsonRpc(String rawJson) {
        JsonObject req;
        try {
            JsonElement parsed = JsonParser.parseString(rawJson);
            if (parsed == null || !parsed.isJsonObject()) {
                return buildJsonRpcError(JsonNull.INSTANCE, -32600, "Invalid Request: expected JSON object");
            }
            req = parsed.getAsJsonObject();
        } catch (Exception e) {
            return buildJsonRpcError(JsonNull.INSTANCE, -32700, "Parse error: " + safeMessage(e));
        }
        return handleJsonRpc(req);
    }

    /**
     * Processes a parsed JSON-RPC 2.0 request object.
     */
    public JsonObject handleJsonRpc(JsonObject req) {
        JsonElement id = req.has("id") ? req.get("id") : null;
        String method = getString(req, "method");
        if (method.isEmpty()) {
            return buildJsonRpcError(id != null ? id : JsonNull.INSTANCE, -32600, "Invalid Request: missing method");
        }

        // Notifications have no id and should not emit a response
        if (id == null && method.startsWith("notifications/")) {
            return null;
        }
        JsonElement safeId = id != null ? id : JsonNull.INSTANCE;

        try {
            if ("initialize".equals(method)) {
                return buildJsonRpcResult(safeId, buildInitializeResult());
            }
            if ("ping".equals(method)) {
                return buildJsonRpcResult(safeId, new JsonObject());
            }
            if ("tools/list".equals(method)) {
                return buildJsonRpcResult(safeId, buildToolsListResult());
            }
            if ("tools/call".equals(method)) {
                JsonObject params = req.has("params") && req.get("params").isJsonObject()
                        ? req.getAsJsonObject("params")
                        : new JsonObject();
                return buildJsonRpcResult(safeId, handleToolCall(params));
            }
            return buildJsonRpcError(safeId, -32601, "Method not found: " + method);
        } catch (IllegalArgumentException e) {
            return buildJsonRpcError(safeId, -32602, safeMessage(e));
        } catch (Exception e) {
            return buildJsonRpcError(safeId, -32603, "Internal error: " + safeMessage(e));
        }
    }

    private JsonObject buildInitializeResult() {
        JsonObject serverInfo = new JsonObject();
        serverInfo.addProperty("name", SERVER_NAME);
        serverInfo.addProperty("version", CliParser.APP_VERSION);

        JsonObject toolsCap = new JsonObject();
        toolsCap.addProperty("listChanged", false);
        JsonObject capabilities = new JsonObject();
        capabilities.add("tools", toolsCap);

        JsonObject res = new JsonObject();
        res.addProperty("protocolVersion", PROTOCOL_VERSION);
        res.add("capabilities", capabilities);
        res.add("serverInfo", serverInfo);
        return res;
    }

    private JsonObject buildToolsListResult() {
        JsonArray tools = new JsonArray();

        tools.add(toolDef(
                "add_download",
                "Queue a video (YouTube/Bilibili), HLS (.m3u8), direct HTTP/HTTPS file, or BitTorrent/magnet download.",
                schema(
                        new String[]{"url"},
                        prop("url", "string", "HTTP/HTTPS URL, YouTube/Bilibili URL, HLS .m3u8 URL, magnet link, or local .torrent path"),
                        prop("quality", "string", "Optional video quality preset (best, 2160p, 1080p, 720p, audio)"),
                        prop("filename", "string", "Optional custom output filename (direct/HLS downloads)"),
                        prop("outputDir", "string", "Optional local output directory override"),
                        prop("uploadToNas", "boolean", "If true, automatically upload completed file to configured Synology NAS"),
                        prop("nasDir", "string", "Optional remote Synology NAS folder when uploadToNas is true")
                )));

        tools.add(toolDef(
                "inspect_url",
                "Inspect a URL or magnet link to classify its source type and fetch available metadata without downloading.",
                schema(
                        new String[]{"url"},
                        prop("url", "string", "Target URL or magnet link to inspect")
                )));

        tools.add(toolDef(
                "list_tasks",
                "List tasks in the Download Studio queue with status, progress, speed, and file paths.",
                schema(
                        new String[0],
                        prop("status", "string", "Optional filter: ALL, ACTIVE, COMPLETED, PAUSED, or FAILED")
                )));

        tools.add(toolDef(
                "control_task",
                "Pause, resume, or delete a download task by its taskId.",
                schema(
                        new String[]{"taskId", "action"},
                        prop("taskId", "string", "Task ID returned by add_download or list_tasks"),
                        prop("action", "string", "Action to perform: pause, resume, or delete"),
                        prop("deleteFiles", "boolean", "When action=delete, whether to delete partial/downloaded files (default false)")
                )));

        tools.add(toolDef(
                "search_torrents",
                "Search public BitTorrent indexers (Apibay, Nyaa, SolidTorrents, YTS) and return magnet links.",
                schema(
                        new String[]{"query"},
                        prop("query", "string", "Search keywords"),
                        prop("category", "string", "Optional category filter"),
                        prop("limit", "integer", "Max results to return (1-50, default 10)")
                )));

        tools.add(toolDef(
                "nas_list_files",
                "List shared folders or files in a directory on the configured Synology NAS.",
                schema(
                        new String[0],
                        prop("remoteDir", "string", "Synology remote directory path (e.g. / or /downloads)")
                )));

        tools.add(toolDef(
                "nas_push_download_station",
                "Push an HTTP/HTTPS URL or magnet link directly to Synology Download Station.",
                schema(
                        new String[]{"url"},
                        prop("url", "string", "HTTP/HTTPS URL or magnet link to download on the NAS"),
                        prop("destination", "string", "Optional Synology destination folder (e.g. /downloads)")
                )));

        JsonObject result = new JsonObject();
        result.add("tools", tools);
        return result;
    }

    private JsonObject handleToolCall(JsonObject params) {
        String name = getString(params, "name");
        if (name.isEmpty()) {
            throw new IllegalArgumentException("Missing tool name in tools/call");
        }
        JsonObject args = params.has("arguments") && params.get("arguments").isJsonObject()
                ? params.getAsJsonObject("arguments")
                : new JsonObject();

        try {
            JsonObject payload;
            switch (name) {
                case "add_download":
                    payload = callAddDownload(args);
                    break;
                case "inspect_url":
                    payload = callInspectUrl(args);
                    break;
                case "list_tasks":
                    payload = callListTasks(args);
                    break;
                case "control_task":
                    payload = callControlTask(args);
                    break;
                case "search_torrents":
                    payload = callSearchTorrents(args);
                    break;
                case "nas_list_files":
                    payload = callNasListFiles(args);
                    break;
                case "nas_push_download_station":
                    payload = callNasPushDownloadStation(args);
                    break;
                default:
                    return toolError("Unknown tool: " + name);
            }
            return toolOk(payload);
        } catch (Exception ex) {
            return toolError(safeMessage(ex));
        }
    }

    private JsonObject callAddDownload(JsonObject args) {
        requireTaskManager();
        String rawUrl = getString(args, "url");
        if (rawUrl.isEmpty()) {
            throw new IllegalArgumentException("Missing required argument: url");
        }
        InputClassifier.Result classified = InputClassifier.classify(rawUrl);
        if (classified.getType() == InputClassifier.InputType.UNKNOWN) {
            throw new IllegalArgumentException("Unsupported URL or input: " + classified.getReason());
        }
        String normalized = classified.getNormalizedInput();
        String quality = getString(args, "quality");
        if (quality.isEmpty()) {
            quality = "best";
        }
        String customFilename = getString(args, "filename");
        if (!customFilename.isEmpty()) {
            customFilename = FilenameSanitizer.sanitize(customFilename, "download.bin");
        } else {
            customFilename = null;
        }
        String outputDir = getString(args, "outputDir");
        if (outputDir.isEmpty()) {
            outputDir = config.getOutputDir();
        }
        boolean uploadToNas = getBoolean(args, "uploadToNas", false);
        String nasDir = getString(args, "nasDir");
        if (!nasDir.isEmpty()) {
            nasDir = validateRemoteNasPath(nasDir);
        }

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
            created.setNasRemotePath(!nasDir.isEmpty() ? nasDir : config.getNas().getDefaultRemoteDir());
        }

        JsonObject out = new JsonObject();
        out.addProperty("ok", true);
        out.addProperty("taskId", created.getId());
        out.addProperty("title", created.getTitle());
        out.addProperty("sourceType", created.getSourceType().name());
        out.addProperty("status", created.getStatus().name());
        out.addProperty("outputDir", created.getOutputDir());
        return out;
    }

    private JsonObject callInspectUrl(JsonObject args) throws IOException {
        requireTaskManager();
        String rawUrl = getString(args, "url");
        if (rawUrl.isEmpty()) {
            throw new IllegalArgumentException("Missing required argument: url");
        }
        InputClassifier.Result classified = InputClassifier.classify(rawUrl);
        JsonObject out = new JsonObject();
        out.addProperty("inputType", classified.getType().name());
        out.addProperty("normalizedUrl", classified.getNormalizedInput());
        if (classified.getType() == InputClassifier.InputType.UNKNOWN) {
            out.addProperty("reason", classified.getReason());
            return out;
        }

        if (classified.getType() == InputClassifier.InputType.DIRECT_HTTP) {
            DirectFileMetadata meta = taskManager.probeDirect(classified.getNormalizedInput(), null);
            out.addProperty("filename", meta.getSuggestedFilename());
            out.addProperty("contentType", meta.getContentType());
            out.addProperty("contentLength", meta.getContentLength());
            out.addProperty("supportsRange", meta.isSupportsRange());
            out.addProperty("finalUrl", meta.getFinalUrl());
        } else if (classified.getType() == InputClassifier.InputType.BITTORRENT) {
            TorrentMetadata meta = taskManager.fetchBtMetadata(classified.getNormalizedInput());
            out.addProperty("name", meta.getName());
            out.addProperty("infoHash", meta.getInfoHashHex());
            out.addProperty("totalSize", meta.getTotalSize());
            out.addProperty("fileCount", meta.getNonPadFileCount());
        } else if (classified.getType() == InputClassifier.InputType.YOUTUBE
                || classified.getType() == InputClassifier.InputType.BILIBILI) {
            DownloadService svc = taskManager.createService();
            VideoInfo info = svc.fetchInfoWithoutPrompt(classified.getNormalizedInput());
            out.addProperty("title", info.getTitle());
            out.addProperty("author", info.getAuthor());
            out.addProperty("durationSeconds", info.getLengthSeconds());
            out.addProperty("formatCount", info.getFormats().size());
        }
        return out;
    }

    private JsonObject callListTasks(JsonObject args) {
        requireTaskManager();
        String filter = getString(args, "status").toUpperCase(Locale.ROOT);
        if (filter.isEmpty()) {
            filter = "ALL";
        }
        JsonArray arr = new JsonArray();
        for (DownloadTask t : taskManager.getTasks()) {
            if (!matchesStatusFilter(t, filter)) {
                continue;
            }
            JsonObject item = new JsonObject();
            item.addProperty("id", t.getId());
            item.addProperty("title", t.getTitle());
            item.addProperty("sourceType", t.getSourceType().name());
            item.addProperty("status", t.getStatus().name());
            item.addProperty("stageLabel", t.getStageLabel());
            item.addProperty("progressPercent", t.getProgressPercent());
            item.addProperty("downloadedBytes", t.getDownloadedBytes());
            item.addProperty("totalBytes", t.getTotalBytes());
            item.addProperty("speedBytesPerSec", Math.round(t.getSpeedBytesPerSec()));
            if (t.getTargetFilePath() != null) {
                item.addProperty("targetFilePath", t.getTargetFilePath());
            }
            arr.add(item);
        }
        JsonObject out = new JsonObject();
        out.addProperty("count", arr.size());
        out.add("tasks", arr);
        return out;
    }

    private JsonObject callControlTask(JsonObject args) {
        requireTaskManager();
        String taskId = getString(args, "taskId");
        String action = getString(args, "action").toLowerCase(Locale.ROOT);
        if (taskId.isEmpty() || action.isEmpty()) {
            throw new IllegalArgumentException("Both taskId and action (pause|resume|delete) are required");
        }
        DownloadTask target = null;
        for (DownloadTask t : taskManager.getTasks()) {
            if (taskId.equals(t.getId())) {
                target = t;
                break;
            }
        }
        if (target == null) {
            throw new IllegalArgumentException("Task not found: " + taskId);
        }

        JsonObject out = new JsonObject();
        out.addProperty("taskId", taskId);
        out.addProperty("action", action);
        if ("pause".equals(action)) {
            taskManager.pauseTask(target);
            out.addProperty("status", target.getStatus().name());
        } else if ("resume".equals(action)) {
            taskManager.resumeTask(target);
            out.addProperty("status", target.getStatus().name());
        } else if ("delete".equals(action)) {
            boolean deleteFiles = getBoolean(args, "deleteFiles", false);
            taskManager.removeTask(target, deleteFiles);
            out.addProperty("removed", true);
        } else {
            throw new IllegalArgumentException("Unsupported action: " + action + " (expected pause, resume, or delete)");
        }
        out.addProperty("ok", true);
        return out;
    }

    private JsonObject callSearchTorrents(JsonObject args) {
        String query = getString(args, "query");
        if (query.isEmpty()) {
            throw new IllegalArgumentException("Missing required argument: query");
        }
        String category = getString(args, "category");
        int limit = getInt(args, "limit", 10);
        limit = Math.max(1, Math.min(limit, 50));

        TorrentSearchService svc = torrentSearchService != null
                ? torrentSearchService
                : new TorrentSearchService(config.resolveProxyConfig());
        TorrentSearchService.SearchResponse resp = svc.search(
                query,
                category.isEmpty() ? null : category,
                TorrentSearchService.SortOrder.SEEDERS,
                limit);

        JsonArray items = new JsonArray();
        List<TorrentSearchResult> results = resp.getResults();
        for (int i = 0; i < results.size() && i < limit; i++) {
            TorrentSearchResult r = results.get(i);
            JsonObject obj = new JsonObject();
            obj.addProperty("title", r.getTitle());
            obj.addProperty("source", r.getSource());
            obj.addProperty("seeders", r.getSeeders());
            obj.addProperty("leechers", r.getLeechers());
            obj.addProperty("sizeBytes", r.getSizeBytes());
            obj.addProperty("magnetUri", r.getMagnetUri());
            items.add(obj);
        }
        JsonObject out = new JsonObject();
        out.addProperty("query", query);
        out.addProperty("count", items.size());
        out.add("results", items);
        return out;
    }

    private JsonObject callNasListFiles(JsonObject args) throws IOException {
        requireTaskManager();
        if (!config.getNas().isConfigured()) {
            throw new IllegalStateException("Synology NAS is not configured in Settings");
        }
        String rawDir = getString(args, "remoteDir");
        String dir = rawDir.isEmpty() ? "/" : validateRemoteNasPath(rawDir);
        List<NasRemoteEntry> entries = taskManager.getNasFileService().listDirectory(config.getNas(), null, dir);
        JsonArray arr = new JsonArray();
        for (NasRemoteEntry e : entries) {
            JsonObject obj = new JsonObject();
            obj.addProperty("name", e.getName());
            obj.addProperty("path", e.getPath());
            obj.addProperty("directory", e.isDirectory());
            obj.addProperty("sizeBytes", e.getSizeBytes());
            arr.add(obj);
        }
        JsonObject out = new JsonObject();
        out.addProperty("remoteDir", dir);
        out.addProperty("count", arr.size());
        out.add("entries", arr);
        return out;
    }

    private JsonObject callNasPushDownloadStation(JsonObject args) throws IOException {
        requireTaskManager();
        String rawUrl = getString(args, "url");
        if (rawUrl.isEmpty()) {
            throw new IllegalArgumentException("Missing required argument: url");
        }
        if (!config.getNas().isConfigured()) {
            throw new IllegalStateException("Synology NAS is not configured in Settings");
        }
        String dest = getString(args, "destination");
        String safeDest = dest.isEmpty()
                ? config.getNas().getDefaultRemoteDir()
                : validateRemoteNasPath(dest);
        taskManager.getNasFileService().pushUrlToDownloadStation(config.getNas(), null, rawUrl, safeDest);
        JsonObject out = new JsonObject();
        out.addProperty("ok", true);
        out.addProperty("destination", safeDest);
        return out;
    }

    static String validateRemoteNasPath(String rawPath) {
        if (rawPath == null || rawPath.trim().isEmpty()) {
            return "/";
        }
        String trimmed = rawPath.trim().replace('\\', '/');
        if (trimmed.contains("..") || trimmed.indexOf('\0') >= 0) {
            throw new IllegalArgumentException("Invalid remote NAS path (path traversal rejected)");
        }
        return SynologyPathUtil.toFileStationPath(trimmed);
    }

    private void requireTaskManager() {
        if (taskManager == null) {
            throw new IllegalStateException("DownloadTaskManager is not initialized");
        }
    }

    private static boolean matchesStatusFilter(DownloadTask t, String filter) {
        if ("ALL".equals(filter)) {
            return true;
        }
        if ("ACTIVE".equals(filter)) {
            return t.isActive();
        }
        return t.getStatus().name().equalsIgnoreCase(filter);
    }

    private static JsonObject toolOk(JsonObject payload) {
        String text = NasLogSanitizer.sanitize(GSON.toJson(payload));
        JsonObject textPart = new JsonObject();
        textPart.addProperty("type", "text");
        textPart.addProperty("text", text);
        JsonArray content = new JsonArray();
        content.add(textPart);

        JsonObject res = new JsonObject();
        res.add("content", content);
        res.addProperty("isError", false);
        return res;
    }

    private static JsonObject toolError(String message) {
        JsonObject textPart = new JsonObject();
        textPart.addProperty("type", "text");
        textPart.addProperty("text", NasLogSanitizer.sanitize(message != null ? message : "Tool execution failed"));
        JsonArray content = new JsonArray();
        content.add(textPart);

        JsonObject res = new JsonObject();
        res.add("content", content);
        res.addProperty("isError", true);
        return res;
    }

    private static JsonObject buildJsonRpcResult(JsonElement id, JsonObject result) {
        JsonObject resp = new JsonObject();
        resp.addProperty("jsonrpc", "2.0");
        resp.add("id", id != null ? id : JsonNull.INSTANCE);
        resp.add("result", result);
        return resp;
    }

    private static JsonObject buildJsonRpcError(JsonElement id, int code, String message) {
        JsonObject err = new JsonObject();
        err.addProperty("code", code);
        err.addProperty("message", NasLogSanitizer.sanitize(message != null ? message : "Error"));

        JsonObject resp = new JsonObject();
        resp.addProperty("jsonrpc", "2.0");
        resp.add("id", id != null ? id : JsonNull.INSTANCE);
        resp.add("error", err);
        return resp;
    }

    private static JsonObject toolDef(String name, String description, JsonObject inputSchema) {
        JsonObject def = new JsonObject();
        def.addProperty("name", name);
        def.addProperty("description", description);
        def.add("inputSchema", inputSchema);
        return def;
    }

    private static JsonObject schema(String[] requiredFields, NamedProp... props) {
        JsonObject properties = new JsonObject();
        for (NamedProp p : props) {
            JsonObject spec = new JsonObject();
            spec.addProperty("type", p.type);
            spec.addProperty("description", p.description);
            properties.add(p.name, spec);
        }
        JsonObject s = new JsonObject();
        s.addProperty("type", "object");
        s.add("properties", properties);
        if (requiredFields != null && requiredFields.length > 0) {
            JsonArray req = new JsonArray();
            for (String r : requiredFields) {
                req.add(r);
            }
            s.add("required", req);
        }
        return s;
    }

    private static NamedProp prop(String name, String type, String description) {
        return new NamedProp(name, type, description);
    }

    private static String safeMessage(Throwable t) {
        String msg = t.getMessage() != null ? t.getMessage() : t.getClass().getSimpleName();
        return NasLogSanitizer.sanitize(msg);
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

    private static boolean getBoolean(JsonObject obj, String key, boolean fallback) {
        if (obj == null || !obj.has(key) || obj.get(key).isJsonNull()) {
            return fallback;
        }
        try {
            return obj.get(key).getAsBoolean();
        } catch (Exception e) {
            return fallback;
        }
    }

    private static int getInt(JsonObject obj, String key, int fallback) {
        if (obj == null || !obj.has(key) || obj.get(key).isJsonNull()) {
            return fallback;
        }
        try {
            return obj.get(key).getAsInt();
        } catch (Exception e) {
            return fallback;
        }
    }

    private static final class NamedProp {
        final String name;
        final String type;
        final String description;

        NamedProp(String name, String type, String description) {
            this.name = name;
            this.type = type;
            this.description = description;
        }
    }
}
