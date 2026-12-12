package com.ytdl.net;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.Inet4Address;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.URL;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.zip.GZIPInputStream;
import javax.net.ssl.HostnameVerifier;
import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SSLSocketFactory;

/**
 * Lightweight, proxy-aware HTTP helper built on standard Java HttpURLConnection.
 * Features a unified manual redirect engine (up to 10 hops, cross-protocol, cycle detection,
 * cross-origin credential stripping, and public-to-private SSRF protection).
 */
public final class HttpHelper {

    public static final int DEFAULT_CONNECT_TIMEOUT_MS = 15000;
    public static final int DEFAULT_READ_TIMEOUT_MS = 30000;
    public static final int MAX_REDIRECTS = 10;
    public static final String DEFAULT_USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 "
                    + "(KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36";

    private static final int MAX_ERROR_DRAIN_BYTES = 4096;
    private static final int MAX_REDIRECT_DRAIN_BYTES = 8192;

    private final ProxyConfig proxyConfig;
    private final int connectTimeoutMs;
    private final int readTimeoutMs;
    private final Path cookieFile;
    private final boolean blockPrivateNet;
    private final SSLSocketFactory sslSocketFactory;
    private final HostnameVerifier hostnameVerifier;

    public HttpHelper(ProxyConfig proxyConfig) {
        this(proxyConfig, DEFAULT_CONNECT_TIMEOUT_MS, DEFAULT_READ_TIMEOUT_MS, null, false, null, null);
    }

    public HttpHelper(ProxyConfig proxyConfig, int connectTimeoutMs, int readTimeoutMs) {
        this(proxyConfig, connectTimeoutMs, readTimeoutMs, null, false, null, null);
    }

    public HttpHelper(ProxyConfig proxyConfig,
                      int connectTimeoutMs,
                      int readTimeoutMs,
                      Path cookieFile,
                      boolean blockPrivateNet) {
        this(proxyConfig, connectTimeoutMs, readTimeoutMs, cookieFile, blockPrivateNet, null, null);
    }

    public HttpHelper(ProxyConfig proxyConfig,
                      int connectTimeoutMs,
                      int readTimeoutMs,
                      Path cookieFile,
                      boolean blockPrivateNet,
                      SSLSocketFactory sslSocketFactory,
                      HostnameVerifier hostnameVerifier) {
        this.proxyConfig = proxyConfig != null ? proxyConfig : ProxyConfig.direct();
        this.connectTimeoutMs = connectTimeoutMs;
        this.readTimeoutMs = readTimeoutMs;
        this.cookieFile = cookieFile;
        this.blockPrivateNet = blockPrivateNet;
        this.sslSocketFactory = sslSocketFactory;
        this.hostnameVerifier = hostnameVerifier;
    }

    public ProxyConfig getProxyConfig() {
        return proxyConfig;
    }

    public int getConnectTimeoutMs() {
        return connectTimeoutMs;
    }

    public int getReadTimeoutMs() {
        return readTimeoutMs;
    }

    public Path getCookieFile() {
        return cookieFile;
    }

    public boolean isBlockPrivateNet() {
        return blockPrivateNet;
    }

    public HttpHelper withCookieFile(Path cookieFile) {
        return new HttpHelper(proxyConfig, connectTimeoutMs, readTimeoutMs, cookieFile, blockPrivateNet,
                sslSocketFactory, hostnameVerifier);
    }

    public HttpHelper withBlockPrivateNet(boolean blockPrivateNet) {
        return new HttpHelper(proxyConfig, connectTimeoutMs, readTimeoutMs, cookieFile, blockPrivateNet,
                sslSocketFactory, hostnameVerifier);
    }

    public HttpHelper withReadTimeoutMs(int readTimeoutMs) {
        return new HttpHelper(proxyConfig, connectTimeoutMs, Math.max(100, readTimeoutMs), cookieFile, blockPrivateNet,
                sslSocketFactory, hostnameVerifier);
    }

    public HttpHelper withTls(SSLSocketFactory sslSocketFactory, HostnameVerifier hostnameVerifier) {
        return new HttpHelper(proxyConfig, connectTimeoutMs, readTimeoutMs, cookieFile, blockPrivateNet,
                sslSocketFactory, hostnameVerifier);
    }

    public SSLSocketFactory getSslSocketFactory() {
        return sslSocketFactory;
    }

    public HostnameVerifier getHostnameVerifier() {
        return hostnameVerifier;
    }

    /**
     * Executes an HTTP POST request with a UTF-8 JSON body and returns the response string.
     */
    public HttpResponse postJson(String urlStr, String jsonBody, Map<String, String> headers) throws IOException {
        URI uri = parseAndValidateHttpUri(urlStr);
        if (blockPrivateNet && isPrivateOrLocalUri(uri, proxyConfig.isDirect())) {
            throw new IOException("Blocked request to private/local network address: " + urlStr);
        }

        byte[] payload = jsonBody.getBytes(StandardCharsets.UTF_8);
        Map<String, String> reqHeaders = copyAndValidateHeaders(headers);
        putIfAbsentIgnoreCase(reqHeaders, "User-Agent", DEFAULT_USER_AGENT);
        reqHeaders.put("Content-Type", "application/json; charset=UTF-8");
        putIfAbsentIgnoreCase(reqHeaders, "Accept-Encoding", "gzip");

        HttpURLConnection conn = openBaseConnection(uri, "POST", reqHeaders);
        conn.setDoOutput(true);
        conn.setFixedLengthStreamingMode(payload.length);

        try {
            try (OutputStream out = conn.getOutputStream()) {
                out.write(payload);
                out.flush();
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
        Map<String, String> reqHeaders = copyAndValidateHeaders(headers);
        putIfAbsentIgnoreCase(reqHeaders, "Accept-Encoding", "gzip");
        try (OpenedConnection opened = openRequest("GET", urlStr, reqHeaders)) {
            HttpURLConnection conn = opened.getConnection();
            int status = opened.getStatusCode();
            InputStream rawStream = (status >= 200 && status < 400)
                    ? conn.getInputStream()
                    : conn.getErrorStream();
            String body = readStreamAsUtf8(rawStream, conn.getContentEncoding());
            return new HttpResponse(status, body, extractSetCookies(conn));
        }
    }

    /**
     * Resolves HTTP/HTTPS redirects (e.g. short links like b23.tv) and returns the final URL
     * without downloading the destination response body.
     */
    public String resolveFinalUrl(String urlStr, Map<String, String> headers) throws IOException {
        try (OpenedConnection opened = openRequest("GET", urlStr, headers)) {
            return opened.getFinalUrl();
        }
    }

    /**
     * Opens a GET connection following HTTP/HTTPS redirects (up to MAX_REDIRECTS).
     * Caller is responsible for closing the input stream and disconnecting.
     */
    public HttpURLConnection openGet(String urlStr, Map<String, String> headers) throws IOException {
        return openRequest("GET", urlStr, headers).getConnection();
    }

    /**
     * Opens an HTTP connection using the unified redirect engine, preserving method semantics
     * (RFC 9110 §15.4), enforcing protocol allowlists, detecting redirect cycles, stripping
     * cross-origin credentials, and blocking public-to-private SSRF redirects.
     * Caller is responsible for closing the returned OpenedConnection.
     */
    public OpenedConnection openRequest(String method, String urlStr, Map<String, String> headers)
            throws IOException {
        return openRequest(method, urlStr, headers, this.cookieFile);
    }

    /**
     * Opens an HTTP connection with an explicit optional cookie file override for RFC 6265
     * domain/path cookie resolution across redirects.
     */
    public OpenedConnection openRequest(String method,
                                        String urlStr,
                                        Map<String, String> headers,
                                        Path cookieFileOverride) throws IOException {
        if (method == null || method.trim().isEmpty()) {
            throw new IllegalArgumentException("HTTP method cannot be empty");
        }
        String currentMethod = method.trim().toUpperCase(Locale.ROOT);
        URI currentUri = parseAndValidateHttpUri(urlStr);
        boolean resolveDnsForSsrf = proxyConfig.isDirect();
        boolean initialIsPrivate = isPrivateOrLocalUri(currentUri, resolveDnsForSsrf);
        if (blockPrivateNet && initialIsPrivate) {
            throw new IOException("Blocked request to private/local network address: " + urlStr);
        }

        Map<String, String> activeHeaders = copyAndValidateHeaders(headers);
        putIfAbsentIgnoreCase(activeHeaders, "User-Agent", DEFAULT_USER_AGENT);
        putIfAbsentIgnoreCase(activeHeaders, "Accept", "*/*");
        putIfAbsentIgnoreCase(activeHeaders, "Accept-Encoding", "identity");

        Path effectiveCookieFile = cookieFileOverride != null ? cookieFileOverride : this.cookieFile;
        if (effectiveCookieFile != null && !containsHeaderIgnoreCase(activeHeaders, "Cookie")) {
            String initialCookie = CookieLoader.loadCookieHeader(effectiveCookieFile, currentUri);
            if (initialCookie != null && !initialCookie.isEmpty()) {
                activeHeaders.put("Cookie", initialCookie);
            }
        }

        Set<String> visited = new HashSet<String>();
        List<String> chain = new ArrayList<String>();
        String currentUrl = currentUri.toASCIIString();
        visited.add(currentUrl);
        chain.add(currentUrl);

        for (int redirect = 0; redirect <= MAX_REDIRECTS; redirect++) {
            HttpURLConnection conn = openBaseConnection(currentUri, currentMethod, activeHeaders);
            conn.setInstanceFollowRedirects(false);

            int status;
            try {
                status = conn.getResponseCode();
            } catch (IOException e) {
                conn.disconnect();
                throw e;
            }

            if (isRedirect(status)) {
                String location = conn.getHeaderField("Location");
                drainRedirectAndRelease(conn);

                if (location == null || location.trim().isEmpty()) {
                    throw new IOException("HTTP " + status + " redirect missing Location header: " + currentUrl);
                }
                if (redirect == MAX_REDIRECTS) {
                    throw new IOException("Too many redirects (" + MAX_REDIRECTS + "): " + urlStr);
                }

                URI nextUri = resolveRedirectUri(currentUri, location);
                validateHttpScheme(nextUri);

                boolean nextIsPrivate = isPrivateOrLocalUri(nextUri, resolveDnsForSsrf);
                if (blockPrivateNet && nextIsPrivate) {
                    throw new IOException("Blocked redirect to private/local network address: " + nextUri);
                }
                if (!initialIsPrivate && nextIsPrivate) {
                    throw new IOException("Blocked SSRF redirect from public URL to private/local address: " + nextUri);
                }

                String nextUrl = nextUri.toASCIIString();
                if (!visited.add(nextUrl)) {
                    throw new IOException("Redirect loop detected: " + nextUrl);
                }

                // Cross-origin credential stripping & https->http Referer stripping
                if (!isSameOrigin(currentUri, nextUri)) {
                    removeHeaderIgnoreCase(activeHeaders, "Authorization");
                    removeHeaderIgnoreCase(activeHeaders, "Proxy-Authorization");
                    removeHeaderIgnoreCase(activeHeaders, "Cookie");
                    if (effectiveCookieFile != null) {
                        String nextCookie = CookieLoader.loadCookieHeader(effectiveCookieFile, nextUri);
                        if (nextCookie != null && !nextCookie.isEmpty()) {
                            activeHeaders.put("Cookie", nextCookie);
                        }
                    }
                }
                if ("https".equalsIgnoreCase(currentUri.getScheme())
                        && "http".equalsIgnoreCase(nextUri.getScheme())) {
                    removeHeaderIgnoreCase(activeHeaders, "Referer");
                }

                // RFC 9110 §15.4 method transition semantics
                if (status == 303) {
                    currentMethod = "GET";
                } else if ((status == 301 || status == 302)
                        && !"GET".equals(currentMethod)
                        && !"HEAD".equals(currentMethod)) {
                    currentMethod = "GET";
                }
                // 307 / 308 preserve currentMethod untouched

                currentUri = nextUri;
                currentUrl = nextUrl;
                chain.add(currentUrl);
                continue;
            }

            return new OpenedConnection(conn, currentUrl, status, redirect, chain);
        }

        throw new IOException("Too many redirects (" + MAX_REDIRECTS + "): " + urlStr);
    }

    /**
     * Probes total content length of a remote stream URL via HEAD or 1-byte Range request
     * using the unified manual redirect engine. Returns -1 if unknown.
     */
    public long probeContentLength(String urlStr, Map<String, String> headers) {
        // 1. Try HEAD first (for legacy media stream callers)
        try (OpenedConnection head = openRequest("HEAD", urlStr, headers)) {
            int code = head.getStatusCode();
            if (code >= 200 && code < 300) {
                long len = head.getConnection().getContentLengthLong();
                if (len > 0) {
                    return len;
                }
            } else {
                drainErrorStreamSnippet(head.getConnection());
            }
        } catch (IOException ignored) {
        }

        // 2. Fallback: GET with Range: bytes=0-0 and inspect Content-Range
        Map<String, String> rangeHeaders = new LinkedHashMap<String, String>();
        if (headers != null) {
            rangeHeaders.putAll(headers);
        }
        rangeHeaders.put("Range", "bytes=0-0");
        rangeHeaders.put("Accept-Encoding", "identity");
        try (OpenedConnection range = openRequest("GET", urlStr, rangeHeaders)) {
            int code = range.getStatusCode();
            if (code == 206) {
                String contentRange = range.getConnection().getHeaderField("Content-Range");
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
                long len = range.getConnection().getContentLengthLong();
                if (len > 0) {
                    return len;
                }
            } else {
                drainErrorStreamSnippet(range.getConnection());
            }
        } catch (Exception ignored) {
        }
        return -1L;
    }

    /**
     * Drains up to 4KB of an error response stream and closes it quietly so keep-alive
     * connections can be cleanly reused by the JVM pool.
     */
    public static String drainErrorStreamSnippet(HttpURLConnection conn) {
        if (conn == null) {
            return "";
        }
        InputStream err = conn.getErrorStream();
        if (err == null) {
            return "";
        }
        try (InputStream in = err) {
            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            byte[] buf = new byte[1024];
            int total = 0;
            int n;
            while (total < MAX_ERROR_DRAIN_BYTES && (n = in.read(buf, 0, Math.min(buf.length, MAX_ERROR_DRAIN_BYTES - total))) != -1) {
                baos.write(buf, 0, n);
                total += n;
            }
            return new String(baos.toByteArray(), StandardCharsets.UTF_8).trim();
        } catch (IOException ignored) {
            return "";
        }
    }

    /**
     * Quietly drains a small response stream (if any) and closes it without disconnecting
     * unnecessarily if drained cleanly, or disconnects on error.
     */
    public static void closeResponseQuietly(HttpURLConnection conn) {
        if (conn == null) {
            return;
        }
        try {
            int status = conn.getResponseCode();
            InputStream stream = (status >= 200 && status < 400) ? conn.getInputStream() : conn.getErrorStream();
            if (stream != null) {
                stream.close();
            }
        } catch (IOException ignored) {
        } finally {
            conn.disconnect();
        }
    }

    private static void drainRedirectAndRelease(HttpURLConnection conn) {
        boolean fullyDrained = false;
        try {
            InputStream stream = conn.getInputStream();
            if (stream != null) {
                try (InputStream in = stream) {
                    byte[] buf = new byte[1024];
                    int total = 0;
                    int n;
                    while (total < MAX_REDIRECT_DRAIN_BYTES && (n = in.read(buf)) != -1) {
                        total += n;
                    }
                    fullyDrained = (in.read() == -1);
                }
            } else {
                fullyDrained = true;
            }
        } catch (IOException ignored) {
            drainErrorStreamSnippet(conn);
        }
        if (!fullyDrained) {
            conn.disconnect();
        }
    }

    private HttpURLConnection openBaseConnection(URI uri, String method, Map<String, String> headers)
            throws IOException {
        URL url = uri.toURL();
        HttpURLConnection conn = (HttpURLConnection) url.openConnection(proxyConfig.getProxy());
        if (conn instanceof HttpsURLConnection) {
            HttpsURLConnection httpsConn = (HttpsURLConnection) conn;
            if (sslSocketFactory != null) {
                httpsConn.setSSLSocketFactory(sslSocketFactory);
            }
            if (hostnameVerifier != null) {
                httpsConn.setHostnameVerifier(hostnameVerifier);
            }
        }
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

    static URI parseAndValidateHttpUri(String urlStr) throws IOException {
        if (urlStr == null || urlStr.trim().isEmpty()) {
            throw new IOException("URL cannot be empty");
        }
        String sanitized = encodeUnsafeUrlChars(urlStr.trim());
        URI uri;
        try {
            uri = new URI(sanitized);
        } catch (URISyntaxException | IllegalArgumentException e) {
            throw new IOException("Invalid URL: " + urlStr, e);
        }
        validateHttpScheme(uri);
        if (uri.getHost() == null || uri.getHost().isEmpty()) {
            throw new IOException("URL missing host: " + urlStr);
        }
        return uri;
    }

    private static void validateHttpScheme(URI uri) throws IOException {
        String scheme = uri.getScheme();
        if (scheme == null || (!"http".equalsIgnoreCase(scheme) && !"https".equalsIgnoreCase(scheme))) {
            throw new IOException("Unsupported URL scheme (only http/https allowed): " + uri);
        }
    }

    /**
     * Resolves a Location header (possibly relative or containing raw spaces/UTF-8 chars)
     * against the current base URI.
     */
    static URI resolveRedirectUri(URI baseUri, String location) throws IOException {
        String raw = location.trim();
        String encoded = encodeUnsafeUrlChars(raw);
        try {
            URI locUri = new URI(encoded);
            return baseUri.resolve(locUri);
        } catch (URISyntaxException | IllegalArgumentException e) {
            throw new IOException("Invalid redirect Location header: " + location, e);
        }
    }

    /**
     * Percent-encodes raw characters commonly returned unescaped by non-compliant servers in URLs
     * or Location headers (spaces, non-ASCII UTF-8 bytes, brackets, braces, etc.) without double-encoding
     * existing valid %XX escapes or structural URI delimiters.
     */
    static String encodeUnsafeUrlChars(String raw) {
        if (raw == null || raw.isEmpty()) {
            return raw;
        }
        // Determine authority range (where IPv6 brackets '[' ']' are legal)
        int authorityStart = -1;
        int authorityEnd = -1;
        int schemeSep = raw.indexOf("://");
        if (schemeSep >= 0) {
            authorityStart = schemeSep + 3;
        } else if (raw.startsWith("//")) {
            authorityStart = 2;
        }
        if (authorityStart >= 0) {
            authorityEnd = raw.length();
            for (int j = authorityStart; j < raw.length(); j++) {
                char ch = raw.charAt(j);
                if (ch == '/' || ch == '?' || ch == '#') {
                    authorityEnd = j;
                    break;
                }
            }
        }

        StringBuilder sb = new StringBuilder(raw.length() + 16);
        int i = 0;
        while (i < raw.length()) {
            int cp = raw.codePointAt(i);
            int charCount = Character.charCount(cp);
            if (cp < 0x80) {
                char c = (char) cp;
                boolean inAuthority = authorityStart >= 0 && i >= authorityStart && i < authorityEnd;
                if (isAllowedAsciiUriChar(c, inAuthority)) {
                    sb.append(c);
                } else {
                    appendPercentEncodedByte(sb, c);
                }
            } else {
                byte[] utf8 = new String(Character.toChars(cp)).getBytes(StandardCharsets.UTF_8);
                for (byte b : utf8) {
                    appendPercentEncodedByte(sb, b & 0xFF);
                }
            }
            i += charCount;
        }
        return sb.toString();
    }

    private static boolean isAllowedAsciiUriChar(char c, boolean inAuthority) {
        if ((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9')) {
            return true;
        }
        if (c == '[' || c == ']') {
            return inAuthority;
        }
        switch (c) {
            case '-': case '.': case '_': case '~':
            case ':': case '/': case '?': case '#': case '@':
            case '!': case '$': case '&': case '\'': case '(': case ')':
            case '*': case '+': case ',': case ';': case '=': case '%':
                return true;
            default:
                return false;
        }
    }

    private static void appendPercentEncodedByte(StringBuilder sb, int b) {
        final char[] hex = "0123456789ABCDEF".toCharArray();
        sb.append('%');
        sb.append(hex[(b >> 4) & 0x0F]);
        sb.append(hex[b & 0x0F]);
    }

    static boolean isSameOrigin(URI a, URI b) {
        if (a == null || b == null) {
            return false;
        }
        String schemeA = a.getScheme() != null ? a.getScheme().toLowerCase(Locale.ROOT) : "";
        String schemeB = b.getScheme() != null ? b.getScheme().toLowerCase(Locale.ROOT) : "";
        if (!schemeA.equals(schemeB)) {
            return false;
        }
        String hostA = a.getHost() != null ? a.getHost().toLowerCase(Locale.ROOT) : "";
        String hostB = b.getHost() != null ? b.getHost().toLowerCase(Locale.ROOT) : "";
        if (!hostA.equals(hostB)) {
            return false;
        }
        return effectivePort(a, schemeA) == effectivePort(b, schemeB);
    }

    private static int effectivePort(URI uri, String lowerScheme) {
        int port = uri.getPort();
        if (port > 0) {
            return port;
        }
        if ("https".equals(lowerScheme)) {
            return 443;
        }
        if ("http".equals(lowerScheme)) {
            return 80;
        }
        return -1;
    }

    /**
     * Checks whether the target URI refers to a loopback, link-local, cloud-metadata, or RFC1918/ULA
     * private address. When resolveDns is true, resolves DNS A/AAAA records and returns true if
     * ANY resolved address is private/local.
     */
    public static boolean isPrivateOrLocalUri(URI uri, boolean resolveDns) {
        if (uri == null || uri.getHost() == null) {
            return false;
        }
        String host = uri.getHost().trim().toLowerCase(Locale.ROOT);
        if (host.startsWith("[") && host.endsWith("]") && host.length() > 2) {
            host = host.substring(1, host.length() - 1);
        }
        while (host.endsWith(".")) {
            host = host.substring(0, host.length() - 1);
        }
        if ("localhost".equals(host) || host.endsWith(".localhost") || host.endsWith(".local")) {
            return true;
        }

        // Fast check for IP literals even when DNS resolution is disabled (e.g. behind proxy)
        InetAddress literal = parseIpLiteralOrNull(host);
        if (literal != null) {
            return isPrivateOrLocalAddress(literal);
        }

        if (!resolveDns) {
            return false;
        }

        try {
            InetAddress[] addresses = InetAddress.getAllByName(host);
            for (InetAddress addr : addresses) {
                if (isPrivateOrLocalAddress(addr)) {
                    return true;
                }
            }
        } catch (UnknownHostException ignored) {
            // Let the actual connection fail naturally if host does not resolve
        }
        return false;
    }

    /**
     * Returns true if the InetAddress is loopback, any-local (0.0.0.0/::), link-local (169.254/16, fe80::/10),
     * site-local (10/8, 172.16/12, 192.168/16), IPv6 ULA (fc00::/7), CGNAT (100.64/10), or multicast.
     */
    public static boolean isPrivateOrLocalAddress(InetAddress addr) {
        if (addr == null) {
            return false;
        }
        if (addr.isAnyLocalAddress()
                || addr.isLoopbackAddress()
                || addr.isLinkLocalAddress()
                || addr.isSiteLocalAddress()
                || addr.isMulticastAddress()) {
            return true;
        }
        byte[] bytes = addr.getAddress();
        if (addr instanceof Inet4Address && bytes.length == 4) {
            int b0 = bytes[0] & 0xFF;
            int b1 = bytes[1] & 0xFF;
            // 0.0.0.0/8 ("this" network)
            if (b0 == 0) {
                return true;
            }
            // 100.64.0.0/10 (Carrier-grade NAT / shared address space)
            if (b0 == 100 && (b1 >= 64 && b1 <= 127)) {
                return true;
            }
            // 169.254.0.0/16 (link-local & cloud metadata 169.254.169.254)
            if (b0 == 169 && b1 == 254) {
                return true;
            }
            return false;
        }
        if (addr instanceof Inet6Address && bytes.length == 16) {
            int b0 = bytes[0] & 0xFF;
            // fc00::/7 Unique Local Address (ULA)
            if ((b0 & 0xFE) == 0xFC) {
                return true;
            }
            // IPv4-mapped IPv6 (::ffff:a.b.c.d)
            if (isIpv4MappedIpv6(bytes)) {
                byte[] v4 = new byte[4];
                System.arraycopy(bytes, 12, v4, 0, 4);
                try {
                    return isPrivateOrLocalAddress(InetAddress.getByAddress(v4));
                } catch (UnknownHostException ignored) {
                }
            }
        }
        return false;
    }

    private static boolean isIpv4MappedIpv6(byte[] b) {
        for (int i = 0; i < 10; i++) {
            if (b[i] != 0) {
                return false;
            }
        }
        return (b[10] & 0xFF) == 0xFF && (b[11] & 0xFF) == 0xFF;
    }

    private static InetAddress parseIpLiteralOrNull(String host) {
        // Basic check to avoid DNS lookup on hostnames
        boolean looksIpv6 = host.indexOf(':') >= 0;
        boolean looksIpv4 = true;
        if (!looksIpv6) {
            int dots = 0;
            for (int i = 0; i < host.length(); i++) {
                char c = host.charAt(i);
                if (c == '.') {
                    dots++;
                } else if (c < '0' || c > '9') {
                    looksIpv4 = false;
                    break;
                }
            }
            looksIpv4 = looksIpv4 && dots == 3;
        }
        if (!looksIpv4 && !looksIpv6) {
            return null;
        }
        try {
            return InetAddress.getByName(host);
        } catch (UnknownHostException e) {
            return null;
        }
    }

    /**
     * Validates an HTTP header name and value against CRLF/NUL header injection and empty names.
     *
     * @throws IllegalArgumentException if the header name or value is invalid
     */
    public static void validateHeader(String name, String value) {
        if (name == null || name.trim().isEmpty()) {
            throw new IllegalArgumentException("HTTP header name cannot be empty");
        }
        String trimmedName = name.trim();
        for (int i = 0; i < trimmedName.length(); i++) {
            char c = trimmedName.charAt(i);
            if (c <= 0x20 || c >= 0x7F || c == ':') {
                throw new IllegalArgumentException("Illegal character in HTTP header name: " + trimmedName);
            }
        }
        if (value != null) {
            for (int i = 0; i < value.length(); i++) {
                char c = value.charAt(i);
                if (c == '\r' || c == '\n' || c == '\0') {
                    throw new IllegalArgumentException("Illegal control character in HTTP header value for " + trimmedName);
                }
            }
        }
    }

    private static Map<String, String> copyAndValidateHeaders(Map<String, String> headers) throws IOException {
        Map<String, String> copy = new LinkedHashMap<String, String>();
        if (headers != null) {
            for (Map.Entry<String, String> entry : headers.entrySet()) {
                String k = entry.getKey();
                String v = entry.getValue();
                if (k == null || v == null) {
                    continue;
                }
                validateHeaderToken(k, "header name");
                validateHeaderToken(v, "header value for " + k);
                copy.put(k.trim(), v);
            }
        }
        return copy;
    }

    private static void validateHeaderToken(String value, String label) throws IOException {
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c == '\r' || c == '\n' || c == '\0') {
                throw new IOException("Illegal control character in HTTP " + label);
            }
        }
    }

    private static boolean containsHeaderIgnoreCase(Map<String, String> headers, String name) {
        for (String key : headers.keySet()) {
            if (name.equalsIgnoreCase(key)) {
                return true;
            }
        }
        return false;
    }

    private static void putIfAbsentIgnoreCase(Map<String, String> headers, String name, String value) {
        if (!containsHeaderIgnoreCase(headers, name)) {
            headers.put(name, value);
        }
    }

    private static void removeHeaderIgnoreCase(Map<String, String> headers, String name) {
        Iterator<String> it = headers.keySet().iterator();
        while (it.hasNext()) {
            if (name.equalsIgnoreCase(it.next())) {
                it.remove();
            }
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
        if (contentEncoding != null && contentEncoding.toLowerCase(Locale.ROOT).contains("gzip")) {
            stream = new GZIPInputStream(rawStream);
        }
        try (InputStream in = stream) {
            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) != -1) {
                baos.write(buf, 0, n);
            }
            return new String(baos.toByteArray(), StandardCharsets.UTF_8);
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

    /**
     * Wraps an opened HTTP connection along with its resolved final URL, HTTP status code,
     * and redirect history.
     */
    public static final class OpenedConnection implements AutoCloseable {
        private final HttpURLConnection connection;
        private final String finalUrl;
        private final int statusCode;
        private final int redirectCount;
        private final List<String> redirectChain;

        public OpenedConnection(HttpURLConnection connection,
                                String finalUrl,
                                int statusCode,
                                int redirectCount,
                                List<String> redirectChain) {
            this.connection = connection;
            this.finalUrl = finalUrl;
            this.statusCode = statusCode;
            this.redirectCount = redirectCount;
            this.redirectChain = redirectChain != null
                    ? Collections.unmodifiableList(new ArrayList<String>(redirectChain))
                    : Collections.<String>emptyList();
        }

        public HttpURLConnection getConnection() {
            return connection;
        }

        public String getFinalUrl() {
            return finalUrl;
        }

        public int getStatusCode() {
            return statusCode;
        }

        public int getRedirectCount() {
            return redirectCount;
        }

        public List<String> getRedirectChain() {
            return redirectChain;
        }

        @Override
        public void close() {
            connection.disconnect();
        }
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
