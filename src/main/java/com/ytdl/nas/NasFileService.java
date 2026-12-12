package com.ytdl.nas;

import com.ytdl.download.ConflictPolicy;
import com.ytdl.download.DirectDownloadRequest;
import com.ytdl.download.DirectFileService;
import com.ytdl.download.DownloadControl;
import com.ytdl.download.ProgressListener;
import com.ytdl.download.TokenBucketRateLimiter;
import com.ytdl.nas.dsm.SynologyApiRegistry;
import com.ytdl.nas.dsm.SynologyAuthClient;
import com.ytdl.nas.dsm.SynologyDownloadStationClient;
import com.ytdl.nas.dsm.SynologyDownloadTask;
import com.ytdl.nas.dsm.SynologyFileStationClient;
import com.ytdl.nas.dsm.SynologySession;
import com.ytdl.nas.security.NasHttpFactory;
import com.ytdl.nas.security.NasLogSanitizer;
import com.ytdl.nas.security.NasSecretStore;
import com.ytdl.nas.staging.StorageTargetClassifier;
import com.ytdl.nas.webdav.SynologyWebDavClient;
import com.ytdl.net.DirectFileMetadata;
import com.ytdl.net.HttpHelper;
import com.ytdl.util.FilenameSanitizer;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Stream;

/**
 * Unified Synology NAS service facade abstracting DSM Web API (File Station + Download Station),
 * WebDAV Server, and SMB local staging, plus multi-threaded {@code NAS_PULL} integration with
 * {@link DirectFileService}.
 */
public final class NasFileService {

    public static final class ConnectionTestResult {
        private final NasConfig.NasProtocol protocol;
        private final String summary;
        private final boolean downloadStationAvailable;
        private final boolean savedTrustedDeviceToken;
        private final String warning;

        public ConnectionTestResult(NasConfig.NasProtocol protocol,
                                    String summary,
                                    boolean downloadStationAvailable,
                                    boolean savedTrustedDeviceToken,
                                    String warning) {
            this.protocol = protocol;
            this.summary = summary != null ? summary : "";
            this.downloadStationAvailable = downloadStationAvailable;
            this.savedTrustedDeviceToken = savedTrustedDeviceToken;
            this.warning = warning != null ? warning : "";
        }

        public NasConfig.NasProtocol getProtocol() {
            return protocol;
        }

        public String getSummary() {
            return summary;
        }

        public boolean isDownloadStationAvailable() {
            return downloadStationAvailable;
        }

        public boolean isSavedTrustedDeviceToken() {
            return savedTrustedDeviceToken;
        }

        public String getWarning() {
            return warning;
        }
    }

    private final NasSecretStore secretStore;
    private final SynologyApiRegistry apiRegistry;
    private final SynologyAuthClient authClient;
    private final SynologyFileStationClient fileStationClient;
    private final SynologyDownloadStationClient downloadStationClient;
    private final SynologyWebDavClient webDavClient;
    private final StorageTargetClassifier storageClassifier;

    public NasFileService() {
        this(new NasSecretStore());
    }

    public NasFileService(NasSecretStore secretStore) {
        this.secretStore = secretStore != null ? secretStore : new NasSecretStore();
        this.apiRegistry = new SynologyApiRegistry();
        this.authClient = new SynologyAuthClient(apiRegistry, this.secretStore);
        this.fileStationClient = new SynologyFileStationClient(authClient);
        this.downloadStationClient = new SynologyDownloadStationClient(authClient);
        this.webDavClient = new SynologyWebDavClient(this.secretStore);
        this.storageClassifier = new StorageTargetClassifier();
    }

    public NasSecretStore getSecretStore() {
        return secretStore;
    }

    public SynologyApiRegistry getApiRegistry() {
        return apiRegistry;
    }

    public SynologyAuthClient getAuthClient() {
        return authClient;
    }

    public SynologyFileStationClient getFileStationClient() {
        return fileStationClient;
    }

    public SynologyDownloadStationClient getDownloadStationClient() {
        return downloadStationClient;
    }

    public SynologyWebDavClient getWebDavClient() {
        return webDavClient;
    }

    public void resetSession() {
        authClient.invalidateSession();
        apiRegistry.clearCache();
    }

    /**
     * Tests NAS connectivity according to {@link NasConfig#getProtocol()}.
     */
    public ConnectionTestResult testConnection(NasConfig config,
                                               String passwordOverride,
                                               String otpCode) throws IOException {
        if (config == null) {
            throw new IOException("NAS config is null");
        }
        String warning = NasLogSanitizer.isQuickConnectHost(config.getHost())
                ? "检测到 QuickConnect 域名：不支持 WebDAV 且大文件中继较慢，建议改用局域网 IP、Tailscale/WireGuard IP 或 DDNS。"
                : "";

        if (config.getProtocol() == NasConfig.NasProtocol.SMB_STAGING) {
            String target = config.getSmbTargetDir();
            if (target == null || target.trim().isEmpty()) {
                throw new IOException("SMB 目标路径未配置（例如 \\\\192.168.1.10\\video 或 Z:\\Media）");
            }
            Path p = Paths.get(target.trim());
            if (!Files.isDirectory(p)) {
                throw new IOException("SMB 目标路径不可访问或不存在: " + target);
            }
            StorageTargetClassifier.Classification cls = storageClassifier.classify(target, config);
            return new ConnectionTestResult(
                    NasConfig.NasProtocol.SMB_STAGING,
                    "SMB 共享目录可访问 (" + cls.getDetail() + ")",
                    false,
                    false,
                    warning);
        }

        if (config.getProtocol() == NasConfig.NasProtocol.WEBDAV) {
            webDavClient.testConnection(config, passwordOverride);
            return new ConnectionTestResult(
                    NasConfig.NasProtocol.WEBDAV,
                    "WebDAV 连接成功 (" + NasHttpFactory.buildWebDavBaseUri(config) + ")",
                    false,
                    false,
                    warning);
        }

        // Default: DSM_API
        authClient.invalidateSession();
        apiRegistry.clearCache();
        String prevDid = config.getEncryptedDeviceToken();
        SynologySession session = authClient.ensureSession(config, passwordOverride, otpCode);
        boolean dsAvail = downloadStationClient.isAvailable(config);
        boolean newDidSaved = session.hasDeviceId()
                && config.getEncryptedDeviceToken() != null
                && !config.getEncryptedDeviceToken().equals(prevDid);
        List<NasRemoteEntry> shares = fileStationClient.listShares(config, passwordOverride);
        String summary = "DSM API 连接成功 (Auth v" + session.getAuthVersion()
                + "，发现 " + shares.size() + " 个共享文件夹"
                + (dsAvail ? "，Download Station 已就绪" : "，未检测到 Download Station") + ")";
        return new ConnectionTestResult(
                NasConfig.NasProtocol.DSM_API, summary, dsAvail, newDidSaved, warning);
    }

    public List<NasRemoteEntry> listDirectory(NasConfig config,
                                              String passwordOverride,
                                              String remoteDir) throws IOException {
        if (config != null && config.getProtocol() == NasConfig.NasProtocol.WEBDAV) {
            return webDavClient.listDirectory(config, passwordOverride, remoteDir);
        }
        return fileStationClient.listDirectory(config, passwordOverride, remoteDir);
    }

    public List<NasRemoteEntry> listDirectoryRecursiveFiles(NasConfig config,
                                                            String passwordOverride,
                                                            String remoteDir) throws IOException {
        if (config != null && config.getProtocol() == NasConfig.NasProtocol.WEBDAV) {
            List<NasRemoteEntry> out = new ArrayList<NasRemoteEntry>();
            collectWebDavRecursive(config, passwordOverride, SynologyPathUtil.toFileStationPath(remoteDir), out, 0);
            return out;
        }
        return fileStationClient.listDirectoryRecursiveFiles(config, passwordOverride, remoteDir);
    }

    private void collectWebDavRecursive(NasConfig config,
                                        String passwordOverride,
                                        String dir,
                                        List<NasRemoteEntry> out,
                                        int depth) throws IOException {
        if (depth > 32) {
            return;
        }
        for (NasRemoteEntry e : webDavClient.listDirectory(config, passwordOverride, dir)) {
            if (FilenameSanitizer.isSynologySystemEntry(e.getName())) {
                continue;
            }
            if (e.isDirectory()) {
                collectWebDavRecursive(config, passwordOverride, e.getPath(), out, depth + 1);
            } else {
                out.add(e);
            }
        }
    }

    public void createFolder(NasConfig config,
                             String passwordOverride,
                             String parentDir,
                             String folderName,
                             boolean forceParent) throws IOException {
        if (config != null && config.getProtocol() == NasConfig.NasProtocol.WEBDAV) {
            String target = SynologyPathUtil.joinPath(parentDir, folderName);
            webDavClient.createDirectory(config, passwordOverride, target, forceParent);
        } else {
            fileStationClient.createFolder(config, passwordOverride, parentDir, folderName, forceParent);
        }
    }

    /**
     * Uploads either a single local file or an entire local directory tree (e.g. a BitTorrent
     * multi-file folder) to {@code remoteDir} via DSM File Station or WebDAV.
     */
    public SynologyFileStationClient.UploadResult uploadPayload(NasConfig config,
                                                                String passwordOverride,
                                                                Path localPayload,
                                                                String remoteDir,
                                                                String remoteFileName,
                                                                NasConfig.RemoteConflictPolicy conflictPolicy,
                                                                DownloadControl control,
                                                                NasTransferProgressListener progressListener) throws IOException {
        if (localPayload == null || !Files.exists(localPayload)) {
            throw new IOException("Local payload does not exist: " + localPayload);
        }
        if (Files.isRegularFile(localPayload)) {
            return uploadSingleFile(config, passwordOverride, localPayload, remoteDir, remoteFileName,
                    conflictPolicy, control, progressListener);
        }
        return uploadDirectoryTree(config, passwordOverride, localPayload, remoteDir, remoteFileName,
                conflictPolicy, control, progressListener);
    }

    public SynologyFileStationClient.UploadResult uploadSingleFile(NasConfig config,
                                                                   String passwordOverride,
                                                                   Path localFile,
                                                                   String remoteDir,
                                                                   String remoteFileName,
                                                                   NasConfig.RemoteConflictPolicy conflictPolicy,
                                                                   DownloadControl control,
                                                                   NasTransferProgressListener progressListener) throws IOException {
        if (config != null && config.getProtocol() == NasConfig.NasProtocol.WEBDAV) {
            return webDavClient.uploadFile(config, passwordOverride, localFile, remoteDir,
                    remoteFileName, conflictPolicy, control, progressListener);
        }
        return fileStationClient.uploadFile(config, passwordOverride, localFile, remoteDir,
                remoteFileName, conflictPolicy, control, progressListener);
    }

    private SynologyFileStationClient.UploadResult uploadDirectoryTree(NasConfig config,
                                                                       String passwordOverride,
                                                                       Path localDir,
                                                                       String remoteParentDir,
                                                                       String folderNameOverride,
                                                                       NasConfig.RemoteConflictPolicy conflictPolicy,
                                                                       DownloadControl control,
                                                                       NasTransferProgressListener progressListener) throws IOException {
        String rootFolderName = (folderNameOverride != null && !folderNameOverride.trim().isEmpty())
                ? folderNameOverride.trim() : localDir.getFileName().toString();
        String remoteRootDir = SynologyPathUtil.joinPath(remoteParentDir, rootFolderName);

        List<Path> files = new ArrayList<Path>();
        long totalBytes = 0L;
        try (Stream<Path> walk = Files.walk(localDir)) {
            List<Path> sorted = new ArrayList<Path>();
            walk.filter(Files::isRegularFile).sorted(Comparator.naturalOrder()).forEach(sorted::add);
            for (Path f : sorted) {
                Path rel = localDir.relativize(f);
                if (containsSkippableSegment(rel)) {
                    continue;
                }
                files.add(f);
                totalBytes += Files.size(f);
            }
        }

        final long grandTotal = totalBytes;
        long completedBefore = 0L;
        for (Path f : files) {
            Path rel = localDir.relativize(f);
            String targetSubDir = remoteRootDir;
            Path relParent = rel.getParent();
            if (relParent != null) {
                targetSubDir = SynologyPathUtil.joinPath(remoteRootDir, relParent.toString().replace('\\', '/'));
            }
            final long baseCompleted = completedBefore;
            SynologyFileStationClient.UploadResult single = uploadSingleFile(
                    config, passwordOverride, f, targetSubDir, f.getFileName().toString(),
                    conflictPolicy, control,
                    progressListener != null
                            ? (done, total, speed) -> progressListener.onProgress(baseCompleted + done, grandTotal, speed)
                            : null);
            completedBefore += single.isSkipped() ? Files.size(f) : single.getBytesUploaded();
        }
        return new SynologyFileStationClient.UploadResult(remoteRootDir, grandTotal, false);
    }

    public NasDownloadSpec buildDownloadSpec(NasConfig config,
                                             String passwordOverride,
                                             String remoteFilePath) throws IOException {
        if (config != null && config.getProtocol() == NasConfig.NasProtocol.WEBDAV) {
            return webDavClient.buildDownloadSpec(config, passwordOverride, remoteFilePath);
        }
        return fileStationClient.buildDownloadSpec(config, passwordOverride, remoteFilePath);
    }

    /**
     * Pulls a remote file from Synology NAS to {@code localOutputTarget} using the existing
     * multi-threaded resumable {@link DirectFileService} engine over an isolated NAS {@link HttpHelper}.
     */
    public DirectFileService.DirectDownloadResult pullRemoteFile(NasConfig config,
                                                                 String passwordOverride,
                                                                 String remoteFilePath,
                                                                 File localOutputTarget,
                                                                 String rawOutputHint,
                                                                 int threads,
                                                                 TokenBucketRateLimiter rateLimiter,
                                                                 ConflictPolicy conflictPolicy,
                                                                 ProgressListener progressListener,
                                                                 DownloadControl control) throws IOException {
        NasDownloadSpec spec = buildDownloadSpec(config, passwordOverride, remoteFilePath);
        HttpHelper nasHttp = NasHttpFactory.createPullHttpHelper(
                config,
                NasHttpFactory.DEFAULT_CONNECT_TIMEOUT_MS,
                NasHttpFactory.DEFAULT_UPLOAD_READ_TIMEOUT_MS);
        DirectFileService directService = new DirectFileService(nasHttp, Math.max(1, threads), -1L, rateLimiter);
        DirectFileMetadata meta = directService.probe(spec.getUrl(), spec.getHeaders(), null);

        // Guard against DSM fake HTTP 200 JSON error on expired SID during probe
        if (spec.isDsmFileStation()
                && meta.getContentType() != null
                && meta.getContentType().toLowerCase(java.util.Locale.ROOT).contains("application/json")
                && meta.getContentLength() > 0 && meta.getContentLength() < 4096) {
            try (HttpHelper.OpenedConnection peek = nasHttp.openRequest("GET", spec.getUrl(), spec.getHeaders())) {
                byte[] sample = readUpTo(peek.getConnection().getInputStream(), 4096);
                SynologyFileStationClient.verifyNotFake200JsonError(
                        peek.getStatusCode(), peek.getConnection().getContentType(), sample);
            }
        }

        File resolvedTarget = localOutputTarget;
        String resolvedHint = rawOutputHint;
        boolean hintIsDir = rawOutputHint != null
                && (rawOutputHint.endsWith("/") || rawOutputHint.endsWith("\\"));
        if (localOutputTarget.isDirectory() || hintIsDir) {
            String remoteName = SynologyPathUtil.fileName(remoteFilePath);
            if (remoteName == null || remoteName.trim().isEmpty()) {
                remoteName = spec.getSuggestedFileName();
            }
            String safeName = FilenameSanitizer.sanitize(remoteName, "nas-download.bin");
            resolvedTarget = new File(localOutputTarget, safeName);
            resolvedHint = resolvedTarget.getAbsolutePath();
        }

        DirectDownloadRequest req = DirectDownloadRequest.builder(spec.getUrl(), resolvedTarget)
                .metadata(meta)
                .label(resolvedTarget.getName())
                .headers(spec.getHeaders())
                .resumable(true)
                .conflictPolicy(conflictPolicy != null ? conflictPolicy : ConflictPolicy.RESUME_IF_MATCH)
                .build();
        return directService.download(req, resolvedHint, progressListener, control);
    }

    // ==================== Download Station Delegates ====================

    public List<SynologyDownloadTask> listRemoteTasks(NasConfig config, String passwordOverride) throws IOException {
        return downloadStationClient.listTasks(config, passwordOverride);
    }

    public void pushUrlToDownloadStation(NasConfig config,
                                         String passwordOverride,
                                         String urlOrMagnet,
                                         String destinationDir) throws IOException {
        String dest = (destinationDir != null && !destinationDir.trim().isEmpty())
                ? destinationDir : (config != null ? config.getDefaultRemoteDir() : "/downloads");
        downloadStationClient.createFromUrl(config, passwordOverride, urlOrMagnet, dest);
    }

    public void pushTorrentToDownloadStation(NasConfig config,
                                             String passwordOverride,
                                             Path torrentFile,
                                             String destinationDir) throws IOException {
        String dest = (destinationDir != null && !destinationDir.trim().isEmpty())
                ? destinationDir : (config != null ? config.getDefaultRemoteDir() : "/downloads");
        downloadStationClient.createFromTorrentFile(config, passwordOverride, torrentFile, dest);
    }

    public void pauseRemoteTask(NasConfig config, String passwordOverride, String taskId) throws IOException {
        downloadStationClient.pauseTask(config, passwordOverride, taskId);
    }

    public void resumeRemoteTask(NasConfig config, String passwordOverride, String taskId) throws IOException {
        downloadStationClient.resumeTask(config, passwordOverride, taskId);
    }

    public void deleteRemoteTask(NasConfig config,
                                 String passwordOverride,
                                 String taskId,
                                 boolean forceComplete) throws IOException {
        downloadStationClient.deleteTask(config, passwordOverride, taskId, forceComplete);
    }

    /**
     * Queries available/total volume capacity for the shared folder matching {@code remotePath}
     * (or the first share with volume status if no exact match). Returns {@code null} when unavailable.
     */
    public NasVolumeInfo queryVolumeInfoForPath(NasConfig config, String passwordOverride, String remotePath) {
        if (config == null || !config.isConfigured() || config.getProtocol() != NasConfig.NasProtocol.DSM_API) {
            return null;
        }
        try {
            List<NasVolumeInfo> volumes = fileStationClient.listShareVolumes(config, passwordOverride);
            if (volumes.isEmpty()) {
                return null;
            }
            String normTarget = SynologyPathUtil.toFileStationPath(
                    remotePath != null && !remotePath.trim().isEmpty() ? remotePath : config.getDefaultRemoteDir());
            for (NasVolumeInfo v : volumes) {
                if (v.hasCapacityData()
                        && (normTarget.equalsIgnoreCase(v.getSharePath())
                        || normTarget.toLowerCase(java.util.Locale.ROOT).startsWith(
                                v.getSharePath().toLowerCase(java.util.Locale.ROOT) + "/"))) {
                    return v;
                }
            }
            for (NasVolumeInfo v : volumes) {
                if (v.hasCapacityData()) {
                    return v;
                }
            }
        } catch (Exception ignored) {
        }
        return null;
    }

    /**
     * Triggers Emby / Jellyfin / Plex library refresh if configured on {@code config}.
     */
    public boolean notifyMediaLibraryIfConfigured(NasConfig config, String explicitTokenOverride) throws IOException {
        if (config == null || config.getMediaServerType() == MediaLibraryNotifier.ServerType.NONE) {
            return false;
        }
        MediaLibraryNotifier notifier = new MediaLibraryNotifier(secretStore);
        return notifier.triggerRefresh(config, explicitTokenOverride);
    }

    private static boolean containsSkippableSegment(Path relativePath) {
        for (Path part : relativePath) {
            String name = part.toString();
            if (FilenameSanitizer.isSynologySystemEntry(name)
                    || ".pad".equalsIgnoreCase(name)
                    || name.endsWith(".parts")
                    || name.endsWith(".part")
                    || name.endsWith(".part.meta")
                    || name.startsWith(".ytdl-nas-")) {
                return true;
            }
        }
        return false;
    }

    private static byte[] readUpTo(java.io.InputStream in, int max) throws IOException {
        if (in == null) {
            return new byte[0];
        }
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        byte[] buf = new byte[1024];
        int n;
        int total = 0;
        while ((n = in.read(buf)) != -1) {
            int allow = Math.min(n, max - total);
            if (allow > 0) {
                out.write(buf, 0, allow);
                total += allow;
            }
            if (total >= max) {
                break;
            }
        }
        return out.toByteArray();
    }
}
