package com.ytdl.bt;

/**
 * Callback interface for receiving live BitTorrent transfer progress and state transitions.
 */
public interface BtProgressListener {

    BtProgressListener NOOP = progress -> {
    };

    void onProgress(BtProgress progress);
}
