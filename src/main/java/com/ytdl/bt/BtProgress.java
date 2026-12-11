package com.ytdl.bt;

/**
 * Real-time progress snapshot emitted by {@link BtEngine} for a BitTorrent download.
 */
public final class BtProgress {

    public enum State {
        METADATA,
        CHECKING,
        DOWNLOADING,
        SEEDING,
        FINISHED,
        PAUSED,
        ERROR
    }

    private final State state;
    private final String name;
    private final String infoHashHex;
    private final long downloadedBytes;
    private final long totalBytes;
    private final long downloadRateBytesPerSec;
    private final long uploadRateBytesPerSec;
    private final long totalUploadedBytes;
    private final double shareRatio;
    private final int numPeers;
    private final int numSeeds;
    private final int listPeers;
    private final long dhtNodes;
    private final double progress;
    private final String errorMessage;

    public BtProgress(State state,
                      String name,
                      String infoHashHex,
                      long downloadedBytes,
                      long totalBytes,
                      long downloadRateBytesPerSec,
                      long uploadRateBytesPerSec,
                      long totalUploadedBytes,
                      double shareRatio,
                      int numPeers,
                      int numSeeds,
                      int listPeers,
                      long dhtNodes,
                      double progress,
                      String errorMessage) {
        this.state = state;
        this.name = name != null ? name : "";
        this.infoHashHex = infoHashHex != null ? infoHashHex : "";
        this.downloadedBytes = Math.max(0L, downloadedBytes);
        this.totalBytes = totalBytes;
        this.downloadRateBytesPerSec = Math.max(0L, downloadRateBytesPerSec);
        this.uploadRateBytesPerSec = Math.max(0L, uploadRateBytesPerSec);
        this.totalUploadedBytes = Math.max(0L, totalUploadedBytes);
        this.shareRatio = Math.max(0.0, shareRatio);
        this.numPeers = Math.max(0, numPeers);
        this.numSeeds = Math.max(0, numSeeds);
        this.listPeers = Math.max(0, listPeers);
        this.dhtNodes = Math.max(0L, dhtNodes);
        this.progress = Math.max(0.0, Math.min(1.0, progress));
        this.errorMessage = errorMessage;
    }

    public State getState() {
        return state;
    }

    public String getName() {
        return name;
    }

    public String getInfoHashHex() {
        return infoHashHex;
    }

    public long getDownloadedBytes() {
        return downloadedBytes;
    }

    public long getTotalBytes() {
        return totalBytes;
    }

    public long getDownloadRateBytesPerSec() {
        return downloadRateBytesPerSec;
    }

    public long getUploadRateBytesPerSec() {
        return uploadRateBytesPerSec;
    }

    public long getTotalUploadedBytes() {
        return totalUploadedBytes;
    }

    public double getShareRatio() {
        return shareRatio;
    }

    public int getNumPeers() {
        return numPeers;
    }

    public int getNumSeeds() {
        return numSeeds;
    }

    public int getListPeers() {
        return listPeers;
    }

    public long getDhtNodes() {
        return dhtNodes;
    }

    public double getProgress() {
        return progress;
    }

    public String getErrorMessage() {
        return errorMessage;
    }
}
