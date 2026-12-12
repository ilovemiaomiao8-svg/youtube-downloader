package com.ytdl.gui;

import com.ytdl.bt.TorrentMetadata;
import com.ytdl.download.DownloadControl;
import com.ytdl.net.DirectFileMetadata;
import com.ytdl.youtube.VideoInfo;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/**
 * Observable download task model representing one video, BitTorrent, or direct HTTP/HTTPS file
 * download in the GUI queue.
 */
public final class DownloadTask {

    public enum SourceType {
        YOUTUBE,
        BILIBILI,
        BITTORRENT,
        HLS,
        EXTERNAL_YTDLP,
        DIRECT,
        NAS_PULL,
        NAS_UPLOAD
    }

    public enum Status {
        QUEUED("等待中"),
        PARSING("解析中"),
        DOWNLOADING("下载中"),
        MUXING("合并中"),
        SEEDING("做种中"),
        TRANSFERRING_TO_NAS("写入 NAS 中"),
        UPLOADING_TO_NAS("上传 NAS 中"),
        STAGED_PENDING_NAS("待写入 NAS"),
        PAUSED("已暂停"),
        COMPLETED("已完成"),
        FAILED("失败");

        private final String displayName;

        Status(String displayName) {
            this.displayName = displayName;
        }

        public String getDisplayName() {
            return displayName;
        }
    }

    private final String id;
    private volatile String url;
    private volatile SourceType sourceType;
    private volatile String title;
    private volatile String author;
    private volatile String platform;
    private volatile String quality;
    private volatile String formatSpec;
    private volatile String formatSummary;
    private volatile String outputDir;
    private volatile String targetFilePath;

    private volatile Status status;
    private volatile String stageLabel;
    private volatile long downloadedBytes;
    private volatile long totalBytes;
    private volatile double speedBytesPerSec;
    private volatile long etaSeconds;
    private volatile String errorMessage;
    private volatile boolean resumed;
    private final long createdAtMs;

    // BitTorrent-specific persisted & runtime metrics
    private volatile String btSelectedFiles;
    private volatile String btInfoHash;
    private volatile long totalUploadedBytes;
    private transient volatile double uploadSpeedBytesPerSec;
    private transient volatile int peerCount;
    private transient volatile int seedCount;
    private transient volatile double shareRatio;
    private transient volatile TorrentMetadata cachedTorrentMetadata;

    // Direct HTTP/HTTPS file-specific persisted & runtime metadata
    private volatile String preferredFilename;
    private volatile String finalUrl;
    private volatile String contentType;
    private volatile String etag;
    private volatile String lastModified;
    private volatile boolean supportsRange;
    private volatile Map<String, String> customHeaders = Collections.emptyMap();
    private volatile String expectedChecksum;
    private volatile boolean authExpired;
    private transient volatile DirectFileMetadata cachedDirectMetadata;

    // NAS local staging & remote transfer persisted fields
    private volatile boolean nasStaged;
    private volatile boolean downloadPhaseCompleted;
    private volatile boolean nasTransferCompleted;
    private volatile String stagingDir;
    private volatile String stagingPayloadPath;
    private volatile String nasFinalTargetPath;
    private volatile long stagedPayloadBytes;
    private volatile long nasTransferredBytes;
    private volatile long nasTotalBytes;
    private volatile boolean btCopyWhileSeeding;
    private volatile String nasRemotePath;
    private volatile boolean uploadToNasAfterDownload;
    private volatile boolean deleteLocalAfterNasUpload;
    private volatile boolean nasRemoteUploaded;

    private transient volatile VideoInfo cachedInfo;
    private transient volatile long cachedInfoAtMs;
    private transient volatile DownloadControl control = new DownloadControl();

    public DownloadTask(String url,
                        String title,
                        String author,
                        String platform,
                        String quality,
                        String formatSpec,
                        String formatSummary,
                        String outputDir,
                        String targetFilePath) {
        this(UUID.randomUUID().toString(), url, title, author, platform, quality, formatSpec,
                formatSummary, outputDir, targetFilePath, Status.QUEUED, "等待调度",
                0L, -1L, null, false, System.currentTimeMillis());
    }

    public DownloadTask(String id,
                        String url,
                        String title,
                        String author,
                        String platform,
                        String quality,
                        String formatSpec,
                        String formatSummary,
                        String outputDir,
                        String targetFilePath,
                        Status status,
                        String stageLabel,
                        long downloadedBytes,
                        long totalBytes,
                        String errorMessage,
                        boolean resumed,
                        long createdAtMs) {
        this.id = id != null ? id : UUID.randomUUID().toString();
        this.url = url;
        this.title = (title != null && !title.isEmpty()) ? title : url;
        this.author = author != null ? author : "";
        this.platform = platform != null ? platform : "Video";
        this.sourceType = inferSourceType(this.platform);
        this.quality = quality != null ? quality : "best";
        this.formatSpec = formatSpec;
        this.formatSummary = formatSummary != null ? formatSummary : quality;
        this.outputDir = outputDir;
        this.targetFilePath = targetFilePath;
        this.status = status != null ? status : Status.QUEUED;
        this.stageLabel = stageLabel != null ? stageLabel : "";
        this.downloadedBytes = Math.max(0L, downloadedBytes);
        this.totalBytes = totalBytes;
        this.etaSeconds = -1L;
        this.errorMessage = errorMessage;
        this.resumed = resumed;
        this.createdAtMs = createdAtMs > 0 ? createdAtMs : System.currentTimeMillis();
    }

    public static SourceType inferSourceType(String platform) {
        if (platform == null) {
            return SourceType.YOUTUBE;
        }
        if ("BT".equalsIgnoreCase(platform) || "BitTorrent".equalsIgnoreCase(platform)) {
            return SourceType.BITTORRENT;
        }
        if ("HLS".equalsIgnoreCase(platform) || "M3U8".equalsIgnoreCase(platform)) {
            return SourceType.HLS;
        }
        if ("yt-dlp".equalsIgnoreCase(platform) || "Media".equalsIgnoreCase(platform)) {
            return SourceType.EXTERNAL_YTDLP;
        }
        if ("HTTP".equalsIgnoreCase(platform) || "Direct".equalsIgnoreCase(platform) || "FILE".equalsIgnoreCase(platform)) {
            return SourceType.DIRECT;
        }
        if ("Bilibili".equalsIgnoreCase(platform)) {
            return SourceType.BILIBILI;
        }
        return SourceType.YOUTUBE;
    }

    public String getId() {
        return id;
    }

    public String getUrl() {
        return url;
    }

    public void setUrl(String url) {
        if (url != null && !url.trim().isEmpty()) {
            this.url = url.trim();
        }
    }

    public SourceType getSourceType() {
        return sourceType != null ? sourceType : inferSourceType(platform);
    }

    public void setSourceType(SourceType sourceType) {
        this.sourceType = sourceType != null ? sourceType : inferSourceType(platform);
    }

    public String getTitle() {
        return title;
    }

    public void setTitle(String title) {
        if (title != null && !title.isEmpty()) {
            this.title = title;
        }
    }

    public String getAuthor() {
        return author;
    }

    public void setAuthor(String author) {
        this.author = author != null ? author : "";
    }

    public String getPlatform() {
        return platform;
    }

    public void setPlatform(String platform) {
        this.platform = platform;
    }

    public String getQuality() {
        return quality;
    }

    public String getFormatSpec() {
        return formatSpec;
    }

    public String getFormatSummary() {
        return formatSummary;
    }

    public void setFormatSummary(String formatSummary) {
        this.formatSummary = formatSummary;
    }

    public String getOutputDir() {
        return outputDir;
    }

    public String getTargetFilePath() {
        return targetFilePath;
    }

    public void setTargetFilePath(String targetFilePath) {
        this.targetFilePath = targetFilePath;
    }

    public Status getStatus() {
        return status;
    }

    public void setStatus(Status status) {
        this.status = status;
    }

    public String getStageLabel() {
        return stageLabel;
    }

    public void setStageLabel(String stageLabel) {
        this.stageLabel = stageLabel != null ? stageLabel : "";
    }

    public long getDownloadedBytes() {
        return downloadedBytes;
    }

    public void setDownloadedBytes(long downloadedBytes) {
        this.downloadedBytes = Math.max(0L, downloadedBytes);
    }

    public long getTotalBytes() {
        return totalBytes;
    }

    public void setTotalBytes(long totalBytes) {
        this.totalBytes = totalBytes;
    }

    public double getSpeedBytesPerSec() {
        return speedBytesPerSec;
    }

    public void setSpeedBytesPerSec(double speedBytesPerSec) {
        this.speedBytesPerSec = Math.max(0.0, speedBytesPerSec);
    }

    public long getEtaSeconds() {
        return etaSeconds;
    }

    public void setEtaSeconds(long etaSeconds) {
        this.etaSeconds = etaSeconds;
    }

    public String getErrorMessage() {
        return errorMessage;
    }

    public void setErrorMessage(String errorMessage) {
        this.errorMessage = errorMessage;
    }

    public boolean isResumed() {
        return resumed;
    }

    public void setResumed(boolean resumed) {
        this.resumed = resumed;
    }

    public long getCreatedAtMs() {
        return createdAtMs;
    }

    public boolean isBtTask() {
        return getSourceType() == SourceType.BITTORRENT;
    }

    public boolean isDirectTask() {
        return getSourceType() == SourceType.DIRECT;
    }

    public boolean isHlsTask() {
        return getSourceType() == SourceType.HLS;
    }

    public boolean isExternalYtDlpTask() {
        return getSourceType() == SourceType.EXTERNAL_YTDLP;
    }

    public String getBtSelectedFiles() {
        return btSelectedFiles;
    }

    public void setBtSelectedFiles(String btSelectedFiles) {
        this.btSelectedFiles = btSelectedFiles;
    }

    public String getBtInfoHash() {
        return btInfoHash;
    }

    public void setBtInfoHash(String btInfoHash) {
        this.btInfoHash = btInfoHash;
    }

    public long getTotalUploadedBytes() {
        return totalUploadedBytes;
    }

    public void setTotalUploadedBytes(long totalUploadedBytes) {
        this.totalUploadedBytes = Math.max(0L, totalUploadedBytes);
    }

    public double getUploadSpeedBytesPerSec() {
        return uploadSpeedBytesPerSec;
    }

    public void setUploadSpeedBytesPerSec(double uploadSpeedBytesPerSec) {
        this.uploadSpeedBytesPerSec = Math.max(0.0, uploadSpeedBytesPerSec);
    }

    public int getPeerCount() {
        return peerCount;
    }

    public void setPeerCount(int peerCount) {
        this.peerCount = Math.max(0, peerCount);
    }

    public int getSeedCount() {
        return seedCount;
    }

    public void setSeedCount(int seedCount) {
        this.seedCount = Math.max(0, seedCount);
    }

    public double getShareRatio() {
        return shareRatio;
    }

    public void setShareRatio(double shareRatio) {
        this.shareRatio = Math.max(0.0, shareRatio);
    }

    public TorrentMetadata getCachedTorrentMetadata() {
        return cachedTorrentMetadata;
    }

    public void setCachedTorrentMetadata(TorrentMetadata cachedTorrentMetadata) {
        this.cachedTorrentMetadata = cachedTorrentMetadata;
    }

    public String getPreferredFilename() {
        return preferredFilename;
    }

    public void setPreferredFilename(String preferredFilename) {
        this.preferredFilename = (preferredFilename != null && !preferredFilename.trim().isEmpty())
                ? preferredFilename.trim()
                : null;
    }

    public String getFinalUrl() {
        return finalUrl;
    }

    public void setFinalUrl(String finalUrl) {
        this.finalUrl = finalUrl;
    }

    public String getContentType() {
        return contentType;
    }

    public void setContentType(String contentType) {
        this.contentType = contentType;
    }

    public String getEtag() {
        return etag;
    }

    public void setEtag(String etag) {
        this.etag = etag;
    }

    public String getLastModified() {
        return lastModified;
    }

    public void setLastModified(String lastModified) {
        this.lastModified = lastModified;
    }

    public boolean isSupportsRange() {
        return supportsRange;
    }

    public void setSupportsRange(boolean supportsRange) {
        this.supportsRange = supportsRange;
    }

    public Map<String, String> getCustomHeaders() {
        return customHeaders != null ? customHeaders : Collections.<String, String>emptyMap();
    }

    public void setCustomHeaders(Map<String, String> headers) {
        if (headers == null || headers.isEmpty()) {
            this.customHeaders = Collections.emptyMap();
        } else {
            this.customHeaders = Collections.unmodifiableMap(new LinkedHashMap<String, String>(headers));
        }
    }

    public String getExpectedChecksum() {
        return expectedChecksum;
    }

    public void setExpectedChecksum(String expectedChecksum) {
        this.expectedChecksum = (expectedChecksum != null && !expectedChecksum.trim().isEmpty())
                ? expectedChecksum.trim()
                : null;
    }

    public boolean isAuthExpired() {
        return authExpired;
    }

    public void setAuthExpired(boolean authExpired) {
        this.authExpired = authExpired;
    }

    public DirectFileMetadata getCachedDirectMetadata() {
        return cachedDirectMetadata;
    }

    public void setCachedDirectMetadata(DirectFileMetadata cachedDirectMetadata) {
        this.cachedDirectMetadata = cachedDirectMetadata;
    }

    public boolean isNasStaged() {
        return nasStaged;
    }

    public void setNasStaged(boolean nasStaged) {
        this.nasStaged = nasStaged;
    }

    public boolean isDownloadPhaseCompleted() {
        return downloadPhaseCompleted;
    }

    public void setDownloadPhaseCompleted(boolean downloadPhaseCompleted) {
        this.downloadPhaseCompleted = downloadPhaseCompleted;
    }

    public boolean isNasTransferCompleted() {
        return nasTransferCompleted;
    }

    public void setNasTransferCompleted(boolean nasTransferCompleted) {
        this.nasTransferCompleted = nasTransferCompleted;
    }

    public String getStagingDir() {
        return stagingDir;
    }

    public void setStagingDir(String stagingDir) {
        this.stagingDir = stagingDir;
    }

    public String getStagingPayloadPath() {
        return stagingPayloadPath;
    }

    public void setStagingPayloadPath(String stagingPayloadPath) {
        this.stagingPayloadPath = stagingPayloadPath;
    }

    public String getNasFinalTargetPath() {
        return nasFinalTargetPath;
    }

    public void setNasFinalTargetPath(String nasFinalTargetPath) {
        this.nasFinalTargetPath = nasFinalTargetPath;
    }

    public long getStagedPayloadBytes() {
        return stagedPayloadBytes;
    }

    public void setStagedPayloadBytes(long stagedPayloadBytes) {
        this.stagedPayloadBytes = Math.max(0L, stagedPayloadBytes);
    }

    public long getNasTransferredBytes() {
        return nasTransferredBytes;
    }

    public void setNasTransferredBytes(long nasTransferredBytes) {
        this.nasTransferredBytes = Math.max(0L, nasTransferredBytes);
    }

    public long getNasTotalBytes() {
        return nasTotalBytes;
    }

    public void setNasTotalBytes(long nasTotalBytes) {
        this.nasTotalBytes = Math.max(0L, nasTotalBytes);
    }

    public boolean isBtCopyWhileSeeding() {
        return btCopyWhileSeeding;
    }

    public void setBtCopyWhileSeeding(boolean btCopyWhileSeeding) {
        this.btCopyWhileSeeding = btCopyWhileSeeding;
    }

    public boolean isNasPullTask() {
        return sourceType == SourceType.NAS_PULL;
    }

    public boolean isNasUploadTask() {
        return sourceType == SourceType.NAS_UPLOAD;
    }

    public String getNasRemotePath() {
        return nasRemotePath;
    }

    public void setNasRemotePath(String nasRemotePath) {
        this.nasRemotePath = (nasRemotePath != null && !nasRemotePath.trim().isEmpty())
                ? nasRemotePath.trim() : null;
    }

    public boolean isUploadToNasAfterDownload() {
        return uploadToNasAfterDownload;
    }

    public void setUploadToNasAfterDownload(boolean uploadToNasAfterDownload) {
        this.uploadToNasAfterDownload = uploadToNasAfterDownload;
    }

    public boolean isDeleteLocalAfterNasUpload() {
        return deleteLocalAfterNasUpload;
    }

    public void setDeleteLocalAfterNasUpload(boolean deleteLocalAfterNasUpload) {
        this.deleteLocalAfterNasUpload = deleteLocalAfterNasUpload;
    }

    public boolean isNasRemoteUploaded() {
        return nasRemoteUploaded;
    }

    public void setNasRemoteUploaded(boolean nasRemoteUploaded) {
        this.nasRemoteUploaded = nasRemoteUploaded;
    }

    public VideoInfo getCachedInfo() {
        return cachedInfo;
    }

    public void setCachedInfo(VideoInfo info) {
        this.cachedInfo = info;
        this.cachedInfoAtMs = info != null ? System.currentTimeMillis() : 0L;
    }

    public boolean isCachedInfoFresh(long maxAgeMs) {
        return cachedInfo != null && (System.currentTimeMillis() - cachedInfoAtMs) < maxAgeMs;
    }

    public DownloadControl getControl() {
        if (control == null) {
            control = new DownloadControl();
        }
        return control;
    }

    public void resetControl() {
        control = new DownloadControl();
    }

    public double getProgressFraction() {
        if (status == Status.COMPLETED || status == Status.SEEDING) {
            return 1.0;
        }
        if (status == Status.TRANSFERRING_TO_NAS || status == Status.UPLOADING_TO_NAS) {
            if (nasTotalBytes > 0L) {
                return Math.max(0.0, Math.min(1.0, (double) nasTransferredBytes / (double) nasTotalBytes));
            }
            return -1.0;
        }
        if (status == Status.STAGED_PENDING_NAS) {
            if (nasTotalBytes > 0L && nasTransferredBytes > 0L) {
                return Math.max(0.0, Math.min(1.0, (double) nasTransferredBytes / (double) nasTotalBytes));
            }
            return 1.0;
        }
        if (totalBytes <= 0) {
            return -1.0;
        }
        return Math.max(0.0, Math.min(1.0, (double) downloadedBytes / (double) totalBytes));
    }

    public int getProgressPercent() {
        double f = getProgressFraction();
        if (f < 0) {
            return 0;
        }
        return (int) Math.round(f * 100.0);
    }

    public boolean isActive() {
        return status == Status.QUEUED
                || status == Status.PARSING
                || status == Status.DOWNLOADING
                || status == Status.MUXING
                || status == Status.SEEDING
                || status == Status.TRANSFERRING_TO_NAS
                || status == Status.UPLOADING_TO_NAS;
    }

    public boolean canPause() {
        return status == Status.QUEUED
                || status == Status.PARSING
                || status == Status.DOWNLOADING
                || status == Status.SEEDING
                || status == Status.TRANSFERRING_TO_NAS
                || status == Status.UPLOADING_TO_NAS;
    }

    public boolean canResume() {
        return status == Status.PAUSED
                || status == Status.FAILED
                || status == Status.STAGED_PENDING_NAS;
    }
}
