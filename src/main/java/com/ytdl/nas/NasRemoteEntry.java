package com.ytdl.nas;

/**
 * Unified remote file or folder entry returned by both Synology DSM File Station and WebDAV.
 */
public final class NasRemoteEntry {

    private final String name;
    private final String path;
    private final boolean directory;
    private final boolean shareRoot;
    private final long sizeBytes;
    private final long modifiedEpochMs;
    private final String etag;
    private final String contentType;

    public NasRemoteEntry(String name,
                          String path,
                          boolean directory,
                          boolean shareRoot,
                          long sizeBytes,
                          long modifiedEpochMs,
                          String etag,
                          String contentType) {
        this.name = name != null ? name : "";
        this.path = SynologyPathUtil.toFileStationPath(path);
        this.directory = directory;
        this.shareRoot = shareRoot;
        this.sizeBytes = Math.max(0L, sizeBytes);
        this.modifiedEpochMs = Math.max(0L, modifiedEpochMs);
        this.etag = etag != null ? etag : "";
        this.contentType = contentType != null ? contentType : "";
    }

    public String getName() {
        return name;
    }

    public String getPath() {
        return path;
    }

    public boolean isDirectory() {
        return directory;
    }

    public boolean isShareRoot() {
        return shareRoot;
    }

    public long getSizeBytes() {
        return sizeBytes;
    }

    public long getModifiedEpochMs() {
        return modifiedEpochMs;
    }

    public String getEtag() {
        return etag;
    }

    public String getContentType() {
        return contentType;
    }

    @Override
    public String toString() {
        return "NasRemoteEntry{name='" + name + "', path='" + path
                + "', dir=" + directory + ", size=" + sizeBytes + "}";
    }
}
