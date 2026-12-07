package com.ytdl.net;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/**
 * Loads optional Netscape cookies.txt files for YouTube and Bilibili requests.
 */
public final class CookieLoader {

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

    private static String loadCookieHeaderForDomains(File cookieFile, String[] allowedRootDomains) throws IOException {
        if (cookieFile == null) {
            return null;
        }
        if (!cookieFile.isFile()) {
            throw new IOException("Cookie file not found: " + cookieFile.getAbsolutePath());
        }

        long nowSeconds = System.currentTimeMillis() / 1000L;
        Map<String, String> cookies = new LinkedHashMap<String, String>();

        BufferedReader reader = new BufferedReader(
                new InputStreamReader(new FileInputStream(cookieFile), StandardCharsets.UTF_8));
        try {
            String line;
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

                String[] parts = trimmed.split("\t");
                if (parts.length < 7) {
                    continue;
                }
                String domain = parts[0].trim().toLowerCase(Locale.ROOT);
                if (!matchesAnyDomain(domain, allowedRootDomains)) {
                    continue;
                }
                long expiry = 0L;
                try {
                    expiry = Long.parseLong(parts[4].trim());
                } catch (NumberFormatException ignored) {
                }
                if (expiry > 0 && expiry < nowSeconds) {
                    continue;
                }
                String name = parts[5].trim();
                String value = parts[6].trim();
                if (!name.isEmpty()) {
                    cookies.put(name, value);
                }
            }
        } finally {
            reader.close();
        }

        if (cookies.isEmpty()) {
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

    private static boolean matchesAnyDomain(String domain, String[] allowedRootDomains) {
        if (domain.startsWith(".")) {
            domain = domain.substring(1);
        }
        for (String root : allowedRootDomains) {
            if (root.equals(domain) || domain.endsWith("." + root)) {
                return true;
            }
        }
        return false;
    }
}
