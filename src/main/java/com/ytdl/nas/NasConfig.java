package com.ytdl.nas;

import java.io.File;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * Persistent Synology NAS and SMB/UNC local staging configuration, embedded inside
 * {@link com.ytdl.gui.GuiConfig}. Secrets are stored exclusively as encrypted envelopes
 * (never plaintext) once M2 security layer is wired.
 */
public final class NasConfig {

    public static final int DEFAULT_DSM_HTTPS_PORT = 5001;
    public static final int DEFAULT_DSM_HTTP_PORT = 5000;
    public static final int DEFAULT_WEBDAV_HTTPS_PORT = 5006;
    public static final int DEFAULT_WEBDAV_HTTP_PORT = 5005;
    public static final int DEFAULT_TRANSFER_BUFFER_KB = 2048; // 2 MB
    public static final int MIN_TRANSFER_BUFFER_KB = 1024;     // 1 MB
    public static final int MAX_TRANSFER_BUFFER_KB = 4096;     // 4 MB

    public enum NasProtocol {
        DSM_API,
        WEBDAV,
        SMB_STAGING
    }

    public enum StagingMode {
        AUTO,
        ALWAYS,
        DISABLED
    }

    public enum VerifyMode {
        SIZE_ONLY,
        HEAD_TAIL_HASH,
        FULL_SHA256
    }

    public enum RemoteConflictPolicy {
        AUTO_RENAME,
        OVERWRITE,
        SKIP
    }

    // Connection & protocol settings (used in M2-M4)
    private boolean enabled = false;
    private String profileName = "我的群晖 NAS";
    private String host = "";
    private int port = DEFAULT_DSM_HTTPS_PORT;
    private boolean useHttps = true;
    private NasProtocol protocol = NasProtocol.DSM_API;

    // WebDAV supplementary settings
    private int webdavPort = DEFAULT_WEBDAV_HTTPS_PORT;
    private String webdavBasePath = "/";

    // Auth & security (encrypted envelopes only; never plaintext)
    private String username = "";
    private String encryptedSecret = "";
    private String encryptedWebdavSecret = "";
    private String encryptedDeviceToken = "";
    private String deviceName = "ytdl-desktop";
    private String trustedCertSha256 = "";
    private String nasProxyUrl = "";

    // Remote destination & upload automation
    private String defaultRemoteDir = "/downloads";
    private boolean autoUploadAfterDownload = false;
    private boolean deleteLocalAfterUpload = false;
    private RemoteConflictPolicy conflictPolicy = RemoteConflictPolicy.AUTO_RENAME;
    private int uploadRateLimitKBps = 0;

    // Smart file-type routing & Media Library refresh (Phase 4)
    private boolean autoRouteByFileType = false;
    private List<NasRoutingRule> routingRules = new ArrayList<NasRoutingRule>();
    private MediaLibraryNotifier.ServerType mediaServerType = MediaLibraryNotifier.ServerType.NONE;
    private String mediaServerUrl = "";
    private String encryptedMediaServerToken = "";
    private String plexSectionId = "all";

    // SMB / UNC local staging settings (M1)
    private StagingMode stagingMode = StagingMode.AUTO;
    private String localStagingDir = "";
    private String smbTargetDir = "";
    private List<String> additionalNasPaths = new ArrayList<String>();
    private boolean synologyEncryptedMode = false;
    private int maxConcurrentNasTransfers = 1;
    private int nasTransferBufferKB = DEFAULT_TRANSFER_BUFFER_KB;
    private VerifyMode verifyAfterNasTransfer = VerifyMode.SIZE_ONLY;

    public static Path getDefaultStagingDir() {
        String home = System.getProperty("user.home", ".");
        return Paths.get(home, ".ytdl", "staging").toAbsolutePath().normalize();
    }

    /**
     * Resolves the effective local staging root directory. Never defaults to system {@code %TEMP%}
     * so Windows Storage Sense / cleanup cannot delete finished downloads awaiting NAS delivery.
     */
    public Path resolveLocalStagingDir() {
        if (localStagingDir != null && !localStagingDir.trim().isEmpty()) {
            return Paths.get(localStagingDir.trim()).toAbsolutePath().normalize();
        }
        return getDefaultStagingDir();
    }

    public void normalize() {
        if (profileName == null || profileName.trim().isEmpty()) {
            profileName = "我的群晖 NAS";
        } else {
            profileName = profileName.trim();
        }
        if (host == null) {
            host = "";
        } else {
            String h = host.trim();
            String lower = h.toLowerCase(Locale.ROOT);
            if (lower.startsWith("https://")) {
                useHttps = true;
                h = h.substring("https://".length());
            } else if (lower.startsWith("http://")) {
                useHttps = false;
                h = h.substring("http://".length());
            }
            while (h.endsWith("/")) {
                h = h.substring(0, h.length() - 1);
            }
            host = h;
        }
        if (port <= 0 || port > 65535) {
            port = useHttps ? DEFAULT_DSM_HTTPS_PORT : DEFAULT_DSM_HTTP_PORT;
        }
        if (webdavPort <= 0 || webdavPort > 65535) {
            webdavPort = useHttps ? DEFAULT_WEBDAV_HTTPS_PORT : DEFAULT_WEBDAV_HTTP_PORT;
        }
        if (webdavBasePath == null || webdavBasePath.trim().isEmpty()) {
            webdavBasePath = "/";
        } else {
            String bp = webdavBasePath.trim().replace('\\', '/');
            if (!bp.startsWith("/")) {
                bp = "/" + bp;
            }
            webdavBasePath = bp;
        }
        if (protocol == null) {
            protocol = NasProtocol.DSM_API;
        }
        if (username == null) {
            username = "";
        } else {
            username = username.trim();
        }
        if (encryptedSecret == null) {
            encryptedSecret = "";
        }
        if (encryptedWebdavSecret == null) {
            encryptedWebdavSecret = "";
        }
        if (encryptedDeviceToken == null) {
            encryptedDeviceToken = "";
        }
        if (deviceName == null || deviceName.trim().isEmpty()) {
            deviceName = "ytdl-desktop";
        } else {
            deviceName = deviceName.trim();
        }
        if (trustedCertSha256 == null) {
            trustedCertSha256 = "";
        } else {
            trustedCertSha256 = trustedCertSha256.trim();
        }
        if (nasProxyUrl == null) {
            nasProxyUrl = "";
        } else {
            nasProxyUrl = nasProxyUrl.trim();
        }
        if (defaultRemoteDir == null || defaultRemoteDir.trim().isEmpty()) {
            defaultRemoteDir = "/downloads";
        } else {
            String rd = defaultRemoteDir.trim().replace('\\', '/');
            if (!rd.startsWith("/")) {
                rd = "/" + rd;
            }
            while (rd.length() > 1 && rd.endsWith("/")) {
                rd = rd.substring(0, rd.length() - 1);
            }
            defaultRemoteDir = rd;
        }
        if (conflictPolicy == null) {
            conflictPolicy = RemoteConflictPolicy.AUTO_RENAME;
        }
        if (uploadRateLimitKBps < 0) {
            uploadRateLimitKBps = 0;
        }
        if (stagingMode == null) {
            stagingMode = StagingMode.AUTO;
        }
        if (localStagingDir == null) {
            localStagingDir = "";
        } else {
            localStagingDir = localStagingDir.trim();
        }
        if (smbTargetDir == null) {
            smbTargetDir = "";
        } else {
            smbTargetDir = smbTargetDir.trim();
        }
        if (additionalNasPaths == null) {
            additionalNasPaths = new ArrayList<String>();
        } else {
            List<String> cleaned = new ArrayList<String>();
            for (String p : additionalNasPaths) {
                if (p != null && !p.trim().isEmpty()) {
                    cleaned.add(p.trim());
                }
            }
            additionalNasPaths = cleaned;
        }
        if (maxConcurrentNasTransfers < 1) {
            maxConcurrentNasTransfers = 1;
        } else if (maxConcurrentNasTransfers > 2) {
            maxConcurrentNasTransfers = 2;
        }
        if (nasTransferBufferKB < MIN_TRANSFER_BUFFER_KB) {
            nasTransferBufferKB = MIN_TRANSFER_BUFFER_KB;
        } else if (nasTransferBufferKB > MAX_TRANSFER_BUFFER_KB) {
            nasTransferBufferKB = MAX_TRANSFER_BUFFER_KB;
        }
        if (verifyAfterNasTransfer == null) {
            verifyAfterNasTransfer = VerifyMode.SIZE_ONLY;
        }
        if (routingRules == null) {
            routingRules = new ArrayList<NasRoutingRule>();
        }
        if (mediaServerType == null) {
            mediaServerType = MediaLibraryNotifier.ServerType.NONE;
        }
        if (mediaServerUrl == null) {
            mediaServerUrl = "";
        } else {
            mediaServerUrl = mediaServerUrl.trim();
        }
        if (encryptedMediaServerToken == null) {
            encryptedMediaServerToken = "";
        } else {
            encryptedMediaServerToken = encryptedMediaServerToken.trim();
        }
        if (plexSectionId == null || plexSectionId.trim().isEmpty()) {
            plexSectionId = "all";
        } else {
            plexSectionId = plexSectionId.trim();
        }
    }

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public String getProfileName() {
        return profileName;
    }

    public void setProfileName(String profileName) {
        this.profileName = profileName;
    }

    public String getHost() {
        return host;
    }

    public void setHost(String host) {
        this.host = host;
    }

    public int getPort() {
        return port;
    }

    public void setPort(int port) {
        this.port = port;
    }

    public boolean isUseHttps() {
        return useHttps;
    }

    public void setUseHttps(boolean useHttps) {
        this.useHttps = useHttps;
    }

    public NasProtocol getProtocol() {
        return protocol != null ? protocol : NasProtocol.DSM_API;
    }

    public void setProtocol(NasProtocol protocol) {
        this.protocol = protocol != null ? protocol : NasProtocol.DSM_API;
    }

    public int getWebdavPort() {
        return webdavPort;
    }

    public void setWebdavPort(int webdavPort) {
        this.webdavPort = webdavPort;
    }

    public String getWebdavBasePath() {
        return webdavBasePath;
    }

    public void setWebdavBasePath(String webdavBasePath) {
        this.webdavBasePath = webdavBasePath;
    }

    public String getUsername() {
        return username;
    }

    public void setUsername(String username) {
        this.username = username;
    }

    public String getEncryptedSecret() {
        return encryptedSecret;
    }

    public void setEncryptedSecret(String encryptedSecret) {
        this.encryptedSecret = encryptedSecret;
    }

    public String getEncryptedWebdavSecret() {
        return encryptedWebdavSecret;
    }

    public void setEncryptedWebdavSecret(String encryptedWebdavSecret) {
        this.encryptedWebdavSecret = encryptedWebdavSecret;
    }

    public String getEncryptedDeviceToken() {
        return encryptedDeviceToken;
    }

    public void setEncryptedDeviceToken(String encryptedDeviceToken) {
        this.encryptedDeviceToken = encryptedDeviceToken;
    }

    public String getDeviceName() {
        return deviceName;
    }

    public void setDeviceName(String deviceName) {
        this.deviceName = deviceName;
    }

    public String getTrustedCertSha256() {
        return trustedCertSha256;
    }

    public void setTrustedCertSha256(String trustedCertSha256) {
        this.trustedCertSha256 = trustedCertSha256;
    }

    public String getNasProxyUrl() {
        return nasProxyUrl;
    }

    public void setNasProxyUrl(String nasProxyUrl) {
        this.nasProxyUrl = nasProxyUrl;
    }

    public String getDefaultRemoteDir() {
        return defaultRemoteDir;
    }

    public void setDefaultRemoteDir(String defaultRemoteDir) {
        this.defaultRemoteDir = defaultRemoteDir;
    }

    public boolean isAutoUploadAfterDownload() {
        return autoUploadAfterDownload;
    }

    public void setAutoUploadAfterDownload(boolean autoUploadAfterDownload) {
        this.autoUploadAfterDownload = autoUploadAfterDownload;
    }

    public boolean isDeleteLocalAfterUpload() {
        return deleteLocalAfterUpload;
    }

    public void setDeleteLocalAfterUpload(boolean deleteLocalAfterUpload) {
        this.deleteLocalAfterUpload = deleteLocalAfterUpload;
    }

    public RemoteConflictPolicy getConflictPolicy() {
        return conflictPolicy != null ? conflictPolicy : RemoteConflictPolicy.AUTO_RENAME;
    }

    public void setConflictPolicy(RemoteConflictPolicy conflictPolicy) {
        this.conflictPolicy = conflictPolicy != null ? conflictPolicy : RemoteConflictPolicy.AUTO_RENAME;
    }

    public int getUploadRateLimitKBps() {
        return uploadRateLimitKBps;
    }

    public void setUploadRateLimitKBps(int uploadRateLimitKBps) {
        this.uploadRateLimitKBps = Math.max(0, uploadRateLimitKBps);
    }

    public StagingMode getStagingMode() {
        return stagingMode != null ? stagingMode : StagingMode.AUTO;
    }

    public void setStagingMode(StagingMode stagingMode) {
        this.stagingMode = stagingMode != null ? stagingMode : StagingMode.AUTO;
    }

    public String getLocalStagingDir() {
        return localStagingDir;
    }

    public void setLocalStagingDir(String localStagingDir) {
        this.localStagingDir = localStagingDir != null ? localStagingDir.trim() : "";
    }

    public String getSmbTargetDir() {
        return smbTargetDir;
    }

    public void setSmbTargetDir(String smbTargetDir) {
        this.smbTargetDir = smbTargetDir != null ? smbTargetDir.trim() : "";
    }

    public List<String> getAdditionalNasPaths() {
        return additionalNasPaths != null
                ? Collections.unmodifiableList(additionalNasPaths)
                : Collections.<String>emptyList();
    }

    public void setAdditionalNasPaths(List<String> additionalNasPaths) {
        this.additionalNasPaths = additionalNasPaths != null
                ? new ArrayList<String>(additionalNasPaths)
                : new ArrayList<String>();
    }

    public boolean isSynologyEncryptedMode() {
        return synologyEncryptedMode;
    }

    public void setSynologyEncryptedMode(boolean synologyEncryptedMode) {
        this.synologyEncryptedMode = synologyEncryptedMode;
    }

    public int getMaxConcurrentNasTransfers() {
        return Math.max(1, Math.min(2, maxConcurrentNasTransfers));
    }

    public void setMaxConcurrentNasTransfers(int maxConcurrentNasTransfers) {
        this.maxConcurrentNasTransfers = Math.max(1, Math.min(2, maxConcurrentNasTransfers));
    }

    public int getNasTransferBufferKB() {
        return Math.max(MIN_TRANSFER_BUFFER_KB, Math.min(MAX_TRANSFER_BUFFER_KB, nasTransferBufferKB));
    }

    public void setNasTransferBufferKB(int nasTransferBufferKB) {
        this.nasTransferBufferKB = Math.max(MIN_TRANSFER_BUFFER_KB, Math.min(MAX_TRANSFER_BUFFER_KB, nasTransferBufferKB));
    }

    public VerifyMode getVerifyAfterNasTransfer() {
        return verifyAfterNasTransfer != null ? verifyAfterNasTransfer : VerifyMode.SIZE_ONLY;
    }

    public void setVerifyAfterNasTransfer(VerifyMode verifyAfterNasTransfer) {
        this.verifyAfterNasTransfer = verifyAfterNasTransfer != null ? verifyAfterNasTransfer : VerifyMode.SIZE_ONLY;
    }

    public boolean isConfigured() {
        return enabled && host != null && !host.trim().isEmpty();
    }

    public boolean isAutoRouteByFileType() {
        return autoRouteByFileType;
    }

    public void setAutoRouteByFileType(boolean autoRouteByFileType) {
        this.autoRouteByFileType = autoRouteByFileType;
    }

    public List<NasRoutingRule> getRoutingRules() {
        return routingRules != null
                ? Collections.unmodifiableList(routingRules)
                : Collections.<NasRoutingRule>emptyList();
    }

    public void setRoutingRules(List<NasRoutingRule> routingRules) {
        this.routingRules = routingRules != null
                ? new ArrayList<NasRoutingRule>(routingRules)
                : new ArrayList<NasRoutingRule>();
    }

    public MediaLibraryNotifier.ServerType getMediaServerType() {
        return mediaServerType != null ? mediaServerType : MediaLibraryNotifier.ServerType.NONE;
    }

    public void setMediaServerType(MediaLibraryNotifier.ServerType mediaServerType) {
        this.mediaServerType = mediaServerType != null ? mediaServerType : MediaLibraryNotifier.ServerType.NONE;
    }

    public String getMediaServerUrl() {
        return mediaServerUrl != null ? mediaServerUrl : "";
    }

    public void setMediaServerUrl(String mediaServerUrl) {
        this.mediaServerUrl = mediaServerUrl != null ? mediaServerUrl.trim() : "";
    }

    public String getEncryptedMediaServerToken() {
        return encryptedMediaServerToken != null ? encryptedMediaServerToken : "";
    }

    public void setEncryptedMediaServerToken(String encryptedMediaServerToken) {
        this.encryptedMediaServerToken = encryptedMediaServerToken != null ? encryptedMediaServerToken.trim() : "";
    }

    public String getPlexSectionId() {
        return (plexSectionId != null && !plexSectionId.trim().isEmpty()) ? plexSectionId.trim() : "all";
    }

    public void setPlexSectionId(String plexSectionId) {
        this.plexSectionId = (plexSectionId != null && !plexSectionId.trim().isEmpty()) ? plexSectionId.trim() : "all";
    }

    /**
     * Deep-copies this NAS configuration profile for multi-NAS profile switching.
     */
    public NasConfig copy() {
        NasConfig c = new NasConfig();
        c.enabled = this.enabled;
        c.profileName = this.profileName;
        c.host = this.host;
        c.port = this.port;
        c.useHttps = this.useHttps;
        c.protocol = this.protocol;
        c.webdavPort = this.webdavPort;
        c.webdavBasePath = this.webdavBasePath;
        c.username = this.username;
        c.encryptedSecret = this.encryptedSecret;
        c.encryptedWebdavSecret = this.encryptedWebdavSecret;
        c.encryptedDeviceToken = this.encryptedDeviceToken;
        c.deviceName = this.deviceName;
        c.trustedCertSha256 = this.trustedCertSha256;
        c.nasProxyUrl = this.nasProxyUrl;
        c.defaultRemoteDir = this.defaultRemoteDir;
        c.autoUploadAfterDownload = this.autoUploadAfterDownload;
        c.deleteLocalAfterUpload = this.deleteLocalAfterUpload;
        c.conflictPolicy = this.conflictPolicy;
        c.uploadRateLimitKBps = this.uploadRateLimitKBps;
        c.autoRouteByFileType = this.autoRouteByFileType;
        List<NasRoutingRule> rulesCopy = new ArrayList<NasRoutingRule>();
        if (this.routingRules != null) {
            for (NasRoutingRule r : this.routingRules) {
                if (r != null) {
                    rulesCopy.add(new NasRoutingRule(r.getExtensions(), r.getRemoteDir()));
                }
            }
        }
        c.routingRules = rulesCopy;
        c.mediaServerType = this.mediaServerType;
        c.mediaServerUrl = this.mediaServerUrl;
        c.encryptedMediaServerToken = this.encryptedMediaServerToken;
        c.plexSectionId = this.plexSectionId;
        c.stagingMode = this.stagingMode;
        c.localStagingDir = this.localStagingDir;
        c.smbTargetDir = this.smbTargetDir;
        c.additionalNasPaths = this.additionalNasPaths != null
                ? new ArrayList<String>(this.additionalNasPaths) : new ArrayList<String>();
        c.synologyEncryptedMode = this.synologyEncryptedMode;
        c.maxConcurrentNasTransfers = this.maxConcurrentNasTransfers;
        c.nasTransferBufferKB = this.nasTransferBufferKB;
        c.verifyAfterNasTransfer = this.verifyAfterNasTransfer;
        c.normalize();
        return c;
    }

    public static boolean isDefaultStagingFile(File dir) {
        return dir != null && getDefaultStagingDir().equals(dir.toPath().toAbsolutePath().normalize());
    }
}
