package com.ytdl.nas.security;

import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Redacts Synology NAS secrets (passwords, {@code _sid}, {@code did}, OTP codes,
 * {@code SynoToken}, {@code Authorization}, and {@code Cookie} headers) before logging or persisting.
 */
public final class NasLogSanitizer {

    private static final Pattern QUERY_OR_FORM_SECRET = Pattern.compile(
            "(?i)(^|[&?\\s,;\"'])((?:passwd|password|_sid|sid|did|device_id|otp_code|syno_?token|x-syno-token)=)([^&\\s\"',;]+)");

    private static final Pattern JSON_SECRET = Pattern.compile(
            "(?i)(\"(?:passwd|password|_sid|sid|did|device_id|otp_code|synotoken|encryptedSecret|encryptedWebdavSecret|encryptedDeviceToken|encryptedRpcToken|encryptedMediaServerToken|apiKey|encryptedApiKey)\"\\s*:\\s*\")([^\"]+)(\")");

    private static final Pattern HEADER_SECRET = Pattern.compile(
            "(?i)((?:Authorization|X-SYNO-TOKEN|X-Emby-Token|X-Plex-Token|Cookie|Set-Cookie)\\s*:\\s*)([^\\r\\n]+)");

    private NasLogSanitizer() {
    }

    public static String sanitize(String raw) {
        if (raw == null || raw.isEmpty()) {
            return raw;
        }
        String out = QUERY_OR_FORM_SECRET.matcher(raw).replaceAll("$1$2***");
        out = JSON_SECRET.matcher(out).replaceAll("$1***$3");
        Matcher headerMatcher = HEADER_SECRET.matcher(out);
        StringBuffer sb = new StringBuffer();
        while (headerMatcher.find()) {
            headerMatcher.appendReplacement(sb, Matcher.quoteReplacement(headerMatcher.group(1) + "***"));
        }
        headerMatcher.appendTail(sb);
        return sb.toString();
    }

    /**
     * Returns true when {@code host} appears to be a Synology QuickConnect relay domain, which
     * does not support WebDAV and severely throttles large file transfers.
     */
    public static boolean isQuickConnectHost(String host) {
        if (host == null || host.trim().isEmpty()) {
            return false;
        }
        String lower = host.trim().toLowerCase(Locale.ROOT);
        return lower.equals("quickconnect.to")
                || lower.endsWith(".quickconnect.to")
                || lower.equals("quickconnect.cn")
                || lower.endsWith(".quickconnect.cn");
    }
}
