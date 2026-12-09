package com.ytdl.download;

import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Thread-safe control token allowing callers (such as a GUI task manager)
 * to pause or cancel an active download cleanly.
 */
public final class DownloadControl {

    public static final DownloadControl NONE = new DownloadControl();

    private final AtomicBoolean paused = new AtomicBoolean(false);
    private final AtomicBoolean cancelled = new AtomicBoolean(false);

    public void pause() {
        paused.set(true);
    }

    public void cancel() {
        cancelled.set(true);
    }

    public void reset() {
        paused.set(false);
        cancelled.set(false);
    }

    public boolean isPaused() {
        return paused.get();
    }

    public boolean isCancelled() {
        return cancelled.get();
    }

    public boolean isStopped() {
        return paused.get() || cancelled.get();
    }
}
