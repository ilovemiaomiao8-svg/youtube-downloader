package com.ytdl;

import com.ytdl.bt.BtConfig;
import com.ytdl.bt.BtEngine;
import com.ytdl.bt.BtInputParser;
import com.ytdl.bt.TorrentMetadata;
import com.ytdl.bt.search.TorrentSearchResult;
import com.ytdl.bt.search.TorrentSearchService;
import com.ytdl.cli.BtCliPrinter;
import com.ytdl.cli.CliOptions;
import com.ytdl.cli.CliParser;
import com.ytdl.cli.FormatTablePrinter;
import com.ytdl.cli.InteractiveShell;
import com.ytdl.download.DownloadControl;
import com.ytdl.gui.MainWindow;
import com.ytdl.net.ProxyConfig;
import com.ytdl.youtube.VideoInfo;

import java.awt.GraphicsEnvironment;
import java.io.File;
import java.io.IOException;
import java.util.List;
import java.util.Set;

/**
 * Main entry point for the CLI Video Downloader.
 */
public final class Main {

    static {
        // Enable JVM system proxy support before any networking classes initialize
        System.setProperty("java.net.useSystemProxies", "true");
        // Raise default HTTP keep-alive connection pool limit (JVM default is 5) for multi-chunk downloads
        if (System.getProperty("http.maxConnections") == null) {
            System.setProperty("http.maxConnections", "32");
        }
    }

    private Main() {
    }

    public static void main(String[] args) {
        int exitCode = run(args);
        if (exitCode != 0) {
            System.exit(exitCode);
        }
    }

    static int run(String[] args) {
        CliOptions options;
        try {
            options = CliParser.parse(args);
        } catch (IllegalArgumentException e) {
            System.err.println("Argument error: " + e.getMessage());
            System.err.println("Use --help to view full usage.");
            return 2;
        }

        if (options.isShowHelp()) {
            System.out.println(CliParser.buildHelpText());
            return 0;
        }

        if (options.isShowVersion()) {
            System.out.println("ytdl v" + CliParser.APP_VERSION + " (Java " + System.getProperty("java.version") + ")");
            return 0;
        }

        boolean noUrlProvided = (options.getUrl() == null || options.getUrl().trim().isEmpty())
                && (options.getSearchQuery() == null || options.getSearchQuery().trim().isEmpty());
        boolean launchGui = options.isGui()
                || (noUrlProvided && System.console() == null && !GraphicsEnvironment.isHeadless() && args.length == 0);
        if (launchGui) {
            if (GraphicsEnvironment.isHeadless()) {
                System.err.println("Cannot launch GUI in a headless environment.");
                return 1;
            }
            MainWindow.launch(options);
            return 0;
        }

        ProxyConfig proxyConfig;
        try {
            proxyConfig = ProxyConfig.resolve(options.getProxy(), options.isNoProxy());
        } catch (IllegalArgumentException e) {
            System.err.println("Proxy configuration error: " + e.getMessage());
            return 2;
        }

        DownloadService service;
        try {
            service = new DownloadService(
                    proxyConfig,
                    options.getCookiesPath(),
                    options.getFfmpegPath(),
                    options.getThreads(),
                    options.isVerbose(),
                    System.out
            );
        } catch (IOException e) {
            System.err.println("Initialization failed: " + e.getMessage());
            return 1;
        }

        // Direct CLI torrent search mode (-s / --search)
        if (options.getSearchQuery() != null && !options.getSearchQuery().trim().isEmpty()) {
            return runCliTorrentSearch(options, proxyConfig);
        }

        // Interactive mode when no URL is passed on the command line
        if (options.getUrl() == null || options.getUrl().trim().isEmpty()) {
            new InteractiveShell(service, options, System.out).run();
            return 0;
        }

        // Direct CLI BitTorrent mode (magnet / .torrent / remote .torrent / bare InfoHash)
        if (BtInputParser.isBtInput(options.getUrl())) {
            return runCliBtDownload(options, service);
        }

        // Direct CLI video mode
        try {
            VideoInfo info = service.fetchInfo(options.getUrl());
            if (options.isListFormats()) {
                service.printFormats(info);
                return 0;
            }
            FormatTablePrinter.printVideoSummary(System.out, info);
            service.download(
                    info,
                    options.getOutputPath(),
                    options.getFormatSpec(),
                    options.getQuality(),
                    options.isOverwrite()
            );
            return 0;
        } catch (IllegalArgumentException e) {
            System.err.println("Error: " + e.getMessage());
            return 2;
        } catch (IOException e) {
            System.err.println("Error: " + e.getMessage());
            if (options.isVerbose()) {
                e.printStackTrace(System.err);
            }
            return 1;
        } catch (Exception e) {
            System.err.println("Unexpected error: " + e.getMessage());
            if (options.isVerbose()) {
                e.printStackTrace(System.err);
            }
            return 1;
        }
    }

    private static int runCliTorrentSearch(CliOptions options, ProxyConfig proxyConfig) {
        String query = options.getSearchQuery().trim();
        System.out.println("Searching torrents for \"" + query + "\" (" + proxyConfig.getSourceDescription() + ")...");
        TorrentSearchService searchService = new TorrentSearchService(proxyConfig);
        TorrentSearchService.SearchResponse response = searchService.search(
                query, "ALL", TorrentSearchService.SortOrder.SEEDERS, 25);
        BtCliPrinter.printSearchResults(System.out, query, response, 25);
        List<TorrentSearchResult> results = response.getResults();
        if (!results.isEmpty()) {
            System.out.println();
            System.out.println("Top Magnet URIs (pass any magnet to `ytdl \"<magnet>\"` to download):");
            int show = Math.min(5, results.size());
            for (int i = 0; i < show; i++) {
                TorrentSearchResult r = results.get(i);
                System.out.println("  [" + (i + 1) + "] " + r.getMagnetUri());
            }
        }
        return 0;
    }

    private static int runCliBtDownload(CliOptions options, DownloadService service) {
        BtConfig btConfig = options.toBtConfig();
        BtEngine btEngine = new BtEngine(btConfig);
        final DownloadControl control = new DownloadControl();
        Thread shutdownHook = new Thread(() -> {
            control.cancel();
            btEngine.shutdown();
        }, "ytdl-bt-cli-shutdown");
        Runtime.getRuntime().addShutdownHook(shutdownHook);

        try {
            if (options.isListFormats()) {
                System.out.println("Fetching BitTorrent metadata...");
                TorrentMetadata meta = btEngine.fetchMetadata(options.getUrl(), service.getHttpHelper(), 45);
                BtCliPrinter.printTorrentSummary(System.out, meta);
                BtCliPrinter.printTorrentFilesTable(System.out, meta);
                return 0;
            }

            TorrentMetadata meta = null;
            Set<Integer> selectedFiles = null;
            if (options.getBtFiles() != null && !options.getBtFiles().trim().isEmpty()) {
                System.out.println("Fetching torrent file list for --files selection...");
                meta = btEngine.fetchMetadata(options.getUrl(), service.getHttpHelper(), 45);
                BtCliPrinter.printTorrentSummary(System.out, meta);
                selectedFiles = BtInputParser.parseFileSelectionSpec(options.getBtFiles(), meta.getFiles().size());
                System.out.println("Selected files : " + selectedFiles.size() + " / " + meta.getNonPadFileCount());
            }

            File outDir = new File(options.getOutputPath());
            System.out.println("Output Dir     : " + outDir.getAbsolutePath());
            System.out.println("Upload Cap     : "
                    + (btConfig.getMaxUploadRateKBps() > 0 ? btConfig.getMaxUploadRateKBps() + " KB/s" : "Unlimited")
                    + "  |  Upload Slots : " + btConfig.getMaxUploadSlots()
                    + "  |  Disk Queue : " + btConfig.getMaxQueuedDiskBytesMB() + " MB (Sparse + OS Cache)");
            System.out.println();

            BtCliPrinter.BtCliProgressRenderer renderer = new BtCliPrinter.BtCliProgressRenderer(System.out);
            try {
                File saved = btEngine.download(
                        options.getUrl(),
                        meta,
                        outDir,
                        selectedFiles,
                        null,
                        service.getHttpHelper(),
                        renderer,
                        control
                );
                renderer.finishLineIfActive();
                System.out.println();
                System.out.println("BT Download complete!");
                System.out.println("Saved to : " + saved.getAbsolutePath());
                return 0;
            } catch (IOException e) {
                renderer.finishLineIfActive();
                throw e;
            }
        } catch (IllegalArgumentException e) {
            System.err.println("Error: " + e.getMessage());
            return 2;
        } catch (IOException e) {
            System.err.println("BT Error: " + e.getMessage());
            if (options.isVerbose()) {
                e.printStackTrace(System.err);
            }
            return 1;
        } finally {
            btEngine.shutdown();
            try {
                Runtime.getRuntime().removeShutdownHook(shutdownHook);
            } catch (IllegalStateException ignored) {
            }
        }
    }
}
