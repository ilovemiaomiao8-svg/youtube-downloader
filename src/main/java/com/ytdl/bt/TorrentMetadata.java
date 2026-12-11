package com.ytdl.bt;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Pure Java metadata model for a parsed BitTorrent resource (.torrent or resolved magnet link).
 */
public final class TorrentMetadata {

    private final String name;
    private final String infoHashHex;
    private final long totalSize;
    private final int pieceLength;
    private final int numPieces;
    private final boolean privateTorrent;
    private final List<TorrentFileItem> files;
    private final byte[] rawTorrentBytes;
    private final String magnetUri;

    public TorrentMetadata(String name,
                           String infoHashHex,
                           long totalSize,
                           int pieceLength,
                           int numPieces,
                           boolean privateTorrent,
                           List<TorrentFileItem> files,
                           byte[] rawTorrentBytes,
                           String magnetUri) {
        this.name = (name != null && !name.trim().isEmpty()) ? name.trim() : infoHashHex;
        this.infoHashHex = infoHashHex != null ? infoHashHex : "";
        this.totalSize = Math.max(0L, totalSize);
        this.pieceLength = pieceLength;
        this.numPieces = numPieces;
        this.privateTorrent = privateTorrent;
        this.files = files != null
                ? Collections.unmodifiableList(new ArrayList<TorrentFileItem>(files))
                : Collections.<TorrentFileItem>emptyList();
        this.rawTorrentBytes = rawTorrentBytes != null ? rawTorrentBytes.clone() : null;
        this.magnetUri = magnetUri;
    }

    public String getName() {
        return name;
    }

    public String getInfoHashHex() {
        return infoHashHex;
    }

    public long getTotalSize() {
        return totalSize;
    }

    public int getPieceLength() {
        return pieceLength;
    }

    public int getNumPieces() {
        return numPieces;
    }

    public boolean isPrivateTorrent() {
        return privateTorrent;
    }

    public List<TorrentFileItem> getFiles() {
        return files;
    }

    public int getNonPadFileCount() {
        int count = 0;
        for (TorrentFileItem item : files) {
            if (!item.isPadFile()) {
                count++;
            }
        }
        return count;
    }

    public byte[] getRawTorrentBytes() {
        return rawTorrentBytes != null ? rawTorrentBytes.clone() : null;
    }

    public String getMagnetUri() {
        return magnetUri;
    }
}
