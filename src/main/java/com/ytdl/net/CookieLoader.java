package com.ytdl.net;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Loads optional Netscape cookies.txt files for YouTube, Bilibili, and generic HTTP/HTTPS URLs
 * following RFC 6265 domain, path, secure-flag, and expiration matching rules.
 */
public final class CookieLoader {

    private static final Pattern IPV4_PATTERN = Pattern.compile("^\\d{1,3}(?:\\.\\d{1,3}){3}$");

    private CookieLoader() {
    }

    /**
     * Parses a Netscape cookies.txt file and returns a Cookie header string for youtube.com,
     * or null if no matching cookies are found.
     */
    public static String loadYouTubeCookieHeader(File cookieFile) throws IOException {
        return loadCookieHeaderForDomains(cookieFile, new String[]{"youtube.com"});
    }

    /**
     * Parses a Netscape cookies.txt file and returns a Cookie header string for bilibili.com,
     * or null if no matching cookies are found.
     */
    public static String loadBilibiliCookieHeader(File cookieFile) throws IOException {
        return loadCookieHeaderForDomains(cookieFile, new String[]{"bilibili.com", "bilivideo.com"});
    }

    /**
     * Parses a Netscape cookies.txt file and returns a Cookie header string matching targetUri
     * according to RFC 6265 domain, path, secure-flag, and expiration rules, or null if none match.
     */
    public static String loadCookieHeader(Path cookieFile, URI targetUri) throws IOException {
        if (cookieFile == null || targetUri == null) {
            return null;
        }
        return loadCookieHeader(cookieFile.toFile(), targetUri);
    }

    /**
     * Parses a Netscape cookies.txt file and returns a Cookie header string matching targetUri
     * according to RFC 6265 rules, or null if no matching cookies are found.
     */
    public static String loadCookieHeader(File cookieFile, URI targetUri) throws IOException {
        if (cookieFile == null || targetUri == null) {
            return null;
        }
        String host = targetUri.getHost();
        if (host == null || host.trim().isEmpty()) {
            return null;
        }
        if (!cookieFile.isFile()) {
            throw new IOException("Cookie file not found: " + cookieFile.getAbsolutePath());
        }

        String targetHost = normalizeHost(host);
        String targetPath = normalizeRequestPath(targetUri.getRawPath());
        boolean isSecureScheme = "https".equalsIgnoreCase(targetUri.getScheme());
        long nowSeconds = System.currentTimeMillis() / 1000L;

        List<CookieEntry> matched = new ArrayList<CookieEntry>();
        List<CookieEntry> allEntries = parseNetscapeEntries(cookieFile);
        for (int i = 0; i < allEntries.size(); i++) {
            CookieEntry entry = allEntries.get(i);
            if (entry.expirySeconds > 0 && entry.expirySeconds < nowSeconds) {
                continue;
            }
            if (entry.secure && !isSecureScheme) {
                continue;
            }
            if (!domainMatches(targetHost, entry.domain, entry.includeSubdomains)) {
                continue;
            }
            if (!pathMatches(targetPath, entry.path)) {
                continue;
            }
            matched.add(entry);
        }

        if (matched.isEmpty()) {
            return null;
        }

        // RFC 6265 §5.4: cookies with longer paths appear earlier; preserve file order on ties.
        matched.sort(Comparator.comparingInt((CookieEntry e) -> e.path.length()).reversed()
                .thenComparingInt(e -> e.order));

        Map<String, String> deduplicated = new LinkedHashMap<String, String>();
        for (CookieEntry entry : matched) {
            if (!deduplicated.containsKey(entry.name)) {
                deduplicated.put(entry.name, entry.value);
            }
        }
        return formatCookieHeader(deduplicated);
    }

    private static String loadCookieHeaderForDomains(File cookieFile, String[] allowedRootDomains) throws IOException {
        if (cookieFile == null) {
            return null;
        }
        if (!cookieFile.isFile()) {
            throw new IOException("Cookie file not found: " + cookieFile.getAbsolutePath());
        }

        long nowSeconds = System.currentTimeMillis() / 1000L;
        Map<String, String> cookies = new LinkedHashMap<String, String>();
        List<CookieEntry> allEntries = parseNetscapeEntries(cookieFile);
        for (CookieEntry entry : allEntries) {
            if (!matchesAnyDomain(entry.domain, allowedRootDomains)) {
                continue;
            }
            if (entry.expirySeconds > 0 && entry.expirySeconds < nowSeconds) {
                continue;
            }
            cookies.put(entry.name, entry.value);
        }

        return formatCookieHeader(cookies);
    }

    private static List<CookieEntry> parseNetscapeEntries(File cookieFile) throws IOException {
        List<CookieEntry> entries = new ArrayList<CookieEntry>();
        try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(new FileInputStream(cookieFile), StandardCharsets.UTF_8))) {
            String line;
            int order = 0;
            while ((line = reader.readLine()) != null) {
                String trimmed = line.trim();
                if (trimmed.isEmpty()) {
                    continue;
                }
                // #HttpOnly_ prefix is standard in exported Netscape cookie files
                if (trimmed.startsWith("#HttpOnly_")) {
                    trimmed = trimmed.substring("#HttpOnly_".length());
                } else if (trimmed.startsWith("#")) {
                    continue;
                }

                String[] parts = trimmed.split("\t", -1);
                if (parts.length < 7) {
                    continue;
                }
                String rawDomain = parts[0].trim().toLowerCase(Locale.ROOT);
                if (rawDomain.isEmpty()) {
                    continue;
                }
                boolean leadingDot = rawDomain.startsWith(".");
                String normalizedDomain = leadingDot ? rawDomain.substring(1) : rawDomain;
                if (normalizedDomain.isEmpty()) {
                    continue;
                }
                boolean includeSubdomains = leadingDot || "TRUE".equalsIgnoreCase(parts[1].trim());
                String path = parts[2].trim();
                if (path.isEmpty() || !path.startsWith("/")) {
                    path = "/";
                }
                boolean secure = "TRUE".equalsIgnoreCase(parts[3].trim());

                long expiry = 0L;
                try {
                    expiry = Long.parseLong(parts[4].trim());
                } catch (NumberFormatException ignored) {
                }

                String name = stripHeaderControlChars(parts[5].trim());
                String value = stripHeaderControlChars(parts[6].trim());
                if (!name.isEmpty()) {
                    entries.add(new CookieEntry(
                            normalizedDomain, includeSubdomains, path, secure, expiry, name, value, order++));
                }
            }
        }
        return entries;
    }

    private static String formatCookieHeader(Map<String, String> cookies) {
        if (cookies == null || cookies.isEmpty()) {
            return null;
        }
        StringBuilder sb = new StringBuilder();
        boolean first = true;
        for (Map.Entry<String, String> entry : cookies.entrySet()) {
            if (!first) {
                sb.append("; ");
            }
            sb.append(entry.getKey()).append('=').append(entry.getValue());
            first = false;
        }
        return sb.toString();
    }

    private static String normalizeHost(String host) {
        String lower = host.trim().toLowerCase(Locale.ROOT);
        if (lower.startsWith("[") && lower.endsWith("]") && lower.length() > 2) {
            lower = lower.substring(1, lower.length() - 1);
        }
        while (lower.endsWith(".")) {
            lower = lower.substring(0, lower.length() - 1);
        }
        return lower;
    }

    private static String normalizeRequestPath(String rawPath) {
        if (rawPath == null || rawPath.isEmpty()) {
            return "/";
        }
        return rawPath.startsWith("/") ? rawPath : "/" + rawPath;
    }

    static boolean domainMatches(String targetHost, String cookieDomain, boolean includeSubdomains) {
        if (targetHost.equals(cookieDomain)) {
            return true;
        }
        if (!includeSubdomains || isIpLiteral(targetHost)) {
            return false;
        }
        return targetHost.endsWith("." + cookieDomain);
    }

    static boolean pathMatches(String requestPath, String cookiePath) {
        if (requestPath.equals(cookiePath)) {
            return true;
        }
        if (requestPath.startsWith(cookiePath)) {
            if (cookiePath.endsWith("/")) {
                return true;
            }
            return requestPath.length() > cookiePath.length()
                    && requestPath.charAt(cookiePath.length()) == '/';
        }
        return false;
    }

    private static boolean isIpLiteral(String host) {
        return host.indexOf(':') >= 0 || IPV4_PATTERN.matcher(host).matches();
    }

    private static boolean matchesAnyDomain(String domain, String[] allowedRootDomains) {
        String normalized = domain.startsWith(".") ? domain.substring(1) : domain;
        for (String root : allowedRootDomains) {
            if (root.equals(normalized) || normalized.endsWith("." + root)) {
                return true;
            }
        }
        return false;
    }

    private static String stripHeaderControlChars(String s) {
        if (s == null || s.isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c != '\r' && c != '\n' && c != '\0') {
                sb.append(c);
            }
        }
        return sb.toString();
    }

    private static final class CookieEntry {
        final String domain;
        final boolean includeSubdomains;
        final String path;
        final boolean secure;
        final long expirySeconds;
        final String name;
        final String value;
        final int order;

        CookieEntry(String domain,
                    boolean includeSubdomains,
                    String path,
                    boolean secure,
                    long expirySeconds,
                    String name,
                    String value,
                    int order) {
            this.domain = domain;
            this.includeSubdomains = includeSubdomains;
            this.path = path;
            this.secure = secure;
            this.expirySeconds = expirySeconds;
            this.name = name;
            this.value = value;
            this.order = order;
        }
    }
}
