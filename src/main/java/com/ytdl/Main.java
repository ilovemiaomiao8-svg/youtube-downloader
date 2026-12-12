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
import com.ytdl.cli.NasCliPrinter;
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
import com.ytdl.gui.DownloadTaskManager;
import com.ytdl.gui.GuiConfig;
import com.ytdl.gui.MainWindow;
import com.ytdl.gui.TaskStore;
import com.ytdl.mcp.McpServer;
import com.ytdl.nas.NasConfig;
import com.ytdl.nas.NasFileService;
import com.ytdl.nas.NasRemoteEntry;
import com.ytdl.nas.SynologyPathUtil;
import com.ytdl.nas.dsm.SynologyApiException;
import com.ytdl.nas.dsm.SynologyDownloadStationClient;
import com.ytdl.nas.dsm.SynologyDownloadTask;
import com.ytdl.nas.dsm.SynologyFileStationClient;
import com.ytdl.nas.security.NasTlsException;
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
import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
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

    public static int run(String[] args) {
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

        if (options.isMcpServer()) {
            GuiConfig cfg = GuiConfig.load(options);
            DownloadTaskManager mgr = new DownloadTaskManager(cfg, new TaskStore());
            try {
                new McpServer(cfg, mgr).runStdio(System.in, System.out);
                return 0;
            } catch (IOException e) {
                System.err.println("MCP server error: " + e.getMessage());
                return 1;
            } finally {
                mgr.shutdown();
            }
        }

        boolean noUrlProvided = (options.getUrl() == null || options.getUrl().trim().isEmpty())
                && (options.getSearchQuery() == null || options.getSearchQuery().trim().isEmpty())
                && !options.hasStandaloneNasCommand();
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

        // Standalone Synology NAS management / pull commands (--nas-test / --nas-list / --nas-pull / --nas-tasks ...)
        if (options.hasStandaloneNasCommand()) {
            return runCliNasCommand(options);
        }

        // Push URL / Magnet / local .torrent directly to Synology Download Station (--nas-push)
        if (options.isNasPush()) {
            return runCliNasPush(options);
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
                File saved = service.download(
                        info,
                        rawOutput,
                        options.getFormatSpec(),
                        options.getQuality(),
                        options.isOverwrite()
                );
                if (options.isNasUpload() && saved != null && saved.exists()) {
                    uploadCliPayloadToNas(options, saved, DownloadControl.NONE, new ProgressBar(System.out));
                }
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
                    if (options.isNasUpload()) {
                        uploadCliPayloadToNas(options, result.getOutputFile(), control, progressBar);
                    }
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

    static NasConfig resolveCliRemoteNasConfig(CliOptions options) {
        NasConfig nas;
        boolean hasExplicitHost = options != null && options.getNasHost() != null && !options.getNasHost().trim().isEmpty();
        if (hasExplicitHost) {
            nas = new NasConfig();
        } else {
            GuiConfig loaded = GuiConfig.load(options);
            nas = loaded != null && loaded.getNas() != null ? loaded.getNas() : new NasConfig();
        }

        if (options != null) {
            if (options.getNasHost() != null && !options.getNasHost().trim().isEmpty()) {
                String rawHost = options.getNasHost().trim();
                if (rawHost.startsWith("http://")) {
                    nas.setUseHttps(false);
                    rawHost = rawHost.substring(7);
                } else if (rawHost.startsWith("https://")) {
                    nas.setUseHttps(true);
                    rawHost = rawHost.substring(8);
                }
                if (options.isNasInsecureHttp()) {
                    nas.setUseHttps(false);
                }
                int colon = rawHost.lastIndexOf(':');
                if (colon > 0 && !rawHost.startsWith("[")) {
                    try {
                        int port = Integer.parseInt(rawHost.substring(colon + 1));
                        rawHost = rawHost.substring(0, colon);
                        if ("WEBDAV".equalsIgnoreCase(options.getNasProtocol())
                                || nas.getProtocol() == NasConfig.NasProtocol.WEBDAV) {
                            nas.setWebdavPort(port);
                        } else {
                            nas.setPort(port);
                        }
                    } catch (NumberFormatException ignored) {
                    }
                }
                nas.setHost(rawHost);
            } else if (options.isNasInsecureHttp()) {
                nas.setUseHttps(false);
            }

            if (options.getNasUser() != null && !options.getNasUser().trim().isEmpty()) {
                nas.setUsername(options.getNasUser().trim());
            }
            if (options.getNasProtocol() != null && !options.getNasProtocol().trim().isEmpty()) {
                nas.setProtocol(NasConfig.NasProtocol.valueOf(options.getNasProtocol()));
            }
            if (options.getNasRemoteDir() != null && !options.getNasRemoteDir().trim().isEmpty()) {
                nas.setDefaultRemoteDir(options.getNasRemoteDir().trim());
            }
            if (options.getNasTrustCert() != null && !options.getNasTrustCert().trim().isEmpty()) {
                nas.setTrustedCertSha256(options.getNasTrustCert().trim());
            }
            if (options.getNasStagingDir() != null && !options.getNasStagingDir().trim().isEmpty()) {
                nas.setLocalStagingDir(options.getNasStagingDir().trim());
            }
        }
        nas.normalize();
        return nas;
    }

    private static String readCliNasPassword(CliOptions options) throws IOException {
        if (options != null && options.isNasPasswordStdin()) {
            BufferedReader reader = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8));
            String line = reader.readLine();
            return line != null ? line.trim() : "";
        }
        return null; // Falls back to YTDL_NAS_PASSWORD env var or encrypted config secret
    }

    private static int runCliNasCommand(CliOptions options) {
        NasFileService nasService = new NasFileService();
        try {
            NasConfig nasCfg = resolveCliRemoteNasConfig(options);
            String pwdOverride = readCliNasPassword(options);

            if (options.isNasTest()) {
                NasFileService.ConnectionTestResult res = nasService.testConnection(
                        nasCfg, pwdOverride, options.getNasOtp());
                System.out.println("NAS Test       : OK");
                System.out.println("Protocol       : " + res.getProtocol());
                System.out.println("Summary        : " + res.getSummary());
                if (!res.getWarning().isEmpty()) {
                    System.out.println("[Warning] " + res.getWarning());
                }
                return 0;
            }

            if (options.isNasList()) {
                String dir = SynologyPathUtil.toFileStationPath(options.getNasListPath());
                List<NasRemoteEntry> entries = nasService.listDirectory(nasCfg, pwdOverride, dir);
                NasCliPrinter.printRemoteListing(System.out, dir, entries);
                return 0;
            }

            if (options.getNasPullPath() != null && !options.getNasPullPath().isEmpty()) {
                String remotePath = SynologyPathUtil.toFileStationPath(options.getNasPullPath());
                File outTarget = new File(options.getOutputPath());
                String outHint = options.isOutputPathExplicit()
                        ? options.getOutputPath()
                        : (options.getOutputPath().endsWith("/") || options.getOutputPath().endsWith("\\")
                        ? options.getOutputPath() : options.getOutputPath() + File.separator);
                TokenBucketRateLimiter limiter = options.getLimitRateBytesPerSec() > 0L
                        ? new TokenBucketRateLimiter(options.getLimitRateBytesPerSec()) : null;
                ConflictPolicy policy = options.isOverwrite()
                        ? ConflictPolicy.OVERWRITE : ConflictPolicy.RESUME_IF_MATCH;
                ProgressBar progressBar = new ProgressBar(System.out);
                System.out.println("Pulling from Synology NAS: " + remotePath);
                DirectFileService.DirectDownloadResult result = nasService.pullRemoteFile(
                        nasCfg, pwdOverride, remotePath, outTarget, outHint,
                        options.getThreads(), limiter, policy, progressBar, DownloadControl.NONE);
                progressBar.finishLineIfActive();
                System.out.println("NAS pull complete!");
                System.out.println("Saved to : " + result.getOutputFile().getAbsolutePath());
                return 0;
            }

            if (options.isNasTasks()) {
                List<SynologyDownloadTask> tasks = nasService.listRemoteTasks(nasCfg, pwdOverride);
                NasCliPrinter.printDownloadStationTasks(System.out, tasks);
                return 0;
            }

            if (options.getNasTaskPauseId() != null && !options.getNasTaskPauseId().isEmpty()) {
                nasService.pauseRemoteTask(nasCfg, pwdOverride, options.getNasTaskPauseId());
                System.out.println("Paused Download Station task: " + options.getNasTaskPauseId());
                return 0;
            }

            if (options.getNasTaskResumeId() != null && !options.getNasTaskResumeId().isEmpty()) {
                nasService.resumeRemoteTask(nasCfg, pwdOverride, options.getNasTaskResumeId());
                System.out.println("Resumed Download Station task: " + options.getNasTaskResumeId());
                return 0;
            }

            if (options.getNasTaskDeleteId() != null && !options.getNasTaskDeleteId().isEmpty()) {
                nasService.deleteRemoteTask(nasCfg, pwdOverride, options.getNasTaskDeleteId(), false);
                System.out.println("Deleted Download Station task: " + options.getNasTaskDeleteId());
                return 0;
            }

            return 0;
        } catch (Exception e) {
            return printCliNasError(e, options);
        }
    }

    private static int runCliNasPush(CliOptions options) {
        String target = options.getUrl();
        if (target == null || target.trim().isEmpty()) {
            System.err.println("Error: --nas-push requires a URL, Magnet URI, or local .torrent file path.");
            return 2;
        }
        if (SynologyDownloadStationClient.shouldPreferLocalDownloadThenUpload(target)) {
            System.err.println("Notice: Synology Download Station cannot parse/mux YouTube or Bilibili streams directly.");
            System.err.println("Please use local download + automatic NAS upload instead:");
            System.err.println("  ytdl \"" + target + "\" --nas-upload"
                    + (options.getNasRemoteDir() != null ? (" --nas-dir " + options.getNasRemoteDir()) : ""));
            return 2;
        }
        NasFileService nasService = new NasFileService();
        try {
            NasConfig nasCfg = resolveCliRemoteNasConfig(options);
            String pwdOverride = readCliNasPassword(options);
            String remoteDir = (options.getNasRemoteDir() != null && !options.getNasRemoteDir().isEmpty())
                    ? options.getNasRemoteDir() : nasCfg.getDefaultRemoteDir();
            String trimmedTarget = target.trim();
            String lowerTarget = trimmedTarget.toLowerCase(java.util.Locale.ROOT);
            boolean isRemoteUri = lowerTarget.startsWith("http://")
                    || lowerTarget.startsWith("https://")
                    || lowerTarget.startsWith("magnet:")
                    || lowerTarget.startsWith("ftp://")
                    || lowerTarget.startsWith("ftps://")
                    || lowerTarget.startsWith("ed2k://");
            Path maybeLocal = null;
            if (!isRemoteUri && lowerTarget.endsWith(".torrent")) {
                try {
                    Path candidate = Paths.get(trimmedTarget);
                    if (Files.isRegularFile(candidate)) {
                        maybeLocal = candidate;
                    }
                } catch (java.nio.file.InvalidPathException ignored) {
                }
            }
            if (maybeLocal != null) {
                nasService.pushTorrentToDownloadStation(nasCfg, pwdOverride, maybeLocal, remoteDir);
                System.out.println("Pushed .torrent to Synology Download Station -> " + remoteDir);
            } else {
                nasService.pushUrlToDownloadStation(nasCfg, pwdOverride, trimmedTarget, remoteDir);
                System.out.println("Pushed link to Synology Download Station -> " + remoteDir);
            }
            return 0;
        } catch (Exception e) {
            return printCliNasError(e, options);
        }
    }

    private static void uploadCliPayloadToNas(CliOptions options,
                                              File localPayload,
                                              DownloadControl control,
                                              ProgressBar progressBar) throws IOException {
        NasConfig nasCfg = resolveCliRemoteNasConfig(options);
        String pwdOverride = readCliNasPassword(options);
        String remoteDir = (options.getNasRemoteDir() != null && !options.getNasRemoteDir().isEmpty())
                ? options.getNasRemoteDir() : nasCfg.getDefaultRemoteDir();
        NasConfig.RemoteConflictPolicy policy = options.isOverwrite()
                ? NasConfig.RemoteConflictPolicy.OVERWRITE : nasCfg.getConflictPolicy();

        NasFileService nasService = new NasFileService();
        final String label = "NAS Upload";
        final boolean[] started = {false};
        System.out.println("Uploading to Synology NAS (" + nasCfg.getProtocol() + "): " + remoteDir);
        SynologyFileStationClient.UploadResult res = nasService.uploadPayload(
                nasCfg,
                pwdOverride,
                localPayload.toPath(),
                remoteDir,
                localPayload.getName(),
                policy,
                control,
                (uploaded, total, speed) -> {
                    if (!started[0]) {
                        started[0] = true;
                        progressBar.onStart(label, total);
                    }
                    progressBar.onProgress(label, uploaded, total);
                });
        if (started[0]) {
            progressBar.onComplete(label, res.getBytesUploaded());
        } else {
            progressBar.finishLineIfActive();
        }
        if (res.isSkipped()) {
            System.out.println("NAS Upload skipped (already exists): " + res.getRemotePath());
        } else {
            System.out.println("Uploaded to NAS : " + res.getRemotePath());
            if (options.isNasDeleteLocal()) {
                NasStagingPipeline.deleteRecursivelyQuietly(localPayload.toPath());
                System.out.println("Deleted local copy after verified NAS upload.");
            }
        }
    }

    private static int printCliNasError(Exception e, CliOptions options) {
        if (e instanceof NasTlsException) {
            NasTlsException tls = (NasTlsException) e;
            System.err.println("NAS TLS Certificate Error: " + tls.getMessage());
            System.err.println("  Server SHA-256 : " + tls.getSha256Fingerprint());
            if (!tls.isFingerprintChanged()) {
                System.err.println("  To trust & pin : re-run with --nas-trust-cert " + tls.getSha256Fingerprint());
            }
            return 1;
        }
        if (e instanceof SynologyApiException) {
            SynologyApiException api = (SynologyApiException) e;
            System.err.println("Synology API Error (" + api.getErrorCode() + "): " + api.getUserMessage());
            if (api.isOtpRequired()) {
                System.err.println("  Hint: re-run with --nas-otp <6-digit-code> to complete 2FA login.");
            }
            return 1;
        }
        System.err.println("NAS Error: " + e.getMessage());
        if (options != null && options.isVerbose()) {
            e.printStackTrace(System.err);
        }
        return 1;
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
                    if (options.isNasUpload()) {
                        uploadCliPayloadToNas(options, saved, control, new ProgressBar(System.out));
                    }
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
