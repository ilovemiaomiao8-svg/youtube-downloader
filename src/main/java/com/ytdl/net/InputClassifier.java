package com.ytdl.net;

import com.ytdl.bilibili.BilibiliUrlParser;
import com.ytdl.bt.BtInputParser;
import com.ytdl.youtube.UrlParser;

import java.io.File;
import java.net.URI;
import java.net.URISyntaxException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Unified smart input router that classifies user input across all supported download modes:
 * BitTorrent, Bilibili, YouTube, generic HTTP/HTTPS direct files, and batch list files.
 *
 * <p>Priority order (when {@code forceDirect == false}):
 * <ol>
 *   <li>{@code magnet:?} -> {@link InputType#BITTORRENT}</li>
 *   <li>Local {@code .torrent} file path -> {@link InputType#BITTORRENT};
 *       existing local {@code .txt} file -> {@link InputType#BATCH_LIST}</li>
 *   <li>HTTP/HTTPS URL (including schemeless {@code domain.tld/path} normalized to {@code https://}):
 *     <ul>
 *       <li>Bilibili page domains ({@code bilibili.com}, {@code b23.tv}, {@code bili2233.cn};
 *           excluding CDN {@code bilivideo.com}) -> {@link InputType#BILIBILI}</li>
 *       <li>YouTube page domains ({@code youtube.com}, {@code youtu.be}, {@code youtube-nocookie.com};
 *           excluding CDN {@code googlevideo.com}) -> {@link InputType#YOUTUBE}</li>
 *       <li>URL path ending with {@code .torrent} -> {@link InputType#BITTORRENT}</li>
 *       <li>Any other valid HTTP/HTTPS URL -> {@link InputType#DIRECT_HTTP}</li>
 *     </ul>
 *   </li>
 *   <li>Bare identifiers (no slash and no dot):
 *     <ul>
 *       <li>40-char Hex / 32-char Base32 InfoHash -> {@link InputType#BITTORRENT}</li>
 *       <li>{@code BV...} / {@code av...} -> {@link InputType#BILIBILI}</li>
 *       <li>11-char YouTube ID -> {@link InputType#YOUTUBE}</li>
 *     </ul>
 *   </li>
 * </ol>
 */
public final class InputClassifier {

    private static final Pattern SCHEME_PATTERN = Pattern.compile("^[a-zA-Z][a-zA-Z0-9+.-]*://.*");
    private static final Pattern HOST_ONLY_PATTERN = Pattern.compile(
            "^(?:localhost|(?:[a-zA-Z0-9-]+\\.)+[a-zA-Z]{2,}|(?:\\d{1,3}\\.){3}\\d{1,3})(?::\\d{1,5})?$");
    private static final Pattern BARE_HTTP_URL_PATTERN = Pattern.compile(
            "^(?:"
                    + "www\\.(?:[a-zA-Z0-9-]+\\.)+[a-zA-Z]{2,}(?::\\d{1,5})?(?:/.*|\\?.*|#.*)?"
                    + "|(?:localhost|(?:[a-zA-Z0-9-]+\\.)+[a-zA-Z]{2,}|(?:\\d{1,3}\\.){3}\\d{1,3}):\\d{1,5}(?:/.*|\\?.*|#.*)?"
                    + "|(?:localhost|(?:[a-zA-Z0-9-]+\\.)+[a-zA-Z]{2,}|(?:\\d{1,3}\\.){3}\\d{1,3})/.*$"
                    + ")$");

    public enum InputType {
        BITTORRENT,
        BILIBILI,
        YOUTUBE,
        HLS_STREAM,
        DIRECT_HTTP,
        BATCH_LIST,
        UNKNOWN
    }

    public static final class Result {
        private final InputType type;
        private final String normalizedInput;
        private final String reason;

        public Result(InputType type, String normalizedInput, String reason) {
            this.type = type;
            this.normalizedInput = normalizedInput;
            this.reason = reason;
        }

        public InputType getType() {
            return type;
        }

        public String getNormalizedInput() {
            return normalizedInput;
        }

        public String getReason() {
            return reason;
        }

        @Override
        public String toString() {
            return "Result{type=" + type + ", normalizedInput='" + normalizedInput + "', reason='" + reason + "'}";
        }
    }

    private InputClassifier() {
    }

    public static Result classify(String rawInput) {
        return classify(rawInput, false);
    }

    public static Result classify(String rawInput, boolean forceDirect) {
        if (rawInput == null) {
            return new Result(InputType.UNKNOWN, "", "empty input");
        }
        String cleaned = cleanInput(rawInput);
        if (cleaned.isEmpty()) {
            return new Result(InputType.UNKNOWN, "", "empty input");
        }

        // [0] Explicit --direct override: bypass site extractors & BT URL heuristics
        if (forceDirect) {
            String candidate = normalizeHttpCandidate(cleaned);
            if (candidate != null && isValidHttpUri(candidate)) {
                return new Result(InputType.DIRECT_HTTP, candidate, "forced direct HTTP download");
            }
            return new Result(InputType.UNKNOWN, cleaned, "direct mode requires a valid HTTP/HTTPS URL");
        }

        String lower = cleaned.toLowerCase(Locale.ROOT);

        // [1] Magnet URI
        if (lower.startsWith("magnet:?")) {
            return new Result(InputType.BITTORRENT, cleaned, "magnet URI");
        }

        // [2] Local file paths (non-URL): .torrent or existing .txt batch list
        if (!lower.startsWith("http://") && !lower.startsWith("https://")) {
            if (lower.endsWith(".torrent") && !looksLikeRemoteDomainTorrent(cleaned)) {
                return new Result(InputType.BITTORRENT, cleaned, "local .torrent file");
            }
            if (lower.endsWith(".txt")) {
                File f = new File(cleaned);
                if (f.isFile()) {
                    return new Result(InputType.BATCH_LIST, f.getAbsolutePath(), "existing local .txt batch file");
                }
            }
        }

        // [3] HTTP/HTTPS URLs (or schemeless domain.tld/path)
        String httpCandidate = normalizeHttpCandidate(cleaned);
        if (httpCandidate != null && isValidHttpUri(httpCandidate)) {
            URI uri = tryCreateHttpUri(httpCandidate);
            String host = uri != null ? uri.getHost() : null;
            if (host != null) {
                String lowerHost = host.toLowerCase(Locale.ROOT);
                // Explicitly route media CDN hosts to DIRECT_HTTP
                if (isMediaCdnHost(lowerHost)) {
                    return new Result(InputType.DIRECT_HTTP, httpCandidate, "media CDN direct URL");
                }
                if (BilibiliUrlParser.isBilibiliInput(httpCandidate)) {
                    return new Result(InputType.BILIBILI, httpCandidate, "Bilibili URL");
                }
                if (UrlParser.isYouTubeUrl(httpCandidate)) {
                    return new Result(InputType.YOUTUBE, httpCandidate, "YouTube URL");
                }
                if (BtInputParser.isRemoteTorrentUrl(httpCandidate)) {
                    return new Result(InputType.BITTORRENT, httpCandidate, "remote .torrent URL");
                }
                if (isHlsStreamUrl(uri)) {
                    return new Result(InputType.HLS_STREAM, httpCandidate, "HLS M3U8 stream URL");
                }
                return new Result(InputType.DIRECT_HTTP, httpCandidate, "generic HTTP/HTTPS URL");
            }
        }

        // [4] Bare identifiers (no slash and no dot, and no scheme)
        if (!cleaned.contains("/") && !cleaned.contains("\\") && !cleaned.contains(".") && !cleaned.contains(":")) {
            if (BtInputParser.isBtInput(cleaned)) {
                return new Result(InputType.BITTORRENT, cleaned, "bare BitTorrent InfoHash");
            }
            if (BilibiliUrlParser.isBilibiliInput(cleaned)) {
                return new Result(InputType.BILIBILI, cleaned, "bare Bilibili ID");
            }
            if (UrlParser.isValidVideoId(cleaned)) {
                return new Result(InputType.YOUTUBE, cleaned, "bare YouTube video ID");
            }
        }

        return new Result(InputType.UNKNOWN, cleaned, "unrecognized input");
    }

    /**
     * Classifies a batch of raw lines (e.g. from a {@code .txt} file or clipboard paste),
     * ignoring blank lines and {@code #}-prefixed comments, and deduplicating normalized inputs
     * while preserving order.
     */
    public static List<Result> classifyBatchLines(Collection<String> rawLines, boolean forceDirect) {
        List<Result> results = new ArrayList<Result>();
        if (rawLines == null || rawLines.isEmpty()) {
            return results;
        }
        Set<String> seen = new LinkedHashSet<String>();
        for (String line : rawLines) {
            if (line == null) {
                continue;
            }
            String trimmed = line.replaceAll("[\\uFEFF\\u200B-\\u200F\\u2060]", "").trim();
            if (trimmed.isEmpty() || trimmed.startsWith("#")) {
                continue;
            }
            Result r = classify(trimmed, forceDirect);
            String dedupeKey = r.getType().name() + ":" + r.getNormalizedInput();
            if (seen.add(dedupeKey)) {
                results.add(r);
            }
        }
        return results;
    }

    /**
     * Splits multi-line text on line breaks and classifies each non-empty, non-comment line.
     */
    public static List<Result> classifyBatchText(String multilineText, boolean forceDirect) {
        if (multilineText == null || multilineText.isEmpty()) {
            return new ArrayList<Result>();
        }
        String[] lines = multilineText.split("\\r?\\n");
        return classifyBatchLines(Arrays.asList(lines), forceDirect);
    }

    /**
     * Returns {@code true} if the raw text contains line breaks and at least 2 non-empty,
     * non-comment entries suitable for batch import.
     */
    public static boolean isMultiLineBatch(String rawText) {
        if (rawText == null || (rawText.indexOf('\n') < 0 && rawText.indexOf('\r') < 0)) {
            return false;
        }
        int count = 0;
        for (String line : rawText.split("\\r?\\n")) {
            String trimmed = line.replaceAll("[\\uFEFF\\u200B-\\u200F\\u2060]", "").trim();
            if (!trimmed.isEmpty() && !trimmed.startsWith("#")) {
                count++;
                if (count >= 2) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * Strips BOM, zero-width characters, surrounding whitespace, and paired single/double quotes.
     */
    public static String cleanInput(String rawInput) {
        if (rawInput == null) {
            return "";
        }
        String s = rawInput.replaceAll("[\\uFEFF\\u200B-\\u200F\\u2060]", "").trim();
        if (s.length() >= 2) {
            if ((s.startsWith("\"") && s.endsWith("\"")) || (s.startsWith("'") && s.endsWith("'"))) {
                s = s.substring(1, s.length() - 1).trim();
            }
        }
        return s;
    }

    private static boolean looksLikeRemoteDomainTorrent(String cleaned) {
        if (cleaned.contains("\\") || cleaned.startsWith("/") || cleaned.startsWith(".")) {
            return false;
        }
        if (cleaned.length() >= 2 && Character.isLetter(cleaned.charAt(0)) && cleaned.charAt(1) == ':') {
            return false; // Windows drive path e.g. C:/foo.torrent
        }
        // Only treat as remote domain if it has a path separator after a domain-like host
        int slash = cleaned.indexOf('/');
        if (slash <= 0) {
            return false;
        }
        String hostPart = cleaned.substring(0, slash);
        return HOST_ONLY_PATTERN.matcher(hostPart).matches() && !new File(cleaned).exists();
    }

    private static String normalizeHttpCandidate(String cleaned) {
        String lower = cleaned.toLowerCase(Locale.ROOT);
        if (lower.startsWith("http://") || lower.startsWith("https://")) {
            return cleaned;
        }
        // Reject other explicit schemes (ftp://, file://, javascript:, data:, etc.)
        if (SCHEME_PATTERN.matcher(cleaned).matches()) {
            return null;
        }
        // Reject Windows drive paths (C:\...) or Unix absolute paths (/...)
        if (cleaned.contains("\\") || cleaned.startsWith("/") || cleaned.startsWith(".")) {
            return null;
        }
        if (cleaned.length() >= 2 && Character.isLetter(cleaned.charAt(0)) && cleaned.charAt(1) == ':') {
            return null;
        }
        // Allow schemeless URLs like "example.com/file.zip", "youtu.be/abc12345678", "localhost:8080/a.bin"
        if (BARE_HTTP_URL_PATTERN.matcher(cleaned).matches()) {
            if (lower.startsWith("localhost") || lower.matches("^(?:\\d{1,3}\\.){3}\\d{1,3}[:/].*")) {
                return "http://" + cleaned;
            }
            return "https://" + cleaned;
        }
        return null;
    }

    private static boolean isValidHttpUri(String candidate) {
        return tryCreateHttpUri(candidate) != null;
    }

    private static URI tryCreateHttpUri(String candidate) {
        if (candidate == null || candidate.isEmpty()) {
            return null;
        }
        // Reject whitespace in URLs
        for (int i = 0; i < candidate.length(); i++) {
            if (Character.isWhitespace(candidate.charAt(i))) {
                return null;
            }
        }
        try {
            URI uri = new URI(candidate);
            String scheme = uri.getScheme();
            if (scheme == null || (!"http".equalsIgnoreCase(scheme) && !"https".equalsIgnoreCase(scheme))) {
                return null;
            }
            String host = uri.getHost();
            if (host == null || host.isEmpty()) {
                return null;
            }
            return uri;
        } catch (URISyntaxException e) {
            return null;
        }
    }

    private static boolean isHlsStreamUrl(URI uri) {
        if (uri == null) {
            return false;
        }
        String path = uri.getPath();
        if (path != null && path.toLowerCase(Locale.ROOT).endsWith(".m3u8")) {
            return true;
        }
        String query = uri.getQuery();
        return query != null && query.toLowerCase(Locale.ROOT).contains(".m3u8");
    }

    /**
     * Returns true if {@code rawUrl} belongs to a well-known external video/audio platform
     * supported by optional managed {@code yt-dlp} (e.g. X/Twitter, TikTok, Douyin, Instagram,
     * Twitch, Vimeo, SoundCloud, Reddit, Facebook, Dailymotion, NicoVideo).
     */
    public static boolean isExternalMediaSiteUrl(String rawUrl) {
        if (rawUrl == null || rawUrl.trim().isEmpty()) {
            return false;
        }
        URI uri = tryCreateHttpUri(rawUrl.trim());
        if (uri == null || uri.getHost() == null) {
            return false;
        }
        String h = uri.getHost().toLowerCase(Locale.ROOT);
        return matchesDomain(h, "twitter.com")
                || matchesDomain(h, "x.com")
                || matchesDomain(h, "tiktok.com")
                || matchesDomain(h, "douyin.com")
                || matchesDomain(h, "iesdouyin.com")
                || matchesDomain(h, "instagram.com")
                || matchesDomain(h, "twitch.tv")
                || matchesDomain(h, "vimeo.com")
                || matchesDomain(h, "dailymotion.com")
                || matchesDomain(h, "nicovideo.jp")
                || matchesDomain(h, "soundcloud.com")
                || matchesDomain(h, "reddit.com")
                || matchesDomain(h, "facebook.com")
                || matchesDomain(h, "fb.watch")
                || matchesDomain(h, "xiaohongshu.com")
                || matchesDomain(h, "weibo.com");
    }

    private static boolean matchesDomain(String host, String root) {
        return host.equals(root) || host.endsWith("." + root);
    }

    private static boolean isMediaCdnHost(String lowerHost) {
        return "googlevideo.com".equals(lowerHost)
                || lowerHost.endsWith(".googlevideo.com")
                || "bilivideo.com".equals(lowerHost)
                || lowerHost.endsWith(".bilivideo.com")
                || "bilivideo.cn".equals(lowerHost)
                || lowerHost.endsWith(".bilivideo.cn")
                || "akamaized.net".equals(lowerHost);
    }
}
