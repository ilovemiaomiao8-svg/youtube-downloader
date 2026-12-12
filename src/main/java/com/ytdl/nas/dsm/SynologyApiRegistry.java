package com.ytdl.nas.dsm;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.ytdl.nas.NasConfig;
import com.ytdl.nas.security.NasHttpFactory;
import com.ytdl.nas.security.NasTlsException;
import com.ytdl.nas.security.NasTlsManager;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Dynamic Synology DSM API discovery registry backed by {@code SYNO.API.Info}.
 * <p>
 * Strictly avoids hardcoding DSM CGI paths (which change between DSM 6.x and 7.x); instead
 * queries the curated API whitelist once per connection and caches each API's {@code path},
 * {@code minVersion}, and {@code maxVersion}.
 */
public final class SynologyApiRegistry {

    public static final String API_AUTH = "SYNO.API.Auth";
    public static final String API_DSM_INFO = "SYNO.DSM.Info";
    public static final String API_FS_INFO = "SYNO.FileStation.Info";
    public static final String API_FS_LIST = "SYNO.FileStation.List";
    public static final String API_FS_CREATE_FOLDER = "SYNO.FileStation.CreateFolder";
    public static final String API_FS_UPLOAD = "SYNO.FileStation.Upload";
    public static final String API_FS_DOWNLOAD = "SYNO.FileStation.Download";
    public static final String API_FS_DELETE = "SYNO.FileStation.Delete";
    public static final String API_FS_RENAME = "SYNO.FileStation.Rename";
    public static final String API_DS2_TASK = "SYNO.DownloadStation2.Task";
    public static final String API_DS_TASK = "SYNO.DownloadStation.Task";
    public static final String API_DS_INFO = "SYNO.DownloadStation.Info";

    public static final List<String> DEFAULT_WHITELIST = Collections.unmodifiableList(Arrays.asList(
            API_AUTH,
            API_DSM_INFO,
            API_FS_INFO,
            API_FS_LIST,
            API_FS_CREATE_FOLDER,
            API_FS_UPLOAD,
            API_FS_DOWNLOAD,
            API_FS_DELETE,
            API_FS_RENAME,
            API_DS2_TASK,
            API_DS_TASK,
            API_DS_INFO
    ));

    public static final class ApiEntry {
        private final String name;
        private final String path;
        private final int minVersion;
        private final int maxVersion;

        public ApiEntry(String name, String path, int minVersion, int maxVersion) {
            this.name = name;
            this.path = path;
            this.minVersion = minVersion;
            this.maxVersion = maxVersion;
        }

        public String getName() {
            return name;
        }

        public String getPath() {
            return path;
        }

        public int getMinVersion() {
            return minVersion;
        }

        public int getMaxVersion() {
            return maxVersion;
        }

        public boolean supportsVersion(int version) {
            return version >= minVersion && version <= maxVersion;
        }
    }

    private final ConcurrentHashMap<String, ApiEntry> entries = new ConcurrentHashMap<String, ApiEntry>();
    private volatile String cachedServerKey = "";

    public synchronized void discover(NasConfig config) throws IOException {
        discover(config, DEFAULT_WHITELIST);
    }

    public synchronized void discover(NasConfig config, List<String> apiWhitelist) throws IOException {
        URI baseUri = NasHttpFactory.buildDsmBaseUri(config);
        String serverKey = baseUri.toString();
        if (serverKey.equals(cachedServerKey) && !entries.isEmpty()) {
            return;
        }

        List<String> targets = (apiWhitelist != null && !apiWhitelist.isEmpty()) ? apiWhitelist : DEFAULT_WHITELIST;
        String queryParam = String.join(",", targets);
        String urlStr = baseUri.toString()
                + "/webapi/query.cgi?api=SYNO.API.Info&version=1&method=query&query="
                + URLEncoder.encode(queryParam, StandardCharsets.UTF_8.name());

        URI uri = URI.create(urlStr);
        HttpURLConnection conn = null;
        try {
            conn = NasHttpFactory.openConnection(
                    uri, "GET", config,
                    NasHttpFactory.DEFAULT_CONNECT_TIMEOUT_MS,
                    NasHttpFactory.DEFAULT_API_READ_TIMEOUT_MS,
                    null);
            int status = conn.getResponseCode();
            String body = readResponseUtf8(conn, status);
            if (status < 200 || status >= 300) {
                throw new IOException("SYNO.API.Info HTTP " + status + ": " + truncate(body, 200));
            }

            JsonObject root = JsonParser.parseString(body).getAsJsonObject();
            boolean success = root.has("success") && root.get("success").getAsBoolean();
            if (!success) {
                int errCode = extractErrorCode(root);
                throw new SynologyApiException(errCode, "SYNO.API.Info", "query", null);
            }

            JsonObject data = root.has("data") && root.get("data").isJsonObject()
                    ? root.getAsJsonObject("data") : new JsonObject();
            entries.clear();
            for (Map.Entry<String, JsonElement> e : data.entrySet()) {
                if (!e.getValue().isJsonObject()) {
                    continue;
                }
                JsonObject obj = e.getValue().getAsJsonObject();
                String path = obj.has("path") && !obj.get("path").isJsonNull()
                        ? obj.get("path").getAsString().trim() : "";
                int minV = obj.has("minVersion") ? obj.get("minVersion").getAsInt() : 1;
                int maxV = obj.has("maxVersion") ? obj.get("maxVersion").getAsInt() : 1;
                if (!path.isEmpty()) {
                    entries.put(e.getKey(), new ApiEntry(e.getKey(), path, minV, maxV));
                }
            }
            if (!entries.containsKey(API_AUTH)) {
                throw new IOException("Target server responded to SYNO.API.Info without SYNO.API.Auth (not a Synology DSM endpoint?)");
            }
            this.cachedServerKey = serverKey;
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
    }

    public synchronized void clearCache() {
        entries.clear();
        cachedServerKey = "";
    }

    public boolean hasApi(String apiName) {
        return apiName != null && entries.containsKey(apiName);
    }

    public ApiEntry getEntry(String apiName) {
        return apiName != null ? entries.get(apiName) : null;
    }

    public ApiEntry requireApi(String apiName, String packageHint) throws SynologyApiException {
        ApiEntry entry = getEntry(apiName);
        if (entry == null) {
            String msg = (packageHint != null && !packageHint.isEmpty())
                    ? ("群晖未检测到 " + apiName + "（请确认已在套件中心安装并启用「" + packageHint + "」）")
                    : ("群晖未检测到接口 " + apiName);
            throw new SynologyApiException(102, apiName, "info", msg);
        }
        return entry;
    }

    /**
     * Picks the first supported version from {@code preferredVersions}, or falls back to
     * {@code entry.getMaxVersion()} if none of the preferred versions are listed.
     */
    public int negotiateVersion(String apiName, int... preferredVersions) throws SynologyApiException {
        ApiEntry entry = requireApi(apiName, null);
        if (preferredVersions != null) {
            for (int v : preferredVersions) {
                if (entry.supportsVersion(v)) {
                    return v;
                }
            }
        }
        return entry.getMaxVersion();
    }

    /**
     * Builds the full CGI endpoint URI for {@code apiName}, e.g.
     * {@code https://192.168.1.10:5001/webapi/entry.cgi}.
     */
    public URI buildApiEndpointUri(NasConfig config, String apiName) throws IOException {
        ApiEntry entry = requireApi(apiName, null);
        URI base = NasHttpFactory.buildDsmBaseUri(config);
        String relPath = entry.getPath();
        while (relPath.startsWith("/")) {
            relPath = relPath.substring(1);
        }
        if (!relPath.startsWith("webapi/")) {
            relPath = "webapi/" + relPath;
        }
        return URI.create(base.toString() + "/" + relPath);
    }

    static int extractErrorCode(JsonObject root) {
        if (root != null && root.has("error") && root.get("error").isJsonObject()) {
            JsonObject err = root.getAsJsonObject("error");
            if (err.has("code") && !err.get("code").isJsonNull()) {
                return err.get("code").getAsInt();
            }
        }
        return 100;
    }

    static String readResponseUtf8(HttpURLConnection conn, int status) throws IOException {
        InputStream in = (status >= 200 && status < 400) ? conn.getInputStream() : conn.getErrorStream();
        if (in == null) {
            return "";
        }
        try (InputStream stream = in) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            int maxBytes = 10 * 1024 * 1024;
            int total = 0;
            while ((n = stream.read(buf)) != -1) {
                int allow = Math.min(n, maxBytes - total);
                if (allow > 0) {
                    out.write(buf, 0, allow);
                    total += allow;
                }
                if (total >= maxBytes) {
                    break;
                }
            }
            return new String(out.toByteArray(), StandardCharsets.UTF_8);
        }
    }

    static String truncate(String s, int max) {
        if (s == null) {
            return "";
        }
        return s.length() <= max ? s : s.substring(0, max) + "...";
    }
}
