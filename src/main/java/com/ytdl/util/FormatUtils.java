package com.ytdl.util;

import java.text.NumberFormat;
import java.util.Locale;

/**
 * Formatting utilities for human-readable file sizes, speeds, durations, and counts.
 */
public final class FormatUtils {

    private FormatUtils() {
    }

    public static String formatBytes(long bytes) {
        if (bytes < 0) {
            return "Unknown";
        }
        if (bytes < 1024) {
            return bytes + " B";
        }
        double kb = bytes / 1024.0;
        if (kb < 1024.0) {
            return String.format(Locale.US, "%.1f KB", kb);
        }
        double mb = kb / 1024.0;
        if (mb < 1024.0) {
            return String.format(Locale.US, "%.2f MB", mb);
        }
        double gb = mb / 1024.0;
        return String.format(Locale.US, "%.2f GB", gb);
    }

    public static String formatSpeed(double bytesPerSec) {
        if (bytesPerSec <= 0 || Double.isNaN(bytesPerSec) || Double.isInfinite(bytesPerSec)) {
            return "-- KB/s";
        }
        if (bytesPerSec < 1024.0) {
            return String.format(Locale.US, "%.0f B/s", bytesPerSec);
        }
        double kb = bytesPerSec / 1024.0;
        if (kb < 1024.0) {
            return String.format(Locale.US, "%.1f KB/s", kb);
        }
        double mb = kb / 1024.0;
        return String.format(Locale.US, "%.2f MB/s", mb);
    }

    public static String formatDuration(long totalSeconds) {
        if (totalSeconds < 0) {
            return "--:--";
        }
        long hours = totalSeconds / 3600;
        long minutes = (totalSeconds % 3600) / 60;
        long seconds = totalSeconds % 60;
        if (hours > 0) {
            return String.format(Locale.US, "%d:%02d:%02d", hours, minutes, seconds);
        }
        return String.format(Locale.US, "%02d:%02d", minutes, seconds);
    }

    public static String formatBitrate(int bps) {
        if (bps <= 0) {
            return "-";
        }
        int kbps = Math.round(bps / 1000.0f);
        return kbps + " kbps";
    }

    public static String formatCount(long count) {
        if (count < 0) {
            return "Unknown";
        }
        return NumberFormat.getIntegerInstance(Locale.US).format(count);
    }
}
