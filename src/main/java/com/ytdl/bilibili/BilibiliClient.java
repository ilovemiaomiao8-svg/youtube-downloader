package com.ytdl.bilibili;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.ytdl.net.HttpHelper;
import com.ytdl.youtube.StreamFormat;
import com.ytdl.youtube.VideoInfo;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Fetches Bilibili video metadata and playable DASH/progressive streams using Bilibili's Web API
 * with automatic anonymous buvid3/buvid4 provisioning, WBI signing, multi-part (?p=N) support,
 * short-link (b23.tv) resolution, and official CDN prioritization.
 */
public final class BilibiliClient {

    public static final String DESKTOP_USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/134.0.0.0 Safari/537.36";

    private static final String BILIBILI_ORIGIN = "https://www.bilibili.com";
    private static final String SPI_ENDPOINT = "https://api.bilibili.com/x/frontend/finger/spi";
    private static final String NAV_ENDPOINT = "https://api.bilibili.com/x/web-interface/nav";
    private static final String VIEW_ENDPOINT = "https://api.bilibili.com/x/web-interface/view";
    private static final String WBI_PLAYURL_ENDPOINT = "https://api.bilibili.com/x/player/wbi/playurl";
    private static final String LEGACY_PLAYURL_ENDPOINT = "https://api.bilibili.com/x/player/playurl";
    private static final String PGC_SEASON_ENDPOINT = "https://api.bilibili.com/pgc/view/web/season";
    private static final String PGC_PLAYURL_ENDPOINT = "https://api.bilibili.com/pgc/player/web/playurl";

    private final HttpHelper http;
    private String userCookieHeader;
    private final boolean verbose;

    private String effectiveCookieHeader;
    private String cachedWbiMixinKey;
    private boolean navChecked;
    private boolean loggedIn;
    private boolean vip;
    private String loggedInUserName;
    private boolean sessionExpired;

    public BilibiliClient(HttpHelper http, String cookieHeader, boolean verbose) {
        this.http = http;
        this.userCookieHeader = (cookieHeader != null && !cookieHeader.trim().isEmpty())
                ? cookieHeader.trim()
                : null;
        this.verbose = verbose;
    }

    /**
     * Replaces the active Bilibili session cookie (e.g. immediately after QR code login)
     * and clears cached nav/WBI state so subsequent fetches use the authenticated account.
     */
    public void updateCookieHeader(String newCookieHeader) {
        this.userCookieHeader = (newCookieHeader != null && !newCookieHeader.trim().isEmpty())
                ? newCookieHeader.trim()
                : null;
        this.effectiveCookieHeader = null;
        this.cachedWbiMixinKey = null;
        this.navChecked = false;
        this.loggedIn = false;
        this.vip = false;
        this.loggedInUserName = null;
        this.sessionExpired = false;
    }

    public boolean isLoggedIn() {
        return loggedIn;
    }

    public boolean isSessionExpired() {
        return sessionExpired;
    }

    public String getLoggedInUserName() {
        return loggedInUserName;
    }

    /**
     * Fetches {@link VideoInfo} for any supported Bilibili URL, b23.tv short link, or bare BV/av ID.
     */
    public VideoInfo fetchVideoInfo(String urlOrId) throws IOException {
        BilibiliUrlParser.ParsedTarget target = BilibiliUrlParser.parse(urlOrId);
        if (target.getType() == BilibiliUrlParser.TargetType.SHORT_URL) {
            target = resolveShortLink(target);
        }

        ensureSessionCookies();

        if (target.getType() == BilibiliUrlParser.TargetType.EP
                || target.getType() == BilibiliUrlParser.TargetType.SS) {
            return fetchBangumiInfo(target);
        }
        return fetchUgcVideoInfo(target);
    }

    private BilibiliUrlParser.ParsedTarget resolveShortLink(BilibiliUrlParser.ParsedTarget shortTarget)
            throws IOException {
        Map<String, String> headers = new LinkedHashMap<String, String>();
        headers.put("User-Agent", DESKTOP_USER_AGENT);
        String resolvedUrl = http.resolveFinalUrl(shortTarget.getSourceUrl(), headers);
        if (verbose) {
            System.err.println("[DEBUG] Resolved Bilibili short URL: " + shortTarget.getSourceUrl() + " -> " + resolvedUrl);
        }
        BilibiliUrlParser.ParsedTarget parsed = BilibiliUrlParser.parse(resolvedUrl);
        if (parsed.getType() == BilibiliUrlParser.TargetType.SHORT_URL) {
            throw new IOException("Failed to resolve Bilibili short URL to a video page: " + shortTarget.getSourceUrl());
        }
        return parsed;
    }

    private VideoInfo fetchUgcVideoInfo(BilibiliUrlParser.ParsedTarget target) throws IOException {
        String viewUrl = (target.getType() == BilibiliUrlParser.TargetType.BV)
                ? (VIEW_ENDPOINT + "?bvid=" + target.getId())
                : (VIEW_ENDPOINT + "?aid=" + target.getId());

        JsonObject viewRoot = getJson(viewUrl, target.getCanonicalReferer());
        int code = getInt(viewRoot, "code", -1);
        if (code != 0) {
            String message = getString(viewRoot, "message");
            throw new IOException("Bilibili video lookup failed (code=" + code + "): "
                    + (message != null && !message.isEmpty() ? message : "Unknown error"));
        }

        JsonObject data = getObject(viewRoot, "data");
        if (data == null) {
            throw new IOException("Bilibili API returned empty video data for " + target.getDisplayId());
        }

        String bvid = getString(data, "bvid");
        long aid = getLong(data, "aid", -1L);
        long cid = getLong(data, "cid", -1L);
        String title = getString(data, "title");
        long duration = getLong(data, "duration", -1L);

        JsonObject owner = getObject(data, "owner");
        String author = getString(owner, "name");
        String mid = owner != null && owner.has("mid") && !owner.get("mid").isJsonNull()
                ? owner.get("mid").getAsString()
                : "";

        JsonObject stat = getObject(data, "stat");
        long viewCount = getLong(stat, "view", -1L);

        // Handle multi-part videos (?p=N)
        int requestedPage = target.getPage();
        JsonArray pages = getArray(data, "pages");
        if (pages != null && pages.size() > 0) {
            if (requestedPage > pages.size()) {
                throw new IllegalArgumentException("Requested part p=" + requestedPage
                        + " exceeds total parts (" + pages.size() + ") for " + (bvid != null ? bvid : target.getDisplayId()));
            }
            JsonObject pageObj = pages.get(requestedPage - 1).getAsJsonObject();
            long pageCid = getLong(pageObj, "cid", -1L);
            if (pageCid > 0) {
                cid = pageCid;
            }
            long pageDuration = getLong(pageObj, "duration", -1L);
            if (pageDuration > 0) {
                duration = pageDuration;
            }
            if (pages.size() > 1) {
                String partName = getString(pageObj, "part");
                if (partName != null && !partName.trim().isEmpty() && !partName.trim().equals(title)) {
                    title = title + " [P" + requestedPage + " " + partName.trim() + "]";
                } else {
                    title = title + " [P" + requestedPage + "]";
                }
            }
        }

        if (cid <= 0) {
            throw new IOException("Unable to determine Bilibili video CID for " + target.getDisplayId());
        }

        String videoId = (bvid != null && !bvid.isEmpty()) ? bvid : ("av" + aid);
        String referer = "https://www.bilibili.com/video/" + videoId + "/";

        JsonObject playData = fetchUgcPlayData(bvid, aid, cid, referer);
        List<StreamFormat> formats = parsePlayDataFormats(playData, referer, duration);

        // Fallback to HTML5 progressive MP4 if DASH returned no formats
        if (formats.isEmpty()) {
            JsonObject html5Data = fetchUgcHtml5Fallback(bvid, aid, cid, referer);
            if (html5Data != null) {
                formats = parsePlayDataFormats(html5Data, referer, duration);
            }
        }

        if (formats.isEmpty()) {
            throw new IOException("No playable Bilibili streams returned for " + videoId
                    + ". If this video requires login or VIP, log in to Bilibili or provide --cookies cookies.txt.");
        }

        List<StreamFormat> sorted = deduplicateAndSort(formats);
        QualityAssessment assessment = assessQualityLimits(
                playData, sorted, loggedIn, vip, sessionExpired, loggedInUserName);

        return new VideoInfo(
                videoId,
                title,
                author,
                mid,
                duration,
                viewCount,
                false,
                "BILIBILI_WEB",
                sorted,
                assessment.notice,
                assessment.loginRecommended
        );
    }

    private JsonObject fetchUgcPlayData(String bvid, long aid, long cid, String referer) throws IOException {
        Map<String, String> params = new LinkedHashMap<String, String>();
        if (bvid != null && !bvid.isEmpty()) {
            params.put("bvid", bvid);
        } else {
            params.put("avid", String.valueOf(aid));
        }
        params.put("cid", String.valueOf(cid));
        params.put("qn", "127");
        params.put("fnval", "4048");
        params.put("fnver", "0");
        params.put("fourk", "1");
        params.put("try_look", "1");

        IOException wbiError = null;
        String mixinKey = getOrFetchWbiMixinKey();
        if (mixinKey != null) {
            try {
                String signedQuery = BilibiliWbiSigner.signParams(params, mixinKey);
                JsonObject root = getJson(WBI_PLAYURL_ENDPOINT + "?" + signedQuery, referer);
                int code = getInt(root, "code", -1);
                if (code == 0) {
                    JsonObject data = getObject(root, "data");
                    if (data != null) {
                        return data;
                    }
                }
                wbiError = new IOException("WBI playurl failed (code=" + code + "): " + getString(root, "message"));
                if (verbose) {
                    System.err.println("[DEBUG] " + wbiError.getMessage() + "; trying legacy playurl endpoint...");
                }
            } catch (IOException e) {
                wbiError = e;
                if (verbose) {
                    System.err.println("[DEBUG] WBI playurl request failed (" + e.getMessage() + "); trying legacy playurl endpoint...");
                }
            }
        }

        String legacyQuery = buildPlainQuery(params);
        JsonObject legacyRoot = getJson(LEGACY_PLAYURL_ENDPOINT + "?" + legacyQuery, referer);
        int legacyCode = getInt(legacyRoot, "code", -1);
        if (legacyCode == 0) {
            JsonObject data = getObject(legacyRoot, "data");
            if (data != null) {
                return data;
            }
        }
        String legacyMsg = getString(legacyRoot, "message");
        if (wbiError != null) {
            throw new IOException("Failed to fetch Bilibili playurl (" + wbiError.getMessage()
                    + "; legacy code=" + legacyCode + " " + (legacyMsg != null ? legacyMsg : "") + ")");
        }
        throw new IOException("Bilibili playurl failed (code=" + legacyCode + "): "
                + (legacyMsg != null ? legacyMsg : "Unknown error"));
    }

    private JsonObject fetchUgcHtml5Fallback(String bvid, long aid, long cid, String referer) {
        try {
            Map<String, String> params = new LinkedHashMap<String, String>();
            if (bvid != null && !bvid.isEmpty()) {
                params.put("bvid", bvid);
            } else {
                params.put("avid", String.valueOf(aid));
            }
            params.put("cid", String.valueOf(cid));
            params.put("qn", "80");
            params.put("fnval", "1");
            params.put("platform", "html5");
            params.put("high_quality", "1");
            JsonObject root = getJson(LEGACY_PLAYURL_ENDPOINT + "?" + buildPlainQuery(params), referer);
            if (getInt(root, "code", -1) == 0) {
                return getObject(root, "data");
            }
        } catch (Exception e) {
            if (verbose) {
                System.err.println("[DEBUG] Bilibili HTML5 fallback failed: " + e.getMessage());
            }
        }
        return null;
    }

    private VideoInfo fetchBangumiInfo(BilibiliUrlParser.ParsedTarget target) throws IOException {
        String seasonUrl = (target.getType() == BilibiliUrlParser.TargetType.EP)
                ? (PGC_SEASON_ENDPOINT + "?ep_id=" + target.getId())
                : (PGC_SEASON_ENDPOINT + "?season_id=" + target.getId());

        JsonObject seasonRoot = getJson(seasonUrl, target.getCanonicalReferer());
        int code = getInt(seasonRoot, "code", -1);
        if (code != 0) {
            throw new IOException("Bilibili bangumi lookup failed (code=" + code + "): " + getString(seasonRoot, "message"));
        }

        JsonObject result = getObject(seasonRoot, "result");
        if (result == null) {
            throw new IOException("Bilibili bangumi API returned empty season data.");
        }

        String seasonTitle = getString(result, "season_title");
        if (seasonTitle == null || seasonTitle.isEmpty()) {
            seasonTitle = getString(result, "title");
        }
        JsonObject upInfo = getObject(result, "up_info");
        String author = getString(upInfo, "uname");
        if (author == null || author.isEmpty()) {
            author = "Bilibili Bangumi";
        }
        JsonObject stat = getObject(result, "stat");
        long viewCount = getLong(stat, "views", -1L);

        JsonArray episodes = getArray(result, "episodes");
        JsonObject episode = null;
        if (episodes != null && episodes.size() > 0) {
            if (target.getType() == BilibiliUrlParser.TargetType.EP) {
                long wantedEpId = parseLong(target.getId(), -1L);
                for (JsonElement el : episodes) {
                    if (el.isJsonObject()) {
                        JsonObject ep = el.getAsJsonObject();
                        if (getLong(ep, "id", -2L) == wantedEpId) {
                            episode = ep;
                            break;
                        }
                    }
                }
            }
            if (episode == null) {
                episode = episodes.get(0).getAsJsonObject();
            }
        }
        if (episode == null) {
            throw new IOException("No episodes found for Bilibili bangumi " + target.getDisplayId());
        }

        long epId = getLong(episode, "id", -1L);
        long cid = getLong(episode, "cid", -1L);
        long durationMs = getLong(episode, "duration", -1L);
        long durationSec = durationMs > 10000L ? (durationMs / 1000L) : durationMs;

        String epTitle = getString(episode, "long_title");
        String epIndex = getString(episode, "title");
        StringBuilder fullTitle = new StringBuilder();
        if (seasonTitle != null && !seasonTitle.isEmpty()) {
            fullTitle.append(seasonTitle);
        }
        if (epIndex != null && !epIndex.isEmpty()) {
            if (fullTitle.length() > 0) {
                fullTitle.append(" - ");
            }
            fullTitle.append(epIndex);
        }
        if (epTitle != null && !epTitle.isEmpty()) {
            if (fullTitle.length() > 0) {
                fullTitle.append(" ");
            }
            fullTitle.append(epTitle);
        }

        String referer = "https://www.bilibili.com/bangumi/play/ep" + epId;
        Map<String, String> params = new LinkedHashMap<String, String>();
        params.put("ep_id", String.valueOf(epId));
        params.put("cid", String.valueOf(cid));
        params.put("qn", "127");
        params.put("fnval", "4048");
        params.put("fnver", "0");
        params.put("fourk", "1");

        JsonObject playRoot = getJson(PGC_PLAYURL_ENDPOINT + "?" + buildPlainQuery(params), referer);
        int playCode = getInt(playRoot, "code", -1);
        if (playCode != 0) {
            throw new IOException("Bilibili bangumi playurl failed (code=" + playCode + "): "
                    + getString(playRoot, "message")
                    + " (VIP/region-restricted episodes may require --cookies cookies.txt)");
        }
        JsonObject playResult = getObject(playRoot, "result");
        List<StreamFormat> formats = parsePlayDataFormats(playResult, referer, durationSec);
        if (formats.isEmpty()) {
            throw new IOException("No playable Bilibili bangumi streams found for ep" + epId
                    + " (may require login/VIP via --cookies cookies.txt).");
        }

        // Ensure nav login status is populated for accurate quality notice
        getOrFetchWbiMixinKey();
        List<StreamFormat> sorted = deduplicateAndSort(formats);
        QualityAssessment assessment = assessQualityLimits(
                playResult, sorted, loggedIn, vip, sessionExpired, loggedInUserName);

        return new VideoInfo(
                "ep" + epId,
                fullTitle.length() > 0 ? fullTitle.toString() : ("ep" + epId),
                author,
                "",
                durationSec,
                viewCount,
                false,
                "BILIBILI_PGC",
                sorted,
                assessment.notice,
                assessment.loginRecommended
        );
    }

    /**
     * Parses Bilibili playurl data (both DASH video/audio streams and progressive durl streams).
     * Package-private for unit testing.
     */
    static List<StreamFormat> parsePlayDataFormats(JsonObject playData, String referer, long durationSeconds) {
        List<StreamFormat> formats = new ArrayList<StreamFormat>();
        if (playData == null) {
            return formats;
        }

        Map<String, String> streamHeaders = buildStreamHeaders(referer);
        JsonObject dash = getObject(playData, "dash");
        if (dash != null) {
            parseDashVideoArray(getArray(dash, "video"), streamHeaders, formats);
            parseDashAudioArray(getArray(dash, "audio"), streamHeaders, formats, false);

            JsonObject dolby = getObject(dash, "dolby");
            if (dolby != null) {
                parseDashAudioArray(getArray(dolby, "audio"), streamHeaders, formats, true);
            }

            JsonObject flac = getObject(dash, "flac");
            if (flac != null) {
                JsonObject flacAudio = getObject(flac, "audio");
                if (flacAudio != null) {
                    JsonArray single = new JsonArray();
                    single.add(flacAudio);
                    parseDashAudioArray(single, streamHeaders, formats, false);
                }
            }
        }

        // Progressive single-segment fallback (durl)
        JsonArray durl = getArray(playData, "durl");
        if (durl != null && durl.size() == 1 && durl.get(0).isJsonObject()) {
            JsonObject seg = durl.get(0).getAsJsonObject();
            List<String> urls = collectAndPrioritizeUrls(seg);
            if (!urls.isEmpty()) {
                int qn = getInt(playData, "quality", 32);
                int height = inferHeightFromQn(qn);
                long size = getLong(seg, "size", -1L);
                long lengthMs = getLong(seg, "length", durationSeconds > 0 ? durationSeconds * 1000L : -1L);
                int bitrate = (size > 0 && lengthMs > 0) ? (int) ((size * 8000L) / lengthMs) : 0;

                String formatStr = getString(playData, "format");
                boolean isFlv = formatStr != null && formatStr.toLowerCase(Locale.ROOT).contains("flv");
                String mime = isFlv ? "video/x-flv" : "video/mp4; codecs=\"avc1.640028, mp4a.40.2\"";

                StreamFormat prog = StreamFormat.builder()
                        .itag(500 + qn)
                        .url(urls.get(0))
                        .backupUrls(urls.subList(1, urls.size()))
                        .requestHeaders(streamHeaders)
                        .mimeType(mime)
                        .height(height)
                        .qualityLabel(height > 0 ? (height + "p") : ("qn" + qn))
                        .bitrate(bitrate)
                        .contentLength(size)
                        .progressive(true)
                        .clientUserAgent(DESKTOP_USER_AGENT)
                        .build();
                formats.add(prog);
            }
        }

        return formats;
    }

    private static void parseDashVideoArray(JsonArray arr, Map<String, String> streamHeaders, List<StreamFormat> out) {
        if (arr == null) {
            return;
        }
        for (JsonElement elem : arr) {
            if (!elem.isJsonObject()) {
                continue;
            }
            JsonObject obj = elem.getAsJsonObject();
            List<String> urls = collectAndPrioritizeUrls(obj);
            if (urls.isEmpty()) {
                continue;
            }

            int qn = getInt(obj, "id", -1);
            if (qn <= 0) {
                continue;
            }
            int codecid = getInt(obj, "codecid", 0);
            String codecs = getString(obj, "codecs");
            if (codecs == null || codecs.isEmpty()) {
                codecs = inferVideoCodecFromId(codecid);
            }
            String baseMime = firstNonEmpty(getString(obj, "mimeType"), getString(obj, "mime_type"), "video/mp4");
            String fullMime = buildMimeWithCodecs(baseMime, codecs);

            int width = getInt(obj, "width", 0);
            int height = getInt(obj, "height", 0);
            if (height <= 0) {
                height = inferHeightFromQn(qn);
            }
            int fps = parseFrameRate(firstNonEmpty(getString(obj, "frameRate"), getString(obj, "frame_rate"), null));
            int bandwidth = getInt(obj, "bandwidth", 0);

            int itag = computeVideoItag(qn, codecid, codecs);
            String qualityLabel = buildQualityLabel(qn, height, fps);

            StreamFormat format = StreamFormat.builder()
                    .itag(itag)
                    .url(urls.get(0))
                    .backupUrls(urls.subList(1, urls.size()))
                    .requestHeaders(streamHeaders)
                    .mimeType(fullMime)
                    .width(width)
                    .height(height)
                    .fps(fps)
                    .qualityLabel(qualityLabel)
                    .bitrate(bandwidth)
                    .averageBitrate(bandwidth)
                    .contentLength(-1L)
                    .progressive(false)
                    .clientUserAgent(DESKTOP_USER_AGENT)
                    .build();
            out.add(format);
        }
    }

    private static void parseDashAudioArray(JsonArray arr,
                                            Map<String, String> streamHeaders,
                                            List<StreamFormat> out,
                                            boolean isDolby) {
        if (arr == null) {
            return;
        }
        for (JsonElement elem : arr) {
            if (!elem.isJsonObject()) {
                continue;
            }
            JsonObject obj = elem.getAsJsonObject();
            List<String> urls = collectAndPrioritizeUrls(obj);
            if (urls.isEmpty()) {
                continue;
            }

            int id = getInt(obj, "id", -1);
            if (id <= 0) {
                continue;
            }
            String codecs = getString(obj, "codecs");
            if (codecs == null || codecs.isEmpty()) {
                codecs = isDolby ? "ec-3" : (id == 30251 ? "fLaC" : "mp4a.40.2");
            }
            String baseMime = firstNonEmpty(getString(obj, "mimeType"), getString(obj, "mime_type"), "audio/mp4");
            String fullMime = buildMimeWithCodecs(baseMime, codecs);
            int bandwidth = getInt(obj, "bandwidth", 0);
            int channels = (codecs.toLowerCase(Locale.ROOT).contains("mp4a")) ? 2 : 0;

            StreamFormat format = StreamFormat.builder()
                    .itag(id)
                    .url(urls.get(0))
                    .backupUrls(urls.subList(1, urls.size()))
                    .requestHeaders(streamHeaders)
                    .mimeType(fullMime)
                    .bitrate(bandwidth)
                    .averageBitrate(bandwidth)
                    .contentLength(-1L)
                    .audioChannels(channels)
                    .audioTrackDefault(true)
                    .progressive(false)
                    .clientUserAgent(DESKTOP_USER_AGENT)
                    .build();
            out.add(format);
        }
    }

    /**
     * Assigns unique, intuitive numeric format IDs (itags) for Bilibili DASH video streams:
     * - H.264 / AVC (codecid 7): canonical Bilibili qn directly (e.g. 80=1080p, 64=720p, 116=1080p60)
     * - HEVC / H.265 (codecid 12): 1000 + qn (e.g. 1080=1080p HEVC, 1120=4K HEVC)
     * - AV1 (codecid 13): 2000 + qn (e.g. 2080=1080p AV1, 2120=4K AV1)
     */
    static int computeVideoItag(int qn, int codecid, String codecs) {
        String lower = codecs != null ? codecs.toLowerCase(Locale.ROOT) : "";
        if (codecid == 7 || lower.contains("avc1")) {
            return qn;
        }
        if (codecid == 12 || lower.contains("hev1") || lower.contains("hvc1")) {
            return 1000 + qn;
        }
        if (codecid == 13 || lower.contains("av01")) {
            return 2000 + qn;
        }
        return 3000 + qn;
    }

    /**
     * Collects baseUrl + backupUrl entries and orders official Bilibili CDN hosts ahead of PCDN/mcdn hosts.
     */
    static List<String> collectAndPrioritizeUrls(JsonObject obj) {
        Set<String> unique = new LinkedHashSet<String>();
        addIfPresent(unique, getString(obj, "baseUrl"));
        addIfPresent(unique, getString(obj, "base_url"));
        addIfPresent(unique, getString(obj, "url"));

        addArrayUrls(unique, getArray(obj, "backupUrl"));
        addArrayUrls(unique, getArray(obj, "backup_url"));

        List<String> urls = new ArrayList<String>(unique);
        Collections.sort(urls, new Comparator<String>() {
            @Override
            public int compare(String a, String b) {
                return Integer.compare(cdnPriority(a), cdnPriority(b));
            }
        });
        return urls;
    }

    private static int cdnPriority(String url) {
        String lower = url.toLowerCase(Locale.ROOT);
        if (lower.contains("mcdn.bilivideo") || lower.contains(".szbdyd.com")) {
            return 2; // PCDN - frequently throttled or flaky
        }
        if (lower.contains("upos-") && (lower.contains(".bilivideo.com") || lower.contains(".bilivideo.cn"))) {
            return 0; // Official Bilibili UPOS CDN - fastest & most reliable
        }
        if (lower.contains(".bilivideo.com") || lower.contains(".bilivideo.cn") || lower.contains(".akamaized.net")) {
            return 1;
        }
        return 1;
    }

    static int parseFrameRate(String raw) {
        if (raw == null || raw.trim().isEmpty()) {
            return 0;
        }
        String s = raw.trim();
        try {
            int slash = s.indexOf('/');
            if (slash > 0 && slash + 1 < s.length()) {
                double num = Double.parseDouble(s.substring(0, slash).trim());
                double den = Double.parseDouble(s.substring(slash + 1).trim());
                if (den > 0) {
                    return (int) Math.round(num / den);
                }
                return 0;
            }
            return (int) Math.round(Double.parseDouble(s));
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    private static String buildQualityLabel(int qn, int height, int fps) {
        int h = height > 0 ? height : inferHeightFromQn(qn);
        if (h <= 0) {
            return "qn" + qn;
        }
        if (fps > 35) {
            return h + "p" + fps;
        }
        return h + "p";
    }

    private static int inferHeightFromQn(int qn) {
        switch (qn) {
            case 127:
                return 4320;
            case 120:
            case 125:
            case 126:
                return 2160;
            case 116:
            case 112:
            case 80:
                return 1080;
            case 74:
            case 64:
                return 720;
            case 32:
                return 480;
            case 16:
                return 360;
            default:
                return 0;
        }
    }

    private static String inferVideoCodecFromId(int codecid) {
        if (codecid == 7) {
            return "avc1.640028";
        }
        if (codecid == 12) {
            return "hev1.1.6.L150.90";
        }
        if (codecid == 13) {
            return "av01.0.08M.08";
        }
        return "";
    }

    private static String buildMimeWithCodecs(String baseMime, String codecs) {
        if (codecs == null || codecs.isEmpty()) {
            return baseMime;
        }
        if (baseMime.contains("codecs=")) {
            return baseMime;
        }
        return baseMime + "; codecs=\"" + codecs + "\"";
    }

    private void ensureSessionCookies() {
        if (effectiveCookieHeader != null) {
            return;
        }
        if (userCookieHeader != null && userCookieHeader.contains("buvid3=")) {
            effectiveCookieHeader = userCookieHeader;
            return;
        }

        String buvidCookies = fetchAnonymousBuvidCookies();
        if (userCookieHeader != null && buvidCookies != null) {
            effectiveCookieHeader = userCookieHeader + "; " + buvidCookies;
        } else if (userCookieHeader != null) {
            effectiveCookieHeader = userCookieHeader;
        } else if (buvidCookies != null) {
            effectiveCookieHeader = buvidCookies;
        } else {
            effectiveCookieHeader = "";
        }
    }

    private String fetchAnonymousBuvidCookies() {
        try {
            Map<String, String> headers = new LinkedHashMap<String, String>();
            headers.put("User-Agent", DESKTOP_USER_AGENT);
            headers.put("Referer", BILIBILI_ORIGIN + "/");
            HttpHelper.HttpResponse resp = http.get(SPI_ENDPOINT, headers);
            if (resp.getStatusCode() == 200) {
                JsonElement parsed = JsonParser.parseString(resp.getBody());
                if (parsed.isJsonObject()) {
                    JsonObject data = getObject(parsed.getAsJsonObject(), "data");
                    String b3 = getString(data, "b_3");
                    String b4 = getString(data, "b_4");
                    if (b3 != null && !b3.isEmpty()) {
                        if (verbose) {
                            System.err.println("[DEBUG] Obtained Bilibili anonymous buvid3 cookie");
                        }
                        if (b4 != null && !b4.isEmpty()) {
                            return "buvid3=" + b3 + "; buvid4=" + b4;
                        }
                        return "buvid3=" + b3;
                    }
                }
            }
        } catch (Exception e) {
            if (verbose) {
                System.err.println("[DEBUG] Failed to fetch Bilibili buvid3 cookie: " + e.getMessage());
            }
        }
        return null;
    }

    private String getOrFetchWbiMixinKey() {
        if (navChecked && cachedWbiMixinKey != null) {
            return cachedWbiMixinKey;
        }
        try {
            JsonObject navRoot = getJson(NAV_ENDPOINT, BILIBILI_ORIGIN + "/");
            JsonObject data = getObject(navRoot, "data");
            navChecked = true;
            if (data != null) {
                boolean isLogin = data.has("isLogin") && !data.get("isLogin").isJsonNull()
                        && data.get("isLogin").getAsBoolean();
                loggedIn = isLogin;
                if (isLogin) {
                    vip = getInt(data, "vipStatus", 0) == 1;
                    loggedInUserName = getString(data, "uname");
                    sessionExpired = false;
                    if (verbose) {
                        System.err.println("[DEBUG] Bilibili account logged in"
                                + (loggedInUserName != null ? " (" + loggedInUserName + ")" : "")
                                + ", VIP=" + vip);
                    }
                } else if (BilibiliSessionStore.hasSessData(userCookieHeader)) {
                    sessionExpired = true;
                    if (verbose) {
                        System.err.println("[DEBUG] Saved Bilibili SESSDATA cookie is expired or invalid");
                    }
                }
            }

            JsonObject wbiImg = getObject(data, "wbi_img");
            String imgUrl = getString(wbiImg, "img_url");
            String subUrl = getString(wbiImg, "sub_url");
            if (imgUrl != null && !imgUrl.isEmpty() && subUrl != null && !subUrl.isEmpty()) {
                cachedWbiMixinKey = BilibiliWbiSigner.deriveMixinKeyFromUrls(imgUrl, subUrl);
                if (verbose) {
                    System.err.println("[DEBUG] Derived Bilibili WBI mixin key (length " + cachedWbiMixinKey.length() + ")");
                }
                return cachedWbiMixinKey;
            }
        } catch (Exception e) {
            if (verbose) {
                System.err.println("[DEBUG] Failed to fetch Bilibili WBI keys: " + e.getMessage());
            }
        }
        return cachedWbiMixinKey;
    }

    /**
     * Compares Bilibili's accept_quality list against the actually returned playable video streams
     * to determine whether higher quality is locked behind login or VIP.
     * Package-private for unit testing.
     */
    static QualityAssessment assessQualityLimits(JsonObject playData,
                                                 List<StreamFormat> formats,
                                                 boolean isLoggedIn,
                                                 boolean isVip,
                                                 boolean isSessionExpired,
                                                 String userName) {
        int maxAcceptedQn = extractMaxAcceptedQn(playData);
        int maxObtainedQn = extractMaxObtainedVideoQn(formats);
        if (maxAcceptedQn <= 0 || maxObtainedQn <= 0 || maxAcceptedQn <= maxObtainedQn) {
            return QualityAssessment.none();
        }

        String obtainedLabel = formatQnLabel(maxObtainedQn);
        String acceptedLabel = formatQnLabel(maxAcceptedQn);

        if (!isLoggedIn) {
            String prefix = isSessionExpired
                    ? "Saved Bilibili login session has expired"
                    : "Not logged in to Bilibili";
            String reqHint = maxAcceptedQn >= 112
                    ? "1080P requires login; 1080P+/4K/8K requires Bilibili VIP"
                    : "logging in unlocks up to " + acceptedLabel;
            String msg = prefix + ": current max playable quality is " + obtainedLabel
                    + ", while this video supports up to " + acceptedLabel + " (" + reqHint + ").";
            return new QualityAssessment(msg, true);
        }

        if (!isVip && maxAcceptedQn >= 112) {
            String accountTag = (userName != null && !userName.isEmpty()) ? (" as " + userName) : "";
            String msg = "Logged in to Bilibili" + accountTag + " (non-VIP): current max playable quality is "
                    + obtainedLabel + "; this video supports up to " + acceptedLabel
                    + " (requires Bilibili VIP).";
            return new QualityAssessment(msg, false);
        }

        String msg = "Current max playable quality is " + obtainedLabel
                + "; this video lists up to " + acceptedLabel + ".";
        return new QualityAssessment(msg, false);
    }

    static int extractMaxAcceptedQn(JsonObject playData) {
        if (playData == null) {
            return -1;
        }
        int maxQn = -1;
        JsonArray arr = getArray(playData, "accept_quality");
        if (arr != null) {
            for (JsonElement el : arr) {
                if (el != null && el.isJsonPrimitive()) {
                    try {
                        int qn = el.getAsInt();
                        if (qn > maxQn) {
                            maxQn = qn;
                        }
                    } catch (Exception ignored) {
                    }
                }
            }
        }
        return maxQn;
    }

    static int extractMaxObtainedVideoQn(List<StreamFormat> formats) {
        int maxQn = -1;
        if (formats == null) {
            return maxQn;
        }
        for (StreamFormat f : formats) {
            if (!f.hasVideo()) {
                continue;
            }
            int itag = f.getItag();
            int qn;
            if (f.isProgressive() && itag > 500 && itag < 1000) {
                qn = itag - 500;
            } else {
                qn = itag % 1000;
            }
            if (qn > maxQn) {
                maxQn = qn;
            }
        }
        return maxQn;
    }

    static String formatQnLabel(int qn) {
        switch (qn) {
            case 127:
                return "8K";
            case 126:
                return "Dolby Vision";
            case 125:
                return "HDR";
            case 120:
                return "4K";
            case 116:
                return "1080P60";
            case 112:
                return "1080P+";
            case 80:
                return "1080P";
            case 74:
                return "720P60";
            case 64:
                return "720P";
            case 32:
                return "480P";
            case 16:
                return "360P";
            default:
                return "qn=" + qn;
        }
    }

    static final class QualityAssessment {
        final String notice;
        final boolean loginRecommended;

        QualityAssessment(String notice, boolean loginRecommended) {
            this.notice = notice;
            this.loginRecommended = loginRecommended;
        }

        static QualityAssessment none() {
            return new QualityAssessment(null, false);
        }
    }

    private JsonObject getJson(String url, String referer) throws IOException {
        Map<String, String> headers = new LinkedHashMap<String, String>();
        headers.put("User-Agent", DESKTOP_USER_AGENT);
        headers.put("Accept", "application/json, text/plain, */*");
        headers.put("Origin", BILIBILI_ORIGIN);
        headers.put("Referer", (referer != null && !referer.isEmpty()) ? referer : (BILIBILI_ORIGIN + "/"));
        if (effectiveCookieHeader != null && !effectiveCookieHeader.isEmpty()) {
            headers.put("Cookie", effectiveCookieHeader);
        }

        HttpHelper.HttpResponse resp = http.get(url, headers);
        if (resp.getStatusCode() != 200) {
            throw new IOException("Bilibili API returned HTTP " + resp.getStatusCode() + " for " + url);
        }
        try {
            JsonElement parsed = JsonParser.parseString(resp.getBody());
            if (!parsed.isJsonObject()) {
                throw new IOException("Bilibili API did not return a JSON object");
            }
            return parsed.getAsJsonObject();
        } catch (IOException e) {
            throw e;
        } catch (Exception e) {
            throw new IOException("Failed to parse Bilibili API JSON response: " + e.getMessage(), e);
        }
    }

    private static Map<String, String> buildStreamHeaders(String referer) {
        Map<String, String> headers = new LinkedHashMap<String, String>();
        headers.put("Referer", (referer != null && !referer.isEmpty()) ? referer : (BILIBILI_ORIGIN + "/"));
        headers.put("Origin", BILIBILI_ORIGIN);
        return headers;
    }

    private static List<StreamFormat> deduplicateAndSort(List<StreamFormat> raw) {
        Map<Integer, StreamFormat> byItag = new LinkedHashMap<Integer, StreamFormat>();
        for (StreamFormat f : raw) {
            StreamFormat existing = byItag.get(f.getItag());
            if (existing == null || f.getEffectiveBitrate() > existing.getEffectiveBitrate()) {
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

    private static String buildPlainQuery(Map<String, String> params) {
        StringBuilder sb = new StringBuilder();
        boolean first = true;
        for (Map.Entry<String, String> entry : params.entrySet()) {
            if (!first) {
                sb.append('&');
            }
            sb.append(entry.getKey()).append('=').append(entry.getValue());
            first = false;
        }
        return sb.toString();
    }

    private static void addIfPresent(Set<String> target, String url) {
        if (url != null && !url.trim().isEmpty()) {
            target.add(url.trim());
        }
    }

    private static void addArrayUrls(Set<String> target, JsonArray arr) {
        if (arr == null) {
            return;
        }
        for (JsonElement el : arr) {
            if (el != null && el.isJsonPrimitive()) {
                addIfPresent(target, el.getAsString());
            }
        }
    }

    private static String firstNonEmpty(String a, String b, String fallback) {
        if (a != null && !a.trim().isEmpty()) {
            return a.trim();
        }
        if (b != null && !b.trim().isEmpty()) {
            return b.trim();
        }
        return fallback;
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

    private static long getLong(JsonObject obj, String key, long defaultValue) {
        if (obj == null || !obj.has(key) || obj.get(key).isJsonNull()) {
            return defaultValue;
        }
        try {
            return obj.get(key).getAsLong();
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
