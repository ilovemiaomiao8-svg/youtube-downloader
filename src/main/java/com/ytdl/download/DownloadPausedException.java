package com.ytdl.download;

import java.io.IOException;

/**
 * Thrown when a download is intentionally paused by the user.
 * Partial files and checkpoint metadata are preserved so the download can resume later.
 */
public final class DownloadPausedException extends IOException {

    public DownloadPausedException() {
        super("Download paused");
    }

    public DownloadPausedException(String message) {
        super(message);
    }
}
