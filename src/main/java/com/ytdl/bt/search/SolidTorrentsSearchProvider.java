package com.ytdl.bt.search;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.ytdl.net.HttpHelper;

import java.io.IOException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * Public torrent search provider querying the SolidTorrents JSON search API.
 */
public final class SolidTorrentsSearchProvider implements TorrentSearchProvider {

    @Override
    public String getName() {
        return "SolidTorrents";
    }

    @Override
    public List<TorrentSearchResult> search(String query, String category, int limit, HttpHelper http)
            throws IOException {
        String encoded = URLEncoder.encode(query.trim(), StandardCharsets.UTF_8);
        String url = "https://solidtorrents.to/api/v1/search?q=" + encoded + "&sort=seeders";
        String cat = mapCategory(category);
        if (cat != null) {
            url += "&category=" + cat;
        }
        HttpHelper.HttpResponse resp = http.get(url, Collections.singletonMap("User-Agent", "Mozilla/5.0"));
        if (resp.getStatusCode() != 200) {
            throw new IOException("HTTP " + resp.getStatusCode());
        }
        return parseResponse(resp.getBody(), limit);
    }

    public static List<TorrentSearchResult> parseResponse(String jsonBody, int limit) {
        List<TorrentSearchResult> results = new ArrayList<TorrentSearchResult>();
        if (jsonBody == null || jsonBody.trim().isEmpty()) {
            return results;
        }
        JsonElement root = JsonParser.parseString(jsonBody);
        if (!root.isJsonObject()) {
            return results;
        }
        JsonElement resEl = root.getAsJsonObject().get("results");
        if (resEl == null || !resEl.isJsonArray()) {
            return results;
        }
        JsonArray arr = resEl.getAsJsonArray();
        for (JsonElement el : arr) {
            if (!el.isJsonObject()) {
                continue;
            }
            JsonObject obj = el.getAsJsonObject();
            String title = getStr(obj, "title");
            String hash = getStr(obj, "infohash");
            String magnet = getStr(obj, "magnet");
            if (title.isEmpty() || (hash.isEmpty() && magnet.isEmpty())) {
                continue;
            }
            long size = getLong(obj, "size");
            int seeders = 0;
            int leechers = 0;
            JsonElement swarmEl = obj.get("swarm");
            if (swarmEl != null && swarmEl.isJsonObject()) {
                JsonObject swarm = swarmEl.getAsJsonObject();
                seeders = (int) getLong(swarm, "seeders");
                leechers = (int) getLong(swarm, "leechers");
            }
            String cat = getStr(obj, "category");
            String imported = getStr(obj, "imported");
            String date = imported.length() >= 10 ? imported.substring(0, 10) : imported;

            results.add(new TorrentSearchResult(title, hash, magnet, size, seeders, leechers,
                    cat.isEmpty() ? "其他" : cat, date, "SolidTorrents"));
            if (limit > 0 && results.size() >= limit) {
                break;
            }
        }
        return results;
    }

    private static String mapCategory(String category) {
        if (category == null) {
            return null;
        }
        switch (category.toUpperCase(Locale.ROOT)) {
            case "VIDEO":
                return "Video";
            case "AUDIO":
                return "Audio";
            case "SOFTWARE":
                return "Software";
            default:
                return null;
        }
    }

    private static String getStr(JsonObject obj, String key) {
        JsonElement el = obj.get(key);
        return (el != null && !el.isJsonNull()) ? el.getAsString() : "";
    }

    private static long getLong(JsonObject obj, String key) {
        JsonElement el = obj.get(key);
        if (el == null || el.isJsonNull()) {
            return 0L;
        }
        try {
            return el.getAsLong();
        } catch (Exception e) {
            try {
                return Long.parseLong(el.getAsString().trim());
            } catch (Exception ignored) {
                return 0L;
            }
        }
    }
}
