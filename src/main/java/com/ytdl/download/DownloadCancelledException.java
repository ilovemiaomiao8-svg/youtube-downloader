package com.ytdl.download;

import java.io.IOException;

/**
 * Thrown when a download is explicitly cancelled by the user.
 */
public final class DownloadCancelledException extends IOException {

    public DownloadCancelledException() {
        super("Download cancelled");
    }

    public DownloadCancelledException(String message) {
        super(message);
    }
}
