package com.ytdl.gui;

import com.ytdl.DownloadService;
import com.ytdl.bilibili.BilibiliSessionStore;
import com.ytdl.bt.TorrentMetadata;
import com.ytdl.cli.CliOptions;
import com.ytdl.cli.CliParser;
import com.ytdl.download.ChecksumVerifier;
import com.ytdl.net.DirectFileMetadata;
import com.ytdl.net.HttpHelper;
import com.ytdl.net.InputClassifier;
import com.ytdl.util.FormatUtils;
import com.ytdl.youtube.VideoInfo;

import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.JComboBox;
import javax.swing.JFileChooser;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTextArea;
import javax.swing.SwingUtilities;
import javax.swing.Timer;
import javax.swing.TransferHandler;
import javax.swing.filechooser.FileNameExtensionFilter;
import java.awt.BorderLayout;
import java.awt.CardLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.Desktop;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.GridLayout;
import java.awt.Insets;
import java.awt.Toolkit;
import java.awt.datatransfer.DataFlavor;
import java.awt.event.FocusAdapter;
import java.awt.event.FocusEvent;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Antigravity-inspired desktop workspace with left navigation sidebar, floating URL composer,
 * real-time multi-task download feed, dedicated terminal log view, and inline settings page.
 */
public final class MainWindow extends JFrame {

    private enum NavPage {
        ALL_TASKS,
        ACTIVE_TASKS,
        COMPLETED_TASKS,
        SYNOLOGY_NAS,
        TORRENT_SEARCH,
        LOGS,
        SETTINGS
    }

    private static final DateTimeFormatter TIME_FMT = DateTimeFormatter.ofPattern("HH:mm:ss");

    private static final String[] QUALITY_LABELS = {
            "最佳画质 (推荐)",
            "4K 超清 · 2160p",
            "2K 超清 · 1440p",
            "1080p 全高清",
            "720p 高清",
            "480p 标清",
            "360p 快速直下",
            "仅音频 · M4A"
    };
    private static final String[] QUALITY_VALUES = {
            "best", "2160p", "1440p", "1080p", "720p", "480p", "progressive", "audio"
    };

    private final GuiConfig config;
    private final DownloadTaskManager taskManager;

    // Sidebar navigation
    private final Theme.SidebarNavItem navAllBtn;
    private final Theme.SidebarNavItem navActiveBtn;
    private final Theme.SidebarNavItem navCompletedBtn;
    private final Theme.SidebarNavItem navNasBtn;
    private final Theme.SidebarNavItem navSearchBtn;
    private final Theme.SidebarNavItem navLogsBtn;
    private final Theme.SidebarNavItem navSettingsBtn;

    // Sidebar status dock
    private final JLabel sidebarSpeedValue;
    private final JLabel sidebarActiveHint;
    private final Theme.PillBadge engineBadge;
    private final Theme.ModernButton snailModeBtn;
    private final Theme.ModernButton biliStatusBtn;

    // Workspace CardLayout
    private final CardLayout workspaceCards = new CardLayout();
    private final JPanel workspaceHost = new JPanel(workspaceCards);
    private NavPage currentPage = NavPage.ALL_TASKS;

    // Downloads page widgets
    private final JLabel pageHeadingLabel;
    private final Theme.RoundedCardPanel composerCard;
    private final Theme.PlaceholderTextField urlField;
    private final Theme.ModernButton parseBtn;
    private final Theme.ModernButton quickDownloadBtn;
    private final JComboBox<String> qualityCombo;
    private final Theme.ModernButton directModeBtn;
    private final Theme.ModernButton customFmtBtn;
    private final Theme.ModernButton autoUploadNasBtn;
    private final Theme.ModernButton outputDirChipBtn;

    private final Theme.RoundedCardPanel previewCard;
    private final JLabel previewTitleLabel;
    private final JLabel previewMetaLabel;
    private final Theme.ModernButton parseAsBtBtn;
    private final JPanel directOptionsPanel;
    private final Theme.PlaceholderTextField directFilenameField;
    private final Theme.PlaceholderTextField directChecksumField;
    private final Theme.PlaceholderTextField directRefererField;
    private final Theme.PlaceholderTextField directHeadersField;
    private final JPanel biliNoticeBar;
    private final JLabel biliNoticeLabel;
    private final Theme.ModernButton noticeLoginBtn;

    private final JPanel taskListContainer;
    private final Map<String, TaskCardPanel> cardMap = new LinkedHashMap<String, TaskCardPanel>();
    private final Set<String> dirtyTaskIds = ConcurrentHashMap.newKeySet();

    // NAS, Search, Logs & Settings pages
    private final SynologyNasPanel synologyNasPanel;
    private final TorrentSearchPanel torrentSearchPanel;
    private final JTextArea logArea;
    private final SettingsPanel settingsPanel;

    private volatile boolean composerUploadToNas;

    private volatile VideoInfo currentParsedInfo;
    private volatile TorrentMetadata currentParsedTorrent;
    private volatile DirectFileMetadata currentParsedDirect;
    private volatile String currentParsedUrl;
    private volatile String customFormatSpec;
    private volatile String customBtFilesSpec;
    private volatile boolean forceDirectMode;
    private final Timer uiRefreshTimer;

    public MainWindow(CliOptions initialCliOptions) {
        super("YTDL Studio · 视频下载工作台 v" + CliParser.APP_VERSION);
        this.config = GuiConfig.load(initialCliOptions);
        this.taskManager = new DownloadTaskManager(config, new TaskStore());

        setDefaultCloseOperation(DO_NOTHING_ON_CLOSE);
        setMinimumSize(new Dimension(980, 680));
        setPreferredSize(new Dimension(1120, 760));

        JPanel root = new JPanel(new BorderLayout());
        root.setBackground(Theme.BG_CANVAS);

        // ==================================================================
        // 1. Left Sidebar (Antigravity Navigation Rail + Live Status Dock)
        // ==================================================================
        JPanel sidebar = new JPanel(new BorderLayout());
        sidebar.setBackground(Theme.BG_SIDEBAR);
        sidebar.setPreferredSize(new Dimension(232, 0));
        sidebar.setBorder(BorderFactory.createMatteBorder(0, 0, 0, 1, Theme.BORDER_SUBTLE));

        // Brand header
        JPanel brandPanel = new JPanel(new FlowLayout(FlowLayout.LEFT, 10, 0));
        brandPanel.setOpaque(false);
        brandPanel.setBorder(BorderFactory.createEmptyBorder(20, 16, 18, 16));

        JLabel logoIcon = new JLabel(Icons.appLogo(28));
        JPanel brandText = new JPanel();
        brandText.setLayout(new BoxLayout(brandText, BoxLayout.Y_AXIS));
        brandText.setOpaque(false);
        JLabel brandTitle = new JLabel("YTDL Studio");
        brandTitle.setFont(Theme.FONT_TITLE);
        brandTitle.setForeground(Theme.TEXT_PRIMARY);
        JLabel brandSub = new JLabel("v" + CliParser.APP_VERSION + " · Multi-Stream");
        brandSub.setFont(Theme.FONT_SMALL_BOLD);
        brandSub.setForeground(Theme.TEXT_MUTED);
        brandText.add(brandTitle);
        brandText.add(brandSub);

        brandPanel.add(logoIcon);
        brandPanel.add(brandText);
        sidebar.add(brandPanel, BorderLayout.NORTH);

        // Nav list
        JPanel navList = new JPanel();
        navList.setLayout(new BoxLayout(navList, BoxLayout.Y_AXIS));
        navList.setOpaque(false);
        navList.setBorder(BorderFactory.createEmptyBorder(4, 12, 12, 12));

        navList.add(sidebarSectionLabel("下载队列"));
        navList.add(Box.createVerticalStrut(6));

        navAllBtn = new Theme.SidebarNavItem("全部任务", Icons.download(15, Theme.TEXT_SECONDARY));
        navActiveBtn = new Theme.SidebarNavItem("进行中 / 暂停", Icons.bolt(15, Theme.TEXT_SECONDARY));
        navCompletedBtn = new Theme.SidebarNavItem("已完成", Icons.checkCircle(15, Theme.TEXT_SECONDARY));

        navAllBtn.addActionListener(e -> switchPage(NavPage.ALL_TASKS));
        navActiveBtn.addActionListener(e -> switchPage(NavPage.ACTIVE_TASKS));
        navCompletedBtn.addActionListener(e -> switchPage(NavPage.COMPLETED_TASKS));

        navList.add(navAllBtn);
        navList.add(Box.createVerticalStrut(3));
        navList.add(navActiveBtn);
        navList.add(Box.createVerticalStrut(3));
        navList.add(navCompletedBtn);

        navList.add(Box.createVerticalStrut(18));
        navList.add(sidebarSectionLabel("工作台"));
        navList.add(Box.createVerticalStrut(6));

        navNasBtn = new Theme.SidebarNavItem("群晖 NAS", Icons.nasServer(15, Theme.TEXT_SECONDARY));
        navSearchBtn = new Theme.SidebarNavItem("种子搜索", Icons.search(15, Theme.TEXT_SECONDARY));
        navLogsBtn = new Theme.SidebarNavItem("活动日志", Icons.terminal(15, Theme.TEXT_SECONDARY));
        navSettingsBtn = new Theme.SidebarNavItem("偏好设置", Icons.sliders(15, Theme.TEXT_SECONDARY));

        navNasBtn.addActionListener(e -> switchPage(NavPage.SYNOLOGY_NAS));
        navSearchBtn.addActionListener(e -> switchPage(NavPage.TORRENT_SEARCH));
        navLogsBtn.addActionListener(e -> switchPage(NavPage.LOGS));
        navSettingsBtn.addActionListener(e -> switchPage(NavPage.SETTINGS));

        navList.add(navNasBtn);
        navList.add(Box.createVerticalStrut(3));
        navList.add(navSearchBtn);
        navList.add(Box.createVerticalStrut(3));
        navList.add(navLogsBtn);
        navList.add(Box.createVerticalStrut(3));
        navList.add(navSettingsBtn);
        navList.add(Box.createVerticalGlue());

        sidebar.add(navList, BorderLayout.CENTER);

        // Bottom live status dock inside sidebar
        JPanel statusDock = new JPanel();
        statusDock.setLayout(new BoxLayout(statusDock, BoxLayout.Y_AXIS));
        statusDock.setOpaque(false);
        statusDock.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createMatteBorder(1, 0, 0, 0, Theme.BORDER_SUBTLE),
                BorderFactory.createEmptyBorder(14, 14, 16, 14)
        ));

        Theme.RoundedCardPanel speedCard = new Theme.RoundedCardPanel(10);
        speedCard.setBackground(Theme.BG_INPUT);
        speedCard.setBorderColor(Theme.BORDER_SUBTLE);
        speedCard.setLayout(new BorderLayout(0, 4));
        speedCard.setBorder(BorderFactory.createEmptyBorder(10, 12, 10, 12));
        speedCard.setAlignmentX(Component.LEFT_ALIGNMENT);
        speedCard.setMaximumSize(new Dimension(Integer.MAX_VALUE, 64));

        JLabel speedTitle = new JLabel("实时总速率");
        speedTitle.setFont(Theme.FONT_SMALL_BOLD);
        speedTitle.setForeground(Theme.TEXT_MUTED);

        sidebarSpeedValue = new JLabel("空闲");
        sidebarSpeedValue.setFont(Theme.FONT_MONO);
        sidebarSpeedValue.setForeground(Theme.TEXT_PRIMARY);

        sidebarActiveHint = new JLabel("断点续传已就绪");
        sidebarActiveHint.setFont(Theme.FONT_SMALL_BOLD);
        sidebarActiveHint.setForeground(Theme.TEXT_MUTED);

        speedCard.add(speedTitle, BorderLayout.NORTH);
        speedCard.add(sidebarSpeedValue, BorderLayout.CENTER);
        speedCard.add(sidebarActiveHint, BorderLayout.SOUTH);

        statusDock.add(speedCard);
        statusDock.add(Box.createVerticalStrut(10));

        JPanel engineRow = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0));
        engineRow.setOpaque(false);
        engineRow.setAlignmentX(Component.LEFT_ALIGNMENT);
        engineBadge = new Theme.PillBadge("Pure-Java MP4", Theme.PILL_BLUE_BG, Theme.PILL_BLUE_FG);
        engineRow.add(engineBadge);
        statusDock.add(engineRow);
        statusDock.add(Box.createVerticalStrut(8));

        snailModeBtn = Theme.ModernButton.subtlePill("蜗牛模式: 关");
        snailModeBtn.setHorizontalAlignment(JLabel.LEFT);
        snailModeBtn.setAlignmentX(Component.LEFT_ALIGNMENT);
        snailModeBtn.setMaximumSize(new Dimension(Integer.MAX_VALUE, 32));
        snailModeBtn.setToolTipText("一键切换直链全局低速模式（512 KB/s），不覆盖设置中的默认限速");
        snailModeBtn.addActionListener(e -> {
            taskManager.setSnailModeEnabled(!taskManager.isSnailModeEnabled());
            refreshSnailModeButton();
            updateSidebarMetrics(taskManager.getTasks());
        });
        statusDock.add(snailModeBtn);
        statusDock.add(Box.createVerticalStrut(6));

        biliStatusBtn = Theme.ModernButton.subtlePill("B站扫码登录");
        biliStatusBtn.setHorizontalAlignment(JLabel.LEFT);
        biliStatusBtn.setAlignmentX(Component.LEFT_ALIGNMENT);
        biliStatusBtn.setMaximumSize(new Dimension(Integer.MAX_VALUE, 32));
        biliStatusBtn.addActionListener(e -> openBilibiliQrLoginAndRefresh());
        statusDock.add(biliStatusBtn);

        sidebar.add(statusDock, BorderLayout.SOUTH);
        root.add(sidebar, BorderLayout.WEST);

        // ==================================================================
        // 2. Right Main Workspace
        // ==================================================================
        workspaceHost.setBackground(Theme.BG_CANVAS);

        // --- Page A: Downloads Workspace ---
        JPanel downloadsPage = new JPanel(new BorderLayout(0, 16));
        downloadsPage.setBackground(Theme.BG_CANVAS);
        downloadsPage.setBorder(BorderFactory.createEmptyBorder(22, 28, 20, 28));

        // Top page header + batch actions
        JPanel topBar = new JPanel(new BorderLayout(12, 0));
        topBar.setOpaque(false);

        pageHeadingLabel = new JLabel("全部任务");
        pageHeadingLabel.setFont(Theme.FONT_HERO);
        pageHeadingLabel.setForeground(Theme.TEXT_PRIMARY);

        JPanel batchActions = new JPanel(new FlowLayout(FlowLayout.RIGHT, 6, 0));
        batchActions.setOpaque(false);

        Theme.ModernButton pauseAllBtn = Theme.ModernButton.ghost("全部暂停");
        pauseAllBtn.addActionListener(e -> taskManager.pauseAll());

        Theme.ModernButton resumeAllBtn = Theme.ModernButton.ghost("全部继续");
        resumeAllBtn.addActionListener(e -> taskManager.resumeAll());

        Theme.ModernButton clearDoneBtn = Theme.ModernButton.ghost("清除已完成");
        clearDoneBtn.addActionListener(e -> taskManager.clearCompleted());

        Theme.ModernButton openOutBtn = Theme.ModernButton.secondary("打开目录");
        openOutBtn.setIcon(Icons.folder(13, Theme.TEXT_SECONDARY));
        openOutBtn.setIconTextGap(6);
        openOutBtn.addActionListener(e -> openDefaultOutputDirectory());

        batchActions.add(pauseAllBtn);
        batchActions.add(resumeAllBtn);
        batchActions.add(clearDoneBtn);
        batchActions.add(Box.createHorizontalStrut(4));
        batchActions.add(openOutBtn);

        topBar.add(pageHeadingLabel, BorderLayout.WEST);
        topBar.add(batchActions, BorderLayout.EAST);

        // Composer + Preview stack
        JPanel upperStack = new JPanel();
        upperStack.setLayout(new BoxLayout(upperStack, BoxLayout.Y_AXIS));
        upperStack.setOpaque(false);

        topBar.setAlignmentX(Component.LEFT_ALIGNMENT);
        upperStack.add(topBar);
        upperStack.add(Box.createVerticalStrut(16));

        // Antigravity-style Floating Command Composer Card
        composerCard = new Theme.RoundedCardPanel(14);
        composerCard.setBackground(Theme.BG_CARD);
        composerCard.setBorderColor(Theme.BORDER_DEFAULT);
        composerCard.setLayout(new BorderLayout(0, 0));
        composerCard.setAlignmentX(Component.LEFT_ALIGNMENT);
        composerCard.setMaximumSize(new Dimension(Integer.MAX_VALUE, 114));

        // Composer input line (borderless inside card)
        urlField = new Theme.PlaceholderTextField("粘贴单个/多行链接（YouTube / B站 / HTTP直链 / 磁力），或拖入 .torrent / .txt 批量文件...");
        urlField.setFont(Theme.FONT_BODY);
        urlField.setForeground(Theme.TEXT_PRIMARY);
        urlField.setBackground(Theme.BG_CARD);
        urlField.setCaretColor(Theme.ACCENT_BLUE);
        urlField.setSelectionColor(Theme.PILL_BLUE_BG);
        urlField.setSelectedTextColor(Theme.TEXT_PRIMARY);
        urlField.setOpaque(false);
        urlField.setBorder(BorderFactory.createEmptyBorder(14, 18, 12, 18));
        urlField.addActionListener(e -> parseCurrentUrl());
        urlField.addFocusListener(new FocusAdapter() {
            @Override
            public void focusGained(FocusEvent e) {
                composerCard.setBorderColor(Theme.BORDER_FOCUS);
            }

            @Override
            public void focusLost(FocusEvent e) {
                composerCard.setBorderColor(Theme.BORDER_DEFAULT);
            }
        });
        composerCard.add(urlField, BorderLayout.CENTER);

        // Composer bottom action strip
        JPanel composerFooter = new JPanel(new BorderLayout(10, 0));
        composerFooter.setOpaque(false);
        composerFooter.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createMatteBorder(1, 0, 0, 0, Theme.BORDER_SUBTLE),
                BorderFactory.createEmptyBorder(9, 14, 10, 14)
        ));

        JPanel composerLeft = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 0));
        composerLeft.setOpaque(false);

        qualityCombo = new JComboBox<String>(QUALITY_LABELS);
        Theme.styleDarkComboBox(qualityCombo);
        qualityCombo.setPreferredSize(new Dimension(148, 30));
        qualityCombo.addActionListener(e -> {
            customFormatSpec = null;
            updateCustomFormatButton();
        });

        customFmtBtn = Theme.ModernButton.subtlePill("自选流格式");
        customFmtBtn.setMargin(new Insets(5, 10, 5, 10));
        customFmtBtn.addActionListener(e -> openFormatPicker());

        directModeBtn = Theme.ModernButton.subtlePill("自动识别");
        directModeBtn.setMargin(new Insets(5, 10, 5, 10));
        directModeBtn.setToolTipText("切换链接识别模式：自动识别（视频/BT/文件直链）或强制按 HTTP 普通文件直链下载");
        directModeBtn.addActionListener(e -> {
            forceDirectMode = !forceDirectMode;
            updateDirectModeButton();
        });

        Theme.ModernButton openTorrentBtn = Theme.ModernButton.subtlePill("打开 .torrent");
        openTorrentBtn.setIcon(Icons.torrent(13, Theme.PILL_VIOLET_FG));
        openTorrentBtn.setIconTextGap(6);
        openTorrentBtn.setMargin(new Insets(5, 10, 5, 10));
        openTorrentBtn.addActionListener(e -> chooseTorrentFileAndParse());

        outputDirChipBtn = Theme.ModernButton.subtlePill("");
        outputDirChipBtn.setIcon(Icons.folder(13, Theme.TEXT_MUTED));
        outputDirChipBtn.setIconTextGap(6);
        outputDirChipBtn.setMargin(new Insets(5, 10, 5, 10));
        outputDirChipBtn.addActionListener(e -> chooseQuickOutputDir());
        refreshOutputDirChip();

        composerUploadToNas = config.getNas().isConfigured() && config.getNas().isAutoUploadAfterDownload();
        autoUploadNasBtn = Theme.ModernButton.subtlePill("传 NAS");
        autoUploadNasBtn.setIcon(Icons.nasServer(12, Theme.TEXT_MUTED));
        autoUploadNasBtn.setIconTextGap(5);
        autoUploadNasBtn.setMargin(new Insets(5, 9, 5, 9));
        autoUploadNasBtn.setToolTipText("开启后，新加入的下载任务完成后将自动上传至群晖 NAS");
        autoUploadNasBtn.addActionListener(e -> {
            if (!composerUploadToNas && !config.getNas().isConfigured()) {
                int opt = JOptionPane.showConfirmDialog(this,
                        "尚未配置群晖 NAS 连接，是否前往「偏好设置」完成配置？",
                        "群晖 NAS 未配置", JOptionPane.YES_NO_OPTION);
                if (opt == JOptionPane.YES_OPTION) {
                    switchPage(NavPage.SETTINGS);
                }
                return;
            }
            composerUploadToNas = !composerUploadToNas;
            refreshAutoUploadNasButton();
        });
        refreshAutoUploadNasButton();

        composerLeft.add(qualityCombo);
        composerLeft.add(directModeBtn);
        composerLeft.add(customFmtBtn);
        composerLeft.add(openTorrentBtn);
        composerLeft.add(outputDirChipBtn);
        composerLeft.add(autoUploadNasBtn);

        JPanel composerRight = new JPanel(new FlowLayout(FlowLayout.RIGHT, 8, 0));
        composerRight.setOpaque(false);

        Theme.ModernButton pasteBtn = Theme.ModernButton.ghost("粘贴");
        pasteBtn.setMargin(new Insets(6, 10, 6, 10));
        pasteBtn.addActionListener(e -> pasteFromClipboard());

        Theme.ModernButton pushToNasBtn = Theme.ModernButton.secondary("推送群晖");
        pushToNasBtn.setMargin(new Insets(6, 10, 6, 10));
        pushToNasBtn.setToolTipText("将当前链接发送到群晖 Download Station 远程挂机");
        pushToNasBtn.addActionListener(e -> openNasDownloadStationWithComposerUrl());

        parseBtn = Theme.ModernButton.secondary("解析");
        parseBtn.setMargin(new Insets(6, 14, 6, 14));
        parseBtn.addActionListener(e -> parseCurrentUrl());

        quickDownloadBtn = Theme.ModernButton.primary("立即下载");
        quickDownloadBtn.setMargin(new Insets(6, 16, 6, 16));
        quickDownloadBtn.addActionListener(e -> quickDownload());

        composerRight.add(pasteBtn);
        composerRight.add(pushToNasBtn);
        composerRight.add(parseBtn);
        composerRight.add(quickDownloadBtn);

        composerFooter.add(composerLeft, BorderLayout.WEST);
        composerFooter.add(composerRight, BorderLayout.EAST);
        composerCard.add(composerFooter, BorderLayout.SOUTH);

        upperStack.add(composerCard);

        // Video Preview Card (shown smoothly after parsing)
        previewCard = new Theme.RoundedCardPanel(12);
        previewCard.setBackground(new Color(0x15, 0x1E, 0x2F));
        previewCard.setBorderColor(new Color(0x2B, 0x3F, 0x66));
        previewCard.setLayout(new BorderLayout(0, 10));
        previewCard.setBorder(BorderFactory.createEmptyBorder(14, 18, 14, 18));
        previewCard.setAlignmentX(Component.LEFT_ALIGNMENT);
        previewCard.setVisible(false);

        JPanel previewMain = new JPanel(new BorderLayout(12, 0));
        previewMain.setOpaque(false);

        JPanel previewText = new JPanel();
        previewText.setLayout(new BoxLayout(previewText, BoxLayout.Y_AXIS));
        previewText.setOpaque(false);

        previewTitleLabel = new JLabel();
        previewTitleLabel.setFont(Theme.FONT_SECTION);
        previewTitleLabel.setForeground(Theme.TEXT_PRIMARY);

        previewMetaLabel = new JLabel();
        previewMetaLabel.setFont(Theme.FONT_SMALL);
        previewMetaLabel.setForeground(Theme.TEXT_SECONDARY);

        previewText.add(previewTitleLabel);
        previewText.add(Box.createVerticalStrut(4));
        previewText.add(previewMetaLabel);

        JPanel previewBtns = new JPanel(new FlowLayout(FlowLayout.RIGHT, 8, 0));
        previewBtns.setOpaque(false);

        parseAsBtBtn = Theme.ModernButton.secondary("解析为 BT 种子");
        parseAsBtBtn.setFont(Theme.FONT_SMALL_BOLD);
        parseAsBtBtn.setMargin(new Insets(6, 12, 6, 12));
        parseAsBtBtn.setVisible(false);
        parseAsBtBtn.addActionListener(e -> {
            if (currentParsedDirect != null) {
                String btUrl = currentParsedDirect.getFinalUrl() != null
                        ? currentParsedDirect.getFinalUrl()
                        : currentParsedUrl;
                forceDirectMode = false;
                updateDirectModeButton();
                urlField.setText(btUrl);
                parseDirectAsBt(btUrl);
            }
        });

        Theme.ModernButton enqueueBtn = Theme.ModernButton.primary("加入下载队列");
        enqueueBtn.setFont(Theme.FONT_SMALL_BOLD);
        enqueueBtn.setMargin(new Insets(6, 14, 6, 14));
        enqueueBtn.addActionListener(e -> enqueueParsedVideo());

        Theme.ModernButton closePreviewBtn = Theme.ModernButton.ghost("收起");
        closePreviewBtn.addActionListener(e -> previewCard.setVisible(false));

        previewBtns.add(parseAsBtBtn);
        previewBtns.add(enqueueBtn);
        previewBtns.add(closePreviewBtn);

        previewMain.add(previewText, BorderLayout.CENTER);
        previewMain.add(previewBtns, BorderLayout.EAST);

        // Inline Direct File editable filename & optional headers/checksum panel
        directOptionsPanel = new JPanel(new GridLayout(2, 2, 10, 8));
        directOptionsPanel.setOpaque(false);
        directOptionsPanel.setBorder(BorderFactory.createEmptyBorder(8, 0, 2, 0));
        directOptionsPanel.setVisible(false);

        directFilenameField = createDirectOptionField("保存文件名（留空使用推荐文件名）");
        directChecksumField = createDirectOptionField("可选校验码，如 sha256:... 或 md5:...");
        directRefererField = createDirectOptionField("可选 Referer（防盗链来源页）");
        directHeadersField = createDirectOptionField("可选自定义 Headers（用分号分隔，如 Authorization: Bearer ...）");

        directOptionsPanel.add(directFilenameField);
        directOptionsPanel.add(directChecksumField);
        directOptionsPanel.add(directRefererField);
        directOptionsPanel.add(directHeadersField);

        JPanel previewBody = new JPanel(new BorderLayout(0, 4));
        previewBody.setOpaque(false);
        previewBody.add(previewMain, BorderLayout.NORTH);
        previewBody.add(directOptionsPanel, BorderLayout.CENTER);
        previewCard.add(previewBody, BorderLayout.CENTER);

        // Optional Bilibili HD / Direct HTML warning notice strip
        biliNoticeBar = new JPanel(new BorderLayout(10, 0));
        biliNoticeBar.setOpaque(true);
        biliNoticeBar.setBackground(Theme.PILL_AMBER_BG);
        biliNoticeBar.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createLineBorder(new Color(0x52, 0x3D, 0x16), 1, true),
                BorderFactory.createEmptyBorder(7, 12, 7, 12)
        ));
        biliNoticeLabel = new JLabel();
        biliNoticeLabel.setFont(Theme.FONT_SMALL);
        biliNoticeLabel.setForeground(Theme.PILL_AMBER_FG);

        noticeLoginBtn = Theme.ModernButton.secondary("扫码解锁高清");
        noticeLoginBtn.addActionListener(e -> openBilibiliQrLoginAndRefresh());

        biliNoticeBar.add(biliNoticeLabel, BorderLayout.CENTER);
        biliNoticeBar.add(noticeLoginBtn, BorderLayout.EAST);
        biliNoticeBar.setVisible(false);
        previewCard.add(biliNoticeBar, BorderLayout.SOUTH);

        upperStack.add(Box.createVerticalStrut(12));
        upperStack.add(previewCard);

        downloadsPage.add(upperStack, BorderLayout.NORTH);

        // Task feed list
        taskListContainer = new JPanel();
        taskListContainer.setLayout(new BoxLayout(taskListContainer, BoxLayout.Y_AXIS));
        taskListContainer.setBackground(Theme.BG_CANVAS);
        taskListContainer.setBorder(BorderFactory.createEmptyBorder(2, 0, 12, 4));

        JScrollPane taskScroll = new JScrollPane(taskListContainer);
        Theme.styleDarkScrollPane(taskScroll, Theme.BG_CANVAS);
        downloadsPage.add(taskScroll, BorderLayout.CENTER);

        workspaceHost.add(downloadsPage, "DOWNLOADS");

        // --- Page A1: Synology NAS Workspace ---
        synologyNasPanel = new SynologyNasPanel(
                config,
                taskManager,
                () -> switchPage(NavPage.SETTINGS),
                () -> switchPage(NavPage.ALL_TASKS),
                (rawUrl, remoteDir) -> {
                    switchPage(NavPage.ALL_TASKS);
                    urlField.setText(rawUrl);
                    boolean prevAuto = composerUploadToNas;
                    composerUploadToNas = true;
                    refreshAutoUploadNasButton();
                    quickDownloadWithRemoteDir(remoteDir);
                    composerUploadToNas = prevAuto;
                    refreshAutoUploadNasButton();
                },
                this::appendLog
        );
        workspaceHost.add(synologyNasPanel, "NAS");

        // --- Page A2: Torrent Search Workspace ---
        torrentSearchPanel = new TorrentSearchPanel(
                config,
                result -> {
                    taskManager.enqueueBt(result.getMagnetUri(), null, null, config.getOutputDir());
                    switchPage(NavPage.ALL_TASKS);
                },
                result -> {
                    switchPage(NavPage.ALL_TASKS);
                    urlField.setText(result.getMagnetUri());
                    parseCurrentUrl();
                },
                this::appendLog
        );
        workspaceHost.add(torrentSearchPanel, "SEARCH");

        // --- Page B: Full-Height Activity Log Terminal ---
        JPanel logsPage = new JPanel(new BorderLayout(0, 14));
        logsPage.setBackground(Theme.BG_CANVAS);
        logsPage.setBorder(BorderFactory.createEmptyBorder(24, 28, 24, 28));

        JPanel logsHeader = new JPanel(new BorderLayout());
        logsHeader.setOpaque(false);
        JLabel logsTitle = new JLabel("活动日志");
        logsTitle.setFont(Theme.FONT_HERO);
        logsTitle.setForeground(Theme.TEXT_PRIMARY);

        logArea = new JTextArea();
        logArea.setEditable(false);
        logArea.setFont(Theme.FONT_MONO);
        logArea.setBackground(new Color(0x0A, 0x0D, 0x12));
        logArea.setForeground(new Color(0xCB, 0xD5, 0xE1));
        logArea.setCaretColor(Theme.ACCENT_BLUE);

        Theme.ModernButton clearLogBtn = Theme.ModernButton.secondary("清空日志");
        clearLogBtn.addActionListener(e -> logArea.setText(""));

        logsHeader.add(logsTitle, BorderLayout.WEST);
        logsHeader.add(clearLogBtn, BorderLayout.EAST);
        logsPage.add(logsHeader, BorderLayout.NORTH);

        Theme.RoundedCardPanel terminalCard = new Theme.RoundedCardPanel(12);
        terminalCard.setBackground(new Color(0x0A, 0x0D, 0x12));
        terminalCard.setBorderColor(Theme.BORDER_SUBTLE);
        terminalCard.setLayout(new BorderLayout());
        terminalCard.setBorder(BorderFactory.createEmptyBorder(10, 12, 10, 12));

        JScrollPane logScroll = new JScrollPane(logArea);
        Theme.styleDarkScrollPane(logScroll, new Color(0x0A, 0x0D, 0x12));
        terminalCard.add(logScroll, BorderLayout.CENTER);
        logsPage.add(terminalCard, BorderLayout.CENTER);

        workspaceHost.add(logsPage, "LOGS");

        // --- Page C: Inline Settings Page ---
        settingsPanel = new SettingsPanel(this, config, taskManager, () -> {
            refreshOutputDirChip();
            refreshSidebarStatus();
            synologyNasPanel.refreshHeaderFromConfig();
            refreshAutoUploadNasButton();
            appendLog("偏好设置已更新（线程=" + config.getThreads() + "，并发=" + config.getMaxConcurrentTasks() + "）");
        });
        workspaceHost.add(settingsPanel, "SETTINGS");

        root.add(workspaceHost, BorderLayout.CENTER);
        installTorrentDropHandler(root);
        installTorrentDropHandler(urlField);
        setContentPane(root);

        // ==================================================================
        // 3. Task Manager Event Wiring + 100ms Batched UI Refresh
        // ==================================================================
        taskManager.addListener(new DownloadTaskManager.TaskListener() {
            @Override
            public void onTaskListChanged() {
                SwingUtilities.invokeLater(MainWindow.this::rebuildTaskList);
            }

            @Override
            public void onTaskUpdated(DownloadTask task) {
                dirtyTaskIds.add(task.getId());
            }

            @Override
            public void onLog(String message) {
                SwingUtilities.invokeLater(() -> appendLog(message));
            }
        });

        uiRefreshTimer = new Timer(100, e -> flushDirtyTaskCards());
        uiRefreshTimer.start();

        addWindowListener(new WindowAdapter() {
            @Override
            public void windowClosing(WindowEvent e) {
                uiRefreshTimer.stop();
                setVisible(false);
                dispose();
                Thread shutdownThread = new Thread(() -> {
                    try {
                        taskManager.shutdown();
                    } catch (Exception ignored) {
                    }
                    System.exit(0);
                }, "ytdl-gui-shutdown");
                shutdownThread.setDaemon(true);
                shutdownThread.start();

                // Hard watchdog so a stalled native libtorrent socket/DNS teardown can never hang exit
                Thread watchdog = new Thread(() -> {
                    try {
                        Thread.sleep(2500L);
                    } catch (InterruptedException ignored) {
                    }
                    Runtime.getRuntime().halt(0);
                }, "ytdl-gui-exit-watchdog");
                watchdog.setDaemon(true);
                watchdog.start();
            }
        });

        refreshSidebarStatus();
        switchPage(NavPage.ALL_TASKS);
        pack();
        setLocationRelativeTo(null);

        if (initialCliOptions != null && initialCliOptions.getUrl() != null && !initialCliOptions.getUrl().trim().isEmpty()) {
            urlField.setText(initialCliOptions.getUrl().trim());
        }
    }

    private JLabel sidebarSectionLabel(String text) {
        JLabel lbl = new JLabel(text);
        lbl.setFont(Theme.FONT_SMALL_BOLD);
        lbl.setForeground(Theme.TEXT_MUTED);
        lbl.setBorder(BorderFactory.createEmptyBorder(0, 10, 0, 0));
        lbl.setAlignmentX(Component.LEFT_ALIGNMENT);
        return lbl;
    }

    private void switchPage(NavPage page) {
        this.currentPage = page;
        navAllBtn.setActive(page == NavPage.ALL_TASKS);
        navActiveBtn.setActive(page == NavPage.ACTIVE_TASKS);
        navCompletedBtn.setActive(page == NavPage.COMPLETED_TASKS);
        navNasBtn.setActive(page == NavPage.SYNOLOGY_NAS);
        navSearchBtn.setActive(page == NavPage.TORRENT_SEARCH);
        navLogsBtn.setActive(page == NavPage.LOGS);
        navSettingsBtn.setActive(page == NavPage.SETTINGS);

        synologyNasPanel.onWorkspaceVisibilityChanged(page == NavPage.SYNOLOGY_NAS);

        if (page == NavPage.SYNOLOGY_NAS) {
            workspaceCards.show(workspaceHost, "NAS");
        } else if (page == NavPage.TORRENT_SEARCH) {
            workspaceCards.show(workspaceHost, "SEARCH");
        } else if (page == NavPage.LOGS) {
            workspaceCards.show(workspaceHost, "LOGS");
        } else if (page == NavPage.SETTINGS) {
            settingsPanel.syncFromConfig();
            workspaceCards.show(workspaceHost, "SETTINGS");
        } else {
            if (page == NavPage.ALL_TASKS) {
                pageHeadingLabel.setText("全部任务");
            } else if (page == NavPage.ACTIVE_TASKS) {
                pageHeadingLabel.setText("进行中 / 已暂停");
            } else {
                pageHeadingLabel.setText("已完成");
            }
            workspaceCards.show(workspaceHost, "DOWNLOADS");
            rebuildTaskList();
        }
    }

    private void refreshSidebarStatus() {
        try {
            DownloadService svc = taskManager.createService();
            if (svc.isFfmpegAvailable()) {
                engineBadge.updateBadge("Pure-Java + FFmpeg 4K", Theme.PILL_GREEN_BG, Theme.PILL_GREEN_FG);
            } else {
                engineBadge.updateBadge("Pure-Java MP4 · 1080p", Theme.PILL_BLUE_BG, Theme.PILL_BLUE_FG);
            }
        } catch (Exception ignored) {
        }

        boolean biliLoggedIn = BilibiliSessionStore.loadSavedCookieHeader() != null;
        if (biliLoggedIn) {
            biliStatusBtn.setIcon(Icons.dot(8, Theme.ACCENT_GREEN));
            biliStatusBtn.setText("B站已登录 (高清已解锁)");
            biliStatusBtn.setForeground(Theme.PILL_GREEN_FG);
        } else {
            biliStatusBtn.setIcon(Icons.dot(8, Theme.TEXT_MUTED));
            biliStatusBtn.setText("B站扫码登录");
            biliStatusBtn.setForeground(Theme.TEXT_SECONDARY);
        }
        refreshSnailModeButton();
    }

    private void refreshSnailModeButton() {
        if (taskManager.isSnailModeEnabled()) {
            long effective = taskManager.getEffectiveDirectRateLimitBytesPerSec();
            snailModeBtn.setIcon(Icons.dot(8, Theme.ACCENT_AMBER));
            snailModeBtn.setText("蜗牛模式: " + FormatUtils.formatSpeed(effective));
            snailModeBtn.setPalette(Theme.PILL_AMBER_BG, new Color(0x3D, 0x2D, 0x14),
                    Theme.PILL_AMBER_FG, Theme.ACCENT_AMBER);
        } else {
            long configured = config.getDirectMaxDownBytesPerSec();
            snailModeBtn.setIcon(Icons.dot(8, Theme.TEXT_MUTED));
            snailModeBtn.setText(configured > 0L
                    ? ("蜗牛模式: 关 (" + FormatUtils.formatSpeed(configured) + ")")
                    : "蜗牛模式: 关 (直链不限速)");
            snailModeBtn.setPalette(Theme.BG_INPUT, Theme.BG_ELEVATED, Theme.TEXT_SECONDARY, Theme.BORDER_SUBTLE);
        }
    }

    private void refreshOutputDirChip() {
        File dir = new File(config.getOutputDir());
        String name = dir.getName().isEmpty() ? dir.getAbsolutePath() : dir.getName();
        outputDirChipBtn.setText("目录: " + name);
        outputDirChipBtn.setToolTipText("保存至: " + dir.getAbsolutePath() + "（点击更改）");
    }

    private void pasteFromClipboard() {
        try {
            Object data = Toolkit.getDefaultToolkit().getSystemClipboard().getData(DataFlavor.stringFlavor);
            if (data instanceof String) {
                String raw = (String) data;
                if (InputClassifier.isMultiLineBatch(raw)) {
                    handleBatchText(raw, "剪贴板");
                } else {
                    urlField.setText(raw.trim());
                    urlField.requestFocusInWindow();
                }
            }
        } catch (Exception ignored) {
        }
    }

    private static Theme.PlaceholderTextField createDirectOptionField(String placeholder) {
        Theme.PlaceholderTextField f = new Theme.PlaceholderTextField(placeholder);
        f.setFont(Theme.FONT_SMALL);
        f.setForeground(Theme.TEXT_PRIMARY);
        f.setBackground(Theme.BG_INPUT);
        f.setCaretColor(Theme.ACCENT_BLUE);
        f.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createLineBorder(Theme.BORDER_DEFAULT, 1, true),
                BorderFactory.createEmptyBorder(5, 8, 5, 8)
        ));
        return f;
    }

    private void updateDirectModeButton() {
        if (forceDirectMode) {
            directModeBtn.setText("强制直链");
            directModeBtn.setPalette(new Color(0x0D, 0x2B, 0x35), new Color(0x11, 0x38, 0x45),
                    Theme.ACCENT_CYAN, Theme.ACCENT_CYAN);
        } else {
            directModeBtn.setText("自动识别");
            directModeBtn.setPalette(Theme.BG_INPUT, Theme.BG_ELEVATED, Theme.TEXT_SECONDARY, Theme.BORDER_SUBTLE);
        }
    }

    private void parseCurrentUrl() {
        final String rawUrl = urlField.getText().trim();
        if (rawUrl.isEmpty()) {
            JOptionPane.showMessageDialog(this, "请先输入 YouTube / Bilibili 视频链接、HTTP/HTTPS 文件直链，或磁力链接 / .torrent 路径 / InfoHash。",
                    "提示", JOptionPane.INFORMATION_MESSAGE);
            return;
        }

        final InputClassifier.Result classified = InputClassifier.classify(rawUrl, forceDirectMode);
        if (classified.getType() == InputClassifier.InputType.UNKNOWN) {
            JOptionPane.showMessageDialog(this, "无法识别的输入格式（" + classified.getReason() + "）。\n请输入视频链接、HTTP/HTTPS 文件直链或磁力/.torrent 链接。",
                    "输入无效", JOptionPane.WARNING_MESSAGE);
            return;
        }
        if (classified.getType() == InputClassifier.InputType.BATCH_LIST) {
            importBatchFile(new File(classified.getNormalizedInput()));
            return;
        }

        final InputClassifier.InputType inputType = classified.getType();
        final String normalizedUrl = classified.getNormalizedInput();

        parseBtn.setEnabled(false);
        if (inputType == InputClassifier.InputType.BITTORRENT) {
            parseBtn.setText("解析种子...");
            appendLog("开始解析 BT 种子: " + normalizedUrl);
        } else if (inputType == InputClassifier.InputType.DIRECT_HTTP) {
            parseBtn.setText("探测文件...");
            appendLog("开始探测直链文件: " + normalizedUrl);
        } else {
            parseBtn.setText("解析中...");
            appendLog("开始解析视频: " + normalizedUrl);
        }
        quickDownloadBtn.setEnabled(false);

        Thread t = new Thread(() -> {
            try {
                if (inputType == InputClassifier.InputType.BITTORRENT) {
                    TorrentMetadata meta = taskManager.fetchBtMetadata(normalizedUrl);
                    SwingUtilities.invokeLater(() -> {
                        currentParsedInfo = null;
                        currentParsedDirect = null;
                        currentParsedTorrent = meta;
                        currentParsedUrl = normalizedUrl;
                        customFormatSpec = null;
                        customBtFilesSpec = null;
                        updateCustomFormatButton();
                        showTorrentPreview(meta);
                        parseBtn.setEnabled(true);
                        parseBtn.setText("解析");
                        quickDownloadBtn.setEnabled(true);
                        appendLog("BT 种子解析成功: " + meta.getName() + " (" + meta.getNonPadFileCount()
                                + " 个文件, " + FormatUtils.formatBytes(meta.getTotalSize()) + ")");
                    });
                } else if (inputType == InputClassifier.InputType.DIRECT_HTTP) {
                    DirectFileMetadata meta = taskManager.probeDirect(normalizedUrl, null);
                    SwingUtilities.invokeLater(() -> {
                        currentParsedInfo = null;
                        currentParsedTorrent = null;
                        currentParsedDirect = meta;
                        currentParsedUrl = normalizedUrl;
                        customFormatSpec = null;
                        customBtFilesSpec = null;
                        updateCustomFormatButton();
                        showDirectPreview(meta);
                        parseBtn.setEnabled(true);
                        parseBtn.setText("解析");
                        quickDownloadBtn.setEnabled(true);
                        appendLog("直链文件探测成功: " + meta.getSuggestedFilename() + " ("
                                + (meta.isKnownLength() ? FormatUtils.formatBytes(meta.getContentLength()) : "未知大小")
                                + ", " + (meta.isSupportsRange() ? "支持断点续传" : "单流") + ")");
                    });
                } else {
                    DownloadService svc = taskManager.createService();
                    VideoInfo info = svc.fetchInfoWithoutPrompt(normalizedUrl);
                    SwingUtilities.invokeLater(() -> {
                        currentParsedTorrent = null;
                        currentParsedDirect = null;
                        currentParsedInfo = info;
                        currentParsedUrl = normalizedUrl;
                        customFormatSpec = null;
                        customBtFilesSpec = null;
                        updateCustomFormatButton();
                        showVideoPreview(info);
                        parseBtn.setEnabled(true);
                        parseBtn.setText("解析");
                        quickDownloadBtn.setEnabled(true);
                        appendLog("解析成功: " + info.getTitle() + " (" + info.getFormats().size() + " 个可用流)");
                    });
                }
            } catch (Exception ex) {
                SwingUtilities.invokeLater(() -> {
                    parseBtn.setEnabled(true);
                    parseBtn.setText("解析");
                    quickDownloadBtn.setEnabled(true);
                    String msg = ex.getMessage() != null ? ex.getMessage() : ex.getClass().getSimpleName();
                    appendLog("解析失败: " + msg);
                    JOptionPane.showMessageDialog(MainWindow.this, "解析失败:\n" + msg,
                            "解析失败", JOptionPane.ERROR_MESSAGE);
                });
            }
        }, "ytdl-gui-parse");
        t.setDaemon(true);
        t.start();
    }

    private void parseDirectAsBt(String btUrl) {
        parseBtn.setEnabled(false);
        parseBtn.setText("解析种子...");
        quickDownloadBtn.setEnabled(false);
        appendLog("按 BT 种子解析动态链接: " + btUrl);
        Thread t = new Thread(() -> {
            try {
                TorrentMetadata meta = taskManager.fetchBtMetadata(btUrl);
                SwingUtilities.invokeLater(() -> {
                    currentParsedInfo = null;
                    currentParsedDirect = null;
                    currentParsedTorrent = meta;
                    currentParsedUrl = btUrl;
                    customFormatSpec = null;
                    customBtFilesSpec = null;
                    updateCustomFormatButton();
                    showTorrentPreview(meta);
                    parseBtn.setEnabled(true);
                    parseBtn.setText("解析");
                    quickDownloadBtn.setEnabled(true);
                    appendLog("BT 种子解析成功: " + meta.getName());
                });
            } catch (Exception ex) {
                SwingUtilities.invokeLater(() -> {
                    parseBtn.setEnabled(true);
                    parseBtn.setText("解析");
                    quickDownloadBtn.setEnabled(true);
                    String msg = ex.getMessage() != null ? ex.getMessage() : ex.getClass().getSimpleName();
                    appendLog("解析种子失败: " + msg);
                    JOptionPane.showMessageDialog(MainWindow.this, "解析种子失败:\n" + msg,
                            "解析失败", JOptionPane.ERROR_MESSAGE);
                });
            }
        }, "ytdl-gui-parse-bt");
        t.setDaemon(true);
        t.start();
    }

    private void showTorrentPreview(TorrentMetadata meta) {
        previewTitleLabel.setText("[BT] " + meta.getName());
        String hashShort = meta.getInfoHashHex().length() > 16
                ? meta.getInfoHashHex().substring(0, 16) + "..."
                : meta.getInfoHashHex();
        String metaLine = "体积: " + FormatUtils.formatBytes(meta.getTotalSize())
                + "   ·   文件数: " + meta.getNonPadFileCount() + " 个"
                + "   ·   分片: " + meta.getNumPieces()
                + "   ·   Hash: " + hashShort;
        previewMetaLabel.setText(metaLine);
        directOptionsPanel.setVisible(false);
        parseAsBtBtn.setVisible(false);
        biliNoticeBar.setVisible(false);
        previewCard.setVisible(true);
        revalidate();
        repaint();
    }

    private void showDirectPreview(DirectFileMetadata meta) {
        String name = meta.getSuggestedFilename() != null ? meta.getSuggestedFilename() : "download";
        previewTitleLabel.setText("[HTTP] " + name);
        String sizeStr = meta.isKnownLength() ? FormatUtils.formatBytes(meta.getContentLength()) : "未知大小（流式）";
        String mimeStr = meta.getContentType() != null ? meta.getContentType() : "application/octet-stream";
        String rangeStr = meta.isSupportsRange() ? "支持多线程断点续传" : "仅支持单流下载";
        String metaLine = "大小: " + sizeStr + "   ·   类型: " + mimeStr + "   ·   " + rangeStr;
        if (meta.getServerDigest() != null) {
            metaLine += "   ·   服务端校验: " + meta.getServerDigest();
        }
        previewMetaLabel.setText(metaLine);

        directFilenameField.setText(name);
        directChecksumField.setText("");
        directRefererField.setText("");
        directHeadersField.setText("");
        directOptionsPanel.setVisible(true);
        parseAsBtBtn.setVisible(meta.isTorrentContent());

        if (meta.isHtmlWarning()) {
            biliNoticeLabel.setText("注意：目标返回 HTML 网页（text/html），可能是登录/跳转页而非真实文件。可填写 Referer/Header 或配置 cookies.txt。");
            noticeLoginBtn.setVisible(false);
            biliNoticeBar.setVisible(true);
        } else {
            biliNoticeBar.setVisible(false);
        }

        previewCard.setVisible(true);
        revalidate();
        repaint();
    }

    private void chooseTorrentFileAndParse() {
        JFileChooser fc = new JFileChooser();
        fc.setDialogTitle("选择 .torrent 种子文件");
        fc.setFileSelectionMode(JFileChooser.FILES_ONLY);
        fc.setFileFilter(new FileNameExtensionFilter("BitTorrent 种子文件 (*.torrent)", "torrent"));
        if (fc.showOpenDialog(this) == JFileChooser.APPROVE_OPTION && fc.getSelectedFile() != null) {
            urlField.setText(fc.getSelectedFile().getAbsolutePath());
            parseCurrentUrl();
        }
    }

    private void installTorrentDropHandler(javax.swing.JComponent target) {
        target.setTransferHandler(new TransferHandler() {
            @Override
            public boolean canImport(TransferSupport support) {
                return support.isDataFlavorSupported(DataFlavor.javaFileListFlavor)
                        || support.isDataFlavorSupported(DataFlavor.stringFlavor);
            }

            @Override
            @SuppressWarnings("unchecked")
            public boolean importData(TransferSupport support) {
                try {
                    if (support.isDataFlavorSupported(DataFlavor.javaFileListFlavor)) {
                        List<File> files = (List<File>) support.getTransferable()
                                .getTransferData(DataFlavor.javaFileListFlavor);
                        if (files != null && !files.isEmpty()) {
                            List<File> txtFiles = new ArrayList<File>();
                            List<File> torrentFiles = new ArrayList<File>();
                            for (File f : files) {
                                if (f != null && f.isFile()) {
                                    String lowerName = f.getName().toLowerCase(Locale.ROOT);
                                    if (lowerName.endsWith(".txt")) {
                                        txtFiles.add(f);
                                    } else if (lowerName.endsWith(".torrent")) {
                                        torrentFiles.add(f);
                                    }
                                }
                            }
                            if (!txtFiles.isEmpty()) {
                                List<String> allLines = new ArrayList<String>();
                                for (File txt : txtFiles) {
                                    allLines.addAll(Files.readAllLines(txt.toPath(), StandardCharsets.UTF_8));
                                }
                                String label = txtFiles.size() == 1
                                        ? txtFiles.get(0).getName()
                                        : (txtFiles.size() + " 个 .txt 文件");
                                handleBatchLines(allLines, label);
                                return true;
                            }
                            if (torrentFiles.size() == 1) {
                                switchPage(NavPage.ALL_TASKS);
                                urlField.setText(torrentFiles.get(0).getAbsolutePath());
                                parseCurrentUrl();
                                return true;
                            } else if (torrentFiles.size() > 1) {
                                List<String> paths = new ArrayList<String>();
                                for (File tf : torrentFiles) {
                                    paths.add(tf.getAbsolutePath());
                                }
                                handleBatchLines(paths, torrentFiles.size() + " 个种子文件");
                                return true;
                            }
                        }
                    } else if (support.isDataFlavorSupported(DataFlavor.stringFlavor)) {
                        String text = (String) support.getTransferable().getTransferData(DataFlavor.stringFlavor);
                        if (text != null && !text.trim().isEmpty()) {
                            if (InputClassifier.isMultiLineBatch(text)) {
                                handleBatchText(text, support.isDrop() ? "拖放文本" : "剪贴板");
                            } else if (!support.isDrop() && target == urlField) {
                                urlField.replaceSelection(text.trim());
                            } else {
                                urlField.setText(text.trim());
                            }
                            return true;
                        }
                    }
                } catch (Exception ignored) {
                }
                return false;
            }
        });
    }

    private void showVideoPreview(VideoInfo info) {
        previewTitleLabel.setText(info.getTitle());
        String meta = "作者: " + info.getAuthor()
                + "   ·   时长: " + FormatUtils.formatDuration(info.getLengthSeconds())
                + "   ·   播放: " + FormatUtils.formatCount(info.getViewCount())
                + "   ·   可用流: " + info.getFormats().size() + " 个";
        previewMetaLabel.setText(meta);
        directOptionsPanel.setVisible(false);
        parseAsBtBtn.setVisible(false);

        if (info.isLoginRecommended() && info.getQualityNotice() != null) {
            biliNoticeLabel.setText(info.getQualityNotice());
            noticeLoginBtn.setVisible(true);
            biliNoticeBar.setVisible(true);
        } else {
            biliNoticeBar.setVisible(false);
        }

        previewCard.setVisible(true);
        revalidate();
        repaint();
    }

    private void quickDownload() {
        quickDownloadWithRemoteDir(null);
    }

    private void quickDownloadWithRemoteDir(String remoteDirOverride) {
        String rawUrl = urlField.getText().trim();
        if (rawUrl.isEmpty()) {
            JOptionPane.showMessageDialog(this, "请先输入视频链接、HTTP/HTTPS 文件直链、磁力链接、InfoHash 或选择 .torrent 文件。",
                    "提示", JOptionPane.INFORMATION_MESSAGE);
            return;
        }
        InputClassifier.Result classified = InputClassifier.classify(rawUrl, forceDirectMode);
        if (classified.getType() == InputClassifier.InputType.UNKNOWN) {
            JOptionPane.showMessageDialog(this, "无法识别的输入格式（" + classified.getReason() + "）。",
                    "输入无效", JOptionPane.WARNING_MESSAGE);
            return;
        }
        if (classified.getType() == InputClassifier.InputType.BATCH_LIST) {
            importBatchFile(new File(classified.getNormalizedInput()));
            return;
        }
        String normalizedUrl = classified.getNormalizedInput();
        DownloadTask createdTask = null;
        if (classified.getType() == InputClassifier.InputType.BITTORRENT) {
            TorrentMetadata matchedMeta = normalizedUrl.equals(currentParsedUrl) ? currentParsedTorrent : null;
            String filesSpec = (matchedMeta != null) ? customBtFilesSpec : null;
            createdTask = taskManager.enqueueBt(normalizedUrl, matchedMeta, filesSpec, config.getOutputDir());
        } else if (classified.getType() == InputClassifier.InputType.DIRECT_HTTP) {
            if (normalizedUrl.equals(currentParsedUrl) && currentParsedDirect != null) {
                enqueueParsedDirect();
                return;
            }
            createdTask = taskManager.enqueueDirect(normalizedUrl, null, null, null, null, config.getOutputDir());
        } else {
            VideoInfo matchedInfo = normalizedUrl.equals(currentParsedUrl) ? currentParsedInfo : null;
            String formatSpec = (matchedInfo != null) ? customFormatSpec : null;
            String quality = getSelectedQualityValue();
            createdTask = taskManager.enqueue(normalizedUrl, matchedInfo, quality, formatSpec, config.getOutputDir());
        }
        applyComposerNasUploadFlag(createdTask, remoteDirOverride);
        clearComposerPreviewState();
        if (currentPage == NavPage.COMPLETED_TASKS) {
            switchPage(NavPage.ALL_TASKS);
        }
    }

    private void applyComposerNasUploadFlag(DownloadTask task, String remoteDirOverride) {
        if (task == null) {
            return;
        }
        if (composerUploadToNas || remoteDirOverride != null) {
            task.setUploadToNasAfterDownload(true);
            String dest = (remoteDirOverride != null && !remoteDirOverride.trim().isEmpty())
                    ? remoteDirOverride.trim()
                    : config.getNas().getDefaultRemoteDir();
            task.setNasRemotePath(dest);
        }
    }

    private void refreshAutoUploadNasButton() {
        if (composerUploadToNas) {
            autoUploadNasBtn.setText("完成后传 NAS ✓");
            autoUploadNasBtn.setPalette(Theme.PILL_GREEN_BG, Theme.PILL_GREEN_BG, Theme.PILL_GREEN_FG, Theme.ACCENT_GREEN);
        } else {
            autoUploadNasBtn.setText("完成后传 NAS");
            autoUploadNasBtn.setPalette(Theme.BG_INPUT, Theme.BG_ELEVATED, Theme.TEXT_SECONDARY, Theme.BORDER_SUBTLE);
        }
    }

    private void enqueueParsedVideo() {
        if (currentParsedDirect != null && currentParsedUrl != null) {
            enqueueParsedDirect();
            return;
        }
        if (currentParsedTorrent != null && currentParsedUrl != null) {
            DownloadTask btTask = taskManager.enqueueBt(
                    currentParsedUrl, currentParsedTorrent, customBtFilesSpec, config.getOutputDir());
            applyComposerNasUploadFlag(btTask, null);
            clearComposerPreviewState();
            return;
        }
        if (currentParsedInfo == null || currentParsedUrl == null) {
            quickDownload();
            return;
        }
        DownloadTask vTask = taskManager.enqueue(
                currentParsedUrl, currentParsedInfo, getSelectedQualityValue(), customFormatSpec, config.getOutputDir());
        applyComposerNasUploadFlag(vTask, null);
        clearComposerPreviewState();
    }

    private void enqueueParsedDirect() {
        String customName = directFilenameField.getText().trim();
        if (customName.isEmpty()) {
            customName = null;
        }
        String rawChecksum = directChecksumField.getText().trim();
        String normalizedChecksum = null;
        if (!rawChecksum.isEmpty()) {
            try {
                ChecksumVerifier.ChecksumSpec spec = ChecksumVerifier.parseSpec(rawChecksum);
                normalizedChecksum = spec != null ? spec.toNormalizedString() : null;
            } catch (IllegalArgumentException ex) {
                JOptionPane.showMessageDialog(this, "校验码格式错误：\n" + ex.getMessage(),
                        "校验码无效", JOptionPane.WARNING_MESSAGE);
                return;
            }
        }
        Map<String, String> headers;
        try {
            headers = parseDirectHeadersFromUi();
        } catch (IllegalArgumentException ex) {
            JOptionPane.showMessageDialog(this, "自定义 Header 格式错误：\n" + ex.getMessage(),
                    "Header 无效", JOptionPane.WARNING_MESSAGE);
            return;
        }
        DownloadTask dTask = taskManager.enqueueDirect(
                currentParsedUrl, currentParsedDirect, customName, headers, normalizedChecksum, config.getOutputDir());
        applyComposerNasUploadFlag(dTask, null);
        clearComposerPreviewState();
        if (currentPage == NavPage.COMPLETED_TASKS) {
            switchPage(NavPage.ALL_TASKS);
        }
    }

    private Map<String, String> parseDirectHeadersFromUi() {
        Map<String, String> map = new LinkedHashMap<String, String>();
        String referer = directRefererField.getText().trim();
        if (!referer.isEmpty()) {
            HttpHelper.validateHeader("Referer", referer);
            map.put("Referer", referer);
        }
        String rawHeaders = directHeadersField.getText().trim();
        if (!rawHeaders.isEmpty()) {
            String[] parts = rawHeaders.split("[;\\r\\n]+");
            for (String part : parts) {
                String p = part.trim();
                if (p.isEmpty()) {
                    continue;
                }
                int colon = p.indexOf(':');
                if (colon <= 0) {
                    throw new IllegalArgumentException("每条 Header 需为 'Name: Value' 格式: " + p);
                }
                String k = p.substring(0, colon).trim();
                String v = p.substring(colon + 1).trim();
                HttpHelper.validateHeader(k, v);
                map.put(k, v);
            }
        }
        return map;
    }

    private void clearComposerPreviewState() {
        previewCard.setVisible(false);
        directOptionsPanel.setVisible(false);
        parseAsBtBtn.setVisible(false);
        urlField.setText("");
        currentParsedInfo = null;
        currentParsedTorrent = null;
        currentParsedDirect = null;
        currentParsedUrl = null;
        customFormatSpec = null;
        customBtFilesSpec = null;
        updateCustomFormatButton();
    }

    private void openFormatPicker() {
        if (currentParsedTorrent != null) {
            TorrentFilePickerDialog dlg = new TorrentFilePickerDialog(this, currentParsedTorrent, customBtFilesSpec);
            dlg.setVisible(true);
            if (dlg.isConfirmed()) {
                customBtFilesSpec = dlg.getSelectedFilesSpec();
                updateCustomFormatButton();
            }
            return;
        }
        if (currentParsedInfo == null) {
            JOptionPane.showMessageDialog(this, "请先点击「解析」（或打开 .torrent），再自选音视频流或种子文件。",
                    "提示", JOptionPane.INFORMATION_MESSAGE);
            return;
        }
        boolean ffmpegAvailable = false;
        try {
            ffmpegAvailable = taskManager.createService().isFfmpegAvailable();
        } catch (Exception ignored) {
        }
        FormatPickerDialog dlg = new FormatPickerDialog(this, currentParsedInfo, ffmpegAvailable);
        dlg.setVisible(true);
        if (dlg.getSelectedFormatSpec() != null) {
            customFormatSpec = dlg.getSelectedFormatSpec();
            updateCustomFormatButton();
        }
    }

    private void updateCustomFormatButton() {
        if (currentParsedTorrent != null) {
            if (customBtFilesSpec != null && !customBtFilesSpec.isEmpty()) {
                int count = customBtFilesSpec.split(",").length;
                customFmtBtn.setText("已选 " + count + " 个文件");
                customFmtBtn.setPalette(Theme.PILL_VIOLET_BG, Theme.PILL_VIOLET_BG, Theme.PILL_VIOLET_FG, Theme.ACCENT_VIOLET);
            } else {
                customFmtBtn.setText("自选种子文件");
                customFmtBtn.setPalette(Theme.BG_INPUT, Theme.BG_ELEVATED, Theme.TEXT_SECONDARY, Theme.BORDER_SUBTLE);
            }
        } else if (customFormatSpec != null && !customFormatSpec.isEmpty()) {
            customFmtBtn.setText("流: " + customFormatSpec);
            customFmtBtn.setPalette(Theme.PILL_BLUE_BG, Theme.PILL_BLUE_BG, Theme.PILL_BLUE_FG, Theme.BORDER_FOCUS);
        } else {
            customFmtBtn.setText("自选流格式");
            customFmtBtn.setPalette(Theme.BG_INPUT, Theme.BG_ELEVATED, Theme.TEXT_SECONDARY, Theme.BORDER_SUBTLE);
        }
    }

    private void openBilibiliQrLoginAndRefresh() {
        try {
            DownloadService svc = taskManager.createService();
            BilibiliQrDialog dlg = new BilibiliQrDialog(this, svc);
            dlg.setVisible(true);
            refreshSidebarStatus();
            settingsPanel.refreshBilibiliStatus();
            if (dlg.isLoginSucceeded()) {
                appendLog("Bilibili 扫码登录成功！");
                if (currentParsedUrl != null && previewCard.isVisible()) {
                    urlField.setText(currentParsedUrl);
                    parseCurrentUrl();
                }
            }
        } catch (Exception ex) {
            JOptionPane.showMessageDialog(this, "启动 Bilibili 登录失败: " + ex.getMessage(),
                    "错误", JOptionPane.ERROR_MESSAGE);
        }
    }

    private void chooseQuickOutputDir() {
        JFileChooser fc = new JFileChooser(new File(config.getOutputDir()));
        fc.setFileSelectionMode(JFileChooser.DIRECTORIES_ONLY);
        fc.setDialogTitle("选择下载保存目录");
        if (fc.showOpenDialog(this) == JFileChooser.APPROVE_OPTION && fc.getSelectedFile() != null) {
            config.setOutputDir(fc.getSelectedFile().getAbsolutePath());
            config.save();
            refreshOutputDirChip();
        }
    }

    private void openDefaultOutputDirectory() {
        try {
            File dir = new File(config.getOutputDir());
            if (!dir.exists()) {
                dir.mkdirs();
            }
            if (Desktop.isDesktopSupported()) {
                Desktop.getDesktop().open(dir);
            }
        } catch (Exception ignored) {
        }
    }

    private String getSelectedQualityValue() {
        int idx = qualityCombo.getSelectedIndex();
        if (idx >= 0 && idx < QUALITY_VALUES.length) {
            return QUALITY_VALUES[idx];
        }
        return "best";
    }

    private List<DownloadTask> filterTasks(List<DownloadTask> all) {
        if (currentPage == NavPage.ACTIVE_TASKS) {
            List<DownloadTask> res = new ArrayList<DownloadTask>();
            for (DownloadTask t : all) {
                if (t.getStatus() != DownloadTask.Status.COMPLETED) {
                    res.add(t);
                }
            }
            return res;
        }
        if (currentPage == NavPage.COMPLETED_TASKS) {
            List<DownloadTask> res = new ArrayList<DownloadTask>();
            for (DownloadTask t : all) {
                if (t.getStatus() == DownloadTask.Status.COMPLETED) {
                    res.add(t);
                }
            }
            return res;
        }
        return all;
    }

    private void rebuildTaskList() {
        List<DownloadTask> allTasks = taskManager.getTasks();
        List<DownloadTask> visibleTasks = filterTasks(allTasks);
        taskListContainer.removeAll();
        cardMap.clear();

        if (visibleTasks.isEmpty()) {
            JPanel emptyWrap = new JPanel(new BorderLayout());
            emptyWrap.setOpaque(false);
            emptyWrap.setBorder(BorderFactory.createEmptyBorder(72, 20, 72, 20));
            String headline = currentPage == NavPage.COMPLETED_TASKS ? "尚无已完成的下载" : "开始你的高速下载";
            String desc = currentPage == NavPage.COMPLETED_TASKS
                    ? "完成的视频、直链文件或 BT 任务将会展示在这里，点击即可快速打开所在文件夹"
                    : "粘贴 YouTube / Bilibili / 任意 HTTP/HTTPS 文件直链 / 磁力链接，或拖入 .torrent 文件 · 随时暂停与断点续传";
            JLabel emptyLbl = new JLabel(
                    "<html><center>"
                            + "<div style='font-size:15px;color:#E2E8F0;font-weight:bold;'>" + headline + "</div>"
                            + "<div style='margin-top:8px;font-size:12px;color:#64748B;'>" + desc + "</div>"
                            + "</center></html>",
                    JLabel.CENTER);
            emptyWrap.add(emptyLbl, BorderLayout.CENTER);
            taskListContainer.add(emptyWrap);
        } else {
            TaskCardPanel.ActionHandler handler = new TaskCardPanel.ActionHandler() {
                @Override
                public void onPause(DownloadTask task) {
                    taskManager.pauseTask(task);
                }

                @Override
                public void onResume(DownloadTask task) {
                    taskManager.resumeTask(task);
                }

                @Override
                public void onRemove(DownloadTask task) {
                    if (task.isBtTask()) {
                        Object[] choices = {"仅移除记录（保留文件）", "移除并删除已下载文件", "取消"};
                        int pick = JOptionPane.showOptionDialog(
                                MainWindow.this,
                                "确定要移除 BT 任务「" + task.getTitle() + "」吗？\n内部断点元数据会自动清理，请选择是否同时删除本地已下载数据：",
                                "移除 BT 任务",
                                JOptionPane.YES_NO_CANCEL_OPTION,
                                JOptionPane.QUESTION_MESSAGE,
                                null,
                                choices,
                                choices[0]
                        );
                        if (pick == 0) {
                            taskManager.removeTask(task, false);
                        } else if (pick == 1) {
                            taskManager.removeTask(task, true);
                        }
                        return;
                    }
                    boolean deletePartial = task.getStatus() != DownloadTask.Status.COMPLETED;
                    taskManager.removeTask(task, deletePartial);
                }

                @Override
                public void onRefreshUrl(DownloadTask task) {
                    promptAndRefreshDirectUrl(task);
                }

                @Override
                public void onUploadToNas(DownloadTask task) {
                    uploadCompletedTaskToNas(task);
                }
            };

            for (DownloadTask task : visibleTasks) {
                TaskCardPanel card = new TaskCardPanel(task, handler);
                card.setAlignmentX(Component.LEFT_ALIGNMENT);
                cardMap.put(task.getId(), card);
                taskListContainer.add(card);
                taskListContainer.add(Box.createVerticalStrut(10));
            }
        }

        updateSidebarMetrics(allTasks);
        taskListContainer.revalidate();
        taskListContainer.repaint();
    }

    private void flushDirtyTaskCards() {
        boolean needListRebuild = false;
        if (!dirtyTaskIds.isEmpty()) {
            for (String id : dirtyTaskIds) {
                dirtyTaskIds.remove(id);
                TaskCardPanel card = cardMap.get(id);
                if (card != null) {
                    card.updateFromTask();
                    if (currentPage == NavPage.ACTIVE_TASKS && card.getTask().getStatus() == DownloadTask.Status.COMPLETED) {
                        needListRebuild = true;
                    }
                }
            }
        }
        if (needListRebuild) {
            rebuildTaskList();
        } else {
            updateSidebarMetrics(taskManager.getTasks());
        }
    }

    private void updateSidebarMetrics(List<DownloadTask> allTasks) {
        int total = allTasks.size();
        int activeOrPaused = 0;
        int completed = 0;
        int running = 0;
        double downSpeed = 0.0;
        double upSpeed = 0.0;

        for (DownloadTask t : allTasks) {
            if (t.getStatus() == DownloadTask.Status.COMPLETED) {
                completed++;
            } else {
                activeOrPaused++;
            }
            if (t.isActive()) {
                running++;
            }
            if (t.getStatus() == DownloadTask.Status.DOWNLOADING) {
                downSpeed += t.getSpeedBytesPerSec();
                upSpeed += t.getUploadSpeedBytesPerSec();
            } else if (t.getStatus() == DownloadTask.Status.SEEDING) {
                upSpeed += t.getUploadSpeedBytesPerSec();
            } else if (t.getStatus() == DownloadTask.Status.TRANSFERRING_TO_NAS
                    || t.getStatus() == DownloadTask.Status.UPLOADING_TO_NAS) {
                upSpeed += t.getSpeedBytesPerSec();
            }
        }

        navAllBtn.setBadgeText(total > 0 ? String.valueOf(total) : null);
        navActiveBtn.setBadgeText(activeOrPaused > 0 ? String.valueOf(activeOrPaused) : null);
        navCompletedBtn.setBadgeText(completed > 0 ? String.valueOf(completed) : null);

        if (running > 0) {
            String speedText = upSpeed > 1.0
                    ? ("↓ " + FormatUtils.formatSpeed(downSpeed) + " · ↑ " + FormatUtils.formatSpeed(upSpeed))
                    : FormatUtils.formatSpeed(downSpeed);
            sidebarSpeedValue.setText(speedText);
            sidebarSpeedValue.setForeground(Theme.ACCENT_CYAN);
            String limitSuffix = taskManager.isSnailModeEnabled()
                    ? (" · 蜗牛限速 " + FormatUtils.formatSpeed(taskManager.getEffectiveDirectRateLimitBytesPerSec()))
                    : (" · 上传上限 " + (config.getBt().getMaxUploadRateKBps() > 0 ? config.getBt().getMaxUploadRateKBps() + " KB/s" : "不限"));
            sidebarActiveHint.setText("正在运行 " + running + " 个任务" + limitSuffix);
        } else {
            sidebarSpeedValue.setText("空闲 · 0 B/s");
            sidebarSpeedValue.setForeground(Theme.TEXT_SECONDARY);
            if (taskManager.isSnailModeEnabled()) {
                sidebarActiveHint.setText("蜗牛模式已开启 · 直链限速 "
                        + FormatUtils.formatSpeed(taskManager.getEffectiveDirectRateLimitBytesPerSec()));
            } else {
                sidebarActiveHint.setText(activeOrPaused > 0
                        ? (activeOrPaused + " 个已暂停任务可续传")
                        : "断点续传与护盘限速已就绪");
            }
        }
    }

    private void importBatchFile(File txtFile) {
        if (txtFile == null || !txtFile.isFile()) {
            JOptionPane.showMessageDialog(this, "批量列表文件不存在。", "导入失败", JOptionPane.WARNING_MESSAGE);
            return;
        }
        try {
            List<String> lines = Files.readAllLines(txtFile.toPath(), StandardCharsets.UTF_8);
            handleBatchLines(lines, txtFile.getName());
        } catch (Exception ex) {
            String msg = ex.getMessage() != null ? ex.getMessage() : ex.getClass().getSimpleName();
            appendLog("读取批量文件失败: " + msg);
            JOptionPane.showMessageDialog(this, "读取批量文件失败：\n" + msg, "导入失败", JOptionPane.ERROR_MESSAGE);
        }
    }

    private void handleBatchText(String rawText, String sourceLabel) {
        List<InputClassifier.Result> items = InputClassifier.classifyBatchText(rawText, forceDirectMode);
        promptAndEnqueueBatch(items, sourceLabel);
    }

    private void handleBatchLines(List<String> rawLines, String sourceLabel) {
        List<InputClassifier.Result> items = InputClassifier.classifyBatchLines(rawLines, forceDirectMode);
        promptAndEnqueueBatch(items, sourceLabel);
    }

    private void promptAndEnqueueBatch(List<InputClassifier.Result> items, String sourceLabel) {
        int directCount = 0;
        int videoCount = 0;
        int btCount = 0;
        int ignoredCount = 0;
        List<String> previewLines = new ArrayList<String>();

        for (InputClassifier.Result item : items) {
            InputClassifier.InputType t = item.getType();
            String tag = null;
            if (t == InputClassifier.InputType.DIRECT_HTTP) {
                directCount++;
                tag = "[HTTP]";
            } else if (t == InputClassifier.InputType.YOUTUBE || t == InputClassifier.InputType.BILIBILI) {
                videoCount++;
                tag = t == InputClassifier.InputType.BILIBILI ? "[B站]" : "[YT]";
            } else if (t == InputClassifier.InputType.BITTORRENT) {
                btCount++;
                tag = "[BT]";
            } else {
                ignoredCount++;
            }
            if (tag != null && previewLines.size() < 10) {
                String text = item.getNormalizedInput();
                if (text.length() > 78) {
                    text = text.substring(0, 75) + "...";
                }
                previewLines.add(tag + " " + text);
            }
        }

        int validCount = directCount + videoCount + btCount;
        if (validCount == 0) {
            JOptionPane.showMessageDialog(this,
                    "从「" + sourceLabel + "」未识别到可下载的有效链接（已忽略 " + ignoredCount + " 条无效/不支持项）。",
                    "批量导入", JOptionPane.INFORMATION_MESSAGE);
            return;
        }

        StringBuilder msg = new StringBuilder();
        msg.append("从「").append(sourceLabel).append("」识别到 ").append(validCount).append(" 条可下载任务：\n");
        msg.append("  · 直链文件: ").append(directCount).append(" 条\n");
        msg.append("  · 视频链接: ").append(videoCount).append(" 条\n");
        msg.append("  · BT 种子/磁力: ").append(btCount).append(" 条\n");
        if (ignoredCount > 0) {
            msg.append("  · 忽略无效行: ").append(ignoredCount).append(" 条\n");
        }
        msg.append("\n任务预览：\n");
        for (String line : previewLines) {
            msg.append("  ").append(line).append("\n");
        }
        if (validCount > previewLines.size()) {
            msg.append("  ... 其余 ").append(validCount - previewLines.size()).append(" 条\n");
        }
        msg.append("\n确认立即加入下载队列吗？");

        int pick = JOptionPane.showConfirmDialog(
                this,
                msg.toString(),
                "确认批量导入 (" + validCount + " 条)",
                JOptionPane.YES_NO_OPTION,
                JOptionPane.QUESTION_MESSAGE
        );
        if (pick != JOptionPane.YES_OPTION) {
            return;
        }

        int enqueued = taskManager.enqueueBatch(items, getSelectedQualityValue(), config.getOutputDir());
        clearComposerPreviewState();
        switchPage(NavPage.ALL_TASKS);
        appendLog("已从「" + sourceLabel + "」批量加入 " + enqueued + " 个任务");
    }

    private void promptAndRefreshDirectUrl(DownloadTask task) {
        if (task == null || !task.isDirectTask()) {
            return;
        }
        Object input = JOptionPane.showInputDialog(
                this,
                "请输入「" + task.getTitle() + "」的新下载直链（系统将校验文件长度与头部字节后无损续传）：",
                "更新下载链接",
                JOptionPane.PLAIN_MESSAGE,
                null,
                null,
                task.getUrl()
        );
        if (input == null) {
            return;
        }
        String newUrl = input.toString().trim();
        if (newUrl.isEmpty()) {
            return;
        }
        appendLog("正在校验新直链并准备续传: " + task.getTitle());
        Thread t = new Thread(() -> {
            try {
                taskManager.refreshDirectUrl(task, newUrl);
                SwingUtilities.invokeLater(() -> appendLog("新链接校验通过，已恢复下载: " + task.getTitle()));
            } catch (Exception ex) {
                String msg = ex.getMessage() != null ? ex.getMessage() : ex.getClass().getSimpleName();
                SwingUtilities.invokeLater(() -> {
                    appendLog("更新链接失败: " + msg);
                    JOptionPane.showMessageDialog(MainWindow.this, "更新链接失败：\n" + msg,
                            "校验未通过", JOptionPane.ERROR_MESSAGE);
                });
            }
        }, "ytdl-gui-refresh-url");
        t.setDaemon(true);
        t.start();
    }

    private void openNasDownloadStationWithComposerUrl() {
        String raw = urlField.getText().trim();
        switchPage(NavPage.SYNOLOGY_NAS);
        synologyNasPanel.prefillDownloadStationUrl(raw);
    }

    private void uploadCompletedTaskToNas(DownloadTask task) {
        if (task == null || task.getTargetFilePath() == null) {
            return;
        }
        File localPayload = new File(task.getTargetFilePath());
        if (!localPayload.exists()) {
            JOptionPane.showMessageDialog(this, "本地文件已不存在，无法上传：\n" + task.getTargetFilePath(),
                    "上传到群晖 NAS", JOptionPane.WARNING_MESSAGE);
            return;
        }
        if (!config.getNas().isConfigured()
                || config.getNas().getProtocol() == com.ytdl.nas.NasConfig.NasProtocol.SMB_STAGING) {
            int opt = JOptionPane.showConfirmDialog(this,
                    "请先在「偏好设置」中启用群晖 NAS 并选择 DSM Web API 或 WebDAV 协议。\n是否立即前往设置？",
                    "群晖 NAS 未配置", JOptionPane.YES_NO_OPTION);
            if (opt == JOptionPane.YES_OPTION) {
                switchPage(NavPage.SETTINGS);
            }
            return;
        }
        String defaultDir = config.getNas().getDefaultRemoteDir();
        String chosenDir = NasRemoteFolderDialog.chooseFolder(
                this,
                taskManager.getNasFileService(),
                config.getNas(),
                null,
                defaultDir);
        if (chosenDir == null || chosenDir.trim().isEmpty()) {
            return;
        }
        taskManager.enqueueNasUpload(localPayload, chosenDir.trim(), false);
        appendLog("已加入 NAS 上传队列: " + localPayload.getName() + " -> " + chosenDir.trim());
    }

    private void appendLog(String msg) {
        String line = "[" + LocalTime.now().format(TIME_FMT) + "] " + msg + "\n";
        logArea.append(line);
        if (logArea.getDocument().getLength() > 60000) {
            try {
                logArea.replaceRange("", 0, 15000);
            } catch (Exception ignored) {
            }
        }
        logArea.setCaretPosition(logArea.getDocument().getLength());
    }

    public static void launch(final CliOptions cliOptions) {
        SwingUtilities.invokeLater(() -> {
            Theme.installLookAndFeel();
            MainWindow window = new MainWindow(cliOptions);
            window.setVisible(true);
        });
    }
}
