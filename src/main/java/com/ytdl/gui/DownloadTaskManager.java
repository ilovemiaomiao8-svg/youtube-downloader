package com.ytdl.gui;

import com.ytdl.DownloadService;
import com.ytdl.bilibili.BilibiliUrlParser;
import com.ytdl.bt.BtEngine;
import com.ytdl.bt.BtInputParser;
import com.ytdl.bt.BtProgress;
import com.ytdl.bt.TorrentMetadata;
import com.ytdl.download.ChecksumMismatchException;
import com.ytdl.download.ConflictPolicy;
import com.ytdl.download.DirectDownloadRequest;
import com.ytdl.download.DirectFileService;
import com.ytdl.download.DownloadAuthExpiredException;
import com.ytdl.download.DownloadCancelledException;
import com.ytdl.download.DownloadControl;
import com.ytdl.download.DownloadPausedException;
import com.ytdl.download.DownloadScheduler;
import com.ytdl.download.HlsDownloader;
import com.ytdl.download.InsufficientDiskSpaceException;
import com.ytdl.download.ProgressListener;
import com.ytdl.download.TokenBucketRateLimiter;
import com.ytdl.media.PlaylistExtractor;
import com.ytdl.media.PlaylistInfo;
import com.ytdl.nas.NasConfig;
import com.ytdl.nas.NasFileService;
import com.ytdl.nas.NasRoutingRule;
import com.ytdl.nas.SynologyPathUtil;
import com.ytdl.nas.dsm.SynologyFileStationClient;
import com.ytdl.nas.staging.NasSequentialTransfer;
import com.ytdl.nas.staging.NasStagingPipeline;
import com.ytdl.nas.staging.StorageTargetClassifier;
import com.ytdl.net.DirectFileMetadata;
import com.ytdl.net.HttpHelper;
import com.ytdl.net.HttpStatusException;
import com.ytdl.net.InputClassifier;
import com.ytdl.tools.ExternalToolsManager;
import com.ytdl.tools.YtDlpFallbackRunner;
import com.ytdl.util.FileCategoryRouter;
import com.ytdl.util.FilenameSanitizer;
import com.ytdl.util.FormatUtils;
import com.ytdl.youtube.FormatSelector;
import com.ytdl.youtube.VideoInfo;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.OutputStream;
import java.io.PrintStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

/**
 * Coordinates concurrent video download tasks, real-time smoothed speed/ETA metrics,
 * pause/resume lifecycle, automatic stream URL refresh, and persistent task storage.
 */
public final class DownloadTaskManager {

    private static final long CACHED_INFO_MAX_AGE_MS = 25L * 60L * 1000L; // 25 minutes
    private static final int MAX_DIRECT_TASKS_PER_HOST = 8;
    public static final long SNAIL_MODE_RATE_BYTES_PER_SEC = 512L * 1024L; // 512 KB/s

    public interface TaskListener {
        void onTaskListChanged();

        void onTaskUpdated(DownloadTask task);

        void onLog(String message);
    }

    private final GuiConfig config;
    private final TaskStore taskStore;
    private final BtEngine btEngine;
    private final TokenBucketRateLimiter globalDirectRateLimiter;
    private final NasStagingPipeline nasStagingPipeline;
    private final NasFileService nasFileService;
    private final DownloadScheduler downloadScheduler;
    private final ConcurrentHashMap<String, Semaphore> hostSemaphores = new ConcurrentHashMap<String, Semaphore>();
    private final CopyOnWriteArrayList<DownloadTask> tasks = new CopyOnWriteArrayList<DownloadTask>();
    private final Map<String, Future<?>> runningFutures = new ConcurrentHashMap<String, Future<?>>();
    private final CopyOnWriteArrayList<TaskListener> listeners = new CopyOnWriteArrayList<TaskListener>();

    private volatile ExecutorService workerPool;
    private volatile int currentPoolSize;
    private volatile boolean snailModeEnabled;

    public DownloadTaskManager(GuiConfig config, TaskStore taskStore) {
        this(config, taskStore,
                new NasStagingPipeline(
                        new StorageTargetClassifier(),
                        new NasSequentialTransfer(),
                        config.getNas().getMaxConcurrentNasTransfers()),
                new NasFileService());
    }

    DownloadTaskManager(GuiConfig config, TaskStore taskStore, NasStagingPipeline nasStagingPipeline) {
        this(config, taskStore, nasStagingPipeline, new NasFileService());
    }

    public DownloadTaskManager(GuiConfig config,
                               TaskStore taskStore,
                               NasStagingPipeline nasStagingPipeline,
                               NasFileService nasFileService) {
        this.config = config;
        this.taskStore = taskStore != null ? taskStore : new TaskStore();
        this.btEngine = new BtEngine(config.getBt());
        this.globalDirectRateLimiter = new TokenBucketRateLimiter(config.getDirectMaxDownBytesPerSec());
        this.nasStagingPipeline = nasStagingPipeline != null ? nasStagingPipeline : new NasStagingPipeline();
        this.nasFileService = nasFileService != null ? nasFileService : new NasFileService();
        this.downloadScheduler = new DownloadScheduler(new DownloadScheduler.Hooks() {
            @Override
            public void setSnailMode(boolean enabled) {
                setSnailModeEnabled(enabled);
            }

            @Override
            public void pauseAll() {
                DownloadTaskManager.this.pauseAll();
            }

            @Override
            public void resumeAll() {
                DownloadTaskManager.this.resumeAll();
            }

            @Override
            public void onScheduleTransition(DownloadScheduler.ScheduleMode mode) {
                if (mode == DownloadScheduler.ScheduleMode.QUIET_SNAIL) {
                    fireLog("定时调度触发：进入静音时段，已自动切换低速模式");
                } else if (mode == DownloadScheduler.ScheduleMode.QUIET_PAUSE) {
                    fireLog("定时调度触发：进入静音时段，已自动暂停全部任务");
                } else if (mode == DownloadScheduler.ScheduleMode.OFF_PEAK) {
                    fireLog("定时调度触发：进入全速时段，已恢复下载设置");
                }
            }
        });
        this.currentPoolSize = config.getMaxConcurrentTasks();
        this.workerPool = createPool(currentPoolSize);
        List<DownloadTask> restored = this.taskStore.loadTasks();
        this.tasks.addAll(restored);
        scheduleOrphanStagingCleanup();
        this.downloadScheduler.start(config.getSchedule());
    }

    private void scheduleOrphanStagingCleanup() {
        Set<String> activeIds = new HashSet<String>();
        for (DownloadTask t : tasks) {
            if (t.getId() != null) {
                activeIds.add(t.getId().replaceAll("[^a-zA-Z0-9_-]", "_"));
            }
        }
        Path stagingRoot = config.getNas().resolveLocalStagingDir();
        Thread gc = new Thread(() -> {
            int cleaned = NasStagingPipeline.cleanupOrphanStagingDirs(
                    stagingRoot, activeIds, NasStagingPipeline.DEFAULT_ORPHAN_MAX_AGE_MS);
            if (cleaned > 0) {
                fireLog("已清理 " + cleaned + " 个过期孤儿暂存目录");
            }
        }, "ytdl-staging-gc");
        gc.setDaemon(true);
        gc.start();
    }

    public NasStagingPipeline getNasStagingPipeline() {
        return nasStagingPipeline;
    }

    public NasFileService getNasFileService() {
        return nasFileService;
    }

    public DownloadScheduler getDownloadScheduler() {
        return downloadScheduler;
    }

    /**
     * Enqueues a {@code NAS_PULL} task that downloads a remote file from the configured Synology
     * NAS into {@code localOutputDir} using the multi-threaded resumable {@link DirectFileService}.
     */
    public DownloadTask enqueueNasPull(String remoteFilePath, String localOutputDir) {
        String normRemote = SynologyPathUtil.toFileStationPath(remoteFilePath);
        String fileName = SynologyPathUtil.fileName(normRemote);
        if (fileName.isEmpty()) {
            fileName = "nas_file";
        }
        String outDir = (localOutputDir != null && !localOutputDir.trim().isEmpty())
                ? localOutputDir.trim() : config.getOutputDir();
        String hostLabel = (config.getNas().getHost() != null && !config.getNas().getHost().isEmpty())
                ? config.getNas().getHost() : "Synology NAS";
        File target = new File(outDir, fileName);

        DownloadTask task = new DownloadTask(
                "nas://" + hostLabel + normRemote,
                fileName,
                hostLabel,
                "NAS拉取",
                "nas-pull",
                null,
                "NAS · " + config.getNas().getProtocol().name(),
                outDir,
                target.getAbsolutePath());
        task.setSourceType(DownloadTask.SourceType.NAS_PULL);
        task.setNasRemotePath(normRemote);
        task.setPreferredFilename(fileName);

        tasks.add(0, task);
        persistTasks();
        fireTaskListChanged();
        fireLog("已加入 NAS 拉取队列: " + normRemote + " -> " + outDir);
        submitTask(task);
        return task;
    }

    /**
     * Enqueues a standalone {@code NAS_UPLOAD} task to upload an existing local file or folder to
     * the configured Synology NAS.
     */
    public DownloadTask enqueueNasUpload(File localPayload, String remoteDir, boolean deleteLocalAfterUpload) {
        String targetRemote = (remoteDir != null && !remoteDir.trim().isEmpty())
                ? SynologyPathUtil.toFileStationPath(remoteDir)
                : SynologyPathUtil.toFileStationPath(config.getNas().getDefaultRemoteDir());
        String name = localPayload != null ? localPayload.getName() : "upload";
        long size = (localPayload != null && localPayload.isFile()) ? localPayload.length() : 0L;
        String hostLabel = (config.getNas().getHost() != null && !config.getNas().getHost().isEmpty())
                ? config.getNas().getHost() : "Synology NAS";

        DownloadTask task = new DownloadTask(
                localPayload != null ? localPayload.toURI().toString() : "",
                name,
                hostLabel,
                "NAS上传",
                "nas-upload",
                null,
                "上传至 " + targetRemote,
                localPayload != null && localPayload.getParent() != null ? localPayload.getParent() : config.getOutputDir(),
                localPayload != null ? localPayload.getAbsolutePath() : "");
        task.setSourceType(DownloadTask.SourceType.NAS_UPLOAD);
        task.setNasRemotePath(targetRemote);
        task.setDeleteLocalAfterNasUpload(deleteLocalAfterUpload);
        task.setTotalBytes(size);
        task.setNasTotalBytes(size);

        tasks.add(0, task);
        persistTasks();
        fireTaskListChanged();
        fireLog("已加入 NAS 上传队列: " + name + " -> " + targetRemote);
        submitTask(task);
        return task;
    }

    private static ExecutorService createPool(int maxConcurrent) {
        int n = Math.max(1, Math.min(maxConcurrent, 4));
        return Executors.newFixedThreadPool(n, r -> {
            Thread t = new Thread(r, "ytdl-task-worker");
            t.setDaemon(true);
            return t;
        });
    }

    public void addListener(TaskListener listener) {
        if (listener != null) {
            listeners.add(listener);
        }
    }

    public List<DownloadTask> getTasks() {
        return new ArrayList<DownloadTask>(tasks);
    }

    public GuiConfig getConfig() {
        return config;
    }

    public synchronized void applyConfigChanges() {
        config.save();
        btEngine.applyConfig(config.getBt());
        globalDirectRateLimiter.setRateBytesPerSec(computeEffectiveDirectRateLimit());
        nasStagingPipeline.updateMaxConcurrentTransfers(config.getNas().getMaxConcurrentNasTransfers());
        downloadScheduler.updateConfig(config.getSchedule());
        int desired = config.getMaxConcurrentTasks();
        if (desired != currentPoolSize) {
            ExecutorService oldPool = workerPool;
            currentPoolSize = desired;
            workerPool = createPool(desired);
            oldPool.shutdown();
        }
    }

    public synchronized void setGlobalDirectRateLimitBytesPerSec(long bytesPerSec) {
        long clamped = Math.max(0L, bytesPerSec);
        config.setDirectMaxDownBytesPerSec(clamped);
        globalDirectRateLimiter.setRateBytesPerSec(computeEffectiveDirectRateLimit());
    }

    public boolean isSnailModeEnabled() {
        return snailModeEnabled;
    }

    /**
     * Toggles runtime "Snail Mode" (capping global direct HTTP speed to 512 KB/s without
     * overwriting the user's saved speed limit in {@link GuiConfig}).
     */
    public synchronized void setSnailModeEnabled(boolean enabled) {
        this.snailModeEnabled = enabled;
        long effective = computeEffectiveDirectRateLimit();
        globalDirectRateLimiter.setRateBytesPerSec(effective);
        if (enabled) {
            fireLog("已开启蜗牛模式：直链全局限速 " + FormatUtils.formatSpeed(effective));
        } else {
            fireLog("已关闭蜗牛模式：" + (effective > 0L
                    ? ("恢复直链全局限速 " + FormatUtils.formatSpeed(effective))
                    : "直链不限速"));
        }
    }

    public long getEffectiveDirectRateLimitBytesPerSec() {
        return globalDirectRateLimiter.getRateBytesPerSec();
    }

    private long computeEffectiveDirectRateLimit() {
        long configured = Math.max(0L, config.getDirectMaxDownBytesPerSec());
        if (!snailModeEnabled) {
            return configured;
        }
        return configured > 0L ? Math.min(configured, SNAIL_MODE_RATE_BYTES_PER_SEC) : SNAIL_MODE_RATE_BYTES_PER_SEC;
    }

    /**
     * Enqueues a classified batch of tasks (Direct HTTP, BitTorrent, YouTube, Bilibili),
     * skipping {@link InputClassifier.InputType#UNKNOWN} and nested {@code BATCH_LIST} entries.
     *
     * @return number of tasks actually enqueued
     */
    public int enqueueBatch(List<InputClassifier.Result> items, String quality, String outputDir) {
        if (items == null || items.isEmpty()) {
            return 0;
        }
        int enqueued = 0;
        for (InputClassifier.Result item : items) {
            if (item == null) {
                continue;
            }
            InputClassifier.InputType type = item.getType();
            String normalized = item.getNormalizedInput();
            if (type == InputClassifier.InputType.HLS_STREAM) {
                enqueueHls(normalized, null, null, outputDir);
                enqueued++;
            } else if (type == InputClassifier.InputType.DIRECT_HTTP) {
                if (config.isAutoYtDlpFallback()
                        && InputClassifier.isExternalMediaSiteUrl(normalized)
                        && ExternalToolsManager.resolveYtDlpExecutable() != null) {
                    enqueueExternalMedia(normalized, quality, outputDir);
                } else {
                    enqueueDirect(normalized, null, null, null, null, outputDir);
                }
                enqueued++;
            } else if (type == InputClassifier.InputType.BITTORRENT) {
                enqueueBt(normalized, null, null, outputDir);
                enqueued++;
            } else if (type == InputClassifier.InputType.YOUTUBE || type == InputClassifier.InputType.BILIBILI) {
                enqueue(normalized, null, quality, null, outputDir);
                enqueued++;
            }
        }
        return enqueued;
    }

    public TorrentMetadata fetchBtMetadata(String rawInput) throws IOException {
        DownloadService svc = createService();
        return btEngine.fetchMetadata(rawInput, svc.getHttpHelper(), 45);
    }

    public DirectFileMetadata probeDirect(String url, Map<String, String> headers) throws IOException {
        DirectFileService directService = createDirectService();
        return directService.probe(url, headers, resolveCookiePath());
    }

    /**
     * Checks whether {@code url} represents a multi-item YouTube playlist or Bilibili multi-P /
     * collection / bangumi season. Returns {@code null} for single videos.
     */
    public PlaylistInfo fetchPlaylistIfMulti(String url, InputClassifier.InputType type) {
        try {
            DownloadService svc = createService();
            String biliCookie = com.ytdl.bilibili.BilibiliSessionStore.loadSavedCookieHeader();
            String ytCookie = (config.getCookiesPath() != null && !config.getCookiesPath().trim().isEmpty())
                    ? com.ytdl.net.CookieLoader.loadYouTubeCookieHeader(new File(config.getCookiesPath().trim()))
                    : null;
            PlaylistExtractor extractor = new PlaylistExtractor(svc.getHttpHelper(), biliCookie, ytCookie);
            if (type == InputClassifier.InputType.BILIBILI) {
                PlaylistInfo info = extractor.fetchBilibiliPlaylist(url);
                return (info != null && info.isMultiItem()) ? info : null;
            }
            if (type == InputClassifier.InputType.YOUTUBE
                    && PlaylistExtractor.extractYouTubePlaylistId(url) != null) {
                PlaylistInfo info = extractor.fetchYouTubePlaylist(url);
                return (info != null && info.isMultiItem()) ? info : null;
            }
        } catch (Exception ignored) {
        }
        return null;
    }

    /**
     * Enqueues a native multi-threaded HLS ({@code .m3u8}) stream download task.
     */
    public DownloadTask enqueueHls(String m3u8Url,
                                   String customFilename,
                                   Map<String, String> customHeaders,
                                   String outputDir) {
        String normalizedUrl = InputClassifier.cleanInput(m3u8Url);
        String dir = (outputDir != null && !outputDir.trim().isEmpty()) ? outputDir.trim() : config.getOutputDir();
        String baseName = (customFilename != null && !customFilename.trim().isEmpty())
                ? customFilename.trim()
                : extractFallbackDisplayName(normalizedUrl).replaceAll("(?i)\\.m3u8$", "");
        if (baseName.isEmpty()) {
            baseName = "hls_stream_" + (System.currentTimeMillis() % 100000);
        }
        String fileName = baseName.toLowerCase(Locale.ROOT).endsWith(".ts")
                || baseName.toLowerCase(Locale.ROOT).endsWith(".mp4")
                ? baseName : (baseName + ".ts");

        DownloadTask task = new DownloadTask(
                normalizedUrl,
                fileName,
                extractHost(normalizedUrl) != null ? extractHost(normalizedUrl) : "HLS",
                "HLS",
                "hls",
                null,
                "HLS · M3U8",
                dir,
                new File(dir, FilenameSanitizer.sanitize(fileName, "hls_stream.ts")).getAbsolutePath()
        );
        task.setSourceType(DownloadTask.SourceType.HLS);
        task.setPreferredFilename(fileName);
        task.setCustomHeaders(customHeaders);

        tasks.add(0, task);
        persistTasks();
        fireTaskListChanged();
        fireLog("已加入 HLS 流媒体下载队列: " + fileName);
        submitTask(task);
        return task;
    }

    /**
     * Enqueues a media task powered by optional managed/PATH {@code yt-dlp} (for 1000+ external sites).
     */
    public DownloadTask enqueueExternalMedia(String url, String quality, String outputDir) {
        String normalizedUrl = InputClassifier.cleanInput(url);
        String dir = (outputDir != null && !outputDir.trim().isEmpty()) ? outputDir.trim() : config.getOutputDir();
        String q = (quality != null && !quality.trim().isEmpty()) ? quality.trim() : "best";
        String host = extractHost(normalizedUrl);
        String title = (host != null ? host + " · " : "") + extractFallbackDisplayName(normalizedUrl);

        DownloadTask task = new DownloadTask(
                normalizedUrl,
                title,
                host != null ? host : "yt-dlp",
                "yt-dlp",
                q,
                null,
                "yt-dlp · " + q,
                dir,
                null
        );
        task.setSourceType(DownloadTask.SourceType.EXTERNAL_YTDLP);

        tasks.add(0, task);
        persistTasks();
        fireTaskListChanged();
        fireLog("已加入扩展引擎 (yt-dlp) 任务: " + normalizedUrl);
        submitTask(task);
        return task;
    }

    private DirectFileService createDirectService() {
        HttpHelper http = new HttpHelper(config.resolveProxyConfig())
                .withCookieFile(resolveCookiePath())
                .withBlockPrivateNet(config.isBlockPrivateNet());
        return new DirectFileService(http, config.getThreads(), -1L, globalDirectRateLimiter);
    }

    private Path resolveCookiePath() {
        String raw = config.getCookiesPath();
        return (raw != null && !raw.trim().isEmpty()) ? Paths.get(raw.trim()) : null;
    }

    public DownloadService createService() throws IOException {
        PrintStream logStream = new PrintStream(new LineCallbackOutputStream(this::fireLog), true, StandardCharsets.UTF_8);
        return new DownloadService(
                config.resolveProxyConfig(),
                config.getCookiesPath(),
                config.getFfmpegPath(),
                config.getThreads(),
                false,
                logStream
        );
    }

    /**
     * Adds a new task to the queue and starts it immediately (up to maxConcurrentTasks).
     * Automatically routes BitTorrent and generic HTTP/HTTPS direct URLs via {@link InputClassifier}.
     */
    public DownloadTask enqueue(String url,
                                VideoInfo parsedInfo,
                                String quality,
                                String formatSpec,
                                String outputDir) {
        InputClassifier.Result classified = InputClassifier.classify(url);
        if (classified.getType() == InputClassifier.InputType.BITTORRENT) {
            return enqueueBt(classified.getNormalizedInput(), null, null, outputDir);
        }
        if (classified.getType() == InputClassifier.InputType.DIRECT_HTTP) {
            return enqueueDirect(classified.getNormalizedInput(), null, null, null, null, outputDir);
        }
        String normalizedUrl = (classified.getNormalizedInput() != null && !classified.getNormalizedInput().isEmpty())
                ? classified.getNormalizedInput()
                : url;
        String platform = (classified.getType() == InputClassifier.InputType.BILIBILI
                || BilibiliUrlParser.isBilibiliInput(normalizedUrl))
                ? "Bilibili"
                : "YouTube";
        String title = parsedInfo != null ? parsedInfo.getTitle() : normalizedUrl;
        String author = parsedInfo != null ? parsedInfo.getAuthor() : "";
        String dir = (outputDir != null && !outputDir.trim().isEmpty()) ? outputDir.trim() : config.getOutputDir();
        String formatSummary = (formatSpec != null && !formatSpec.trim().isEmpty())
                ? ("itag " + formatSpec.trim())
                : (quality != null ? quality : "best");

        DownloadTask task = new DownloadTask(normalizedUrl, title, author, platform, quality, formatSpec, formatSummary, dir, null);
        if (parsedInfo != null) {
            task.setCachedInfo(parsedInfo);
        }

        tasks.add(0, task);
        persistTasks();
        fireTaskListChanged();
        submitTask(task);
        return task;
    }

    /**
     * Adds a generic HTTP/HTTPS direct file download task to the queue.
     */
    public DownloadTask enqueueDirect(String url,
                                      DirectFileMetadata parsedMeta,
                                      String customFilename,
                                      Map<String, String> customHeaders,
                                      String expectedChecksum,
                                      String outputDir) {
        String normalizedUrl = InputClassifier.cleanInput(url);
        String dir = (outputDir != null && !outputDir.trim().isEmpty()) ? outputDir.trim() : config.getOutputDir();
        String title;
        if (customFilename != null && !customFilename.trim().isEmpty()) {
            title = customFilename.trim();
        } else if (parsedMeta != null && parsedMeta.getSuggestedFilename() != null && !parsedMeta.getSuggestedFilename().isEmpty()) {
            title = parsedMeta.getSuggestedFilename();
        } else {
            title = extractFallbackDisplayName(normalizedUrl);
        }

        String host = extractHost(parsedMeta != null ? parsedMeta.getFinalUrl() : normalizedUrl);
        String summary = buildDirectSummary(parsedMeta);

        DownloadTask task = new DownloadTask(
                normalizedUrl,
                title,
                host != null ? host : "HTTP",
                "HTTP",
                "direct",
                null,
                summary,
                dir,
                null
        );
        task.setSourceType(DownloadTask.SourceType.DIRECT);
        task.setPreferredFilename(customFilename);
        task.setCustomHeaders(customHeaders);
        task.setExpectedChecksum(expectedChecksum);
        if (parsedMeta != null) {
            applyDirectMetadataToTask(task, parsedMeta);
        }

        tasks.add(0, task);
        persistTasks();
        fireTaskListChanged();
        fireLog("已加入直链文件任务: " + title);
        submitTask(task);
        return task;
    }

    /**
     * Verifies and updates an expired/broken direct file URL against existing {@code .part} /
     * {@code .part.meta} checkpoint files, then resumes the task automatically.
     */
    public DirectFileMetadata refreshDirectUrl(DownloadTask task, String newUrl) throws IOException {
        if (task == null || !task.isDirectTask()) {
            throw new IllegalArgumentException("仅支持为普通文件直链任务更新下载链接");
        }
        String cleaned = InputClassifier.cleanInput(newUrl);
        InputClassifier.Result classified = InputClassifier.classify(cleaned, true);
        if (classified.getType() != InputClassifier.InputType.DIRECT_HTTP) {
            throw new IllegalArgumentException("请输入有效的 HTTP/HTTPS 下载链接");
        }
        String normalizedNewUrl = classified.getNormalizedInput();

        DirectFileService directService = createDirectService();
        Path cookiePath = resolveCookiePath();
        DirectFileMetadata meta;
        String candidatePath = (task.isNasStaged()
                && task.getStagingPayloadPath() != null && !task.getStagingPayloadPath().trim().isEmpty())
                ? task.getStagingPayloadPath()
                : task.getTargetFilePath();
        File targetFile = (candidatePath != null && !candidatePath.trim().isEmpty())
                ? new File(candidatePath)
                : null;
        File partFile = targetFile != null ? new File(targetFile.getAbsolutePath() + ".part") : null;
        if (partFile != null && partFile.isFile()) {
            meta = directService.verifyAndRefreshExpiredUrl(targetFile, normalizedNewUrl, task.getCustomHeaders(), cookiePath);
        } else {
            meta = directService.probe(normalizedNewUrl, task.getCustomHeaders(), cookiePath);
        }

        task.setUrl(normalizedNewUrl);
        applyDirectMetadataToTask(task, meta);
        task.setAuthExpired(false);
        task.setErrorMessage(null);
        persistTasks();
        fireTaskUpdated(task);
        fireLog("已验证并更新直链地址，准备续传: " + task.getTitle());
        resumeTask(task);
        return meta;
    }

    /**
     * Adds a new BitTorrent task (magnet / .torrent / remote .torrent / InfoHash) to the queue.
     */
    public DownloadTask enqueueBt(String rawInput,
                                  TorrentMetadata parsedMeta,
                                  String selectedFilesSpec,
                                  String outputDir) {
        BtInputParser.ParsedBtInput parsed = BtInputParser.parse(rawInput);
        String dir = (outputDir != null && !outputDir.trim().isEmpty()) ? outputDir.trim() : config.getOutputDir();
        String title;
        if (parsedMeta != null && parsedMeta.getName() != null && !parsedMeta.getName().isEmpty()) {
            title = parsedMeta.getName();
        } else if (parsed.getDisplayName() != null && !parsed.getDisplayName().isEmpty()) {
            title = parsed.getDisplayName();
        } else {
            title = rawInput;
        }

        String summary;
        if (selectedFilesSpec != null && !selectedFilesSpec.trim().isEmpty()) {
            int selCount = selectedFilesSpec.split(",").length;
            summary = "BT · 已选 " + selCount + " 个文件";
        } else if (parsedMeta != null) {
            summary = "BT · " + parsedMeta.getNonPadFileCount() + " 个文件";
        } else {
            summary = "BT · 全部文件";
        }

        DownloadTask task = new DownloadTask(
                parsed.getNormalizedInput(),
                title,
                "BitTorrent",
                "BT",
                "bt",
                null,
                summary,
                dir,
                null
        );
        task.setBtSelectedFiles(selectedFilesSpec);
        if (parsedMeta != null) {
            task.setCachedTorrentMetadata(parsedMeta);
            task.setBtInfoHash(parsedMeta.getInfoHashHex());
            if (parsedMeta.getTotalSize() > 0 && (selectedFilesSpec == null || selectedFilesSpec.trim().isEmpty())) {
                task.setTotalBytes(parsedMeta.getTotalSize());
            }
        } else if (parsed.getInfoHash() != null) {
            task.setBtInfoHash(parsed.getInfoHash());
        }

        tasks.add(0, task);
        persistTasks();
        fireTaskListChanged();
        fireLog("已加入 BT 任务: " + title);
        submitTask(task);
        return task;
    }

    public void pauseTask(DownloadTask task) {
        if (task == null || !task.canPause()) {
            return;
        }
        task.getControl().pause();
        task.setSpeedBytesPerSec(0);
        task.setUploadSpeedBytesPerSec(0);
        task.setEtaSeconds(-1);
        if (task.getStatus() == DownloadTask.Status.QUEUED) {
            Future<?> f = runningFutures.remove(task.getId());
            if (f != null) {
                f.cancel(false);
            }
            task.setStatus(DownloadTask.Status.PAUSED);
            task.setStageLabel("已暂停（支持断点续传）");
            persistTasks();
            fireTaskUpdated(task);
        } else if (task.getStatus() == DownloadTask.Status.SEEDING) {
            task.setStageLabel("正在停止做种并刷写磁盘缓存...");
            fireTaskUpdated(task);
        } else {
            task.setStageLabel("正在暂停并保存断点...");
            fireTaskUpdated(task);
        }
        fireLog((task.getStatus() == DownloadTask.Status.SEEDING ? "停止做种: " : "暂停任务: ") + task.getTitle());
    }

    public void resumeTask(DownloadTask task) {
        if (task == null || !task.canResume()) {
            return;
        }
        task.resetControl();
        task.setErrorMessage(null);
        task.setStatus(DownloadTask.Status.QUEUED);
        task.setStageLabel(task.getDownloadedBytes() > 0 ? "准备断点续传..." : "等待调度");
        if (task.getDownloadedBytes() > 0) {
            task.setResumed(true);
        }
        persistTasks();
        fireTaskUpdated(task);
        fireLog("继续任务: " + task.getTitle());
        submitTask(task);
    }

    public void pauseAll() {
        for (DownloadTask task : tasks) {
            if (task.canPause()) {
                pauseTask(task);
            }
        }
    }

    public void resumeAll() {
        for (DownloadTask task : tasks) {
            if (task.getStatus() == DownloadTask.Status.PAUSED
                    || task.getStatus() == DownloadTask.Status.STAGED_PENDING_NAS) {
                resumeTask(task);
            }
        }
    }

    public void removeTask(DownloadTask task, boolean deletePartialFiles) {
        if (task == null) {
            return;
        }
        task.getControl().cancel();
        Future<?> future = runningFutures.remove(task.getId());
        if (future != null) {
            future.cancel(true);
        }
        tasks.remove(task);
        if (task.getStagingDir() != null && !task.getStagingDir().trim().isEmpty()) {
            NasStagingPipeline.deleteRecursivelyQuietly(Paths.get(task.getStagingDir()));
        }
        if (task.isNasStaged() && task.getOutputDir() != null && !task.getOutputDir().trim().isEmpty()) {
            NasStagingPipeline.cleanupNasTempArtifacts(Paths.get(task.getOutputDir()), task.getId());
        }
        if (task.isBtTask()) {
            BtEngine.cleanupStateDir(BtEngine.getTaskStateDir(task.getId()));
            if (deletePartialFiles && task.getTargetFilePath() != null && !task.getTargetFilePath().trim().isEmpty()) {
                BtEngine.deleteDownloadedTarget(new File(task.getTargetFilePath()));
            }
        } else if (task.isDirectTask()) {
            if (deletePartialFiles && task.getStatus() != DownloadTask.Status.COMPLETED
                    && task.getTargetFilePath() != null && !task.getTargetFilePath().trim().isEmpty()) {
                DirectFileService.cleanupResumeFiles(new File(task.getTargetFilePath()));
            }
        } else if (deletePartialFiles && task.getStatus() != DownloadTask.Status.COMPLETED && task.getTargetFilePath() != null) {
            DownloadService.cleanupResumableArtifacts(new File(task.getTargetFilePath()));
        }
        persistTasks();
        fireTaskListChanged();
        fireLog("已移除任务: " + task.getTitle());
    }

    public void clearCompleted() {
        boolean removed = false;
        for (DownloadTask task : new ArrayList<DownloadTask>(tasks)) {
            if (task.getStatus() == DownloadTask.Status.COMPLETED) {
                tasks.remove(task);
                removed = true;
            }
        }
        if (removed) {
            persistTasks();
            fireTaskListChanged();
        }
    }

    public double getTotalActiveSpeed() {
        double sum = 0.0;
        for (DownloadTask task : tasks) {
            DownloadTask.Status st = task.getStatus();
            if (st == DownloadTask.Status.DOWNLOADING
                    || st == DownloadTask.Status.TRANSFERRING_TO_NAS
                    || st == DownloadTask.Status.UPLOADING_TO_NAS) {
                sum += task.getSpeedBytesPerSec();
            }
        }
        return sum;
    }

    public int getActiveCount() {
        int count = 0;
        for (DownloadTask task : tasks) {
            if (task.isActive()) {
                count++;
            }
        }
        return count;
    }

    public void shutdown() {
        downloadScheduler.stop();
        for (DownloadTask task : tasks) {
            if (task.isActive()) {
                task.getControl().pause();
            }
        }
        workerPool.shutdown();
        try {
            workerPool.awaitTermination(1500L, TimeUnit.MILLISECONDS);
        } catch (InterruptedException ignored) {
            Thread.currentThread().interrupt();
        }
        persistTasks();
        workerPool.shutdownNow();
        btEngine.shutdown();
    }

    private void submitTask(final DownloadTask task) {
        Future<?> future = workerPool.submit(() -> executeTask(task));
        runningFutures.put(task.getId(), future);
    }

    private void executeTask(final DownloadTask task) {
        if (task.isNasPullTask()) {
            executeNasPullTask(task);
            return;
        }
        if (task.isNasUploadTask()) {
            executeNasUploadTask(task);
            return;
        }
        if (task.isBtTask()) {
            executeBtTask(task);
            return;
        }
        if (task.isHlsTask()) {
            executeHlsTask(task);
            return;
        }
        if (task.isExternalYtDlpTask()) {
            executeExternalYtDlpTask(task);
            return;
        }
        if (task.isDirectTask()) {
            executeDirectTask(task);
            return;
        }
        final DownloadControl control = task.getControl();
        try {
            if (control.isCancelled()) {
                return;
            }
            if (control.isPaused()) {
                markPaused(task);
                return;
            }

            // Stage 2 fast-path: local download/mux already finished in a previous run -> skip re-download!
            if (canResumeDirectlyToNasTransfer(task)) {
                Path stagingDir = resolveExistingStagingDir(task);
                Path payloadPath = Paths.get(task.getStagingPayloadPath());
                ConflictPolicy policy = config.isOverwrite() ? ConflictPolicy.OVERWRITE : ConflictPolicy.AUTO_RENAME;
                NasSequentialTransfer.TransferResult nasResult = deliverStagedPayloadToNas(
                        task, stagingDir, payloadPath, payloadPath.getFileName().toString(), policy, control);
                completeStagedTaskAndCleanup(task, stagingDir, nasResult.getFinalPath().toFile(), nasResult.getBytesTransferred());
                return;
            }

            StorageTargetClassifier.Classification targetClass =
                    nasStagingPipeline.classify(task.getOutputDir(), config.getNas());
            boolean useStaging = targetClass.requiresLocalStaging();
            Path stagingDir = null;
            if (useStaging) {
                stagingDir = resolveOrCreateStagingDir(task);
                task.setNasStaged(true);
                fireLog("检测到 NAS/网络目标 (" + targetClass.getDetail() + ")，启用本地暂存: " + stagingDir);
            }

            DownloadService service = createService();

            // 1. Fetch or refresh video metadata (ensures fresh CDN URLs when resuming!)
            VideoInfo info = task.isCachedInfoFresh(CACHED_INFO_MAX_AGE_MS) ? task.getCachedInfo() : null;
            if (info == null) {
                task.setStatus(DownloadTask.Status.PARSING);
                task.setStageLabel(task.getDownloadedBytes() > 0 ? "刷新下载地址以断点续传..." : "正在解析视频信息...");
                fireTaskUpdated(task);

                info = service.fetchInfoWithoutPrompt(task.getUrl());
                task.setCachedInfo(info);
                task.setTitle(info.getTitle());
                task.setAuthor(info.getAuthor());
            }

            if (control.isPaused()) {
                markPaused(task);
                return;
            }
            if (control.isCancelled()) {
                return;
            }

            // 2. Plan streams and lock deterministic target file path so resume always hits the same file
            FormatSelector.DownloadPlan plan = FormatSelector.select(
                    info, task.getFormatSpec(), task.getQuality(), service.isFfmpegAvailable());
            task.setFormatSummary(plan.getNote());

            long plannedVideoLen = plan.getPrimaryStream().getContentLength();
            long plannedAudioLen = plan.isMuxed() ? plan.getAudioStream().getContentLength() : 0L;
            long combinedTotal = (plannedVideoLen > 0 && (!plan.isMuxed() || plannedAudioLen > 0))
                    ? (plannedVideoLen + plannedAudioLen)
                    : -1L;
            if (combinedTotal > 0) {
                task.setTotalBytes(combinedTotal);
                if (useStaging) {
                    long localPeak = plan.isMuxed() ? (long) Math.ceil(combinedTotal * 2.05) : combinedTotal;
                    nasStagingPipeline.checkDualDiskSpace(
                            stagingDir, localPeak, Paths.get(task.getOutputDir()), combinedTotal, this::fireLog);
                }
            }

            String activeDownloadDir = useStaging ? stagingDir.toString() : task.getOutputDir();
            File targetFile;
            if (useStaging) {
                if (task.getStagingPayloadPath() != null && !task.getStagingPayloadPath().trim().isEmpty()) {
                    targetFile = new File(task.getStagingPayloadPath());
                } else {
                    targetFile = DownloadService.resolveOutputFile(
                            info, activeDownloadDir, plan.getOutputExtension(), true);
                    task.setStagingPayloadPath(targetFile.getAbsolutePath());
                    persistTasks();
                }
            } else if (task.getTargetFilePath() != null && !task.getTargetFilePath().trim().isEmpty()) {
                targetFile = new File(task.getTargetFilePath());
            } else {
                targetFile = DownloadService.resolveOutputFile(
                        info, task.getOutputDir(), plan.getOutputExtension(), config.isOverwrite());
                task.setTargetFilePath(targetFile.getAbsolutePath());
                persistTasks();
            }

            task.setStatus(DownloadTask.Status.DOWNLOADING);
            fireTaskUpdated(task);

            // 3. Combined progress listener with EMA speed smoothing & ETA
            UnifiedTaskProgressListener progressListener = new UnifiedTaskProgressListener(
                    task, plan.isMuxed(), plannedVideoLen, plannedAudioLen);

            Consumer<String> stageCallback = stage -> {
                task.setStageLabel(stage);
                if (stage != null && stage.startsWith("合并")) {
                    task.setStatus(DownloadTask.Status.MUXING);
                    task.setSpeedBytesPerSec(0);
                    task.setEtaSeconds(-1);
                }
                fireTaskUpdated(task);
            };

            File completed = service.downloadResumable(
                    info,
                    targetFile,
                    activeDownloadDir,
                    task.getFormatSpec(),
                    task.getQuality(),
                    useStaging || config.isOverwrite(),
                    progressListener,
                    control,
                    stageCallback
            );

            if (useStaging) {
                ConflictPolicy policy = config.isOverwrite() ? ConflictPolicy.OVERWRITE : ConflictPolicy.AUTO_RENAME;
                NasSequentialTransfer.TransferResult nasResult = deliverStagedPayloadToNas(
                        task, stagingDir, completed.toPath(), completed.getName(), policy, control);
                completeStagedTaskAndCleanup(task, stagingDir, nasResult.getFinalPath().toFile(), nasResult.getBytesTransferred());
                return;
            }

            if (maybeAutoUploadCompletedPayload(task, completed, control)) {
                return;
            }

            completed = maybeCategorizeLocalFile(task, completed);
            long finalSize = completed.length();
            task.setTargetFilePath(completed.getAbsolutePath());
            task.setDownloadedBytes(finalSize);
            task.setTotalBytes(finalSize);
            task.setSpeedBytesPerSec(0);
            task.setEtaSeconds(0);
            task.setErrorMessage(null);
            task.setStatus(DownloadTask.Status.COMPLETED);
            task.setStageLabel("下载完成 (" + FormatUtils.formatBytes(finalSize) + ")");
            persistTasks();
            fireTaskUpdated(task);
            fireLog("下载完成: " + completed.getAbsolutePath());

        } catch (DownloadPausedException e) {
            if (task.getStatus() != DownloadTask.Status.STAGED_PENDING_NAS) {
                markPaused(task);
            }
        } catch (DownloadCancelledException e) {
            fireLog("任务已取消: " + task.getTitle());
        } catch (Exception e) {
            if (control.isPaused()) {
                markPaused(task);
                return;
            }
            if (control.isCancelled()) {
                return;
            }
            // Resilient auto-fallback to managed/PATH yt-dlp if built-in video extractor fails
            Path ytDlpExe = config.isAutoYtDlpFallback() ? ExternalToolsManager.resolveYtDlpExecutable() : null;
            if (ytDlpExe != null && (task.getSourceType() == DownloadTask.SourceType.YOUTUBE
                    || task.getSourceType() == DownloadTask.SourceType.BILIBILI)) {
                fireLog("内置解析失败 (" + e.getMessage() + ")，自动回退至 yt-dlp 引擎继续下载...");
                if (runYtDlpForTask(task, ytDlpExe, control)) {
                    return;
                }
            }
            task.setStatus(DownloadTask.Status.FAILED);
            task.setSpeedBytesPerSec(0);
            task.setEtaSeconds(-1);
            String msg = e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName();
            task.setErrorMessage(msg);
            task.setStageLabel("失败（可点击重试/断点续传）");
            // Invalidate cached info on error so retry refreshes fresh stream URLs
            task.setCachedInfo(null);
            persistTasks();
            fireTaskUpdated(task);
            fireLog("任务失败 [" + task.getTitle() + "]: " + msg);
        } finally {
            runningFutures.remove(task.getId());
        }
    }

    private void executeHlsTask(final DownloadTask task) {
        final DownloadControl control = task.getControl();
        try {
            if (control.isCancelled()) {
                return;
            }
            if (control.isPaused()) {
                markPaused(task);
                return;
            }
            task.setStatus(DownloadTask.Status.DOWNLOADING);
            task.setStageLabel("正在解析并下载 HLS (.m3u8) 分片...");
            fireTaskUpdated(task);

            HttpHelper http = new HttpHelper(config.resolveProxyConfig())
                    .withCookieFile(resolveCookiePath())
                    .withBlockPrivateNet(config.isBlockPrivateNet());
            HlsDownloader hlsDownloader = new HlsDownloader(http);

            Path outDir = Paths.get(task.getOutputDir());
            Files.createDirectories(outDir);
            String safeName = FilenameSanitizer.sanitize(
                    task.getPreferredFilename() != null ? task.getPreferredFilename() : task.getTitle(),
                    "hls_stream.ts");
            Path targetPath = outDir.resolve(safeName);

            final long startMs = System.currentTimeMillis();
            Path completed = hlsDownloader.download(
                    task.getUrl(),
                    targetPath,
                    task.getCustomHeaders(),
                    config.getThreads(),
                    control,
                    new ProgressListener() {
                        @Override
                        public void onStart(String label, long totalBytes) {
                            task.setStageLabel("正在下载 " + label + " ...");
                            fireTaskUpdated(task);
                        }

                        @Override
                        public void onProgress(String label, long downloadedBytes, long totalBytes) {
                            double elapsedSec = Math.max(0.1, (System.currentTimeMillis() - startMs) / 1000.0);
                            task.setDownloadedBytes(downloadedBytes);
                            task.setTotalBytes(totalBytes);
                            task.setSpeedBytesPerSec(downloadedBytes / elapsedSec);
                            task.setStageLabel("下载中 · " + label);
                            fireTaskUpdated(task);
                        }

                        @Override
                        public void onComplete(String label, long totalBytes) {
                            task.setDownloadedBytes(totalBytes);
                            task.setTotalBytes(totalBytes);
                        }
                    }
            );

            if (maybeAutoUploadCompletedPayload(task, completed.toFile(), control)) {
                return;
            }

            File hlsFinal = maybeCategorizeLocalFile(task, completed.toFile());
            long finalSize = hlsFinal.length();
            task.setTargetFilePath(hlsFinal.getAbsolutePath());
            task.setDownloadedBytes(finalSize);
            task.setTotalBytes(finalSize);
            task.setSpeedBytesPerSec(0);
            task.setEtaSeconds(0);
            task.setErrorMessage(null);
            task.setStatus(DownloadTask.Status.COMPLETED);
            task.setStageLabel("HLS 下载完成 (" + FormatUtils.formatBytes(finalSize) + ")");
            persistTasks();
            fireTaskUpdated(task);
            fireLog("HLS 下载完成: " + hlsFinal.getAbsolutePath());
        } catch (DownloadPausedException e) {
            markPaused(task);
        } catch (DownloadCancelledException e) {
            fireLog("HLS 任务已取消: " + task.getTitle());
        } catch (Exception e) {
            if (control.isPaused()) {
                markPaused(task);
                return;
            }
            if (control.isCancelled()) {
                return;
            }
            task.setStatus(DownloadTask.Status.FAILED);
            task.setSpeedBytesPerSec(0);
            task.setEtaSeconds(-1);
            String msg = e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName();
            task.setErrorMessage(msg);
            task.setStageLabel("HLS 下载失败（可重试续传）");
            persistTasks();
            fireTaskUpdated(task);
            fireLog("HLS 任务失败 [" + task.getTitle() + "]: " + msg);
        } finally {
            runningFutures.remove(task.getId());
        }
    }

    private void executeExternalYtDlpTask(final DownloadTask task) {
        final DownloadControl control = task.getControl();
        try {
            if (control.isCancelled()) {
                return;
            }
            if (control.isPaused()) {
                markPaused(task);
                return;
            }
            Path ytDlpExe = ExternalToolsManager.resolveYtDlpExecutable();
            if (ytDlpExe == null) {
                throw new IOException("未检测到 yt-dlp，请前往「偏好设置 → 媒体附加项与扩展引擎」一键安装");
            }
            runYtDlpForTask(task, ytDlpExe, control);
        } catch (Exception e) {
            task.setStatus(DownloadTask.Status.FAILED);
            task.setErrorMessage(e.getMessage());
            task.setStageLabel("失败");
            persistTasks();
            fireTaskUpdated(task);
        } finally {
            runningFutures.remove(task.getId());
        }
    }

    private boolean runYtDlpForTask(DownloadTask task, Path ytDlpExe, DownloadControl control) {
        try {
            task.setStatus(DownloadTask.Status.DOWNLOADING);
            task.setStageLabel("正在通过 yt-dlp 引擎下载...");
            fireTaskUpdated(task);

            YtDlpFallbackRunner.Options opts = new YtDlpFallbackRunner.Options();
            opts.ytDlpExe = ytDlpExe;
            opts.ffmpegExe = ExternalToolsManager.resolveFfmpegExecutable(config.getFfmpegPath());
            opts.url = task.getUrl();
            opts.quality = task.getQuality();
            opts.outputDir = Paths.get(task.getOutputDir());
            com.ytdl.net.ProxyConfig pc = config.resolveProxyConfig();
            if (pc != null && !pc.isDirect()) {
                opts.proxyUrl = pc.toProxyUrl();
            }
            opts.cookiesPath = config.getCookiesPath();
            opts.downloadSubtitles = config.isDownloadSubtitles();
            opts.downloadThumbnail = config.isDownloadThumbnail();
            opts.overwrite = config.isOverwrite();

            final long startMs = System.currentTimeMillis();
            Path finalFile = YtDlpFallbackRunner.execute(opts, control, new ProgressListener() {
                @Override
                public void onStart(String label, long totalBytes) {
                    task.setStageLabel("yt-dlp 正在解析并下载...");
                    fireTaskUpdated(task);
                }

                @Override
                public void onProgress(String label, long downloadedBytes, long totalBytes) {
                    double elapsedSec = Math.max(0.1, (System.currentTimeMillis() - startMs) / 1000.0);
                    task.setDownloadedBytes(downloadedBytes);
                    task.setTotalBytes(totalBytes);
                    task.setSpeedBytesPerSec(downloadedBytes / elapsedSec);
                    task.setStageLabel("yt-dlp 下载中...");
                    fireTaskUpdated(task);
                }

                @Override
                public void onComplete(String label, long totalBytes) {
                    if (totalBytes > 0) {
                        task.setDownloadedBytes(totalBytes);
                        task.setTotalBytes(totalBytes);
                    }
                }
            });

            if (finalFile != null && Files.isRegularFile(finalFile)) {
                task.setTitle(finalFile.getFileName().toString());
                if (maybeAutoUploadCompletedPayload(task, finalFile.toFile(), control)) {
                    return true;
                }
                File categorized = maybeCategorizeLocalFile(task, finalFile.toFile());
                long sz = categorized.length();
                task.setTargetFilePath(categorized.getAbsolutePath());
                task.setDownloadedBytes(sz);
                task.setTotalBytes(sz);
                finalFile = categorized.toPath();
            }
            task.setSpeedBytesPerSec(0);
            task.setEtaSeconds(0);
            task.setErrorMessage(null);
            task.setStatus(DownloadTask.Status.COMPLETED);
            task.setStageLabel("下载完成 (yt-dlp)");
            persistTasks();
            fireTaskUpdated(task);
            fireLog("yt-dlp 下载完成: " + (finalFile != null ? finalFile.toAbsolutePath() : task.getTitle()));
            return true;
        } catch (DownloadPausedException e) {
            markPaused(task);
            return true;
        } catch (DownloadCancelledException e) {
            fireLog("任务已取消: " + task.getTitle());
            return true;
        } catch (Exception ex) {
            fireLog("yt-dlp 引擎执行失败: " + ex.getMessage());
            return false;
        }
    }

    private void executeBtTask(final DownloadTask task) {
        final DownloadControl control = task.getControl();
        boolean reachedSeeding = false;
        try {
            if (control.isCancelled()) {
                return;
            }
            if (control.isPaused()) {
                markPaused(task);
                return;
            }

            // Stage 2 fast-path: local BT download finished earlier, only NAS delivery pending
            if (canResumeDirectlyToNasTransfer(task)) {
                Path stagingDir = resolveExistingStagingDir(task);
                Path payloadPath = Paths.get(task.getStagingPayloadPath());
                ConflictPolicy policy = config.isOverwrite() ? ConflictPolicy.OVERWRITE : ConflictPolicy.AUTO_RENAME;
                NasSequentialTransfer.TransferResult nasResult = deliverStagedPayloadToNas(
                        task, stagingDir, payloadPath, payloadPath.getFileName().toString(), policy, control);
                BtEngine.cleanupStateDir(BtEngine.getTaskStateDir(task.getId()));
                completeStagedTaskAndCleanup(task, stagingDir, nasResult.getFinalPath().toFile(), nasResult.getBytesTransferred());
                return;
            }

            StorageTargetClassifier.Classification targetClass =
                    nasStagingPipeline.classify(task.getOutputDir(), config.getNas());
            boolean useStaging = targetClass.requiresLocalStaging();
            Path stagingDir = null;
            if (useStaging) {
                stagingDir = resolveOrCreateStagingDir(task);
                task.setNasStaged(true);
                fireLog("检测到 BT 目标为 NAS/网络盘 (" + targetClass.getDetail()
                        + ")，启用本地高速暂存（杜绝 SMB mmap 崩溃）: " + stagingDir);
            }

            task.setStatus(DownloadTask.Status.PARSING);
            task.setStageLabel("连接 DHT / Tracker 获取种子信息...");
            fireTaskUpdated(task);
            fireLog("启动 BT 任务 [" + task.getTitle() + "] · " + btEngine.getEffectiveNetworkSummary());

            DownloadService service = createService();
            File outputDir = useStaging ? stagingDir.resolve("payload").toFile() : new File(task.getOutputDir());
            if (useStaging) {
                Files.createDirectories(outputDir.toPath());
            }
            File stateDir = BtEngine.getTaskStateDir(task.getId());
            Set<Integer> selectedFiles = null;
            if (task.getBtSelectedFiles() != null && !task.getBtSelectedFiles().trim().isEmpty()) {
                selectedFiles = BtInputParser.parseFileSelectionSpec(task.getBtSelectedFiles(), 0);
            }

            final boolean[] seededFlag = {false};
            final boolean[] asyncNasCopyStarted = {false};
            final AtomicReference<Thread> asyncNasCopyThread = new AtomicReference<Thread>();
            final AtomicReference<NasSequentialTransfer.TransferResult> asyncNasCopyResult =
                    new AtomicReference<NasSequentialTransfer.TransferResult>();
            final AtomicReference<Throwable> asyncNasCopyError = new AtomicReference<Throwable>();
            final Path finalStagingDir = stagingDir;
            final boolean finalUseStaging = useStaging;

            File completedPath = btEngine.download(
                    task.getUrl(),
                    task.getCachedTorrentMetadata(),
                    outputDir,
                    selectedFiles,
                    stateDir,
                    service.getHttpHelper(),
                    progress -> {
                        if (progress.getName() != null && !progress.getName().isEmpty()) {
                            task.setTitle(progress.getName());
                            if (!finalUseStaging && (task.getTargetFilePath() == null || task.getTargetFilePath().trim().isEmpty())) {
                                task.setTargetFilePath(new File(outputDir, progress.getName()).getAbsolutePath());
                            } else if (finalUseStaging) {
                                task.setStagingPayloadPath(new File(outputDir, progress.getName()).getAbsolutePath());
                            }
                        }
                        if (progress.getInfoHashHex() != null && !progress.getInfoHashHex().isEmpty()) {
                            task.setBtInfoHash(progress.getInfoHashHex());
                        }
                        task.setDownloadedBytes(progress.getDownloadedBytes());
                        if (progress.getTotalBytes() > 0) {
                            task.setTotalBytes(progress.getTotalBytes());
                        }
                        task.setSpeedBytesPerSec(progress.getDownloadRateBytesPerSec());
                        task.setUploadSpeedBytesPerSec(progress.getUploadRateBytesPerSec());
                        task.setTotalUploadedBytes(progress.getTotalUploadedBytes());
                        task.setShareRatio(progress.getShareRatio());
                        task.setPeerCount(progress.getNumPeers());
                        task.setSeedCount(progress.getNumSeeds());

                        if (progress.getTotalBytes() > 0 && progress.getDownloadRateBytesPerSec() > 0) {
                            long rem = Math.max(0L, progress.getTotalBytes() - progress.getDownloadedBytes());
                            task.setEtaSeconds((long) Math.ceil((double) rem / progress.getDownloadRateBytesPerSec()));
                        } else {
                            task.setEtaSeconds(-1L);
                        }

                        switch (progress.getState()) {
                            case METADATA:
                                task.setStatus(DownloadTask.Status.PARSING);
                                task.setStageLabel("拉取磁力元数据 (已连 " + progress.getNumPeers()
                                        + " · 候选 " + progress.getListPeers()
                                        + " · DHT " + progress.getDhtNodes() + ")");
                                break;
                            case CHECKING:
                                task.setStatus(DownloadTask.Status.PARSING);
                                task.setStageLabel("校验本地分片 (" + Math.round(progress.getProgress() * 100.0) + "%)");
                                break;
                            case SEEDING:
                                seededFlag[0] = true;
                                task.setStatus(DownloadTask.Status.SEEDING);
                                if (finalUseStaging && !asyncNasCopyStarted[0]
                                        && task.getStagingPayloadPath() != null
                                        && Files.exists(Paths.get(task.getStagingPayloadPath()))) {
                                    asyncNasCopyStarted[0] = true;
                                    task.setDownloadPhaseCompleted(true);
                                    task.setBtCopyWhileSeeding(true);
                                    Path payloadForCopy = Paths.get(task.getStagingPayloadPath());
                                    Thread copyThread = new Thread(() -> {
                                        try {
                                            ConflictPolicy pol = config.isOverwrite()
                                                    ? ConflictPolicy.OVERWRITE : ConflictPolicy.AUTO_RENAME;
                                            Path manifest = finalStagingDir.resolve("transfer_manifest.json");
                                            NasSequentialTransfer.TransferResult r = nasStagingPipeline.deliverPayloadToNas(
                                                    payloadForCopy,
                                                    Paths.get(task.getOutputDir()),
                                                    payloadForCopy.getFileName().toString(),
                                                    task.getId(),
                                                    manifest,
                                                    pol,
                                                    config.getNas(),
                                                    DownloadControl.NONE,
                                                    null);
                                            asyncNasCopyResult.set(r);
                                            task.setNasFinalTargetPath(r.getFinalPath().toAbsolutePath().toString());
                                            task.setTargetFilePath(r.getFinalPath().toAbsolutePath().toString());
                                            task.setNasTransferCompleted(true);
                                            persistTasks();
                                            fireLog("BT 做种期间已同步交付至 NAS: " + r.getFinalPath());
                                        } catch (Throwable ex) {
                                            asyncNasCopyError.set(ex);
                                            fireLog("BT 做种期间同步 NAS 失败（停种后将重试）: " + ex.getMessage());
                                        }
                                    }, "ytdl-bt-nas-copy-" + task.getId());
                                    copyThread.setDaemon(true);
                                    asyncNasCopyThread.set(copyThread);
                                    copyThread.start();
                                }
                                String nasSuffix = (finalUseStaging && task.isNasTransferCompleted())
                                        ? " · 已交付 NAS"
                                        : (finalUseStaging ? " · 后台同步 NAS 中" : "");
                                task.setStageLabel(String.format(Locale.US, "限速做种中 · 分享率 %.2f%s",
                                        progress.getShareRatio(), nasSuffix));
                                break;
                            case DOWNLOADING:
                            default:
                                task.setStatus(DownloadTask.Status.DOWNLOADING);
                                if (progress.getDownloadRateBytesPerSec() <= 0 && progress.getNumSeeds() == 0) {
                                    task.setStageLabel("等待在线做种节点 (候选 " + progress.getListPeers()
                                            + " · DHT " + progress.getDhtNodes() + ")");
                                } else {
                                    task.setStageLabel("BT 下载中");
                                }
                                break;
                        }
                        fireTaskUpdated(task);
                    },
                    control
            );
            reachedSeeding = seededFlag[0];

            if (useStaging) {
                waitAndFinalizeStagedBtDelivery(task, stagingDir, completedPath,
                        asyncNasCopyThread.get(), asyncNasCopyResult.get(), control, reachedSeeding, stateDir);
                return;
            }

            if (maybeAutoUploadCompletedPayload(task, completedPath, control)) {
                BtEngine.cleanupStateDir(stateDir);
                return;
            }

            task.setTargetFilePath(completedPath.getAbsolutePath());
            if (task.getTotalBytes() > 0) {
                task.setDownloadedBytes(task.getTotalBytes());
            } else if (completedPath.isFile()) {
                long len = completedPath.length();
                task.setDownloadedBytes(len);
                task.setTotalBytes(len);
            }
            task.setSpeedBytesPerSec(0);
            task.setUploadSpeedBytesPerSec(0);
            task.setEtaSeconds(0);
            task.setErrorMessage(null);
            task.setStatus(DownloadTask.Status.COMPLETED);
            long displaySize = task.getTotalBytes() > 0 ? task.getTotalBytes() : task.getDownloadedBytes();
            task.setStageLabel(reachedSeeding
                    ? String.format(Locale.US, "下载完成 · 已达分享率 %.2f", task.getShareRatio())
                    : "BT 下载完成 (" + FormatUtils.formatBytes(displaySize) + ")");
            BtEngine.cleanupStateDir(stateDir);
            persistTasks();
            fireTaskUpdated(task);
            fireLog("BT 下载完成: " + completedPath.getAbsolutePath());

        } catch (DownloadPausedException e) {
            if (task.getStatus() == DownloadTask.Status.STAGED_PENDING_NAS) {
                return;
            }
            if (task.getStatus() == DownloadTask.Status.SEEDING) {
                if (task.isNasStaged() && !task.isNasTransferCompleted()) {
                    // Download finished 100%, user stopped seeding before async NAS copy completed
                    task.setDownloadPhaseCompleted(true);
                    task.setStatus(DownloadTask.Status.STAGED_PENDING_NAS);
                    task.setSpeedBytesPerSec(0);
                    task.setUploadSpeedBytesPerSec(0);
                    task.setEtaSeconds(-1);
                    task.setStageLabel("已停止做种 · 本地文件待写入 NAS（点击继续完成交付）");
                    BtEngine.cleanupStateDir(BtEngine.getTaskStateDir(task.getId()));
                    persistTasks();
                    fireTaskUpdated(task);
                    fireLog("已停止做种，等待写入 NAS: " + task.getTitle());
                } else {
                    // User stopped seeding after download (and NAS delivery if staged) was already 100% finished
                    task.setStatus(DownloadTask.Status.COMPLETED);
                    task.setSpeedBytesPerSec(0);
                    task.setUploadSpeedBytesPerSec(0);
                    task.setEtaSeconds(0);
                    task.setStageLabel(String.format(Locale.US, "下载完成（已停止做种 · 分享率 %.2f）", task.getShareRatio()));
                    BtEngine.cleanupStateDir(BtEngine.getTaskStateDir(task.getId()));
                    if (task.isNasStaged() && task.getStagingDir() != null) {
                        NasStagingPipeline.deleteRecursivelyQuietly(Paths.get(task.getStagingDir()));
                    }
                    persistTasks();
                    fireTaskUpdated(task);
                    fireLog("已停止做种并标记完成: " + task.getTitle());
                }
            } else {
                markPaused(task);
            }
        } catch (DownloadCancelledException e) {
            fireLog("BT 任务已取消: " + task.getTitle());
        } catch (Exception e) {
            if (control.isPaused()) {
                markPaused(task);
                return;
            }
            if (control.isCancelled()) {
                return;
            }
            task.setStatus(DownloadTask.Status.FAILED);
            task.setSpeedBytesPerSec(0);
            task.setUploadSpeedBytesPerSec(0);
            task.setEtaSeconds(-1);
            String msg = e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName();
            task.setErrorMessage(msg);
            task.setStageLabel("BT 失败（可点击重试/断点续传）");
            persistTasks();
            fireTaskUpdated(task);
            fireLog("BT 任务失败 [" + task.getTitle() + "]: " + msg);
        } finally {
            runningFutures.remove(task.getId());
        }
    }

    private void executeDirectTask(final DownloadTask task) {
        final DownloadControl control = task.getControl();
        Semaphore hostPermit = null;
        boolean permitAcquired = false;
        try {
            if (control.isCancelled()) {
                return;
            }
            if (control.isPaused()) {
                markPaused(task);
                return;
            }

            // Stage 2 fast-path: local download + checksum already finished -> deliver directly to NAS (0 HTTP calls!)
            if (canResumeDirectlyToNasTransfer(task)) {
                Path stagingDir = resolveExistingStagingDir(task);
                Path payloadPath = Paths.get(task.getStagingPayloadPath());
                String desiredFinalName = (task.getPreferredFilename() != null && !task.getPreferredFilename().trim().isEmpty())
                        ? task.getPreferredFilename().trim()
                        : payloadPath.getFileName().toString();
                ConflictPolicy policy = config.isOverwrite() ? ConflictPolicy.OVERWRITE : ConflictPolicy.AUTO_RENAME;
                NasSequentialTransfer.TransferResult nasResult = deliverStagedPayloadToNas(
                        task, stagingDir, payloadPath, desiredFinalName, policy, control);
                completeStagedTaskAndCleanup(task, stagingDir, nasResult.getFinalPath().toFile(), nasResult.getBytesTransferred());
                return;
            }

            StorageTargetClassifier.Classification targetClass =
                    nasStagingPipeline.classify(task.getOutputDir(), config.getNas());
            boolean useStaging = targetClass.requiresLocalStaging();
            Path stagingDir = null;
            if (useStaging) {
                stagingDir = resolveOrCreateStagingDir(task);
                task.setNasStaged(true);
                fireLog("检测到直链目标为 NAS/网络盘 (" + targetClass.getDetail() + ")，启用本地暂存: " + stagingDir);
            }

            String host = extractHost(task.getFinalUrl() != null ? task.getFinalUrl() : task.getUrl());
            if (host != null && !host.isEmpty()) {
                hostPermit = hostSemaphores.computeIfAbsent(host, k -> new Semaphore(MAX_DIRECT_TASKS_PER_HOST, true));
                hostPermit.acquire();
                permitAcquired = true;
            }

            if (control.isCancelled()) {
                return;
            }
            if (control.isPaused()) {
                markPaused(task);
                return;
            }

            DirectFileService directService = createDirectService();
            Path cookiePath = resolveCookiePath();

            // 1. Probe metadata if not yet cached
            DirectFileMetadata meta = task.getCachedDirectMetadata();
            if (meta == null) {
                task.setStatus(DownloadTask.Status.PARSING);
                task.setStageLabel(task.getDownloadedBytes() > 0 ? "校验远端文件以断点续传..." : "正在探测文件元信息...");
                fireTaskUpdated(task);

                meta = directService.probe(task.getUrl(), task.getCustomHeaders(), cookiePath);
                applyDirectMetadataToTask(task, meta);
            }

            if (control.isPaused()) {
                markPaused(task);
                return;
            }
            if (control.isCancelled()) {
                return;
            }

            if (useStaging && meta.isKnownLength()) {
                nasStagingPipeline.checkDualDiskSpace(
                        stagingDir, meta.getContentLength(),
                        Paths.get(task.getOutputDir()), meta.getContentLength(), this::fireLog);
            }

            // 2. Lock deterministic target file path so pause/resume always hits the same file
            File targetFile;
            if (useStaging) {
                if (task.getStagingPayloadPath() != null && !task.getStagingPayloadPath().trim().isEmpty()) {
                    targetFile = new File(task.getStagingPayloadPath());
                } else {
                    String desiredName = task.getPreferredFilename() != null
                            ? task.getPreferredFilename()
                            : meta.getSuggestedFilename();
                    DirectFileService.ResolvedTarget resolved = directService.resolveTargetInDirectory(
                            stagingDir, desiredName, meta, ConflictPolicy.OVERWRITE);
                    targetFile = resolved.getTargetFile();
                    task.setStagingPayloadPath(targetFile.getAbsolutePath());
                    task.setTitle(targetFile.getName());
                    persistTasks();
                }
            } else if (task.getTargetFilePath() != null && !task.getTargetFilePath().trim().isEmpty()) {
                targetFile = new File(task.getTargetFilePath());
            } else {
                ConflictPolicy initialPolicy = config.isOverwrite() ? ConflictPolicy.OVERWRITE : ConflictPolicy.AUTO_RENAME;
                String desiredName = task.getPreferredFilename() != null
                        ? task.getPreferredFilename()
                        : meta.getSuggestedFilename();
                DirectFileService.ResolvedTarget resolved = directService.resolveTargetInDirectory(
                        Paths.get(task.getOutputDir()), desiredName, meta, initialPolicy);
                targetFile = resolved.getTargetFile();
                task.setTargetFilePath(targetFile.getAbsolutePath());
                task.setTitle(targetFile.getName());
                persistTasks();
            }

            if (meta.isKnownLength()) {
                task.setTotalBytes(meta.getContentLength());
            }
            task.setAuthExpired(false);
            task.setStatus(DownloadTask.Status.DOWNLOADING);
            task.setStageLabel(meta.isSupportsRange() ? "多线程下载中" : "单流下载中");
            fireTaskUpdated(task);

            UnifiedTaskProgressListener progressListener = new UnifiedTaskProgressListener(
                    task, false, meta.isKnownLength() ? meta.getContentLength() : -1L, 0L);

            ConflictPolicy downloadPolicy = (useStaging || config.isOverwrite())
                    ? ConflictPolicy.OVERWRITE
                    : ConflictPolicy.RESUME_IF_MATCH;

            DirectDownloadRequest request = DirectDownloadRequest.builder(task.getUrl(), targetFile)
                    .metadata(meta)
                    .label(targetFile.getName())
                    .headers(task.getCustomHeaders())
                    .cookieFile(cookiePath)
                    .resumable(true)
                    .conflictPolicy(downloadPolicy)
                    .expectedChecksum(task.getExpectedChecksum())
                    .globalRateLimiter(globalDirectRateLimiter)
                    .build();

            DirectFileService.DirectDownloadResult result = directService.download(request, progressListener, control);
            File completed = result.getOutputFile();

            if (useStaging) {
                // Release HTTP host permit before queuing for NAS disk transfer
                if (permitAcquired && hostPermit != null) {
                    hostPermit.release();
                    permitAcquired = false;
                }
                String desiredFinalName = (task.getPreferredFilename() != null && !task.getPreferredFilename().trim().isEmpty())
                        ? task.getPreferredFilename().trim()
                        : completed.getName();
                ConflictPolicy nasPolicy = config.isOverwrite() ? ConflictPolicy.OVERWRITE : ConflictPolicy.AUTO_RENAME;
                NasSequentialTransfer.TransferResult nasResult = deliverStagedPayloadToNas(
                        task, stagingDir, completed.toPath(), desiredFinalName, nasPolicy, control);
                completeStagedTaskAndCleanup(task, stagingDir, nasResult.getFinalPath().toFile(), nasResult.getBytesTransferred());
                return;
            }

            if (maybeAutoUploadCompletedPayload(task, completed, control)) {
                return;
            }

            completed = maybeCategorizeLocalFile(task, completed);
            long finalSize = completed.isFile() ? completed.length() : result.getBytesDownloaded();

            task.setTargetFilePath(completed.getAbsolutePath());
            task.setTitle(completed.getName());
            task.setDownloadedBytes(finalSize);
            task.setTotalBytes(finalSize);
            task.setSpeedBytesPerSec(0);
            task.setEtaSeconds(0);
            task.setErrorMessage(null);
            task.setAuthExpired(false);
            task.setStatus(DownloadTask.Status.COMPLETED);
            task.setStageLabel("下载完成 (" + FormatUtils.formatBytes(finalSize) + ")");
            persistTasks();
            fireTaskUpdated(task);
            fireLog("直链文件下载完成: " + completed.getAbsolutePath());

        } catch (DownloadAuthExpiredException e) {
            markDirectAuthExpired(task, e.getStatusCode(), e.getMessage());
        } catch (HttpStatusException e) {
            if (e.getStatusCode() == 401 || e.getStatusCode() == 403) {
                markDirectAuthExpired(task, e.getStatusCode(), e.getMessage());
                return;
            }
            if (control.isPaused()) {
                markPaused(task);
                return;
            }
            if (control.isCancelled()) {
                return;
            }
            task.setStatus(DownloadTask.Status.FAILED);
            task.setSpeedBytesPerSec(0);
            task.setEtaSeconds(-1);
            String msg = e.getMessage() != null ? e.getMessage() : ("HTTP " + e.getStatusCode());
            task.setErrorMessage(msg);
            task.setStageLabel("HTTP " + e.getStatusCode() + " 失败（可重试或更新链接）");
            task.setCachedDirectMetadata(null);
            persistTasks();
            fireTaskUpdated(task);
            fireLog("直链任务 HTTP 错误 [" + task.getTitle() + "]: " + msg);
        } catch (DownloadPausedException e) {
            if (task.getStatus() != DownloadTask.Status.STAGED_PENDING_NAS) {
                markPaused(task);
            }
        } catch (DownloadCancelledException e) {
            fireLog("直链任务已取消: " + task.getTitle());
        } catch (ChecksumMismatchException e) {
            task.setStatus(DownloadTask.Status.FAILED);
            task.setSpeedBytesPerSec(0);
            task.setEtaSeconds(-1);
            String msg = "文件校验失败（已保留 .part 文件）: " + e.getMessage();
            task.setErrorMessage(msg);
            task.setStageLabel("校验失败");
            task.setCachedDirectMetadata(null);
            persistTasks();
            fireTaskUpdated(task);
            fireLog("直链任务校验失败 [" + task.getTitle() + "]: " + e.getMessage());
        } catch (InsufficientDiskSpaceException e) {
            task.setStatus(DownloadTask.Status.FAILED);
            task.setSpeedBytesPerSec(0);
            task.setEtaSeconds(-1);
            task.setErrorMessage("磁盘空间不足: " + e.getMessage());
            task.setStageLabel("磁盘空间不足");
            persistTasks();
            fireTaskUpdated(task);
            fireLog("直链任务磁盘空间不足 [" + task.getTitle() + "]: " + e.getMessage());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            if (control.isPaused()) {
                markPaused(task);
            }
        } catch (Exception e) {
            if (control.isPaused()) {
                markPaused(task);
                return;
            }
            if (control.isCancelled()) {
                return;
            }
            task.setStatus(DownloadTask.Status.FAILED);
            task.setSpeedBytesPerSec(0);
            task.setEtaSeconds(-1);
            String msg = e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName();
            task.setErrorMessage(msg);
            task.setStageLabel("下载失败（可点击重试或更新链接）");
            task.setCachedDirectMetadata(null);
            persistTasks();
            fireTaskUpdated(task);
            fireLog("直链任务失败 [" + task.getTitle() + "]: " + msg);
        } finally {
            if (permitAcquired && hostPermit != null) {
                hostPermit.release();
            }
            runningFutures.remove(task.getId());
        }
    }

    private static void applyDirectMetadataToTask(DownloadTask task, DirectFileMetadata meta) {
        if (task == null || meta == null) {
            return;
        }
        task.setCachedDirectMetadata(meta);
        task.setFinalUrl(meta.getFinalUrl());
        task.setContentType(meta.getContentType());
        task.setEtag(meta.getEtag());
        task.setLastModified(meta.getLastModified());
        task.setSupportsRange(meta.isSupportsRange());
        if (meta.isKnownLength()) {
            task.setTotalBytes(meta.getContentLength());
        }
        if (task.getPreferredFilename() == null
                && meta.getSuggestedFilename() != null && !meta.getSuggestedFilename().isEmpty()
                && (task.getTitle() == null || task.getTitle().equals(task.getUrl()) || "download".equals(task.getTitle()))) {
            task.setTitle(meta.getSuggestedFilename());
        }
        String host = extractHost(meta.getFinalUrl() != null ? meta.getFinalUrl() : meta.getSourceUrl());
        if (host != null && !host.isEmpty()) {
            task.setAuthor(host);
        }
        task.setFormatSummary(buildDirectSummary(meta));
    }

    private static String buildDirectSummary(DirectFileMetadata meta) {
        if (meta == null) {
            return "直链文件";
        }
        String ext = "";
        String name = meta.getSuggestedFilename();
        if (name != null) {
            int dot = name.lastIndexOf('.');
            if (dot > 0 && dot < name.length() - 1) {
                String cand = name.substring(dot + 1).toUpperCase(Locale.ROOT);
                if (cand.length() <= 8) {
                    ext = cand;
                }
            }
        }
        String mode = meta.isSupportsRange() ? "多线程" : "单流";
        return ext.isEmpty() ? ("直链 · " + mode) : (ext + " · " + mode);
    }

    private static String extractHost(String url) {
        if (url == null || url.trim().isEmpty()) {
            return null;
        }
        try {
            String host = URI.create(url.trim()).getHost();
            return host != null ? host.toLowerCase(Locale.ROOT) : null;
        } catch (Exception ignored) {
            return null;
        }
    }

    private static String extractFallbackDisplayName(String url) {
        try {
            String path = URI.create(url).getPath();
            if (path != null && !path.isEmpty() && !"/".equals(path)) {
                int slash = path.lastIndexOf('/');
                String last = slash >= 0 ? path.substring(slash + 1) : path;
                if (!last.trim().isEmpty()) {
                    return last.trim();
                }
            }
        } catch (Exception ignored) {
        }
        return url;
    }

    private boolean canResumeDirectlyToNasTransfer(DownloadTask task) {
        if (!task.isNasStaged() || !task.isDownloadPhaseCompleted()) {
            return false;
        }
        String staged = task.getStagingPayloadPath();
        return staged != null && !staged.trim().isEmpty() && Files.exists(Paths.get(staged));
    }

    private Path resolveOrCreateStagingDir(DownloadTask task) throws IOException {
        Path dir = resolveExistingStagingDir(task);
        Files.createDirectories(dir);
        task.setStagingDir(dir.toString());
        return dir;
    }

    private Path resolveExistingStagingDir(DownloadTask task) {
        if (task.getStagingDir() != null && !task.getStagingDir().trim().isEmpty()) {
            return Paths.get(task.getStagingDir()).toAbsolutePath().normalize();
        }
        return nasStagingPipeline.resolveTaskStagingDir(config.getNas(), task.getId());
    }

    private NasSequentialTransfer.TransferResult deliverStagedPayloadToNas(
            DownloadTask task,
            Path stagingDir,
            Path stagedPayload,
            String finalName,
            ConflictPolicy policy,
            DownloadControl control) throws IOException {
        long payloadSize = computePayloadSize(stagedPayload);
        task.setDownloadPhaseCompleted(true);
        task.setStagingDir(stagingDir.toString());
        task.setStagingPayloadPath(stagedPayload.toAbsolutePath().toString());
        task.setStagedPayloadBytes(payloadSize);
        task.setDownloadedBytes(payloadSize);
        task.setTotalBytes(payloadSize);
        task.setNasTotalBytes(payloadSize);
        task.setStatus(DownloadTask.Status.TRANSFERRING_TO_NAS);
        task.setStageLabel("正在顺序写入 NAS (" + task.getOutputDir() + ")");
        persistTasks();
        fireTaskUpdated(task);
        fireLog("开始顺序写入 NAS [" + task.getTitle() + "] -> " + task.getOutputDir());

        Path manifestFile = stagingDir.resolve("transfer_manifest.json");
        try {
            NasSequentialTransfer.TransferResult res = nasStagingPipeline.deliverPayloadToNas(
                    stagedPayload,
                    Paths.get(task.getOutputDir()),
                    finalName,
                    task.getId(),
                    manifestFile,
                    policy,
                    config.getNas(),
                    control,
                    (transferred, total, speed, eta) -> {
                        task.setNasTransferredBytes(transferred);
                        task.setNasTotalBytes(total);
                        task.setSpeedBytesPerSec(speed);
                        task.setEtaSeconds(eta);
                        fireTaskUpdated(task);
                    });
            task.setNasFinalTargetPath(res.getFinalPath().toAbsolutePath().toString());
            task.setNasTransferredBytes(res.getBytesTransferred());
            task.setNasTransferCompleted(true);
            return res;
        } catch (DownloadPausedException e) {
            task.setStatus(DownloadTask.Status.STAGED_PENDING_NAS);
            task.setSpeedBytesPerSec(0);
            task.setUploadSpeedBytesPerSec(0);
            task.setEtaSeconds(-1);
            task.setStageLabel("本地已完成，点击继续写入 NAS（无需重下）");
            persistTasks();
            fireTaskUpdated(task);
            throw e;
        }
    }

    private void completeStagedTaskAndCleanup(DownloadTask task,
                                              Path stagingDir,
                                              File finalNasFile,
                                              long finalSize) {
        task.setTargetFilePath(finalNasFile.getAbsolutePath());
        task.setNasFinalTargetPath(finalNasFile.getAbsolutePath());
        if (finalNasFile.isFile()) {
            task.setTitle(finalNasFile.getName());
        }
        task.setDownloadedBytes(finalSize);
        task.setTotalBytes(finalSize);
        task.setNasTransferredBytes(finalSize);
        task.setNasTotalBytes(finalSize);
        task.setNasTransferCompleted(true);
        task.setSpeedBytesPerSec(0);
        task.setUploadSpeedBytesPerSec(0);
        task.setEtaSeconds(0);
        task.setErrorMessage(null);
        task.setAuthExpired(false);
        task.setStatus(DownloadTask.Status.COMPLETED);
        task.setStageLabel("已安全写入 NAS (" + FormatUtils.formatBytes(finalSize) + ")");
        persistTasks();
        // Cleanup rule: ONLY delete local staging AFTER COMPLETED is safely persisted
        NasStagingPipeline.deleteRecursivelyQuietly(stagingDir);
        fireTaskUpdated(task);
        fireLog("已安全写入 NAS 并清理本地暂存: " + finalNasFile.getAbsolutePath());
    }

    private void waitAndFinalizeStagedBtDelivery(DownloadTask task,
                                                 Path stagingDir,
                                                 File completedPath,
                                                 Thread asyncCopyThread,
                                                 NasSequentialTransfer.TransferResult asyncResult,
                                                 DownloadControl control,
                                                 boolean reachedSeeding,
                                                 File stateDir) throws IOException {
        if (asyncCopyThread != null) {
            try {
                asyncCopyThread.join();
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
            }
        }
        NasSequentialTransfer.TransferResult finalResult = asyncResult;
        if (finalResult == null && !task.isNasTransferCompleted()) {
            ConflictPolicy policy = config.isOverwrite() ? ConflictPolicy.OVERWRITE : ConflictPolicy.AUTO_RENAME;
            finalResult = deliverStagedPayloadToNas(
                    task, stagingDir, completedPath.toPath(), completedPath.getName(), policy, control);
        }
        File finalTarget = finalResult != null
                ? finalResult.getFinalPath().toFile()
                : new File(task.getNasFinalTargetPath() != null ? task.getNasFinalTargetPath() : completedPath.getAbsolutePath());
        long finalSize = finalResult != null
                ? finalResult.getBytesTransferred()
                : (task.getTotalBytes() > 0 ? task.getTotalBytes() : computePayloadSize(completedPath.toPath()));

        BtEngine.cleanupStateDir(stateDir);
        completeStagedTaskAndCleanup(task, stagingDir, finalTarget, finalSize);
        if (reachedSeeding) {
            task.setStageLabel(String.format(Locale.US, "已写入 NAS · 分享率 %.2f", task.getShareRatio()));
            persistTasks();
            fireTaskUpdated(task);
        }
    }

    private static long computePayloadSize(Path path) {
        if (path == null || !Files.exists(path)) {
            return 0L;
        }
        try {
            if (Files.isRegularFile(path)) {
                return Files.size(path);
            }
            long[] sum = {0L};
            try (java.util.stream.Stream<Path> walk = Files.walk(path)) {
                walk.filter(Files::isRegularFile).forEach(p -> {
                    try {
                        sum[0] += Files.size(p);
                    } catch (IOException ignored) {
                    }
                });
            }
            return sum[0];
        } catch (IOException ignored) {
            return 0L;
        }
    }

    private void markDirectAuthExpired(DownloadTask task, int statusCode, String message) {
        task.setAuthExpired(true);
        task.setStatus(DownloadTask.Status.PAUSED);
        task.setSpeedBytesPerSec(0);
        task.setEtaSeconds(-1);
        task.setErrorMessage(message);
        task.setStageLabel("链接/鉴权已过期 (HTTP " + statusCode + ")，请点击「更新链接」续传");
        task.setCachedDirectMetadata(null);
        persistTasks();
        fireTaskUpdated(task);
        fireLog("直链任务鉴权过期（已保留断点）[" + task.getTitle() + "]: " + message);
    }

    private void markPaused(DownloadTask task) {
        task.setStatus(DownloadTask.Status.PAUSED);
        task.setSpeedBytesPerSec(0);
        task.setUploadSpeedBytesPerSec(0);
        task.setEtaSeconds(-1);
        task.setStageLabel("已暂停（支持断点续传）");
        persistTasks();
        fireTaskUpdated(task);
    }

    private void persistTasks() {
        taskStore.saveTasks(new ArrayList<DownloadTask>(tasks));
    }

    private void fireTaskListChanged() {
        for (TaskListener l : listeners) {
            l.onTaskListChanged();
        }
    }

    private void fireTaskUpdated(DownloadTask task) {
        for (TaskListener l : listeners) {
            l.onTaskUpdated(task);
        }
    }

    private void fireLog(String message) {
        if (message == null || message.trim().isEmpty()) {
            return;
        }
        for (TaskListener l : listeners) {
            l.onLog(message.trim());
        }
    }

    /**
     * Maps single-stream or two-stage (Video + Audio) progress into one smooth unified bar
     * with exponential moving average (EMA) speed and accurate ETA.
     */
    private final class UnifiedTaskProgressListener implements ProgressListener {
        private final DownloadTask task;
        private final boolean muxed;
        private long videoTotalBytes;
        private long audioTotalBytes;
        private long videoCompletedBytes;

        private long lastSampleTimeMs;
        private long lastSampleBytes;
        private double emaSpeed;

        UnifiedTaskProgressListener(DownloadTask task, boolean muxed, long plannedVideoLen, long plannedAudioLen) {
            this.task = task;
            this.muxed = muxed;
            this.videoTotalBytes = plannedVideoLen;
            this.audioTotalBytes = plannedAudioLen;
        }

        @Override
        public synchronized void onStart(String label, long totalBytes) {
            long now = System.currentTimeMillis();
            if ("Video".equals(label) && totalBytes > 0) {
                videoTotalBytes = totalBytes;
            } else if ("Audio".equals(label) && totalBytes > 0) {
                audioTotalBytes = totalBytes;
                if (videoCompletedBytes == 0 && videoTotalBytes > 0) {
                    // Resumed directly at audio stage after video finished earlier
                    videoCompletedBytes = videoTotalBytes;
                }
            }
            updateTotalEstimate(label, totalBytes);
            lastSampleTimeMs = now;
            lastSampleBytes = task.getDownloadedBytes();
            fireTaskUpdated(task);
        }

        @Override
        public synchronized void onProgress(String label, long downloadedBytes, long totalBytes) {
            long now = System.currentTimeMillis();
            long combinedDownloaded = computeCombinedDownloaded(label, downloadedBytes);
            long combinedTotal = updateTotalEstimate(label, totalBytes);

            if (downloadedBytes > 0 && lastSampleBytes == 0 && combinedDownloaded > 0 && (now - lastSampleTimeMs) < 120) {
                // Initial resumed jump: do not treat previously-downloaded bytes as instantaneous speed spike
                lastSampleBytes = combinedDownloaded;
                lastSampleTimeMs = now;
                task.setResumed(true);
            } else {
                long deltaMs = now - lastSampleTimeMs;
                if (deltaMs >= 200) {
                    long deltaBytes = Math.max(0L, combinedDownloaded - lastSampleBytes);
                    double instantSpeed = (deltaBytes * 1000.0) / deltaMs;
                    emaSpeed = (emaSpeed <= 0.0) ? instantSpeed : (emaSpeed * 0.65 + instantSpeed * 0.35);
                    task.setSpeedBytesPerSec(emaSpeed);
                    if (combinedTotal > 0 && emaSpeed > 1.0) {
                        long remaining = Math.max(0L, combinedTotal - combinedDownloaded);
                        task.setEtaSeconds((long) Math.ceil(remaining / emaSpeed));
                    } else {
                        task.setEtaSeconds(-1L);
                    }
                    lastSampleTimeMs = now;
                    lastSampleBytes = combinedDownloaded;
                }
            }

            task.setDownloadedBytes(combinedDownloaded);
            if (combinedTotal > 0) {
                task.setTotalBytes(combinedTotal);
            }
            fireTaskUpdated(task);
        }

        @Override
        public synchronized void onComplete(String label, long totalBytes) {
            if ("Video".equals(label)) {
                videoCompletedBytes = totalBytes > 0 ? totalBytes : Math.max(videoTotalBytes, videoCompletedBytes);
                if (totalBytes > 0) {
                    videoTotalBytes = totalBytes;
                }
            }
            long combinedDownloaded = computeCombinedDownloaded(label, totalBytes);
            long combinedTotal = updateTotalEstimate(label, totalBytes);
            task.setDownloadedBytes(combinedDownloaded);
            if (combinedTotal > 0) {
                task.setTotalBytes(combinedTotal);
            }
            fireTaskUpdated(task);
        }

        @Override
        public synchronized void onStage(String label, String stage) {
            if (stage == null || stage.isEmpty()) {
                return;
            }
            switch (stage) {
                case "VERIFYING":
                    task.setStageLabel("正在校验文件完整性...");
                    task.setSpeedBytesPerSec(0);
                    task.setEtaSeconds(-1);
                    break;
                case "REMOTE_CHANGED":
                    task.setStageLabel("远端文件已变更，重新下载...");
                    break;
                case "FALLBACK_SINGLE_STREAM":
                    task.setStageLabel("不支持分片，切换单流下载...");
                    break;
                case "RATE_LIMITED":
                    task.setStageLabel("触发服务端限流 (429)，自动退避中...");
                    break;
                case "RECONNECTING":
                    task.setStageLabel("连接停滞，正在重连...");
                    break;
                default:
                    return;
            }
            fireTaskUpdated(task);
        }

        private long computeCombinedDownloaded(String label, long streamDownloaded) {
            if (!muxed) {
                return streamDownloaded;
            }
            if ("Audio".equals(label)) {
                return videoCompletedBytes + streamDownloaded;
            }
            return streamDownloaded;
        }

        private long updateTotalEstimate(String label, long streamTotal) {
            if (!muxed) {
                return streamTotal > 0 ? streamTotal : task.getTotalBytes();
            }
            if ("Video".equals(label) && streamTotal > 0) {
                videoTotalBytes = streamTotal;
            } else if ("Audio".equals(label) && streamTotal > 0) {
                audioTotalBytes = streamTotal;
            }
            if (videoTotalBytes > 0 && audioTotalBytes > 0) {
                return videoTotalBytes + audioTotalBytes;
            }
            return streamTotal > 0 ? streamTotal : task.getTotalBytes();
        }
    }

    private static final class LineCallbackOutputStream extends OutputStream {
        private final Consumer<String> consumer;
        private final ByteArrayOutputStream buffer = new ByteArrayOutputStream(128);

        LineCallbackOutputStream(Consumer<String> consumer) {
            this.consumer = consumer;
        }

        @Override
        public synchronized void write(int b) {
            if (b == '\n') {
                flushLine();
            } else if (b != '\r') {
                buffer.write(b);
            }
        }

        @Override
        public synchronized void flush() {
            if (buffer.size() > 0) {
                flushLine();
            }
        }

        private void flushLine() {
            String line = buffer.toString(StandardCharsets.UTF_8).trim();
            buffer.reset();
            if (!line.isEmpty()) {
                consumer.accept(line);
            }
        }
    }

    // ==================== Milestone 3: NAS_PULL / NAS_UPLOAD / Auto-Upload ====================

    private void executeNasPullTask(final DownloadTask task) {
        final DownloadControl control = task.getControl();
        try {
            if (control.isCancelled()) {
                return;
            }
            if (control.isPaused()) {
                markPaused(task);
                return;
            }

            String remotePath = task.getNasRemotePath();
            if (remotePath == null || remotePath.trim().isEmpty()) {
                throw new IOException("NAS 远端文件路径为空");
            }
            File outDir = new File(task.getOutputDir());
            if (!outDir.exists()) {
                outDir.mkdirs();
            }
            String fileName = (task.getPreferredFilename() != null && !task.getPreferredFilename().trim().isEmpty())
                    ? task.getPreferredFilename().trim()
                    : SynologyPathUtil.fileName(remotePath);
            File targetFile = new File(outDir, fileName);

            task.setStatus(DownloadTask.Status.PARSING);
            task.setStageLabel("正在连接群晖 NAS 拉取文件...");
            task.setErrorMessage(null);
            fireTaskUpdated(task);

            ConflictPolicy policy = config.isOverwrite()
                    ? ConflictPolicy.OVERWRITE : ConflictPolicy.RESUME_IF_MATCH;
            final UnifiedTaskProgressListener baseTracker = new UnifiedTaskProgressListener(task, false, -1L, 0L);
            ProgressListener tracker = new ProgressListener() {
                @Override
                public void onStart(String label, long totalBytes) {
                    task.setStatus(DownloadTask.Status.DOWNLOADING);
                    task.setStageLabel("正在从群晖 NAS 多线程拉取...");
                    baseTracker.onStart(label, totalBytes);
                }

                @Override
                public void onProgress(String label, long downloadedBytes, long totalBytes) {
                    baseTracker.onProgress(label, downloadedBytes, totalBytes);
                }

                @Override
                public void onComplete(String label, long totalBytes) {
                    baseTracker.onComplete(label, totalBytes);
                }
            };
            DirectFileService.DirectDownloadResult result = nasFileService.pullRemoteFile(
                    config.getNas(),
                    null,
                    remotePath,
                    targetFile,
                    targetFile.getAbsolutePath(),
                    config.getThreads(),
                    globalDirectRateLimiter,
                    policy,
                    tracker,
                    control);

            File completed = result.getOutputFile();
            long finalSize = completed.isFile() ? completed.length() : result.getBytesDownloaded();
            task.setTargetFilePath(completed.getAbsolutePath());
            task.setTitle(completed.getName());
            task.setDownloadedBytes(finalSize);
            task.setTotalBytes(finalSize);
            task.setSpeedBytesPerSec(0);
            task.setEtaSeconds(0);
            task.setErrorMessage(null);
            task.setStatus(DownloadTask.Status.COMPLETED);
            task.setStageLabel("已从 NAS 拉取完成 (" + FormatUtils.formatBytes(finalSize) + ")");
            persistTasks();
            fireTaskUpdated(task);
            fireLog("NAS 拉取完成: " + remotePath + " -> " + completed.getAbsolutePath());
        } catch (DownloadPausedException e) {
            markPaused(task);
        } catch (DownloadCancelledException e) {
            fireLog("NAS 拉取已取消: " + task.getTitle());
        } catch (Exception e) {
            if (control.isPaused()) {
                markPaused(task);
                return;
            }
            if (control.isCancelled()) {
                return;
            }
            task.setStatus(DownloadTask.Status.FAILED);
            task.setSpeedBytesPerSec(0);
            task.setEtaSeconds(-1);
            String msg = e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName();
            task.setErrorMessage(msg);
            task.setStageLabel("NAS 拉取失败（可点击重试）");
            persistTasks();
            fireTaskUpdated(task);
            fireLog("NAS 拉取失败 [" + task.getTitle() + "]: " + msg);
        } finally {
            runningFutures.remove(task.getId());
        }
    }

    private void executeNasUploadTask(final DownloadTask task) {
        final DownloadControl control = task.getControl();
        try {
            if (control.isCancelled()) {
                return;
            }
            if (control.isPaused()) {
                markPaused(task);
                return;
            }
            File localPayload = (task.getTargetFilePath() != null && !task.getTargetFilePath().trim().isEmpty())
                    ? new File(task.getTargetFilePath()) : null;
            if (localPayload == null || !localPayload.exists()) {
                throw new IOException("待上传的本地文件不存在: " + task.getTargetFilePath());
            }
            String remoteDir = (task.getNasRemotePath() != null && !task.getNasRemotePath().trim().isEmpty())
                    ? task.getNasRemotePath() : config.getNas().getDefaultRemoteDir();
            performRemoteNasUpload(task, localPayload, remoteDir, task.isDeleteLocalAfterNasUpload(), control);
        } catch (DownloadPausedException e) {
            markPaused(task);
        } catch (DownloadCancelledException e) {
            fireLog("NAS 上传已取消: " + task.getTitle());
        } catch (Exception e) {
            if (control.isPaused()) {
                markPaused(task);
                return;
            }
            if (control.isCancelled()) {
                return;
            }
            task.setStatus(DownloadTask.Status.FAILED);
            task.setSpeedBytesPerSec(0);
            task.setEtaSeconds(-1);
            String msg = e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName();
            task.setErrorMessage(msg);
            task.setStageLabel("NAS 上传失败（可点击重试）");
            persistTasks();
            fireTaskUpdated(task);
            fireLog("NAS 上传失败 [" + task.getTitle() + "]: " + msg);
        } finally {
            runningFutures.remove(task.getId());
        }
    }

    private File maybeCategorizeLocalFile(DownloadTask task, File completedFile) {
        if (!config.isAutoCategorizeLocalFiles() || completedFile == null || !completedFile.isFile()) {
            return completedFile;
        }
        try {
            Path baseDir = (task != null && task.getOutputDir() != null && !task.getOutputDir().trim().isEmpty())
                    ? Paths.get(task.getOutputDir())
                    : completedFile.toPath().getParent();
            Path moved = FileCategoryRouter.relocateCompletedFile(
                    baseDir,
                    completedFile.toPath(),
                    true,
                    config.getLocalCategoryRules(),
                    config.isOverwrite());
            if (!moved.equals(completedFile.toPath())) {
                fireLog("已自动归档至分类目录: " + moved.toAbsolutePath());
            }
            return moved.toFile();
        } catch (Exception ex) {
            fireLog("自动归档失败（保留原路径）: " + ex.getMessage());
            return completedFile;
        }
    }

    private boolean shouldAutoUploadToNas(DownloadTask task) {
        NasConfig nas = config.getNas();
        if (nas == null || !nas.isConfigured() || nas.getProtocol() == NasConfig.NasProtocol.SMB_STAGING) {
            return false;
        }
        if (task.isNasRemoteUploaded()) {
            return false;
        }
        return task.isUploadToNasAfterDownload() || nas.isAutoUploadAfterDownload();
    }

    private boolean maybeAutoUploadCompletedPayload(DownloadTask task,
                                                    File completedLocal,
                                                    DownloadControl control) throws IOException {
        if (!shouldAutoUploadToNas(task) || completedLocal == null || !completedLocal.exists()) {
            return false;
        }
        long localSize = completedLocal.isFile() ? completedLocal.length() : Math.max(0L, task.getTotalBytes());
        task.setTargetFilePath(completedLocal.getAbsolutePath());
        task.setDownloadedBytes(localSize);
        task.setTotalBytes(localSize);
        task.setDownloadPhaseCompleted(true);
        persistTasks();

        String baseRemoteDir = (task.getNasRemotePath() != null && !task.getNasRemotePath().trim().isEmpty())
                ? task.getNasRemotePath() : config.getNas().getDefaultRemoteDir();
        String remoteDir = config.getNas().isAutoRouteByFileType()
                ? NasRoutingRule.resolveDestinationDir(completedLocal, config.getNas().getRoutingRules(), baseRemoteDir)
                : baseRemoteDir;
        boolean deleteLocal = task.isDeleteLocalAfterNasUpload() || config.getNas().isDeleteLocalAfterUpload();
        performRemoteNasUpload(task, completedLocal, remoteDir, deleteLocal, control);
        return true;
    }

    private void performRemoteNasUpload(DownloadTask task,
                                        File localPayload,
                                        String remoteDir,
                                        boolean deleteLocalAfterUpload,
                                        DownloadControl control) throws IOException {
        long size = localPayload.isFile() ? localPayload.length() : Math.max(0L, task.getTotalBytes());
        task.setStatus(DownloadTask.Status.UPLOADING_TO_NAS);
        task.setNasTotalBytes(size);
        task.setNasTransferredBytes(0L);
        task.setSpeedBytesPerSec(0);
        task.setEtaSeconds(-1);
        task.setStageLabel("正在上传至群晖 NAS (" + remoteDir + ")...");
        persistTasks();
        fireTaskUpdated(task);

        SynologyFileStationClient.UploadResult uploaded = nasFileService.uploadPayload(
                config.getNas(),
                null,
                localPayload.toPath(),
                remoteDir,
                localPayload.getName(),
                config.getNas().getConflictPolicy(),
                control,
                (transferred, total, speed) -> {
                    task.setNasTransferredBytes(transferred);
                    if (total > 0L) {
                        task.setNasTotalBytes(total);
                    }
                    task.setSpeedBytesPerSec(speed);
                    if (speed > 0.0 && total > transferred) {
                        task.setEtaSeconds((long) ((total - transferred) / speed));
                    } else {
                        task.setEtaSeconds(0);
                    }
                    task.setStageLabel("上传 NAS 中 · " + FormatUtils.formatBytes(transferred)
                            + (total > 0L ? " / " + FormatUtils.formatBytes(total) : ""));
                    fireTaskUpdated(task);
                });

        // Only delete local file AFTER upload is verified complete and not skipped
        if (deleteLocalAfterUpload && !uploaded.isSkipped()) {
            NasStagingPipeline.deleteRecursivelyQuietly(localPayload.toPath());
        }

        long finalBytes = uploaded.getBytesUploaded() > 0L ? uploaded.getBytesUploaded() : size;
        task.setNasRemotePath(uploaded.getRemotePath());
        task.setNasRemoteUploaded(true);
        task.setNasTransferredBytes(finalBytes);
        task.setNasTotalBytes(finalBytes);
        task.setSpeedBytesPerSec(0);
        task.setEtaSeconds(0);
        task.setErrorMessage(null);
        task.setStatus(DownloadTask.Status.COMPLETED);
        task.setStageLabel(uploaded.isSkipped()
                ? "NAS 已存在同名文件（已跳过）"
                : ("已同步至 NAS: " + uploaded.getRemotePath()
                + (deleteLocalAfterUpload ? "（已清理本地）" : "")));
        persistTasks();
        fireTaskUpdated(task);
        fireLog("NAS 上传完成: " + uploaded.getRemotePath());

        // Best-effort Emby / Jellyfin / Plex media library refresh notification
        if (!uploaded.isSkipped()
                && config.getNas().getMediaServerType() != com.ytdl.nas.MediaLibraryNotifier.ServerType.NONE) {
            try {
                if (nasFileService.notifyMediaLibraryIfConfigured(config.getNas(), null)) {
                    fireLog("已通知 " + config.getNas().getMediaServerType().name() + " 自动刷新媒体库");
                }
            } catch (Exception ex) {
                fireLog("通知媒体库刷新失败（不影响上传结果）: " + ex.getMessage());
            }
        }
    }
}
