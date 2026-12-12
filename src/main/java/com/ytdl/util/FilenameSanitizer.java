package com.ytdl.util;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Sanitizes arbitrary video titles and remote download filenames into safe filenames
 * across Windows, macOS, and Linux, including path traversal, Unicode BiDi/RTLO spoofing,
 * Windows reserved device names (including superscript COM/LPT variants), and MAX_PATH budgets.
 */
public final class FilenameSanitizer {

    private static final int MAX_LENGTH = 120;
    public static final int DEFAULT_MAX_FILENAME_LENGTH = 180;
    public static final int MAX_UTF8_COMPONENT_BYTES = 255;
    /** Synology encrypted shared folder (eCryptfs) filename hard limit in UTF-8 bytes. */
    public static final int MAX_SYNOLOGY_ECRYPTFS_BYTES = 143;
    public static final int WINDOWS_MAX_PATH_BUDGET = 259;
    /** Reserve space for ".part.meta.tmp" (14 chars) appended to the final filename. */
    public static final int TEMP_SUFFIX_RESERVE = 14;
    private static final int MAX_SINGLE_EXTENSION_CHARS = 16;

    private static final Set<String> WINDOWS_RESERVED = new HashSet<String>(Arrays.asList(
            "CON", "PRN", "AUX", "NUL",
            "COM1", "COM2", "COM3", "COM4", "COM5", "COM6", "COM7", "COM8", "COM9",
            "COM\u00B9", "COM\u00B2", "COM\u00B3",
            "LPT1", "LPT2", "LPT3", "LPT4", "LPT5", "LPT6", "LPT7", "LPT8", "LPT9",
            "LPT\u00B9", "LPT\u00B2", "LPT\u00B3"
    ));

    private static final String[] COMPOUND_EXTENSIONS = {
            ".tar.gz", ".tar.bz2", ".tar.xz", ".tar.zst", ".tar.lz4", ".user.js", ".d.ts"
    };

    private FilenameSanitizer() {
    }

    /**
     * Converts a raw video title into a safe base filename (without extension).
     */
    public static String sanitize(String rawTitle, String fallback) {
        String safeFallback = (fallback == null || fallback.trim().isEmpty()) ? "video" : fallback.trim();
        if (rawTitle == null || rawTitle.trim().isEmpty()) {
            return safeFallback;
        }

        String cleaned = cleanCoreCharacters(rawTitle);
        cleaned = stripLeadingDotsAndTrim(cleaned);
        if (cleaned.isEmpty()) {
            return safeFallback;
        }

        cleaned = truncateCharsWithoutBreakingSurrogates(cleaned, MAX_LENGTH);
        cleaned = trimTrailingDotsAndSpaces(cleaned);
        if (cleaned.isEmpty()) {
            return safeFallback;
        }

        cleaned = guardWindowsReservedName(cleaned);
        return cleaned;
    }

    /**
     * Sanitizes a remote filename while preserving single or compound extensions, stripping path
     * components (both '/' and '\'), neutralizing BiDi/RTLO spoofing and Windows reserved names,
     * and respecting the dynamic MAX_PATH budget when running on Windows.
     */
    public static String sanitizePreservingExtension(String rawFilename, Path downloadDir, String fallback) {
        return sanitizePreservingExtension(rawFilename, downloadDir, fallback, isWindows());
    }

    /**
     * Sanitizes a remote filename with explicit control over Windows MAX_PATH budgeting.
     */
    public static String sanitizePreservingExtension(String rawFilename,
                                                     Path downloadDir,
                                                     String fallback,
                                                     boolean enforceWindowsPathBudget) {
        return sanitizePreservingExtension(rawFilename, downloadDir, fallback,
                enforceWindowsPathBudget, MAX_UTF8_COMPONENT_BYTES);
    }

    /**
     * Sanitizes a remote filename with explicit control over Windows MAX_PATH budgeting and
     * maximum UTF-8 component byte length (e.g. 255 for ext4/Btrfs or 143 for Synology eCryptfs).
     */
    public static String sanitizePreservingExtension(String rawFilename,
                                                     Path downloadDir,
                                                     String fallback,
                                                     boolean enforceWindowsPathBudget,
                                                     int maxUtf8ComponentBytes) {
        int componentByteLimit = Math.max(32, Math.min(MAX_UTF8_COMPONENT_BYTES, maxUtf8ComponentBytes));
        String safeFallback = (fallback == null || fallback.trim().isEmpty()) ? "download" : fallback.trim();
        String baseInput = extractCrossPlatformBasename(rawFilename);
        if (baseInput == null || baseInput.isEmpty() || ".".equals(baseInput) || "..".equals(baseInput)) {
            baseInput = extractCrossPlatformBasename(safeFallback);
            if (baseInput == null || baseInput.isEmpty() || ".".equals(baseInput) || "..".equals(baseInput)) {
                baseInput = "download";
            }
        }

        String cleaned = cleanCoreCharacters(baseInput);
        cleaned = stripLeadingDotsAndTrim(cleaned);
        if (cleaned.isEmpty() || ".".equals(cleaned) || "..".equals(cleaned)) {
            cleaned = cleanCoreCharacters(safeFallback);
            cleaned = stripLeadingDotsAndTrim(cleaned);
            if (cleaned.isEmpty() || ".".equals(cleaned) || "..".equals(cleaned)) {
                cleaned = "download";
            }
        }

        SplitName split = splitStemAndExtension(cleaned);
        String stem = trimTrailingDotsAndSpaces(split.stem);
        String ext = split.extension;
        if (stem.isEmpty()) {
            stem = "download";
        }
        stem = guardWindowsReservedName(stem);

        int maxNameChars = DEFAULT_MAX_FILENAME_LENGTH;
        if (enforceWindowsPathBudget && downloadDir != null) {
            int dirLen = downloadDir.toAbsolutePath().normalize().toString().length();
            int budget = WINDOWS_MAX_PATH_BUDGET - dirLen - 1 - TEMP_SUFFIX_RESERVE;
            maxNameChars = Math.min(DEFAULT_MAX_FILENAME_LENGTH, budget);
        }

        if (maxNameChars < 16) {
            String shortHash = "dl_" + shortSha256Hex(rawFilename != null ? rawFilename : cleaned);
            String candidate = shortHash + ext;
            if (candidate.length() > Math.max(11, maxNameChars)) {
                candidate = shortHash;
            }
            return candidate;
        }

        // Ensure extension itself leaves room for stem
        if (ext.length() >= maxNameChars - 1 || utf8Length(ext) >= componentByteLimit - 4) {
            ext = "";
        }

        int maxStemChars = Math.max(1, maxNameChars - ext.length());
        int maxStemUtf8Bytes = Math.max(1, componentByteLimit - utf8Length(ext));

        stem = truncateStem(stem, maxStemChars, maxStemUtf8Bytes);
        stem = trimTrailingDotsAndSpaces(stem);
        if (stem.isEmpty()) {
            stem = "dl_" + shortSha256Hex(rawFilename != null ? rawFilename : cleaned);
            stem = truncateStem(stem, maxStemChars, maxStemUtf8Bytes);
        }

        // Re-check reserved device names in case truncation exposed e.g. "CON"
        if (isWindowsReservedStem(stem)) {
            stem = "_" + stem;
            stem = truncateStem(stem, maxStemChars, maxStemUtf8Bytes);
            stem = trimTrailingDotsAndSpaces(stem);
        }

        String result = stem + ext;
        if (result.isEmpty() || ".".equals(result) || "..".equals(result)) {
            return "download";
        }
        return result;
    }

    /**
     * Returns {@code true} if the entry name is a Synology DSM or OS internal metadata folder/file
     * that should be ignored during NAS directory walks and conflict scans.
     */
    public static boolean isSynologySystemEntry(String name) {
        if (name == null || name.isEmpty()) {
            return false;
        }
        String lower = name.toLowerCase(Locale.ROOT);
        return "@eadir".equals(lower)
                || "#recycle".equals(lower)
                || "#snapshot".equals(lower)
                || ".ds_store".equals(lower)
                || "thumbs.db".equals(lower);
    }

    /**
     * Sanitizes every path segment of a multi-file relative path (e.g. BitTorrent torrent entry)
     * for safe writing onto SMB/Synology NAS shares: applies NFC normalization, strips traversal
     * segments, neutralizes Synology reserved names ({@code @eaDir}, {@code #recycle}), and enforces
     * 143-byte (eCryptfs) or 255-byte component limits.
     */
    public static List<String> sanitizeRelativePathSegmentsForNas(String relativePath, boolean encryptedShareMode) {
        List<String> segments = new ArrayList<String>();
        if (relativePath == null || relativePath.trim().isEmpty()) {
            return segments;
        }
        int byteLimit = encryptedShareMode ? MAX_SYNOLOGY_ECRYPTFS_BYTES : MAX_UTF8_COMPONENT_BYTES;
        String[] rawParts = relativePath.replace('\\', '/').split("/");
        for (int i = 0; i < rawParts.length; i++) {
            String part = rawParts[i];
            if (part == null || part.trim().isEmpty() || ".".equals(part.trim()) || "..".equals(part.trim())) {
                continue;
            }
            boolean isLast = (i == rawParts.length - 1);
            String safe;
            if (isLast) {
                safe = sanitizePreservingExtension(part, null, "file", false, byteLimit);
            } else {
                String cleaned = cleanCoreCharacters(part);
                cleaned = stripLeadingDotsAndTrim(cleaned);
                if (cleaned.isEmpty() || ".".equals(cleaned) || "..".equals(cleaned)) {
                    cleaned = "dir";
                }
                cleaned = guardWindowsReservedName(cleaned);
                cleaned = truncateStem(cleaned, DEFAULT_MAX_FILENAME_LENGTH, byteLimit);
                cleaned = trimTrailingDotsAndSpaces(cleaned);
                safe = cleaned.isEmpty() ? "dir" : cleaned;
            }
            if (isSynologySystemEntry(safe)) {
                safe = "_" + safe;
            }
            segments.add(safe);
        }
        return segments;
    }

    /**
     * Resolves a safe child Path directly inside downloadDir, enforcing a strict path containment
     * check to prevent path traversal.
     */
    public static Path resolveSafeChildPath(Path downloadDir, String rawFilename, String fallback) {
        return resolveSafeChildPath(downloadDir, rawFilename, fallback, isWindows());
    }

    /**
     * Resolves a safe child Path directly inside downloadDir with explicit Windows budget toggle.
     */
    public static Path resolveSafeChildPath(Path downloadDir,
                                            String rawFilename,
                                            String fallback,
                                            boolean enforceWindowsPathBudget) {
        if (downloadDir == null) {
            throw new IllegalArgumentException("downloadDir cannot be null");
        }
        Path baseDir = downloadDir.toAbsolutePath().normalize();
        String safeName = sanitizePreservingExtension(rawFilename, baseDir, fallback, enforceWindowsPathBudget);
        Path resolved = baseDir.resolve(safeName).normalize();
        if (!resolved.startsWith(baseDir) || !baseDir.equals(resolved.getParent())) {
            throw new SecurityException("Blocked path traversal for filename: " + rawFilename);
        }
        return resolved;
    }

    /**
     * Extracts the last non-empty path segment across both POSIX ('/') and Windows ('\') separators,
     * stripping NULs, BiDi/zero-width spoof chars, and Windows drive prefixes.
     */
    static String extractCrossPlatformBasename(String raw) {
        if (raw == null) {
            return null;
        }
        String stripped = stripDangerousUnicodeAndNulls(raw).trim();
        if (stripped.isEmpty()) {
            return "";
        }

        // Split by both '/' and '\' regardless of host OS
        String[] segments = stripped.split("[/\\\\]+");
        String candidate = "";
        for (int i = segments.length - 1; i >= 0; i--) {
            String seg = segments[i].trim();
            if (!seg.isEmpty()) {
                candidate = seg;
                break;
            }
        }
        // Strip leading Windows drive letter prefix like "C:" if no slash followed it (e.g. "C:evil.exe")
        if (candidate.length() >= 2 && Character.isLetter(candidate.charAt(0)) && candidate.charAt(1) == ':') {
            candidate = candidate.substring(2).trim();
        }
        return candidate;
    }

    private static String cleanCoreCharacters(String raw) {
        String normalized = Normalizer.normalize(raw, Normalizer.Form.NFC);
        String stripped = stripDangerousUnicodeAndNulls(normalized);
        StringBuilder sb = new StringBuilder(stripped.length());
        for (int i = 0; i < stripped.length(); i++) {
            char c = stripped.charAt(i);
            if (c < 0x20 || c == 0x7F) {
                sb.append(' ');
            } else if (c == '\\' || c == '/' || c == ':' || c == '*'
                    || c == '?' || c == '"' || c == '<' || c == '>' || c == '|') {
                sb.append('_');
            } else {
                sb.append(c);
            }
        }
        return sb.toString().replaceAll("\\s+", " ").trim();
    }

    private static String stripDangerousUnicodeAndNulls(String raw) {
        StringBuilder sb = new StringBuilder(raw.length());
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (c == '\0' || isBidiOrZeroWidthChar(c)) {
                continue;
            }
            sb.append(c);
        }
        return sb.toString();
    }

    private static boolean isBidiOrZeroWidthChar(char c) {
        return (c >= '\u202A' && c <= '\u202E') // LRE, RLE, PDF, LRO, RLO (RTLO)
                || (c >= '\u2066' && c <= '\u2069') // LRI, RLI, FSI, PDI
                || c == '\u061C' // ALM
                || c == '\u200E' // LRM
                || c == '\u200F' // RLM
                || (c >= '\u200B' && c <= '\u200D') // ZWSP, ZWNJ, ZWJ
                || c == '\uFEFF'; // BOM / ZWNBSP
    }

    private static String stripLeadingDotsAndTrim(String s) {
        String cleaned = trimTrailingDotsAndSpaces(s);
        while (cleaned.startsWith(".")) {
            cleaned = cleaned.substring(1).trim();
        }
        return trimTrailingDotsAndSpaces(cleaned);
    }

    private static String trimTrailingDotsAndSpaces(String s) {
        if (s == null) {
            return "";
        }
        int end = s.length();
        while (end > 0) {
            char c = s.charAt(end - 1);
            if (c == '.' || c == ' ') {
                end--;
            } else {
                break;
            }
        }
        return s.substring(0, end).trim();
    }

    private static SplitName splitStemAndExtension(String filename) {
        String lower = filename.toLowerCase(Locale.ROOT);
        for (String compound : COMPOUND_EXTENSIONS) {
            if (lower.endsWith(compound) && filename.length() > compound.length()) {
                int cut = filename.length() - compound.length();
                return new SplitName(filename.substring(0, cut), filename.substring(cut));
            }
        }
        int lastDot = filename.lastIndexOf('.');
        if (lastDot > 0 && lastDot < filename.length() - 1) {
            String extPart = filename.substring(lastDot);
            if (extPart.length() <= MAX_SINGLE_EXTENSION_CHARS + 1 && isValidExtension(extPart)) {
                return new SplitName(filename.substring(0, lastDot), extPart);
            }
        }
        return new SplitName(filename, "");
    }

    private static boolean isValidExtension(String extWithDot) {
        for (int i = 1; i < extWithDot.length(); i++) {
            char c = extWithDot.charAt(i);
            boolean ok = (c >= 'a' && c <= 'z')
                    || (c >= 'A' && c <= 'Z')
                    || (c >= '0' && c <= '9')
                    || c == '_' || c == '-';
            if (!ok) {
                return false;
            }
        }
        return true;
    }

    private static String guardWindowsReservedName(String name) {
        if (isWindowsReservedStem(name)) {
            return "_" + name;
        }
        return name;
    }

    private static boolean isWindowsReservedStem(String name) {
        int dotIdx = name.indexOf('.');
        String firstPart = (dotIdx >= 0 ? name.substring(0, dotIdx) : name).trim();
        return WINDOWS_RESERVED.contains(firstPart.toUpperCase(Locale.ROOT));
    }

    private static String truncateStem(String stem, int maxChars, int maxUtf8Bytes) {
        String truncated = truncateCharsWithoutBreakingSurrogates(stem, maxChars);
        if (utf8Length(truncated) <= maxUtf8Bytes) {
            return truncated;
        }
        StringBuilder sb = new StringBuilder(truncated.length());
        int bytes = 0;
        for (int i = 0; i < truncated.length(); ) {
            int cp = truncated.codePointAt(i);
            int charCount = Character.charCount(cp);
            int cpBytes = utf8CodePointLength(cp);
            if (bytes + cpBytes > maxUtf8Bytes) {
                break;
            }
            sb.appendCodePoint(cp);
            bytes += cpBytes;
            i += charCount;
        }
        return sb.toString();
    }

    private static String truncateCharsWithoutBreakingSurrogates(String s, int maxChars) {
        if (s.length() <= maxChars) {
            return s;
        }
        int cut = Math.max(0, maxChars);
        if (cut > 0 && Character.isHighSurrogate(s.charAt(cut - 1))) {
            cut--;
        }
        return s.substring(0, cut);
    }

    private static int utf8Length(String s) {
        return s.getBytes(StandardCharsets.UTF_8).length;
    }

    private static int utf8CodePointLength(int cp) {
        if (cp <= 0x7F) {
            return 1;
        }
        if (cp <= 0x7FF) {
            return 2;
        }
        if (cp <= 0xFFFF) {
            return 3;
        }
        return 4;
    }

    private static String shortSha256Hex(String input) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] digest = md.digest(input.getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder(8);
            for (int i = 0; i < 4; i++) {
                int b = digest[i] & 0xFF;
                if (b < 16) {
                    hex.append('0');
                }
                hex.append(Integer.toHexString(b));
            }
            return hex.toString();
        } catch (NoSuchAlgorithmException e) {
            return Integer.toHexString(input.hashCode());
        }
    }

    private static boolean isWindows() {
        return System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");
    }

    private static final class SplitName {
        final String stem;
        final String extension;

        SplitName(String stem, String extension) {
            this.stem = stem;
            this.extension = extension;
        }
    }
}
