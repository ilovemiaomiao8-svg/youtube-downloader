package com.ytdl.nas;

/**
 * Progress callback for remote NAS upload or transfer operations.
 */
public interface NasTransferProgressListener {

    void onProgress(long transferredBytes, long totalBytes, double speedBytesPerSec);
}
