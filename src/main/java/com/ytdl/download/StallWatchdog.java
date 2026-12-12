package com.ytdl.download;

import java.net.HttpURLConnection;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Lightweight shared daemon watchdog that detects stalled or trickle-dead HTTP connections
 * (e.g. a zombie CDN node sending 100 bytes every 20 seconds so socket readTimeout never fires)
 * and forcefully disconnects them to trigger immediate retry recovery.
 */
final class StallWatchdog {

    private static final long MIN_CHECK_INTERVAL_MS = 50L;
    private static final long MAX_CHECK_INTERVAL_MS = 5_000L;

    private static final ScheduledExecutorService SCHEDULER = Executors.newSingleThreadScheduledExecutor(
            new ThreadFactory() {
                @Override
                public Thread newThread(Runnable r) {
                    Thread t = new Thread(r, "ytdl-stall-watchdog");
                    t.setDaemon(true);
                    return t;
                }
            });

    private static final ExecutorService DISCONNECTOR = Executors.newCachedThreadPool(new ThreadFactory() {
        private final AtomicInteger seq = new AtomicInteger(1);

        @Override
        public Thread newThread(Runnable r) {
            Thread t = new Thread(r, "ytdl-stall-disconnect-" + seq.getAndIncrement());
            t.setDaemon(true);
            return t;
        }
    });

    private StallWatchdog() {
    }

    static Session startSession(long stallTimeoutMs, long minBytesPerSec) {
        return new Session(stallTimeoutMs, minBytesPerSec);
    }

    static final class Session implements AutoCloseable {
        private final long stallTimeoutNs;
        private final long minBytesPerSec;
        private final Set<WorkerTrack> tracks = ConcurrentHashMap.newKeySet();
        private final ScheduledFuture<?> future;

        Session(long stallTimeoutMs, long minBytesPerSec) {
            this.stallTimeoutNs = stallTimeoutMs > 0L ? TimeUnit.MILLISECONDS.toNanos(stallTimeoutMs) : 0L;
            this.minBytesPerSec = Math.max(0L, minBytesPerSec);
            if (this.stallTimeoutNs > 0L) {
                long intervalMs = Math.max(MIN_CHECK_INTERVAL_MS,
                        Math.min(MAX_CHECK_INTERVAL_MS, Math.max(1L, stallTimeoutMs / 3L)));
                this.future = SCHEDULER.scheduleAtFixedRate(
                        this::inspectAll, intervalMs, intervalMs, TimeUnit.MILLISECONDS);
            } else {
                this.future = null;
            }
        }

        WorkerTrack newTrack() {
            WorkerTrack track = new WorkerTrack();
            tracks.add(track);
            return track;
        }

        void removeTrack(WorkerTrack track) {
            if (track != null) {
                tracks.remove(track);
            }
        }

        private void inspectAll() {
            long now = System.nanoTime();
            for (WorkerTrack track : tracks) {
                track.checkAndDisconnectIfStalled(now, stallTimeoutNs, minBytesPerSec);
            }
        }

        @Override
        public void close() {
            if (future != null) {
                future.cancel(false);
            }
            tracks.clear();
        }
    }

    static final class WorkerTrack {
        private volatile HttpURLConnection activeConnection;
        private volatile long lastProgressNs;
        private volatile long windowStartNs;
        private volatile long windowBytes;
        private volatile boolean pausedByLimiter;
        private final AtomicBoolean stalled = new AtomicBoolean(false);

        void attachConnection(HttpURLConnection conn) {
            long now = System.nanoTime();
            this.stalled.set(false);
            this.lastProgressNs = now;
            this.windowStartNs = now;
            this.windowBytes = 0L;
            this.pausedByLimiter = false;
            this.activeConnection = conn;
        }

        void detachConnection() {
            this.activeConnection = null;
            this.pausedByLimiter = false;
        }

        void recordProgress(int bytes) {
            if (bytes <= 0) {
                return;
            }
            this.lastProgressNs = System.nanoTime();
            this.windowBytes += bytes;
        }

        /**
         * Temporarily suspends stall detection while intentionally sleeping in a rate limiter
         * or Retry-After wait so low speed limits do not falsely trigger stall disconnects.
         */
        void setPausedByLimiter(boolean paused) {
            this.pausedByLimiter = paused;
            if (!paused) {
                long now = System.nanoTime();
                this.lastProgressNs = now;
                this.windowStartNs = now;
                this.windowBytes = 0L;
            }
        }

        boolean isStalled() {
            return stalled.get();
        }

        private void checkAndDisconnectIfStalled(long nowNs, long stallTimeoutNs, long minBytesPerSec) {
            HttpURLConnection conn = this.activeConnection;
            if (conn == null || pausedByLimiter || stalled.get()) {
                return;
            }
            long idleNs = nowNs - lastProgressNs;
            if (idleNs >= stallTimeoutNs) {
                triggerStall(conn);
                return;
            }
            if (minBytesPerSec > 0L) {
                long windowElapsedNs = nowNs - windowStartNs;
                if (windowElapsedNs >= stallTimeoutNs) {
                    long bytes = windowBytes;
                    // Compare bytes / (elapsedNs / 1e9) < minBytesPerSec without overflow
                    double bytesPerSec = (bytes * 1_000_000_000.0) / (double) windowElapsedNs;
                    if (bytesPerSec < (double) minBytesPerSec) {
                        triggerStall(conn);
                    } else {
                        this.windowStartNs = nowNs;
                        this.windowBytes = 0L;
                    }
                }
            }
        }

        private void triggerStall(HttpURLConnection conn) {
            if (stalled.compareAndSet(false, true)) {
                // Disconnect asynchronously so MeteredStream.close() lock contention never blocks the watchdog thread
                DISCONNECTOR.execute(() -> {
                    try {
                        conn.disconnect();
                    } catch (Exception ignored) {
                    }
                });
            }
        }
    }
}
