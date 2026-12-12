package com.ytdl.nas.dsm;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.ytdl.download.DownloadAuthExpiredException;
import com.ytdl.download.DownloadCancelledException;
import com.ytdl.download.DownloadControl;
import com.ytdl.download.DownloadPausedException;
import com.ytdl.download.TokenBucketRateLimiter;
import com.ytdl.nas.NasConfig;
import com.ytdl.nas.NasDownloadSpec;
import com.ytdl.nas.NasRemoteEntry;
import com.ytdl.nas.NasTransferProgressListener;
import com.ytdl.nas.NasVolumeInfo;
import com.ytdl.nas.SynologyPathUtil;
import com.ytdl.nas.security.NasHttpFactory;
import com.ytdl.nas.security.NasTlsException;
import com.ytdl.nas.security.NasTlsManager;
import com.ytdl.util.FilenameSanitizer;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Synology DSM File Station client supporting:
 * <ul>
 *   <li>Shared folder listing ({@code list_share}) and directory listing ({@code list})</li>
 *   <li>Recursive folder flattening for single-file Range-resumable {@code NAS_PULL}</li>
 *   <li>Folder creation ({@code SYNO.FileStation.CreateFolder})</li>
 *   <li>Zero-heap fixed-length streaming uploads ({@code SYNO.FileStation.Upload}) with
 *       {@code file} strictly last and 64-bit {@code setFixedLengthStreamingMode(long)} to
 *       prevent DSM Error {@code 1800}</li>
 *   <li>Download descriptor construction ({@code SYNO.FileStation.Download}) + fake-HTTP-200
 *       JSON error interception</li>
 * </ul>
 */
public final class SynologyFileStationClient {

    private static final int UPLOAD_BUFFER_BYTES = 128 * 1024; // 128 KB
    private static final long PROGRESS_THROTTLE_MS = 50L;
    private static final String[] COMPOUND_EXTENSIONS = {
            ".tar.gz", ".tar.bz2", ".tar.xz", ".tar.zst", ".tar.lz4", ".user.js", ".d.ts"
    };

    public static final class UploadResult {
        private final String remotePath;
        private final long bytesUploaded;
        private final boolean skipped;

        public UploadResult(String remotePath, long bytesUploaded, boolean skipped) {
            this.remotePath = SynologyPathUtil.toFileStationPath(remotePath);
            this.bytesUploaded = Math.max(0L, bytesUploaded);
            this.skipped = skipped;
        }

        public String getRemotePath() {
            return remotePath;
        }

        public long getBytesUploaded() {
            return bytesUploaded;
        }

        public boolean isSkipped() {
            return skipped;
        }
    }

    private final SynologyAuthClient authClient;

    public SynologyFileStationClient(SynologyAuthClient authClient) {
        if (authClient == null) {
            throw new IllegalArgumentException("authClient cannot be null");
        }
        this.authClient = authClient;
    }

    public SynologyAuthClient getAuthClient() {
        return authClient;
    }

    /**
     * Lists top-level shared folders on the Synology NAS.
     */
    public List<NasRemoteEntry> listShares(NasConfig config, String passwordOverride) throws IOException {
        return authClient.executeWithSessionRetry(config, passwordOverride, session -> {
            int version = authClient.getRegistry().negotiateVersion(SynologyApiRegistry.API_FS_LIST, 2, 1);
            Map<String, String> params = new LinkedHashMap<String, String>();
            params.put("additional", "[\"size\",\"time\"]");
            JsonObject data = authClient.invokeDsmJsonApi(
                    config, session, SynologyApiRegistry.API_FS_LIST, version, "list_share", params, false);
            return parseFileArray(data.getAsJsonArray("shares"), true);
        });
    }

    /**
     * Queries Synology shared folder volume free/total space via {@code additional=["volume_status"]}.
     * Works for standard DSM user accounts without requiring administrator-only system APIs.
     */
    public List<NasVolumeInfo> listShareVolumes(NasConfig config, String passwordOverride) throws IOException {
        return authClient.executeWithSessionRetry(config, passwordOverride, session -> {
            int version = authClient.getRegistry().negotiateVersion(SynologyApiRegistry.API_FS_LIST, 2, 1);
            Map<String, String> params = new LinkedHashMap<String, String>();
            params.put("additional", "[\"volume_status\"]");
            JsonObject data = authClient.invokeDsmJsonApi(
                    config, session, SynologyApiRegistry.API_FS_LIST, version, "list_share", params, false);
            List<NasVolumeInfo> out = new ArrayList<NasVolumeInfo>();
            JsonArray shares = data != null && data.has("shares") && data.get("shares").isJsonArray()
                    ? data.getAsJsonArray("shares") : null;
            if (shares == null) {
                return out;
            }
            for (JsonElement el : shares) {
                if (el == null || !el.isJsonObject()) {
                    continue;
                }
                JsonObject share = el.getAsJsonObject();
                String path = share.has("path") && !share.get("path").isJsonNull()
                        ? share.get("path").getAsString() : "";
                if (path.isEmpty()) {
                    continue;
                }
                JsonObject additional = share.has("additional") && share.get("additional").isJsonObject()
                        ? share.getAsJsonObject("additional") : null;
                JsonObject vol = additional != null && additional.has("volume_status") && additional.get("volume_status").isJsonObject()
                        ? additional.getAsJsonObject("volume_status") : null;
                if (vol != null) {
                    long free = vol.has("freespace") && vol.get("freespace").isJsonPrimitive()
                            ? vol.get("freespace").getAsLong() : 0L;
                    long total = vol.has("totalspace") && vol.get("totalspace").isJsonPrimitive()
                            ? vol.get("totalspace").getAsLong() : 0L;
                    boolean ro = vol.has("readonly") && vol.get("readonly").isJsonPrimitive()
                            && vol.get("readonly").getAsBoolean();
                    out.add(new NasVolumeInfo(path, free, total, ro));
                }
            }
            return out;
        });
    }

    /**
     * Lists files and folders inside {@code remoteDir}. If {@code remoteDir} is {@code "/"},
     * delegates to {@link #listShares(NasConfig, String)}.
     */
    public List<NasRemoteEntry> listDirectory(NasConfig config,
                                              String passwordOverride,
                                              String remoteDir) throws IOException {
        String normalized = SynologyPathUtil.toFileStationPath(remoteDir);
        if ("/".equals(normalized)) {
            return listShares(config, passwordOverride);
        }
        return authClient.executeWithSessionRetry(config, passwordOverride, session -> {
            int version = authClient.getRegistry().negotiateVersion(SynologyApiRegistry.API_FS_LIST, 2, 1);
            Map<String, String> params = new LinkedHashMap<String, String>();
            params.put("folder_path", normalized);
            params.put("additional", "[\"size\",\"time\"]");
            JsonObject data = authClient.invokeDsmJsonApi(
                    config, session, SynologyApiRegistry.API_FS_LIST, version, "list", params, false);
            return parseFileArray(data.getAsJsonArray("files"), false);
        });
    }

    /**
     * Recursively expands a remote folder into individual file entries (skipping Synology system
     * entries like {@code @eaDir} / {@code #recycle}) so each file can be pulled via HTTP Range.
     */
    public List<NasRemoteEntry> listDirectoryRecursiveFiles(NasConfig config,
                                                            String passwordOverride,
                                                            String remoteDir) throws IOException {
        List<NasRemoteEntry> out = new ArrayList<NasRemoteEntry>();
        collectRecursiveFiles(config, passwordOverride, SynologyPathUtil.toFileStationPath(remoteDir), out, 0);
        return out;
    }

    private void collectRecursiveFiles(NasConfig config,
                                       String passwordOverride,
                                       String dir,
                                       List<NasRemoteEntry> out,
                                       int depth) throws IOException {
        if (depth > 32) {
            return;
        }
        List<NasRemoteEntry> children = listDirectory(config, passwordOverride, dir);
        for (NasRemoteEntry entry : children) {
            if (FilenameSanitizer.isSynologySystemEntry(entry.getName())) {
                continue;
            }
            if (entry.isDirectory()) {
                collectRecursiveFiles(config, passwordOverride, entry.getPath(), out, depth + 1);
            } else {
                out.add(entry);
            }
        }
    }

    /**
     * Creates a remote folder inside {@code parentDir}.
     */
    public NasRemoteEntry createFolder(NasConfig config,
                                       String passwordOverride,
                                       String parentDir,
                                       String folderName,
                                       boolean forceParent) throws IOException {
        String normParent = SynologyPathUtil.toFileStationPath(parentDir);
        if ("/".equals(normParent)) {
            throw new IOException("Cannot create folder directly at NAS root '/'; please select a shared folder first");
        }
        String safeName = sanitizeRemoteName(folderName, config);
        return authClient.executeWithSessionRetry(config, passwordOverride, session -> {
            int version = authClient.getRegistry().negotiateVersion(SynologyApiRegistry.API_FS_CREATE_FOLDER, 2, 1);
            Map<String, String> params = new LinkedHashMap<String, String>();
            params.put("folder_path", normParent);
            params.put("name", safeName);
            params.put("force_parent", String.valueOf(forceParent));
            JsonObject data = authClient.invokeDsmJsonApi(
                    config, session, SynologyApiRegistry.API_FS_CREATE_FOLDER, version, "create", params, true);
            List<NasRemoteEntry> created = parseFileArray(data.getAsJsonArray("folders"), false);
            if (!created.isEmpty()) {
                return created.get(0);
            }
            return new NasRemoteEntry(safeName, SynologyPathUtil.joinPath(normParent, safeName),
                    true, false, 0L, System.currentTimeMillis(), "", "");
        });
    }

    /**
     * Uploads a local file to {@code remoteDir} using {@code SYNO.FileStation.Upload} with
     * exact 64-bit {@code setFixedLengthStreamingMode(long)} and {@code file} strictly placed
     * as the final multipart field.
     */
    public UploadResult uploadFile(NasConfig config,
                                   String passwordOverride,
                                   Path localFile,
                                   String remoteDir,
                                   String remoteFileName,
                                   NasConfig.RemoteConflictPolicy conflictPolicy,
                                   DownloadControl control,
                                   NasTransferProgressListener progressListener) throws IOException {
        if (localFile == null || !Files.isRegularFile(localFile)) {
            throw new IOException("Local file does not exist: " + localFile);
        }
        String normDir = SynologyPathUtil.toFileStationPath(remoteDir);
        if ("/".equals(normDir)) {
            throw new IOException("Remote upload destination cannot be root '/'; please specify a shared folder");
        }

        NasConfig.RemoteConflictPolicy policy = conflictPolicy != null
                ? conflictPolicy
                : (config != null ? config.getConflictPolicy() : NasConfig.RemoteConflictPolicy.AUTO_RENAME);
        String baseName = (remoteFileName != null && !remoteFileName.trim().isEmpty())
                ? remoteFileName.trim() : localFile.getFileName().toString();
        String safeName = sanitizeRemoteName(baseName, config);
        DownloadControl ctrl = control != null ? control : DownloadControl.NONE;

        // Resolve conflict policy (SKIP / AUTO_RENAME) before streaming payload
        String resolvedName = safeName;
        String overwriteParam;
        if (policy == NasConfig.RemoteConflictPolicy.OVERWRITE) {
            overwriteParam = "true";
        } else {
            Set<String> existingNames = fetchExistingNamesBestEffort(config, passwordOverride, normDir);
            if (policy == NasConfig.RemoteConflictPolicy.SKIP) {
                if (existingNames.contains(safeName.toLowerCase(Locale.ROOT))) {
                    return new UploadResult(SynologyPathUtil.joinPath(normDir, safeName), 0L, true);
                }
                overwriteParam = "false";
            } else {
                resolvedName = pickNonConflictingName(safeName, existingNames);
                overwriteParam = "false";
            }
        }

        final String finalFileName = resolvedName;
        final String finalOverwrite = overwriteParam;
        final long fileSize = Files.size(localFile);
        final long mtimeSec = Files.getLastModifiedTime(localFile).toMillis() / 1000L;
        final TokenBucketRateLimiter rateLimiter = (config != null && config.getUploadRateLimitKBps() > 0)
                ? new TokenBucketRateLimiter(config.getUploadRateLimitKBps() * 1024L)
                : null;

        return authClient.executeWithSessionRetry(config, passwordOverride, session -> {
            int version = authClient.getRegistry().negotiateVersion(SynologyApiRegistry.API_FS_UPLOAD, 2, 3);
            URI baseEndpoint = authClient.getRegistry().buildApiEndpointUri(config, SynologyApiRegistry.API_FS_UPLOAD);

            // Include api/version/method/_sid/SynoToken in query string as required by DSM Upload CGI
            Map<String, String> query = new LinkedHashMap<String, String>();
            query.put("api", SynologyApiRegistry.API_FS_UPLOAD);
            query.put("version", String.valueOf(version));
            query.put("method", "upload");
            query.put("_sid", session.getSid());
            if (session.hasSynoToken()) {
                query.put("SynoToken", session.getSynoToken());
            }
            URI uploadUri = URI.create(baseEndpoint.toString() + "?" + SynologyAuthClient.encodeForm(query));

            String boundary = "----YtdlSynoBoundary" + UUID.randomUUID().toString().replace("-", "");
            byte[] prefix = buildMultipartPrefix(boundary, normDir, finalOverwrite, fileSize, mtimeSec, finalFileName);
            byte[] suffix = ("\r\n--" + boundary + "--\r\n").getBytes(StandardCharsets.UTF_8);
            long totalContentLength = prefix.length + fileSize + suffix.length;

            Map<String, String> headers = new LinkedHashMap<String, String>();
            headers.put("Content-Type", "multipart/form-data; boundary=" + boundary);
            if (session.hasSynoToken()) {
                headers.put("X-SYNO-TOKEN", session.getSynoToken());
            }

            HttpURLConnection conn = null;
            try {
                conn = NasHttpFactory.openConnection(
                        uploadUri, "POST", config,
                        NasHttpFactory.DEFAULT_CONNECT_TIMEOUT_MS,
                        NasHttpFactory.DEFAULT_UPLOAD_READ_TIMEOUT_MS,
                        headers);
                conn.setDoOutput(true);
                // Critical DSM rule: NEVER use chunked encoding (Error 1800) — set exact 64-bit Content-Length
                conn.setFixedLengthStreamingMode(totalContentLength);

                long uploadedBytes = 0L;
                long startMs = System.currentTimeMillis();
                long lastProgressMs = 0L;
                double ewmaSpeed = 0.0;
                long lastTickBytes = 0L;
                long lastTickMs = startMs;

                try (OutputStream out = conn.getOutputStream();
                     InputStream in = Files.newInputStream(localFile)) {
                    out.write(prefix);
                    byte[] buffer = new byte[UPLOAD_BUFFER_BYTES];
                    int read;
                    while ((read = in.read(buffer)) != -1) {
                        checkControl(ctrl);
                        if (rateLimiter != null) {
                            rateLimiter.acquire(read, ctrl);
                        }
                        out.write(buffer, 0, read);
                        uploadedBytes += read;

                        if (progressListener != null) {
                            long now = System.currentTimeMillis();
                            if (now - lastProgressMs >= PROGRESS_THROTTLE_MS || uploadedBytes == fileSize) {
                                long dt = Math.max(1L, now - lastTickMs);
                                double instSpeed = ((uploadedBytes - lastTickBytes) * 1000.0) / dt;
                                ewmaSpeed = ewmaSpeed <= 0.0 ? instSpeed : (0.3 * instSpeed + 0.7 * ewmaSpeed);
                                lastTickBytes = uploadedBytes;
                                lastTickMs = now;
                                lastProgressMs = now;
                                progressListener.onProgress(uploadedBytes, fileSize, ewmaSpeed);
                            }
                        }
                    }
                    checkControl(ctrl);
                    out.write(suffix);
                    out.flush();
                }

                int status = conn.getResponseCode();
                String respBody = SynologyApiRegistry.readResponseUtf8(conn, status);
                if (status < 200 || status >= 300) {
                    throw new IOException("SYNO.FileStation.Upload HTTP " + status + ": "
                            + SynologyApiRegistry.truncate(respBody, 200));
                }
                SynologyAuthClient.parseDsmResponseData(respBody, SynologyApiRegistry.API_FS_UPLOAD, "upload");
                if (progressListener != null) {
                    long elapsed = Math.max(1L, System.currentTimeMillis() - startMs);
                    progressListener.onProgress(fileSize, fileSize, (fileSize * 1000.0) / elapsed);
                }
                return new UploadResult(SynologyPathUtil.joinPath(normDir, finalFileName), fileSize, false);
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

    /**
     * Builds a {@link NasDownloadSpec} for {@code SYNO.FileStation.Download} ({@code mode=download})
     * ready to pass to {@code DirectFileService} for Range-resumable multi-threaded downloading.
     */
    public NasDownloadSpec buildDownloadSpec(NasConfig config,
                                             String passwordOverride,
                                             String remoteFilePath) throws IOException {
        String normPath = SynologyPathUtil.toFileStationPath(remoteFilePath);
        if ("/".equals(normPath)) {
            throw new IOException("Cannot download root directory '/'");
        }
        return authClient.executeWithSessionRetry(config, passwordOverride, session -> {
            int version = authClient.getRegistry().negotiateVersion(SynologyApiRegistry.API_FS_DOWNLOAD, 2, 1);
            URI endpoint = authClient.getRegistry().buildApiEndpointUri(config, SynologyApiRegistry.API_FS_DOWNLOAD);
            Map<String, String> query = new LinkedHashMap<String, String>();
            query.put("api", SynologyApiRegistry.API_FS_DOWNLOAD);
            query.put("version", String.valueOf(version));
            query.put("method", "download");
            query.put("path", normPath);
            query.put("mode", "download");
            query.put("_sid", session.getSid());
            if (session.hasSynoToken()) {
                query.put("SynoToken", session.getSynoToken());
            }

            String url = endpoint.toString() + "?" + SynologyAuthClient.encodeForm(query);
            Map<String, String> headers = new LinkedHashMap<String, String>();
            if (session.hasSynoToken()) {
                headers.put("X-SYNO-TOKEN", session.getSynoToken());
            }
            return new NasDownloadSpec(url, headers, SynologyPathUtil.fileName(normPath), normPath, true);
        });
    }

    /**
     * Guards against DSM's infamous "Fake HTTP 200 JSON Error" during {@code FileStation.Download},
     * where an expired {@code _sid} returns {@code HTTP 200} + {@code Content-Type: application/json}
     * with body {@code {"success":false,"error":{"code":119}}}.
     *
     * @throws DownloadAuthExpiredException if the JSON error indicates session expiration ({@code 106/107/119})
     * @throws SynologyApiException         if the JSON error indicates another DSM error
     */
    public static void verifyNotFake200JsonError(int httpStatus,
                                                 String contentType,
                                                 byte[] bodySample) throws IOException {
        if (httpStatus != 200 || bodySample == null || bodySample.length == 0) {
            return;
        }
        boolean looksJsonContentType = contentType != null
                && contentType.toLowerCase(Locale.ROOT).contains("application/json");
        String text = new String(bodySample, StandardCharsets.UTF_8).trim();
        if (!looksJsonContentType && !text.startsWith("{\"error\"") && !text.startsWith("{\"success\":false")) {
            return;
        }
        try {
            JsonElement parsed = JsonParser.parseString(text);
            if (!parsed.isJsonObject()) {
                return;
            }
            JsonObject obj = parsed.getAsJsonObject();
            if (obj.has("success") && !obj.get("success").getAsBoolean()) {
                int code = SynologyApiRegistry.extractErrorCode(obj);
                if (code == 106 || code == 107 || code == 119) {
                    throw new DownloadAuthExpiredException(
                            401,
                            "",
                            "群晖 DSM 会话已失效 (code " + code + ")，请重新登录后续传");
                }
                throw new SynologyApiException(code, SynologyApiRegistry.API_FS_DOWNLOAD, "download", null);
            }
        } catch (DownloadAuthExpiredException | SynologyApiException e) {
            throw e;
        } catch (Exception ignored) {
            // Genuine JSON file downloaded from NAS (not a DSM error envelope)
        }
    }

    /**
     * Builds the multipart/form-data prefix with metadata fields strictly BEFORE the {@code file}
     * part header, per Synology DSM {@code SYNO.FileStation.Upload} requirements.
     */
    static byte[] buildMultipartPrefix(String boundary,
                                       String remoteDir,
                                       String overwriteParam,
                                       long fileSize,
                                       long mtimeSec,
                                       String remoteFileName) {
        String safeHeaderFilename = remoteFileName
                .replace("\"", "_")
                .replace("\r", "")
                .replace("\n", "");
        StringBuilder sb = new StringBuilder(512);
        appendFormField(sb, boundary, "path", remoteDir);
        appendFormField(sb, boundary, "create_parents", "true");
        appendFormField(sb, boundary, "overwrite", overwriteParam);
        appendFormField(sb, boundary, "size", String.valueOf(fileSize));
        appendFormField(sb, boundary, "mtime", String.valueOf(mtimeSec));

        // File field MUST be strictly last
        sb.append("--").append(boundary).append("\r\n");
        sb.append("Content-Disposition: form-data; name=\"file\"; filename=\"")
                .append(safeHeaderFilename).append("\"\r\n");
        sb.append("Content-Type: application/octet-stream\r\n\r\n");
        return sb.toString().getBytes(StandardCharsets.UTF_8);
    }

    private static void appendFormField(StringBuilder sb, String boundary, String name, String value) {
        sb.append("--").append(boundary).append("\r\n");
        sb.append("Content-Disposition: form-data; name=\"").append(name).append("\"\r\n\r\n");
        sb.append(value).append("\r\n");
    }

    private Set<String> fetchExistingNamesBestEffort(NasConfig config,
                                                     String passwordOverride,
                                                     String remoteDir) {
        Set<String> names = new HashSet<String>();
        try {
            List<NasRemoteEntry> entries = listDirectory(config, passwordOverride, remoteDir);
            for (NasRemoteEntry entry : entries) {
                if (entry.getName() != null) {
                    names.add(entry.getName().toLowerCase(Locale.ROOT));
                }
            }
        } catch (IOException ignored) {
            // Directory may not exist yet (create_parents=true will create it)
        }
        return names;
    }

    static String pickNonConflictingName(String fileName, Set<String> existingLowerNames) {
        if (existingLowerNames == null || !existingLowerNames.contains(fileName.toLowerCase(Locale.ROOT))) {
            return fileName;
        }
        String ext = extractExtension(fileName);
        String stem = fileName.substring(0, fileName.length() - ext.length());
        for (int i = 1; i <= 9999; i++) {
            String candidate = stem + " (" + i + ")" + ext;
            if (!existingLowerNames.contains(candidate.toLowerCase(Locale.ROOT))) {
                return candidate;
            }
        }
        return stem + "_" + System.currentTimeMillis() + ext;
    }

    private static String extractExtension(String name) {
        String lower = name.toLowerCase(Locale.ROOT);
        for (String ce : COMPOUND_EXTENSIONS) {
            if (lower.endsWith(ce) && name.length() > ce.length()) {
                return name.substring(name.length() - ce.length());
            }
        }
        int dot = name.lastIndexOf('.');
        if (dot > 0 && dot < name.length() - 1) {
            return name.substring(dot);
        }
        return "";
    }

    private static String sanitizeRemoteName(String rawName, NasConfig config) {
        int byteLimit = (config != null && config.isSynologyEncryptedMode())
                ? FilenameSanitizer.MAX_SYNOLOGY_ECRYPTFS_BYTES
                : FilenameSanitizer.MAX_UTF8_COMPONENT_BYTES;
        return FilenameSanitizer.sanitizePreservingExtension(rawName, null, "file", false, byteLimit);
    }

    private static List<NasRemoteEntry> parseFileArray(JsonArray arr, boolean shareRoot) {
        List<NasRemoteEntry> list = new ArrayList<NasRemoteEntry>();
        if (arr == null) {
            return list;
        }
        for (JsonElement el : arr) {
            if (!el.isJsonObject()) {
                continue;
            }
            JsonObject obj = el.getAsJsonObject();
            String name = obj.has("name") && !obj.get("name").isJsonNull()
                    ? obj.get("name").getAsString() : "";
            String path = obj.has("path") && !obj.get("path").isJsonNull()
                    ? obj.get("path").getAsString() : ("/" + name);
            if (FilenameSanitizer.isSynologySystemEntry(name)) {
                continue;
            }
            boolean isDir = shareRoot || (obj.has("isdir") && !obj.get("isdir").isJsonNull()
                    && obj.get("isdir").getAsBoolean());
            long size = 0L;
            long mtimeMs = 0L;
            if (obj.has("additional") && obj.get("additional").isJsonObject()) {
                JsonObject add = obj.getAsJsonObject("additional");
                if (add.has("size") && !add.get("size").isJsonNull()) {
                    size = add.get("size").getAsLong();
                }
                if (add.has("time") && add.get("time").isJsonObject()) {
                    JsonObject time = add.getAsJsonObject("time");
                    if (time.has("mtime") && !time.get("mtime").isJsonNull()) {
                        mtimeMs = time.get("mtime").getAsLong() * 1000L;
                    }
                }
            }
            list.add(new NasRemoteEntry(name, path, isDir, shareRoot, size, mtimeMs, "", ""));
        }
        return list;
    }

    private static void checkControl(DownloadControl ctrl) throws IOException {
        if (ctrl == null) {
            return;
        }
        if (ctrl.isCancelled()) {
            throw new DownloadCancelledException("NAS upload cancelled");
        }
        if (ctrl.isPaused()) {
            throw new DownloadPausedException("NAS upload paused");
        }
    }

    static String urlEncode(String value) {
        try {
            return URLEncoder.encode(value, StandardCharsets.UTF_8.name());
        } catch (Exception e) {
            return value;
        }
    }
}
