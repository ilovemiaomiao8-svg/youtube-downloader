package com.ytdl.net;

import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Structured HTTP error exception carrying status code, resolved URL, response headers,
 * and an optional truncated error body snippet for retry classification and user messaging.
 */
public class HttpStatusException extends IOException {

    private final int statusCode;
    private final String url;
    private final Map<String, List<String>> responseHeaders;
    private final String responseSnippet;

    public HttpStatusException(int statusCode,
                               String url,
                               Map<String, List<String>> responseHeaders,
                               String responseSnippet) {
        this(statusCode, url, responseHeaders, responseSnippet, buildDefaultMessage(statusCode, url, responseSnippet));
    }

    public HttpStatusException(int statusCode,
                               String url,
                               Map<String, List<String>> responseHeaders,
                               String responseSnippet,
                               String message) {
        super(message);
        this.statusCode = statusCode;
        this.url = url;
        this.responseHeaders = copyHeaders(responseHeaders);
        this.responseSnippet = responseSnippet != null ? responseSnippet : "";
    }

    public int getStatusCode() {
        return statusCode;
    }

    public String getUrl() {
        return url;
    }

    public Map<String, List<String>> getResponseHeaders() {
        return responseHeaders;
    }

    public String getResponseSnippet() {
        return responseSnippet;
    }

    /**
     * Case-insensitive lookup for the first header value matching name, or null if absent.
     */
    public String getFirstHeader(String name) {
        if (name == null || responseHeaders.isEmpty()) {
            return null;
        }
        for (Map.Entry<String, List<String>> entry : responseHeaders.entrySet()) {
            if (entry.getKey() != null && name.equalsIgnoreCase(entry.getKey())) {
                List<String> values = entry.getValue();
                if (values != null && !values.isEmpty()) {
                    return values.get(0);
                }
            }
        }
        return null;
    }

    /**
     * Returns true for transient server/rate-limit errors that warrant retry with backoff.
     */
    public boolean isRetryable() {
        return statusCode == 408
                || statusCode == 429
                || statusCode == 500
                || statusCode == 502
                || statusCode == 503
                || statusCode == 504;
    }

    /**
     * Returns true when the server rejected credentials or an expired signed link (401/403).
     */
    public boolean isAuthExpired() {
        return statusCode == 401 || statusCode == 403;
    }

    /**
     * Returns true for permanent client errors that should fail fast without retrying.
     */
    public boolean isPermanentClientError() {
        return statusCode == 400
                || statusCode == 404
                || statusCode == 405
                || statusCode == 410
                || statusCode == 451;
    }

    /**
     * Parses RFC 9110 §10.2.3 Retry-After header (delta-seconds or HTTP-date) into delay seconds.
     * Returns -1 if absent or unparseable, or 0 if the date is already in the past.
     */
    public long parseRetryAfterSeconds() {
        return parseRetryAfterSeconds(getFirstHeader("Retry-After"), Instant.now());
    }

    static long parseRetryAfterSeconds(String retryAfter, Instant now) {
        if (retryAfter == null || retryAfter.trim().isEmpty()) {
            return -1L;
        }
        String trimmed = retryAfter.trim();
        try {
            long seconds = Long.parseLong(trimmed);
            return Math.max(0L, seconds);
        } catch (NumberFormatException ignored) {
        }
        try {
            ZonedDateTime target = ZonedDateTime.parse(trimmed, DateTimeFormatter.RFC_1123_DATE_TIME);
            long diff = Duration.between(now, target.toInstant()).getSeconds();
            return Math.max(0L, diff);
        } catch (DateTimeParseException ignored) {
            return -1L;
        }
    }

    private static Map<String, List<String>> copyHeaders(Map<String, List<String>> raw) {
        if (raw == null || raw.isEmpty()) {
            return Collections.emptyMap();
        }
        Map<String, List<String>> copy = new LinkedHashMap<String, List<String>>();
        for (Map.Entry<String, List<String>> entry : raw.entrySet()) {
            if (entry.getKey() != null && entry.getValue() != null) {
                copy.put(entry.getKey(), Collections.unmodifiableList(new ArrayList<String>(entry.getValue())));
            }
        }
        return Collections.unmodifiableMap(copy);
    }

    private static String buildDefaultMessage(int statusCode, String url, String snippet) {
        StringBuilder sb = new StringBuilder();
        sb.append("HTTP ").append(statusCode);
        if (url != null && !url.isEmpty()) {
            sb.append(" for ").append(url);
        }
        if (snippet != null && !snippet.isEmpty()) {
            String compact = snippet.replaceAll("\\s+", " ").trim();
            if (compact.length() > 160) {
                compact = compact.substring(0, 160) + "...";
            }
            sb.append(": ").append(compact);
        }
        return sb.toString();
    }
}
