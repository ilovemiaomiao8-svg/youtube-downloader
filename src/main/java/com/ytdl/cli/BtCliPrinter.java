package com.ytdl.cli;

import com.ytdl.bt.BtProgress;
import com.ytdl.bt.BtProgressListener;
import com.ytdl.bt.TorrentFileItem;
import com.ytdl.bt.TorrentMetadata;
import com.ytdl.bt.search.TorrentSearchResult;
import com.ytdl.bt.search.TorrentSearchService;
import com.ytdl.util.FormatUtils;

import java.io.PrintStream;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Formats BitTorrent metadata, file listings, search results, and live transfer progress for CLI output.
 */
public final class BtCliPrinter {

    private BtCliPrinter() {
    }

    public static void printTorrentSummary(PrintStream out, TorrentMetadata meta) {
        out.println("------------------------------------------------------------------------");
        out.println("Torrent   : " + meta.getName());
        out.println("InfoHash  : " + meta.getInfoHashHex());
        out.println("Size      : " + FormatUtils.formatBytes(meta.getTotalSize())
                + "   |   Files : " + meta.getNonPadFileCount()
                + "   |   Pieces : " + meta.getNumPieces()
                + " (" + FormatUtils.formatBytes(meta.getPieceLength()) + ")");
        if (meta.isPrivateTorrent()) {
            out.println("Privacy   : Private Torrent (public trackers & DHT injection disabled)");
        }
        out.println("------------------------------------------------------------------------");
    }

    public static void printTorrentFilesTable(PrintStream out, TorrentMetadata meta) {
        out.println("Index   Size         File Path");
        out.println("------------------------------------------------------------------------");
        for (TorrentFileItem item : meta.getFiles()) {
            if (item.isPadFile()) {
                continue;
            }
            out.printf(Locale.US, "[%3d]   %-10s   %s%n",
                    item.getIndex(),
                    FormatUtils.formatBytes(item.getSizeBytes()),
                    item.getPath());
        }
        out.println("------------------------------------------------------------------------");
    }

    public static void printSearchResults(PrintStream out,
                                          String query,
                                          TorrentSearchService.SearchResponse response,
                                          int maxRows) {
        out.println("========================================================================");
        out.println("Torrent Search Results for: " + query);
        StringBuilder statusLine = new StringBuilder("Sources : ");
        int idx = 0;
        for (Map.Entry<String, String> entry : response.getProviderStatuses().entrySet()) {
            if (idx++ > 0) {
                statusLine.append("  |  ");
            }
            statusLine.append(entry.getKey()).append(": ").append(entry.getValue());
        }
        out.println(statusLine);
        out.println("========================================================================");

        List<TorrentSearchResult> results = response.getResults();
        if (results.isEmpty()) {
            out.println("No torrents found. Check your keywords or proxy settings (--proxy).");
            return;
        }

        int count = maxRows > 0 ? Math.min(maxRows, results.size()) : results.size();
        out.printf(Locale.US, "%-4s %-7s %-6s %-10s %-13s %s%n",
                "#", "Seeds", "Peers", "Size", "Source", "Title");
        out.println("------------------------------------------------------------------------");
        for (int i = 0; i < count; i++) {
            TorrentSearchResult r = results.get(i);
            out.printf(Locale.US, "[%2d] %-7d %-6d %-10s %-13s %s%n",
                    i + 1,
                    r.getSeeders(),
                    r.getLeechers(),
                    FormatUtils.formatBytes(r.getSizeBytes()),
                    truncate(r.getSource(), 12),
                    truncate(r.getTitle(), 64));
        }
        out.println("------------------------------------------------------------------------");
        out.println("Total: " + results.size() + " unique torrents (showing top " + count + ").");
    }

    private static String truncate(String s, int maxLen) {
        if (s == null) {
            return "";
        }
        return s.length() <= maxLen ? s : (s.substring(0, maxLen - 3) + "...");
    }

    /**
     * Single-line updating progress bar for BitTorrent downloads in the terminal.
     */
    public static final class BtCliProgressRenderer implements BtProgressListener {
        private final PrintStream out;
        private long lastPrintMs = 0L;
        private boolean lineActive = false;

        public BtCliProgressRenderer(PrintStream out) {
            this.out = out != null ? out : System.out;
        }

        @Override
        public synchronized void onProgress(BtProgress p) {
            long now = System.currentTimeMillis();
            if (lineActive && (now - lastPrintMs) < 350L && p.getState() != BtProgress.State.FINISHED) {
                return;
            }
            lastPrintMs = now;
            lineActive = true;

            String stage;
            switch (p.getState()) {
                case METADATA:
                    stage = "Metadata";
                    break;
                case CHECKING:
                    stage = "Checking";
                    break;
                case SEEDING:
                    stage = "Seeding ";
                    break;
                case FINISHED:
                    stage = "Complete";
                    break;
                default:
                    stage = "BT Down ";
                    break;
            }

            int pct = (int) Math.round(p.getProgress() * 100.0);
            int filled = (int) Math.round(p.getProgress() * 20.0);
            StringBuilder bar = new StringBuilder(22);
            bar.append('[');
            for (int i = 0; i < 20; i++) {
                bar.append(i < filled ? '#' : '-');
            }
            bar.append(']');

            String sizePart = p.getTotalBytes() > 0
                    ? (FormatUtils.formatBytes(p.getDownloadedBytes()) + "/" + FormatUtils.formatBytes(p.getTotalBytes()))
                    : FormatUtils.formatBytes(p.getDownloadedBytes());

            String extra;
            if (p.getState() == BtProgress.State.SEEDING) {
                extra = String.format(Locale.US, "Up %s | Ratio %.2f | Peers %d",
                        FormatUtils.formatSpeed(p.getUploadRateBytesPerSec()),
                        p.getShareRatio(),
                        p.getNumPeers());
            } else {
                String etaStr = "--";
                if (p.getTotalBytes() > 0 && p.getDownloadRateBytesPerSec() > 0) {
                    long rem = Math.max(0L, p.getTotalBytes() - p.getDownloadedBytes());
                    etaStr = FormatUtils.formatDuration((long) Math.ceil((double) rem / p.getDownloadRateBytesPerSec()));
                }
                extra = String.format(Locale.US, "D:%s U:%s | P:%d(S:%d) | ETA %s",
                        FormatUtils.formatSpeed(p.getDownloadRateBytesPerSec()),
                        FormatUtils.formatSpeed(p.getUploadRateBytesPerSec()),
                        p.getNumPeers(),
                        p.getNumSeeds(),
                        etaStr);
            }

            String line = String.format(Locale.US, "\r[%s] %s %3d%%  %s  %s   ",
                    stage, bar, pct, sizePart, extra);
            out.print(line);
            out.flush();
        }

        public synchronized void finishLineIfActive() {
            if (lineActive) {
                out.println();
                lineActive = false;
            }
        }
    }
}
