package com.ytdl.bt;

import com.ytdl.download.DownloadCancelledException;
import com.ytdl.download.DownloadControl;
import com.ytdl.download.DownloadPausedException;
import com.ytdl.net.HttpHelper;
import org.libtorrent4j.AddTorrentParams;
import org.libtorrent4j.AlertListener;
import org.libtorrent4j.AnnounceEntry;
import org.libtorrent4j.ErrorCode;
import org.libtorrent4j.FileStorage;
import org.libtorrent4j.Priority;
import org.libtorrent4j.SessionHandle;
import org.libtorrent4j.SessionManager;
import org.libtorrent4j.SessionParams;
import org.libtorrent4j.SettingsPack;
import org.libtorrent4j.StorageMode;
import org.libtorrent4j.TorrentFlags;
import org.libtorrent4j.TorrentHandle;
import org.libtorrent4j.TorrentInfo;
import org.libtorrent4j.TorrentStatus;
import org.libtorrent4j.Vectors;
import org.libtorrent4j.alerts.Alert;
import org.libtorrent4j.alerts.AlertType;
import org.libtorrent4j.alerts.SaveResumeDataAlert;
import org.libtorrent4j.alerts.SaveResumeDataFailedAlert;
import org.libtorrent4j.swig.add_torrent_params;
import org.libtorrent4j.swig.byte_vector;
import org.libtorrent4j.swig.error_code;
import org.libtorrent4j.swig.libtorrent;
import org.libtorrent4j.swig.settings_pack;
import org.libtorrent4j.swig.torrent_flags_t;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

/**
 * Managed BitTorrent engine powered by {@code libtorrent4j} (libtorrent 2.x).
 *
 * <p>Lazily initializes its native {@link SessionManager} only when a BT parse or download
 * is requested, applies conservative upload-throttling and disk-protection settings, and
 * supports magnet resolution, selective file download, fast-resume persistence, and
 * optional ratio-capped seeding.
 */
public final class BtEngine {

    private static final int MAX_REMOTE_TORRENT_BYTES = 20 * 1024 * 1024; // 20 MB cap
    private static final int DEFAULT_MAGNET_TIMEOUT_SEC = 45;

    private final Object lifecycleLock = new Object();
    private volatile BtConfig config;
    private volatile SessionManager sessionManager;
    private volatile SessionHandle sessionHandle;
    private volatile boolean started = false;

    private final Map<String, CompletableFuture<byte[]>> pendingResumeSaves =
            new ConcurrentHashMap<String, CompletableFuture<byte[]>>();

    public BtEngine(BtConfig config) {
        this.config = config != null ? config.copy() : new BtConfig();
        this.config.normalize();
    }

    public BtConfig getConfig() {
        return config.copy();
    }

    /**
     * Updates engine settings live without tearing down active downloads.
     */
    public void applyConfig(BtConfig newConfig) {
        BtConfig normalized = newConfig != null ? newConfig.copy() : new BtConfig();
        normalized.normalize();
        this.config = normalized;
        synchronized (lifecycleLock) {
            if (started && sessionManager != null && sessionManager.isRunning()) {
                sessionManager.applySettings(buildSettingsPack(normalized));
                if (sessionHandle != null && sessionHandle.isValid()) {
                    for (TorrentHandle h : sessionHandle.torrents()) {
                        if (h != null && h.isValid()) {
                            applyPerTorrentLimits(h, normalized);
                        }
                    }
                }
            }
        }
    }

    public boolean isStarted() {
        return started && sessionManager != null && sessionManager.isRunning();
    }

    public String getEffectiveNetworkSummary() {
        if (config.getBtProxyUrl() != null && !config.getBtProxyUrl().trim().isEmpty()) {
            return "BT 代理 " + config.getBtProxyUrl().trim();
        }
        String physicalIp = BtNetworkHelper.detectPhysicalIpv4IfTunActive();
        if (physicalIp != null && !physicalIp.isEmpty()) {
            return "已自动绕过 TUN，直连物理网卡 " + physicalIp;
        }
        return "直连默认网卡 (0.0.0.0)";
    }

    /**
     * Ensures the native library is loaded and the libtorrent session is running.
     */
    public void ensureStarted() throws IOException {
        if (started && sessionManager != null && sessionManager.isRunning()) {
            return;
        }
        synchronized (lifecycleLock) {
            if (started && sessionManager != null && sessionManager.isRunning()) {
                return;
            }
            BtNativeLoader.ensureLoaded();
            SessionManager sm = new SessionManager();
            sm.addListener(new AlertListener() {
                @Override
                public int[] types() {
                    return new int[]{
                            AlertType.SAVE_RESUME_DATA.swig(),
                            AlertType.SAVE_RESUME_DATA_FAILED.swig()
                    };
                }

                @Override
                public void alert(Alert<?> alert) {
                    if (alert instanceof SaveResumeDataAlert) {
                        SaveResumeDataAlert a = (SaveResumeDataAlert) alert;
                        String hash = safeInfoHash(a.handle());
                        if (hash != null) {
                            CompletableFuture<byte[]> fut = pendingResumeSaves.remove(hash);
                            if (fut != null) {
                                try {
                                    byte[] buf = AddTorrentParams.writeResumeDataBuf(a.params());
                                    fut.complete(buf);
                                } catch (Exception ex) {
                                    fut.completeExceptionally(ex);
                                }
                            }
                        }
                    } else if (alert instanceof SaveResumeDataFailedAlert) {
                        SaveResumeDataFailedAlert a = (SaveResumeDataFailedAlert) alert;
                        String hash = safeInfoHash(a.handle());
                        if (hash != null) {
                            CompletableFuture<byte[]> fut = pendingResumeSaves.remove(hash);
                            if (fut != null) {
                                fut.complete(null);
                            }
                        }
                    }
                }
            });

            SettingsPack sp = buildSettingsPack(config);
            sm.start(new SessionParams(sp));
            this.sessionManager = sm;
            this.sessionHandle = new SessionHandle(sm.swig());
            this.started = true;
        }
    }

    /**
     * Shuts down the libtorrent session cleanly, flushing disk caches with a bounded wait
     * so stalled native DNS/tracker requests never block application exit.
     */
    public void shutdown() {
        final SessionManager smToStop;
        synchronized (lifecycleLock) {
            if (!started || sessionManager == null) {
                return;
            }
            try {
                if (sessionHandle != null && sessionHandle.isValid()) {
                    for (TorrentHandle h : sessionHandle.torrents()) {
                        try {
                            if (h != null && h.isValid()) {
                                h.pause();
                                h.flushCache();
                            }
                        } catch (Exception ignored) {
                        }
                    }
                }
            } catch (Exception ignored) {
            }
            smToStop = sessionManager;
            sessionManager = null;
            sessionHandle = null;
            started = false;
            pendingResumeSaves.clear();
        }

        if (smToStop != null) {
            Thread stopThread = new Thread(() -> {
                try {
                    smToStop.stop();
                } catch (Exception ignored) {
                }
            }, "ytdl-bt-stop");
            stopThread.setDaemon(true);
            stopThread.start();
            try {
                stopThread.join(1500L);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
    }

    /**
     * Fetches and parses {@link TorrentMetadata} from a local {@code .torrent} file,
     * a remote {@code .torrent} URL, a magnet link, or a bare InfoHash.
     */
    public TorrentMetadata fetchMetadata(String rawInput, HttpHelper httpHelper, int magnetTimeoutSec)
            throws IOException {
        BtInputParser.ParsedBtInput parsed = BtInputParser.parse(rawInput);
        BtNativeLoader.ensureLoaded();

        switch (parsed.getType()) {
            case LOCAL_TORRENT: {
                File file = new File(parsed.getNormalizedInput());
                if (!file.isFile()) {
                    throw new IOException("找不到本地种子文件: " + file.getAbsolutePath());
                }
                byte[] bytes = Files.readAllBytes(file.toPath());
                return parseTorrentBytes(bytes, null);
            }
            case REMOTE_TORRENT: {
                byte[] bytes = downloadRemoteTorrent(parsed.getNormalizedInput(), httpHelper);
                return parseTorrentBytes(bytes, null);
            }
            case MAGNET:
            case INFO_HASH: {
                String enrichedMagnet = appendTrackersToMagnet(parsed.getNormalizedInput(), config.resolveEffectiveTrackers());
                // Fast-path: try verified public .torrent cache mirrors via HTTP/proxy (< 1s)
                if (parsed.getInfoHash() != null && httpHelper != null) {
                    byte[] cached = tryFetchCachedTorrentByHash(parsed.getInfoHash(), httpHelper);
                    if (cached != null) {
                        return parseTorrentBytes(cached, enrichedMagnet);
                    }
                }
                ensureStarted();
                int timeout = magnetTimeoutSec > 0 ? magnetTimeoutSec : DEFAULT_MAGNET_TIMEOUT_SEC;
                File tmpDir = Files.createTempDirectory("ytdl-magnet-meta").toFile();
                try {
                    byte[] raw = sessionManager.fetchMagnet(enrichedMagnet, timeout, tmpDir);
                    if (raw == null || raw.length == 0) {
                        throw new IOException("拉取磁力元数据超时（" + timeout + "s），可能当前做种节点较少或 DHT 尚未就绪；你可以直接点击「立即下载」在队列中持续连接节点。");
                    }
                    return parseTorrentBytes(raw, enrichedMagnet);
                } finally {
                    deleteRecursivelyQuietly(tmpDir);
                }
            }
            default:
                throw new IllegalArgumentException("不支持的 BT 输入类型: " + rawInput);
        }
    }

    /**
     * Parses raw {@code .torrent} bytes into a {@link TorrentMetadata} model without needing an active session.
     */
    public static TorrentMetadata parseTorrentBytes(byte[] rawBytes, String magnetOverride) throws IOException {
        if (rawBytes == null || rawBytes.length == 0) {
            throw new IOException("种子文件内容为空");
        }
        BtNativeLoader.ensureLoaded();
        TorrentInfo ti;
        try {
            ti = TorrentInfo.bdecode(rawBytes);
        } catch (Exception e) {
            throw new IOException("解析 .torrent 元数据失败: " + e.getMessage(), e);
        }
        if (ti == null || !ti.isValid()) {
            throw new IOException("无效的 .torrent 种子数据");
        }
        return toMetadata(ti, rawBytes, magnetOverride);
    }

    /**
     * Downloads a BitTorrent resource synchronously on the calling worker thread, supporting
     * selective file download, pause/resume fast-resume persistence, conservative upload limits,
     * disk protection, and optional ratio-capped seeding.
     *
     * @return the downloaded root file (single-file torrent) or torrent directory (multi-file torrent)
     */
    public File download(String rawInput,
                         TorrentMetadata cachedMetadata,
                         File outputDir,
                         Set<Integer> selectedFileIndices,
                         File stateDir,
                         HttpHelper httpHelper,
                         BtProgressListener listener,
                         DownloadControl control) throws IOException {
        BtInputParser.ParsedBtInput parsed = BtInputParser.parse(rawInput);
        BtProgressListener cb = listener != null ? listener : BtProgressListener.NOOP;
        DownloadControl ctrl = control != null ? control : DownloadControl.NONE;
        BtConfig cfg = this.config.copy();

        if (ctrl.isCancelled()) {
            throw new DownloadCancelledException();
        }
        if (ctrl.isPaused()) {
            throw new DownloadPausedException();
        }

        if (outputDir == null) {
            outputDir = new File("downloads");
        }
        if (!outputDir.exists() && !outputDir.mkdirs()) {
            throw new IOException("无法创建下载目录: " + outputDir.getAbsolutePath());
        }
        if (stateDir != null && !stateDir.exists()) {
            stateDir.mkdirs();
        }

        ensureStarted();

        File resumeFile = stateDir != null ? new File(stateDir, "resume.dat") : null;
        File cachedTorrentFile = stateDir != null ? new File(stateDir, "meta.torrent") : null;

        // Cache raw torrent bytes if provided by preview/parse or remote/local file
        byte[] rawTorrentBytes = cachedMetadata != null ? cachedMetadata.getRawTorrentBytes() : null;
        if (rawTorrentBytes == null && cachedTorrentFile != null && cachedTorrentFile.isFile()) {
            try {
                rawTorrentBytes = Files.readAllBytes(cachedTorrentFile.toPath());
            } catch (IOException ignored) {
            }
        }
        if (rawTorrentBytes == null && parsed.getType() == BtInputParser.InputType.LOCAL_TORRENT) {
            File localFile = new File(parsed.getNormalizedInput());
            if (!localFile.isFile()) {
                throw new IOException("找不到本地种子文件: " + localFile.getAbsolutePath());
            }
            rawTorrentBytes = Files.readAllBytes(localFile.toPath());
        } else if (rawTorrentBytes == null && parsed.getType() == BtInputParser.InputType.REMOTE_TORRENT) {
            rawTorrentBytes = downloadRemoteTorrent(parsed.getNormalizedInput(), httpHelper);
        } else if (rawTorrentBytes == null
                && (parsed.getType() == BtInputParser.InputType.MAGNET || parsed.getType() == BtInputParser.InputType.INFO_HASH)
                && parsed.getInfoHash() != null
                && httpHelper != null) {
            // Fast-path: fetch verified .torrent metadata via HTTP cache so magnet resolves immediately
            // and brings along any original trackers embedded in the .torrent file!
            rawTorrentBytes = tryFetchCachedTorrentByHash(parsed.getInfoHash(), httpHelper);
        }
        if (rawTorrentBytes != null && cachedTorrentFile != null && !cachedTorrentFile.isFile()) {
            writeAtomicallyQuietly(cachedTorrentFile, rawTorrentBytes);
        }

        // Build AddTorrentParams (preferring fast-resume snapshot when available)
        AddTorrentParams params = null;
        boolean loadedFromResume = false;
        if (resumeFile != null && resumeFile.isFile() && resumeFile.length() > 0) {
            try {
                byte[] resumeBytes = Files.readAllBytes(resumeFile.toPath());
                byte_vector bv = Vectors.bytes2byte_vector(resumeBytes);
                error_code ec = new error_code();
                add_torrent_params swigAtp = libtorrent.read_resume_data_ex(bv, ec);
                if (ec.value() == 0 && swigAtp != null) {
                    params = new AddTorrentParams(swigAtp);
                    loadedFromResume = true;
                }
            } catch (Exception ignored) {
            }
        }

        TorrentInfo torrentInfo = null;
        if (rawTorrentBytes != null) {
            try {
                torrentInfo = TorrentInfo.bdecode(rawTorrentBytes);
            } catch (Exception e) {
                if (!loadedFromResume) {
                    throw new IOException("解析种子文件失败: " + e.getMessage(), e);
                }
            }
        }

        if (params == null) {
            if (torrentInfo != null && torrentInfo.isValid()) {
                params = new AddTorrentParams();
                params.setTorrentInfo(torrentInfo);
            } else {
                String magnetUri = appendTrackersToMagnet(parsed.getNormalizedInput(), cfg.resolveEffectiveTrackers());
                params = AddTorrentParams.parseMagnetUri(magnetUri);
            }
        } else if (torrentInfo != null && torrentInfo.isValid() && params.getTorrentInfo() == null) {
            params.setTorrentInfo(torrentInfo);
        }

        // Configure save path, sparse storage (disk protection!), and conservative upload/connection caps
        params.setSavePath(outputDir.getAbsolutePath());
        params.setStorageMode(cfg.isSparseAllocation()
                ? StorageMode.STORAGE_MODE_SPARSE
                : StorageMode.STORAGE_MODE_ALLOCATE);
        params.setMaxUploads(cfg.getMaxUploadSlots());
        params.setMaxConnections(Math.min(cfg.getMaxConnections(), 80));
        if (cfg.getMaxUploadRateKBps() > 0) {
            params.setUploadLimit(cfg.getMaxUploadRateKBps() * 1024);
        }
        if (cfg.getMaxDownloadRateKBps() > 0) {
            params.setDownloadLimit(cfg.getMaxDownloadRateKBps() * 1024);
        }

        // Clear PAUSED / AUTO_MANAGED so our explicit DownloadTaskManager owns lifecycle cleanly
        torrent_flags_t flags = params.getFlags();
        if (flags == null) {
            flags = new torrent_flags_t();
        }
        flags = flags.and_(TorrentFlags.PAUSED.inv());
        flags = flags.and_(TorrentFlags.AUTO_MANAGED.inv());
        params.setFlags(flags);

        // Apply selective file priorities up front when metadata is already known
        boolean prioritiesApplied = false;
        TorrentInfo effectiveInfo = params.getTorrentInfo();
        if (effectiveInfo != null && effectiveInfo.isValid()) {
            if (selectedFileIndices != null && !selectedFileIndices.isEmpty()) {
                params.filePriorities(buildPriorities(effectiveInfo.numFiles(), selectedFileIndices));
            }
            prioritiesApplied = true;
        }

        ErrorCode addEc = new ErrorCode(new error_code());
        TorrentHandle handle = sessionHandle.addTorrent(params, addEc);
        if (addEc.isError() || handle == null || !handle.isValid()) {
            throw new IOException("添加 BT 任务到引擎失败: " + (addEc.isError() ? addEc.getMessage() : "invalid handle"));
        }

        // Reinforce per-torrent limits & inject extra trackers for faster peer discovery
        applyPerTorrentLimits(handle, cfg);
        injectTrackersIfNeeded(handle, cfg);
        handle.resume();

        String fallbackName = parsed.getDisplayName() != null ? parsed.getDisplayName() : "BitTorrent";
        String infoHashHex = safeInfoHash(handle);
        long lastResumeAutoSaveMs = System.currentTimeMillis();
        boolean completedReached = false;
        boolean handleRemoved = false;

        try {
            while (true) {
                if (ctrl.isCancelled()) {
                    removeTorrentSafely(handle, false);
                    handleRemoved = true;
                    throw new DownloadCancelledException();
                }

                if (ctrl.isPaused()) {
                    pauseAndSaveResume(handle, resumeFile);
                    removeTorrentSafely(handle, false);
                    handleRemoved = true;
                    throw new DownloadPausedException();
                }

                if (!handle.isValid()) {
                    throw new IOException("BT 任务句柄已失效");
                }

                TorrentStatus st = handle.status();
                if (st.errorCode() != null && st.errorCode().isError()) {
                    throw new IOException("BT 下载出错: " + st.errorCode().getMessage());
                }

                // Late-apply selective file priorities as soon as magnet metadata arrives
                if (!prioritiesApplied && st.hasMetadata()) {
                    TorrentInfo resolvedInfo = handle.torrentFile();
                    if (resolvedInfo != null && resolvedInfo.isValid()) {
                        if (selectedFileIndices != null && !selectedFileIndices.isEmpty()) {
                            handle.prioritizeFiles(buildPriorities(resolvedInfo.numFiles(), selectedFileIndices));
                        }
                        prioritiesApplied = true;
                    }
                }

                String currentName = (st.name() != null && !st.name().trim().isEmpty())
                        ? st.name().trim() : fallbackName;
                if (infoHashHex == null || infoHashHex.isEmpty()) {
                    infoHashHex = safeInfoHash(handle);
                }

                long totalWanted = st.totalWanted();
                long totalWantedDone = st.totalWantedDone();
                long totalUploaded = st.allTimeUpload() > 0 ? st.allTimeUpload() : st.totalPayloadUpload();
                long totalDownloaded = Math.max(totalWantedDone, st.allTimeDownload());
                double shareRatio = totalDownloaded > 0
                        ? ((double) totalUploaded / (double) totalDownloaded)
                        : 0.0;

                TorrentStatus.State ltState = st.state();
                boolean isDone = st.hasMetadata()
                        && totalWanted > 0
                        && (totalWantedDone >= totalWanted || st.isFinished() || st.isSeeding()
                        || ltState == TorrentStatus.State.FINISHED || ltState == TorrentStatus.State.SEEDING);

                // Refresh live config for seeding policy (allows user to toggle in Settings mid-download)
                BtConfig liveCfg = this.config;

                BtProgress.State mappedState;
                if (!st.hasMetadata() || ltState == TorrentStatus.State.DOWNLOADING_METADATA) {
                    mappedState = BtProgress.State.METADATA;
                } else if (ltState == TorrentStatus.State.CHECKING_FILES
                        || ltState == TorrentStatus.State.CHECKING_RESUME_DATA) {
                    mappedState = BtProgress.State.CHECKING;
                } else if (isDone) {
                    mappedState = liveCfg.isSeedAfterComplete() ? BtProgress.State.SEEDING : BtProgress.State.FINISHED;
                } else {
                    mappedState = BtProgress.State.DOWNLOADING;
                }

                double progress = totalWanted > 0
                        ? Math.max(0.0, Math.min(1.0, (double) totalWantedDone / (double) totalWanted))
                        : st.progress();

                long dhtNodes = (sessionManager != null && sessionManager.isRunning()) ? sessionManager.dhtNodes() : 0L;
                cb.onProgress(new BtProgress(
                        mappedState,
                        currentName,
                        infoHashHex,
                        totalWantedDone,
                        totalWanted > 0 ? totalWanted : -1L,
                        st.downloadPayloadRate(),
                        st.uploadPayloadRate(),
                        totalUploaded,
                        shareRatio,
                        st.numPeers(),
                        st.numSeeds(),
                        st.listPeers(),
                        dhtNodes,
                        progress,
                        null
                ));

                if (isDone) {
                    completedReached = true;
                    if (!liveCfg.isSeedAfterComplete()) {
                        // Stop uploading immediately and flush disk cache!
                        handle.pause();
                        handle.flushCache();
                        File resultPath = resolveOutputLocation(handle, outputDir, currentName);
                        removeTorrentSafely(handle, false);
                        handleRemoved = true;
                        return resultPath;
                    } else {
                        // Seeding enabled: check share-ratio guardrail
                        double ratioCap = liveCfg.getSeedRatioLimit();
                        if (ratioCap > 0.0 && shareRatio >= ratioCap) {
                            handle.pause();
                            handle.flushCache();
                            File resultPath = resolveOutputLocation(handle, outputDir, currentName);
                            removeTorrentSafely(handle, false);
                            handleRemoved = true;
                            return resultPath;
                        }
                    }
                }

                // Periodically checkpoint resume data every 45s (gentle on disk!)
                long now = System.currentTimeMillis();
                if (resumeFile != null && st.hasMetadata() && (now - lastResumeAutoSaveMs) >= 45_000L) {
                    saveResumeSnapshot(handle, resumeFile, false);
                    lastResumeAutoSaveMs = now;
                }

                try {
                    Thread.sleep(350);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    if (ctrl.isCancelled()) {
                        removeTorrentSafely(handle, false);
                        handleRemoved = true;
                        throw new DownloadCancelledException();
                    }
                    if (completedReached) {
                        handle.pause();
                        handle.flushCache();
                        File resultPath = resolveOutputLocation(handle, outputDir, currentName);
                        removeTorrentSafely(handle, false);
                        handleRemoved = true;
                        return resultPath;
                    }
                    pauseAndSaveResume(handle, resumeFile);
                    removeTorrentSafely(handle, false);
                    handleRemoved = true;
                    throw new DownloadPausedException();
                }
            }
        } finally {
            if (!handleRemoved && handle != null && handle.isValid()) {
                removeTorrentSafely(handle, false);
            }
        }
    }

    /**
     * Deletes a task's internal BT resume/metadata state directory under {@code ~/.ytdl/bt_state/}.
     */
    public static void cleanupStateDir(File stateDir) {
        deleteRecursivelyQuietly(stateDir);
    }

    /**
     * Returns the default per-task BT state directory {@code ~/.ytdl/bt_state/<taskId>}.
     */
    public static File getTaskStateDir(String taskId) {
        String home = System.getProperty("user.home", ".");
        return new File(new File(new File(home, ".ytdl"), "bt_state"), taskId);
    }

    /**
     * Deletes downloaded torrent files/directory on disk when the user explicitly requests data removal.
     */
    public static void deleteDownloadedTarget(File targetPath) {
        if (targetPath == null || !targetPath.exists()) {
            return;
        }
        deleteRecursivelyQuietly(targetPath);
    }

    private void pauseAndSaveResume(TorrentHandle handle, File resumeFile) {
        try {
            if (handle != null && handle.isValid()) {
                handle.pause();
                handle.flushCache();
                if (resumeFile != null) {
                    saveResumeSnapshot(handle, resumeFile, true);
                }
            }
        } catch (Exception ignored) {
        }
    }

    private void saveResumeSnapshot(TorrentHandle handle, File resumeFile, boolean flushDisk) {
        if (handle == null || !handle.isValid() || resumeFile == null) {
            return;
        }
        String hash = safeInfoHash(handle);
        if (hash == null || hash.isEmpty()) {
            return;
        }
        CompletableFuture<byte[]> future = new CompletableFuture<byte[]>();
        pendingResumeSaves.put(hash, future);
        try {
            if (flushDisk) {
                handle.saveResumeData(TorrentHandle.SAVE_INFO_DICT.or_(TorrentHandle.FLUSH_DISK_CACHE));
            } else {
                handle.saveResumeData(TorrentHandle.SAVE_INFO_DICT);
            }
            byte[] data = future.get(3, TimeUnit.SECONDS);
            if (data != null && data.length > 0) {
                writeAtomicallyQuietly(resumeFile, data);
            }
        } catch (Exception ignored) {
            pendingResumeSaves.remove(hash);
        }
    }

    private void removeTorrentSafely(TorrentHandle handle, boolean deleteFiles) {
        try {
            if (handle != null && handle.isValid() && sessionManager != null && sessionManager.isRunning()) {
                if (deleteFiles) {
                    sessionManager.remove(handle, SessionHandle.DELETE_FILES);
                } else {
                    sessionManager.remove(handle);
                }
            }
        } catch (Exception ignored) {
        }
    }

    private File resolveOutputLocation(TorrentHandle handle, File outputDir, String fallbackName) {
        try {
            TorrentInfo ti = handle.torrentFile();
            if (ti != null && ti.isValid()) {
                String name = ti.name();
                if (name != null && !name.trim().isEmpty()) {
                    File candidate = new File(outputDir, name.trim());
                    if (candidate.exists()) {
                        return candidate;
                    }
                }
                FileStorage fs = ti.files();
                if (fs != null && fs.numFiles() == 1) {
                    File single = new File(outputDir, fs.filePath(0));
                    if (single.exists()) {
                        return single;
                    }
                }
            }
        } catch (Exception ignored) {
        }
        File fallback = new File(outputDir, fallbackName);
        return fallback.exists() ? fallback : outputDir;
    }

    private static Priority[] buildPriorities(int numFiles, Set<Integer> selectedIndices) {
        Priority[] priorities = new Priority[numFiles];
        for (int i = 0; i < numFiles; i++) {
            priorities[i] = selectedIndices.contains(i) ? Priority.DEFAULT : Priority.IGNORE;
        }
        return priorities;
    }

    private static void applyPerTorrentLimits(TorrentHandle handle, BtConfig cfg) {
        try {
            if (cfg.getMaxUploadRateKBps() > 0) {
                handle.setUploadLimit(cfg.getMaxUploadRateKBps() * 1024);
            } else {
                handle.setUploadLimit(-1);
            }
            if (cfg.getMaxDownloadRateKBps() > 0) {
                handle.setDownloadLimit(cfg.getMaxDownloadRateKBps() * 1024);
            } else {
                handle.setDownloadLimit(-1);
            }
        } catch (Exception ignored) {
        }
    }

    private static void injectTrackersIfNeeded(TorrentHandle handle, BtConfig cfg) {
        try {
            TorrentInfo ti = handle.torrentFile();
            if (ti != null && ti.isValid() && ti.isPrivate()) {
                // Respect private torrent flag: never inject public trackers into private tracker torrents
                return;
            }
            List<String> trackers = cfg.resolveEffectiveTrackers();
            if (trackers.isEmpty()) {
                return;
            }
            List<AnnounceEntry> existing = handle.trackers();
            Set<String> existingUrls = new java.util.HashSet<String>();
            if (existing != null) {
                for (AnnounceEntry e : existing) {
                    if (e != null && e.url() != null) {
                        existingUrls.add(e.url().trim());
                    }
                }
            }
            for (String url : trackers) {
                if (!existingUrls.contains(url)) {
                    handle.addTracker(new AnnounceEntry(url));
                }
            }
        } catch (Exception ignored) {
        }
    }

    /**
     * Builds a libtorrent {@link SettingsPack} configured with conservative upload rate limiting,
     * bounded upload slots/connections, and SSD-friendly disk I/O protection.
     */
    static SettingsPack buildSettingsPack(BtConfig cfg) {
        SettingsPack pack = new SettingsPack();

        // 1. Bandwidth & upload protection
        pack.downloadRateLimit(cfg.getMaxDownloadRateKBps() > 0 ? cfg.getMaxDownloadRateKBps() * 1024 : 0);
        pack.uploadRateLimit(cfg.getMaxUploadRateKBps() > 0 ? cfg.getMaxUploadRateKBps() * 1024 : 0);
        pack.setBoolean(settings_pack.bool_types.rate_limit_ip_overhead.swigValue(), true);
        pack.setInteger(settings_pack.int_types.unchoke_slots_limit.swigValue(), cfg.getMaxUploadSlots());
        pack.connectionsLimit(cfg.getMaxConnections());

        // 2. Disk protection (coalesced OS page cache, bounded write queue, gentle AIO/hashing threads)
        pack.maxQueuedDiskBytes(cfg.getMaxQueuedDiskBytesMB() * 1024 * 1024);
        pack.setInteger(settings_pack.int_types.aio_threads.swigValue(), cfg.getDiskIoThreads());
        pack.setInteger(settings_pack.int_types.hashing_threads.swigValue(), 1);
        pack.setInteger(settings_pack.int_types.file_pool_size.swigValue(), 40);
        pack.setInteger(settings_pack.int_types.checking_mem_usage.swigValue(), 32);
        int ioMode = cfg.isEnableOsCache()
                ? settings_pack.io_buffer_mode_t.enable_os_cache.swigValue()
                : settings_pack.io_buffer_mode_t.disable_os_cache.swigValue();
        pack.setInteger(settings_pack.int_types.disk_io_read_mode.swigValue(), ioMode);
        pack.setInteger(settings_pack.int_types.disk_io_write_mode.swigValue(), ioMode);

        // 3. Discovery, parallel tracker announces & networking
        // Announce to ALL trackers & tiers simultaneously (HTTP/HTTPS TCP + UDP) so magnet metadata
        // resolves quickly even when UDP trackers are blocked by firewalls or TUN/Fake-IP VPNs.
        pack.setBoolean(settings_pack.bool_types.announce_to_all_trackers.swigValue(), true);
        pack.setBoolean(settings_pack.bool_types.announce_to_all_tiers.swigValue(), true);
        pack.setBoolean(settings_pack.bool_types.prefer_udp_trackers.swigValue(), false);
        pack.setBoolean(settings_pack.bool_types.validate_https_trackers.swigValue(), false);
        pack.setInteger(settings_pack.int_types.connection_speed.swigValue(), 40);
        pack.setInteger(settings_pack.int_types.torrent_connect_boost.swigValue(), 40);
        pack.setInteger(settings_pack.int_types.peer_connect_timeout.swigValue(), 7);

        pack.setEnableDht(cfg.isEnableDht());
        pack.setDhtBootstrapNodes(BtConfig.DEFAULT_DHT_BOOTSTRAP_NODES);
        pack.setEnableLsd(cfg.isEnableLsd());
        pack.setBoolean(settings_pack.bool_types.enable_upnp.swigValue(), true);
        pack.setBoolean(settings_pack.bool_types.enable_natpmp.swigValue(), true);
        pack.setBoolean(settings_pack.bool_types.enable_incoming_utp.swigValue(), true);
        pack.setBoolean(settings_pack.bool_types.enable_outgoing_utp.swigValue(), true);

        // When no dedicated BT proxy is configured and a VPN/TUN virtual adapter (e.g. Clash tun0)
        // is active, bind listen & outgoing sockets to the physical LAN/WLAN IPv4 so BT P2P traffic
        // goes directly over local broadband instead of getting blocked by the VPN node.
        String bindIp = "0.0.0.0";
        if (cfg.getBtProxyUrl() == null || cfg.getBtProxyUrl().trim().isEmpty()) {
            String physicalIp = BtNetworkHelper.detectPhysicalIpv4IfTunActive();
            if (physicalIp != null && !physicalIp.isEmpty()) {
                bindIp = physicalIp;
                pack.setString(settings_pack.string_types.outgoing_interfaces.swigValue(), physicalIp);
            }
        }
        pack.listenInterfaces(bindIp + ":" + cfg.getListenPort());
        pack.setString(settings_pack.string_types.user_agent.swigValue(), "YTDL-Studio/1.2");

        // 4. Dedicated BT proxy (defaults to direct so YouTube's Windows HTTP proxy never breaks P2P)
        configureProxy(pack, cfg.getBtProxyUrl());

        return pack;
    }

    private static void configureProxy(SettingsPack pack, String proxyUrl) {
        if (proxyUrl == null || proxyUrl.trim().isEmpty()) {
            pack.setInteger(settings_pack.int_types.proxy_type.swigValue(),
                    settings_pack.proxy_type_t.none.swigValue());
            return;
        }
        String normalized = proxyUrl.contains("://") ? proxyUrl.trim() : ("socks5://" + proxyUrl.trim());
        URI uri = URI.create(normalized);
        String scheme = uri.getScheme() != null ? uri.getScheme().toLowerCase(Locale.ROOT) : "socks5";
        String host = uri.getHost();
        int port = uri.getPort();
        if (host == null || host.isEmpty() || port <= 0 || port > 65535) {
            throw new IllegalArgumentException("无效的 BT 代理地址: " + proxyUrl + "（示例: socks5://127.0.0.1:7897）");
        }

        String user = "";
        String pass = "";
        boolean hasAuth = false;
        if (uri.getUserInfo() != null && !uri.getUserInfo().isEmpty()) {
            hasAuth = true;
            int colon = uri.getUserInfo().indexOf(':');
            if (colon >= 0) {
                user = uri.getUserInfo().substring(0, colon);
                pass = uri.getUserInfo().substring(colon + 1);
            } else {
                user = uri.getUserInfo();
            }
        }

        int proxyType;
        if ("socks5".equals(scheme) || "socks".equals(scheme)) {
            proxyType = hasAuth
                    ? settings_pack.proxy_type_t.socks5_pw.swigValue()
                    : settings_pack.proxy_type_t.socks5.swigValue();
        } else if ("socks4".equals(scheme)) {
            proxyType = settings_pack.proxy_type_t.socks4.swigValue();
        } else if ("http".equals(scheme) || "https".equals(scheme)) {
            proxyType = hasAuth
                    ? settings_pack.proxy_type_t.http_pw.swigValue()
                    : settings_pack.proxy_type_t.http.swigValue();
        } else {
            throw new IllegalArgumentException("不支持的 BT 代理协议: " + scheme + "（支持 socks5 / http）");
        }

        pack.setInteger(settings_pack.int_types.proxy_type.swigValue(), proxyType);
        pack.setString(settings_pack.string_types.proxy_hostname.swigValue(), host);
        pack.setInteger(settings_pack.int_types.proxy_port.swigValue(), port);
        if (hasAuth) {
            pack.setString(settings_pack.string_types.proxy_username.swigValue(), user);
            pack.setString(settings_pack.string_types.proxy_password.swigValue(), pass);
        }
        pack.setBoolean(settings_pack.bool_types.proxy_hostnames.swigValue(), true);
        pack.setBoolean(settings_pack.bool_types.proxy_peer_connections.swigValue(), true);
        pack.setBoolean(settings_pack.bool_types.proxy_tracker_connections.swigValue(), true);
    }

    private static TorrentMetadata toMetadata(TorrentInfo ti, byte[] rawBytes, String magnetOverride) {
        FileStorage fs = ti.files();
        List<TorrentFileItem> items = new ArrayList<TorrentFileItem>();
        int count = fs != null ? fs.numFiles() : 0;
        for (int i = 0; i < count; i++) {
            items.add(new TorrentFileItem(i, fs.filePath(i), fs.fileSize(i), fs.padFileAt(i)));
        }
        String hashHex = ti.infoHash() != null ? ti.infoHash().toHex().toLowerCase(Locale.ROOT) : "";
        String magnet = magnetOverride;
        if (magnet == null || magnet.isEmpty()) {
            magnet = "magnet:?xt=urn:btih:" + hashHex
                    + "&dn=" + URLEncoder.encode(ti.name() != null ? ti.name() : hashHex, StandardCharsets.UTF_8);
        }
        return new TorrentMetadata(
                ti.name(),
                hashHex,
                ti.totalSize(),
                ti.pieceLength(),
                ti.numPieces(),
                ti.isPrivate(),
                items,
                rawBytes,
                magnet
        );
    }

    /**
     * Attempts to quickly resolve a 40-char SHA-1 infoHash from public .torrent cache mirrors
     * over HTTP (reusing the global proxy), strictly verifying that the decoded TorrentInfo matches
     * the requested infoHash before accepting it. Returns {@code null} on cache miss or error.
     */
    static byte[] tryFetchCachedTorrentByHash(String infoHashHex, HttpHelper httpHelper) {
        if (infoHashHex == null || infoHashHex.length() != 40 || httpHelper == null) {
            return null;
        }
        String upper = infoHashHex.toUpperCase(Locale.ROOT);
        String[] mirrorUrls = {
                "https://itorrents.org/torrent/" + upper + ".torrent",
                "https://btcache.me/torrent/" + upper
        };
        HttpHelper fastHttp = new HttpHelper(httpHelper.getProxyConfig(), 3500, 5000);
        for (String url : mirrorUrls) {
            try {
                byte[] bytes = downloadRemoteTorrent(url, fastHttp);
                if (bytes == null || bytes.length < 20 || bytes[0] != 'd') {
                    continue;
                }
                BtNativeLoader.ensureLoaded();
                TorrentInfo ti = TorrentInfo.bdecode(bytes);
                if (ti != null && ti.isValid() && ti.infoHash() != null
                        && infoHashHex.equalsIgnoreCase(ti.infoHash().toHex())) {
                    return bytes;
                }
            } catch (Exception ignored) {
            }
        }
        return null;
    }

    private static byte[] downloadRemoteTorrent(String url, HttpHelper httpHelper) throws IOException {
        if (httpHelper == null) {
            throw new IOException("无法下载远程 .torrent 文件：缺少 HTTP 客户端");
        }
        HttpURLConnection conn = httpHelper.openGet(url, Collections.singletonMap("User-Agent", "YTDL-Studio/1.2"));
        try {
            int status = conn.getResponseCode();
            if (status < 200 || status >= 300) {
                throw new IOException("下载远程 .torrent 失败，HTTP 状态码: " + status);
            }
            try (InputStream is = conn.getInputStream()) {
                ByteArrayOutputStream baos = new ByteArrayOutputStream();
                byte[] buf = new byte[8192];
                int n;
                int total = 0;
                while ((n = is.read(buf)) != -1) {
                    total += n;
                    if (total > MAX_REMOTE_TORRENT_BYTES) {
                        throw new IOException("远程 .torrent 文件超过 20 MB 限制，已中止下载");
                    }
                    baos.write(buf, 0, n);
                }
                return baos.toByteArray();
            }
        } finally {
            conn.disconnect();
        }
    }

    public static String appendTrackersToMagnet(String magnetUri, List<String> trackers) {
        if (magnetUri == null || trackers == null || trackers.isEmpty()) {
            return magnetUri;
        }
        StringBuilder sb = new StringBuilder(magnetUri);
        for (String tracker : trackers) {
            if (tracker == null || tracker.trim().isEmpty()) {
                continue;
            }
            String encoded = URLEncoder.encode(tracker.trim(), StandardCharsets.UTF_8);
            if (!magnetUri.contains(encoded) && !magnetUri.contains(tracker.trim())) {
                sb.append("&tr=").append(encoded);
            }
        }
        return sb.toString();
    }

    private static String safeInfoHash(TorrentHandle handle) {
        try {
            if (handle != null && handle.isValid() && handle.infoHash() != null) {
                return handle.infoHash().toHex().toLowerCase(Locale.ROOT);
            }
        } catch (Exception ignored) {
        }
        return null;
    }

    private static void writeAtomicallyQuietly(File target, byte[] data) {
        try {
            File parent = target.getAbsoluteFile().getParentFile();
            if (parent != null && !parent.exists()) {
                parent.mkdirs();
            }
            File tmp = new File(target.getAbsolutePath() + ".tmp");
            Files.write(tmp.toPath(), data);
            try {
                Files.move(tmp.toPath(), target.toPath(),
                        StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (IOException e) {
                Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException ignored) {
        }
    }

    private static void deleteRecursivelyQuietly(File file) {
        if (file == null || !file.exists()) {
            return;
        }
        if (file.isDirectory()) {
            File[] children = file.listFiles();
            if (children != null) {
                for (File child : children) {
                    deleteRecursivelyQuietly(child);
                }
            }
        }
        file.delete();
    }
}
