package com.ytdl.bt;

/**
 * Immutable descriptor of a single file inside a BitTorrent archive.
 */
public final class TorrentFileItem {

    private final int index;
    private final String path;
    private final long sizeBytes;
    private final boolean padFile;

    public TorrentFileItem(int index, String path, long sizeBytes, boolean padFile) {
        this.index = index;
        this.path = path != null ? path : ("file_" + index);
        this.sizeBytes = Math.max(0L, sizeBytes);
        this.padFile = padFile;
    }

    public int getIndex() {
        return index;
    }

    public String getPath() {
        return path;
    }

    public long getSizeBytes() {
        return sizeBytes;
    }

    public boolean isPadFile() {
        return padFile;
    }
}
