package com.ytdl.net;

import java.time.Duration;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;

/**
 * Immutable metadata snapshot obtained by probing a direct HTTP/HTTPS file URL.
 */
public final class DirectFileMetadata {

    public enum FilenameSource {
        CONTENT_DISPOSITION_STAR,
        CONTENT_DISPOSITION,
        URL_QUERY,
        URL_PATH,
        FALLBACK
    }

    private final String sourceUrl;
    private final String finalUrl;
    private final long contentLength;
    private final boolean supportsRange;
    private final String suggestedFilename;
    private final FilenameSource filenameSource;
    private final String contentDisposition;
    private final String contentType;
    private final String rawContentType;
    private final String contentEncoding;
    private final String etag;
    private final boolean etagWeak;
    private final String lastModified;
    private final String serverDate;
    private final String serverDigest;
    private final boolean htmlWarning;
    private final boolean torrentContent;
    private final int probeStatusCode;

    private DirectFileMetadata(Builder b) {
        this.sourceUrl = b.sourceUrl;
        this.finalUrl = b.finalUrl != null ? b.finalUrl : b.sourceUrl;
        this.contentLength = b.contentLength;
        this.supportsRange = b.supportsRange;
        this.suggestedFilename = b.suggestedFilename;
        this.filenameSource = b.filenameSource != null ? b.filenameSource : FilenameSource.FALLBACK;
        this.contentDisposition = b.contentDisposition;
        this.contentType = b.contentType;
        this.rawContentType = b.rawContentType;
        this.contentEncoding = b.contentEncoding;
        this.etag = b.etag;
        this.etagWeak = b.etagWeak;
        this.lastModified = b.lastModified;
        this.serverDate = b.serverDate;
        this.serverDigest = b.serverDigest;
        this.htmlWarning = b.htmlWarning;
        this.torrentContent = b.torrentContent;
        this.probeStatusCode = b.probeStatusCode;
    }

    public static Builder builder(String sourceUrl) {
        return new Builder(sourceUrl);
    }

    public String getSourceUrl() {
        return sourceUrl;
    }

    public String getFinalUrl() {
        return finalUrl;
    }

    /** Total length in bytes, 0 for confirmed empty files, or -1 if unknown. */
    public long getContentLength() {
        return contentLength;
    }

    public boolean isKnownLength() {
        return contentLength >= 0;
    }

    public boolean isEmptyFile() {
        return contentLength == 0;
    }

    public boolean isSupportsRange() {
        return supportsRange;
    }

    public String getSuggestedFilename() {
        return suggestedFilename;
    }

    public FilenameSource getFilenameSource() {
        return filenameSource;
    }

    public String getContentDisposition() {
        return contentDisposition;
    }

    /** Normalized lowercase MIME type without parameters (e.g. "application/zip"), or null. */
    public String getContentType() {
        return contentType;
    }

    public String getRawContentType() {
        return rawContentType;
    }

    public String getContentEncoding() {
        return contentEncoding;
    }

    public String getEtag() {
        return etag;
    }

    public boolean isEtagWeak() {
        return etagWeak;
    }

    public String getLastModified() {
        return lastModified;
    }

    public String getServerDate() {
        return serverDate;
    }

    /** Optional server-provided digest normalized as "sha256:<hex>" or "md5:<hex>", or null. */
    public String getServerDigest() {
        return serverDigest;
    }

    /** True when the response is text/html without Content-Disposition: attachment. */
    public boolean isHtmlWarning() {
        return htmlWarning;
    }

    /** True when the probed resource appears to be a .torrent file. */
    public boolean isTorrentContent() {
        return torrentContent;
    }

    public int getProbeStatusCode() {
        return probeStatusCode;
    }

    /**
     * Returns a validator eligible for the HTTP If-Range header per RFC 9110 §13.1.5:
     * strong ETag first, otherwise Last-Modified when at least 1 second older than Date
     * (or when Date is absent), never a weak ETag.
     */
    public String getStrongIfRangeValidator() {
        if (etag != null && !etag.isEmpty() && !etagWeak) {
            return etag;
        }
        if (lastModified != null && !lastModified.isEmpty() && isStrongLastModified(lastModified, serverDate)) {
            return lastModified;
        }
        return null;
    }

    static boolean isStrongLastModified(String lastModified, String serverDate) {
        if (lastModified == null || lastModified.trim().isEmpty()) {
            return false;
        }
        ZonedDateTime lmTime;
        try {
            lmTime = ZonedDateTime.parse(lastModified.trim(), DateTimeFormatter.RFC_1123_DATE_TIME);
        } catch (DateTimeParseException e) {
            return false;
        }
        if (serverDate == null || serverDate.trim().isEmpty()) {
            return true;
        }
        try {
            ZonedDateTime dateTime = ZonedDateTime.parse(serverDate.trim(), DateTimeFormatter.RFC_1123_DATE_TIME);
            return Duration.between(lmTime.toInstant(), dateTime.toInstant()).getSeconds() >= 1L;
        } catch (DateTimeParseException e) {
            return true;
        }
    }

    public static final class Builder {
        private final String sourceUrl;
        private String finalUrl;
        private long contentLength = -1L;
        private boolean supportsRange;
        private String suggestedFilename;
        private FilenameSource filenameSource = FilenameSource.FALLBACK;
        private String contentDisposition;
        private String contentType;
        private String rawContentType;
        private String contentEncoding;
        private String etag;
        private boolean etagWeak;
        private String lastModified;
        private String serverDate;
        private String serverDigest;
        private boolean htmlWarning;
        private boolean torrentContent;
        private int probeStatusCode;

        private Builder(String sourceUrl) {
            this.sourceUrl = sourceUrl;
        }

        public Builder finalUrl(String finalUrl) {
            this.finalUrl = finalUrl;
            return this;
        }

        public Builder contentLength(long contentLength) {
            this.contentLength = contentLength;
            return this;
        }

        public Builder supportsRange(boolean supportsRange) {
            this.supportsRange = supportsRange;
            return this;
        }

        public Builder suggestedFilename(String suggestedFilename, FilenameSource source) {
            this.suggestedFilename = suggestedFilename;
            this.filenameSource = source;
            return this;
        }

        public Builder contentDisposition(String contentDisposition) {
            this.contentDisposition = contentDisposition;
            return this;
        }

        public Builder contentType(String contentType, String rawContentType) {
            this.contentType = contentType;
            this.rawContentType = rawContentType;
            return this;
        }

        public Builder contentEncoding(String contentEncoding) {
            this.contentEncoding = contentEncoding;
            return this;
        }

        public Builder etag(String etag) {
            if (etag != null && !etag.trim().isEmpty()) {
                this.etag = etag.trim();
                this.etagWeak = this.etag.startsWith("W/") || this.etag.startsWith("w/");
            } else {
                this.etag = null;
                this.etagWeak = false;
            }
            return this;
        }

        public Builder lastModified(String lastModified) {
            this.lastModified = (lastModified != null && !lastModified.trim().isEmpty()) ? lastModified.trim() : null;
            return this;
        }

        public Builder serverDate(String serverDate) {
            this.serverDate = (serverDate != null && !serverDate.trim().isEmpty()) ? serverDate.trim() : null;
            return this;
        }

        public Builder serverDigest(String serverDigest) {
            this.serverDigest = serverDigest;
            return this;
        }

        public Builder htmlWarning(boolean htmlWarning) {
            this.htmlWarning = htmlWarning;
            return this;
        }

        public Builder torrentContent(boolean torrentContent) {
            this.torrentContent = torrentContent;
            return this;
        }

        public Builder probeStatusCode(int probeStatusCode) {
            this.probeStatusCode = probeStatusCode;
            return this;
        }

        public DirectFileMetadata build() {
            return new DirectFileMetadata(this);
        }
    }
}
