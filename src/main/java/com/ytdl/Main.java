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
import com.ytdl.cli.DirectCliPrinter;
import com.ytdl.cli.FormatTablePrinter;
import com.ytdl.cli.InteractiveShell;
import com.ytdl.cli.ProgressBar;
import com.ytdl.download.ChecksumMismatchException;
import com.ytdl.download.ConflictPolicy;
import com.ytdl.download.DirectDownloadRequest;
import com.ytdl.download.DirectFileService;
import com.ytdl.download.DownloadAuthExpiredException;
import com.ytdl.download.DownloadCancelledException;
import com.ytdl.download.DownloadControl;
import com.ytdl.download.DownloadPausedException;
import com.ytdl.download.InsufficientDiskSpaceException;
import com.ytdl.download.TokenBucketRateLimiter;
import com.ytdl.gui.MainWindow;
import com.ytdl.nas.NasConfig;
import com.ytdl.nas.staging.NasSequentialTransfer;
import com.ytdl.nas.staging.NasStagingPipeline;
import com.ytdl.nas.staging.StorageTargetClassifier;
import com.ytdl.net.DirectFileMetadata;
import com.ytdl.net.HttpHelper;
import com.ytdl.net.HttpStatusException;
import com.ytdl.net.InputClassifier;
import com.ytdl.net.ProxyConfig;
import com.ytdl.youtube.VideoInfo;

import java.awt.GraphicsEnvironment;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * Main entry point for the CLI Video, Direct File & BitTorrent Downloader.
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

        return dispatchSingleInput(options.getUrl(), options, proxyConfig, service);
    }

    private static int dispatchSingleInput(String rawInput,
                                           CliOptions options,
                                           ProxyConfig proxyConfig,
                                           DownloadService service) {
        InputClassifier.Result classified = InputClassifier.classify(rawInput, options.isDirect());
        switch (classified.getType()) {
            case BITTORRENT:
                return runCliBtDownload(classified.getNormalizedInput(), options, service);
            case DIRECT_HTTP:
                return runCliDirectDownload(classified.getNormalizedInput(), options, proxyConfig, service);
            case BATCH_LIST:
                return runCliBatchFile(classified.getNormalizedInput(), options, proxyConfig, service);
            case YOUTUBE:
            case BILIBILI:
                return runCliVideoDownload(classified.getNormalizedInput(), options, service);
            case UNKNOWN:
            default:
                System.err.println("Error: Unsupported input (" + classified.getReason() + "): " + rawInput);
                System.err.println("Supported: YouTube/Bilibili URLs, HTTP/HTTPS direct file URLs, magnet/.torrent, or a local .txt URL list.");
                return 2;
        }
    }

    private static int runCliBatchFile(String filePath,
                                       CliOptions options,
                                       ProxyConfig proxyConfig,
                                       DownloadService service) {
        List<String> lines;
        try {
            lines = Files.readAllLines(Paths.get(filePath), StandardCharsets.UTF_8);
        } catch (IOException e) {
            System.err.println("Failed to read batch file " + filePath + ": " + e.getMessage());
            return 1;
        }
        int total = 0;
        int failed = 0;
        for (String line : lines) {
            String trimmed = InputClassifier.cleanInput(line);
            if (trimmed.isEmpty() || trimmed.startsWith("#")) {
                continue;
            }
            total++;
            System.out.println("\n=== Batch Item [" + total + "]: " + trimmed + " ===");
            int rc = dispatchSingleInput(trimmed, options, proxyConfig, service);
            if (rc != 0) {
                failed++;
            }
        }
        System.out.println("\nBatch complete: " + (total - failed) + " succeeded, " + failed + " failed.");
        return failed == 0 ? 0 : 1;
    }

    private static int runCliVideoDownload(String targetUrl, CliOptions options, DownloadService service) {
        Path cliStagingDir = null;
        boolean stagingComplete = false;
        try {
            VideoInfo info = service.fetchInfo(targetUrl);
            if (options.isListFormats()) {
                service.printFormats(info);
                return 0;
            }
            FormatTablePrinter.printVideoSummary(System.out, info);

            NasConfig nasCfg = resolveCliNasConfig(options);
            String rawOutput = options.getOutputPath();
            boolean explicitFilePath = isExplicitFileTarget(rawOutput, options.isOutputPathExplicit());
            Path nasTargetDir = resolveCliTargetDir(rawOutput, explicitFilePath);
            StorageTargetClassifier classifier = new StorageTargetClassifier();
            StorageTargetClassifier.Classification targetClass = classifier.classify(nasTargetDir.toString(), nasCfg);

            if (!targetClass.requiresLocalStaging()) {
                service.download(
                        info,
                        rawOutput,
                        options.getFormatSpec(),
                        options.getQuality(),
                        options.isOverwrite()
                );
                return 0;
            }

            NasStagingPipeline pipeline = new NasStagingPipeline(classifier, new NasSequentialTransfer(), nasCfg.getMaxConcurrentNasTransfers());
            String taskId = "cli-vid-" + UUID.randomUUID().toString().substring(0, 8);
            cliStagingDir = nasCfg.resolveLocalStagingDir().resolve(taskId);
            Files.createDirectories(cliStagingDir);
            System.out.println("NAS Staging    : " + targetClass.getDetail());
            System.out.println("Local Staging  : " + cliStagingDir.toAbsolutePath());

            String stageOutputArg = explicitFilePath
                    ? cliStagingDir.resolve(Paths.get(rawOutput).getFileName().toString()).toString()
                    : cliStagingDir.toString();

            File stagedFile = service.download(
                    info,
                    stageOutputArg,
                    options.getFormatSpec(),
                    options.getQuality(),
                    true
            );
            String finalName = explicitFilePath
                    ? Paths.get(rawOutput).getFileName().toString()
                    : stagedFile.getName();
            ConflictPolicy conflictPolicy = options.isOverwrite()
                    ? ConflictPolicy.OVERWRITE : ConflictPolicy.AUTO_RENAME;

            ProgressBar nasProgress = new ProgressBar(System.out);
            NasSequentialTransfer.TransferResult transferred = transferCliPayloadToNas(
                    pipeline, nasCfg, stagedFile.toPath(), nasTargetDir, finalName,
                    taskId, cliStagingDir.resolve("transfer_manifest.json"),
                    conflictPolicy, DownloadControl.NONE, nasProgress);
            stagingComplete = true;
            System.out.println("Saved to NAS   : " + transferred.getFinalPath().toAbsolutePath());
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
        } finally {
            if (stagingComplete && cliStagingDir != null) {
                NasStagingPipeline.deleteRecursivelyQuietly(cliStagingDir);
            }
        }
    }

    private static int runCliDirectDownload(String url,
                                            CliOptions options,
                                            ProxyConfig proxyConfig,
                                            DownloadService service) {
        Path cookiePath = (options.getCookiesPath() != null && !options.getCookiesPath().trim().isEmpty())
                ? Paths.get(options.getCookiesPath().trim())
                : null;

        HttpHelper directHttp = new HttpHelper(proxyConfig)
                .withCookieFile(cookiePath)
                .withBlockPrivateNet(options.isBlockPrivateNet());

        TokenBucketRateLimiter rateLimiter = options.getLimitRateBytesPerSec() > 0L
                ? new TokenBucketRateLimiter(options.getLimitRateBytesPerSec())
                : null;

        DirectFileService directService = new DirectFileService(directHttp, options.getThreads(), -1L, rateLimiter);

        final DownloadControl control = new DownloadControl();
        final CountDownLatch finishedLatch = new CountDownLatch(1);
        Thread shutdownHook = new Thread(() -> {
            control.pause();
            try {
                finishedLatch.await(2500L, TimeUnit.MILLISECONDS);
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            }
        }, "ytdl-direct-cli-shutdown");
        Runtime.getRuntime().addShutdownHook(shutdownHook);

        ProgressBar progressBar = new ProgressBar(System.out);
        try {
            System.out.println("Probing file metadata (" + proxyConfig.getSourceDescription() + ")...");
            DirectFileMetadata meta = directService.probe(url, options.getCustomHeaders(), cookiePath);
            DirectCliPrinter.printMetadataSummary(System.out, meta);

            if (options.isListFormats()) {
                return 0;
            }

            // Optional dynamic .torrent handoff to BitTorrent engine only when --auto-bt is explicitly enabled
            if (meta.isTorrentContent() && options.isAutoBt() && !options.isDirect()) {
                System.out.println("Handing off dynamic .torrent URL to BitTorrent engine (--auto-bt)...");
                finishedLatch.countDown();
                removeShutdownHookQuietly(shutdownHook);
                return runCliBtDownload(meta.getFinalUrl(), options, service);
            }

            ConflictPolicy conflictPolicy;
            if (options.isOverwrite()) {
                conflictPolicy = ConflictPolicy.OVERWRITE;
            } else if (options.isResume()) {
                conflictPolicy = ConflictPolicy.RESUME_IF_MATCH;
            } else {
                conflictPolicy = ConflictPolicy.AUTO_RENAME;
            }

            String rawOutput = options.getOutputPath();
            boolean explicitFilePath = isExplicitFileTarget(rawOutput, options.isOutputPathExplicit());
            Path nasTargetDir = resolveCliTargetDir(rawOutput, explicitFilePath);
            NasConfig nasCfg = resolveCliNasConfig(options);
            StorageTargetClassifier classifier = new StorageTargetClassifier();
            StorageTargetClassifier.Classification targetClass = classifier.classify(nasTargetDir.toString(), nasCfg);

            if (!targetClass.requiresLocalStaging()) {
                File outputTarget = new File(rawOutput);
                String rawOutputHint = options.isOutputPathExplicit()
                        ? rawOutput
                        : (rawOutput.endsWith("/") || rawOutput.endsWith("\\") ? rawOutput : rawOutput + File.separator);
                DirectDownloadRequest request = DirectDownloadRequest.builder(url, outputTarget)
                        .metadata(meta)
                        .headers(options.getCustomHeaders())
                        .cookieFile(cookiePath)
                        .resumable(options.isResume())
                        .conflictPolicy(conflictPolicy)
                        .expectedChecksum(options.getChecksum())
                        .build();

                DirectFileService.DirectDownloadResult result = directService.download(
                        request, rawOutputHint, progressBar, control);
                progressBar.finishLineIfActive();

                if (result.isSkipped()) {
                    System.out.println("Skipped (already exists): " + result.getOutputFile().getAbsolutePath());
                } else {
                    System.out.println("Download complete!" + (result.isResumed() ? " (resumed)" : ""));
                    System.out.println("Saved to : " + result.getOutputFile().getAbsolutePath());
                }
                return 0;
            }

            NasStagingPipeline pipeline = new NasStagingPipeline(classifier, new NasSequentialTransfer(), nasCfg.getMaxConcurrentNasTransfers());
            String taskId = "cli-dl-" + UUID.randomUUID().toString().substring(0, 8);
            Path cliStagingDir = nasCfg.resolveLocalStagingDir().resolve(taskId);
            Files.createDirectories(cliStagingDir);
            System.out.println("NAS Staging    : " + targetClass.getDetail());
            System.out.println("Local Staging  : " + cliStagingDir.toAbsolutePath());

            if (meta.getContentLength() > 0L) {
                pipeline.checkDualDiskSpace(cliStagingDir, meta.getContentLength(),
                        nasTargetDir, meta.getContentLength(),
                        msg -> System.out.println("[NAS Notice] " + msg));
            }

            File stageTarget = explicitFilePath
                    ? cliStagingDir.resolve(Paths.get(rawOutput).getFileName().toString()).toFile()
                    : cliStagingDir.toFile();
            String stageOutputHint = explicitFilePath
                    ? stageTarget.getAbsolutePath()
                    : cliStagingDir.toAbsolutePath().toString() + File.separator;

            DirectDownloadRequest stagedRequest = DirectDownloadRequest.builder(url, stageTarget)
                    .metadata(meta)
                    .headers(options.getCustomHeaders())
                    .cookieFile(cookiePath)
                    .resumable(options.isResume())
                    .conflictPolicy(ConflictPolicy.OVERWRITE)
                    .expectedChecksum(options.getChecksum())
                    .build();

            DirectFileService.DirectDownloadResult stagedResult = directService.download(
                    stagedRequest, stageOutputHint, progressBar, control);
            progressBar.finishLineIfActive();

            String finalName = explicitFilePath
                    ? Paths.get(rawOutput).getFileName().toString()
                    : stagedResult.getOutputFile().getName();

            NasSequentialTransfer.TransferResult nasResult = transferCliPayloadToNas(
                    pipeline, nasCfg, stagedResult.getOutputFile().toPath(), nasTargetDir, finalName,
                    taskId, cliStagingDir.resolve("transfer_manifest.json"),
                    conflictPolicy, control, progressBar);
            NasStagingPipeline.deleteRecursivelyQuietly(cliStagingDir);

            if (nasResult.isSkipped()) {
                System.out.println("Skipped on NAS (already exists): " + nasResult.getFinalPath().toAbsolutePath());
            } else {
                System.out.println("Download & NAS write complete!"
                        + (nasResult.isResumed() ? " (NAS resumed)" : ""));
                System.out.println("Saved to NAS : " + nasResult.getFinalPath().toAbsolutePath());
            }
            return 0;
        } catch (DownloadPausedException e) {
            progressBar.finishLineIfActive();
            System.err.println("Download paused. Partial data (.part / .part.meta) preserved for resume.");
            return 130;
        } catch (DownloadCancelledException e) {
            progressBar.finishLineIfActive();
            System.err.println("Download cancelled.");
            return 130;
        } catch (DownloadAuthExpiredException e) {
            progressBar.finishLineIfActive();
            System.err.println("Authentication/link expired (HTTP " + e.getStatusCode() + "): " + e.getMessage());
            System.err.println("Partial download (.part / .part.meta) has been preserved. Refresh your link/cookies and re-run to resume.");
            return 1;
        } catch (ChecksumMismatchException e) {
            progressBar.finishLineIfActive();
            System.err.println("Checksum verification failed: " + e.getMessage());
            System.err.println("The partial file has been preserved for inspection: " + e.getPartialFile());
            return 1;
        } catch (InsufficientDiskSpaceException e) {
            progressBar.finishLineIfActive();
            System.err.println("Insufficient disk space: " + e.getMessage());
            return 1;
        } catch (HttpStatusException e) {
            progressBar.finishLineIfActive();
            System.err.println("HTTP Error (" + e.getStatusCode() + "): " + e.getMessage());
            if (options.isVerbose()) {
                e.printStackTrace(System.err);
            }
            return 1;
        } catch (IllegalArgumentException e) {
            progressBar.finishLineIfActive();
            System.err.println("Error: " + e.getMessage());
            return 2;
        } catch (IOException e) {
            progressBar.finishLineIfActive();
            System.err.println("Download error: " + e.getMessage());
            if (options.isVerbose()) {
                e.printStackTrace(System.err);
            }
            return 1;
        } finally {
            finishedLatch.countDown();
            removeShutdownHookQuietly(shutdownHook);
        }
    }

    private static void removeShutdownHookQuietly(Thread hook) {
        try {
            Runtime.getRuntime().removeShutdownHook(hook);
        } catch (IllegalStateException ignored) {
        }
    }

    static NasConfig resolveCliNasConfig(CliOptions options) {
        NasConfig nas = new NasConfig();
        if (options != null && options.getNasStagingDir() != null && !options.getNasStagingDir().trim().isEmpty()) {
            nas.setLocalStagingDir(options.getNasStagingDir().trim());
            nas.setStagingMode(NasConfig.StagingMode.ALWAYS);
        } else {
            nas.setStagingMode(NasConfig.StagingMode.AUTO);
        }
        nas.normalize();
        return nas;
    }

    private static boolean isExplicitFileTarget(String rawOutput, boolean outputPathExplicit) {
        if (!outputPathExplicit || rawOutput == null || rawOutput.trim().isEmpty()) {
            return false;
        }
        String trimmed = rawOutput.trim();
        if (trimmed.endsWith("/") || trimmed.endsWith("\\")) {
            return false;
        }
        Path p = Paths.get(trimmed);
        if (Files.isDirectory(p)) {
            return false;
        }
        Path fileName = p.getFileName();
        return fileName != null && fileName.toString().contains(".");
    }

    private static Path resolveCliTargetDir(String rawOutput, boolean explicitFilePath) {
        Path p = Paths.get(rawOutput != null && !rawOutput.trim().isEmpty() ? rawOutput.trim() : ".");
        if (explicitFilePath) {
            Path parent = p.getParent();
            return parent != null ? parent : Paths.get(".");
        }
        return p;
    }

    private static NasSequentialTransfer.TransferResult transferCliPayloadToNas(
            NasStagingPipeline pipeline,
            NasConfig nasCfg,
            Path stagedPayload,
            Path nasTargetDir,
            String finalName,
            String taskId,
            Path manifestFile,
            ConflictPolicy conflictPolicy,
            DownloadControl control,
            ProgressBar progressBar) throws IOException {
        final String label = "NAS Write";
        final boolean[] started = {false};
        NasSequentialTransfer.TransferResult result = pipeline.deliverPayloadToNas(
                stagedPayload,
                nasTargetDir,
                finalName,
                taskId,
                manifestFile,
                conflictPolicy,
                nasCfg,
                control,
                (transferredBytes, totalBytes, speedBps, etaSeconds) -> {
                    if (!started[0]) {
                        started[0] = true;
                        progressBar.onStart(label, totalBytes);
                    }
                    progressBar.onProgress(label, transferredBytes, totalBytes);
                });
        if (started[0]) {
            progressBar.onComplete(label, result.getBytesTransferred());
        } else {
            progressBar.finishLineIfActive();
        }
        return result;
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

    private static int runCliBtDownload(String targetInput, CliOptions options, DownloadService service) {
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
                TorrentMetadata meta = btEngine.fetchMetadata(targetInput, service.getHttpHelper(), 45);
                BtCliPrinter.printTorrentSummary(System.out, meta);
                BtCliPrinter.printTorrentFilesTable(System.out, meta);
                return 0;
            }

            TorrentMetadata meta = null;
            Set<Integer> selectedFiles = null;
            if (options.getBtFiles() != null && !options.getBtFiles().trim().isEmpty()) {
                System.out.println("Fetching torrent file list for --files selection...");
                meta = btEngine.fetchMetadata(targetInput, service.getHttpHelper(), 45);
                BtCliPrinter.printTorrentSummary(System.out, meta);
                selectedFiles = BtInputParser.parseFileSelectionSpec(options.getBtFiles(), meta.getFiles().size());
                System.out.println("Selected files : " + selectedFiles.size() + " / " + meta.getNonPadFileCount());
            }

            File outDir = new File(options.getOutputPath());
            NasConfig nasCfg = resolveCliNasConfig(options);
            StorageTargetClassifier classifier = new StorageTargetClassifier();
            StorageTargetClassifier.Classification targetClass = classifier.classify(outDir.getPath(), nasCfg);
            boolean useStaging = targetClass.requiresLocalStaging();
            Path cliStagingDir = null;
            File effectiveOutDir = outDir;
            String taskId = "cli-bt-" + UUID.randomUUID().toString().substring(0, 8);
            if (useStaging) {
                cliStagingDir = nasCfg.resolveLocalStagingDir().resolve(taskId);
                Files.createDirectories(cliStagingDir);
                effectiveOutDir = cliStagingDir.toFile();
            }

            System.out.println("Output Dir     : " + outDir.getAbsolutePath());
            if (useStaging) {
                System.out.println("NAS Staging    : " + targetClass.getDetail());
                System.out.println("Local Staging  : " + cliStagingDir.toAbsolutePath());
            }
            System.out.println("Upload Cap     : "
                    + (btConfig.getMaxUploadRateKBps() > 0 ? btConfig.getMaxUploadRateKBps() + " KB/s" : "Unlimited")
                    + "  |  Upload Slots : " + btConfig.getMaxUploadSlots()
                    + "  |  Disk Queue : " + btConfig.getMaxQueuedDiskBytesMB() + " MB (Sparse + OS Cache)");
            System.out.println();

            BtCliPrinter.BtCliProgressRenderer renderer = new BtCliPrinter.BtCliProgressRenderer(System.out);
            try {
                File saved = btEngine.download(
                        targetInput,
                        meta,
                        effectiveOutDir,
                        selectedFiles,
                        null,
                        service.getHttpHelper(),
                        renderer,
                        control
                );
                renderer.finishLineIfActive();
                System.out.println();
                if (!useStaging) {
                    System.out.println("BT Download complete!");
                    System.out.println("Saved to : " + saved.getAbsolutePath());
                    return 0;
                }

                NasStagingPipeline pipeline = new NasStagingPipeline(classifier, new NasSequentialTransfer(), nasCfg.getMaxConcurrentNasTransfers());
                ProgressBar nasProgress = new ProgressBar(System.out);
                ConflictPolicy conflictPolicy = options.isOverwrite()
                        ? ConflictPolicy.OVERWRITE : ConflictPolicy.AUTO_RENAME;
                NasSequentialTransfer.TransferResult nasResult = transferCliPayloadToNas(
                        pipeline, nasCfg, saved.toPath(), outDir.toPath(), saved.getName(),
                        taskId, cliStagingDir.resolve("transfer_manifest.json"),
                        conflictPolicy, control, nasProgress);
                NasStagingPipeline.deleteRecursivelyQuietly(cliStagingDir);
                System.out.println("BT Download & NAS write complete!");
                System.out.println("Saved to NAS : " + nasResult.getFinalPath().toAbsolutePath());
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
            removeShutdownHookQuietly(shutdownHook);
        }
    }
}
