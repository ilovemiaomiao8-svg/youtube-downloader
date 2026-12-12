package com.ytdl.cli;

import com.ytdl.download.ProgressListener;
import com.ytdl.util.FormatUtils;

import java.io.PrintStream;
import java.util.Arrays;
import java.util.Locale;

/**
 * Thread-safe single-line console progress bar with 5-second sliding-window + EWMA speed smoothing,
 * non-TTY refresh throttling, and stage notifications.
 */
public final class ProgressBar implements ProgressListener {

    private static final int BAR_WIDTH = 28;
    private static final long TTY_REFRESH_INTERVAL_MS = 100L;
    private static final long NON_TTY_REFRESH_INTERVAL_MS = 1000L;
    private static final int WINDOW_BUCKETS = 20;
    private static final long BUCKET_MS = 250L; // 20 * 250ms = 5s sliding window
    private static final long MAX_ETA_SECONDS = 99L * 3600L;

    private final PrintStream out;
    private final boolean interactiveTty;
    private final long minRefreshIntervalMs;
    private final long[] bucketBytes = new long[WINDOW_BUCKETS];
    private final long[] bucketSlotIds = new long[WINDOW_BUCKETS];

    private long startTimeMs;
    private long lastUpdateTimeMs;
    private long lastBytes;
    private double smoothedSpeedBps;
    private int lastLineLength;

    public ProgressBar(PrintStream out) {
        this.out = out != null ? out : System.out;
        this.interactiveTty = (System.console() != null);
        this.minRefreshIntervalMs = interactiveTty ? TTY_REFRESH_INTERVAL_MS : NON_TTY_REFRESH_INTERVAL_MS;
    }

    @Override
    public synchronized void onStart(String label, long totalBytes) {
        long now = System.currentTimeMillis();
        this.startTimeMs = now;
        this.lastUpdateTimeMs = now;
        this.lastBytes = 0L;
        this.smoothedSpeedBps = 0.0;
        this.lastLineLength = 0;
        Arrays.fill(bucketBytes, 0L);
        Arrays.fill(bucketSlotIds, -1L);
        render(label, 0L, totalBytes, true);
    }

    @Override
    public synchronized void onProgress(String label, long downloadedBytes, long totalBytes) {
        long now = System.currentTimeMillis();
        long deltaBytes = Math.max(0L, downloadedBytes - lastBytes);
        lastBytes = downloadedBytes;
        recordWindowBytes(now, deltaBytes);

        long dt = now - lastUpdateTimeMs;
        if (dt < minRefreshIntervalMs && (totalBytes <= 0 || downloadedBytes < totalBytes)) {
            return;
        }
        double windowSpeed = computeWindowSpeed(now);
        if (windowSpeed > 0.0) {
            smoothedSpeedBps = (smoothedSpeedBps <= 0.0)
                    ? windowSpeed
                    : (0.3 * windowSpeed + 0.7 * smoothedSpeedBps);
        } else if (dt > 0) {
            double instantSpeed = (deltaBytes * 1000.0) / dt;
            smoothedSpeedBps = (smoothedSpeedBps <= 0.0)
                    ? instantSpeed
                    : (0.3 * instantSpeed + 0.7 * smoothedSpeedBps);
        }
        lastUpdateTimeMs = now;
        render(label, downloadedBytes, totalBytes, false);
    }

    @Override
    public synchronized void onComplete(String label, long totalBytes) {
        long elapsedMs = Math.max(1L, System.currentTimeMillis() - startTimeMs);
        double avgSpeed = (totalBytes > 0) ? (totalBytes * 1000.0) / elapsedMs : smoothedSpeedBps;
        smoothedSpeedBps = avgSpeed;
        render(label, totalBytes, totalBytes, true);
        out.println();
        out.flush();
        lastLineLength = 0;
    }

    @Override
    public synchronized void onStage(String label, String stage) {
        if (stage == null || stage.trim().isEmpty()) {
            return;
        }
        String tag = (label == null || label.isEmpty()) ? "Download" : label;
        String msg = describeStage(stage);
        if (msg == null) {
            return;
        }
        finishLineIfActive();
        out.println("[" + tag + "] " + msg);
        out.flush();
    }

    /**
     * Ends the current progress line cleanly if a download is interrupted or fails.
     */
    public synchronized void finishLineIfActive() {
        if (lastLineLength > 0) {
            out.println();
            out.flush();
            lastLineLength = 0;
        }
    }

    private void recordWindowBytes(long nowMs, long deltaBytes) {
        if (deltaBytes <= 0L) {
            return;
        }
        long slotId = nowMs / BUCKET_MS;
        int idx = (int) (slotId % WINDOW_BUCKETS);
        if (bucketSlotIds[idx] != slotId) {
            bucketSlotIds[idx] = slotId;
            bucketBytes[idx] = deltaBytes;
        } else {
            bucketBytes[idx] += deltaBytes;
        }
    }

    private double computeWindowSpeed(long nowMs) {
        long currentSlot = nowMs / BUCKET_MS;
        long oldestValidSlot = currentSlot - WINDOW_BUCKETS + 1;
        long sum = 0L;
        long earliestActiveSlot = Long.MAX_VALUE;
        for (int i = 0; i < WINDOW_BUCKETS; i++) {
            long slot = bucketSlotIds[i];
            if (slot >= oldestValidSlot && slot <= currentSlot) {
                sum += bucketBytes[i];
                if (slot < earliestActiveSlot) {
                    earliestActiveSlot = slot;
                }
            }
        }
        if (sum <= 0L) {
            return 0.0;
        }
        long elapsedMs = Math.max(BUCKET_MS, Math.min(WINDOW_BUCKETS * BUCKET_MS,
                Math.max(nowMs - startTimeMs, (currentSlot - earliestActiveSlot + 1) * BUCKET_MS)));
        return (sum * 1000.0) / elapsedMs;
    }

    private static String describeStage(String stage) {
        switch (stage) {
            case "VERIFYING":
                return "Verifying file integrity...";
            case "REMOTE_CHANGED":
                return "Remote file changed; restarting download from scratch...";
            case "FALLBACK_SINGLE_STREAM":
                return "Server did not honor byte ranges; falling back to single-stream download...";
            case "RATE_LIMITED":
                return "Server rate limited (HTTP 429); backing off...";
            case "RECONNECTING":
                return "Connection stalled; reconnecting...";
            default:
                return null;
        }
    }

    private void render(String label, long downloaded, long total, boolean forceDone) {
        String tag = (label == null || label.isEmpty()) ? "Download" : label;
        String line;
        if (total > 0) {
            double ratio = forceDone && downloaded >= total
                    ? 1.0
                    : Math.min(1.0, Math.max(0.0, (double) downloaded / (double) total));
            int filled = (int) Math.round(ratio * BAR_WIDTH);
            StringBuilder bar = new StringBuilder(BAR_WIDTH);
            for (int i = 0; i < BAR_WIDTH; i++) {
                if (i < filled) {
                    bar.append('=');
                } else if (i == filled && filled < BAR_WIDTH) {
                    bar.append('>');
                } else {
                    bar.append('-');
                }
            }
            String etaStr;
            if (downloaded >= total) {
                etaStr = FormatUtils.formatDuration(0L);
            } else if (smoothedSpeedBps > 1.0) {
                long etaSeconds = Math.round((total - downloaded) / smoothedSpeedBps);
                etaStr = etaSeconds > MAX_ETA_SECONDS ? ">99h" : FormatUtils.formatDuration(etaSeconds);
            } else {
                etaStr = "--:--";
            }
            line = String.format(Locale.US,
                    "[%s] [%s] %5.1f%% | %s / %s | %s | ETA %s",
                    tag,
                    bar.toString(),
                    ratio * 100.0,
                    FormatUtils.formatBytes(downloaded),
                    FormatUtils.formatBytes(total),
                    FormatUtils.formatSpeed(smoothedSpeedBps),
                    etaStr);
        } else {
            line = String.format(Locale.US,
                    "[%s] Downloaded %s | %s",
                    tag,
                    FormatUtils.formatBytes(downloaded),
                    FormatUtils.formatSpeed(smoothedSpeedBps));
        }

        if (!interactiveTty) {
            out.println(line);
            out.flush();
            lastLineLength = 0;
            return;
        }

        StringBuilder padded = new StringBuilder("\r").append(line);
        int pad = lastLineLength - line.length();
        for (int i = 0; i < pad; i++) {
            padded.append(' ');
        }
        lastLineLength = line.length();
        out.print(padded.toString());
        out.flush();
    }
}
