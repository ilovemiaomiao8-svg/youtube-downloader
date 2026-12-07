package com.ytdl.util;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;

/**
 * Sanitizes arbitrary video titles into safe filenames across Windows, macOS, and Linux.
 */
public final class FilenameSanitizer {

    private static final int MAX_LENGTH = 120;

    private static final Set<String> WINDOWS_RESERVED = new HashSet<String>(Arrays.asList(
            "CON", "PRN", "AUX", "NUL",
            "COM1", "COM2", "COM3", "COM4", "COM5", "COM6", "COM7", "COM8", "COM9",
            "LPT1", "LPT2", "LPT3", "LPT4", "LPT5", "LPT6", "LPT7", "LPT8", "LPT9"
    ));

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

        StringBuilder sb = new StringBuilder(rawTitle.length());
        for (int i = 0; i < rawTitle.length(); i++) {
            char c = rawTitle.charAt(i);
            if (c < 0x20 || c == 0x7F) {
                sb.append(' ');
            } else if (c == '\\' || c == '/' || c == ':' || c == '*'
                    || c == '?' || c == '"' || c == '<' || c == '>' || c == '|') {
                sb.append('_');
            } else {
                sb.append(c);
            }
        }

        // Collapse whitespace and trim leading/trailing spaces and trailing dots (forbidden on Windows)
        String cleaned = sb.toString().replaceAll("\\s+", " ").trim();
        while (cleaned.endsWith(".") || cleaned.endsWith(" ")) {
            cleaned = cleaned.substring(0, cleaned.length() - 1);
        }
        while (cleaned.startsWith(".")) {
            cleaned = cleaned.substring(1).trim();
        }

        if (cleaned.isEmpty()) {
            return safeFallback;
        }

        // Truncate safely without breaking Unicode surrogate pairs
        if (cleaned.length() > MAX_LENGTH) {
            int cut = MAX_LENGTH;
            if (Character.isHighSurrogate(cleaned.charAt(cut - 1))) {
                cut--;
            }
            cleaned = cleaned.substring(0, cut).trim();
            while (cleaned.endsWith(".")) {
                cleaned = cleaned.substring(0, cleaned.length() - 1).trim();
            }
        }

        if (cleaned.isEmpty()) {
            return safeFallback;
        }

        // Avoid Windows reserved device names (e.g. CON, NUL, COM1)
        String upper = cleaned.toUpperCase();
        int dotIdx = upper.indexOf('.');
        String stem = (dotIdx >= 0) ? upper.substring(0, dotIdx) : upper;
        if (WINDOWS_RESERVED.contains(stem)) {
            cleaned = "_" + cleaned;
        }

        return cleaned;
    }
}
