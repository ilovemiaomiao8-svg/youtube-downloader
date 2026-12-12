package com.ytdl.bt;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * BitTorrent engine configuration with conservative upload-throttling and disk-protection defaults.
 *
 * <p>Default safeguards:
 * <ul>
 *   <li>Upload rate cap: 512 KB/s (never saturates uplink by default)</li>
 *   <li>Upload slots: 4 per torrent / global cap</li>
 *   <li>Global peer connections limit: 120</li>
 *   <li>Disk write queue limit: 16 MB + 2 AIO threads + 1 hashing thread + bounded file pool (40)</li>
 *   <li>Sparse file allocation + OS page cache read/write coalescing to minimize SSD wear</li>
 *   <li>Stop seeding upon completion by default (optional seeding with share-ratio guardrail)</li>
 *   <li>Direct P2P networking by default (isolated from YouTube's auto-detected HTTP system proxy)</li>
 * </ul>
 */
public final class BtConfig {

    public static final int DEFAULT_LISTEN_PORT = 6881;
    public static final int DEFAULT_MAX_DOWNLOAD_RATE_KBPS = 0;      // 0 = unlimited
    public static final int DEFAULT_MAX_UPLOAD_RATE_KBPS = 512;      // Conservative 512 KB/s upload cap
    public static final int DEFAULT_MAX_UPLOAD_SLOTS = 4;            // Conservative upload slots
    public static final int DEFAULT_MAX_CONNECTIONS = 120;           // Global peer connection cap
    public static final int DEFAULT_MAX_QUEUED_DISK_MB = 16;         // 16 MB max queued disk writes
    public static final int DEFAULT_DISK_IO_THREADS = 2;             // Conservative AIO thread count
    public static final double DEFAULT_SEED_RATIO_LIMIT = 1.0;

    /**
     * DHT bootstrap nodes combining hostnames and direct public IPs so DHT still bootstraps
     * reliably when Fake-IP DNS (e.g. Clash/Mihomo TUN 198.18.0.0/15) intercepts domain UDP lookups.
     */
    public static final String DEFAULT_DHT_BOOTSTRAP_NODES =
            "router.bittorrent.com:6881,"
                    + "dht.transmissionbt.com:6881,"
                    + "router.utorrent.com:6881,"
                    + "dht.aelitis.com:6881,"
                    + "87.98.162.88:6881,"
                    + "67.215.246.10:6881,"
                    + "82.221.103.244:6881,"
                    + "212.129.33.59:6881";

    /**
     * Curated reliable public trackers (HTTP/HTTPS TCP trackers + UDP trackers) used to accelerate
     * magnet metadata resolution and peer discovery across both direct and TUN/proxy networks.
     */
    public static final List<String> DEFAULT_PUBLIC_TRACKERS = Collections.unmodifiableList(Arrays.asList(
            "http://tracker.opentrackr.org:1337/announce",
            "http://tracker.renfei.net:8080/announce",
            "http://tracker.mywaifu.best:6969/announce",
            "http://t.nyaatracker.com:80/announce",
            "http://tracker.bt4g.com:2095/announce",
            "https://tracker.tamersunion.org:443/announce",
            "https://tracker.loligirl.cn:443/announce",
            "http://open.tracker.cl:1337/announce",
            "udp://tracker.opentrackr.org:1337/announce",
            "udp://open.stealth.si:80/announce",
            "udp://tracker.torrent.eu.org:451/announce",
            "udp://exodus.desync.com:6969/announce",
            "udp://tracker.openbittorrent.com:6969/announce",
            "udp://open.demonii.com:1337/announce",
            "udp://explodie.org:6969/announce"
    ));

    private int listenPort = DEFAULT_LISTEN_PORT;
    private boolean enableDht = true;
    private boolean enableLsd = true;
    private int maxDownloadRateKBps = DEFAULT_MAX_DOWNLOAD_RATE_KBPS;
    private int maxUploadRateKBps = DEFAULT_MAX_UPLOAD_RATE_KBPS;
    private int maxUploadSlots = DEFAULT_MAX_UPLOAD_SLOTS;
    private int maxConnections = DEFAULT_MAX_CONNECTIONS;
    private int maxQueuedDiskBytesMB = DEFAULT_MAX_QUEUED_DISK_MB;
    private int diskIoThreads = DEFAULT_DISK_IO_THREADS;
    private boolean sparseAllocation = true;
    private boolean enableOsCache = true;
    private boolean seedAfterComplete = false;
    private double seedRatioLimit = DEFAULT_SEED_RATIO_LIMIT;
    private String btProxyUrl = "";
    private boolean useDefaultTrackers = true;
    private String extraTrackers = "";
    private boolean autoUpdateTrackers = true;
    private String trackerListUrls = TrackerListUpdater.DEFAULT_TRACKER_URLS_TEXT;
    private long lastTrackersUpdatedEpochMs = 0L;

    public BtConfig() {
    }

    public BtConfig copy() {
        BtConfig c = new BtConfig();
        c.listenPort = this.listenPort;
        c.enableDht = this.enableDht;
        c.enableLsd = this.enableLsd;
        c.maxDownloadRateKBps = this.maxDownloadRateKBps;
        c.maxUploadRateKBps = this.maxUploadRateKBps;
        c.maxUploadSlots = this.maxUploadSlots;
        c.maxConnections = this.maxConnections;
        c.maxQueuedDiskBytesMB = this.maxQueuedDiskBytesMB;
        c.diskIoThreads = this.diskIoThreads;
        c.sparseAllocation = this.sparseAllocation;
        c.enableOsCache = this.enableOsCache;
        c.seedAfterComplete = this.seedAfterComplete;
        c.seedRatioLimit = this.seedRatioLimit;
        c.btProxyUrl = this.btProxyUrl;
        c.useDefaultTrackers = this.useDefaultTrackers;
        c.extraTrackers = this.extraTrackers;
        c.autoUpdateTrackers = this.autoUpdateTrackers;
        c.trackerListUrls = this.trackerListUrls;
        c.lastTrackersUpdatedEpochMs = this.lastTrackersUpdatedEpochMs;
        c.normalize();
        return c;
    }

    public void normalize() {
        if (listenPort < 0 || listenPort > 65535) {
            listenPort = DEFAULT_LISTEN_PORT;
        }
        if (maxDownloadRateKBps < 0) {
            maxDownloadRateKBps = 0;
        }
        if (maxUploadRateKBps < 0) {
            maxUploadRateKBps = DEFAULT_MAX_UPLOAD_RATE_KBPS;
        }
        maxUploadSlots = Math.max(1, Math.min(maxUploadSlots, 32));
        maxConnections = Math.max(10, Math.min(maxConnections, 500));
        maxQueuedDiskBytesMB = Math.max(4, Math.min(maxQueuedDiskBytesMB, 256));
        diskIoThreads = Math.max(1, Math.min(diskIoThreads, 8));
        if (seedRatioLimit < 0.0 || Double.isNaN(seedRatioLimit) || Double.isInfinite(seedRatioLimit)) {
            seedRatioLimit = DEFAULT_SEED_RATIO_LIMIT;
        }
        if (btProxyUrl == null) {
            btProxyUrl = "";
        } else {
            btProxyUrl = btProxyUrl.trim();
        }
        if (extraTrackers == null) {
            extraTrackers = "";
        }
        if (trackerListUrls == null || trackerListUrls.trim().isEmpty()) {
            trackerListUrls = TrackerListUpdater.DEFAULT_TRACKER_URLS_TEXT;
        }
        if (lastTrackersUpdatedEpochMs < 0L) {
            lastTrackersUpdatedEpochMs = 0L;
        }
    }

    /**
     * Builds the effective deduplicated tracker list combining user trackers, cached auto-updated
     * public trackers, and (optionally) built-in default public trackers.
     */
    public List<String> resolveEffectiveTrackers() {
        return resolveEffectiveTrackers(TrackerListUpdater.getDefaultCacheFile());
    }

    /**
     * Builds the effective deduplicated tracker list using an explicit cache file path.
     */
    public List<String> resolveEffectiveTrackers(java.nio.file.Path cacheFile) {
        Set<String> trackers = new LinkedHashSet<String>();
        if (extraTrackers != null && !extraTrackers.trim().isEmpty()) {
            String[] lines = extraTrackers.split("[\\r\\n,;]+");
            for (String line : lines) {
                String t = line.trim();
                if (t.startsWith("udp://") || t.startsWith("http://") || t.startsWith("https://")) {
                    trackers.add(t);
                }
            }
        }
        if (useDefaultTrackers) {
            trackers.addAll(TrackerListUpdater.loadCachedTrackers(cacheFile));
            trackers.addAll(DEFAULT_PUBLIC_TRACKERS);
        }
        return new ArrayList<String>(trackers);
    }

    /**
     * Parses a CLI speed specification like {@code "512K"}, {@code "2M"}, {@code "1024"} (KB/s), or {@code "0"} (unlimited).
     * Returns speed in KB/s.
     */
    public static int parseRateLimitKBps(String raw) {
        if (raw == null || raw.trim().isEmpty()) {
            throw new IllegalArgumentException("限速值不能为空");
        }
        String s = raw.trim().toUpperCase(Locale.ROOT);
        if ("0".equals(s) || "UNLIMITED".equals(s) || "NONE".equals(s)) {
            return 0;
        }
        if (s.endsWith("/S")) {
            s = s.substring(0, s.length() - 2).trim();
        }
        if (s.endsWith("B")) {
            s = s.substring(0, s.length() - 1).trim();
        }
        double multiplierKB = 1.0;
        if (s.endsWith("M")) {
            multiplierKB = 1024.0;
            s = s.substring(0, s.length() - 1).trim();
        } else if (s.endsWith("K")) {
            multiplierKB = 1.0;
            s = s.substring(0, s.length() - 1).trim();
        } else if (s.endsWith("G")) {
            multiplierKB = 1024.0 * 1024.0;
            s = s.substring(0, s.length() - 1).trim();
        }
        try {
            double val = Double.parseDouble(s);
            if (val < 0 || Double.isNaN(val) || Double.isInfinite(val)) {
                throw new IllegalArgumentException("无效的限速值: " + raw);
            }
            return (int) Math.round(val * multiplierKB);
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("无效的限速格式: " + raw + "（示例: 512K, 2M, 0）");
        }
    }

    public int getListenPort() {
        return listenPort;
    }

    public void setListenPort(int listenPort) {
        this.listenPort = listenPort;
    }

    public boolean isEnableDht() {
        return enableDht;
    }

    public void setEnableDht(boolean enableDht) {
        this.enableDht = enableDht;
    }

    public boolean isEnableLsd() {
        return enableLsd;
    }

    public void setEnableLsd(boolean enableLsd) {
        this.enableLsd = enableLsd;
    }

    public int getMaxDownloadRateKBps() {
        return maxDownloadRateKBps;
    }

    public void setMaxDownloadRateKBps(int maxDownloadRateKBps) {
        this.maxDownloadRateKBps = Math.max(0, maxDownloadRateKBps);
    }

    public int getMaxUploadRateKBps() {
        return maxUploadRateKBps;
    }

    public void setMaxUploadRateKBps(int maxUploadRateKBps) {
        this.maxUploadRateKBps = Math.max(0, maxUploadRateKBps);
    }

    public int getMaxUploadSlots() {
        return maxUploadSlots;
    }

    public void setMaxUploadSlots(int maxUploadSlots) {
        this.maxUploadSlots = Math.max(1, Math.min(maxUploadSlots, 32));
    }

    public int getMaxConnections() {
        return maxConnections;
    }

    public void setMaxConnections(int maxConnections) {
        this.maxConnections = Math.max(10, Math.min(maxConnections, 500));
    }

    public int getMaxQueuedDiskBytesMB() {
        return maxQueuedDiskBytesMB;
    }

    public void setMaxQueuedDiskBytesMB(int maxQueuedDiskBytesMB) {
        this.maxQueuedDiskBytesMB = Math.max(4, Math.min(maxQueuedDiskBytesMB, 256));
    }

    public int getDiskIoThreads() {
        return diskIoThreads;
    }

    public void setDiskIoThreads(int diskIoThreads) {
        this.diskIoThreads = Math.max(1, Math.min(diskIoThreads, 8));
    }

    public boolean isSparseAllocation() {
        return sparseAllocation;
    }

    public void setSparseAllocation(boolean sparseAllocation) {
        this.sparseAllocation = sparseAllocation;
    }

    public boolean isEnableOsCache() {
        return enableOsCache;
    }

    public void setEnableOsCache(boolean enableOsCache) {
        this.enableOsCache = enableOsCache;
    }

    public boolean isSeedAfterComplete() {
        return seedAfterComplete;
    }

    public void setSeedAfterComplete(boolean seedAfterComplete) {
        this.seedAfterComplete = seedAfterComplete;
    }

    public double getSeedRatioLimit() {
        return seedRatioLimit;
    }

    public void setSeedRatioLimit(double seedRatioLimit) {
        this.seedRatioLimit = Math.max(0.0, seedRatioLimit);
    }

    public String getBtProxyUrl() {
        return btProxyUrl;
    }

    public void setBtProxyUrl(String btProxyUrl) {
        this.btProxyUrl = btProxyUrl != null ? btProxyUrl.trim() : "";
    }

    public boolean isUseDefaultTrackers() {
        return useDefaultTrackers;
    }

    public void setUseDefaultTrackers(boolean useDefaultTrackers) {
        this.useDefaultTrackers = useDefaultTrackers;
    }

    public String getExtraTrackers() {
        return extraTrackers;
    }

    public void setExtraTrackers(String extraTrackers) {
        this.extraTrackers = extraTrackers != null ? extraTrackers : "";
    }

    public boolean isAutoUpdateTrackers() {
        return autoUpdateTrackers;
    }

    public void setAutoUpdateTrackers(boolean autoUpdateTrackers) {
        this.autoUpdateTrackers = autoUpdateTrackers;
    }

    public String getTrackerListUrls() {
        return (trackerListUrls == null || trackerListUrls.trim().isEmpty())
                ? TrackerListUpdater.DEFAULT_TRACKER_URLS_TEXT
                : trackerListUrls;
    }

    public void setTrackerListUrls(String trackerListUrls) {
        this.trackerListUrls = (trackerListUrls != null && !trackerListUrls.trim().isEmpty())
                ? trackerListUrls.trim()
                : TrackerListUpdater.DEFAULT_TRACKER_URLS_TEXT;
    }

    public long getLastTrackersUpdatedEpochMs() {
        return lastTrackersUpdatedEpochMs;
    }

    public void setLastTrackersUpdatedEpochMs(long lastTrackersUpdatedEpochMs) {
        this.lastTrackersUpdatedEpochMs = Math.max(0L, lastTrackersUpdatedEpochMs);
    }
}
