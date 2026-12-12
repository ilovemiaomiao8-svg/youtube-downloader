package com.ytdl.youtube;

import java.io.UnsupportedEncodingException;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.URLDecoder;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Extracts and validates 11-character YouTube video IDs from all common YouTube URL formats.
 */
public final class UrlParser {

    private static final Pattern VIDEO_ID_PATTERN = Pattern.compile("^[A-Za-z0-9_-]{11}$");
    private static final Pattern PATH_ID_PATTERN = Pattern.compile("^/+(?:shorts|embed|live|v|e)/([A-Za-z0-9_-]{11})(?:[/?#].*)?$");
    private static final Pattern YOUTU_BE_PATH_PATTERN = Pattern.compile("^/+([A-Za-z0-9_-]{11})(?:[/?#].*)?$");

    private UrlParser() {
    }

    /**
     * Parses a YouTube URL or bare 11-character video ID and returns the video ID.
     *
     * @throws IllegalArgumentException if the input is not a valid YouTube video URL or ID
     */
    public static String extractVideoId(String input) {
        if (input == null || input.trim().isEmpty()) {
            throw new IllegalArgumentException("URL cannot be empty. Please provide a valid video URL or video ID.");
        }

        String trimmed = stripSurroundingQuotes(stripInvisibleChars(input).trim());

        // Direct 11-character video ID
        if (VIDEO_ID_PATTERN.matcher(trimmed).matches()) {
            return trimmed;
        }

        // Add scheme if user omitted https:// (e.g. "youtube.com/watch?v=..." or "youtu.be/...")
        String normalized = trimmed;
        if (!normalized.matches("^[a-zA-Z][a-zA-Z0-9+.-]*://.*")) {
            normalized = "https://" + normalized;
        }

        URI uri;
        try {
            uri = new URI(normalized);
        } catch (URISyntaxException e) {
            throw new IllegalArgumentException("Failed to parse URL format: " + input, e);
        }

        String host = uri.getHost();
        if (host == null) {
            throw new IllegalArgumentException("Invalid video URL: " + input);
        }
        String lowerHost = host.toLowerCase(Locale.ROOT);
        if (lowerHost.startsWith("www.")) {
            lowerHost = lowerHost.substring(4);
        }

        String path = uri.getRawPath();
        if (path == null) {
            path = "";
        }

        // 1. Short link: https://youtu.be/VIDEO_ID
        if ("youtu.be".equals(lowerHost)) {
            Matcher m = YOUTU_BE_PATH_PATTERN.matcher(path);
            if (m.matches()) {
                return m.group(1);
            }
            throw new IllegalArgumentException("Unable to extract video ID from youtu.be short URL: " + input);
        }

        // 2. Standard YouTube domains (youtube.com, m.youtube.com, music.youtube.com, youtube-nocookie.com)
        if ("youtube.com".equals(lowerHost)
                || lowerHost.endsWith(".youtube.com")
                || "youtube-nocookie.com".equals(lowerHost)
                || lowerHost.endsWith(".youtube-nocookie.com")) {

            // Check query param ?v=VIDEO_ID
            String query = uri.getRawQuery();
            String vParam = extractQueryParam(query, "v");
            if (vParam != null && VIDEO_ID_PATTERN.matcher(vParam).matches()) {
                return vParam;
            }

            // Check attribution_link?u=/watch%3Fv%3DVIDEO_ID...
            if ("/attribution_link".equals(path)) {
                String uParam = extractQueryParam(query, "u");
                if (uParam != null) {
                    String decoded = urlDecode(uParam);
                    return extractVideoId("https://www.youtube.com" + (decoded.startsWith("/") ? decoded : "/" + decoded));
                }
            }

            // Check /shorts/, /embed/, /live/, /v/
            Matcher pathMatcher = PATH_ID_PATTERN.matcher(path);
            if (pathMatcher.matches()) {
                return pathMatcher.group(1);
            }

            throw new IllegalArgumentException(
                    "Unable to identify a video ID from this URL: " + input);
        }

        throw new IllegalArgumentException("Unsupported domain (" + host + "). Please enter a supported video URL.");
    }

    public static boolean isValidVideoId(String id) {
        return id != null && VIDEO_ID_PATTERN.matcher(id).matches();
    }

    /**
     * Returns true if the input is an HTTP/HTTPS URL (or schemeless host/path) pointing to a
     * YouTube page domain ({@code youtube.com}, {@code *.youtube.com}, {@code youtu.be},
     * {@code youtube-nocookie.com}, {@code *.youtube-nocookie.com}).
     * Explicitly returns {@code false} for media CDN hosts such as {@code googlevideo.com}.
     */
    public static boolean isYouTubeUrl(String input) {
        if (input == null || input.trim().isEmpty()) {
            return false;
        }
        String trimmed = stripSurroundingQuotes(stripInvisibleChars(input).trim());
        if (trimmed.isEmpty()) {
            return false;
        }
        String normalized = trimmed;
        if (!normalized.matches("^[a-zA-Z][a-zA-Z0-9+.-]*://.*")) {
            if (!normalized.contains(".")) {
                return false;
            }
            normalized = "https://" + normalized;
        }
        URI uri;
        try {
            uri = new URI(normalized);
        } catch (URISyntaxException e) {
            return false;
        }
        String scheme = uri.getScheme();
        if (scheme == null || (!"http".equalsIgnoreCase(scheme) && !"https".equalsIgnoreCase(scheme))) {
            return false;
        }
        String host = uri.getHost();
        if (host == null) {
            return false;
        }
        String lowerHost = host.toLowerCase(Locale.ROOT);
        if (lowerHost.startsWith("www.")) {
            lowerHost = lowerHost.substring(4);
        }
        if ("googlevideo.com".equals(lowerHost) || lowerHost.endsWith(".googlevideo.com")) {
            return false;
        }
        return "youtu.be".equals(lowerHost)
                || "youtube.com".equals(lowerHost)
                || lowerHost.endsWith(".youtube.com")
                || "youtube-nocookie.com".equals(lowerHost)
                || lowerHost.endsWith(".youtube-nocookie.com");
    }

    /**
     * Returns true if the input is a YouTube URL or a bare 11-character YouTube video ID.
     */
    public static boolean isYouTubeInput(String input) {
        if (input == null || input.trim().isEmpty()) {
            return false;
        }
        String trimmed = stripSurroundingQuotes(stripInvisibleChars(input).trim());
        if (VIDEO_ID_PATTERN.matcher(trimmed).matches()) {
            return true;
        }
        return isYouTubeUrl(trimmed);
    }

    private static String stripInvisibleChars(String s) {
        // Strip UTF-8 BOM (\uFEFF), zero-width spaces (\u200B-\u200F, \u2060) often present in clipboard/pipes
        return s.replaceAll("[\\uFEFF\\u200B-\\u200F\\u2060]", "");
    }

    private static String stripSurroundingQuotes(String s) {
        if (s.length() >= 2) {
            if ((s.startsWith("\"") && s.endsWith("\"")) || (s.startsWith("'") && s.endsWith("'"))) {
                return s.substring(1, s.length() - 1).trim();
            }
        }
        return s;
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
                if (key.equals(k)) {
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
