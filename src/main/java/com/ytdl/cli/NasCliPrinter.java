package com.ytdl.cli;

import com.ytdl.nas.NasRemoteEntry;
import com.ytdl.nas.dsm.SynologyDownloadTask;
import com.ytdl.util.FormatUtils;

import java.io.PrintStream;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * Formatted CLI table printer for Synology NAS directory listings and Download Station tasks.
 */
public final class NasCliPrinter {

    private NasCliPrinter() {
    }

    public static void printRemoteListing(PrintStream out, String remoteDir, List<NasRemoteEntry> entries) {
        out.println("Synology NAS Directory: " + remoteDir);
        out.println("--------------------------------------------------------------------------------");
        if (entries == null || entries.isEmpty()) {
            out.println("  (empty)");
            out.println("--------------------------------------------------------------------------------");
            return;
        }
        SimpleDateFormat df = new SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US);
        out.printf("%-6s %-12s %-17s %s%n", "Type", "Size", "Modified", "Name");
        out.println("--------------------------------------------------------------------------------");
        for (NasRemoteEntry e : entries) {
            String type = e.isShareRoot() ? "SHARE" : (e.isDirectory() ? "DIR" : "FILE");
            String size = e.isDirectory() ? "-" : FormatUtils.formatBytes(e.getSizeBytes());
            String mtime = e.getModifiedEpochMs() > 0L ? df.format(new Date(e.getModifiedEpochMs())) : "-";
            out.printf("%-6s %-12s %-17s %s%n", type, size, mtime, e.getName());
        }
        out.println("--------------------------------------------------------------------------------");
        out.println("Total: " + entries.size() + " item(s)");
    }

    public static void printDownloadStationTasks(PrintStream out, List<SynologyDownloadTask> tasks) {
        out.println("Synology Download Station Tasks:");
        out.println("----------------------------------------------------------------------------------------");
        if (tasks == null || tasks.isEmpty()) {
            out.println("  (no tasks)");
            out.println("----------------------------------------------------------------------------------------");
            return;
        }
        out.printf("%-16s %-12s %-7s %-12s %-12s %s%n", "ID", "Status", "Prog", "Size", "Down Speed", "Title");
        out.println("----------------------------------------------------------------------------------------");
        for (SynologyDownloadTask t : tasks) {
            String pct = String.format(Locale.US, "%5.1f%%", t.getProgressFraction() * 100.0);
            String size = t.getSizeBytes() > 0L ? FormatUtils.formatBytes(t.getSizeBytes()) : "-";
            String speed = t.getDownloadSpeedBps() > 0L ? FormatUtils.formatSpeed(t.getDownloadSpeedBps()) : "-";
            out.printf("%-16s %-12s %-7s %-12s %-12s %s%n",
                    truncate(t.getId(), 16),
                    truncate(t.getStatus(), 12),
                    pct,
                    size,
                    speed,
                    t.getTitle());
        }
        out.println("----------------------------------------------------------------------------------------");
        out.println("Total: " + tasks.size() + " task(s)");
    }

    private static String truncate(String s, int max) {
        if (s == null) {
            return "";
        }
        return s.length() <= max ? s : s.substring(0, max - 1) + "~";
    }
}
