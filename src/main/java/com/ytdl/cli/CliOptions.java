package com.ytdl.cli;

import com.ytdl.bt.BtConfig;

/**
 * Parsed command-line options for the video & BitTorrent downloader CLI.
 */
public final class CliOptions {

    private String url;
    private String outputPath = "downloads";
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
