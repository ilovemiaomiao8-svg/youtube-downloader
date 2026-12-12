package com.ytdl.nas.security;

import javax.net.ssl.HostnameVerifier;
import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLEngine;
import javax.net.ssl.SSLPeerUnverifiedException;
import javax.net.ssl.SSLSession;
import javax.net.ssl.TrustManager;
import javax.net.ssl.TrustManagerFactory;
import javax.net.ssl.X509ExtendedTrustManager;
import javax.net.ssl.X509TrustManager;
import java.io.IOException;
import java.net.Socket;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.security.cert.Certificate;
import java.security.cert.CertificateException;
import java.security.cert.X509Certificate;
import java.util.Locale;

/**
 * Trust-On-First-Use (TOFU) SHA-256 certificate pinning manager for Synology HTTPS connections.
 * <ul>
 *   <li>First delegates to the JVM system default {@link X509ExtendedTrustManager} so valid
 *       CA-signed / Let's Encrypt certificates pass seamlessly with full hostname verification.</li>
 *   <li>If system trust rejects the certificate (typical for Synology self-signed LAN certs),
 *       computes the leaf certificate's SHA-256 fingerprint:
 *       <ul>
 *         <li>Matches {@code trustedCertSha256} → accepted (including LAN IP connections).</li>
 *         <li>Empty {@code trustedCertSha256} → rejected with {@link NasTlsException}
 *             ({@code fingerprintChanged == false}) so UI/CLI can prompt the user to pin it.</li>
 *         <li>Differs from {@code trustedCertSha256} → rejected with {@link NasTlsException}
 *             ({@code fingerprintChanged == true}) alerting potential MITM or cert rotation.</li>
 *       </ul>
 *   </li>
 * </ul>
 * Works consistently across both {@link HttpsURLConnection} and JDK 21 {@link java.net.http.HttpClient}.
 */
public final class NasTlsManager {

    private NasTlsManager() {
    }

    /**
     * Builds an {@link SSLContext} implementing system-first + TOFU SHA-256 pinning.
     */
    public static SSLContext buildSslContext(String host, int port, String trustedCertSha256) throws IOException {
        try {
            X509TrustManager systemTm = loadSystemDefaultTrustManager();
            TofuTrustManager tofuTm = new TofuTrustManager(systemTm, host, port, trustedCertSha256);
            SSLContext ctx = SSLContext.getInstance("TLS");
            ctx.init(null, new TrustManager[]{tofuTm}, new SecureRandom());
            return ctx;
        } catch (GeneralSecurityException e) {
            throw new IOException("Failed to initialize NAS TLS context: " + e.getMessage(), e);
        }
    }

    /**
     * Builds a {@link HostnameVerifier} for {@link HttpsURLConnection} that defers to the default
     * verifier first, and only permits hostname mismatch (e.g. connecting to a LAN IP against a
     * self-signed cert whose CN is {@code synology.com}) when the peer leaf certificate matches
     * the explicitly pinned SHA-256 fingerprint.
     */
    public static HostnameVerifier buildHostnameVerifier(String trustedCertSha256) {
        final String pinnedNormalized = normalizeFingerprint(trustedCertSha256);
        final HostnameVerifier defaultVerifier = HttpsURLConnection.getDefaultHostnameVerifier();
        return (String hostname, SSLSession session) -> {
            if (defaultVerifier.verify(hostname, session)) {
                return true;
            }
            if (pinnedNormalized.isEmpty()) {
                return false;
            }
            try {
                Certificate[] peerCerts = session.getPeerCertificates();
                if (peerCerts != null && peerCerts.length > 0 && peerCerts[0] instanceof X509Certificate) {
                    String peerFp = normalizeFingerprint(computeSha256Fingerprint((X509Certificate) peerCerts[0]));
                    return pinnedNormalized.equals(peerFp);
                }
            } catch (SSLPeerUnverifiedException | CertificateException ignored) {
            }
            return false;
        };
    }

    /**
     * Computes an uppercase colon-separated SHA-256 fingerprint (e.g. {@code AA:BB:CC:...}).
     */
    public static String computeSha256Fingerprint(X509Certificate cert) throws CertificateException {
        if (cert == null) {
            throw new CertificateException("Certificate is null");
        }
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] digest = md.digest(cert.getEncoded());
            StringBuilder sb = new StringBuilder(digest.length * 3);
            for (int i = 0; i < digest.length; i++) {
                if (i > 0) {
                    sb.append(':');
                }
                sb.append(String.format(Locale.ROOT, "%02X", digest[i] & 0xFF));
            }
            return sb.toString();
        } catch (Exception e) {
            throw new CertificateException("Failed to compute certificate SHA-256 fingerprint", e);
        }
    }

    /**
     * Normalizes a SHA-256 fingerprint by removing colons/spaces/prefixes and uppercasing.
     */
    public static String normalizeFingerprint(String raw) {
        if (raw == null || raw.trim().isEmpty()) {
            return "";
        }
        String s = raw.trim();
        if (s.toLowerCase(Locale.ROOT).startsWith("sha256:")) {
            s = s.substring(7);
        } else if (s.toLowerCase(Locale.ROOT).startsWith("sha-256:")) {
            s = s.substring(8);
        }
        return s.replaceAll("[:\\s-]", "").toUpperCase(Locale.ROOT);
    }

    /**
     * Formats a normalized 64-hex SHA-256 string into colon-separated pairs ({@code AA:BB:...}).
     */
    public static String formatFingerprintColonHex(String raw) {
        String norm = normalizeFingerprint(raw);
        if (norm.length() != 64) {
            return raw != null ? raw.trim() : "";
        }
        StringBuilder sb = new StringBuilder(95);
        for (int i = 0; i < norm.length(); i += 2) {
            if (i > 0) {
                sb.append(':');
            }
            sb.append(norm, i, i + 2);
        }
        return sb.toString();
    }

    /**
     * Walks the causal chain of a TLS failure to extract an underlying {@link NasTlsException}, if any.
     */
    public static NasTlsException unwrapTlsException(Throwable throwable) {
        Throwable curr = throwable;
        int depth = 0;
        while (curr != null && depth < 16) {
            if (curr instanceof NasTlsException) {
                return (NasTlsException) curr;
            }
            curr = curr.getCause();
            depth++;
        }
        return null;
    }

    private static X509TrustManager loadSystemDefaultTrustManager() throws GeneralSecurityException {
        TrustManagerFactory tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        tmf.init((KeyStore) null);
        for (TrustManager tm : tmf.getTrustManagers()) {
            if (tm instanceof X509TrustManager) {
                return (X509TrustManager) tm;
            }
        }
        throw new GeneralSecurityException("No default X509TrustManager available");
    }

    private static final class TofuTrustManager extends X509ExtendedTrustManager {
        private final X509TrustManager systemTm;
        private final String host;
        private final int port;
        private final String expectedDisplay;
        private final String expectedNormalized;

        TofuTrustManager(X509TrustManager systemTm, String host, int port, String trustedCertSha256) {
            this.systemTm = systemTm;
            this.host = host != null ? host : "";
            this.port = port;
            this.expectedNormalized = normalizeFingerprint(trustedCertSha256);
            this.expectedDisplay = formatFingerprintColonHex(trustedCertSha256);
        }

        @Override
        public void checkClientTrusted(X509Certificate[] chain, String authType) throws CertificateException {
            systemTm.checkClientTrusted(chain, authType);
        }

        @Override
        public void checkClientTrusted(X509Certificate[] chain, String authType, Socket socket) throws CertificateException {
            if (systemTm instanceof X509ExtendedTrustManager) {
                ((X509ExtendedTrustManager) systemTm).checkClientTrusted(chain, authType, socket);
            } else {
                systemTm.checkClientTrusted(chain, authType);
            }
        }

        @Override
        public void checkClientTrusted(X509Certificate[] chain, String authType, SSLEngine engine) throws CertificateException {
            if (systemTm instanceof X509ExtendedTrustManager) {
                ((X509ExtendedTrustManager) systemTm).checkClientTrusted(chain, authType, engine);
            } else {
                systemTm.checkClientTrusted(chain, authType);
            }
        }

        @Override
        public void checkServerTrusted(X509Certificate[] chain, String authType) throws CertificateException {
            try {
                systemTm.checkServerTrusted(chain, authType);
            } catch (CertificateException systemError) {
                verifyTofuPin(chain, systemError);
            }
        }

        @Override
        public void checkServerTrusted(X509Certificate[] chain, String authType, Socket socket) throws CertificateException {
            try {
                if (systemTm instanceof X509ExtendedTrustManager) {
                    ((X509ExtendedTrustManager) systemTm).checkServerTrusted(chain, authType, socket);
                } else {
                    systemTm.checkServerTrusted(chain, authType);
                }
            } catch (CertificateException systemError) {
                verifyTofuPin(chain, systemError);
            }
        }

        @Override
        public void checkServerTrusted(X509Certificate[] chain, String authType, SSLEngine engine) throws CertificateException {
            try {
                if (systemTm instanceof X509ExtendedTrustManager) {
                    ((X509ExtendedTrustManager) systemTm).checkServerTrusted(chain, authType, engine);
                } else {
                    systemTm.checkServerTrusted(chain, authType);
                }
            } catch (CertificateException systemError) {
                verifyTofuPin(chain, systemError);
            }
        }

        private void verifyTofuPin(X509Certificate[] chain, CertificateException systemError) throws CertificateException {
            if (chain == null || chain.length == 0 || chain[0] == null) {
                throw systemError;
            }
            X509Certificate leaf = chain[0];
            String actualColonHex = computeSha256Fingerprint(leaf);
            String actualNormalized = normalizeFingerprint(actualColonHex);

            if (!expectedNormalized.isEmpty() && expectedNormalized.equals(actualNormalized)) {
                return; // Explicitly pinned leaf certificate matches
            }

            boolean changed = !expectedNormalized.isEmpty();
            String msg = changed
                    ? ("NAS HTTPS 证书指纹已变更！预期 " + expectedDisplay + "，实际 " + actualColonHex
                    + "。如非主动更换群晖证书，请警惕中间人攻击。")
                    : ("群晖 NAS 使用自签名或不受系统信任的 HTTPS 证书，SHA-256 指纹为 " + actualColonHex
                    + "。请核对并确认信任后再连接。");

            NasTlsException tlsEx = new NasTlsException(
                    msg, host, port, actualColonHex, expectedDisplay, changed, leaf, systemError);
            throw new CertificateException(msg, tlsEx);
        }

        @Override
        public X509Certificate[] getAcceptedIssuers() {
            return systemTm.getAcceptedIssuers();
        }
    }
}
