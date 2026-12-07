package com.ytdl.youtube;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.ytdl.net.HttpHelper;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Fetches YouTube video metadata and playable stream URLs using the InnerTube Player API
 * with automatic visitorData provisioning/rotation, tail-range 403 verification, and multi-client fallback.
 */
public final class InnerTubeClient {

    private static final String PLAYER_ENDPOINT = "https://www.youtube.com/youtubei/v1/player?prettyPrint=false";
    private static final String VISITOR_ID_ENDPOINT = "https://www.youtube.com/youtubei/v1/visitor_id?prettyPrint=false";
    private static final int MAX_VISITOR_DATA_ATTEMPTS = 5;
    private static final Pattern WATCH_VISITOR_DATA_PATTERN = Pattern.compile("\"visitorData\"\\s*:\\s*\"([^\"]+)\"");

    private final HttpHelper http;
    private final String cookieHeader;
    private final boolean verbose;
    private final Map<ClientProfile, String> visitorDataCache = new EnumMap<ClientProfile, String>(ClientProfile.class);

    public InnerTubeClient(HttpHelper http, String cookieHeader, boolean verbose) {
        this.http = http;
        this.cookieHeader = cookieHeader;
        this.verbose = verbose;
    }

    /**
     * Fetches VideoInfo for the given 11-character YouTube video ID.
     * Automatically rotates visitorData when YouTube returns a bot-bucketed token,
     * and probes tail byte ranges to skip clients affected by mid-file HTTP 403 (PO token cutoff).
     */
    public VideoInfo fetchVideoInfo(String videoId) throws IOException {
        List<String> failureNotes = new ArrayList<String>();
        VideoInfo unverifiedFallback = null;

        for (ClientProfile profile : ClientProfile.values()) {
            try {
                VideoInfo info = tryProfileWithRetries(videoId, profile, failureNotes);
                if (info == null) {
                    continue;
                }
                if (verifyTailRangeAccessible(info, profile, failureNotes)) {
                    return info;
                }
                if (unverifiedFallback == null) {
                    unverifiedFallback = info;
                }
            } catch (IOException e) {
                String msg = profile.getClientName() + ": " + e.getMessage();
                failureNotes.add(msg);
                if (verbose) {
                    System.err.println("[DEBUG] " + msg);
                }
            }
        }

        if (unverifiedFallback != null) {
            if (verbose) {
                System.err.println("[DEBUG] Tail probe failed on all clients; falling back to " + unverifiedFallback.getClientUsed());
            }
            return unverifiedFallback;
        }

        StringBuilder sb = new StringBuilder("Failed to fetch video stream metadata (videoId=").append(videoId).append(").");
        if (!failureNotes.isEmpty()) {
            sb.append("\nClient attempts:");
            for (String note : failureNotes) {
                sb.append("\n  - ").append(note);
            }
        }
        sb.append("\nTroubleshooting: check your network/proxy (--proxy http://127.0.0.1:PORT), switch proxy nodes, or pass --cookies cookies.txt.");
        throw new IOException(sb.toString());
    }

    private VideoInfo tryProfileWithRetries(String videoId, ClientProfile profile, List<String> failureNotes)
            throws IOException {
        int maxAttempts = profile.isRequiresVisitorData() ? MAX_VISITOR_DATA_ATTEMPTS : 1;

        for (int attempt = 1; attempt <= maxAttempts; attempt++) {
            boolean forceRefresh = (attempt > 1);
            boolean useWatchPageFallback = (attempt == maxAttempts && profile.isRequiresVisitorData());

            String visitorData = null;
            if (profile.isRequiresVisitorData()) {
                if (useWatchPageFallback) {
                    visitorData = fetchVisitorDataFromWatchPage(videoId);
                } else {
                    visitorData = getOrFetchVisitorData(profile, forceRefresh);
                }
            }

            ProfileAttemptResult result = executePlayerRequest(videoId, profile, visitorData);
            if (result.videoInfo != null) {
                // Keep the verified working visitorData cached for subsequent requests
                if (visitorData != null && !visitorData.isEmpty()) {
                    visitorDataCache.put(profile, visitorData);
                }
                return result.videoInfo;
            }

            if (verbose) {
                System.err.println("[DEBUG] " + profile.getClientName()
                        + " (attempt " + attempt + "/" + maxAttempts + "): " + result.errorNote);
            }

            // If rejected with bot/login check on a visitorData client, evict token and retry with a fresh one
            if (result.retryableVisitorData && attempt < maxAttempts) {
                visitorDataCache.remove(profile);
                continue;
            }

            failureNotes.add(profile.getClientName() + ": " + result.errorNote);
            return null;
        }
        return null;
    }

    private ProfileAttemptResult executePlayerRequest(String videoId, ClientProfile profile, String visitorData)
            throws IOException {
        Map<String, String> headers = buildBaseHeaders(profile, visitorData);
        String body = profile.buildPlayerRequestBody(videoId, visitorData);
        HttpHelper.HttpResponse response = http.postJson(PLAYER_ENDPOINT, body, headers);
        if (response.getStatusCode() != 200) {
            return ProfileAttemptResult.fail("HTTP " + response.getStatusCode(), false);
        }

        JsonObject root;
        try {
            JsonElement parsed = JsonParser.parseString(response.getBody());
            if (!parsed.isJsonObject()) {
                return ProfileAttemptResult.fail("Response is not a valid JSON object", false);
            }
            root = parsed.getAsJsonObject();
        } catch (Exception e) {
            return ProfileAttemptResult.fail("JSON parse failed (" + e.getMessage() + ")", false);
        }

        JsonObject playability = getObject(root, "playabilityStatus");
        String status = getString(playability, "status");
        String reason = getString(playability, "reason");

        if (!"OK".equalsIgnoreCase(status)) {
            String note = "status=" + (status != null ? status : "UNKNOWN")
                    + (reason != null && !reason.isEmpty() ? " (" + reason + ")" : "");
            boolean retryable = profile.isRequiresVisitorData()
                    && ("UNPLAYABLE".equalsIgnoreCase(status) || "LOGIN_REQUIRED".equalsIgnoreCase(status));
            return ProfileAttemptResult.fail(note, retryable);
        }

        JsonObject details = getObject(root, "videoDetails");
        String title = getString(details, "title");
        String author = getString(details, "author");
        String channelId = getString(details, "channelId");
        long lengthSeconds = parseLong(getString(details, "lengthSeconds"), -1L);
        long viewCount = parseLong(getString(details, "viewCount"), -1L);
        boolean isLive = getBoolean(details, "isLiveContent", false)
                && getBoolean(details, "isLive", false);

        JsonObject streamingData = getObject(root, "streamingData");
        List<StreamFormat> formats = new ArrayList<StreamFormat>();
        if (streamingData != null) {
            parseFormatArray(getArray(streamingData, "formats"), true, profile.getUserAgent(), formats);
            parseFormatArray(getArray(streamingData, "adaptiveFormats"), false, profile.getUserAgent(), formats);
        }

        if (formats.isEmpty()) {
            String note = "No direct playable stream URLs returned"
                    + (isLive ? " (active live streams are not supported)" : "");
            return ProfileAttemptResult.fail(note, false);
        }

        List<StreamFormat> deduped = deduplicateAndSort(formats);
        if (verbose) {
            System.err.println("[DEBUG] Client " + profile.getClientName()
                    + " extracted " + deduped.size() + " streams; verifying full range accessibility...");
        }

        VideoInfo info = new VideoInfo(
                videoId,
                title,
                author,
                channelId,
                lengthSeconds,
                viewCount,
                isLive,
                profile.getClientName(),
                deduped
        );
        return ProfileAttemptResult.ok(info);
    }

    /**
     * Probes the last 1 KB of a representative adaptive stream to catch YouTube's mid-file GVS 403
     * (PO-token cutoff) upfront before starting a large download.
     */
    private boolean verifyTailRangeAccessible(VideoInfo info, ClientProfile profile, List<String> failureNotes) {
        StreamFormat probeTarget = pickProbeStream(info);
        if (probeTarget == null || probeTarget.getContentLength() <= 65536L) {
            return true;
        }

        long len = probeTarget.getContentLength();
        long start = Math.max(0L, len - 1024L);
        long end = len - 1L;
        String baseUrl = probeTarget.getUrl();
        String sep = baseUrl.contains("?") ? "&" : "?";
        String probeUrl = baseUrl + sep + "range=" + start + "-" + end;

        Map<String, String> headers = new LinkedHashMap<String, String>();
        headers.put("User-Agent", probeTarget.getClientUserAgent());
        headers.put("Accept", "*/*");

        HttpURLConnection conn = null;
        try {
            conn = http.openGet(probeUrl, headers);
            int code = conn.getResponseCode();
            if (code == 200 || code == 206) {
                if (verbose) {
                    System.err.println("[DEBUG] Client " + profile.getClientName()
                            + " tail range check passed (itag=" + probeTarget.getItag() + ", HTTP " + code + ")");
                }
                return true;
            }
            String note = profile.getClientName() + ": tail range check rejected (HTTP " + code
                    + ", itag=" + probeTarget.getItag() + "); trying next client";
            failureNotes.add(note);
            if (verbose) {
                System.err.println("[DEBUG] " + note);
            }
            return false;
        } catch (IOException e) {
            String note = profile.getClientName() + ": tail range probe failed (" + e.getMessage() + ")";
            failureNotes.add(note);
            if (verbose) {
                System.err.println("[DEBUG] " + note);
            }
            return false;
        } finally {
            if (conn != null) {
                conn.disconnect();
            }
        }
    }

    private static StreamFormat pickProbeStream(VideoInfo info) {
        for (StreamFormat f : info.getVideoOnlyFormats()) {
            if (f.isPureJavaMuxVideo() && f.getContentLength() > 0) {
                return f;
            }
        }
        for (StreamFormat f : info.getFormats()) {
            if (f.getContentLength() > 0) {
                return f;
            }
        }
        return null;
    }

    private String getOrFetchVisitorData(ClientProfile profile, boolean forceRefresh) {
        if (!forceRefresh) {
            String cached = visitorDataCache.get(profile);
            if (cached != null && !cached.isEmpty()) {
                return cached;
            }
        }

        try {
            Map<String, String> headers = buildBaseHeaders(profile, null);
            HttpHelper.HttpResponse resp = http.postJson(
                    VISITOR_ID_ENDPOINT, profile.buildVisitorIdRequestBody(), headers);
            if (resp.getStatusCode() == 200) {
                JsonElement parsed = JsonParser.parseString(resp.getBody());
                if (parsed.isJsonObject()) {
                    JsonObject respCtx = getObject(parsed.getAsJsonObject(), "responseContext");
                    String vd = getString(respCtx, "visitorData");
                    if (vd != null && !vd.isEmpty()) {
                        if (verbose) {
                            System.err.println("[DEBUG] Obtained " + profile.getClientName()
                                    + " visitorData (length " + vd.length() + ")");
                        }
                        return vd;
                    }
                }
            }
        } catch (Exception e) {
            if (verbose) {
                System.err.println("[DEBUG] Failed to fetch " + profile.getClientName()
                        + " visitorData: " + e.getMessage());
            }
        }
        return null;
    }

    private String fetchVisitorDataFromWatchPage(String videoId) {
        HttpURLConnection conn = null;
        try {
            Map<String, String> headers = new LinkedHashMap<String, String>();
            headers.put("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/134.0.0.0 Safari/537.36");
            headers.put("Accept-Language", "en-US,en;q=0.9");
            if (cookieHeader != null && !cookieHeader.isEmpty()) {
                headers.put("Cookie", cookieHeader);
            }
            conn = http.openGet("https://www.youtube.com/watch?v=" + videoId, headers);
            if (conn.getResponseCode() != 200) {
                return null;
            }
            InputStream in = conn.getInputStream();
            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            byte[] buf = new byte[16384];
            int n;
            // Read up to 1.5 MB to locate ytcfg visitorData
            int maxBytes = 1536 * 1024;
            while ((n = in.read(buf)) != -1 && baos.size() < maxBytes) {
                baos.write(buf, 0, n);
            }
            in.close();
            String html = new String(baos.toByteArray(), StandardCharsets.UTF_8);
            Matcher m = WATCH_VISITOR_DATA_PATTERN.matcher(html);
            if (m.find()) {
                String vd = m.group(1);
                if (verbose) {
                    System.err.println("[DEBUG] Extracted visitorData from watch page (length " + vd.length() + ")");
                }
                return vd;
            }
        } catch (Exception e) {
            if (verbose) {
                System.err.println("[DEBUG] Failed to extract visitorData from watch page: " + e.getMessage());
            }
        } finally {
            if (conn != null) {
                conn.disconnect();
            }
        }
        return null;
    }

    private Map<String, String> buildBaseHeaders(ClientProfile profile, String visitorData) {
        Map<String, String> headers = new LinkedHashMap<String, String>();
        headers.put("User-Agent", profile.getUserAgent());
        headers.put("X-YouTube-Client-Name", profile.getClientId());
        headers.put("X-YouTube-Client-Version", profile.getClientVersion());
        if (visitorData != null && !visitorData.isEmpty()) {
            headers.put("X-Goog-Visitor-Id", visitorData);
        }
        if (cookieHeader != null && !cookieHeader.isEmpty()) {
            headers.put("Cookie", cookieHeader);
        }
        return headers;
    }

    private void parseFormatArray(JsonArray arr, boolean progressive, String userAgent, List<StreamFormat> out) {
        if (arr == null) {
            return;
        }
        for (JsonElement elem : arr) {
            if (!elem.isJsonObject()) {
                continue;
            }
            JsonObject obj = elem.getAsJsonObject();
            String url = getString(obj, "url");
            if (url == null || url.isEmpty()) {
                continue;
            }

            int itag = getInt(obj, "itag", -1);
            if (itag <= 0) {
                continue;
            }

            JsonObject audioTrack = getObject(obj, "audioTrack");
            String trackName = getString(audioTrack, "displayName");
            boolean isDefaultTrack = (audioTrack == null) || getBoolean(audioTrack, "audioIsDefault", true);

            StreamFormat format = StreamFormat.builder()
                    .itag(itag)
                    .url(url)
                    .mimeType(getString(obj, "mimeType"))
                    .width(getInt(obj, "width", 0))
                    .height(getInt(obj, "height", 0))
                    .fps(getInt(obj, "fps", 0))
                    .qualityLabel(getString(obj, "qualityLabel"))
                    .bitrate(getInt(obj, "bitrate", 0))
                    .averageBitrate(getInt(obj, "averageBitrate", 0))
                    .contentLength(parseLong(getString(obj, "contentLength"), -1L))
                    .audioChannels(getInt(obj, "audioChannels", 0))
                    .audioSampleRate(getString(obj, "audioSampleRate"))
                    .audioQuality(getString(obj, "audioQuality"))
                    .audioTrackName(trackName)
                    .audioTrackDefault(isDefaultTrack)
                    .progressive(progressive)
                    .clientUserAgent(userAgent)
                    .build();
            out.add(format);
        }
    }

    private List<StreamFormat> deduplicateAndSort(List<StreamFormat> raw) {
        Map<Integer, StreamFormat> byItag = new LinkedHashMap<Integer, StreamFormat>();
        for (StreamFormat f : raw) {
            StreamFormat existing = byItag.get(f.getItag());
            if (existing == null) {
                byItag.put(f.getItag(), f);
            } else if (!existing.isAudioTrackDefault() && f.isAudioTrackDefault()) {
                byItag.put(f.getItag(), f);
            } else if (existing.isAudioTrackDefault() == f.isAudioTrackDefault()
                    && f.getEffectiveBitrate() > existing.getEffectiveBitrate()) {
                byItag.put(f.getItag(), f);
            }
        }

        List<StreamFormat> list = new ArrayList<StreamFormat>(byItag.values());
        Collections.sort(list, new Comparator<StreamFormat>() {
            @Override
            public int compare(StreamFormat a, StreamFormat b) {
                int groupA = groupOrder(a);
                int groupB = groupOrder(b);
                if (groupA != groupB) {
                    return Integer.compare(groupA, groupB);
                }
                if (a.getHeight() != b.getHeight()) {
                    return Integer.compare(b.getHeight(), a.getHeight());
                }
                if (a.getFps() != b.getFps()) {
                    return Integer.compare(b.getFps(), a.getFps());
                }
                return Integer.compare(b.getEffectiveBitrate(), a.getEffectiveBitrate());
            }

            private int groupOrder(StreamFormat f) {
                if (f.isProgressive()) {
                    return 0;
                }
                if (f.isVideoOnly()) {
                    return 1;
                }
                return 2;
            }
        });
        return list;
    }

    private static final class ProfileAttemptResult {
        final VideoInfo videoInfo;
        final String errorNote;
        final boolean retryableVisitorData;

        private ProfileAttemptResult(VideoInfo videoInfo, String errorNote, boolean retryableVisitorData) {
            this.videoInfo = videoInfo;
            this.errorNote = errorNote;
            this.retryableVisitorData = retryableVisitorData;
        }

        static ProfileAttemptResult ok(VideoInfo info) {
            return new ProfileAttemptResult(info, null, false);
        }

        static ProfileAttemptResult fail(String note, boolean retryable) {
            return new ProfileAttemptResult(null, note, retryable);
        }
    }

    private static JsonObject getObject(JsonObject obj, String key) {
        if (obj == null || !obj.has(key) || !obj.get(key).isJsonObject()) {
            return null;
        }
        return obj.getAsJsonObject(key);
    }

    private static JsonArray getArray(JsonObject obj, String key) {
        if (obj == null || !obj.has(key) || !obj.get(key).isJsonArray()) {
            return null;
        }
        return obj.getAsJsonArray(key);
    }

    private static String getString(JsonObject obj, String key) {
        if (obj == null || !obj.has(key) || obj.get(key).isJsonNull()) {
            return null;
        }
        return obj.get(key).getAsString();
    }

    private static int getInt(JsonObject obj, String key, int defaultValue) {
        if (obj == null || !obj.has(key) || obj.get(key).isJsonNull()) {
            return defaultValue;
        }
        try {
            return obj.get(key).getAsInt();
        } catch (Exception e) {
            return defaultValue;
        }
    }

    private static boolean getBoolean(JsonObject obj, String key, boolean defaultValue) {
        if (obj == null || !obj.has(key) || obj.get(key).isJsonNull()) {
            return defaultValue;
        }
        try {
            return obj.get(key).getAsBoolean();
        } catch (Exception e) {
            return defaultValue;
        }
    }

    private static long parseLong(String s, long defaultValue) {
        if (s == null || s.trim().isEmpty()) {
            return defaultValue;
        }
        try {
            return Long.parseLong(s.trim());
        } catch (NumberFormatException e) {
            return defaultValue;
        }
    }
}
