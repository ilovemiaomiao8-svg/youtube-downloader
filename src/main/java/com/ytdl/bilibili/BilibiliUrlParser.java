package com.ytdl.bilibili;

import java.io.UnsupportedEncodingException;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.URLDecoder;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Parses Bilibili video URLs, short links (b23.tv), and bare BV/av IDs.
 */
public final class BilibiliUrlParser {

    private static final Pattern BARE_BV_PATTERN = Pattern.compile("^(BV[0-9A-Za-z]{10})$");
    private static final Pattern BARE_AV_PATTERN = Pattern.compile("^[Aa][Vv]([0-9]+)$");

    private static final Pattern PATH_BV_PATTERN = Pattern.compile(".*/(BV[0-9A-Za-z]{10})(?:[/?#].*|$)");
    private static final Pattern PATH_AV_PATTERN = Pattern.compile(".*/[Aa][Vv]([0-9]+)(?:[/?#].*|$)");
    private static final Pattern PATH_EP_PATTERN = Pattern.compile("^/+(?:bangumi/play/)?[Ee][Pp]([0-9]+)(?:[/?#].*|$)");
    private static final Pattern PATH_SS_PATTERN = Pattern.compile("^/+(?:bangumi/play/)?[Ss][Ss]([0-9]+)(?:[/?#].*|$)");

    private BilibiliUrlParser() {
    }

    public enum TargetType {
        BV,
        AV,
        EP,
        SS,
        SHORT_URL
    }

    public static final class ParsedTarget {
        private final TargetType type;
        private final String id;
        private final int page;
        private final String sourceUrl;

        public ParsedTarget(TargetType type, String id, int page, String sourceUrl) {
            this.type = type;
            this.id = id;
            this.page = Math.max(1, page);
            this.sourceUrl = sourceUrl;
        }

        public TargetType getType() {
            return type;
        }

        public String getId() {
            return id;
        }

        public int getPage() {
            return page;
        }

        public String getSourceUrl() {
            return sourceUrl;
        }

        public String getDisplayId() {
            switch (type) {
                case BV:
                    return id;
                case AV:
                    return "av" + id;
                case EP:
                    return "ep" + id;
                case SS:
                    return "ss" + id;
                case SHORT_URL:
                default:
                    return id;
            }
        }

        public String getCanonicalReferer() {
            switch (type) {
                case BV:
                    return "https://www.bilibili.com/video/" + id + "/";
                case AV:
                    return "https://www.bilibili.com/video/av" + id + "/";
                case EP:
                    return "https://www.bilibili.com/bangumi/play/ep" + id;
                case SS:
                    return "https://www.bilibili.com/bangumi/play/ss" + id;
                case SHORT_URL:
                default:
                    return "https://www.bilibili.com/";
            }
        }
    }

    /**
     * Returns true if the input clearly targets Bilibili (bilibili.com, b23.tv, bare BV/av ID).
     */
    public static boolean isBilibiliInput(String input) {
        if (input == null || input.trim().isEmpty()) {
            return false;
        }
        String cleaned = cleanInput(input);
        if (BARE_BV_PATTERN.matcher(cleaned).matches() || BARE_AV_PATTERN.matcher(cleaned).matches()) {
            return true;
        }
        URI uri = tryParseUri(cleaned);
        if (uri == null || uri.getHost() == null) {
            return false;
        }
        String host = normalizeHost(uri.getHost());
        return isBilibiliDomain(host) || isShortLinkDomain(host);
    }

    /**
     * Parses a Bilibili URL or bare BV/av ID into a structured {@link ParsedTarget}.
     *
     * @throws IllegalArgumentException if the input is not a valid Bilibili video URL or ID
     */
    public static ParsedTarget parse(String input) {
        if (input == null || input.trim().isEmpty()) {
            throw new IllegalArgumentException("URL cannot be empty. Please provide a valid Bilibili video URL or BV/av ID.");
        }

        String cleaned = cleanInput(input);

        // 1. Bare BV ID (12 chars: BV + 10 alphanumeric chars)
        Matcher bareBv = BARE_BV_PATTERN.matcher(cleaned);
        if (bareBv.matches()) {
            String bvid = bareBv.group(1);
            return new ParsedTarget(TargetType.BV, bvid, 1, "https://www.bilibili.com/video/" + bvid);
        }

        // 2. Bare av ID (e.g. av170001)
        Matcher bareAv = BARE_AV_PATTERN.matcher(cleaned);
        if (bareAv.matches()) {
            String aid = bareAv.group(1);
            return new ParsedTarget(TargetType.AV, aid, 1, "https://www.bilibili.com/video/av" + aid);
        }

        String normalized = cleaned;
        if (!normalized.matches("^[a-zA-Z][a-zA-Z0-9+.-]*://.*")) {
            normalized = "https://" + normalized;
        }

        URI uri;
        try {
            uri = new URI(normalized);
        } catch (URISyntaxException e) {
            throw new IllegalArgumentException("Failed to parse Bilibili URL format: " + input, e);
        }

        String host = uri.getHost();
        if (host == null) {
            throw new IllegalArgumentException("Invalid Bilibili URL: " + input);
        }
        String lowerHost = normalizeHost(host);
        String path = uri.getRawPath() != null ? uri.getRawPath() : "";
        String query = uri.getRawQuery();
        int page = parsePageParam(query);

        // 3. Short link domains (b23.tv, bili2233.cn)
        if (isShortLinkDomain(lowerHost)) {
            ParsedTarget direct = extractFromPathAndQuery(path, query, page, normalized);
            if (direct != null) {
                return direct;
            }
            if (path.isEmpty() || "/".equals(path)) {
                throw new IllegalArgumentException("Invalid Bilibili short URL: " + input);
            }
            return new ParsedTarget(TargetType.SHORT_URL, normalized, page, normalized);
        }

        // 4. Standard Bilibili domains (bilibili.com, m.bilibili.com, www.bilibili.com, ...)
        if (isBilibiliDomain(lowerHost)) {
            ParsedTarget target = extractFromPathAndQuery(path, query, page, normalized);
            if (target != null) {
                return target;
            }
            throw new IllegalArgumentException(
                    "Unable to identify a video ID from this Bilibili URL: " + input
                            + "\nSupported formats: https://www.bilibili.com/video/BV..., https://www.bilibili.com/video/av..., https://b23.tv/..., https://www.bilibili.com/bangumi/play/ep...");
        }

        throw new IllegalArgumentException("Unsupported Bilibili domain (" + host + ").");
    }

    private static ParsedTarget extractFromPathAndQuery(String path, String query, int page, String sourceUrl) {
        // Check ?bvid=BV... (used in festival/watchlater/medialist URLs)
        String bvidParam = extractQueryParam(query, "bvid");
        if (bvidParam != null && BARE_BV_PATTERN.matcher(bvidParam).matches()) {
            return new ParsedTarget(TargetType.BV, bvidParam, page, sourceUrl);
        }
        String aidParam = extractQueryParam(query, "aid");
        if (aidParam != null && aidParam.matches("^[0-9]+$")) {
            return new ParsedTarget(TargetType.AV, aidParam, page, sourceUrl);
        }

        Matcher bvMatcher = PATH_BV_PATTERN.matcher(path);
        if (bvMatcher.matches()) {
            return new ParsedTarget(TargetType.BV, bvMatcher.group(1), page, sourceUrl);
        }

        Matcher avMatcher = PATH_AV_PATTERN.matcher(path);
        if (avMatcher.matches()) {
            return new ParsedTarget(TargetType.AV, avMatcher.group(1), page, sourceUrl);
        }

        Matcher epMatcher = PATH_EP_PATTERN.matcher(path);
        if (epMatcher.matches()) {
            return new ParsedTarget(TargetType.EP, epMatcher.group(1), 1, sourceUrl);
        }

        Matcher ssMatcher = PATH_SS_PATTERN.matcher(path);
        if (ssMatcher.matches()) {
            return new ParsedTarget(TargetType.SS, ssMatcher.group(1), 1, sourceUrl);
        }

        return null;
    }

    private static boolean isBilibiliDomain(String lowerHost) {
        return "bilibili.com".equals(lowerHost) || lowerHost.endsWith(".bilibili.com");
    }

    private static boolean isShortLinkDomain(String lowerHost) {
        return "b23.tv".equals(lowerHost)
                || lowerHost.endsWith(".b23.tv")
                || "bili2233.cn".equals(lowerHost)
                || lowerHost.endsWith(".bili2233.cn");
    }

    private static String normalizeHost(String host) {
        String lower = host.toLowerCase(Locale.ROOT);
        if (lower.startsWith("www.")) {
            lower = lower.substring(4);
        }
        return lower;
    }

    private static URI tryParseUri(String cleaned) {
        String normalized = cleaned;
        if (!normalized.matches("^[a-zA-Z][a-zA-Z0-9+.-]*://.*")) {
            // Only prepend https:// when it looks like a host/path (contains a dot)
            if (!normalized.contains(".")) {
                return null;
            }
            normalized = "https://" + normalized;
        }
        try {
            return new URI(normalized);
        } catch (URISyntaxException e) {
            return null;
        }
    }

    private static String cleanInput(String input) {
        String stripped = input.replaceAll("[\\uFEFF\\u200B-\\u200F\\u2060]", "").trim();
        if (stripped.length() >= 2) {
            if ((stripped.startsWith("\"") && stripped.endsWith("\""))
                    || (stripped.startsWith("'") && stripped.endsWith("'"))) {
                stripped = stripped.substring(1, stripped.length() - 1).trim();
            }
        }
        return stripped;
    }

    private static int parsePageParam(String rawQuery) {
        String p = extractQueryParam(rawQuery, "p");
        if (p == null || p.isEmpty()) {
            return 1;
        }
        try {
            int val = Integer.parseInt(p.trim());
            return val > 0 ? val : 1;
        } catch (NumberFormatException e) {
            return 1;
        }
    }

    private static String extractQueryParam(String rawQuery, String key) {
        if (rawQuery == null || rawQuery.isEmpty()) {
            return null;
        }
        String[] pairs = rawQuery.split("&");
        for (String pair : pairs) {
            int eq = pair.indexOf('=');
            if (eq > 0) {
                String k = urlDecode(pair.substring(0, eq));
                if (key.equalsIgnoreCase(k)) {
                    return urlDecode(pair.substring(eq + 1));
                }
            }
        }
        return null;
    }

    private static String urlDecode(String value) {
        try {
            return URLDecoder.decode(value, "UTF-8");
        } catch (UnsupportedEncodingException e) {
            return value;
        } catch (IllegalArgumentException e) {
            return value;
        }
    }
}
