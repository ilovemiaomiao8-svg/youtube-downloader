package com.ytdl.cli;

import com.ytdl.DownloadService;
import com.ytdl.bt.BtConfig;
import com.ytdl.bt.BtEngine;
import com.ytdl.bt.BtInputParser;
import com.ytdl.bt.TorrentMetadata;
import com.ytdl.bt.search.TorrentSearchResult;
import com.ytdl.bt.search.TorrentSearchService;
import com.ytdl.download.ChecksumMismatchException;
import com.ytdl.download.ConflictPolicy;
import com.ytdl.download.DirectDownloadRequest;
import com.ytdl.download.DirectFileService;
import com.ytdl.download.DownloadAuthExpiredException;
import com.ytdl.download.DownloadControl;
import com.ytdl.download.TokenBucketRateLimiter;
import com.ytdl.net.DirectFileMetadata;
import com.ytdl.net.HttpHelper;
import com.ytdl.net.InputClassifier;
import com.ytdl.util.FilenameSanitizer;
import com.ytdl.youtube.VideoInfo;

import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.PrintStream;
import java.nio.charset.Charset;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Interactive command-line shell supporting YouTube, Bilibili, generic HTTP/HTTPS direct files,
 * BitTorrent downloads, and torrent search.
 */
public final class InteractiveShell {

    private final DownloadService service;
    private final CliOptions baseOptions;
    private final BufferedReader reader;
    private final PrintStream out;
    private BtEngine btEngine;

    public InteractiveShell(DownloadService service, CliOptions baseOptions, PrintStream out) {
        this.service = service;
        this.baseOptions = baseOptions;
        this.out = out != null ? out : System.out;
        this.reader = new BufferedReader(new InputStreamReader(System.in, Charset.defaultCharset()));
    }

    public void run() {
        printBanner();
        try {
            while (true) {
                out.println();
                out.print("Enter URL / file link / magnet / .torrent (or 'direct <url>', 'search <kw>', 'h', 'q'): ");
                out.flush();

                String line;
                try {
                    line = reader.readLine();
                } catch (IOException e) {
                    out.println("\nFailed to read input: " + e.getMessage());
                    break;
                }
                if (line == null) {
                    break; // EOF
                }

                String trimmed = line.replace("\uFEFF", "").trim();
                if (trimmed.isEmpty()) {
                    continue;
                }
                String lower = trimmed.toLowerCase(Locale.ROOT);
                if ("q".equals(lower) || "quit".equals(lower) || "exit".equals(lower)) {
                    out.println("Goodbye!");
                    break;
                }
                if ("h".equals(lower) || "help".equals(lower) || "?".equals(lower)) {
                    out.println(CliParser.buildHelpText());
                    continue;
                }
                if (lower.startsWith("search ") || lower.startsWith("s ")) {
                    String query = trimmed.substring(trimmed.indexOf(' ') + 1).trim();
                    handleTorrentSearch(query);
                    continue;
                }

                boolean forceDirect = baseOptions.isDirect();
                String candidate = trimmed;
                if (lower.startsWith("direct ")) {
                    forceDirect = true;
                    candidate = trimmed.substring("direct ".length()).trim();
                }

                InputClassifier.Result classified = InputClassifier.classify(candidate, forceDirect);
                switch (classified.getType()) {
                    case BITTORRENT:
                        handleBtInput(classified.getNormalizedInput());
                        break;
                    case DIRECT_HTTP:
                        handleDirectFile(classified.getNormalizedInput(), forceDirect);
                        break;
                    case YOUTUBE:
                    case BILIBILI:
                        handleSingleVideo(classified.getNormalizedInput());
                        break;
                    case BATCH_LIST:
                        out.println("Batch file detected. Pass it via CLI directly: ytdl \"" + classified.getNormalizedInput() + "\"");
                        break;
                    case UNKNOWN:
                    default:
                        out.println("Unrecognized input (" + classified.getReason() + "). Enter a video URL, direct HTTP/HTTPS file link, or magnet/.torrent.");
                        break;
                }
            }
        } finally {
            if (btEngine != null) {
                btEngine.shutdown();
            }
        }
    }

    private BtEngine getOrCreateBtEngine() {
        if (btEngine == null) {
            BtConfig cfg = baseOptions.toBtConfig();
            btEngine = new BtEngine(cfg);
        }
        return btEngine;
    }

    private void handleDirectFile(String url, boolean forceDirect) {
        ProgressBar progressBar = new ProgressBar(out);
        try {
            Path cookiePath = (baseOptions.getCookiesPath() != null && !baseOptions.getCookiesPath().trim().isEmpty())
                    ? Paths.get(baseOptions.getCookiesPath().trim())
                    : null;

            HttpHelper directHttp = new HttpHelper(service.getProxyConfig())
                    .withCookieFile(cookiePath)
                    .withBlockPrivateNet(baseOptions.isBlockPrivateNet());

            TokenBucketRateLimiter limiter = baseOptions.getLimitRateBytesPerSec() > 0L
                    ? new TokenBucketRateLimiter(baseOptions.getLimitRateBytesPerSec())
                    : null;

            DirectFileService directService = new DirectFileService(directHttp, baseOptions.getThreads(), -1L, limiter);

            out.println("Probing direct file metadata...");
            DirectFileMetadata meta = directService.probe(url, baseOptions.getCustomHeaders(), cookiePath);
            DirectCliPrinter.printMetadataSummary(out, meta);

            if (meta.isTorrentContent() && !forceDirect) {
                out.println("Select action for this .torrent response:");
                out.println("  [1] Download .torrent file directly (default, press Enter)");
                out.println("  [2] Parse as BitTorrent and download torrent contents");
                out.println("  [0] Cancel");
                out.print("Choice [1]: ");
                out.flush();

                String choice = reader.readLine();
                if (choice == null) {
                    return;
                }
                choice = choice.trim();
                if ("0".equals(choice)) {
                    out.println("Cancelled.");
                    return;
                }
                if ("2".equals(choice)) {
                    handleBtInput(meta.getFinalUrl());
                    return;
                }
            } else {
                out.println("Select direct file action:");
                out.println("  [1] Download file (default, press Enter)");
                out.println("  [2] Download with custom filename");
                out.println("  [0] Cancel");
                out.print("Choice [1]: ");
                out.flush();

                String choice = reader.readLine();
                if (choice == null) {
                    return;
                }
                choice = choice.trim();
                if ("0".equals(choice)) {
                    out.println("Cancelled.");
                    return;
                }
                String customName = null;
                if ("2".equals(choice)) {
                    out.print("Enter filename (default: " + meta.getSuggestedFilename() + "): ");
                    out.flush();
                    String entered = reader.readLine();
                    if (entered != null && !entered.trim().isEmpty()) {
                        customName = entered.trim();
                    }
                } else if (!choice.isEmpty() && !"1".equals(choice)) {
                    out.println("Invalid option: " + choice);
                    return;
                }

                ConflictPolicy policy = baseOptions.isOverwrite()
                        ? ConflictPolicy.OVERWRITE
                        : (baseOptions.isResume() ? ConflictPolicy.RESUME_IF_MATCH : ConflictPolicy.AUTO_RENAME);

                File outputTarget;
                if (customName != null) {
                    Path dir = Paths.get(baseOptions.getOutputPath()).toAbsolutePath().normalize();
                    outputTarget = FilenameSanitizer.resolveSafeChildPath(dir, customName, "download").toFile();
                } else {
                    outputTarget = new File(baseOptions.getOutputPath());
                }

                DirectDownloadRequest req = DirectDownloadRequest.builder(url, outputTarget)
                        .metadata(meta)
                        .headers(baseOptions.getCustomHeaders())
                        .cookieFile(cookiePath)
                        .resumable(baseOptions.isResume())
                        .conflictPolicy(policy)
                        .expectedChecksum(baseOptions.getChecksum())
                        .build();

                DirectFileService.DirectDownloadResult result = directService.download(
                        req,
                        customName == null ? ensureDirHint(baseOptions.getOutputPath()) : null,
                        progressBar,
                        DownloadControl.NONE);
                progressBar.finishLineIfActive();
                out.println("Direct download complete! Saved to: " + result.getOutputFile().getAbsolutePath());
                return;
            }

            // Fallback branch when user chose [1] on a dynamic .torrent
            ConflictPolicy policy = baseOptions.isOverwrite()
                    ? ConflictPolicy.OVERWRITE
                    : (baseOptions.isResume() ? ConflictPolicy.RESUME_IF_MATCH : ConflictPolicy.AUTO_RENAME);
            DirectDownloadRequest req = DirectDownloadRequest.builder(url, new File(baseOptions.getOutputPath()))
                    .metadata(meta)
                    .headers(baseOptions.getCustomHeaders())
                    .cookieFile(cookiePath)
                    .resumable(baseOptions.isResume())
                    .conflictPolicy(policy)
                    .expectedChecksum(baseOptions.getChecksum())
                    .build();
            DirectFileService.DirectDownloadResult result = directService.download(
                    req, ensureDirHint(baseOptions.getOutputPath()), progressBar, DownloadControl.NONE);
            progressBar.finishLineIfActive();
            out.println("Direct download complete! Saved to: " + result.getOutputFile().getAbsolutePath());
        } catch (DownloadAuthExpiredException e) {
            progressBar.finishLineIfActive();
            out.println("Authentication/link expired (HTTP " + e.getStatusCode() + "): " + e.getMessage());
            out.println("Partial files (.part / .part.meta) preserved for resume.");
        } catch (ChecksumMismatchException e) {
            progressBar.finishLineIfActive();
            out.println("Checksum verification failed: " + e.getMessage());
            out.println("Partial file kept at: " + e.getPartialFile());
        } catch (IllegalArgumentException e) {
            progressBar.finishLineIfActive();
            out.println("Invalid direct download input: " + e.getMessage());
        } catch (IOException e) {
            progressBar.finishLineIfActive();
            out.println("Direct download failed: " + e.getMessage());
        } catch (Exception e) {
            progressBar.finishLineIfActive();
            out.println("Error: " + e.getMessage());
        }
    }

    private void handleTorrentSearch(String query) {
        if (query.isEmpty()) {
            out.println("Usage: search <keyword>");
            return;
        }
        out.println("Searching public torrent indexers for \"" + query + "\"...");
        TorrentSearchService searchService = new TorrentSearchService(service.getProxyConfig());
        TorrentSearchService.SearchResponse response = searchService.search(
                query, "ALL", TorrentSearchService.SortOrder.SEEDERS, 20);
        BtCliPrinter.printSearchResults(out, query, response, 20);

        List<TorrentSearchResult> results = response.getResults();
        if (results.isEmpty()) {
            return;
        }
        out.print("Enter result number to download [1-" + Math.min(20, results.size()) + "] (Enter to cancel): ");
        out.flush();
        try {
            String pick = reader.readLine();
            if (pick == null || pick.trim().isEmpty()) {
                return;
            }
            int idx = Integer.parseInt(pick.trim()) - 1;
            if (idx < 0 || idx >= Math.min(20, results.size())) {
                out.println("Invalid selection.");
                return;
            }
            TorrentSearchResult chosen = results.get(idx);
            out.println("Selected: " + chosen.getTitle());
            handleBtInput(chosen.getMagnetUri());
        } catch (NumberFormatException e) {
            out.println("Invalid number.");
        } catch (IOException e) {
            out.println("Failed to read input: " + e.getMessage());
        }
    }

    private void handleBtInput(String rawInput) {
        try {
            BtEngine engine = getOrCreateBtEngine();
            BtInputParser.ParsedBtInput parsed = BtInputParser.parse(rawInput);
            TorrentMetadata meta = null;

            if (parsed.getType() == BtInputParser.InputType.LOCAL_TORRENT
                    || parsed.getType() == BtInputParser.InputType.REMOTE_TORRENT) {
                meta = engine.fetchMetadata(rawInput, service.getHttpHelper(), 45);
                BtCliPrinter.printTorrentSummary(out, meta);
            } else {
                out.println("BT Magnet  : " + (parsed.getDisplayName() != null ? parsed.getDisplayName() : parsed.getInfoHash()));
            }

            out.println("Select BitTorrent action:");
            out.println("  [1] Download all files (default, press Enter)");
            out.println("  [2] Inspect file list and choose specific files");
            out.println("  [0] Cancel");
            out.print("Choice [1]: ");
            out.flush();

            String choice = reader.readLine();
            if (choice == null) {
                return;
            }
            choice = choice.trim();
            if (choice.isEmpty()) {
                choice = "1";
            }
            if ("0".equals(choice)) {
                out.println("Cancelled.");
                return;
            }

            Set<Integer> selectedFiles = null;
            if ("2".equals(choice)) {
                if (meta == null) {
                    out.println("Fetching magnet metadata from DHT/trackers (up to 45s)...");
                    meta = engine.fetchMetadata(rawInput, service.getHttpHelper(), 45);
                    BtCliPrinter.printTorrentSummary(out, meta);
                }
                BtCliPrinter.printTorrentFilesTable(out, meta);
                out.print("Enter file indices (e.g. 0,2-4 or 'all', Enter to cancel): ");
                out.flush();
                String spec = reader.readLine();
                if (spec == null || spec.trim().isEmpty()) {
                    out.println("Cancelled.");
                    return;
                }
                selectedFiles = BtInputParser.parseFileSelectionSpec(spec.trim(), meta.getFiles().size());
            } else if (!"1".equals(choice)) {
                out.println("Invalid option: " + choice);
                return;
            }

            BtConfig cfg = engine.getConfig();
            out.println("Upload Cap : "
                    + (cfg.getMaxUploadRateKBps() > 0 ? cfg.getMaxUploadRateKBps() + " KB/s" : "Unlimited")
                    + "  |  Disk Protection : Sparse + OS Cache (" + cfg.getMaxQueuedDiskBytesMB() + " MB queue)");
            BtCliPrinter.BtCliProgressRenderer renderer = new BtCliPrinter.BtCliProgressRenderer(out);
            try {
                File saved = engine.download(
                        rawInput,
                        meta,
                        new File(baseOptions.getOutputPath()),
                        selectedFiles,
                        null,
                        service.getHttpHelper(),
                        renderer,
                        DownloadControl.NONE
                );
                renderer.finishLineIfActive();
                out.println("BT Download complete! Saved to: " + saved.getAbsolutePath());
            } catch (IOException e) {
                renderer.finishLineIfActive();
                throw e;
            }
        } catch (IllegalArgumentException e) {
            out.println("Invalid BT input: " + e.getMessage());
        } catch (IOException e) {
            out.println("BT Download failed: " + e.getMessage());
        } catch (Exception e) {
            out.println("Error: " + e.getMessage());
        }
    }

    private void handleSingleVideo(String urlInput) {
        try {
            VideoInfo info = service.fetchInfo(urlInput, reader);
            FormatTablePrinter.printVideoSummary(out, info);

            out.println("Select download option:");
            out.println("  [1] Best quality MP4 (default, press Enter)");
            out.println("  [2] 1080p Full HD MP4");
            out.println("  [3] 720p HD MP4");
            out.println("  [4] 360p Fast progressive MP4 (no muxing)");
            out.println("  [5] Audio only (M4A)");
            out.println("  [6] List all formats and choose by itag");
            out.println("  [0] Cancel");
            out.print("Choice [1]: ");
            out.flush();

            String choice = reader.readLine();
            if (choice == null) {
                return;
            }
            choice = choice.trim();
            if (choice.isEmpty()) {
                choice = "1";
            }

            String quality = baseOptions.getQuality();
            String formatSpec = null;

            if ("0".equals(choice)) {
                out.println("Cancelled.");
                return;
            } else if ("1".equals(choice)) {
                quality = "best";
            } else if ("2".equals(choice)) {
                quality = "1080p";
            } else if ("3".equals(choice)) {
                quality = "720p";
            } else if ("4".equals(choice)) {
                quality = "progressive";
            } else if ("5".equals(choice)) {
                quality = "audio";
            } else if ("6".equals(choice)) {
                FormatTablePrinter.printFormatTable(out, info);
                out.print("Enter itag (e.g. 18 for single stream, 137+140 for muxed, Enter to cancel): ");
                out.flush();
                String custom = reader.readLine();
                if (custom == null || custom.trim().isEmpty()) {
                    out.println("Cancelled.");
                    return;
                }
                formatSpec = custom.trim();
            } else {
                out.println("Invalid option: " + choice);
                return;
            }

            service.download(info, baseOptions.getOutputPath(), formatSpec, quality, baseOptions.isOverwrite());
        } catch (IllegalArgumentException e) {
            out.println("Invalid input: " + e.getMessage());
        } catch (IOException e) {
            out.println("Download failed: " + e.getMessage());
        } catch (Exception e) {
            out.println("Error: " + e.getMessage());
        }
    }

    private static String ensureDirHint(String path) {
        if (path == null || path.isEmpty()) {
            return "." + File.separator;
        }
        return (path.endsWith("/") || path.endsWith("\\")) ? path : (path + File.separator);
    }

    private void printBanner() {
        out.println("========================================================================");
        out.println("         CLI Video, Direct File & BT Downloader (Java 21) v" + CliParser.APP_VERSION);
        out.println("========================================================================");
        out.println("Proxy      : " + service.getProxyConfig().getSourceDescription());
        out.println("Mux Engine : " + (service.isFfmpegAvailable()
                ? "Pure-Java MP4 Muxer + FFmpeg (up to 4K)"
                : "Pure-Java MP4 Muxer (no FFmpeg required, up to 1080p60)"));
        out.println("Output Dir : " + new File(baseOptions.getOutputPath()).getAbsolutePath());
        out.println("========================================================================");
    }
}
