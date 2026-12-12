package com.ytdl.download;

import java.io.IOException;

/**
 * Thrown when a resumable direct download receives HTTP 401/403 (e.g. an expired signed URL
 * or invalidated session cookie), signaling callers to preserve partial files and allow URL refresh.
 */
public class DownloadAuthExpiredException extends IOException {

    private final int statusCode;
    private final String url;

    public DownloadAuthExpiredException(int statusCode, String url, String message) {
        super(message);
        this.statusCode = statusCode;
        this.url = url;
    }

    public DownloadAuthExpiredException(int statusCode, String url, String message, Throwable cause) {
        super(message, cause);
        this.statusCode = statusCode;
        this.url = url;
    }

    public int getStatusCode() {
        return statusCode;
    }

    public String getUrl() {
        return url;
    }
}
