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

/**
 * Public torrent search provider querying the YTS Movies JSON API ({@code https://yts.mx/api/v2/list_movies.json}).
 */
public final class YtsSearchProvider implements TorrentSearchProvider {

    @Override
    public String getName() {
        return "YTS";
    }

    @Override
    public List<TorrentSearchResult> search(String query, String category, int limit, HttpHelper http)
            throws IOException {
        if (category != null && !"ALL".equalsIgnoreCase(category) && !"VIDEO".equalsIgnoreCase(category)) {
            return Collections.emptyList();
        }
        String encoded = URLEncoder.encode(query.trim(), StandardCharsets.UTF_8);
        String url = "https://yts.mx/api/v2/list_movies.json?query_term=" + encoded + "&sort_by=seeds&limit=20";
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
        JsonElement dataEl = root.getAsJsonObject().get("data");
        if (dataEl == null || !dataEl.isJsonObject()) {
            return results;
        }
        JsonElement moviesEl = dataEl.getAsJsonObject().get("movies");
        if (moviesEl == null || !moviesEl.isJsonArray()) {
            return results;
        }
        JsonArray movies = moviesEl.getAsJsonArray();
        for (JsonElement mEl : movies) {
            if (!mEl.isJsonObject()) {
                continue;
            }
            JsonObject movie = mEl.getAsJsonObject();
            String titleLong = getStr(movie, "title_long");
            if (titleLong.isEmpty()) {
                titleLong = getStr(movie, "title");
            }
            JsonElement torrentsEl = movie.get("torrents");
            if (torrentsEl == null || !torrentsEl.isJsonArray()) {
                continue;
            }
            for (JsonElement tEl : torrentsEl.getAsJsonArray()) {
                if (!tEl.isJsonObject()) {
                    continue;
                }
                JsonObject t = tEl.getAsJsonObject();
                String hash = getStr(t, "hash");
                if (hash.isEmpty()) {
                    continue;
                }
                String quality = getStr(t, "quality");
                String type = getStr(t, "type");
                String fullTitle = titleLong + (quality.isEmpty() ? "" : (" [" + quality + (type.isEmpty() ? "" : " " + type) + "]"));
                long size = getLong(t, "size_bytes");
                int seeds = (int) getLong(t, "seeds");
                int peers = (int) getLong(t, "peers");
                String date = getStr(t, "date_uploaded");
                if (date.length() >= 10) {
                    date = date.substring(0, 10);
                }
                results.add(new TorrentSearchResult(fullTitle, hash, null, size, seeds, peers, "电影", date, "YTS"));
                if (limit > 0 && results.size() >= limit) {
                    return results;
                }
            }
        }
        return results;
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
            return 0L;
        }
    }
}
