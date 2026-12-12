package com.ytdl.download;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Thread-safe control token allowing callers (such as a GUI task manager)
 * to pause or cancel an active download cleanly.
 *
 * <p>Active blocking resources (e.g. {@code HttpURLConnection::disconnect}) can be registered via
 * {@link #register(AutoCloseable)} so that {@link #pause()} / {@link #cancel()} interrupt active
 * transfers without ever blocking the caller thread (such as the Swing EDT), even if JDK's
 * {@code MeteredStream.close()} temporarily contends with an active socket read.</p>
 */
public final class DownloadControl {

    /** Shared no-op control: never paused/cancelled and never retains registered resources. */
    public static final DownloadControl NONE = new DownloadControl(true);

    private static final ExecutorService ASYNC_CLOSER = Executors.newCachedThreadPool(new ThreadFactory() {
        private final AtomicInteger seq = new AtomicInteger(1);

        @Override
        public Thread newThread(Runnable r) {
            Thread t = new Thread(r, "ytdl-control-closer-" + seq.getAndIncrement());
            t.setDaemon(true);
            return t;
        }
    });

    private final AtomicBoolean paused = new AtomicBoolean(false);
    private final AtomicBoolean cancelled = new AtomicBoolean(false);
    private final Set<AutoCloseable> activeResources = ConcurrentHashMap.newKeySet();
    private final boolean noop;

    public DownloadControl() {
        this(false);
    }

    private DownloadControl(boolean noop) {
        this.noop = noop;
    }

    public void pause() {
        if (noop) {
            return;
        }
        paused.set(true);
        closeActiveResourcesAsync();
    }

    public void cancel() {
        if (noop) {
            return;
        }
        cancelled.set(true);
        closeActiveResourcesAsync();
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

    /**
     * Registers a blocking resource that will be closed asynchronously when this control is paused
     * or cancelled. If the control is already stopped the resource is scheduled for closure right away.
     * Callers must {@link #unregister(AutoCloseable)} the resource once it is no longer active.
     */
    public void register(AutoCloseable resource) {
        if (noop || resource == null) {
            return;
        }
        activeResources.add(resource);
        if (isStopped() && activeResources.remove(resource)) {
            ASYNC_CLOSER.execute(() -> closeQuietly(resource));
        }
    }

    public void unregister(AutoCloseable resource) {
        if (noop || resource == null) {
            return;
        }
        activeResources.remove(resource);
    }

    /** Number of currently registered resources (diagnostics/tests). */
    public int activeResourceCount() {
        return activeResources.size();
    }

    private void closeActiveResourcesAsync() {
        if (activeResources.isEmpty()) {
            return;
        }
        List<AutoCloseable> snapshot = new ArrayList<AutoCloseable>();
        for (AutoCloseable resource : activeResources) {
            if (activeResources.remove(resource)) {
                snapshot.add(resource);
            }
        }
        for (AutoCloseable resource : snapshot) {
            ASYNC_CLOSER.execute(() -> closeQuietly(resource));
        }
    }

    private static void closeQuietly(AutoCloseable resource) {
        try {
            resource.close();
        } catch (Exception ignored) {
            // best-effort interruption
        }
    }
}
