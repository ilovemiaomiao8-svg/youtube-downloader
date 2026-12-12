package com.ytdl.gui;

import com.ytdl.DownloadService;
import com.ytdl.bilibili.BilibiliSessionStore;
import com.ytdl.bt.BtConfig;
import com.ytdl.download.TokenBucketRateLimiter;
import com.ytdl.nas.NasConfig;
import com.ytdl.nas.NasFileService;
import com.ytdl.nas.dsm.SynologyApiException;
import com.ytdl.nas.security.NasTlsException;

import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.JCheckBox;
import javax.swing.JComboBox;
import javax.swing.JFileChooser;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JPasswordField;
import javax.swing.JScrollPane;
import javax.swing.JSpinner;
import javax.swing.JTextArea;
import javax.swing.SpinnerNumberModel;
import javax.swing.SwingWorker;
import javax.swing.Timer;
import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.Insets;
import java.io.File;

/**
 * Clean inline settings page embedded inside the main Antigravity-style workspace.
 */
public final class SettingsPanel extends JPanel {

    private final JFrame owner;
    private final GuiConfig config;
    private final DownloadTaskManager taskManager;
    private final Runnable onSavedCallback;

    private final Theme.PlaceholderTextField outputDirField;
    private final JSpinner threadsSpinner;
    private final JSpinner concurrentSpinner;
    private final JComboBox<String> proxyModeCombo;
    private final Theme.PlaceholderTextField proxyUrlField;
    private final Theme.PlaceholderTextField cookiesField;
    private final Theme.PlaceholderTextField ffmpegField;
    private final JCheckBox overwriteCheck;
    private final JLabel biliStatusLabel;
    private final JLabel savedToastLabel;

    // Direct HTTP download controls
    private final Theme.PlaceholderTextField directRateLimitField;
    private final JCheckBox blockPrivateNetCheck;

    // BitTorrent & Disk Protection controls
    private final JSpinner btPortSpinner;
    private final JCheckBox btDhtCheck;
    private final JCheckBox btLsdCheck;
    private final JSpinner btMaxDownSpinner;
    private final JSpinner btMaxUpSpinner;
    private final JSpinner btUploadSlotsSpinner;
    private final JSpinner btMaxConnsSpinner;
    private final JSpinner btDiskQueueMbSpinner;
    private final JSpinner btDiskThreadsSpinner;
    private final JCheckBox btSparseCheck;
    private final JCheckBox btOsCacheCheck;
    private final JCheckBox btSeedCheck;
    private final JSpinner btSeedRatioSpinner;
    private final Theme.PlaceholderTextField btProxyField;
    private final JCheckBox btDefaultTrackersCheck;
    private final JTextArea btExtraTrackersArea;

    // Synology NAS controls
    private final JCheckBox nasEnabledCheck;
    private final JComboBox<String> nasProtocolCombo;
    private final Theme.PlaceholderTextField nasHostField;
    private final JSpinner nasPortSpinner;
    private final JCheckBox nasHttpsCheck;
    private final Theme.PlaceholderTextField nasUserField;
    private final JPasswordField nasPasswordField;
    private final JLabel nasPasswordHintLabel;
    private final JLabel nasCertStatusLabel;
    private final JLabel nasTestResultLabel;
    private final Theme.ModernButton nasTestBtn;
    private final Theme.PlaceholderTextField nasDefaultRemoteDirField;
    private final JCheckBox nasAutoUploadCheck;
    private final JCheckBox nasDeleteLocalCheck;
    private final JComboBox<String> nasConflictCombo;
    private final JComboBox<String> nasStagingModeCombo;
    private final Theme.PlaceholderTextField nasStagingDirField;
    private final JCheckBox nasEncrypted143Check;
    private boolean nasClearSavedSecret = false;
    private String nasPendingTrustedCertSha256 = "";

    public SettingsPanel(JFrame owner,
                         GuiConfig config,
                         DownloadTaskManager taskManager,
                         Runnable onSavedCallback) {
        this.owner = owner;
        this.config = config;
        this.taskManager = taskManager;
        this.onSavedCallback = onSavedCallback;

        setLayout(new BorderLayout(0, 16));
        setBackground(Theme.BG_CANVAS);
        setBorder(BorderFactory.createEmptyBorder(24, 28, 24, 28));

        // Header
        JPanel header = new JPanel(new BorderLayout());
        header.setOpaque(false);

        JPanel titleStack = new JPanel();
        titleStack.setLayout(new BoxLayout(titleStack, BoxLayout.Y_AXIS));
        titleStack.setOpaque(false);
        JLabel title = new JLabel("偏好设置");
        title.setFont(Theme.FONT_HERO);
        title.setForeground(Theme.TEXT_PRIMARY);
        JLabel subtitle = new JLabel("配置下载性能、保存路径、网络代理及平台登录状态");
        subtitle.setFont(Theme.FONT_SMALL);
        subtitle.setForeground(Theme.TEXT_MUTED);
        titleStack.add(title);
        titleStack.add(Box.createVerticalStrut(4));
        titleStack.add(subtitle);

        JPanel headerRight = new JPanel(new FlowLayout(FlowLayout.RIGHT, 10, 0));
        headerRight.setOpaque(false);

        savedToastLabel = new JLabel("✓ 已保存");
        savedToastLabel.setFont(Theme.FONT_SMALL_BOLD);
        savedToastLabel.setForeground(Theme.PILL_GREEN_FG);
        savedToastLabel.setVisible(false);

        Theme.ModernButton saveBtn = Theme.ModernButton.primary("保存设置");
        saveBtn.addActionListener(e -> onSave());

        headerRight.add(savedToastLabel);
        headerRight.add(saveBtn);

        header.add(titleStack, BorderLayout.WEST);
        header.add(headerRight, BorderLayout.EAST);
        add(header, BorderLayout.NORTH);

        // Scrollable settings cards
        JPanel content = new JPanel();
        content.setLayout(new BoxLayout(content, BoxLayout.Y_AXIS));
        content.setBackground(Theme.BG_CANVAS);

        // --- Card 1: Storage & Performance ---
        Theme.RoundedCardPanel perfCard = createSectionCard("存储与下载性能");
        JPanel perfForm = createGridPanel();
        GridBagConstraints gbc = createGbc();
        int r = 0;

        outputDirField = Theme.createDarkTextField("默认视频保存目录");
        outputDirField.setText(config.getOutputDir());
        Theme.ModernButton browseDirBtn = Theme.ModernButton.secondary("浏览...");
        browseDirBtn.addActionListener(e -> chooseDirectory(outputDirField));
        addRow(perfForm, gbc, r++, "默认下载目录", wrapWithButton(outputDirField, browseDirBtn));

        threadsSpinner = createDarkSpinner(config.getThreads(), 1, 16);
        concurrentSpinner = createDarkSpinner(config.getMaxConcurrentTasks(), 1, 4);
        JPanel spinRow = new JPanel(new FlowLayout(FlowLayout.LEFT, 12, 0));
        spinRow.setOpaque(false);
        spinRow.add(mutedLabel("单任务分片线程 (1-16):"));
        spinRow.add(threadsSpinner);
        spinRow.add(Box.createHorizontalStrut(8));
        spinRow.add(mutedLabel("同时下载任务数 (1-4):"));
        spinRow.add(concurrentSpinner);
        addRow(perfForm, gbc, r++, "并发性能参数", spinRow);

        overwriteCheck = new JCheckBox("目标文件已存在时直接覆盖（取消勾选则自动编号，如 Title (1).mp4）");
        overwriteCheck.setOpaque(false);
        overwriteCheck.setForeground(Theme.TEXT_SECONDARY);
        overwriteCheck.setFont(Theme.FONT_SMALL);
        overwriteCheck.setFocusPainted(false);
        overwriteCheck.setSelected(config.isOverwrite());
        addRow(perfForm, gbc, r++, "文件冲突策略", overwriteCheck);

        perfCard.add(perfForm, BorderLayout.CENTER);
        content.add(perfCard);
        content.add(Box.createVerticalStrut(14));

        // --- Card 2: Network & Tools ---
        Theme.RoundedCardPanel netCard = createSectionCard("网络代理与外部工具");
        JPanel netForm = createGridPanel();
        gbc = createGbc();
        r = 0;

        proxyModeCombo = new JComboBox<String>(new String[]{
                "自动检测（环境变量 / Windows 系统代理）",
                "手动指定代理地址",
                "直连（禁用代理）"
        });
        Theme.styleDarkComboBox(proxyModeCombo);
        proxyModeCombo.setPreferredSize(new Dimension(340, 34));
        if (config.getProxyMode() == GuiConfig.ProxyMode.MANUAL) {
            proxyModeCombo.setSelectedIndex(1);
        } else if (config.getProxyMode() == GuiConfig.ProxyMode.DIRECT) {
            proxyModeCombo.setSelectedIndex(2);
        } else {
            proxyModeCombo.setSelectedIndex(0);
        }
        addRow(netForm, gbc, r++, "网络代理模式", proxyModeCombo);

        proxyUrlField = Theme.createDarkTextField("例如 http://127.0.0.1:12450 或 socks5://127.0.0.1:7897");
        proxyUrlField.setText(config.getManualProxyUrl());
        proxyUrlField.setEnabled(proxyModeCombo.getSelectedIndex() == 1);
        proxyModeCombo.addActionListener(e -> proxyUrlField.setEnabled(proxyModeCombo.getSelectedIndex() == 1));
        addRow(netForm, gbc, r++, "手动代理地址", proxyUrlField);

        cookiesField = Theme.createDarkTextField("可选：Netscape cookies.txt 路径（用于受限视频）");
        cookiesField.setText(config.getCookiesPath());
        Theme.ModernButton browseCookiesBtn = Theme.ModernButton.secondary("选择...");
        browseCookiesBtn.addActionListener(e -> chooseFile(cookiesField, "选择 cookies.txt"));
        addRow(netForm, gbc, r++, "Cookies 文件", wrapWithButton(cookiesField, browseCookiesBtn));

        ffmpegField = Theme.createDarkTextField("可选：留空则自动检测 PATH，未安装也可纯 Java 合并 1080p");
        ffmpegField.setText(config.getFfmpegPath());
        Theme.ModernButton browseFfmpegBtn = Theme.ModernButton.secondary("选择...");
        browseFfmpegBtn.addActionListener(e -> chooseFile(ffmpegField, "选择 ffmpeg 可执行文件"));
        addRow(netForm, gbc, r++, "FFmpeg 路径", wrapWithButton(ffmpegField, browseFfmpegBtn));

        netCard.add(netForm, BorderLayout.CENTER);
        content.add(netCard);
        content.add(Box.createVerticalStrut(14));

        // --- Card 2.2: Direct HTTP/HTTPS File Download ---
        Theme.RoundedCardPanel directCard = createSectionCard("普通直链下载 (HTTP / HTTPS)");
        JPanel directForm = createGridPanel();
        gbc = createGbc();
        r = 0;

        directRateLimitField = Theme.createDarkTextField("0 或留空表示不限速，例如 5M、512K、2MB/s");
        directRateLimitField.setText(formatRateLimitForField(config.getDirectMaxDownBytesPerSec()));
        addRow(directForm, gbc, r++, "直链全局限速", directRateLimitField);

        blockPrivateNetCheck = createDarkCheck(
                "禁止直链访问局域网与本机地址（127.0.0.1 / 10.x / 192.168.x 等，SSRF 严格模式）",
                config.isBlockPrivateNet());
        addRow(directForm, gbc, r++, "SSRF 安全防护", blockPrivateNetCheck);

        directCard.add(directForm, BorderLayout.CENTER);
        content.add(directCard);
        content.add(Box.createVerticalStrut(14));

        // --- Card 2.5: BitTorrent, Upload Limits & Disk Protection ---
        BtConfig btCfg = config.getBt();
        Theme.RoundedCardPanel btCard = createSectionCard("BitTorrent 限速、磁盘保护与做种策略");
        btCard.setMaximumSize(new Dimension(Integer.MAX_VALUE, 580));
        JPanel btForm = createGridPanel();
        gbc = createGbc();
        r = 0;

        btPortSpinner = createDarkSpinner(btCfg.getListenPort(), 0, 65535, 82);
        btDhtCheck = createDarkCheck("启用 DHT 去中心化网络", btCfg.isEnableDht());
        btLsdCheck = createDarkCheck("启用 LSD 局域网发现", btCfg.isEnableLsd());
        JPanel btNetRow = new JPanel(new FlowLayout(FlowLayout.LEFT, 10, 0));
        btNetRow.setOpaque(false);
        btNetRow.add(mutedLabel("监听端口 (0=随机):"));
        btNetRow.add(btPortSpinner);
        btNetRow.add(btDhtCheck);
        btNetRow.add(btLsdCheck);
        addRow(btForm, gbc, r++, "BT 网络发现", btNetRow);

        btMaxDownSpinner = createDarkSpinner(btCfg.getMaxDownloadRateKBps(), 0, 1048576, 92);
        btMaxUpSpinner = createDarkSpinner(btCfg.getMaxUploadRateKBps(), 0, 1048576, 92);
        JPanel btRateRow = new JPanel(new FlowLayout(FlowLayout.LEFT, 10, 0));
        btRateRow.setOpaque(false);
        btRateRow.add(mutedLabel("下载限速 KB/s (0=不限):"));
        btRateRow.add(btMaxDownSpinner);
        btRateRow.add(Box.createHorizontalStrut(6));
        btRateRow.add(mutedLabel("上传限速 KB/s (默认 512 护网):"));
        btRateRow.add(btMaxUpSpinner);
        addRow(btForm, gbc, r++, "上下行速率上限", btRateRow);

        btUploadSlotsSpinner = createDarkSpinner(btCfg.getMaxUploadSlots(), 1, 32, 64);
        btMaxConnsSpinner = createDarkSpinner(btCfg.getMaxConnections(), 10, 500, 72);
        btDiskQueueMbSpinner = createDarkSpinner(btCfg.getMaxQueuedDiskBytesMB(), 4, 256, 68);
        btDiskThreadsSpinner = createDarkSpinner(btCfg.getDiskIoThreads(), 1, 8, 56);
        JPanel btGuardRow = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 0));
        btGuardRow.setOpaque(false);
        btGuardRow.add(mutedLabel("上传槽位:"));
        btGuardRow.add(btUploadSlotsSpinner);
        btGuardRow.add(mutedLabel("最大连接:"));
        btGuardRow.add(btMaxConnsSpinner);
        btGuardRow.add(mutedLabel("写队列(MB):"));
        btGuardRow.add(btDiskQueueMbSpinner);
        btGuardRow.add(mutedLabel("IO线程:"));
        btGuardRow.add(btDiskThreadsSpinner);
        addRow(btForm, gbc, r++, "上传与护盘参数", btGuardRow);

        btSparseCheck = createDarkCheck("稀疏文件分配（避免新建大文件瞬时爆盘）", btCfg.isSparseAllocation());
        btOsCacheCheck = createDarkCheck("启用 OS 缓存读写合并（减少小块随机写，保护 SSD）", btCfg.isEnableOsCache());
        JPanel btDiskFlagsRow = new JPanel(new FlowLayout(FlowLayout.LEFT, 10, 0));
        btDiskFlagsRow.setOpaque(false);
        btDiskFlagsRow.add(btSparseCheck);
        btDiskFlagsRow.add(btOsCacheCheck);
        addRow(btForm, gbc, r++, "磁盘保护策略", btDiskFlagsRow);

        btSeedCheck = createDarkCheck("下载满 100% 后继续限速做种", btCfg.isSeedAfterComplete());
        btSeedRatioSpinner = new JSpinner(new SpinnerNumberModel(btCfg.getSeedRatioLimit(), 0.0, 20.0, 0.1));
        styleDarkSpinner(btSeedRatioSpinner, 72);
        btSeedRatioSpinner.setEnabled(btCfg.isSeedAfterComplete());
        btSeedCheck.addActionListener(e -> btSeedRatioSpinner.setEnabled(btSeedCheck.isSelected()));
        JPanel btSeedRow = new JPanel(new FlowLayout(FlowLayout.LEFT, 10, 0));
        btSeedRow.setOpaque(false);
        btSeedRow.add(btSeedCheck);
        btSeedRow.add(mutedLabel("分享率上限 (0=手动停):"));
        btSeedRow.add(btSeedRatioSpinner);
        addRow(btForm, gbc, r++, "完成后做种", btSeedRow);

        btProxyField = Theme.createDarkTextField("留空默认直连（不走 YouTube 系统 HTTP 代理）；可选 socks5://127.0.0.1:7897");
        btProxyField.setText(btCfg.getBtProxyUrl());
        addRow(btForm, gbc, r++, "BT 专用代理", btProxyField);

        btDefaultTrackersCheck = createDarkCheck("启用内置精选公共 Tracker（加速磁力元数据与节点发现）", btCfg.isUseDefaultTrackers());
        addRow(btForm, gbc, r++, "公共 Tracker", btDefaultTrackersCheck);

        btExtraTrackersArea = new JTextArea(3, 36);
        btExtraTrackersArea.setFont(Theme.FONT_MONO);
        btExtraTrackersArea.setBackground(Theme.BG_INPUT);
        btExtraTrackersArea.setForeground(Theme.TEXT_PRIMARY);
        btExtraTrackersArea.setCaretColor(Theme.ACCENT_BLUE);
        btExtraTrackersArea.setLineWrap(false);
        btExtraTrackersArea.setText(btCfg.getExtraTrackers());
        JScrollPane trackerScroll = new JScrollPane(btExtraTrackersArea);
        Theme.styleDarkScrollPane(trackerScroll, Theme.BG_INPUT);
        trackerScroll.setBorder(BorderFactory.createLineBorder(Theme.BORDER_DEFAULT, 1, true));
        trackerScroll.setPreferredSize(new Dimension(420, 68));
        addRow(btForm, gbc, r++, "附加 Tracker", trackerScroll);

        btCard.add(btForm, BorderLayout.CENTER);
        content.add(btCard);
        content.add(Box.createVerticalStrut(14));

        // --- Card 2.8: Synology NAS Connection & Storage ---
        NasConfig nasCfg = config.getNas();
        nasPendingTrustedCertSha256 = nasCfg.getTrustedCertSha256();
        Theme.RoundedCardPanel nasCard = createSectionCard("群晖 NAS 连接、自动上传与本地暂存");
        nasCard.setMaximumSize(new Dimension(Integer.MAX_VALUE, 640));
        JPanel nasForm = createGridPanel();
        gbc = createGbc();
        r = 0;

        nasEnabledCheck = createDarkCheck(
                "启用群晖 NAS 集成（文件浏览器、高速拉取、自动上传与 Download Station 挂机）",
                nasCfg.isEnabled());
        addRow(nasForm, gbc, r++, "启用 NAS", nasEnabledCheck);

        nasProtocolCombo = new JComboBox<String>(new String[]{
                "DSM Web API（推荐 · 支持 2FA 与 Download Station 远程挂机）",
                "WebDAV（通用 HTTPS/HTTP 文件协议）",
                "仅 SMB/UNC 映射盘本地暂存"
        });
        Theme.styleDarkComboBox(nasProtocolCombo);
        nasProtocolCombo.setPreferredSize(new Dimension(420, 34));
        nasProtocolCombo.setSelectedIndex(protocolToIndex(nasCfg.getProtocol()));
        addRow(nasForm, gbc, r++, "连接协议", nasProtocolCombo);

        nasHostField = Theme.createDarkTextField("群晖内网 IP 或域名，例如 192.168.1.100 或 nas.example.com");
        nasHostField.setText(nasCfg.getHost());
        int initialPort = nasCfg.getProtocol() == NasConfig.NasProtocol.WEBDAV
                ? nasCfg.getWebdavPort() : nasCfg.getPort();
        nasPortSpinner = createDarkSpinner(initialPort, 1, 65535, 82);
        nasHttpsCheck = createDarkCheck("HTTPS", nasCfg.isUseHttps());
        JPanel nasAddrRow = new JPanel(new BorderLayout(8, 0));
        nasAddrRow.setOpaque(false);
        nasAddrRow.add(nasHostField, BorderLayout.CENTER);
        JPanel portHttpsPanel = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 0));
        portHttpsPanel.setOpaque(false);
        portHttpsPanel.add(mutedLabel("端口:"));
        portHttpsPanel.add(nasPortSpinner);
        portHttpsPanel.add(nasHttpsCheck);
        nasAddrRow.add(portHttpsPanel, BorderLayout.EAST);
        addRow(nasForm, gbc, r++, "服务器地址", nasAddrRow);

        Runnable syncDefaultNasPort = () -> {
            int curPort = ((Number) nasPortSpinner.getValue()).intValue();
            boolean isDefaultPort = curPort == NasConfig.DEFAULT_DSM_HTTPS_PORT
                    || curPort == NasConfig.DEFAULT_DSM_HTTP_PORT
                    || curPort == NasConfig.DEFAULT_WEBDAV_HTTPS_PORT
                    || curPort == NasConfig.DEFAULT_WEBDAV_HTTP_PORT;
            if (isDefaultPort) {
                boolean webdav = nasProtocolCombo.getSelectedIndex() == 1;
                boolean https = nasHttpsCheck.isSelected();
                int nextPort = webdav
                        ? (https ? NasConfig.DEFAULT_WEBDAV_HTTPS_PORT : NasConfig.DEFAULT_WEBDAV_HTTP_PORT)
                        : (https ? NasConfig.DEFAULT_DSM_HTTPS_PORT : NasConfig.DEFAULT_DSM_HTTP_PORT);
                nasPortSpinner.setValue(nextPort);
            }
        };
        nasProtocolCombo.addActionListener(e -> syncDefaultNasPort.run());
        nasHttpsCheck.addActionListener(e -> syncDefaultNasPort.run());

        nasUserField = Theme.createDarkTextField("群晖 DSM 用户名");
        nasUserField.setText(nasCfg.getUsername());
        nasUserField.setPreferredSize(new Dimension(170, 34));

        nasPasswordField = new JPasswordField();
        nasPasswordField.setFont(Theme.FONT_BODY);
        nasPasswordField.setForeground(Theme.TEXT_PRIMARY);
        nasPasswordField.setBackground(Theme.BG_INPUT);
        nasPasswordField.setCaretColor(Theme.ACCENT_BLUE);
        nasPasswordField.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createLineBorder(Theme.BORDER_DEFAULT, 1, true),
                BorderFactory.createEmptyBorder(7, 10, 7, 10)
        ));
        nasPasswordField.setPreferredSize(new Dimension(180, 34));

        nasPasswordHintLabel = new JLabel();
        nasPasswordHintLabel.setFont(Theme.FONT_SMALL);
        refreshNasPasswordHint();

        Theme.ModernButton clearCredsBtn = Theme.ModernButton.dangerGhost("清除凭据");
        clearCredsBtn.addActionListener(e -> {
            nasPasswordField.setText("");
            nasClearSavedSecret = true;
            config.getNas().setEncryptedSecret("");
            config.getNas().setEncryptedWebdavSecret("");
            config.getNas().setEncryptedDeviceToken("");
            taskManager.getNasFileService().resetSession();
            refreshNasPasswordHint();
        });

        JPanel authRow = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 0));
        authRow.setOpaque(false);
        authRow.add(nasUserField);
        authRow.add(mutedLabel("密码:"));
        authRow.add(nasPasswordField);
        authRow.add(nasPasswordHintLabel);
        authRow.add(clearCredsBtn);
        addRow(nasForm, gbc, r++, "账号与凭据", authRow);

        nasCertStatusLabel = new JLabel();
        nasCertStatusLabel.setFont(Theme.FONT_SMALL);
        refreshNasCertLabel();

        Theme.ModernButton clearPinBtn = Theme.ModernButton.ghost("清除证书指纹");
        clearPinBtn.addActionListener(e -> {
            nasPendingTrustedCertSha256 = "";
            config.getNas().setTrustedCertSha256("");
            refreshNasCertLabel();
        });

        nasTestBtn = Theme.ModernButton.secondary("测试连接");
        nasTestBtn.addActionListener(e -> runNasConnectionTest(null));

        nasTestResultLabel = new JLabel(" ");
        nasTestResultLabel.setFont(Theme.FONT_SMALL);
        nasTestResultLabel.setForeground(Theme.TEXT_MUTED);

        JPanel certRow = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 0));
        certRow.setOpaque(false);
        certRow.add(nasTestBtn);
        certRow.add(nasCertStatusLabel);
        certRow.add(clearPinBtn);
        addRow(nasForm, gbc, r++, "连通与证书", certRow);
        addRow(nasForm, gbc, r++, "检测结果", nasTestResultLabel);

        nasDefaultRemoteDirField = Theme.createDarkTextField("例如 /downloads 或 /video");
        nasDefaultRemoteDirField.setText(nasCfg.getDefaultRemoteDir());
        Theme.ModernButton browseNasDirBtn = Theme.ModernButton.secondary("浏览 NAS...");
        browseNasDirBtn.addActionListener(e -> openNasRemoteFolderPicker());
        addRow(nasForm, gbc, r++, "默认远端目录", wrapWithButton(nasDefaultRemoteDirField, browseNasDirBtn));

        nasAutoUploadCheck = createDarkCheck("视频 / 直链 / BT 下载完成后自动上传到群晖 NAS", nasCfg.isAutoUploadAfterDownload());
        nasDeleteLocalCheck = createDarkCheck("上传验证成功后自动删除本地副本", nasCfg.isDeleteLocalAfterUpload());
        nasDeleteLocalCheck.setEnabled(nasCfg.isAutoUploadAfterDownload());
        nasAutoUploadCheck.addActionListener(e -> nasDeleteLocalCheck.setEnabled(nasAutoUploadCheck.isSelected()));
        JPanel autoUploadRow = new JPanel(new FlowLayout(FlowLayout.LEFT, 10, 0));
        autoUploadRow.setOpaque(false);
        autoUploadRow.add(nasAutoUploadCheck);
        autoUploadRow.add(nasDeleteLocalCheck);
        addRow(nasForm, gbc, r++, "完成后自动上传", autoUploadRow);

        nasConflictCombo = new JComboBox<String>(new String[]{
                "自动重命名（保留旧文件）",
                "覆盖同名远端文件",
                "跳过已存在的同名文件"
        });
        Theme.styleDarkComboBox(nasConflictCombo);
        nasConflictCombo.setPreferredSize(new Dimension(220, 32));
        nasConflictCombo.setSelectedIndex(conflictToIndex(nasCfg.getConflictPolicy()));

        nasStagingModeCombo = new JComboBox<String>(new String[]{
                "自动检测 UNC/映射盘（推荐）",
                "始终先本地暂存再写入",
                "禁用本地暂存"
        });
        Theme.styleDarkComboBox(nasStagingModeCombo);
        nasStagingModeCombo.setPreferredSize(new Dimension(220, 32));
        nasStagingModeCombo.setSelectedIndex(stagingToIndex(nasCfg.getStagingMode()));

        JPanel nasPolicyRow = new JPanel(new FlowLayout(FlowLayout.LEFT, 10, 0));
        nasPolicyRow.setOpaque(false);
        nasPolicyRow.add(mutedLabel("远端冲突:"));
        nasPolicyRow.add(nasConflictCombo);
        nasPolicyRow.add(mutedLabel("SMB 暂存:"));
        nasPolicyRow.add(nasStagingModeCombo);
        addRow(nasForm, gbc, r++, "策略与暂存", nasPolicyRow);

        nasStagingDirField = Theme.createDarkTextField("留空默认 ~/.ytdl/staging（绝不使用系统临时目录 %TEMP%）");
        nasStagingDirField.setText(nasCfg.getLocalStagingDir());
        Theme.ModernButton browseStagingBtn = Theme.ModernButton.secondary("浏览...");
        browseStagingBtn.addActionListener(e -> chooseDirectory(nasStagingDirField));
        addRow(nasForm, gbc, r++, "本地暂存目录", wrapWithButton(nasStagingDirField, browseStagingBtn));

        nasEncrypted143Check = createDarkCheck(
                "群晖加密共享文件夹模式（严格截断文件名 ≤ 143 字节 UTF-8，防止 eCryptfs 写入报错）",
                nasCfg.isSynologyEncryptedMode());
        addRow(nasForm, gbc, r++, "加密目录兼容", nasEncrypted143Check);

        nasCard.add(nasForm, BorderLayout.CENTER);
        content.add(nasCard);
        content.add(Box.createVerticalStrut(14));

        // --- Card 3: Bilibili Account ---
        Theme.RoundedCardPanel biliCard = createSectionCard("Bilibili 账号会话");
        JPanel biliBody = new JPanel(new BorderLayout(12, 0));
        biliBody.setOpaque(false);

        biliStatusLabel = new JLabel();
        biliStatusLabel.setFont(Theme.FONT_BODY);
        biliStatusLabel.setIconTextGap(8);
        refreshBilibiliStatus();

        JPanel biliBtns = new JPanel(new FlowLayout(FlowLayout.RIGHT, 8, 0));
        biliBtns.setOpaque(false);

        Theme.ModernButton qrBtn = Theme.ModernButton.secondary("扫码登录 B站");
        qrBtn.addActionListener(e -> openBilibiliQr());

        Theme.ModernButton logoutBtn = Theme.ModernButton.dangerGhost("清除登录状态");
        logoutBtn.addActionListener(e -> {
            BilibiliSessionStore.clearSavedCookies();
            refreshBilibiliStatus();
            if (onSavedCallback != null) {
                onSavedCallback.run();
            }
        });

        biliBtns.add(qrBtn);
        biliBtns.add(logoutBtn);

        biliBody.add(biliStatusLabel, BorderLayout.CENTER);
        biliBody.add(biliBtns, BorderLayout.EAST);
        biliCard.add(biliBody, BorderLayout.CENTER);

        content.add(biliCard);
        content.add(Box.createVerticalGlue());

        JScrollPane scroll = new JScrollPane(content);
        Theme.styleDarkScrollPane(scroll, Theme.BG_CANVAS);
        add(scroll, BorderLayout.CENTER);
    }

    public void syncFromConfig() {
        outputDirField.setText(config.getOutputDir());
        threadsSpinner.setValue(config.getThreads());
        concurrentSpinner.setValue(config.getMaxConcurrentTasks());
        overwriteCheck.setSelected(config.isOverwrite());
        if (config.getProxyMode() == GuiConfig.ProxyMode.MANUAL) {
            proxyModeCombo.setSelectedIndex(1);
        } else if (config.getProxyMode() == GuiConfig.ProxyMode.DIRECT) {
            proxyModeCombo.setSelectedIndex(2);
        } else {
            proxyModeCombo.setSelectedIndex(0);
        }
        proxyUrlField.setText(config.getManualProxyUrl());
        proxyUrlField.setEnabled(proxyModeCombo.getSelectedIndex() == 1);
        cookiesField.setText(config.getCookiesPath());
        ffmpegField.setText(config.getFfmpegPath());
        directRateLimitField.setText(formatRateLimitForField(config.getDirectMaxDownBytesPerSec()));
        blockPrivateNetCheck.setSelected(config.isBlockPrivateNet());
        BtConfig bt = config.getBt();
        btPortSpinner.setValue(bt.getListenPort());
        btDhtCheck.setSelected(bt.isEnableDht());
        btLsdCheck.setSelected(bt.isEnableLsd());
        btMaxDownSpinner.setValue(bt.getMaxDownloadRateKBps());
        btMaxUpSpinner.setValue(bt.getMaxUploadRateKBps());
        btUploadSlotsSpinner.setValue(bt.getMaxUploadSlots());
        btMaxConnsSpinner.setValue(bt.getMaxConnections());
        btDiskQueueMbSpinner.setValue(bt.getMaxQueuedDiskBytesMB());
        btDiskThreadsSpinner.setValue(bt.getDiskIoThreads());
        btSparseCheck.setSelected(bt.isSparseAllocation());
        btOsCacheCheck.setSelected(bt.isEnableOsCache());
        btSeedCheck.setSelected(bt.isSeedAfterComplete());
        btSeedRatioSpinner.setValue(bt.getSeedRatioLimit());
        btSeedRatioSpinner.setEnabled(bt.isSeedAfterComplete());
        btProxyField.setText(bt.getBtProxyUrl());
        btDefaultTrackersCheck.setSelected(bt.isUseDefaultTrackers());
        btExtraTrackersArea.setText(bt.getExtraTrackers());

        NasConfig nas = config.getNas();
        nasEnabledCheck.setSelected(nas.isEnabled());
        nasProtocolCombo.setSelectedIndex(protocolToIndex(nas.getProtocol()));
        nasHostField.setText(nas.getHost());
        nasHttpsCheck.setSelected(nas.isUseHttps());
        nasPortSpinner.setValue(nas.getProtocol() == NasConfig.NasProtocol.WEBDAV
                ? nas.getWebdavPort() : nas.getPort());
        nasUserField.setText(nas.getUsername());
        nasPasswordField.setText("");
        nasClearSavedSecret = false;
        nasPendingTrustedCertSha256 = nas.getTrustedCertSha256();
        refreshNasPasswordHint();
        refreshNasCertLabel();
        nasDefaultRemoteDirField.setText(nas.getDefaultRemoteDir());
        nasAutoUploadCheck.setSelected(nas.isAutoUploadAfterDownload());
        nasDeleteLocalCheck.setSelected(nas.isDeleteLocalAfterUpload());
        nasDeleteLocalCheck.setEnabled(nas.isAutoUploadAfterDownload());
        nasConflictCombo.setSelectedIndex(conflictToIndex(nas.getConflictPolicy()));
        nasStagingModeCombo.setSelectedIndex(stagingToIndex(nas.getStagingMode()));
        nasStagingDirField.setText(nas.getLocalStagingDir());
        nasEncrypted143Check.setSelected(nas.isSynologyEncryptedMode());

        refreshBilibiliStatus();
    }

    public void refreshBilibiliStatus() {
        boolean loggedIn = BilibiliSessionStore.loadSavedCookieHeader() != null;
        if (loggedIn) {
            biliStatusLabel.setIcon(Icons.dot(9, Theme.ACCENT_GREEN));
            biliStatusLabel.setForeground(Theme.PILL_GREEN_FG);
            biliStatusLabel.setText("已登录 · 已保存本地 Cookie，可解锁 1080p / 4K 高画质");
        } else {
            biliStatusLabel.setIcon(Icons.dot(9, Theme.TEXT_MUTED));
            biliStatusLabel.setForeground(Theme.TEXT_SECONDARY);
            biliStatusLabel.setText("未登录 · 当前游客模式最高 480p，扫码一次即可自动保存");
        }
    }

    private void openBilibiliQr() {
        try {
            DownloadService svc = taskManager.createService();
            BilibiliQrDialog dlg = new BilibiliQrDialog(owner, svc);
            dlg.setVisible(true);
            refreshBilibiliStatus();
            if (onSavedCallback != null) {
                onSavedCallback.run();
            }
        } catch (Exception ex) {
            JOptionPane.showMessageDialog(this, "无法启动扫码登录: " + ex.getMessage(),
                    "错误", JOptionPane.ERROR_MESSAGE);
        }
    }

    private void onSave() {
        String outDir = outputDirField.getText().trim();
        if (outDir.isEmpty()) {
            JOptionPane.showMessageDialog(this, "下载目录不能为空。", "提示", JOptionPane.WARNING_MESSAGE);
            return;
        }
        int modeIdx = proxyModeCombo.getSelectedIndex();
        GuiConfig.ProxyMode mode = modeIdx == 1 ? GuiConfig.ProxyMode.MANUAL
                : (modeIdx == 2 ? GuiConfig.ProxyMode.DIRECT : GuiConfig.ProxyMode.AUTO);
        if (mode == GuiConfig.ProxyMode.MANUAL && proxyUrlField.getText().trim().isEmpty()) {
            JOptionPane.showMessageDialog(this, "手动代理模式下请输入代理地址。", "提示", JOptionPane.WARNING_MESSAGE);
            return;
        }

        long directMaxRate;
        String rawDirectRate = directRateLimitField.getText().trim();
        if (rawDirectRate.isEmpty()) {
            directMaxRate = 0L;
        } else {
            try {
                directMaxRate = TokenBucketRateLimiter.parseRateLimit(rawDirectRate);
            } catch (IllegalArgumentException ex) {
                JOptionPane.showMessageDialog(this,
                        "直链全局限速格式无效（示例：0、512K、5M、2MB/s）：\n" + ex.getMessage(),
                        "配置错误", JOptionPane.ERROR_MESSAGE);
                return;
            }
        }

        config.setOutputDir(outDir);
        config.setThreads(((Number) threadsSpinner.getValue()).intValue());
        config.setMaxConcurrentTasks(((Number) concurrentSpinner.getValue()).intValue());
        config.setProxyMode(mode);
        config.setManualProxyUrl(proxyUrlField.getText().trim());
        config.setCookiesPath(cookiesField.getText().trim());
        config.setFfmpegPath(ffmpegField.getText().trim());
        config.setOverwrite(overwriteCheck.isSelected());
        config.setDirectMaxDownBytesPerSec(directMaxRate);
        config.setBlockPrivateNet(blockPrivateNetCheck.isSelected());

        BtConfig bt = config.getBt();
        bt.setListenPort(((Number) btPortSpinner.getValue()).intValue());
        bt.setEnableDht(btDhtCheck.isSelected());
        bt.setEnableLsd(btLsdCheck.isSelected());
        bt.setMaxDownloadRateKBps(((Number) btMaxDownSpinner.getValue()).intValue());
        bt.setMaxUploadRateKBps(((Number) btMaxUpSpinner.getValue()).intValue());
        bt.setMaxUploadSlots(((Number) btUploadSlotsSpinner.getValue()).intValue());
        bt.setMaxConnections(((Number) btMaxConnsSpinner.getValue()).intValue());
        bt.setMaxQueuedDiskBytesMB(((Number) btDiskQueueMbSpinner.getValue()).intValue());
        bt.setDiskIoThreads(((Number) btDiskThreadsSpinner.getValue()).intValue());
        bt.setSparseAllocation(btSparseCheck.isSelected());
        bt.setEnableOsCache(btOsCacheCheck.isSelected());
        bt.setSeedAfterComplete(btSeedCheck.isSelected());
        bt.setSeedRatioLimit(((Number) btSeedRatioSpinner.getValue()).doubleValue());
        bt.setBtProxyUrl(btProxyField.getText().trim());
        bt.setUseDefaultTrackers(btDefaultTrackersCheck.isSelected());
        bt.setExtraTrackers(btExtraTrackersArea.getText());
        bt.normalize();

        NasConfig nas = config.getNas();
        nas.setEnabled(nasEnabledCheck.isSelected());
        NasConfig.NasProtocol proto = indexToProtocol(nasProtocolCombo.getSelectedIndex());
        nas.setProtocol(proto);
        nas.setHost(nasHostField.getText().trim());
        nas.setUseHttps(nasHttpsCheck.isSelected());
        int chosenPort = ((Number) nasPortSpinner.getValue()).intValue();
        if (proto == NasConfig.NasProtocol.WEBDAV) {
            nas.setWebdavPort(chosenPort);
        } else {
            nas.setPort(chosenPort);
        }
        nas.setUsername(nasUserField.getText().trim());
        nas.setTrustedCertSha256(nasPendingTrustedCertSha256);
        nas.setDefaultRemoteDir(nasDefaultRemoteDirField.getText().trim());
        nas.setAutoUploadAfterDownload(nasAutoUploadCheck.isSelected());
        nas.setDeleteLocalAfterUpload(nasAutoUploadCheck.isSelected() && nasDeleteLocalCheck.isSelected());
        nas.setConflictPolicy(indexToConflict(nasConflictCombo.getSelectedIndex()));
        nas.setStagingMode(indexToStaging(nasStagingModeCombo.getSelectedIndex()));
        nas.setLocalStagingDir(nasStagingDirField.getText().trim());
        nas.setSynologyEncryptedMode(nasEncrypted143Check.isSelected());

        char[] rawPwd = nasPasswordField.getPassword();
        if (rawPwd != null && rawPwd.length > 0) {
            String plainPwd = new String(rawPwd);
            java.util.Arrays.fill(rawPwd, '\0');
            try {
                String encrypted = taskManager.getNasFileService().getSecretStore().encrypt(plainPwd);
                nas.setEncryptedSecret(encrypted);
                nas.setEncryptedWebdavSecret(encrypted);
                nasClearSavedSecret = false;
                nasPasswordField.setText("");
            } catch (Exception ex) {
                JOptionPane.showMessageDialog(this, "加密保存 NAS 密码失败: " + ex.getMessage(),
                        "安全存储错误", JOptionPane.ERROR_MESSAGE);
                return;
            }
        } else if (nasClearSavedSecret) {
            nas.setEncryptedSecret("");
            nas.setEncryptedWebdavSecret("");
            nas.setEncryptedDeviceToken("");
            nasClearSavedSecret = false;
        }
        nas.normalize();
        taskManager.getNasFileService().resetSession();
        refreshNasPasswordHint();
        refreshNasCertLabel();

        try {
            config.resolveProxyConfig();
            taskManager.applyConfigChanges();
        } catch (IllegalArgumentException ex) {
            JOptionPane.showMessageDialog(this, "代理或 BT 参数格式无效: " + ex.getMessage(),
                    "配置错误", JOptionPane.ERROR_MESSAGE);
            return;
        }
        if (onSavedCallback != null) {
            onSavedCallback.run();
        }

        savedToastLabel.setVisible(true);
        Timer t = new Timer(2200, ev -> savedToastLabel.setVisible(false));
        t.setRepeats(false);
        t.start();
    }

    private Theme.RoundedCardPanel createSectionCard(String heading) {
        Theme.RoundedCardPanel card = new Theme.RoundedCardPanel(12);
        card.setLayout(new BorderLayout(0, 14));
        card.setBorder(BorderFactory.createEmptyBorder(18, 20, 18, 20));
        card.setAlignmentX(Component.LEFT_ALIGNMENT);
        card.setMaximumSize(new Dimension(Integer.MAX_VALUE, 360));

        JLabel title = new JLabel(heading);
        title.setFont(Theme.FONT_SECTION);
        title.setForeground(Theme.TEXT_PRIMARY);
        card.add(title, BorderLayout.NORTH);
        return card;
    }

    private JPanel createGridPanel() {
        JPanel p = new JPanel(new GridBagLayout());
        p.setOpaque(false);
        return p;
    }

    private GridBagConstraints createGbc() {
        GridBagConstraints gbc = new GridBagConstraints();
        gbc.insets = new Insets(6, 4, 6, 8);
        gbc.anchor = GridBagConstraints.WEST;
        gbc.fill = GridBagConstraints.HORIZONTAL;
        return gbc;
    }

    private void addRow(JPanel panel, GridBagConstraints gbc, int row, String labelText, Component comp) {
        gbc.gridy = row;
        gbc.gridx = 0;
        gbc.weightx = 0.0;
        JLabel label = new JLabel(labelText);
        label.setFont(Theme.FONT_SMALL_BOLD);
        label.setForeground(Theme.TEXT_SECONDARY);
        label.setPreferredSize(new Dimension(115, 24));
        panel.add(label, gbc);

        gbc.gridx = 1;
        gbc.weightx = 1.0;
        panel.add(comp, gbc);
    }

    private JLabel mutedLabel(String text) {
        JLabel l = new JLabel(text);
        l.setFont(Theme.FONT_SMALL);
        l.setForeground(Theme.TEXT_SECONDARY);
        return l;
    }

    private JCheckBox createDarkCheck(String text, boolean selected) {
        JCheckBox cb = new JCheckBox(text);
        cb.setOpaque(false);
        cb.setForeground(Theme.TEXT_SECONDARY);
        cb.setFont(Theme.FONT_SMALL);
        cb.setFocusPainted(false);
        cb.setSelected(selected);
        return cb;
    }

    private JSpinner createDarkSpinner(int value, int min, int max) {
        return createDarkSpinner(value, min, max, 68);
    }

    private JSpinner createDarkSpinner(int value, int min, int max, int width) {
        JSpinner sp = new JSpinner(new SpinnerNumberModel(value, min, max, 1));
        styleDarkSpinner(sp, width);
        return sp;
    }

    private void styleDarkSpinner(JSpinner sp, int width) {
        sp.setPreferredSize(new Dimension(width, 30));
        sp.setBorder(BorderFactory.createLineBorder(Theme.BORDER_DEFAULT, 1, true));
        if (sp.getEditor() instanceof JSpinner.DefaultEditor) {
            JSpinner.DefaultEditor ed = (JSpinner.DefaultEditor) sp.getEditor();
            ed.getTextField().setBackground(Theme.BG_INPUT);
            ed.getTextField().setForeground(Theme.TEXT_PRIMARY);
            ed.getTextField().setCaretColor(Theme.ACCENT_BLUE);
        }
    }

    private JPanel wrapWithButton(Component field, Theme.ModernButton btn) {
        JPanel p = new JPanel(new BorderLayout(8, 0));
        p.setOpaque(false);
        p.add(field, BorderLayout.CENTER);
        p.add(btn, BorderLayout.EAST);
        return p;
    }

    private void chooseDirectory(Theme.PlaceholderTextField target) {
        JFileChooser fc = new JFileChooser(new File(target.getText().trim()));
        fc.setFileSelectionMode(JFileChooser.DIRECTORIES_ONLY);
        fc.setDialogTitle("选择下载保存目录");
        if (fc.showOpenDialog(this) == JFileChooser.APPROVE_OPTION && fc.getSelectedFile() != null) {
            target.setText(fc.getSelectedFile().getAbsolutePath());
        }
    }

    private static String formatRateLimitForField(long bytesPerSec) {
        if (bytesPerSec <= 0L) {
            return "0";
        }
        if (bytesPerSec % (1024L * 1024L) == 0L) {
            return (bytesPerSec / (1024L * 1024L)) + "M";
        }
        if (bytesPerSec % 1024L == 0L) {
            return (bytesPerSec / 1024L) + "K";
        }
        return String.valueOf(bytesPerSec);
    }

    private void chooseFile(Theme.PlaceholderTextField target, String title) {
        JFileChooser fc = new JFileChooser();
        fc.setFileSelectionMode(JFileChooser.FILES_ONLY);
        fc.setDialogTitle(title);
        if (fc.showOpenDialog(this) == JFileChooser.APPROVE_OPTION && fc.getSelectedFile() != null) {
            target.setText(fc.getSelectedFile().getAbsolutePath());
        }
    }

    private NasConfig buildPreviewNasConfig() {
        NasConfig preview = new NasConfig();
        NasConfig current = config.getNas();
        preview.setEnabled(true);
        NasConfig.NasProtocol proto = indexToProtocol(nasProtocolCombo.getSelectedIndex());
        preview.setProtocol(proto);
        preview.setHost(nasHostField.getText().trim());
        preview.setUseHttps(nasHttpsCheck.isSelected());
        int port = ((Number) nasPortSpinner.getValue()).intValue();
        if (proto == NasConfig.NasProtocol.WEBDAV) {
            preview.setWebdavPort(port);
            preview.setPort(current.getPort());
        } else {
            preview.setPort(port);
            preview.setWebdavPort(current.getWebdavPort());
        }
        preview.setWebdavBasePath(current.getWebdavBasePath());
        preview.setUsername(nasUserField.getText().trim());
        preview.setEncryptedSecret(nasClearSavedSecret ? "" : current.getEncryptedSecret());
        preview.setEncryptedWebdavSecret(nasClearSavedSecret ? "" : current.getEncryptedWebdavSecret());
        preview.setEncryptedDeviceToken(nasClearSavedSecret ? "" : current.getEncryptedDeviceToken());
        preview.setDeviceName(current.getDeviceName());
        preview.setTrustedCertSha256(nasPendingTrustedCertSha256);
        preview.setNasProxyUrl(current.getNasProxyUrl());
        preview.setDefaultRemoteDir(nasDefaultRemoteDirField.getText().trim());
        preview.normalize();
        return preview;
    }

    private String readTempPasswordOverride() {
        char[] chars = nasPasswordField.getPassword();
        if (chars == null || chars.length == 0) {
            return null;
        }
        String pwd = new String(chars);
        java.util.Arrays.fill(chars, '\0');
        return pwd;
    }

    private void runNasConnectionTest(final String otpCode) {
        final NasConfig preview = buildPreviewNasConfig();
        if (preview.getProtocol() != NasConfig.NasProtocol.SMB_STAGING && preview.getHost().isEmpty()) {
            nasTestResultLabel.setForeground(Theme.ACCENT_AMBER);
            nasTestResultLabel.setText("请先填写群晖 NAS 主机地址或局域网 IP");
            return;
        }
        final String pwdOverride = readTempPasswordOverride();
        nasTestBtn.setEnabled(false);
        nasTestResultLabel.setForeground(Theme.TEXT_SECONDARY);
        nasTestResultLabel.setText("正在连接群晖 NAS 进行检测...");

        new SwingWorker<NasFileService.ConnectionTestResult, Void>() {
            @Override
            protected NasFileService.ConnectionTestResult doInBackground() throws Exception {
                return taskManager.getNasFileService().testConnection(preview, pwdOverride, otpCode);
            }

            @Override
            protected void done() {
                nasTestBtn.setEnabled(true);
                try {
                    NasFileService.ConnectionTestResult res = get();
                    // Persist newly received trusted device token (did) back into live config
                    if (res.isSavedTrustedDeviceToken() && !preview.getEncryptedDeviceToken().isEmpty()) {
                        config.getNas().setEncryptedDeviceToken(preview.getEncryptedDeviceToken());
                        config.save();
                    }
                    String text = "✓ " + res.getSummary();
                    if (!res.getWarning().isEmpty()) {
                        text += "  [提示: " + res.getWarning() + "]";
                    }
                    nasTestResultLabel.setForeground(Theme.PILL_GREEN_FG);
                    nasTestResultLabel.setText(text);
                } catch (Exception ex) {
                    Throwable cause = ex.getCause() != null ? ex.getCause() : ex;
                    if (cause instanceof NasTlsException) {
                        NasTlsException tlsEx = (NasTlsException) cause;
                        if (NasCertTrustDialog.showAndConfirm(SettingsPanel.this, tlsEx)) {
                            nasPendingTrustedCertSha256 = tlsEx.getSha256Fingerprint();
                            config.getNas().setTrustedCertSha256(nasPendingTrustedCertSha256);
                            config.save();
                            refreshNasCertLabel();
                            runNasConnectionTest(otpCode);
                            return;
                        }
                        nasTestResultLabel.setForeground(Theme.ACCENT_AMBER);
                        nasTestResultLabel.setText("已取消信任自签名证书");
                        return;
                    }
                    if (cause instanceof SynologyApiException && ((SynologyApiException) cause).isOtpRequired()) {
                        String code = NasOtpDialog.promptOtp(SettingsPanel.this, preview.getUsername());
                        if (code != null && !code.isEmpty()) {
                            runNasConnectionTest(code);
                            return;
                        }
                        nasTestResultLabel.setForeground(Theme.ACCENT_AMBER);
                        nasTestResultLabel.setText("已取消双重验证 (2FA)");
                        return;
                    }
                    nasTestResultLabel.setForeground(Theme.ACCENT_RED);
                    nasTestResultLabel.setText("连接失败: " + (cause.getMessage() != null ? cause.getMessage() : cause.getClass().getSimpleName()));
                }
            }
        }.execute();
    }

    private void openNasRemoteFolderPicker() {
        NasConfig preview = buildPreviewNasConfig();
        if (preview.getProtocol() == NasConfig.NasProtocol.SMB_STAGING) {
            JOptionPane.showMessageDialog(this, "当前协议为仅 SMB 暂存模式，无需选择远端目录。",
                    "提示", JOptionPane.INFORMATION_MESSAGE);
            return;
        }
        if (preview.getHost().isEmpty()) {
            JOptionPane.showMessageDialog(this, "请先填写群晖 NAS 服务器地址。",
                    "提示", JOptionPane.WARNING_MESSAGE);
            return;
        }
        String chosen = NasRemoteFolderDialog.chooseFolder(
                this,
                taskManager.getNasFileService(),
                preview,
                readTempPasswordOverride(),
                nasDefaultRemoteDirField.getText().trim());
        if (chosen != null && !chosen.isEmpty()) {
            nasDefaultRemoteDirField.setText(chosen);
        }
    }

    private void refreshNasPasswordHint() {
        boolean hasSaved = !nasClearSavedSecret
                && (!config.getNas().getEncryptedSecret().isEmpty()
                || !config.getNas().getEncryptedWebdavSecret().isEmpty());
        if (hasSaved) {
            nasPasswordHintLabel.setForeground(Theme.PILL_GREEN_FG);
            nasPasswordHintLabel.setText("已加密保存（留空不变）");
        } else {
            nasPasswordHintLabel.setForeground(Theme.TEXT_MUTED);
            nasPasswordHintLabel.setText("未保存密码");
        }
    }

    private void refreshNasCertLabel() {
        if (nasPendingTrustedCertSha256 != null && !nasPendingTrustedCertSha256.trim().isEmpty()) {
            String fp = nasPendingTrustedCertSha256.trim();
            String shortFp = fp.length() > 26 ? fp.substring(0, 26) + "..." : fp;
            nasCertStatusLabel.setForeground(Theme.PILL_GREEN_FG);
            nasCertStatusLabel.setText("已固定 SHA-256: " + shortFp);
        } else {
            nasCertStatusLabel.setForeground(Theme.TEXT_MUTED);
            nasCertStatusLabel.setText("未固定证书（首次 HTTPS 连接弹窗验证）");
        }
    }

    private static int protocolToIndex(NasConfig.NasProtocol p) {
        if (p == NasConfig.NasProtocol.WEBDAV) {
            return 1;
        }
        if (p == NasConfig.NasProtocol.SMB_STAGING) {
            return 2;
        }
        return 0;
    }

    private static NasConfig.NasProtocol indexToProtocol(int idx) {
        if (idx == 1) {
            return NasConfig.NasProtocol.WEBDAV;
        }
        if (idx == 2) {
            return NasConfig.NasProtocol.SMB_STAGING;
        }
        return NasConfig.NasProtocol.DSM_API;
    }

    private static int conflictToIndex(NasConfig.RemoteConflictPolicy p) {
        if (p == NasConfig.RemoteConflictPolicy.OVERWRITE) {
            return 1;
        }
        if (p == NasConfig.RemoteConflictPolicy.SKIP) {
            return 2;
        }
        return 0;
    }

    private static NasConfig.RemoteConflictPolicy indexToConflict(int idx) {
        if (idx == 1) {
            return NasConfig.RemoteConflictPolicy.OVERWRITE;
        }
        if (idx == 2) {
            return NasConfig.RemoteConflictPolicy.SKIP;
        }
        return NasConfig.RemoteConflictPolicy.AUTO_RENAME;
    }

    private static int stagingToIndex(NasConfig.StagingMode m) {
        if (m == NasConfig.StagingMode.ALWAYS) {
            return 1;
        }
        if (m == NasConfig.StagingMode.DISABLED) {
            return 2;
        }
        return 0;
    }

    private static NasConfig.StagingMode indexToStaging(int idx) {
        if (idx == 1) {
            return NasConfig.StagingMode.ALWAYS;
        }
        if (idx == 2) {
            return NasConfig.StagingMode.DISABLED;
        }
        return NasConfig.StagingMode.AUTO;
    }
}
