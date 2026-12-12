package com.ytdl.nas.dsm;

import com.ytdl.nas.SynologyPathUtil;

import java.util.Locale;

/**
 * Immutable snapshot of a remote Synology Download Station task.
 */
public final class SynologyDownloadTask {

    private final String id;
    private final String title;
    private final String type;
    private final String status;
    private final String statusExtra;
    private final long sizeBytes;
    private final long downloadedBytes;
    private final long uploadedBytes;
    private final long downloadSpeedBps;
    private final long uploadSpeedBps;
    private final String destination;
    private final String uri;
    private final String username;
    private final long createTimeSec;
    private final long completedTimeSec;

    public SynologyDownloadTask(String id,
                                String title,
                                String type,
                                String status,
                                String statusExtra,
                                long sizeBytes,
                                long downloadedBytes,
                                long uploadedBytes,
                                long downloadSpeedBps,
                                long uploadSpeedBps,
                                String destination,
                                String uri,
                                String username,
                                long createTimeSec,
                                long completedTimeSec) {
        this.id = id != null ? id : "";
        this.title = title != null ? title : "";
        this.type = type != null ? type : "";
        this.status = status != null ? status.toLowerCase(Locale.ROOT) : "";
        this.statusExtra = statusExtra != null ? statusExtra : "";
        this.sizeBytes = Math.max(0L, sizeBytes);
        this.downloadedBytes = Math.max(0L, downloadedBytes);
        this.uploadedBytes = Math.max(0L, uploadedBytes);
        this.downloadSpeedBps = Math.max(0L, downloadSpeedBps);
        this.uploadSpeedBps = Math.max(0L, uploadSpeedBps);
        this.destination = (destination != null && !destination.trim().isEmpty())
                ? SynologyPathUtil.toFileStationPath(destination)
                : "";
        this.uri = uri != null ? uri : "";
        this.username = username != null ? username : "";
        this.createTimeSec = Math.max(0L, createTimeSec);
        this.completedTimeSec = Math.max(0L, completedTimeSec);
    }

    public String getId() {
        return id;
    }

    public String getTitle() {
        return title;
    }

    public String getType() {
        return type;
    }

    public String getStatus() {
        return status;
    }

    public String getStatusExtra() {
        return statusExtra;
    }

    public long getSizeBytes() {
        return sizeBytes;
    }

    public long getDownloadedBytes() {
        return downloadedBytes;
    }

    public long getUploadedBytes() {
        return uploadedBytes;
    }

    public long getDownloadSpeedBps() {
        return downloadSpeedBps;
    }

    public long getUploadSpeedBps() {
        return uploadSpeedBps;
    }

    public String getDestination() {
        return destination;
    }

    public String getUri() {
        return uri;
    }

    public String getUsername() {
        return username;
    }

    public long getCreateTimeSec() {
        return createTimeSec;
    }

    public long getCompletedTimeSec() {
        return completedTimeSec;
    }

    public double getProgressFraction() {
        if (isFinished()) {
            return 1.0;
        }
        if (sizeBytes <= 0L) {
            return 0.0;
        }
        return Math.max(0.0, Math.min(1.0, (double) downloadedBytes / (double) sizeBytes));
    }

    public boolean isFinished() {
        return "finished".equals(status) || "seeding".equals(status);
    }

    public boolean isPaused() {
        return "paused".equals(status);
    }

    public boolean isError() {
        return "error".equals(status);
    }

    public boolean isActive() {
        return "waiting".equals(status)
                || "downloading".equals(status)
                || "finishing".equals(status)
                || "hash_checking".equals(status)
                || "filehosting_waiting".equals(status)
                || "extracting".equals(status);
    }

    public String getLocalizedStatus() {
        switch (status) {
            case "waiting": return "等待中";
            case "downloading": return "下载中";
            case "paused": return "已暂停";
            case "finishing": return "收尾中";
            case "finished": return "已完成";
            case "hash_checking": return "校验中";
            case "seeding": return "做种中";
            case "filehosting_waiting": return "排队中";
            case "extracting": return "解压中";
            case "error": return statusExtra.isEmpty() ? "错误" : ("错误: " + statusExtra);
            default: return status.isEmpty() ? "未知" : status;
        }
    }

    @Override
    public String toString() {
        return "SynologyDownloadTask{id='" + id + "', title='" + title
                + "', status='" + status + "', size=" + sizeBytes + "}";
    }
}
