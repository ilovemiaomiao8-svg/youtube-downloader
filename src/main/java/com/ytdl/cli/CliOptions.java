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
    private boolean mcpServer;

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

    // Synology NAS & SMB local staging options
    private String nasStagingDir;
    private boolean nasUpload;
    private String nasRemoteDir;
    private boolean nasDeleteLocal;
    private boolean nasPush;
    private boolean nasTest;
    private boolean nasList;
    private String nasListPath;
    private String nasPullPath;
    private boolean nasTasks;
    private String nasTaskPauseId;
    private String nasTaskResumeId;
    private String nasTaskDeleteId;
    private String nasHost;
    private String nasUser;
    private String nasProtocol;
    private String nasOtp;
    private String nasTrustCert;
    private boolean nasPasswordStdin;
    private boolean nasInsecureHttp;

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

    public boolean isMcpServer() {
        return mcpServer;
    }

    public void setMcpServer(boolean mcpServer) {
        this.mcpServer = mcpServer;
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

    public boolean isNasUpload() {
        return nasUpload;
    }

    public void setNasUpload(boolean nasUpload) {
        this.nasUpload = nasUpload;
    }

    public String getNasRemoteDir() {
        return nasRemoteDir;
    }

    public void setNasRemoteDir(String nasRemoteDir) {
        this.nasRemoteDir = (nasRemoteDir != null && !nasRemoteDir.trim().isEmpty())
                ? nasRemoteDir.trim() : null;
    }

    public boolean isNasDeleteLocal() {
        return nasDeleteLocal;
    }

    public void setNasDeleteLocal(boolean nasDeleteLocal) {
        this.nasDeleteLocal = nasDeleteLocal;
    }

    public boolean isNasPush() {
        return nasPush;
    }

    public void setNasPush(boolean nasPush) {
        this.nasPush = nasPush;
    }

    public boolean isNasTest() {
        return nasTest;
    }

    public void setNasTest(boolean nasTest) {
        this.nasTest = nasTest;
    }

    public boolean isNasList() {
        return nasList;
    }

    public void setNasList(boolean nasList) {
        this.nasList = nasList;
    }

    public String getNasListPath() {
        return nasListPath;
    }

    public void setNasListPath(String nasListPath) {
        this.nasListPath = (nasListPath != null && !nasListPath.trim().isEmpty())
                ? nasListPath.trim() : "/";
    }

    public String getNasPullPath() {
        return nasPullPath;
    }

    public void setNasPullPath(String nasPullPath) {
        this.nasPullPath = (nasPullPath != null && !nasPullPath.trim().isEmpty())
                ? nasPullPath.trim() : null;
    }

    public boolean isNasTasks() {
        return nasTasks;
    }

    public void setNasTasks(boolean nasTasks) {
        this.nasTasks = nasTasks;
    }

    public String getNasTaskPauseId() {
        return nasTaskPauseId;
    }

    public void setNasTaskPauseId(String nasTaskPauseId) {
        this.nasTaskPauseId = nasTaskPauseId;
    }

    public String getNasTaskResumeId() {
        return nasTaskResumeId;
    }

    public void setNasTaskResumeId(String nasTaskResumeId) {
        this.nasTaskResumeId = nasTaskResumeId;
    }

    public String getNasTaskDeleteId() {
        return nasTaskDeleteId;
    }

    public void setNasTaskDeleteId(String nasTaskDeleteId) {
        this.nasTaskDeleteId = nasTaskDeleteId;
    }

    public String getNasHost() {
        return nasHost;
    }

    public void setNasHost(String nasHost) {
        this.nasHost = nasHost;
    }

    public String getNasUser() {
        return nasUser;
    }

    public void setNasUser(String nasUser) {
        this.nasUser = nasUser;
    }

    public String getNasProtocol() {
        return nasProtocol;
    }

    public void setNasProtocol(String nasProtocol) {
        this.nasProtocol = nasProtocol;
    }

    public String getNasOtp() {
        return nasOtp;
    }

    public void setNasOtp(String nasOtp) {
        this.nasOtp = nasOtp;
    }

    public String getNasTrustCert() {
        return nasTrustCert;
    }

    public void setNasTrustCert(String nasTrustCert) {
        this.nasTrustCert = nasTrustCert;
    }

    public boolean isNasPasswordStdin() {
        return nasPasswordStdin;
    }

    public void setNasPasswordStdin(boolean nasPasswordStdin) {
        this.nasPasswordStdin = nasPasswordStdin;
    }

    public boolean isNasInsecureHttp() {
        return nasInsecureHttp;
    }

    public void setNasInsecureHttp(boolean nasInsecureHttp) {
        this.nasInsecureHttp = nasInsecureHttp;
    }

    public boolean hasStandaloneNasCommand() {
        return nasTest
                || nasList
                || (nasPullPath != null && !nasPullPath.isEmpty())
                || nasTasks
                || (nasTaskPauseId != null && !nasTaskPauseId.isEmpty())
                || (nasTaskResumeId != null && !nasTaskResumeId.isEmpty())
                || (nasTaskDeleteId != null && !nasTaskDeleteId.isEmpty());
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
