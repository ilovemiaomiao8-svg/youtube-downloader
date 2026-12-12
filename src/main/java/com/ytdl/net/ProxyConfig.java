package com.ytdl.net;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.Authenticator;
import java.net.InetSocketAddress;
import java.net.PasswordAuthentication;
import java.net.Proxy;
import java.net.ProxySelector;
import java.net.URI;
import java.nio.charset.Charset;
import java.util.Base64;
import java.util.List;
import java.util.Locale;

/**
 * Resolves HTTP/SOCKS proxy configuration from CLI arguments, environment variables,
 * or Windows system proxy settings.
 */
public final class ProxyConfig {

    private final Proxy proxy;
    private final String sourceDescription;
    private final String username;
    private final String password;

    private ProxyConfig(Proxy proxy, String sourceDescription, String username, String password) {
        this.proxy = proxy != null ? proxy : Proxy.NO_PROXY;
        this.sourceDescription = sourceDescription;
        this.username = username;
        this.password = password;
    }

    public static ProxyConfig direct() {
        return new ProxyConfig(Proxy.NO_PROXY, "Direct (no proxy)", null, null);
    }

    /**
     * Resolves proxy in priority order:
     * 1. --no-proxy -> direct
     * 2. --proxy <spec> -> explicit proxy
     * 3. Environment variables (HTTPS_PROXY, HTTP_PROXY, ALL_PROXY)
     * 4. Windows Registry system proxy (ProxyEnable / ProxyServer)
     * 5. JVM default ProxySelector
     */
    public static ProxyConfig resolve(String cliProxySpec, boolean noProxy) {
        if (noProxy) {
            return new ProxyConfig(Proxy.NO_PROXY, "Direct (--no-proxy)", null, null);
        }

        if (cliProxySpec != null && !cliProxySpec.trim().isEmpty()) {
            return parseProxySpec(cliProxySpec.trim(), "CLI option");
        }

        String[] envKeys = {"HTTPS_PROXY", "https_proxy", "HTTP_PROXY", "http_proxy", "ALL_PROXY", "all_proxy"};
        for (String key : envKeys) {
            String val = System.getenv(key);
            if (val != null && !val.trim().isEmpty()) {
                try {
                    return parseProxySpec(val.trim(), "Env var " + key);
                } catch (IllegalArgumentException ignored) {
                }
            }
        }

        // Check Windows Internet Settings Registry directly (reliable on Windows 10/11)
        if (isWindows()) {
            ProxyConfig winProxy = detectWindowsRegistryProxy();
            if (winProxy != null) {
                return winProxy;
            }
        }

        // Fallback to JVM ProxySelector
        try {
            ProxySelector selector = ProxySelector.getDefault();
            if (selector != null) {
                List<Proxy> proxies = selector.select(URI.create("https://www.youtube.com"));
                if (proxies != null) {
                    for (Proxy p : proxies) {
                        if (p != null && p.type() != Proxy.Type.DIRECT && p.address() instanceof InetSocketAddress) {
                            InetSocketAddress addr = (InetSocketAddress) p.address();
                            return new ProxyConfig(p,
                                    "System proxy (" + p.type() + " " + addr.getHostString() + ":" + addr.getPort() + ")",
                                    null, null);
                        }
                    }
                }
            }
        } catch (Exception ignored) {
        }

        return direct();
    }

    /**
     * Parses a proxy URL or host:port specification.
     * Supports: http://host:port, https://host:port, socks5://host:port, socks://host:port,
     * host:port, and http://user:pass@host:port.
     */
    public static ProxyConfig parseProxySpec(String spec, String source) {
        if (spec == null || spec.trim().isEmpty()) {
            throw new IllegalArgumentException("Proxy address cannot be empty");
        }
        String raw = spec.trim();

        // Handle Windows per-protocol syntax like "http=127.0.0.1:7897;https=127.0.0.1:7897"
        if (raw.contains("=") && !raw.contains("://")) {
            raw = extractFromWindowsPerProtocol(raw);
            if (raw == null) {
                throw new IllegalArgumentException("Unable to parse system proxy format: " + spec);
            }
        }

        String normalized = raw.contains("://") ? raw : "http://" + raw;
        URI uri;
        try {
            uri = URI.create(normalized);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("Invalid proxy URL: " + spec + " (example: http://127.0.0.1:7897)", e);
        }

        String scheme = uri.getScheme() != null ? uri.getScheme().toLowerCase(Locale.ROOT) : "http";
        String host = uri.getHost();
        int port = uri.getPort();
        if (host == null || host.isEmpty() || port <= 0 || port > 65535) {
            throw new IllegalArgumentException("Invalid proxy host or port: " + spec + " (example: http://127.0.0.1:7897)");
        }

        Proxy.Type type;
        if ("socks".equals(scheme) || "socks5".equals(scheme) || "socks4".equals(scheme)) {
            type = Proxy.Type.SOCKS;
        } else if ("http".equals(scheme) || "https".equals(scheme)) {
            type = Proxy.Type.HTTP;
        } else {
            throw new IllegalArgumentException("Unsupported proxy scheme: " + scheme + " (supported: http, socks5)");
        }

        String user = null;
        String pass = null;
        String userInfo = uri.getUserInfo();
        if (userInfo != null && !userInfo.isEmpty()) {
            int colon = userInfo.indexOf(':');
            if (colon >= 0) {
                user = userInfo.substring(0, colon);
                pass = userInfo.substring(colon + 1);
            } else {
                user = userInfo;
                pass = "";
            }
        }

        Proxy proxy = new Proxy(type, new InetSocketAddress(host, port));
        String desc = source + " (" + type + " " + host + ":" + port + ")";
        ProxyConfig config = new ProxyConfig(proxy, desc, user, pass);
        config.installAuthenticatorIfNeeded();
        return config;
    }

    private static String extractFromWindowsPerProtocol(String raw) {
        String httpsCandidate = null;
        String httpCandidate = null;
        String socksCandidate = null;
        String[] entries = raw.split(";");
        for (String entry : entries) {
            String trimmed = entry.trim();
            int eq = trimmed.indexOf('=');
            if (eq > 0 && eq + 1 < trimmed.length()) {
                String proto = trimmed.substring(0, eq).trim().toLowerCase(Locale.ROOT);
                String target = trimmed.substring(eq + 1).trim();
                if ("https".equals(proto)) {
                    httpsCandidate = "http://" + target;
                } else if ("http".equals(proto)) {
                    httpCandidate = "http://" + target;
                } else if ("socks".equals(proto)) {
                    socksCandidate = "socks5://" + target;
                }
            }
        }
        if (httpsCandidate != null) {
            return httpsCandidate;
        }
        if (httpCandidate != null) {
            return httpCandidate;
        }
        return socksCandidate;
    }

    private static ProxyConfig detectWindowsRegistryProxy() {
        String key = "HKCU\\Software\\Microsoft\\Windows\\CurrentVersion\\Internet Settings";
        String enabled = queryRegistryValue(key, "ProxyEnable");
        if (enabled == null || (!"0x1".equalsIgnoreCase(enabled) && !"1".equals(enabled))) {
            return null;
        }
        String server = queryRegistryValue(key, "ProxyServer");
        if (server == null || server.trim().isEmpty()) {
            return null;
        }
        try {
            return parseProxySpec(server.trim(), "Auto-detected Windows system proxy");
        } catch (IllegalArgumentException ignored) {
            return null;
        }
    }

    private static String queryRegistryValue(String key, String valueName) {
        Process proc = null;
        try {
            ProcessBuilder pb = new ProcessBuilder("reg", "query", key, "/v", valueName);
            pb.redirectErrorStream(true);
            proc = pb.start();
            BufferedReader reader = new BufferedReader(
                    new InputStreamReader(proc.getInputStream(), Charset.defaultCharset()));
            String line;
            while ((line = reader.readLine()) != null) {
                String trimmed = line.trim();
                if (trimmed.toLowerCase(Locale.ROOT).startsWith(valueName.toLowerCase(Locale.ROOT))) {
                    // Format: ProxyServer    REG_SZ    127.0.0.1:7897
                    String[] parts = trimmed.split("\\s+", 3);
                    if (parts.length == 3) {
                        return parts[2].trim();
                    }
                }
            }
            proc.waitFor();
        } catch (Exception ignored) {
        } finally {
            if (proc != null) {
                proc.destroy();
            }
        }
        return null;
    }

    private static boolean isWindows() {
        String os = System.getProperty("os.name", "");
        return os.toLowerCase(Locale.ROOT).contains("win");
    }

    private void installAuthenticatorIfNeeded() {
        if (username != null) {
            final String u = username;
            final char[] p = password != null ? password.toCharArray() : new char[0];
            Authenticator.setDefault(new Authenticator() {
                @Override
                protected PasswordAuthentication getPasswordAuthentication() {
                    if (getRequestorType() == RequestorType.PROXY) {
                        return new PasswordAuthentication(u, p);
                    }
                    return null;
                }
            });
        }
    }

    public Proxy getProxy() {
        return proxy;
    }

    public boolean isDirect() {
        return proxy.type() == Proxy.Type.DIRECT;
    }

    public String getSourceDescription() {
        return sourceDescription;
    }

    public String getProxyAuthorizationHeader() {
        if (username == null || proxy.type() != Proxy.Type.HTTP) {
            return null;
        }
        String creds = username + ":" + (password != null ? password : "");
        return "Basic " + Base64.getEncoder().encodeToString(creds.getBytes(Charset.forName("UTF-8")));
    }

    /**
     * Formats this proxy as a CLI-compatible URL (e.g. {@code http://127.0.0.1:7890} or
     * {@code socks5://127.0.0.1:7897}) for external tools such as {@code yt-dlp}, or {@code null} for direct.
     */
    public String toProxyUrl() {
        if (isDirect() || !(proxy.address() instanceof InetSocketAddress)) {
            return null;
        }
        InetSocketAddress addr = (InetSocketAddress) proxy.address();
        String scheme = proxy.type() == Proxy.Type.SOCKS ? "socks5" : "http";
        String auth = "";
        if (username != null && !username.isEmpty()) {
            auth = username + ":" + (password != null ? password : "") + "@";
        }
        return scheme + "://" + auth + addr.getHostString() + ":" + addr.getPort();
    }
}
