package com.ytdl.bt.search;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.ytdl.net.HttpHelper;

import java.io.IOException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * Public torrent search provider querying the Apibay JSON API ({@code https://apibay.org/q.php}).
 */
public final class ApibaySearchProvider implements TorrentSearchProvider {

    private static final DateTimeFormatter DATE_FMT =
            DateTimeFormatter.ofPattern("yyyy-MM-dd").withZone(ZoneId.systemDefault());

    @Override
    public String getName() {
        return "Apibay";
    }

    @Override
    public List<TorrentSearchResult> search(String query, String category, int limit, HttpHelper http)
            throws IOException {
        String encoded = URLEncoder.encode(query.trim(), StandardCharsets.UTF_8);
        String url = "https://apibay.org/q.php?q=" + encoded;
        String catParam = mapCategory(category);
        if (catParam != null) {
            url += "&cat=" + catParam;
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
        if (!root.isJsonArray()) {
            return results;
        }
        JsonArray arr = root.getAsJsonArray();
        for (JsonElement el : arr) {
            if (!el.isJsonObject()) {
                continue;
            }
            JsonObject obj = el.getAsJsonObject();
            String id = getStr(obj, "id");
            String hash = getStr(obj, "info_hash");
            String name = unescapeBasicHtml(getStr(obj, "name"));
            if ("0".equals(id) || hash.isEmpty() || "0000000000000000000000000000000000000000".equals(hash)) {
                continue;
            }
            long size = parseLong(getStr(obj, "size"));
            int seeders = (int) parseLong(getStr(obj, "seeders"));
            int leechers = (int) parseLong(getStr(obj, "leechers"));
            String cat = describeCategory(getStr(obj, "category"));
            String date = formatEpoch(parseLong(getStr(obj, "added")));
            results.add(new TorrentSearchResult(name, hash, null, size, seeders, leechers, cat, date, "Apibay"));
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
                return "200";
            case "AUDIO":
                return "100";
            case "SOFTWARE":
                return "300";
            default:
                return null;
        }
    }

    private static String describeCategory(String code) {
        if (code == null || code.isEmpty()) {
            return "其他";
        }
        if (code.startsWith("2")) {
            return "视频";
        }
        if (code.startsWith("1")) {
            return "音频";
        }
        if (code.startsWith("3")) {
            return "软件";
        }
        if (code.startsWith("4")) {
            return "游戏";
        }
        return "其他";
    }

    private static String formatEpoch(long seconds) {
        if (seconds <= 0) {
            return "";
        }
        try {
            return DATE_FMT.format(Instant.ofEpochSecond(seconds));
        } catch (Exception e) {
            return "";
        }
    }

    private static String getStr(JsonObject obj, String key) {
        JsonElement el = obj.get(key);
        return (el != null && !el.isJsonNull()) ? el.getAsString() : "";
    }

    private static long parseLong(String s) {
        try {
            return Long.parseLong(s.trim());
        } catch (Exception e) {
            return 0L;
        }
    }

    private static String unescapeBasicHtml(String s) {
        if (s == null || s.isEmpty()) {
            return "";
        }
        return s.replace("&amp;", "&")
                .replace("&quot;", "\"")
                .replace("&#39;", "'")
                .replace("&lt;", "<")
                .replace("&gt;", ">");
    }
}
