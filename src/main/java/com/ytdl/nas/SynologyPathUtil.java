package com.ytdl.nas;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * Normalizes remote Synology paths across DSM File Station (leading slash required, e.g.
 * {@code /downloads/movies}), Download Station (leading slash forbidden, e.g.
 * {@code downloads/movies}), and WebDAV (RFC 3986 percent-encoded path segments).
 */
public final class SynologyPathUtil {

    private SynologyPathUtil() {
    }

    /**
     * Normalizes an arbitrary path into canonical File Station format: forward slashes, collapsed
     * duplicates, no trailing slash (except root {@code /}), guaranteed leading {@code /}, and
     * rejects {@code ..} traversal segments.
     */
    public static String toFileStationPath(String rawPath) {
        if (rawPath == null || rawPath.trim().isEmpty()) {
            return "/";
        }
        String replaced = rawPath.trim().replace('\\', '/');
        String[] rawSegments = replaced.split("/");
        List<String> clean = new ArrayList<String>();
        for (String seg : rawSegments) {
            if (seg.isEmpty() || ".".equals(seg)) {
                continue;
            }
            if ("..".equals(seg)) {
                throw new IllegalArgumentException("Illegal parent directory traversal in NAS path: " + rawPath);
            }
            clean.add(seg);
        }
        if (clean.isEmpty()) {
            return "/";
        }
        StringBuilder sb = new StringBuilder();
        for (String seg : clean) {
            sb.append('/').append(seg);
        }
        return sb.toString();
    }

    /**
     * Converts a remote path into Download Station's {@code destination} parameter format, where
     * Synology strictly forbids a leading slash (e.g. {@code /downloads/movies} → {@code downloads/movies}).
     */
    public static String toDownloadStationDestination(String rawPath) {
        String fsPath = toFileStationPath(rawPath);
        if ("/".equals(fsPath)) {
            return "";
        }
        return fsPath.substring(1);
    }

    /**
     * Joins a base File Station path and a child segment cleanly.
     */
    public static String joinPath(String baseDir, String childName) {
        String base = toFileStationPath(baseDir);
        if (childName == null || childName.trim().isEmpty()) {
            return base;
        }
        String child = childName.trim().replace('\\', '/');
        while (child.startsWith("/")) {
            child = child.substring(1);
        }
        if (child.isEmpty()) {
            return base;
        }
        return toFileStationPath("/".equals(base) ? ("/" + child) : (base + "/" + child));
    }

    /**
     * Returns the parent File Station directory, or {@code /} if already at root or top-level share.
     */
    public static String parentPath(String rawPath) {
        String fs = toFileStationPath(rawPath);
        if ("/".equals(fs)) {
            return "/";
        }
        int lastSlash = fs.lastIndexOf('/');
        if (lastSlash <= 0) {
            return "/";
        }
        return fs.substring(0, lastSlash);
    }

    /**
     * Extracts the final filename/folder name from a File Station path.
     */
    public static String fileName(String rawPath) {
        String fs = toFileStationPath(rawPath);
        if ("/".equals(fs)) {
            return "";
        }
        int lastSlash = fs.lastIndexOf('/');
        return lastSlash >= 0 ? fs.substring(lastSlash + 1) : fs;
    }

    /**
     * Builds a properly RFC 3986 percent-encoded WebDAV path from {@code basePath} and {@code remotePath}.
     */
    public static String toEncodedWebDavPath(String basePath, String remotePath, boolean trailingSlash) {
        String normBase = toFileStationPath(basePath);
        String normRemote = toFileStationPath(remotePath);
        String combined;
        if ("/".equals(normBase)) {
            combined = normRemote;
        } else if ("/".equals(normRemote)) {
            combined = normBase;
        } else if (normRemote.equals(normBase) || normRemote.startsWith(normBase + "/")) {
            combined = normRemote;
        } else {
            combined = normBase + normRemote;
        }

        if ("/".equals(combined)) {
            return "/";
        }
        String[] segments = combined.substring(1).split("/");
        StringBuilder sb = new StringBuilder();
        for (String seg : segments) {
            if (!seg.isEmpty()) {
                sb.append('/').append(encodePathSegment(seg));
            }
        }
        if (trailingSlash) {
            sb.append('/');
        }
        return sb.length() == 0 ? "/" : sb.toString();
    }

    /**
     * RFC 3986 path-segment percent-encoding (spaces become {@code %20}, never {@code +}).
     */
    public static String encodePathSegment(String segment) {
        if (segment == null || segment.isEmpty()) {
            return "";
        }
        byte[] bytes = segment.getBytes(StandardCharsets.UTF_8);
        StringBuilder sb = new StringBuilder(bytes.length + 12);
        for (byte b : bytes) {
            int c = b & 0xFF;
            if ((c >= 'A' && c <= 'Z')
                    || (c >= 'a' && c <= 'z')
                    || (c >= '0' && c <= '9')
                    || c == '-' || c == '.' || c == '_' || c == '~') {
                sb.append((char) c);
            } else {
                sb.append('%');
                sb.append(Character.toUpperCase(Character.forDigit((c >>> 4) & 0xF, 16)));
                sb.append(Character.toUpperCase(Character.forDigit(c & 0xF, 16)));
            }
        }
        return sb.toString();
    }

    /**
     * Decodes a percent-encoded URL path segment using UTF-8 (preserving literal {@code +} signs).
     */
    public static String decodePath(String encoded) {
        if (encoded == null || encoded.isEmpty()) {
            return "";
        }
        byte[] out = new byte[encoded.length()];
        int pos = 0;
        for (int i = 0; i < encoded.length(); i++) {
            char ch = encoded.charAt(i);
            if (ch == '%' && i + 2 < encoded.length()) {
                int hi = Character.digit(encoded.charAt(i + 1), 16);
                int lo = Character.digit(encoded.charAt(i + 2), 16);
                if (hi >= 0 && lo >= 0) {
                    out[pos++] = (byte) ((hi << 4) | lo);
                    i += 2;
                    continue;
                }
            }
            byte[] utf8 = String.valueOf(ch).getBytes(StandardCharsets.UTF_8);
            if (pos + utf8.length > out.length) {
                byte[] grown = new byte[Math.max(out.length * 2, pos + utf8.length)];
                System.arraycopy(out, 0, grown, 0, pos);
                out = grown;
            }
            System.arraycopy(utf8, 0, out, pos, utf8.length);
            pos += utf8.length;
        }
        return new String(out, 0, pos, StandardCharsets.UTF_8);
    }
}
