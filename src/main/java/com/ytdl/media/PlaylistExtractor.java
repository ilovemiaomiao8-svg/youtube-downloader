package com.ytdl.media;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.ytdl.bilibili.BilibiliUrlParser;
import com.ytdl.net.HttpHelper;

import java.io.IOException;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Extracts multi-item playlists and collections from Bilibili (multi-P UGC videos & bangumi seasons)
 * and YouTube ({@code list=...} playlist pages).
 */
public final class PlaylistExtractor {

    private static final String BILI_VIEW_API = "https://api.bilibili.com/x/web-interface/view";
    private static final String BILI_PGC_SEASON_API = "https://api.bilibili.com/pgc/view/web/season";
    private static final Pattern YT_INITIAL_DATA_PATTERN = Pattern.compile(
            "(?:var\\s+ytInitialData|window\\[\"ytInitialData\"\\])\\s*=\\s*(\\{.*?\\})\\s*;\\s*</script>",
            Pattern.DOTALL);

    private final HttpHelper http;
    private final String bilibiliCookie;
    private final String youtubeCookie;

    public PlaylistExtractor(HttpHelper http, String bilibiliCookie, String youtubeCookie) {
        this.http = http;
        this.bilibiliCookie = bilibiliCookie;
        this.youtubeCookie = youtubeCookie;
    }

    /**
     * Extracts a YouTube {@code list=} playlist ID from a URL if present, or returns {@code null}.
     */
    public static String extractYouTubePlaylistId(String rawUrl) {
        if (rawUrl == null || rawUrl.trim().isEmpty()) {
            return null;
        }
        try {
            URI uri = URI.create(rawUrl.trim());
            String host = uri.getHost();
            if (host == null) {
                return null;
            }
            String lowerHost = host.toLowerCase();
            if (!lowerHost.contains("youtube.com") && !lowerHost.contains("youtu.be")) {
                return null;
            }
            String query = uri.getRawQuery();
            if (query == null || query.isEmpty()) {
                return null;
            }
            for (String pair : query.split("&")) {
                int eq = pair.indexOf('=');
                if (eq > 0 && "list".equals(pair.substring(0, eq))) {
                    String listId = URLDecoder.decode(pair.substring(eq + 1), StandardCharsets.UTF_8.name()).trim();
                    if (listId.length() >= 8 && !listId.startsWith("RD")) {
                        return listId;
                    }
                }
            }
        } catch (Exception ignored) {
        }
        return null;
    }

    /**
     * Attempts to fetch a multi-item playlist from a Bilibili URL (multi-P UGC or bangumi season).
     * Returns {@code null} if the video is a single part.
     */
    public PlaylistInfo fetchBilibiliPlaylist(String url) throws IOException {
        BilibiliUrlParser.ParsedTarget target = BilibiliUrlParser.parse(url);
        if (target.getType() == BilibiliUrlParser.TargetType.SHORT_URL) {
            String resolved = http.resolveFinalUrl(target.getSourceUrl(), null);
            target = BilibiliUrlParser.parse(resolved);
        }

        if (target.getType() == BilibiliUrlParser.TargetType.EP || target.getType() == BilibiliUrlParser.TargetType.SS) {
            String apiUrl = target.getType() == BilibiliUrlParser.TargetType.EP
                    ? (BILI_PGC_SEASON_API + "?ep_id=" + target.getId())
                    : (BILI_PGC_SEASON_API + "?season_id=" + target.getId());
            JsonObject root = fetchBiliJson(apiUrl, "https://www.bilibili.com/");
            return parseBilibiliBangumiPlaylist(root);
        }

        if (target.getType() == BilibiliUrlParser.TargetType.BV || target.getType() == BilibiliUrlParser.TargetType.AV) {
            String apiUrl = target.getType() == BilibiliUrlParser.TargetType.BV
                    ? (BILI_VIEW_API + "?bvid=" + target.getId())
                    : (BILI_VIEW_API + "?aid=" + target.getId());
            JsonObject root = fetchBiliJson(apiUrl, "https://www.bilibili.com/");
            return parseBilibiliUgcPlaylist(root);
        }
        return null;
    }

    /**
     * Parses Bilibili {@code /x/web-interface/view} JSON into a multi-part {@link PlaylistInfo},
     * or returns {@code null} if there is only a single part.
     */
    public static PlaylistInfo parseBilibiliUgcPlaylist(JsonObject root) {
        if (root == null || getInt(root, "code", -1) != 0) {
            return null;
        }
        JsonObject data = getObject(root, "data");
        if (data == null) {
            return null;
        }
        String bvid = getString(data, "bvid");
        long aid = getLong(data, "aid", 0L);
        String videoKey = !bvid.isEmpty() ? bvid : (aid > 0 ? ("av" + aid) : "");
        String title = getString(data, "title");
        JsonObject owner = getObject(data, "owner");
        String author = owner != null ? getString(owner, "name") : "";

        JsonArray pages = data.has("pages") && data.get("pages").isJsonArray()
                ? data.getAsJsonArray("pages") : null;
        if (pages != null && pages.size() > 1 && !videoKey.isEmpty()) {
            List<PlaylistInfo.Entry> entries = new ArrayList<>();
            for (int i = 0; i < pages.size(); i++) {
                JsonObject p = pages.get(i).getAsJsonObject();
                int pageNum = getInt(p, "page", i + 1);
                String partTitle = getString(p, "part");
                if (partTitle.isEmpty()) {
                    partTitle = "P" + pageNum;
                }
                long dur = getLong(p, "duration", 0L);
                String epUrl = "https://www.bilibili.com/video/" + videoKey + "?p=" + pageNum;
                entries.add(new PlaylistInfo.Entry(pageNum, videoKey + "_p" + pageNum, partTitle, epUrl, dur));
            }
            return new PlaylistInfo("Bilibili", videoKey, title, author, entries);
        }

        // Also support UGC Season collections (合集 ugc_season.sections[].episodes[])
        JsonObject ugcSeason = getObject(data, "ugc_season");
        if (ugcSeason != null && ugcSeason.has("sections") && ugcSeason.get("sections").isJsonArray()) {
            String seasonTitle = getString(ugcSeason, "title");
            List<PlaylistInfo.Entry> entries = new ArrayList<>();
            int idx = 1;
            for (JsonElement secEl : ugcSeason.getAsJsonArray("sections")) {
                if (!secEl.isJsonObject()) {
                    continue;
                }
                JsonObject sec = secEl.getAsJsonObject();
                if (!sec.has("episodes") || !sec.get("episodes").isJsonArray()) {
                    continue;
                }
                for (JsonElement epEl : sec.getAsJsonArray("episodes")) {
                    if (!epEl.isJsonObject()) {
                        continue;
                    }
                    JsonObject ep = epEl.getAsJsonObject();
                    String epBvid = getString(ep, "bvid");
                    String epTitle = getString(ep, "title");
                    JsonObject arc = getObject(ep, "arc");
                    long dur = arc != null ? getLong(arc, "duration", 0L) : 0L;
                    if (!epBvid.isEmpty()) {
                        entries.add(new PlaylistInfo.Entry(
                                idx++, epBvid, epTitle.isEmpty() ? epBvid : epTitle,
                                "https://www.bilibili.com/video/" + epBvid, dur));
                    }
                }
            }
            if (entries.size() > 1) {
                return new PlaylistInfo("Bilibili", videoKey,
                        seasonTitle.isEmpty() ? title : seasonTitle, author, entries);
            }
        }
        return null;
    }

    /**
     * Parses Bilibili {@code /pgc/view/web/season} JSON into a bangumi {@link PlaylistInfo}.
     */
    public static PlaylistInfo parseBilibiliBangumiPlaylist(JsonObject root) {
        if (root == null || getInt(root, "code", -1) != 0) {
            return null;
        }
        JsonObject result = getObject(root, "result");
        if (result == null || !result.has("episodes") || !result.get("episodes").isJsonArray()) {
            return null;
        }
        JsonArray episodes = result.getAsJsonArray("episodes");
        if (episodes.size() <= 1) {
            return null;
        }
        String title = getString(result, "season_title");
        if (title.isEmpty()) {
            title = getString(result, "title");
        }
        String seasonId = "ss" + getLong(result, "season_id", 0L);

        List<PlaylistInfo.Entry> entries = new ArrayList<>();
        for (int i = 0; i < episodes.size(); i++) {
            JsonObject ep = episodes.get(i).getAsJsonObject();
            long epId = getLong(ep, "id", 0L);
            if (epId <= 0) {
                continue;
            }
            String numTitle = getString(ep, "title");
            String longTitle = getString(ep, "long_title");
            String display = (!numTitle.isEmpty() && !longTitle.isEmpty())
                    ? (numTitle + " " + longTitle)
                    : (!longTitle.isEmpty() ? longTitle : ("EP" + (i + 1)));
            long durMs = getLong(ep, "duration", 0L);
            long durSec = durMs > 10000L ? (durMs / 1000L) : durMs;
            entries.add(new PlaylistInfo.Entry(
                    i + 1, "ep" + epId, display,
                    "https://www.bilibili.com/bangumi/play/ep" + epId, durSec));
        }
        return entries.size() > 1 ? new PlaylistInfo("Bilibili", seasonId, title, "Bilibili", entries) : null;
    }

    /**
     * Fetches a YouTube playlist by URL ({@code list=PL...}).
     */
    public PlaylistInfo fetchYouTubePlaylist(String url) throws IOException {
        String listId = extractYouTubePlaylistId(url);
        if (listId == null) {
            return null;
        }
        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("Accept-Language", "en-US,en;q=0.9");
        if (youtubeCookie != null && !youtubeCookie.isEmpty()) {
            headers.put("Cookie", youtubeCookie);
        }
        HttpHelper.HttpResponse resp = http.get("https://www.youtube.com/playlist?list=" + listId, headers);
        if (resp.getStatusCode() < 200 || resp.getStatusCode() >= 300) {
            throw new IOException("Failed to fetch YouTube playlist page (HTTP " + resp.getStatusCode() + ")");
        }
        return parseYouTubePlaylistHtml(resp.getBody(), listId);
    }

    /**
     * Parses {@code ytInitialData} JSON embedded in a YouTube playlist HTML page.
     */
    public static PlaylistInfo parseYouTubePlaylistHtml(String html, String listId) {
        if (html == null || html.isEmpty()) {
            return null;
        }
        Matcher m = YT_INITIAL_DATA_PATTERN.matcher(html);
        if (!m.find()) {
            return null;
        }
        JsonObject root;
        try {
            root = JsonParser.parseString(m.group(1)).getAsJsonObject();
        } catch (Exception e) {
            return null;
        }
        return parseYouTubeInitialData(root, listId);
    }

    public static PlaylistInfo parseYouTubeInitialData(JsonObject root, String listId) {
        if (root == null) {
            return null;
        }
        String playlistTitle = "YouTube Playlist";
        JsonObject metadata = getObject(root, "metadata");
        if (metadata != null) {
            JsonObject pmd = getObject(metadata, "playlistMetadataRenderer");
            if (pmd != null && !getString(pmd, "title").isEmpty()) {
                playlistTitle = getString(pmd, "title");
            }
        }

        List<PlaylistInfo.Entry> entries = new ArrayList<>();
        Set<String> seenVideoIds = new LinkedHashSet<>();
        collectYouTubePlaylistVideos(root, entries, seenVideoIds);
        if (entries.size() <= 1) {
            return null;
        }
        return new PlaylistInfo("YouTube", listId != null ? listId : "", playlistTitle, "YouTube", entries);
    }

    private static void collectYouTubePlaylistVideos(JsonElement node,
                                                     List<PlaylistInfo.Entry> out,
                                                     Set<String> seen) {
        if (node == null || node.isJsonNull()) {
            return;
        }
        if (node.isJsonObject()) {
            JsonObject obj = node.getAsJsonObject();
            if (obj.has("playlistVideoRenderer") && obj.get("playlistVideoRenderer").isJsonObject()) {
                JsonObject r = obj.getAsJsonObject("playlistVideoRenderer");
                String videoId = getString(r, "videoId");
                if (!videoId.isEmpty() && seen.add(videoId)) {
                    String title = extractRunsText(getObject(r, "title"));
                    if (title.isEmpty()) {
                        title = videoId;
                    }
                    long dur = getLong(r, "lengthSeconds", 0L);
                    out.add(new PlaylistInfo.Entry(
                            out.size() + 1, videoId, title,
                            "https://www.youtube.com/watch?v=" + videoId, dur));
                }
                return;
            }
            for (Map.Entry<String, JsonElement> entry : obj.entrySet()) {
                collectYouTubePlaylistVideos(entry.getValue(), out, seen);
            }
        } else if (node.isJsonArray()) {
            for (JsonElement child : node.getAsJsonArray()) {
                collectYouTubePlaylistVideos(child, out, seen);
            }
        }
    }

    private static String extractRunsText(JsonObject obj) {
        if (obj == null) {
            return "";
        }
        String simple = getString(obj, "simpleText");
        if (!simple.isEmpty()) {
            return simple;
        }
        if (obj.has("runs") && obj.get("runs").isJsonArray()) {
            StringBuilder sb = new StringBuilder();
            for (JsonElement el : obj.getAsJsonArray("runs")) {
                if (el.isJsonObject()) {
                    sb.append(getString(el.getAsJsonObject(), "text"));
                }
            }
            return sb.toString().trim();
        }
        return "";
    }

    private JsonObject fetchBiliJson(String url, String referer) throws IOException {
        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("Referer", referer);
        headers.put("Origin", "https://www.bilibili.com");
        if (bilibiliCookie != null && !bilibiliCookie.isEmpty()) {
            headers.put("Cookie", bilibiliCookie);
        }
        HttpHelper.HttpResponse resp = http.get(url, headers);
        if (resp.getStatusCode() < 200 || resp.getStatusCode() >= 300) {
            throw new IOException("Bilibili playlist request failed (HTTP " + resp.getStatusCode() + ")");
        }
        return JsonParser.parseString(resp.getBody()).getAsJsonObject();
    }

    private static JsonObject getObject(JsonObject obj, String key) {
        if (obj == null || !obj.has(key) || !obj.get(key).isJsonObject()) {
            return null;
        }
        return obj.getAsJsonObject(key);
    }

    private static String getString(JsonObject obj, String key) {
        if (obj == null || !obj.has(key) || obj.get(key).isJsonNull()) {
            return "";
        }
        try {
            return obj.get(key).getAsString().trim();
        } catch (Exception e) {
            return "";
        }
    }

    private static int getInt(JsonObject obj, String key, int def) {
        if (obj == null || !obj.has(key) || obj.get(key).isJsonNull()) {
            return def;
        }
        try {
            return obj.get(key).getAsInt();
        } catch (Exception e) {
            return def;
        }
    }

    private static long getLong(JsonObject obj, String key, long def) {
        if (obj == null || !obj.has(key) || obj.get(key).isJsonNull()) {
            return def;
        }
        try {
            return obj.get(key).getAsLong();
        } catch (Exception e) {
            return def;
        }
    }
}
