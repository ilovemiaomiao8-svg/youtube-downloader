package com.ytdl.media;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Unified playlist / multi-part collection model covering Bilibili multi-P videos,
 * Bilibili bangumi seasons, and YouTube playlists.
 */
public final class PlaylistInfo {

    public static final class Entry {
        private final int index;
        private final String id;
        private final String title;
        private final String url;
        private final long durationSeconds;

        public Entry(int index, String id, String title, String url, long durationSeconds) {
            this.index = index;
            this.id = id != null ? id : "";
            this.title = title != null ? title : "";
            this.url = url != null ? url : "";
            this.durationSeconds = Math.max(0L, durationSeconds);
        }

        public int getIndex() {
            return index;
        }

        public String getId() {
            return id;
        }

        public String getTitle() {
            return title;
        }

        public String getUrl() {
            return url;
        }

        public long getDurationSeconds() {
            return durationSeconds;
        }
    }

    private final String platform;
    private final String playlistId;
    private final String title;
    private final String author;
    private final List<Entry> entries;

    public PlaylistInfo(String platform, String playlistId, String title, String author, List<Entry> entries) {
        this.platform = platform != null ? platform : "";
        this.playlistId = playlistId != null ? playlistId : "";
        this.title = title != null ? title : "";
        this.author = author != null ? author : "";
        this.entries = entries != null
                ? Collections.unmodifiableList(new ArrayList<>(entries))
                : Collections.emptyList();
    }

    public String getPlatform() {
        return platform;
    }

    public String getPlaylistId() {
        return playlistId;
    }

    public String getTitle() {
        return title;
    }

    public String getAuthor() {
        return author;
    }

    public List<Entry> getEntries() {
        return entries;
    }

    public boolean isMultiItem() {
        return entries.size() > 1;
    }
}
