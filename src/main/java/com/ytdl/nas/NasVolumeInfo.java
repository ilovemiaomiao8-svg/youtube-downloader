package com.ytdl.nas;

/**
 * Storage volume free/total capacity reported by Synology DSM for a shared folder.
 */
public final class NasVolumeInfo {

    private final String sharePath;
    private final long freeBytes;
    private final long totalBytes;
    private final boolean readOnly;

    public NasVolumeInfo(String sharePath, long freeBytes, long totalBytes, boolean readOnly) {
        this.sharePath = SynologyPathUtil.toFileStationPath(sharePath);
        this.freeBytes = Math.max(0L, freeBytes);
        this.totalBytes = Math.max(0L, totalBytes);
        this.readOnly = readOnly;
    }

    public String getSharePath() {
        return sharePath;
    }

    public long getFreeBytes() {
        return freeBytes;
    }

    public long getTotalBytes() {
        return totalBytes;
    }

    public boolean isReadOnly() {
        return readOnly;
    }

    public boolean hasCapacityData() {
        return totalBytes > 0L;
    }

    public double getFreeRatio() {
        return totalBytes > 0L ? Math.max(0.0, Math.min(1.0, (double) freeBytes / (double) totalBytes)) : -1.0;
    }

    public boolean isLowSpace() {
        return totalBytes > 0L && (getFreeRatio() < 0.10 || freeBytes < 10L * 1024L * 1024L * 1024L);
    }
}
