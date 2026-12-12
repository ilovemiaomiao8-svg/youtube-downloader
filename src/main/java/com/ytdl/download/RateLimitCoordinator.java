package com.ytdl.download;

import java.io.IOException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.ReentrantLock;

/**
 * Coordinates task-wide rate-limit backoff ({@code 429 Too Many Requests} / {@code 503 Retry-After})
 * and AIMD concurrency throttling ({@code 8 -> 4 -> 2 -> 1}) across all worker threads of a download.
 */
final class RateLimitCoordinator {

    static final long MAX_RETRY_AFTER_SECONDS = 120L;
    static final long DEFAULT_429_DELAY_SECONDS = 2L;
    private static final long WAIT_SLICE_MS = 50L;

    private final AtomicLong nextAllowedRequestNs = new AtomicLong(0L);
    private final AtomicInteger consecutiveServerOverloads = new AtomicInteger(0);

    private final ReentrantLock permitLock = new ReentrantLock();
    private final Condition permitAvailable = permitLock.newCondition();
    private int maxConcurrency;
    private int inUse;

    RateLimitCoordinator(int initialConcurrency) {
        this.maxConcurrency = Math.max(1, initialConcurrency);
    }

    int getEffectiveConcurrency() {
        permitLock.lock();
        try {
            return maxConcurrency;
        } finally {
            permitLock.unlock();
        }
    }

    /**
     * Records a 429 response: pushes the shared next-allowed timestamp forward (capped at 120s)
     * and halves the task's effective concurrency down to a floor of 1.
     */
    long onRateLimited(long retryAfterSeconds) {
        long delaySec = retryAfterSeconds >= 0L
                ? Math.min(MAX_RETRY_AFTER_SECONDS, retryAfterSeconds)
                : DEFAULT_429_DELAY_SECONDS;
        long delayMs = Math.max(250L, delaySec * 1000L);
        advanceNextAllowed(delayMs);
        halveConcurrency();
        return delayMs;
    }

    /**
     * Records a 503 response: honors Retry-After if present and halves concurrency after
     * repeated overloads.
     */
    void onServiceUnavailable(long retryAfterSeconds) {
        if (retryAfterSeconds > 0L) {
            long delayMs = Math.min(MAX_RETRY_AFTER_SECONDS, retryAfterSeconds) * 1000L;
            advanceNextAllowed(delayMs);
        }
        if (consecutiveServerOverloads.incrementAndGet() >= 2) {
            halveConcurrency();
            consecutiveServerOverloads.set(0);
        }
    }

    void onRequestSucceeded() {
        consecutiveServerOverloads.set(0);
    }

    private void advanceNextAllowed(long delayMs) {
        long targetNs = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(delayMs);
        while (true) {
            long current = nextAllowedRequestNs.get();
            if (current >= targetNs) {
                return;
            }
            if (nextAllowedRequestNs.compareAndSet(current, targetNs)) {
                return;
            }
        }
    }

    private void halveConcurrency() {
        permitLock.lock();
        try {
            if (maxConcurrency > 1) {
                maxConcurrency = Math.max(1, maxConcurrency / 2);
            }
        } finally {
            permitLock.unlock();
        }
    }

    /**
     * Waits until the shared rate-limit backoff window has passed and an effective concurrency
     * slot is available, checking {@code control} every 50ms for instant pause/cancel.
     */
    void acquireSlotAndWait(DownloadControl control) throws IOException {
        DownloadControl ctrl = control != null ? control : DownloadControl.NONE;
        waitUntilAllowed(ctrl);

        permitLock.lock();
        try {
            while (inUse >= maxConcurrency) {
                checkControl(ctrl);
                try {
                    permitAvailable.await(WAIT_SLICE_MS, TimeUnit.MILLISECONDS);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    throw stopOrInterrupt(ctrl);
                }
            }
            checkControl(ctrl);
            inUse++;
        } finally {
            permitLock.unlock();
        }

        // Re-check shared backoff in case another worker triggered 429 while waiting for a slot
        try {
            waitUntilAllowed(ctrl);
        } catch (IOException e) {
            releaseSlot();
            throw e;
        }
    }

    void releaseSlot() {
        permitLock.lock();
        try {
            if (inUse > 0) {
                inUse--;
            }
            permitAvailable.signalAll();
        } finally {
            permitLock.unlock();
        }
    }

    void waitUntilAllowed(DownloadControl control) throws IOException {
        DownloadControl ctrl = control != null ? control : DownloadControl.NONE;
        while (true) {
            checkControl(ctrl);
            long remainingNs = nextAllowedRequestNs.get() - System.nanoTime();
            if (remainingNs <= 0L) {
                return;
            }
            long sleepMs = Math.min(WAIT_SLICE_MS, Math.max(1L, TimeUnit.NANOSECONDS.toMillis(remainingNs)));
            try {
                Thread.sleep(sleepMs);
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
                throw stopOrInterrupt(ctrl);
            }
        }
    }

    private static void checkControl(DownloadControl control) throws IOException {
        if (control.isCancelled()) {
            throw new DownloadCancelledException();
        }
        if (control.isPaused()) {
            throw new DownloadPausedException();
        }
    }

    private static IOException stopOrInterrupt(DownloadControl control) {
        if (control.isCancelled()) {
            return new DownloadCancelledException();
        }
        if (control.isPaused()) {
            return new DownloadPausedException();
        }
        return new IOException("Interrupted while waiting for rate limit backoff");
    }
}
