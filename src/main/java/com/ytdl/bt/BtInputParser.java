package com.ytdl.bt;

import java.io.File;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Detects and normalizes BitTorrent input sources:
 * <ul>
 *   <li>Magnet URIs ({@code magnet:?xt=urn:btih:...})</li>
 *   <li>Local {@code .torrent} file paths</li>
 *   <li>Remote HTTP/HTTPS {@code .torrent} URLs</li>
 *   <li>Bare 40-char Hex or 32-char Base32 InfoHashes (converted to magnet URIs)</li>
 * </ul>
 */
public final class BtInputParser {

    public enum InputType {
        MAGNET,
        LOCAL_TORRENT,
        REMOTE_TORRENT,
        INFO_HASH
    }

    private static final Pattern HEX_40 = Pattern.compile("^[0-9a-fA-F]{40}$");
    private static final Pattern BASE32_32 = Pattern.compile("^[A-Za-z2-7]{32}$");
    private static final Pattern MAGNET_BTIH = Pattern.compile("(?i)(?:^|[?&])xt=urn:btih:([0-9a-fA-F]{40}|[A-Za-z2-7]{32})");
    private static final Pattern MAGNET_BTMH = Pattern.compile("(?i)(?:^|[?&])xt=urn:btmh:1220([0-9a-fA-F]{64})");
    private static final Pattern MAGNET_DN = Pattern.compile("(?:^|[?&])dn=([^&]+)");

    private BtInputParser() {
    }

    /**
     * Quick check whether a raw user input string should be routed to the BitTorrent engine.
     */
    public static boolean isBtInput(String rawInput) {
        return parseOrNull(rawInput) != null;
    }

    public static ParsedBtInput parse(String rawInput) {
        ParsedBtInput parsed = parseOrNull(rawInput);
        if (parsed == null) {
            throw new IllegalArgumentException("不是有效的 BT 资源输入（支持磁力链接、.torrent 文件/URL 或 InfoHash）: " + rawInput);
        }
        return parsed;
    }

    public static ParsedBtInput parseOrNull(String rawInput) {
        if (rawInput == null) {
            return null;
        }
        String trimmed = stripWrappingQuotes(rawInput.trim());
        if (trimmed.isEmpty()) {
            return null;
        }
        String lower = trimmed.toLowerCase(Locale.ROOT);

        // 1. Magnet URI
        if (lower.startsWith("magnet:?")) {
            String infoHash = extractInfoHashFromMagnet(trimmed);
            String displayName = extractDisplayNameFromMagnet(trimmed);
            return new ParsedBtInput(InputType.MAGNET, trimmed, infoHash, displayName);
        }

        // 2. Remote .torrent URL
        if (lower.startsWith("http://") || lower.startsWith("https://")) {
            if (isRemoteTorrentUrl(trimmed)) {
                String fallbackName = extractFilenameFromUrl(trimmed);
                return new ParsedBtInput(InputType.REMOTE_TORRENT, trimmed, null, fallbackName);
            }
            return null;
        }

        // 3. Bare 40-char Hex or 32-char Base32 InfoHash
        if (HEX_40.matcher(trimmed).matches()) {
            String hex = trimmed.toLowerCase(Locale.ROOT);
            return new ParsedBtInput(InputType.INFO_HASH, "magnet:?xt=urn:btih:" + hex, hex, hex);
        }
        if (BASE32_32.matcher(trimmed).matches()) {
            // Avoid mistaking random 32-char strings with paths or URLs; require uppercase or digits typical of base32 hash
            String hex = base32ToHex(trimmed);
            if (hex != null) {
                return new ParsedBtInput(InputType.INFO_HASH, "magnet:?xt=urn:btih:" + hex, hex, hex);
            }
        }

        // 4. Local .torrent file
        if (lower.endsWith(".torrent")) {
            File file = new File(trimmed);
            int lastSep = Math.max(trimmed.lastIndexOf('/'), trimmed.lastIndexOf('\\'));
            String name = lastSep >= 0 ? trimmed.substring(lastSep + 1) : file.getName();
            if (name.toLowerCase(Locale.ROOT).endsWith(".torrent")) {
                name = name.substring(0, name.length() - ".torrent".length());
            }
            return new ParsedBtInput(InputType.LOCAL_TORRENT, file.getAbsolutePath(), null, name);
        }

        return null;
    }

    /**
     * Parses a file-index selection expression like {@code "0,2-4,7"} into a sorted set of valid indices.
     * Returns empty set when {@code spec} is null/blank (meaning all files).
     */
    public static Set<Integer> parseFileSelectionSpec(String spec, int numFiles) {
        if (spec == null || spec.trim().isEmpty()) {
            return Collections.emptySet();
        }
        String trimmed = spec.trim();
        if ("all".equalsIgnoreCase(trimmed) || "*".equals(trimmed)) {
            return Collections.emptySet();
        }
        Set<Integer> indices = new LinkedHashSet<Integer>();
        String[] tokens = trimmed.split("[,\\s]+");
        for (String token : tokens) {
            if (token.isEmpty()) {
                continue;
            }
            int dash = token.indexOf('-');
            if (dash > 0) {
                int start = parseIndex(token.substring(0, dash), numFiles);
                int end = parseIndex(token.substring(dash + 1), numFiles);
                if (start > end) {
                    throw new IllegalArgumentException("无效的文件范围（起始索引大于结束索引）: " + token);
                }
                for (int i = start; i <= end; i++) {
                    indices.add(i);
                }
            } else {
                indices.add(parseIndex(token, numFiles));
            }
        }
        if (indices.isEmpty()) {
            throw new IllegalArgumentException("文件选择列表不能为空: " + spec);
        }
        return indices;
    }

    /**
     * Formats a set of selected file indices into a compact comma-separated string (e.g. {@code "0,2,3"}).
     */
    public static String formatFileSelectionSpec(Set<Integer> indices) {
        if (indices == null || indices.isEmpty()) {
            return null;
        }
        StringBuilder sb = new StringBuilder();
        for (Integer idx : indices) {
            if (idx == null || idx < 0) {
                continue;
            }
            if (sb.length() > 0) {
                sb.append(',');
            }
            sb.append(idx);
        }
        return sb.length() > 0 ? sb.toString() : null;
    }

    private static int parseIndex(String raw, int numFiles) {
        try {
            int v = Integer.parseInt(raw.trim());
            if (v < 0 || (numFiles > 0 && v >= numFiles)) {
                throw new IllegalArgumentException("文件索引越界: " + v + "（有效范围 0-" + Math.max(0, numFiles - 1) + "）");
            }
            return v;
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("无效的文件编号: " + raw);
        }
    }

    public static String extractInfoHashFromMagnet(String magnetUri) {
        if (magnetUri == null) {
            return null;
        }
        Matcher m1 = MAGNET_BTIH.matcher(magnetUri);
        if (m1.find()) {
            String raw = m1.group(1);
            if (raw.length() == 40) {
                return raw.toLowerCase(Locale.ROOT);
            }
            if (raw.length() == 32) {
                return base32ToHex(raw);
            }
        }
        Matcher m2 = MAGNET_BTMH.matcher(magnetUri);
        if (m2.find()) {
            return m2.group(1).toLowerCase(Locale.ROOT);
        }
        return null;
    }

    public static String extractDisplayNameFromMagnet(String magnetUri) {
        if (magnetUri == null) {
            return null;
        }
        Matcher m = MAGNET_DN.matcher(magnetUri);
        if (m.find()) {
            try {
                String decoded = URLDecoder.decode(m.group(1), StandardCharsets.UTF_8);
                if (!decoded.trim().isEmpty()) {
                    return decoded.trim();
                }
            } catch (Exception ignored) {
                return m.group(1);
            }
        }
        return null;
    }

    /**
     * Converts a 32-character RFC 4648 Base32 SHA-1 info hash into a 40-character lowercase Hex string.
     */
    public static String base32ToHex(String base32) {
        if (base32 == null || base32.length() != 32) {
            return null;
        }
        String upper = base32.toUpperCase(Locale.ROOT);
        byte[] bytes = new byte[20];
        int buffer = 0;
        int bitsLeft = 0;
        int outPos = 0;
        for (int i = 0; i < upper.length(); i++) {
            char c = upper.charAt(i);
            int val;
            if (c >= 'A' && c <= 'Z') {
                val = c - 'A';
            } else if (c >= '2' && c <= '7') {
                val = 26 + (c - '2');
            } else {
                return null;
            }
            buffer = (buffer << 5) | val;
            bitsLeft += 5;
            if (bitsLeft >= 8) {
                bitsLeft -= 8;
                bytes[outPos++] = (byte) ((buffer >> bitsLeft) & 0xFF);
            }
        }
        if (outPos != 20) {
            return null;
        }
        StringBuilder sb = new StringBuilder(40);
        for (byte b : bytes) {
            sb.append(String.format(Locale.ROOT, "%02x", b & 0xFF));
        }
        return sb.toString();
    }

    public static boolean isRemoteTorrentUrl(String url) {
        if (url == null || url.trim().isEmpty()) {
            return false;
        }
        try {
            URI uri = URI.create(url.trim());
            String path = uri.getPath();
            if (path != null && path.toLowerCase(Locale.ROOT).endsWith(".torrent")) {
                return true;
            }
            return false;
        } catch (Exception ignored) {
            // Fallback only when URI parsing fails and there is no query string
            String lower = url.trim().toLowerCase(Locale.ROOT);
            int q = lower.indexOf('?');
            String pathPart = q >= 0 ? lower.substring(0, q) : lower;
            return pathPart.endsWith(".torrent");
        }
    }

    private static String extractFilenameFromUrl(String url) {
        try {
            String path = URI.create(url).getPath();
            if (path != null) {
                int slash = path.lastIndexOf('/');
                String name = slash >= 0 ? path.substring(slash + 1) : path;
                if (!name.isEmpty()) {
                    if (name.toLowerCase(Locale.ROOT).endsWith(".torrent")) {
                        name = name.substring(0, name.length() - ".torrent".length());
                    }
                    return URLDecoder.decode(name, StandardCharsets.UTF_8);
                }
            }
        } catch (Exception ignored) {
        }
        return "Torrent";
    }

    private static String stripWrappingQuotes(String s) {
        if (s.length() >= 2) {
            if ((s.startsWith("\"") && s.endsWith("\"")) || (s.startsWith("'") && s.endsWith("'"))) {
                return s.substring(1, s.length() - 1).trim();
            }
        }
        return s;
    }

    public static final class ParsedBtInput {
        private final InputType type;
        private final String normalizedInput;
        private final String infoHash;
        private final String displayName;

        public ParsedBtInput(InputType type, String normalizedInput, String infoHash, String displayName) {
            this.type = type;
            this.normalizedInput = normalizedInput;
            this.infoHash = infoHash;
            this.displayName = displayName;
        }

        public InputType getType() {
            return type;
        }

        public String getNormalizedInput() {
            return normalizedInput;
        }

        public String getInfoHash() {
            return infoHash;
        }

        public String getDisplayName() {
            return displayName;
        }
    }
}
