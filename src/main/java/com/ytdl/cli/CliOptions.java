package com.ytdl.cli;

import com.ytdl.bt.BtConfig;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Parsed command-line options for the video, BitTorrent, and direct file downloader CLI.
 */
public final class CliOptions {

    private String url;
    private String outputPath = "downloads";
    private boolean outputPathExplicit;
    private String quality = "best";
    private String formatSpec;
    private boolean listFormats;
    private int threads = 4;
    private String proxy;
    private boolean noProxy;
    private String cookiesPath;
    private String ffmpegPath;
    private boolean overwrite;
    private boolean verbose;
    private boolean showHelp;
    private boolean showVersion;
    private boolean gui;

    // Direct HTTP/HTTPS file download options
    private final Map<String, String> customHeaders = new LinkedHashMap<String, String>();
    private boolean direct;
    private boolean resume = true;
    private long limitRateBytesPerSec;
    private String checksum;
    private boolean autoBt;
    private boolean blockPrivateNet;

    // BitTorrent & Torrent Search CLI options
    private String searchQuery;
    private String btFiles;
    private boolean btSeed;
    private double btSeedRatio = BtConfig.DEFAULT_SEED_RATIO_LIMIT;
    private int btMaxDownKBps = BtConfig.DEFAULT_MAX_DOWNLOAD_RATE_KBPS;
    private int btMaxUpKBps = BtConfig.DEFAULT_MAX_UPLOAD_RATE_KBPS;
    private String btProxy;
    private boolean btNoDht;
    private int btPort = BtConfig.DEFAULT_LISTEN_PORT;

    // NAS / SMB local staging options
    private String nasStagingDir;

    public String getUrl() {
        return url;
    }

    public void setUrl(String url) {
        this.url = url;
    }

    public String getOutputPath() {
        return outputPath;
    }

    public void setOutputPath(String outputPath) {
        this.outputPath = outputPath;
        this.outputPathExplicit = true;
    }

    public boolean isOutputPathExplicit() {
        return outputPathExplicit;
    }

    public String getQuality() {
        return quality;
    }

    public void setQuality(String quality) {
        this.quality = quality;
    }

    public String getFormatSpec() {
        return formatSpec;
    }

    public void setFormatSpec(String formatSpec) {
        this.formatSpec = formatSpec;
    }

    public boolean isListFormats() {
        return listFormats;
    }

    public void setListFormats(boolean listFormats) {
        this.listFormats = listFormats;
    }

    public int getThreads() {
        return threads;
    }

    public void setThreads(int threads) {
        this.threads = threads;
    }

    public String getProxy() {
        return proxy;
    }

    public void setProxy(String proxy) {
        this.proxy = proxy;
    }

    public boolean isNoProxy() {
        return noProxy;
    }

    public void setNoProxy(boolean noProxy) {
        this.noProxy = noProxy;
    }

    public String getCookiesPath() {
        return cookiesPath;
    }

    public void setCookiesPath(String cookiesPath) {
        this.cookiesPath = cookiesPath;
    }

    public String getFfmpegPath() {
        return ffmpegPath;
    }

    public void setFfmpegPath(String ffmpegPath) {
        this.ffmpegPath = ffmpegPath;
    }

    public boolean isOverwrite() {
        return overwrite;
    }

    public void setOverwrite(boolean overwrite) {
        this.overwrite = overwrite;
    }

    public boolean isVerbose() {
        return verbose;
    }

    public void setVerbose(boolean verbose) {
        this.verbose = verbose;
    }

    public boolean isShowHelp() {
        return showHelp;
    }

    public void setShowHelp(boolean showHelp) {
        this.showHelp = showHelp;
    }

    public boolean isShowVersion() {
        return showVersion;
    }

    public void setShowVersion(boolean showVersion) {
        this.showVersion = showVersion;
    }

    public boolean isGui() {
        return gui;
    }

    public void setGui(boolean gui) {
        this.gui = gui;
    }

    public String getSearchQuery() {
        return searchQuery;
    }

    public void setSearchQuery(String searchQuery) {
        this.searchQuery = searchQuery;
    }

    public String getBtFiles() {
        return btFiles;
    }

    public void setBtFiles(String btFiles) {
        this.btFiles = btFiles;
    }

    public boolean isBtSeed() {
        return btSeed;
    }

    public void setBtSeed(boolean btSeed) {
        this.btSeed = btSeed;
    }

    public double getBtSeedRatio() {
        return btSeedRatio;
    }

    public void setBtSeedRatio(double btSeedRatio) {
        this.btSeedRatio = btSeedRatio;
    }

    public int getBtMaxDownKBps() {
        return btMaxDownKBps;
    }

    public void setBtMaxDownKBps(int btMaxDownKBps) {
        this.btMaxDownKBps = btMaxDownKBps;
    }

    public int getBtMaxUpKBps() {
        return btMaxUpKBps;
    }

    public void setBtMaxUpKBps(int btMaxUpKBps) {
        this.btMaxUpKBps = btMaxUpKBps;
    }

    public String getBtProxy() {
        return btProxy;
    }

    public void setBtProxy(String btProxy) {
        this.btProxy = btProxy;
    }

    public boolean isBtNoDht() {
        return btNoDht;
    }

    public void setBtNoDht(boolean btNoDht) {
        this.btNoDht = btNoDht;
    }

    public int getBtPort() {
        return btPort;
    }

    public void setBtPort(int btPort) {
        this.btPort = btPort;
    }

    public Map<String, String> getCustomHeaders() {
        return Collections.unmodifiableMap(customHeaders);
    }

    public void addCustomHeader(String name, String value) {
        if (name != null && value != null) {
            // Replace any existing header matching case-insensitively to avoid duplicates
            String existingKey = null;
            for (String k : customHeaders.keySet()) {
                if (k.equalsIgnoreCase(name)) {
                    existingKey = k;
                    break;
                }
            }
            if (existingKey != null && !existingKey.equals(name)) {
                customHeaders.remove(existingKey);
            }
            customHeaders.put(name, value);
        }
    }

    public boolean isDirect() {
        return direct;
    }

    public void setDirect(boolean direct) {
        this.direct = direct;
    }

    public boolean isResume() {
        return resume;
    }

    public void setResume(boolean resume) {
        this.resume = resume;
    }

    public long getLimitRateBytesPerSec() {
        return limitRateBytesPerSec;
    }

    public void setLimitRateBytesPerSec(long limitRateBytesPerSec) {
        this.limitRateBytesPerSec = Math.max(0L, limitRateBytesPerSec);
    }

    public String getChecksum() {
        return checksum;
    }

    public void setChecksum(String checksum) {
        this.checksum = checksum;
    }

    public boolean isAutoBt() {
        return autoBt;
    }

    public void setAutoBt(boolean autoBt) {
        this.autoBt = autoBt;
    }

    public boolean isBlockPrivateNet() {
        return blockPrivateNet;
    }

    public void setBlockPrivateNet(boolean blockPrivateNet) {
        this.blockPrivateNet = blockPrivateNet;
    }

    public String getNasStagingDir() {
        return nasStagingDir;
    }

    public void setNasStagingDir(String nasStagingDir) {
        this.nasStagingDir = (nasStagingDir != null && !nasStagingDir.trim().isEmpty())
                ? nasStagingDir.trim()
                : null;
    }

    public BtConfig toBtConfig() {
        BtConfig cfg = new BtConfig();
        cfg.setListenPort(btPort);
        cfg.setEnableDht(!btNoDht);
        cfg.setMaxDownloadRateKBps(btMaxDownKBps);
        cfg.setMaxUploadRateKBps(btMaxUpKBps);
        cfg.setSeedAfterComplete(btSeed);
        cfg.setSeedRatioLimit(btSeedRatio);
        if (btProxy != null && !btProxy.trim().isEmpty()) {
            cfg.setBtProxyUrl(btProxy.trim());
        }
        cfg.normalize();
        return cfg;
    }
}
