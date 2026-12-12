package com.ytdl.gui;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.ytdl.bt.BtConfig;
import com.ytdl.cli.CliOptions;
import com.ytdl.download.DownloadScheduler;
import com.ytdl.nas.NasConfig;
import com.ytdl.nas.security.SecureFilePermissions;
import com.ytdl.net.ProxyConfig;
import com.ytdl.util.FileCategoryRouter;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Persistent user configuration for the desktop GUI, stored in ~/.ytdl/gui_config.json.
 */
public final class GuiConfig {

    public enum ProxyMode {
        AUTO,
        MANUAL,
        DIRECT
    }

    public enum LanguageMode {
        AUTO,
        ZH_CN,
        EN_US
    }

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

    private String outputDir = new File("downloads").getAbsolutePath();
    private int threads = 8;
    private int maxConcurrentTasks = 2;
    private ProxyMode proxyMode = ProxyMode.AUTO;
    private LanguageMode languageMode = LanguageMode.AUTO;
    private String manualProxyUrl = "";
    private String cookiesPath = "";
    private String ffmpegPath = "";
    private boolean overwrite = false;
    private long directMaxDownBytesPerSec = 0L;
    private boolean blockPrivateNet = false;
    private boolean autoCheckUpdates = true;
    private String skippedUpdateVersion = "";
    private boolean minimizeToTrayOnClose = true;
    private boolean desktopNotificationsEnabled = true;
    private boolean clipboardMonitorEnabled = false;
    private boolean downloadSubtitles = false;
    private boolean downloadDanmaku = false;
    private boolean downloadThumbnail = false;
    private boolean autoYtDlpFallback = true;
    private boolean rpcEnabled = true;
    private int rpcPort = 16890;
    private String encryptedRpcToken = "";
    private boolean autoCategorizeLocalFiles = false;
    private String localCategoryRules = FileCategoryRouter.DEFAULT_RULES_TEXT;
    private DownloadScheduler.ScheduleConfig schedule = new DownloadScheduler.ScheduleConfig();
    private BtConfig bt = new BtConfig();
    private NasConfig nas = new NasConfig();
    private List<NasConfig> nasProfiles = new ArrayList<NasConfig>();

    public static File getDefaultConfigFile() {
        String home = System.getProperty("user.home", ".");
        return new File(new File(home, ".ytdl"), "gui_config.json");
    }

    public static GuiConfig load(CliOptions cliOverrides) {
        GuiConfig cfg = loadFromFile(getDefaultConfigFile());
        if (cliOverrides != null) {
            if (cliOverrides.getOutputPath() != null && !"downloads".equals(cliOverrides.getOutputPath())) {
                cfg.setOutputDir(new File(cliOverrides.getOutputPath()).getAbsolutePath());
            }
            if (cliOverrides.getThreads() != 4) {
                cfg.setThreads(cliOverrides.getThreads());
            }
            if (cliOverrides.isNoProxy()) {
                cfg.setProxyMode(ProxyMode.DIRECT);
            } else if (cliOverrides.getProxy() != null && !cliOverrides.getProxy().trim().isEmpty()) {
                cfg.setProxyMode(ProxyMode.MANUAL);
                cfg.setManualProxyUrl(cliOverrides.getProxy().trim());
            }
            if (cliOverrides.getCookiesPath() != null && !cliOverrides.getCookiesPath().trim().isEmpty()) {
                cfg.setCookiesPath(cliOverrides.getCookiesPath().trim());
            }
            if (cliOverrides.getFfmpegPath() != null && !cliOverrides.getFfmpegPath().trim().isEmpty()) {
                cfg.setFfmpegPath(cliOverrides.getFfmpegPath().trim());
            }
            if (cliOverrides.isOverwrite()) {
                cfg.setOverwrite(true);
            }
            if (cliOverrides.getLimitRateBytesPerSec() > 0L) {
                cfg.setDirectMaxDownBytesPerSec(cliOverrides.getLimitRateBytesPerSec());
            }
            if (cliOverrides.isBlockPrivateNet()) {
                cfg.setBlockPrivateNet(true);
            }
            if (cliOverrides.getBtProxy() != null && !cliOverrides.getBtProxy().trim().isEmpty()) {
                cfg.getBt().setBtProxyUrl(cliOverrides.getBtProxy().trim());
            }
            if (cliOverrides.isBtSeed()) {
                cfg.getBt().setSeedAfterComplete(true);
            }
            if (cliOverrides.getBtMaxDownKBps() != BtConfig.DEFAULT_MAX_DOWNLOAD_RATE_KBPS) {
                cfg.getBt().setMaxDownloadRateKBps(cliOverrides.getBtMaxDownKBps());
            }
            if (cliOverrides.getBtMaxUpKBps() != BtConfig.DEFAULT_MAX_UPLOAD_RATE_KBPS) {
                cfg.getBt().setMaxUploadRateKBps(cliOverrides.getBtMaxUpKBps());
            }
            if (cliOverrides.getNasStagingDir() != null && !cliOverrides.getNasStagingDir().trim().isEmpty()) {
                cfg.getNas().setLocalStagingDir(cliOverrides.getNasStagingDir().trim());
            }
        }
        cfg.normalize();
        return cfg;
    }

    public static GuiConfig loadFromFile(File file) {
        if (file != null && file.isFile()) {
            try {
                String json = new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8);
                GuiConfig parsed = GSON.fromJson(json, GuiConfig.class);
                if (parsed != null) {
                    parsed.normalize();
                    return parsed;
                }
            } catch (Exception ignored) {
            }
        }
        GuiConfig defaults = new GuiConfig();
        defaults.normalize();
        return defaults;
    }

    public void save() {
        saveToFile(getDefaultConfigFile());
    }

    public void saveToFile(File file) {
        normalize();
        try {
            File parent = file.getAbsoluteFile().getParentFile();
            if (parent != null && !parent.exists()) {
                parent.mkdirs();
            }
            File tmp = new File(file.getAbsolutePath() + ".tmp");
            Files.write(tmp.toPath(), GSON.toJson(this).getBytes(StandardCharsets.UTF_8));
            SecureFilePermissions.restrictToOwnerOnly(tmp.toPath());
            try {
                Files.move(tmp.toPath(), file.toPath(),
                        StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (IOException e) {
                Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING);
            }
            SecureFilePermissions.restrictToOwnerOnly(file.toPath());
        } catch (IOException ignored) {
        }
    }

    public ProxyConfig resolveProxyConfig() {
        if (proxyMode == ProxyMode.DIRECT) {
            return ProxyConfig.resolve(null, true);
        }
        if (proxyMode == ProxyMode.MANUAL && manualProxyUrl != null && !manualProxyUrl.trim().isEmpty()) {
            return ProxyConfig.resolve(manualProxyUrl.trim(), false);
        }
        return ProxyConfig.resolve(null, false);
    }

    private void normalize() {
        if (outputDir == null || outputDir.trim().isEmpty()) {
            outputDir = new File("downloads").getAbsolutePath();
        }
        threads = Math.max(1, Math.min(threads, 16));
        maxConcurrentTasks = Math.max(1, Math.min(maxConcurrentTasks, 4));
        if (proxyMode == null) {
            proxyMode = ProxyMode.AUTO;
        }
        if (languageMode == null) {
            languageMode = LanguageMode.AUTO;
        }
        if (manualProxyUrl == null) {
            manualProxyUrl = "";
        }
        if (cookiesPath == null) {
            cookiesPath = "";
        }
        if (ffmpegPath == null) {
            ffmpegPath = "";
        }
        if (directMaxDownBytesPerSec < 0L) {
            directMaxDownBytesPerSec = 0L;
        }
        if (skippedUpdateVersion == null) {
            skippedUpdateVersion = "";
        } else {
            skippedUpdateVersion = skippedUpdateVersion.trim();
        }
        if (rpcPort < 1024 || rpcPort > 65535) {
            rpcPort = 16890;
        }
        if (encryptedRpcToken == null) {
            encryptedRpcToken = "";
        } else {
            encryptedRpcToken = encryptedRpcToken.trim();
        }
        if (localCategoryRules == null || localCategoryRules.trim().isEmpty()) {
            localCategoryRules = FileCategoryRouter.DEFAULT_RULES_TEXT;
        }
        if (schedule == null) {
            schedule = new DownloadScheduler.ScheduleConfig();
        }
        schedule.normalize();
        if (bt == null) {
            bt = new BtConfig();
        }
        bt.normalize();
        if (nas == null) {
            nas = new NasConfig();
        }
        nas.normalize();
        if (nasProfiles == null) {
            nasProfiles = new ArrayList<NasConfig>();
        }
        for (NasConfig p : nasProfiles) {
            if (p != null) {
                p.normalize();
            }
        }
    }

    public String getOutputDir() {
        return outputDir;
    }

    public void setOutputDir(String outputDir) {
        this.outputDir = outputDir;
    }

    public int getThreads() {
        return threads;
    }

    public void setThreads(int threads) {
        this.threads = Math.max(1, Math.min(threads, 16));
    }

    public int getMaxConcurrentTasks() {
        return maxConcurrentTasks;
    }

    public void setMaxConcurrentTasks(int maxConcurrentTasks) {
        this.maxConcurrentTasks = Math.max(1, Math.min(maxConcurrentTasks, 4));
    }

    public ProxyMode getProxyMode() {
        return proxyMode;
    }

    public void setProxyMode(ProxyMode proxyMode) {
        this.proxyMode = proxyMode != null ? proxyMode : ProxyMode.AUTO;
    }

    public LanguageMode getLanguageMode() {
        return languageMode != null ? languageMode : LanguageMode.AUTO;
    }

    public void setLanguageMode(LanguageMode languageMode) {
        this.languageMode = languageMode != null ? languageMode : LanguageMode.AUTO;
    }

    public String getManualProxyUrl() {
        return manualProxyUrl;
    }

    public void setManualProxyUrl(String manualProxyUrl) {
        this.manualProxyUrl = manualProxyUrl != null ? manualProxyUrl.trim() : "";
    }

    public String getCookiesPath() {
        return cookiesPath;
    }

    public void setCookiesPath(String cookiesPath) {
        this.cookiesPath = cookiesPath != null ? cookiesPath.trim() : "";
    }

    public String getFfmpegPath() {
        return ffmpegPath;
    }

    public void setFfmpegPath(String ffmpegPath) {
        this.ffmpegPath = ffmpegPath != null ? ffmpegPath.trim() : "";
    }

    public boolean isOverwrite() {
        return overwrite;
    }

    public void setOverwrite(boolean overwrite) {
        this.overwrite = overwrite;
    }

    public long getDirectMaxDownBytesPerSec() {
        return directMaxDownBytesPerSec;
    }

    public void setDirectMaxDownBytesPerSec(long directMaxDownBytesPerSec) {
        this.directMaxDownBytesPerSec = Math.max(0L, directMaxDownBytesPerSec);
    }

    public boolean isBlockPrivateNet() {
        return blockPrivateNet;
    }

    public void setBlockPrivateNet(boolean blockPrivateNet) {
        this.blockPrivateNet = blockPrivateNet;
    }

    public boolean isAutoCheckUpdates() {
        return autoCheckUpdates;
    }

    public void setAutoCheckUpdates(boolean autoCheckUpdates) {
        this.autoCheckUpdates = autoCheckUpdates;
    }

    public String getSkippedUpdateVersion() {
        return skippedUpdateVersion;
    }

    public void setSkippedUpdateVersion(String skippedUpdateVersion) {
        this.skippedUpdateVersion = skippedUpdateVersion != null ? skippedUpdateVersion.trim() : "";
    }

    public boolean isMinimizeToTrayOnClose() {
        return minimizeToTrayOnClose;
    }

    public void setMinimizeToTrayOnClose(boolean minimizeToTrayOnClose) {
        this.minimizeToTrayOnClose = minimizeToTrayOnClose;
    }

    public boolean isDesktopNotificationsEnabled() {
        return desktopNotificationsEnabled;
    }

    public void setDesktopNotificationsEnabled(boolean desktopNotificationsEnabled) {
        this.desktopNotificationsEnabled = desktopNotificationsEnabled;
    }

    public boolean isClipboardMonitorEnabled() {
        return clipboardMonitorEnabled;
    }

    public void setClipboardMonitorEnabled(boolean clipboardMonitorEnabled) {
        this.clipboardMonitorEnabled = clipboardMonitorEnabled;
    }

    public boolean isDownloadSubtitles() {
        return downloadSubtitles;
    }

    public void setDownloadSubtitles(boolean downloadSubtitles) {
        this.downloadSubtitles = downloadSubtitles;
    }

    public boolean isDownloadDanmaku() {
        return downloadDanmaku;
    }

    public void setDownloadDanmaku(boolean downloadDanmaku) {
        this.downloadDanmaku = downloadDanmaku;
    }

    public boolean isDownloadThumbnail() {
        return downloadThumbnail;
    }

    public void setDownloadThumbnail(boolean downloadThumbnail) {
        this.downloadThumbnail = downloadThumbnail;
    }

    public boolean isAutoYtDlpFallback() {
        return autoYtDlpFallback;
    }

    public void setAutoYtDlpFallback(boolean autoYtDlpFallback) {
        this.autoYtDlpFallback = autoYtDlpFallback;
    }

    public boolean isRpcEnabled() {
        return rpcEnabled;
    }

    public void setRpcEnabled(boolean rpcEnabled) {
        this.rpcEnabled = rpcEnabled;
    }

    public int getRpcPort() {
        return rpcPort;
    }

    public void setRpcPort(int rpcPort) {
        this.rpcPort = (rpcPort >= 1024 && rpcPort <= 65535) ? rpcPort : 16890;
    }

    public String getEncryptedRpcToken() {
        return encryptedRpcToken;
    }

    public void setEncryptedRpcToken(String encryptedRpcToken) {
        this.encryptedRpcToken = encryptedRpcToken != null ? encryptedRpcToken.trim() : "";
    }

    public boolean isAutoCategorizeLocalFiles() {
        return autoCategorizeLocalFiles;
    }

    public void setAutoCategorizeLocalFiles(boolean autoCategorizeLocalFiles) {
        this.autoCategorizeLocalFiles = autoCategorizeLocalFiles;
    }

    public String getLocalCategoryRules() {
        return (localCategoryRules == null || localCategoryRules.trim().isEmpty())
                ? FileCategoryRouter.DEFAULT_RULES_TEXT
                : localCategoryRules;
    }

    public void setLocalCategoryRules(String localCategoryRules) {
        this.localCategoryRules = (localCategoryRules != null && !localCategoryRules.trim().isEmpty())
                ? localCategoryRules.trim()
                : FileCategoryRouter.DEFAULT_RULES_TEXT;
    }

    public DownloadScheduler.ScheduleConfig getSchedule() {
        if (schedule == null) {
            schedule = new DownloadScheduler.ScheduleConfig();
        }
        return schedule;
    }

    public void setSchedule(DownloadScheduler.ScheduleConfig schedule) {
        this.schedule = schedule != null ? schedule : new DownloadScheduler.ScheduleConfig();
        this.schedule.normalize();
    }

    public BtConfig getBt() {
        if (bt == null) {
            bt = new BtConfig();
        }
        return bt;
    }

    public void setBt(BtConfig bt) {
        this.bt = bt != null ? bt : new BtConfig();
        this.bt.normalize();
    }

    public NasConfig getNas() {
        if (nas == null) {
            nas = new NasConfig();
        }
        return nas;
    }

    public void setNas(NasConfig nas) {
        this.nas = nas != null ? nas : new NasConfig();
        this.nas.normalize();
    }

    public List<NasConfig> getNasProfiles() {
        if (nasProfiles == null) {
            nasProfiles = new ArrayList<NasConfig>();
        }
        return Collections.unmodifiableList(nasProfiles);
    }

    /**
     * Saves or updates a named NAS profile snapshot (matching by {@code profileName}).
     */
    public void upsertNasProfile(NasConfig profile) {
        if (profile == null) {
            return;
        }
        NasConfig snap = profile.copy();
        if (nasProfiles == null) {
            nasProfiles = new ArrayList<NasConfig>();
        }
        for (int i = 0; i < nasProfiles.size(); i++) {
            NasConfig existing = nasProfiles.get(i);
            if (existing != null && snap.getProfileName().equalsIgnoreCase(existing.getProfileName())) {
                nasProfiles.set(i, snap);
                return;
            }
        }
        nasProfiles.add(snap);
    }

    /**
     * Switches the active {@link #nas} configuration to the saved profile with {@code profileName}.
     * Returns {@code true} if the profile existed and became active.
     */
    public boolean switchNasProfile(String profileName) {
        if (profileName == null || profileName.trim().isEmpty() || nasProfiles == null) {
            return false;
        }
        String target = profileName.trim();
        for (NasConfig p : nasProfiles) {
            if (p != null && target.equalsIgnoreCase(p.getProfileName())) {
                this.nas = p.copy();
                return true;
            }
        }
        return false;
    }

    public boolean deleteNasProfile(String profileName) {
        if (profileName == null || profileName.trim().isEmpty() || nasProfiles == null) {
            return false;
        }
        String target = profileName.trim();
        return nasProfiles.removeIf(p -> p != null && target.equalsIgnoreCase(p.getProfileName()));
    }
}
