package com.ytdl.cli;

import com.ytdl.download.ProgressListener;
import com.ytdl.util.FormatUtils;

import java.io.PrintStream;
import java.util.Locale;

/**
 * Thread-safe single-line console progress bar with smoothed download speed and ETA.
 */
public final class ProgressBar implements ProgressListener {

    private static final int BAR_WIDTH = 28;
    private static final long MIN_REFRESH_INTERVAL_MS = 100L;

    private final PrintStream out;
    private long startTimeMs;
    private long lastUpdateTimeMs;
    private long lastBytes;
    private double smoothedSpeedBps;
    private int lastLineLength;

    public ProgressBar(PrintStream out) {
        this.out = out != null ? out : System.out;
    }

    @Override
    public synchronized void onStart(String label, long totalBytes) {
        long now = System.currentTimeMillis();
        this.startTimeMs = now;
        this.lastUpdateTimeMs = now;
        this.lastBytes = 0L;
        this.smoothedSpeedBps = 0.0;
        this.lastLineLength = 0;
        render(label, 0L, totalBytes, true);
    }

    @Override
    public synchronized void onProgress(String label, long downloadedBytes, long totalBytes) {
        long now = System.currentTimeMillis();
        long dt = now - lastUpdateTimeMs;
        if (dt < MIN_REFRESH_INTERVAL_MS && (totalBytes <= 0 || downloadedBytes < totalBytes)) {
            return;
        }
        if (dt > 0) {
            double instantSpeed = ((downloadedBytes - lastBytes) * 1000.0) / dt;
            if (instantSpeed >= 0) {
                smoothedSpeedBps = (smoothedSpeedBps <= 0.0)
                        ? instantSpeed
                        : (0.3 * instantSpeed + 0.7 * smoothedSpeedBps);
            }
        }
        lastUpdateTimeMs = now;
        lastBytes = downloadedBytes;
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
            long etaSeconds = -1L;
            if (downloaded >= total) {
                etaSeconds = 0L;
            } else if (smoothedSpeedBps > 1.0) {
                etaSeconds = Math.round((total - downloaded) / smoothedSpeedBps);
            }
            line = String.format(Locale.US,
                    "[%s] [%s] %5.1f%% | %s / %s | %s | ETA %s",
                    tag,
                    bar.toString(),
                    ratio * 100.0,
                    FormatUtils.formatBytes(downloaded),
                    FormatUtils.formatBytes(total),
                    FormatUtils.formatSpeed(smoothedSpeedBps),
                    FormatUtils.formatDuration(etaSeconds));
        } else {
            line = String.format(Locale.US,
                    "[%s] Downloaded %s | %s",
                    tag,
                    FormatUtils.formatBytes(downloaded),
                    FormatUtils.formatSpeed(smoothedSpeedBps));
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
