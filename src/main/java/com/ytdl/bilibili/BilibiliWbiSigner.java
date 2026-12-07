package com.ytdl.bilibili;

import java.io.UnsupportedEncodingException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Map;
import java.util.TreeMap;

/**
 * Implements Bilibili's WBI request signing (w_rid / wts) required by modern Web API endpoints
 * such as /x/player/wbi/playurl.
 */
public final class BilibiliWbiSigner {

    private static final int[] MIXIN_KEY_ENC_TAB = {
            46, 47, 18, 2, 53, 8, 23, 32, 15, 50, 10, 31, 58, 3, 45, 35,
            27, 43, 5, 49, 33, 9, 42, 19, 29, 28, 14, 39, 12, 38, 41, 13,
            37, 48, 7, 16, 24, 55, 40, 61, 26, 17, 0, 1, 60, 51, 30, 4,
            22, 25, 54, 21, 56, 59, 6, 63, 57, 62, 11, 36, 20, 34, 44, 52
    };

    private BilibiliWbiSigner() {
    }

    /**
     * Extracts the 32-character WBI mixin key from img_url and sub_url returned by /x/web-interface/nav.
     */
    public static String deriveMixinKeyFromUrls(String imgUrl, String subUrl) {
        String imgKey = extractFilenameStem(imgUrl);
        String subKey = extractFilenameStem(subUrl);
        return deriveMixinKey(imgKey, subKey);
    }

    /**
     * Derives the 32-character WBI mixin key from raw imgKey and subKey stems.
     */
    public static String deriveMixinKey(String imgKey, String subKey) {
        String raw = (imgKey != null ? imgKey : "") + (subKey != null ? subKey : "");
        if (raw.length() < 32) {
            throw new IllegalArgumentException("Invalid WBI keys (combined length too short: " + raw.length() + ")");
        }
        StringBuilder sb = new StringBuilder(32);
        for (int i = 0; i < MIXIN_KEY_ENC_TAB.length && sb.length() < 32; i++) {
            int idx = MIXIN_KEY_ENC_TAB[i];
            if (idx < raw.length()) {
                sb.append(raw.charAt(idx));
            }
        }
        return sb.toString();
    }

    /**
     * Signs query parameters using the current epoch timestamp and returns the encoded query string
     * including wts and w_rid.
     */
    public static String signParams(Map<String, String> params, String mixinKey) {
        return signParams(params, mixinKey, System.currentTimeMillis() / 1000L);
    }

    /**
     * Signs query parameters with an explicit Unix timestamp (seconds) and returns the encoded query string
     * including wts and w_rid.
     */
    public static String signParams(Map<String, String> params, String mixinKey, long wtsSeconds) {
        TreeMap<String, String> sorted = new TreeMap<String, String>();
        if (params != null) {
            for (Map.Entry<String, String> entry : params.entrySet()) {
                if (entry.getKey() != null && entry.getValue() != null) {
                    sorted.put(entry.getKey(), filterValue(entry.getValue()));
                }
            }
        }
        sorted.put("wts", String.valueOf(wtsSeconds));

        StringBuilder query = new StringBuilder();
        boolean first = true;
        for (Map.Entry<String, String> entry : sorted.entrySet()) {
            if (!first) {
                query.append('&');
            }
            query.append(encodeRfc3986(entry.getKey()))
                    .append('=')
                    .append(encodeRfc3986(entry.getValue()));
            first = false;
        }

        String queryStr = query.toString();
        String wRid = md5Hex(queryStr + mixinKey);
        return queryStr + "&w_rid=" + wRid;
    }

    static String extractFilenameStem(String url) {
        if (url == null || url.trim().isEmpty()) {
            return "";
        }
        String s = url.trim();
        int queryIdx = s.indexOf('?');
        if (queryIdx >= 0) {
            s = s.substring(0, queryIdx);
        }
        int lastSlash = s.lastIndexOf('/');
        String fileName = (lastSlash >= 0) ? s.substring(lastSlash + 1) : s;
        int dot = fileName.indexOf('.');
        return (dot >= 0) ? fileName.substring(0, dot) : fileName;
    }

    private static String filterValue(String value) {
        // Bilibili WBI strips characters: ! ' ( ) *
        StringBuilder sb = new StringBuilder(value.length());
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c != '!' && c != '\'' && c != '(' && c != ')' && c != '*') {
                sb.append(c);
            }
        }
        return sb.toString();
    }

    private static String encodeRfc3986(String input) {
        try {
            return URLEncoder.encode(input, "UTF-8")
                    .replace("+", "%20")
                    .replace("*", "%2A")
                    .replace("%7E", "~");
        } catch (UnsupportedEncodingException e) {
            throw new IllegalStateException("UTF-8 not supported", e);
        }
    }

    static String md5Hex(String text) {
        try {
            MessageDigest md = MessageDigest.getInstance("MD5");
            byte[] digest = md.digest(text.getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder(32);
            for (byte b : digest) {
                int v = b & 0xFF;
                if (v < 0x10) {
                    hex.append('0');
                }
                hex.append(Integer.toHexString(v));
            }
            return hex.toString();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("MD5 algorithm unavailable", e);
        }
    }
}
