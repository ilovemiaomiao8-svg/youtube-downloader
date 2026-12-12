package com.ytdl.nas.security;

import com.ytdl.nas.NasConfig;
import com.ytdl.net.HttpHelper;
import com.ytdl.net.ProxyConfig;

import javax.net.ssl.HostnameVerifier;
import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SSLContext;
import java.io.IOException;
import java.net.HttpURLConnection;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.ProxySelector;
import java.net.SocketAddress;
import java.net.URI;
import java.net.URL;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.Collections;
import java.util.List;
import java.util.Map;

/**
 * Isolated network factory for Synology NAS connections.
 * <p>
 * Security & LAN isolation guarantees:
 * <ul>
 *   <li>Always bypasses global/YouTube proxy by default ({@link ProxyConfig#direct()}) unless the
 *       user explicitly configures {@link NasConfig#getNasProxyUrl()}.</li>
 *   <li>Always sets {@code blockPrivateNet = false} so LAN/RFC1918/Tailscale NAS hosts work even
 *       when global SSRF private-net blocking is enabled for public HTTP downloads.</li>
 *   <li>Disables automatic redirects on authenticated connections to prevent cross-origin
 *       credential/cookie leakage.</li>
 *   <li>Applies {@link NasTlsManager} TOFU SHA-256 certificate pinning consistently across
 *       {@link HttpURLConnection}, {@link HttpHelper}, and JDK 21 {@link HttpClient}.</li>
 * </ul>
 */
public final class NasHttpFactory {

    public static final int DEFAULT_CONNECT_TIMEOUT_MS = 10_000;
    public static final int DEFAULT_API_READ_TIMEOUT_MS = 30_000;
    public static final int DEFAULT_UPLOAD_READ_TIMEOUT_MS = 300_000;

    private NasHttpFactory() {
    }

    /**
     * Resolves the NAS-dedicated {@link ProxyConfig}. Always returns {@link ProxyConfig#direct()}
     * when {@code nasProxyUrl} is empty so global/YouTube proxies never hijack LAN NAS traffic.
     */
    public static ProxyConfig resolveNasProxy(NasConfig config) {
        if (config == null || config.getNasProxyUrl() == null || config.getNasProxyUrl().trim().isEmpty()) {
            return ProxyConfig.direct();
        }
        return ProxyConfig.resolve(config.getNasProxyUrl().trim(), false);
    }

    /**
     * Builds an isolated {@link HttpHelper} suitable for {@code NAS_PULL} downloads via
     * {@code DirectFileService} / {@code ChunkedDownloader} (forced {@code blockPrivateNet=false},
     * isolated proxy, and TOFU TLS).
     */
    public static HttpHelper createPullHttpHelper(NasConfig config,
                                                  int connectTimeoutMs,
                                                  int readTimeoutMs) throws IOException {
        ProxyConfig proxy = resolveNasProxy(config);
        HttpHelper helper = new HttpHelper(proxy, connectTimeoutMs, readTimeoutMs, null, false);
        if (config != null && config.isUseHttps()) {
            int port = config.getProtocol() == NasConfig.NasProtocol.WEBDAV
                    ? config.getWebdavPort()
                    : config.getPort();
            SSLContext ssl = NasTlsManager.buildSslContext(config.getHost(), port, config.getTrustedCertSha256());
            HostnameVerifier verifier = NasTlsManager.buildHostnameVerifier(config.getTrustedCertSha256());
            helper = helper.withTls(ssl.getSocketFactory(), verifier);
        }
        return helper;
    }

    /**
     * Opens a raw {@link HttpURLConnection} for DSM API calls or fixed-length streaming uploads.
     * Automatic redirect following is explicitly disabled to prevent credential leakage.
     */
    public static HttpURLConnection openConnection(URI uri,
                                                   String method,
                                                   NasConfig config,
                                                   int connectTimeoutMs,
                                                   int readTimeoutMs,
                                                   Map<String, String> headers) throws IOException {
        ProxyConfig proxy = resolveNasProxy(config);
        URL url = uri.toURL();
        HttpURLConnection conn = (HttpURLConnection) url.openConnection(proxy.getProxy());
        conn.setInstanceFollowRedirects(false);
        conn.setRequestMethod(method);
        conn.setConnectTimeout(Math.max(1_000, connectTimeoutMs));
        conn.setReadTimeout(Math.max(1_000, readTimeoutMs));
        conn.setUseCaches(false);

        if (conn instanceof HttpsURLConnection && config != null) {
            HttpsURLConnection https = (HttpsURLConnection) conn;
            int port = uri.getPort() > 0 ? uri.getPort() : 443;
            SSLContext ssl = NasTlsManager.buildSslContext(uri.getHost(), port, config.getTrustedCertSha256());
            https.setSSLSocketFactory(ssl.getSocketFactory());
            https.setHostnameVerifier(NasTlsManager.buildHostnameVerifier(config.getTrustedCertSha256()));
        }

        String proxyAuth = proxy.getProxyAuthorizationHeader();
        if (proxyAuth != null) {
            conn.setRequestProperty("Proxy-Authorization", proxyAuth);
        }
        conn.setRequestProperty("User-Agent", "ytdl-synology-client/1.1");
        if (headers != null) {
            for (Map.Entry<String, String> e : headers.entrySet()) {
                if (e.getKey() != null && e.getValue() != null) {
                    HttpHelper.validateHeader(e.getKey(), e.getValue());
                    conn.setRequestProperty(e.getKey(), e.getValue());
                }
            }
        }
        return conn;
    }

    /**
     * Builds a JDK 21 {@link HttpClient} for Synology WebDAV locked to {@code HTTP_1_1},
     * {@code Redirect.NEVER}, isolated proxy, and TOFU TLS.
     */
    public static HttpClient createWebDavHttpClient(NasConfig config, int connectTimeoutMs) throws IOException {
        ProxyConfig proxy = resolveNasProxy(config);
        HttpClient.Builder builder = HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                .followRedirects(HttpClient.Redirect.NEVER)
                .connectTimeout(Duration.ofMillis(Math.max(1_000, connectTimeoutMs)))
                .proxy(toProxySelector(proxy));

        if (config != null && config.isUseHttps()) {
            SSLContext ssl = NasTlsManager.buildSslContext(
                    config.getHost(), config.getWebdavPort(), config.getTrustedCertSha256());
            builder.sslContext(ssl);
        }
        return builder.build();
    }

    private static ProxySelector toProxySelector(ProxyConfig proxyConfig) {
        if (proxyConfig == null || proxyConfig.isDirect() || proxyConfig.getProxy() == Proxy.NO_PROXY) {
            return new ProxySelector() {
                @Override
                public List<Proxy> select(URI uri) {
                    return Collections.singletonList(Proxy.NO_PROXY);
                }

                @Override
                public void connectFailed(URI uri, SocketAddress sa, IOException ioe) {
                }
            };
        }
        Proxy p = proxyConfig.getProxy();
        if (p.address() instanceof InetSocketAddress) {
            return ProxySelector.of((InetSocketAddress) p.address());
        }
        return new ProxySelector() {
            @Override
            public List<Proxy> select(URI uri) {
                return Collections.singletonList(p);
            }

            @Override
            public void connectFailed(URI uri, SocketAddress sa, IOException ioe) {
            }
        };
    }

    /**
     * Builds the base DSM URI (e.g. {@code https://192.168.1.10:5001}) from {@link NasConfig}.
     */
    public static URI buildDsmBaseUri(NasConfig config) throws IOException {
        return buildBaseUri(config, config != null ? config.getPort() : 5001);
    }

    /**
     * Builds the base WebDAV URI (e.g. {@code https://192.168.1.10:5006}) from {@link NasConfig}.
     */
    public static URI buildWebDavBaseUri(NasConfig config) throws IOException {
        return buildBaseUri(config, config != null ? config.getWebdavPort() : 5006);
    }

    private static URI buildBaseUri(NasConfig config, int port) throws IOException {
        if (config == null || config.getHost() == null || config.getHost().trim().isEmpty()) {
            throw new IOException("NAS host is not configured");
        }
        String rawHost = config.getHost().trim();
        // Strip accidental scheme if user typed https://192.168.1.10
        String host = rawHost;
        boolean https = config.isUseHttps();
        if (host.startsWith("https://")) {
            https = true;
            host = host.substring(8);
        } else if (host.startsWith("http://")) {
            https = false;
            host = host.substring(7);
        }
        int slash = host.indexOf('/');
        if (slash >= 0) {
            host = host.substring(0, slash);
        }
        // Strip accidental embedded port
        if (!host.startsWith("[") && host.contains(":")) {
            int colon = host.lastIndexOf(':');
            String portPart = host.substring(colon + 1);
            try {
                int parsedPort = Integer.parseInt(portPart);
                if (parsedPort > 0 && parsedPort <= 65535) {
                    port = parsedPort;
                    host = host.substring(0, colon);
                }
            } catch (NumberFormatException ignored) {
            }
        }
        if (host.isEmpty()) {
            throw new IOException("Invalid NAS host: " + rawHost);
        }
        String scheme = https ? "https" : "http";
        try {
            return new URI(scheme, null, host, port, null, null, null);
        } catch (Exception e) {
            throw new IOException("Invalid NAS server URI for host '" + rawHost + "' port " + port, e);
        }
    }
}
