package com.ytdl.download;

import java.io.IOException;
import java.util.Locale;
import java.util.concurrent.locks.ReentrantLock;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Dependency-free lazy-refill token-bucket rate limiter supporting runtime rate changes,
 * millisecond-level pause/cancel responsiveness (50ms max sleep slice), and dual-layer
 * global + per-task composition.
 */
public final class TokenBucketRateLimiter {

    public static final long MIN_BURST_BYTES = 64L * 1024L;
    public static final int MIN_READ_BUFFER_BYTES = 8 * 1024;
    private static final long MAX_SLEEP_SLICE_MS = 50L;
    private static final Pattern RATE_PATTERN =
            Pattern.compile("^([0-9]+(?:\\.[0-9]+)?)\\s*([kmgKMG])?[bB]?(?:/s)?$");

    private final ReentrantLock lock = new ReentrantLock();
    private volatile long rateBytesPerSec;
    private double availableTokens;
    private long lastRefillNs;

    /**
     * Creates a limiter with the given rate in bytes/second ({@code <= 0} means unlimited).
     */
    public TokenBucketRateLimiter(long rateBytesPerSec) {
        this.rateBytesPerSec = Math.max(0L, rateBytesPerSec);
        this.lastRefillNs = System.nanoTime();
        this.availableTokens = this.rateBytesPerSec > 0L ? burstCapacity(this.rateBytesPerSec) : 0.0;
    }

    /**
     * Dynamically updates the allowed rate in bytes/second ({@code <= 0} disables throttling).
     */
    public void setRateBytesPerSec(long newRateBytesPerSec) {
        long clamped = Math.max(0L, newRateBytesPerSec);
        lock.lock();
        try {
            long now = System.nanoTime();
            refillLocked(now);
            this.rateBytesPerSec = clamped;
            if (clamped > 0L) {
                double cap = burstCapacity(clamped);
                if (this.availableTokens > cap) {
                    this.availableTokens = cap;
                }
            }
            this.lastRefillNs = now;
        } finally {
            lock.unlock();
        }
    }

    public long getRateBytesPerSec() {
        return rateBytesPerSec;
    }

    public boolean isUnlimited() {
        return rateBytesPerSec <= 0L;
    }

    /**
     * Computes a dynamic read chunk size so low rate limits still yield smooth progress updates.
     */
    public int recommendedReadSize(int maxBufferSize) {
        long rate = this.rateBytesPerSec;
        if (rate <= 0L) {
            return maxBufferSize;
        }
        long tenth = rate / 10L;
        int scaled = (int) Math.min(maxBufferSize, Math.max(MIN_READ_BUFFER_BYTES, tenth));
        return Math.max(1, Math.min(maxBufferSize, scaled));
    }

    /**
     * Blocks until {@code bytes} tokens are acquired from this bucket, waking up at least every
     * 50ms to check {@code control} for pause/cancel so stops remain responsive.
     */
    public void acquire(int bytes, DownloadControl control) throws IOException {
        if (bytes <= 0) {
            return;
        }
        DownloadControl ctrl = control != null ? control : DownloadControl.NONE;
        long remaining = bytes;

        while (remaining > 0L) {
            checkControl(ctrl);
            long rate = this.rateBytesPerSec;
            if (rate <= 0L) {
                return;
            }

            long sleepMs = 0L;
            lock.lock();
            try {
                rate = this.rateBytesPerSec;
                if (rate <= 0L) {
                    return;
                }
                long now = System.nanoTime();
                refillLocked(now);
                long burst = burstCapacity(rate);
                long slice = Math.min(remaining, burst);

                if (availableTokens >= slice) {
                    availableTokens -= slice;
                    remaining -= slice;
                } else if (availableTokens >= 1.0) {
                    long take = Math.min(remaining, (long) Math.floor(availableTokens));
                    availableTokens -= take;
                    remaining -= take;
                } else {
                    double deficit = Math.min(slice, 1.0 - availableTokens);
                    // Aim for at least a small batch (1KB or remaining) to avoid spinning every byte
                    double desired = Math.min(slice, Math.max(1024.0, remaining));
                    deficit = Math.max(deficit, desired - availableTokens);
                    long waitNs = (long) Math.ceil((deficit * 1_000_000_000.0) / rate);
                    sleepMs = Math.max(1L, Math.min(MAX_SLEEP_SLICE_MS, (waitNs + 999_999L) / 1_000_000L));
                }
            } finally {
                lock.unlock();
            }

            if (sleepMs > 0L) {
                try {
                    Thread.sleep(sleepMs);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    throw stopOrInterrupt(ctrl);
                }
            }
        }
    }

    private void refillLocked(long nowNs) {
        long rate = this.rateBytesPerSec;
        if (rate <= 0L) {
            this.lastRefillNs = nowNs;
            return;
        }
        long elapsedNs = nowNs - this.lastRefillNs;
        if (elapsedNs > 0L) {
            double added = (elapsedNs * (double) rate) / 1_000_000_000.0;
            double cap = burstCapacity(rate);
            this.availableTokens = Math.min(cap, this.availableTokens + added);
            this.lastRefillNs = nowNs;
        }
    }

    static long burstCapacity(long rateBytesPerSec) {
        return Math.max(MIN_BURST_BYTES, rateBytesPerSec / 4L);
    }

    /**
     * Parses a human-readable rate limit string such as {@code "500K"}, {@code "2M"},
     * {@code "1.5MB/s"}, {@code "1048576"}, or {@code "0"} / {@code "unlimited"} into bytes/sec.
     */
    public static long parseRateLimit(String spec) {
        if (spec == null || spec.trim().isEmpty()) {
            return 0L;
        }
        String trimmed = spec.trim();
        if ("0".equals(trimmed) || "unlimited".equalsIgnoreCase(trimmed) || "none".equalsIgnoreCase(trimmed)) {
            return 0L;
        }
        Matcher m = RATE_PATTERN.matcher(trimmed);
        if (!m.matches()) {
            throw new IllegalArgumentException("Invalid rate limit format: '" + spec
                    + "' (expected e.g. 500K, 2M, 1.5MB/s, or 0)");
        }
        double value = Double.parseDouble(m.group(1));
        if (value <= 0.0) {
            return 0L;
        }
        String unit = m.group(2);
        long multiplier = 1L;
        if (unit != null) {
            switch (unit.toUpperCase(Locale.ROOT)) {
                case "K":
                    multiplier = 1024L;
                    break;
                case "M":
                    multiplier = 1024L * 1024L;
                    break;
                case "G":
                    multiplier = 1024L * 1024L * 1024L;
                    break;
                default:
                    multiplier = 1L;
                    break;
            }
        }
        double bytesPerSec = value * multiplier;
        if (bytesPerSec > Long.MAX_VALUE) {
            return Long.MAX_VALUE;
        }
        return Math.max(1L, Math.round(bytesPerSec));
    }

    /**
     * Dual-layer composite rate limiter acquiring from both a per-task bucket and a global bucket.
     */
    public static final class Composite {
        private final TokenBucketRateLimiter globalLimiter;
        private final TokenBucketRateLimiter taskLimiter;

        public Composite(TokenBucketRateLimiter globalLimiter, TokenBucketRateLimiter taskLimiter) {
            this.globalLimiter = globalLimiter;
            this.taskLimiter = taskLimiter;
        }

        public boolean isUnlimited() {
            boolean gUnlim = globalLimiter == null || globalLimiter.isUnlimited();
            boolean tUnlim = taskLimiter == null || taskLimiter.isUnlimited();
            return gUnlim && tUnlim;
        }

        public int recommendedReadSize(int maxBufferSize) {
            int size = maxBufferSize;
            if (taskLimiter != null) {
                size = Math.min(size, taskLimiter.recommendedReadSize(maxBufferSize));
            }
            if (globalLimiter != null) {
                size = Math.min(size, globalLimiter.recommendedReadSize(maxBufferSize));
            }
            return size;
        }

        public void acquire(int bytes, DownloadControl control) throws IOException {
            if (bytes <= 0) {
                return;
            }
            if (taskLimiter != null && !taskLimiter.isUnlimited()) {
                taskLimiter.acquire(bytes, control);
            }
            if (globalLimiter != null && !globalLimiter.isUnlimited()) {
                globalLimiter.acquire(bytes, control);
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
        return new IOException("Rate limiter interrupted");
    }
}
