package com.ytdl.nas.security;

import java.io.IOException;
import java.security.cert.X509Certificate;
import java.util.Date;

/**
 * Raised when an HTTPS Synology NAS presents an untrusted self-signed certificate (first-time TOFU)
 * or a certificate whose SHA-256 fingerprint differs from the previously pinned fingerprint.
 */
public final class NasTlsException extends IOException {

    private final String host;
    private final int port;
    private final String sha256Fingerprint;
    private final String expectedFingerprint;
    private final boolean fingerprintChanged;
    private final String subjectDn;
    private final String issuerDn;
    private final Date notBefore;
    private final Date notAfter;

    public NasTlsException(String message,
                           String host,
                           int port,
                           String sha256Fingerprint,
                           String expectedFingerprint,
                           boolean fingerprintChanged,
                           X509Certificate leafCert,
                           Throwable cause) {
        super(message, cause);
        this.host = host != null ? host : "";
        this.port = port;
        this.sha256Fingerprint = sha256Fingerprint != null ? sha256Fingerprint : "";
        this.expectedFingerprint = expectedFingerprint != null ? expectedFingerprint : "";
        this.fingerprintChanged = fingerprintChanged;
        this.subjectDn = leafCert != null && leafCert.getSubjectX500Principal() != null
                ? leafCert.getSubjectX500Principal().getName() : "";
        this.issuerDn = leafCert != null && leafCert.getIssuerX500Principal() != null
                ? leafCert.getIssuerX500Principal().getName() : "";
        this.notBefore = leafCert != null ? leafCert.getNotBefore() : null;
        this.notAfter = leafCert != null ? leafCert.getNotAfter() : null;
    }

    public String getHost() {
        return host;
    }

    public int getPort() {
        return port;
    }

    public String getSha256Fingerprint() {
        return sha256Fingerprint;
    }

    public String getExpectedFingerprint() {
        return expectedFingerprint;
    }

    public boolean isFingerprintChanged() {
        return fingerprintChanged;
    }

    public String getSubjectDn() {
        return subjectDn;
    }

    public String getIssuerDn() {
        return issuerDn;
    }

    public Date getNotBefore() {
        return notBefore != null ? new Date(notBefore.getTime()) : null;
    }

    public Date getNotAfter() {
        return notAfter != null ? new Date(notAfter.getTime()) : null;
    }
}
