package com.ytdl.net;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.zip.GZIPInputStream;

/**
 * Lightweight, proxy-aware HTTP helper built on standard Java HttpURLConnection.
 */
public final class HttpHelper {

    public static final int DEFAULT_CONNECT_TIMEOUT_MS = 15000;
    public static final int DEFAULT_READ_TIMEOUT_MS = 30000;
    private static final int MAX_REDIRECTS = 5;

    private final ProxyConfig proxyConfig;
    private final int connectTimeoutMs;
    private final int readTimeoutMs;

    public HttpHelper(ProxyConfig proxyConfig) {
        this(proxyConfig, DEFAULT_CONNECT_TIMEOUT_MS, DEFAULT_READ_TIMEOUT_MS);
    }

    public HttpHelper(ProxyConfig proxyConfig, int connectTimeoutMs, int readTimeoutMs) {
        this.proxyConfig = proxyConfig != null ? proxyConfig : ProxyConfig.direct();
        this.connectTimeoutMs = connectTimeoutMs;
        this.readTimeoutMs = readTimeoutMs;
    }

    public ProxyConfig getProxyConfig() {
        return proxyConfig;
    }

    /**
     * Executes an HTTP POST request with a UTF-8 JSON body and returns the response string.
     */
    public HttpResponse postJson(String urlStr, String jsonBody, Map<String, String> headers) throws IOException {
        byte[] payload = jsonBody.getBytes(StandardCharsets.UTF_8);
        HttpURLConnection conn = openBaseConnection(urlStr, "POST", headers);
        conn.setRequestProperty("Content-Type", "application/json; charset=UTF-8");
        conn.setRequestProperty("Accept-Encoding", "gzip");
        conn.setDoOutput(true);
        conn.setFixedLengthStreamingMode(payload.length);

        try {
            OutputStream out = conn.getOutputStream();
            try {
                out.write(payload);
                out.flush();
            } finally {
                out.close();
            }

            int status = conn.getResponseCode();
            InputStream rawStream = (status >= 200 && status < 400)
                    ? conn.getInputStream()
                    : conn.getErrorStream();
            String body = readStreamAsUtf8(rawStream, conn.getContentEncoding());
            return new HttpResponse(status, body, extractSetCookies(conn));
        } finally {
            conn.disconnect();
        }
    }

    /**
     * Executes an HTTP GET request (following redirects) and returns the UTF-8 response body.
     */
    public HttpResponse get(String urlStr, Map<String, String> headers) throws IOException {
        Map<String, String> reqHeaders = new java.util.LinkedHashMap<String, String>();
        if (headers != null) {
            reqHeaders.putAll(headers);
        }
        if (!reqHeaders.containsKey("Accept-Encoding")) {
            reqHeaders.put("Accept-Encoding", "gzip");
        }
        HttpURLConnection conn = openGet(urlStr, reqHeaders);
        try {
            int status = conn.getResponseCode();
            InputStream rawStream = (status >= 200 && status < 400)
                    ? conn.getInputStream()
                    : conn.getErrorStream();
            String body = readStreamAsUtf8(rawStream, conn.getContentEncoding());
            return new HttpResponse(status, body, extractSetCookies(conn));
        } finally {
            conn.disconnect();
        }
    }

    /**
     * Resolves HTTP/HTTPS redirects (e.g. short links like b23.tv) and returns the final URL
     * without downloading the destination response body.
     */
    public String resolveFinalUrl(String urlStr, Map<String, String> headers) throws IOException {
        String currentUrl = urlStr;
        for (int redirect = 0; redirect <= MAX_REDIRECTS; redirect++) {
            HttpURLConnection conn = openBaseConnection(currentUrl, "GET", headers);
            conn.setInstanceFollowRedirects(false);
            try {
                int status = conn.getResponseCode();
                if (isRedirect(status)) {
                    String location = conn.getHeaderField("Location");
                    if (location == null || location.isEmpty()) {
                        return currentUrl;
                    }
                    currentUrl = resolveRedirectUrl(currentUrl, location);
                    continue;
                }
                return currentUrl;
            } finally {
                conn.disconnect();
            }
        }
        throw new IOException("Too many redirects (" + MAX_REDIRECTS + "): " + urlStr);
    }

    /**
     * Opens a GET connection following HTTP/HTTPS redirects (up to MAX_REDIRECTS).
     * Caller is responsible for closing the input stream and disconnecting.
     */
    public HttpURLConnection openGet(String urlStr, Map<String, String> headers) throws IOException {
        String currentUrl = urlStr;
        for (int redirect = 0; redirect <= MAX_REDIRECTS; redirect++) {
            HttpURLConnection conn = openBaseConnection(currentUrl, "GET", headers);
            conn.setInstanceFollowRedirects(false);
            int status = conn.getResponseCode();
            if (isRedirect(status)) {
                String location = conn.getHeaderField("Location");
                conn.disconnect();
                if (location == null || location.isEmpty()) {
                    throw new IOException("HTTP " + status + " redirect missing Location header: " + currentUrl);
                }
                currentUrl = resolveRedirectUrl(currentUrl, location);
                continue;
            }
            return conn;
        }
        throw new IOException("Too many redirects (" + MAX_REDIRECTS + "): " + urlStr);
    }

    /**
     * Probes total content length of a remote stream URL via HEAD or 1-byte Range request.
     * Returns -1 if unknown.
     */
    public long probeContentLength(String urlStr, Map<String, String> headers) {
        // 1. Try HEAD first
        HttpURLConnection headConn = null;
        try {
            headConn = openBaseConnection(urlStr, "HEAD", headers);
            headConn.setInstanceFollowRedirects(true);
            int code = headConn.getResponseCode();
            if (code >= 200 && code < 300) {
                long len = headConn.getContentLengthLong();
                if (len > 0) {
                    return len;
                }
            }
        } catch (IOException ignored) {
        } finally {
            if (headConn != null) {
                headConn.disconnect();
            }
        }

        // 2. Fallback: GET with Range: bytes=0-0 and inspect Content-Range
        HttpURLConnection rangeConn = null;
        try {
            rangeConn = openBaseConnection(urlStr, "GET", headers);
            rangeConn.setInstanceFollowRedirects(true);
            rangeConn.setRequestProperty("Range", "bytes=0-0");
            int code = rangeConn.getResponseCode();
            if (code == 206) {
                String contentRange = rangeConn.getHeaderField("Content-Range");
                if (contentRange != null) {
                    int slash = contentRange.lastIndexOf('/');
                    if (slash >= 0 && slash + 1 < contentRange.length()) {
                        String totalStr = contentRange.substring(slash + 1).trim();
                        if (!"*".equals(totalStr)) {
                            return Long.parseLong(totalStr);
                        }
                    }
                }
            } else if (code == 200) {
                long len = rangeConn.getContentLengthLong();
                if (len > 0) {
                    return len;
                }
            }
        } catch (Exception ignored) {
        } finally {
            if (rangeConn != null) {
                rangeConn.disconnect();
            }
        }
        return -1L;
    }

    private HttpURLConnection openBaseConnection(String urlStr, String method, Map<String, String> headers)
            throws IOException {
        URL url = toUrl(urlStr);
        HttpURLConnection conn = (HttpURLConnection) url.openConnection(proxyConfig.getProxy());
        conn.setRequestMethod(method);
        conn.setConnectTimeout(connectTimeoutMs);
        conn.setReadTimeout(readTimeoutMs);
        conn.setUseCaches(false);

        String proxyAuth = proxyConfig.getProxyAuthorizationHeader();
        if (proxyAuth != null) {
            conn.setRequestProperty("Proxy-Authorization", proxyAuth);
        }

        if (headers != null) {
            for (Map.Entry<String, String> entry : headers.entrySet()) {
                if (entry.getKey() != null && entry.getValue() != null) {
                    conn.setRequestProperty(entry.getKey(), entry.getValue());
                }
            }
        }
        return conn;
    }

    private static URL toUrl(String urlStr) throws IOException {
        try {
            return new URI(urlStr).toURL();
        } catch (URISyntaxException | IllegalArgumentException e) {
            throw new IOException("Invalid URL: " + urlStr, e);
        }
    }

    private static String resolveRedirectUrl(String baseUrl, String location) throws IOException {
        try {
            return new URI(baseUrl).resolve(location).toString();
        } catch (URISyntaxException | IllegalArgumentException e) {
            throw new IOException("Invalid redirect URL: " + location, e);
        }
    }

    private static boolean isRedirect(int status) {
        return status == 301 || status == 302 || status == 303 || status == 307 || status == 308;
    }

    private static String readStreamAsUtf8(InputStream rawStream, String contentEncoding) throws IOException {
        if (rawStream == null) {
            return "";
        }
        InputStream stream = rawStream;
        if (contentEncoding != null && contentEncoding.toLowerCase().contains("gzip")) {
            stream = new GZIPInputStream(rawStream);
        }
        try {
            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = stream.read(buf)) != -1) {
                baos.write(buf, 0, n);
            }
            return new String(baos.toByteArray(), StandardCharsets.UTF_8);
        } finally {
            stream.close();
        }
    }

    private static List<String> extractSetCookies(HttpURLConnection conn) {
        List<String> result = new ArrayList<String>();
        Map<String, List<String>> headerFields = conn.getHeaderFields();
        if (headerFields == null) {
            return result;
        }
        for (Map.Entry<String, List<String>> entry : headerFields.entrySet()) {
            if ("Set-Cookie".equalsIgnoreCase(entry.getKey()) && entry.getValue() != null) {
                for (String v : entry.getValue()) {
                    if (v != null && !v.trim().isEmpty()) {
                        result.add(v.trim());
                    }
                }
            }
        }
        return result;
    }

    public static final class HttpResponse {
        private final int statusCode;
        private final String body;
        private final List<String> setCookies;

        public HttpResponse(int statusCode, String body) {
            this(statusCode, body, Collections.<String>emptyList());
        }

        public HttpResponse(int statusCode, String body, List<String> setCookies) {
            this.statusCode = statusCode;
            this.body = body;
            this.setCookies = setCookies != null
                    ? Collections.unmodifiableList(new ArrayList<String>(setCookies))
                    : Collections.<String>emptyList();
        }

        public int getStatusCode() {
            return statusCode;
        }

        public String getBody() {
            return body;
        }

        public List<String> getSetCookies() {
            return setCookies;
        }
    }
}
