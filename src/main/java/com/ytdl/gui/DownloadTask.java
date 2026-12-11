package com.ytdl.gui;

import com.ytdl.bt.TorrentMetadata;
import com.ytdl.download.DownloadControl;
import com.ytdl.youtube.VideoInfo;

import java.util.UUID;

/**
 * Observable download task model representing one video or BitTorrent download in the GUI queue.
 */
public final class DownloadTask {

    public enum Status {
        QUEUED("等待中"),
        PARSING("解析中"),
        DOWNLOADING("下载中"),
        MUXING("合并中"),
        SEEDING("做种中"),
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
    private final String url;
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

    public String getId() {
        return id;
    }

    public String getUrl() {
        return url;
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
        return "BT".equalsIgnoreCase(platform);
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
                || status == Status.SEEDING;
    }

    public boolean canPause() {
        return status == Status.QUEUED
                || status == Status.PARSING
                || status == Status.DOWNLOADING
                || status == Status.SEEDING;
    }

    public boolean canResume() {
        return status == Status.PAUSED || status == Status.FAILED;
    }
}
