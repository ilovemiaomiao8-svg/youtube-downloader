package com.ytdl.bt.search;

import com.ytdl.bt.BtConfig;
import com.ytdl.bt.BtEngine;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.Locale;

/**
 * Immutable search result returned by a {@link TorrentSearchProvider}.
 */
public final class TorrentSearchResult {

    private final String title;
    private final String infoHash;
    private final String magnetUri;
    private final long sizeBytes;
    private final int seeders;
    private final int leechers;
    private final String category;
    private final String publishedDate;
    private final String source;

    public TorrentSearchResult(String title,
                               String infoHash,
                               String magnetUri,
                               long sizeBytes,
                               int seeders,
                               int leechers,
                               String category,
                               String publishedDate,
                               String source) {
        this.title = title != null ? title.trim() : "";
        this.infoHash = infoHash != null ? infoHash.trim().toLowerCase(Locale.ROOT) : "";
        if (magnetUri != null && !magnetUri.trim().isEmpty()) {
            this.magnetUri = magnetUri.trim();
        } else if (!this.infoHash.isEmpty()) {
            this.magnetUri = buildMagnetUri(this.infoHash, this.title);
        } else {
            this.magnetUri = "";
        }
        this.sizeBytes = Math.max(0L, sizeBytes);
        this.seeders = Math.max(0, seeders);
        this.leechers = Math.max(0, leechers);
        this.category = (category != null && !category.trim().isEmpty()) ? category.trim() : "其他";
        this.publishedDate = publishedDate != null ? publishedDate.trim() : "";
        this.source = source != null ? source.trim() : "";
    }

    public static String buildMagnetUri(String infoHash, String title) {
        String base = "magnet:?xt=urn:btih:" + infoHash.toLowerCase(Locale.ROOT);
        if (title != null && !title.trim().isEmpty()) {
            base += "&dn=" + URLEncoder.encode(title.trim(), StandardCharsets.UTF_8);
        }
        return BtEngine.appendTrackersToMagnet(base, BtConfig.DEFAULT_PUBLIC_TRACKERS);
    }

    /**
     * Parses human-readable size strings like {@code "1.4 GiB"}, {@code "520 MB"}, {@code "850 KB"}.
     */
    public static long parseHumanSize(String raw) {
        if (raw == null || raw.trim().isEmpty()) {
            return 0L;
        }
        String s = raw.trim().toUpperCase(Locale.ROOT).replace(",", "");
        double multiplier = 1.0;
        String numPart = s;
        if (s.endsWith("TIB") || s.endsWith("TB")) {
            multiplier = 1024.0 * 1024.0 * 1024.0 * 1024.0;
            numPart = s.replaceAll("(TIB|TB)$", "").trim();
        } else if (s.endsWith("GIB") || s.endsWith("GB")) {
            multiplier = 1024.0 * 1024.0 * 1024.0;
            numPart = s.replaceAll("(GIB|GB)$", "").trim();
        } else if (s.endsWith("MIB") || s.endsWith("MB")) {
            multiplier = 1024.0 * 1024.0;
            numPart = s.replaceAll("(MIB|MB)$", "").trim();
        } else if (s.endsWith("KIB") || s.endsWith("KB")) {
            multiplier = 1024.0;
            numPart = s.replaceAll("(KIB|KB)$", "").trim();
        } else if (s.endsWith("BYTES") || s.endsWith("B")) {
            numPart = s.replaceAll("(BYTES|B)$", "").trim();
        }
        try {
            return Math.max(0L, Math.round(Double.parseDouble(numPart) * multiplier));
        } catch (NumberFormatException e) {
            return 0L;
        }
    }

    public String getTitle() {
        return title;
    }

    public String getInfoHash() {
        return infoHash;
    }

    public String getMagnetUri() {
        return magnetUri;
    }

    public long getSizeBytes() {
        return sizeBytes;
    }

    public int getSeeders() {
        return seeders;
    }

    public int getLeechers() {
        return leechers;
    }

    public String getCategory() {
        return category;
    }

    public String getPublishedDate() {
        return publishedDate;
    }

    public String getSource() {
        return source;
    }
}
