package com.ytdl.nas.dsm;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.ytdl.nas.NasConfig;
import com.ytdl.nas.SynologyPathUtil;
import com.ytdl.nas.security.NasHttpFactory;
import com.ytdl.nas.security.NasTlsException;
import com.ytdl.nas.security.NasTlsManager;
import com.ytdl.net.InputClassifier;

import java.io.IOException;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Synology Download Station remote offline download client.
 * <ul>
 *   <li>Auto-negotiates {@code SYNO.DownloadStation2.Task} (DSM 7 preferred) with seamless
 *       fallback to {@code SYNO.DownloadStation.Task} (DSM 6).</li>
 *   <li>Automatically converts target directories via
 *       {@link SynologyPathUtil#toDownloadStationDestination(String)} (stripping leading slash
 *       to prevent DSM Error {@code 101}/{@code 403}).</li>
 *   <li>Polls only {@code additional=detail,transfer} (strictly omitting {@code file}) to protect
 *       NAS CPU &amp; disk responsiveness on large multi-file torrents.</li>
 * </ul>
 */
public final class SynologyDownloadStationClient {

    private static final Gson GSON = new GsonBuilder().disableHtmlEscaping().create();

    private final SynologyAuthClient authClient;

    public SynologyDownloadStationClient(SynologyAuthClient authClient) {
        if (authClient == null) {
            throw new IllegalArgumentException("authClient cannot be null");
        }
        this.authClient = authClient;
    }

    public SynologyAuthClient getAuthClient() {
        return authClient;
    }

    /**
     * Returns true if the Synology NAS reports Download Station APIs in {@code SYNO.API.Info}.
     */
    public boolean isAvailable(NasConfig config) throws IOException {
        authClient.getRegistry().discover(config);
        return authClient.getRegistry().hasApi(SynologyApiRegistry.API_DS2_TASK)
                || authClient.getRegistry().hasApi(SynologyApiRegistry.API_DS_TASK);
    }

    /**
     * Returns true when {@code rawInput} is a YouTube/Bilibili video URL that Synology Download
     * Station cannot directly parse/mux, so callers should guide users to local download + NAS upload.
     */
    public static boolean shouldPreferLocalDownloadThenUpload(String rawInput) {
        if (rawInput == null || rawInput.trim().isEmpty()) {
            return false;
        }
        InputClassifier.Result classified = InputClassifier.classify(rawInput, false);
        return classified.getType() == InputClassifier.InputType.YOUTUBE
                || classified.getType() == InputClassifier.InputType.BILIBILI;
    }

    /**
     * Lists remote Download Station tasks with lightweight {@code detail,transfer} metadata only.
     */
    public List<SynologyDownloadTask> listTasks(NasConfig config, String passwordOverride) throws IOException {
        return authClient.executeWithSessionRetry(config, passwordOverride, session -> {
            String apiName = resolveTaskListApi();
            int version = authClient.getRegistry().negotiateVersion(apiName, 2, 1);
            Map<String, String> params = new LinkedHashMap<String, String>();
            params.put("additional", "detail,transfer");
            params.put("offset", "0");
            params.put("limit", "-1");
            JsonObject data = authClient.invokeDsmJsonApi(
                    config, session, apiName, version, "list", params, false);
            return parseTaskList(data.getAsJsonArray("tasks"));
        });
    }

    /**
     * Pushes a Magnet URI, HTTP/HTTPS direct URL, FTP/ED2K link, or remote .torrent URL to
     * Synology Download Station for 24/7 offline downloading.
     */
    public void createFromUrl(NasConfig config,
                              String passwordOverride,
                              String urlOrMagnet,
                              String destinationDir) throws IOException {
        if (urlOrMagnet == null || urlOrMagnet.trim().isEmpty()) {
            throw new IOException("Download URL or Magnet URI cannot be empty");
        }
        final String cleanUrl = urlOrMagnet.trim();
        final String dsDest = SynologyPathUtil.toDownloadStationDestination(destinationDir);

        authClient.executeWithSessionRetry(config, passwordOverride, session -> {
            if (authClient.getRegistry().hasApi(SynologyApiRegistry.API_DS2_TASK)) {
                int version = authClient.getRegistry().negotiateVersion(SynologyApiRegistry.API_DS2_TASK, 2, 1);
                Map<String, String> params = new LinkedHashMap<String, String>();
                params.put("type", "\"url\"");
                params.put("create_list", "false");
                params.put("url", GSON.toJson(Collections.singletonList(cleanUrl)));
                if (!dsDest.isEmpty()) {
                    params.put("destination", "\"" + escapeJsonString(dsDest) + "\"");
                }
                authClient.invokeDsmJsonApi(
                        config, session, SynologyApiRegistry.API_DS2_TASK, version, "create", params, true);
            } else {
                authClient.getRegistry().requireApi(SynologyApiRegistry.API_DS_TASK, "Download Station");
                int version = authClient.getRegistry().negotiateVersion(SynologyApiRegistry.API_DS_TASK, 3, 2, 1);
                Map<String, String> params = new LinkedHashMap<String, String>();
                params.put("uri", cleanUrl);
                if (!dsDest.isEmpty()) {
                    params.put("destination", dsDest);
                }
                authClient.invokeDsmJsonApi(
                        config, session, SynologyApiRegistry.API_DS_TASK, version, "create", params, true);
            }
            return null;
        });
    }

    /**
     * Uploads a local {@code .torrent} file to Synology Download Station via fixed-length
     * {@code multipart/form-data}.
     */
    public void createFromTorrentFile(NasConfig config,
                                      String passwordOverride,
                                      Path torrentFile,
                                      String destinationDir) throws IOException {
        if (torrentFile == null || !Files.isRegularFile(torrentFile)) {
            throw new IOException("Torrent file does not exist: " + torrentFile);
        }
        final byte[] torrentBytes = Files.readAllBytes(torrentFile);
        final String fileName = torrentFile.getFileName().toString()
                .replace("\"", "_").replace("\r", "").replace("\n", "");
        final String dsDest = SynologyPathUtil.toDownloadStationDestination(destinationDir);

        authClient.executeWithSessionRetry(config, passwordOverride, session -> {
            boolean useDs2 = authClient.getRegistry().hasApi(SynologyApiRegistry.API_DS2_TASK);
            String apiName = useDs2 ? SynologyApiRegistry.API_DS2_TASK : SynologyApiRegistry.API_DS_TASK;
            authClient.getRegistry().requireApi(apiName, "Download Station");
            int version = useDs2
                    ? authClient.getRegistry().negotiateVersion(apiName, 2, 1)
                    : authClient.getRegistry().negotiateVersion(apiName, 3, 2, 1);

            URI baseEndpoint = authClient.getRegistry().buildApiEndpointUri(config, apiName);
            Map<String, String> query = new LinkedHashMap<String, String>();
            query.put("api", apiName);
            query.put("version", String.valueOf(version));
            query.put("method", "create");
            query.put("_sid", session.getSid());
            if (session.hasSynoToken()) {
                query.put("SynoToken", session.getSynoToken());
            }
            URI uri = URI.create(baseEndpoint.toString() + "?" + SynologyAuthClient.encodeForm(query));

            String boundary = "----YtdlDsTorrent" + UUID.randomUUID().toString().replace("-", "");
            StringBuilder prefixSb = new StringBuilder(512);
            if (useDs2) {
                appendPart(prefixSb, boundary, "type", "\"file\"");
                appendPart(prefixSb, boundary, "create_list", "false");
                appendPart(prefixSb, boundary, "file", "[\"torrent\"]");
                if (!dsDest.isEmpty()) {
                    appendPart(prefixSb, boundary, "destination", "\"" + escapeJsonString(dsDest) + "\"");
                }
                prefixSb.append("--").append(boundary).append("\r\n");
                prefixSb.append("Content-Disposition: form-data; name=\"torrent\"; filename=\"")
                        .append(fileName).append("\"\r\n");
                prefixSb.append("Content-Type: application/x-bittorrent\r\n\r\n");
            } else {
                if (!dsDest.isEmpty()) {
                    appendPart(prefixSb, boundary, "destination", dsDest);
                }
                prefixSb.append("--").append(boundary).append("\r\n");
                prefixSb.append("Content-Disposition: form-data; name=\"file\"; filename=\"")
                        .append(fileName).append("\"\r\n");
                prefixSb.append("Content-Type: application/x-bittorrent\r\n\r\n");
            }
            byte[] prefix = prefixSb.toString().getBytes(StandardCharsets.UTF_8);
            byte[] suffix = ("\r\n--" + boundary + "--\r\n").getBytes(StandardCharsets.UTF_8);
            long totalLen = prefix.length + (long) torrentBytes.length + suffix.length;

            Map<String, String> headers = new LinkedHashMap<String, String>();
            headers.put("Content-Type", "multipart/form-data; boundary=" + boundary);
            if (session.hasSynoToken()) {
                headers.put("X-SYNO-TOKEN", session.getSynoToken());
            }

            HttpURLConnection conn = null;
            try {
                conn = NasHttpFactory.openConnection(
                        uri, "POST", config,
                        NasHttpFactory.DEFAULT_CONNECT_TIMEOUT_MS,
                        NasHttpFactory.DEFAULT_API_READ_TIMEOUT_MS,
                        headers);
                conn.setDoOutput(true);
                conn.setFixedLengthStreamingMode(totalLen);
                try (OutputStream out = conn.getOutputStream()) {
                    out.write(prefix);
                    out.write(torrentBytes);
                    out.write(suffix);
                    out.flush();
                }
                int status = conn.getResponseCode();
                String respBody = SynologyApiRegistry.readResponseUtf8(conn, status);
                if (status < 200 || status >= 300) {
                    throw new IOException(apiName + ".create HTTP " + status + ": "
                            + SynologyApiRegistry.truncate(respBody, 200));
                }
                SynologyAuthClient.parseDsmResponseData(respBody, apiName, "create");
                return null;
            } catch (IOException e) {
                NasTlsException tls = NasTlsManager.unwrapTlsException(e);
                if (tls != null) {
                    throw tls;
                }
                throw e;
            } finally {
                if (conn != null) {
                    conn.disconnect();
                }
            }
        });
    }

    public void pauseTask(NasConfig config, String passwordOverride, String taskId) throws IOException {
        controlTask(config, passwordOverride, taskId, "pause", false);
    }

    public void resumeTask(NasConfig config, String passwordOverride, String taskId) throws IOException {
        controlTask(config, passwordOverride, taskId, "resume", false);
    }

    public void deleteTask(NasConfig config,
                           String passwordOverride,
                           String taskId,
                           boolean forceComplete) throws IOException {
        controlTask(config, passwordOverride, taskId, "delete", forceComplete);
    }

    private void controlTask(NasConfig config,
                             String passwordOverride,
                             String taskId,
                             String method,
                             boolean forceComplete) throws IOException {
        if (taskId == null || taskId.trim().isEmpty()) {
            throw new IOException("Download Station task ID cannot be empty");
        }
        final String cleanId = taskId.trim();
        authClient.executeWithSessionRetry(config, passwordOverride, session -> {
            String apiName = resolveTaskControlApi();
            int version = authClient.getRegistry().negotiateVersion(apiName, 2, 1);
            Map<String, String> params = new LinkedHashMap<String, String>();
            if (SynologyApiRegistry.API_DS2_TASK.equals(apiName)) {
                params.put("id", GSON.toJson(Collections.singletonList(cleanId)));
            } else {
                params.put("id", cleanId);
            }
            if ("delete".equals(method)) {
                params.put("force_complete", String.valueOf(forceComplete));
            }
            authClient.invokeDsmJsonApi(config, session, apiName, version, method, params, true);
            return null;
        });
    }

    private String resolveTaskListApi() throws SynologyApiException {
        if (authClient.getRegistry().hasApi(SynologyApiRegistry.API_DS_TASK)) {
            return SynologyApiRegistry.API_DS_TASK;
        }
        if (authClient.getRegistry().hasApi(SynologyApiRegistry.API_DS2_TASK)) {
            return SynologyApiRegistry.API_DS2_TASK;
        }
        authClient.getRegistry().requireApi(SynologyApiRegistry.API_DS2_TASK, "Download Station");
        return SynologyApiRegistry.API_DS2_TASK;
    }

    private String resolveTaskControlApi() throws SynologyApiException {
        if (authClient.getRegistry().hasApi(SynologyApiRegistry.API_DS_TASK)) {
            return SynologyApiRegistry.API_DS_TASK;
        }
        authClient.getRegistry().requireApi(SynologyApiRegistry.API_DS2_TASK, "Download Station");
        return SynologyApiRegistry.API_DS2_TASK;
    }

    private static List<SynologyDownloadTask> parseTaskList(JsonArray tasksArr) {
        List<SynologyDownloadTask> result = new ArrayList<SynologyDownloadTask>();
        if (tasksArr == null) {
            return result;
        }
        for (JsonElement el : tasksArr) {
            if (!el.isJsonObject()) {
                continue;
            }
            JsonObject obj = el.getAsJsonObject();
            String id = getStr(obj, "id");
            String title = getStr(obj, "title");
            String type = getStr(obj, "type");
            String status = getStr(obj, "status");
            String username = getStr(obj, "username");
            long size = getLong(obj, "size");

            String statusExtra = "";
            if (obj.has("status_extra") && obj.get("status_extra").isJsonObject()) {
                statusExtra = getStr(obj.getAsJsonObject("status_extra"), "error_detail");
            }

            String destination = "";
            String uri = "";
            long createTime = 0L;
            long completedTime = 0L;
            long downloaded = 0L;
            long uploaded = 0L;
            long downSpeed = 0L;
            long upSpeed = 0L;

            if (obj.has("additional") && obj.get("additional").isJsonObject()) {
                JsonObject add = obj.getAsJsonObject("additional");
                if (add.has("detail") && add.get("detail").isJsonObject()) {
                    JsonObject detail = add.getAsJsonObject("detail");
                    destination = getStr(detail, "destination");
                    uri = getStr(detail, "uri");
                    createTime = getLong(detail, "create_time");
                    completedTime = getLong(detail, "completed_time");
                }
                if (add.has("transfer") && add.get("transfer").isJsonObject()) {
                    JsonObject transfer = add.getAsJsonObject("transfer");
                    downloaded = getLong(transfer, "size_downloaded");
                    uploaded = getLong(transfer, "size_uploaded");
                    downSpeed = getLong(transfer, "speed_download");
                    upSpeed = getLong(transfer, "speed_upload");
                }
            }

            result.add(new SynologyDownloadTask(
                    id, title, type, status, statusExtra, size, downloaded, uploaded,
                    downSpeed, upSpeed, destination, uri, username, createTime, completedTime));
        }
        return result;
    }

    private static void appendPart(StringBuilder sb, String boundary, String name, String value) {
        sb.append("--").append(boundary).append("\r\n");
        sb.append("Content-Disposition: form-data; name=\"").append(name).append("\"\r\n\r\n");
        sb.append(value).append("\r\n");
    }

    private static String escapeJsonString(String s) {
        return s.replace("\\", "\\\\").replace("\"", "\\\"");
    }

    private static String getStr(JsonObject obj, String key) {
        return (obj != null && obj.has(key) && !obj.get(key).isJsonNull())
                ? obj.get(key).getAsString() : "";
    }

    private static long getLong(JsonObject obj, String key) {
        if (obj == null || !obj.has(key) || obj.get(key).isJsonNull()) {
            return 0L;
        }
        try {
            return obj.get(key).getAsLong();
        } catch (Exception e) {
            return 0L;
        }
    }
}
