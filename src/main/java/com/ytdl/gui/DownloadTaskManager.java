package com.ytdl.gui;

import com.ytdl.DownloadService;
import com.ytdl.bilibili.BilibiliUrlParser;
import com.ytdl.bt.BtEngine;
import com.ytdl.bt.BtInputParser;
import com.ytdl.bt.BtProgress;
import com.ytdl.bt.TorrentMetadata;
import com.ytdl.download.DownloadCancelledException;
import com.ytdl.download.DownloadControl;
import com.ytdl.download.DownloadPausedException;
import com.ytdl.download.ProgressListener;
import com.ytdl.util.FormatUtils;
import com.ytdl.youtube.FormatSelector;
import com.ytdl.youtube.VideoInfo;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.OutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.Consumer;

/**
 * Coordinates concurrent video download tasks, real-time smoothed speed/ETA metrics,
 * pause/resume lifecycle, automatic stream URL refresh, and persistent task storage.
 */
public final class DownloadTaskManager {

    private static final long CACHED_INFO_MAX_AGE_MS = 25L * 60L * 1000L; // 25 minutes

    public interface TaskListener {
        void onTaskListChanged();

        void onTaskUpdated(DownloadTask task);

        void onLog(String message);
    }

    private final GuiConfig config;
    private final TaskStore taskStore;
    private final BtEngine btEngine;
    private final CopyOnWriteArrayList<DownloadTask> tasks = new CopyOnWriteArrayList<DownloadTask>();
    private final Map<String, Future<?>> runningFutures = new ConcurrentHashMap<String, Future<?>>();
    private final CopyOnWriteArrayList<TaskListener> listeners = new CopyOnWriteArrayList<TaskListener>();

    private volatile ExecutorService workerPool;
    private volatile int currentPoolSize;

    public DownloadTaskManager(GuiConfig config, TaskStore taskStore) {
        this.config = config;
        this.taskStore = taskStore != null ? taskStore : new TaskStore();
        this.btEngine = new BtEngine(config.getBt());
        this.currentPoolSize = config.getMaxConcurrentTasks();
        this.workerPool = createPool(currentPoolSize);
        List<DownloadTask> restored = this.taskStore.loadTasks();
        this.tasks.addAll(restored);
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
        int desired = config.getMaxConcurrentTasks();
        if (desired != currentPoolSize) {
            ExecutorService oldPool = workerPool;
            currentPoolSize = desired;
            workerPool = createPool(desired);
            oldPool.shutdown();
        }
    }

    public TorrentMetadata fetchBtMetadata(String rawInput) throws IOException {
        DownloadService svc = createService();
        return btEngine.fetchMetadata(rawInput, svc.getHttpHelper(), 45);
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
     */
    public DownloadTask enqueue(String url,
                                VideoInfo parsedInfo,
                                String quality,
                                String formatSpec,
                                String outputDir) {
        if (BtInputParser.isBtInput(url)) {
            return enqueueBt(url, null, null, outputDir);
        }
        String platform = BilibiliUrlParser.isBilibiliInput(url) ? "Bilibili" : "YouTube";
        String title = parsedInfo != null ? parsedInfo.getTitle() : url;
        String author = parsedInfo != null ? parsedInfo.getAuthor() : "";
        String dir = (outputDir != null && !outputDir.trim().isEmpty()) ? outputDir.trim() : config.getOutputDir();
        String formatSummary = (formatSpec != null && !formatSpec.trim().isEmpty())
                ? ("itag " + formatSpec.trim())
                : (quality != null ? quality : "best");

        DownloadTask task = new DownloadTask(url, title, author, platform, quality, formatSpec, formatSummary, dir, null);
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
            if (task.getStatus() == DownloadTask.Status.PAUSED) {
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
        if (task.isBtTask()) {
            BtEngine.cleanupStateDir(BtEngine.getTaskStateDir(task.getId()));
            if (deletePartialFiles && task.getTargetFilePath() != null && !task.getTargetFilePath().trim().isEmpty()) {
                BtEngine.deleteDownloadedTarget(new File(task.getTargetFilePath()));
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
            if (task.getStatus() == DownloadTask.Status.DOWNLOADING) {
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
        for (DownloadTask task : tasks) {
            if (task.isActive()) {
                task.getControl().pause();
            }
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
        if (task.isBtTask()) {
            executeBtTask(task);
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

            File targetFile;
            if (task.getTargetFilePath() != null && !task.getTargetFilePath().trim().isEmpty()) {
                targetFile = new File(task.getTargetFilePath());
            } else {
                targetFile = DownloadService.resolveOutputFile(
                        info, task.getOutputDir(), plan.getOutputExtension(), config.isOverwrite());
                task.setTargetFilePath(targetFile.getAbsolutePath());
                persistTasks();
            }

            long plannedVideoLen = plan.getPrimaryStream().getContentLength();
            long plannedAudioLen = plan.isMuxed() ? plan.getAudioStream().getContentLength() : 0L;
            long combinedTotal = (plannedVideoLen > 0 && (!plan.isMuxed() || plannedAudioLen > 0))
                    ? (plannedVideoLen + plannedAudioLen)
                    : -1L;
            if (combinedTotal > 0) {
                task.setTotalBytes(combinedTotal);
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
                    task.getOutputDir(),
                    task.getFormatSpec(),
                    task.getQuality(),
                    config.isOverwrite(),
                    progressListener,
                    control,
                    stageCallback
            );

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
            markPaused(task);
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

            task.setStatus(DownloadTask.Status.PARSING);
            task.setStageLabel("连接 DHT / Tracker 获取种子信息...");
            fireTaskUpdated(task);
            fireLog("启动 BT 任务 [" + task.getTitle() + "] · " + btEngine.getEffectiveNetworkSummary());

            DownloadService service = createService();
            File outputDir = new File(task.getOutputDir());
            File stateDir = BtEngine.getTaskStateDir(task.getId());
            Set<Integer> selectedFiles = null;
            if (task.getBtSelectedFiles() != null && !task.getBtSelectedFiles().trim().isEmpty()) {
                selectedFiles = BtInputParser.parseFileSelectionSpec(task.getBtSelectedFiles(), 0);
            }

            final boolean[] seededFlag = {false};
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
                            if (task.getTargetFilePath() == null || task.getTargetFilePath().trim().isEmpty()) {
                                task.setTargetFilePath(new File(outputDir, progress.getName()).getAbsolutePath());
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
                                task.setStageLabel(String.format(Locale.US, "限速做种中 · 分享率 %.2f", progress.getShareRatio()));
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
            if (task.getStatus() == DownloadTask.Status.SEEDING) {
                // User stopped seeding after download was already 100% finished
                task.setStatus(DownloadTask.Status.COMPLETED);
                task.setSpeedBytesPerSec(0);
                task.setUploadSpeedBytesPerSec(0);
                task.setEtaSeconds(0);
                task.setStageLabel(String.format(Locale.US, "下载完成（已停止做种 · 分享率 %.2f）", task.getShareRatio()));
                BtEngine.cleanupStateDir(BtEngine.getTaskStateDir(task.getId()));
                persistTasks();
                fireTaskUpdated(task);
                fireLog("已停止做种并标记完成: " + task.getTitle());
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
}
