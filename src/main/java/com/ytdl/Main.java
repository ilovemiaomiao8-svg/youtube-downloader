package com.ytdl;

import com.ytdl.cli.CliOptions;
import com.ytdl.cli.CliParser;
import com.ytdl.cli.FormatTablePrinter;
import com.ytdl.cli.InteractiveShell;
import com.ytdl.gui.MainWindow;
import com.ytdl.net.ProxyConfig;
import com.ytdl.youtube.VideoInfo;

import java.awt.GraphicsEnvironment;
import java.io.IOException;

/**
 * Main entry point for the CLI Video Downloader.
 */
public final class Main {

    static {
        // Enable JVM system proxy support before any networking classes initialize
        System.setProperty("java.net.useSystemProxies", "true");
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

        boolean noUrlProvided = (options.getUrl() == null || options.getUrl().trim().isEmpty());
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

        // Interactive mode when no URL is passed on the command line
        if (options.getUrl() == null || options.getUrl().trim().isEmpty()) {
            new InteractiveShell(service, options, System.out).run();
            return 0;
        }

        // Direct CLI mode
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
}
