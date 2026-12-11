package com.ytdl.gui;

import com.ytdl.DownloadService;
import com.ytdl.bilibili.BilibiliSessionStore;
import com.ytdl.bt.BtInputParser;
import com.ytdl.bt.TorrentMetadata;
import com.ytdl.cli.CliOptions;
import com.ytdl.cli.CliParser;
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
import java.awt.Insets;
import java.awt.Toolkit;
import java.awt.datatransfer.DataFlavor;
import java.awt.event.FocusAdapter;
import java.awt.event.FocusEvent;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.io.File;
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
    private final Theme.SidebarNavItem navSearchBtn;
    private final Theme.SidebarNavItem navLogsBtn;
    private final Theme.SidebarNavItem navSettingsBtn;

    // Sidebar status dock
    private final JLabel sidebarSpeedValue;
    private final JLabel sidebarActiveHint;
    private final Theme.PillBadge engineBadge;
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
    private final Theme.ModernButton customFmtBtn;
    private final Theme.ModernButton outputDirChipBtn;

    private final Theme.RoundedCardPanel previewCard;
    private final JLabel previewTitleLabel;
    private final JLabel previewMetaLabel;
    private final JPanel biliNoticeBar;
    private final JLabel biliNoticeLabel;

    private final JPanel taskListContainer;
    private final Map<String, TaskCardPanel> cardMap = new LinkedHashMap<String, TaskCardPanel>();
    private final Set<String> dirtyTaskIds = ConcurrentHashMap.newKeySet();

    // Search, Logs & Settings pages
    private final TorrentSearchPanel torrentSearchPanel;
    private final JTextArea logArea;
    private final SettingsPanel settingsPanel;

    private volatile VideoInfo currentParsedInfo;
    private volatile TorrentMetadata currentParsedTorrent;
    private volatile String currentParsedUrl;
    private volatile String customFormatSpec;
    private volatile String customBtFilesSpec;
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

        navSearchBtn = new Theme.SidebarNavItem("种子搜索", Icons.search(15, Theme.TEXT_SECONDARY));
        navLogsBtn = new Theme.SidebarNavItem("活动日志", Icons.terminal(15, Theme.TEXT_SECONDARY));
        navSettingsBtn = new Theme.SidebarNavItem("偏好设置", Icons.sliders(15, Theme.TEXT_SECONDARY));

        navSearchBtn.addActionListener(e -> switchPage(NavPage.TORRENT_SEARCH));
        navLogsBtn.addActionListener(e -> switchPage(NavPage.LOGS));
        navSettingsBtn.addActionListener(e -> switchPage(NavPage.SETTINGS));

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
        urlField = new Theme.PlaceholderTextField("粘贴 YouTube / Bilibili 链接、磁力链接、InfoHash 或拖入 .torrent 文件，按 Enter 解析...");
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

        composerLeft.add(qualityCombo);
        composerLeft.add(customFmtBtn);
        composerLeft.add(openTorrentBtn);
        composerLeft.add(outputDirChipBtn);

        JPanel composerRight = new JPanel(new FlowLayout(FlowLayout.RIGHT, 8, 0));
        composerRight.setOpaque(false);

        Theme.ModernButton pasteBtn = Theme.ModernButton.ghost("粘贴");
        pasteBtn.setMargin(new Insets(6, 10, 6, 10));
        pasteBtn.addActionListener(e -> pasteFromClipboard());

        parseBtn = Theme.ModernButton.secondary("解析");
        parseBtn.setMargin(new Insets(6, 14, 6, 14));
        parseBtn.addActionListener(e -> parseCurrentUrl());

        quickDownloadBtn = Theme.ModernButton.primary("立即下载");
        quickDownloadBtn.setMargin(new Insets(6, 16, 6, 16));
        quickDownloadBtn.addActionListener(e -> quickDownload());

        composerRight.add(pasteBtn);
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

        Theme.ModernButton enqueueBtn = Theme.ModernButton.primary("加入下载队列");
        enqueueBtn.setFont(Theme.FONT_SMALL_BOLD);
        enqueueBtn.setMargin(new Insets(6, 14, 6, 14));
        enqueueBtn.addActionListener(e -> enqueueParsedVideo());

        Theme.ModernButton closePreviewBtn = Theme.ModernButton.ghost("收起");
        closePreviewBtn.addActionListener(e -> previewCard.setVisible(false));

        previewBtns.add(enqueueBtn);
        previewBtns.add(closePreviewBtn);

        previewMain.add(previewText, BorderLayout.CENTER);
        previewMain.add(previewBtns, BorderLayout.EAST);
        previewCard.add(previewMain, BorderLayout.CENTER);

        // Optional Bilibili HD notice strip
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

        Theme.ModernButton noticeLoginBtn = Theme.ModernButton.secondary("扫码解锁高清");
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
        navSearchBtn.setActive(page == NavPage.TORRENT_SEARCH);
        navLogsBtn.setActive(page == NavPage.LOGS);
        navSettingsBtn.setActive(page == NavPage.SETTINGS);

        if (page == NavPage.TORRENT_SEARCH) {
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
                urlField.setText(((String) data).trim());
                urlField.requestFocusInWindow();
            }
        } catch (Exception ignored) {
        }
    }

    private void parseCurrentUrl() {
        final String rawUrl = urlField.getText().trim();
        if (rawUrl.isEmpty()) {
            JOptionPane.showMessageDialog(this, "请先输入 YouTube / Bilibili 视频链接，或磁力链接 / .torrent 路径 / InfoHash。",
                    "提示", JOptionPane.INFORMATION_MESSAGE);
            return;
        }

        final boolean isBt = BtInputParser.isBtInput(rawUrl);
        parseBtn.setEnabled(false);
        parseBtn.setText(isBt ? "解析种子..." : "解析中...");
        quickDownloadBtn.setEnabled(false);
        appendLog(isBt ? ("开始解析 BT 种子: " + rawUrl) : ("开始解析视频: " + rawUrl));

        Thread t = new Thread(() -> {
            try {
                if (isBt) {
                    TorrentMetadata meta = taskManager.fetchBtMetadata(rawUrl);
                    SwingUtilities.invokeLater(() -> {
                        currentParsedInfo = null;
                        currentParsedTorrent = meta;
                        currentParsedUrl = rawUrl;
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
                } else {
                    DownloadService svc = taskManager.createService();
                    VideoInfo info = svc.fetchInfoWithoutPrompt(rawUrl);
                    SwingUtilities.invokeLater(() -> {
                        currentParsedTorrent = null;
                        currentParsedInfo = info;
                        currentParsedUrl = rawUrl;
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
        biliNoticeBar.setVisible(false);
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
                        if (files != null) {
                            for (File f : files) {
                                if (f != null && f.isFile() && f.getName().toLowerCase(Locale.ROOT).endsWith(".torrent")) {
                                    switchPage(NavPage.ALL_TASKS);
                                    urlField.setText(f.getAbsolutePath());
                                    parseCurrentUrl();
                                    return true;
                                }
                            }
                        }
                    } else if (support.isDataFlavorSupported(DataFlavor.stringFlavor)) {
                        String text = (String) support.getTransferable().getTransferData(DataFlavor.stringFlavor);
                        if (text != null && !text.trim().isEmpty()) {
                            urlField.setText(text.trim());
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

        if (info.isLoginRecommended() && info.getQualityNotice() != null) {
            biliNoticeLabel.setText(info.getQualityNotice());
            biliNoticeBar.setVisible(true);
        } else {
            biliNoticeBar.setVisible(false);
        }

        previewCard.setVisible(true);
        revalidate();
        repaint();
    }

    private void quickDownload() {
        String rawUrl = urlField.getText().trim();
        if (rawUrl.isEmpty()) {
            JOptionPane.showMessageDialog(this, "请先输入视频链接、磁力链接、InfoHash 或选择 .torrent 文件。",
                    "提示", JOptionPane.INFORMATION_MESSAGE);
            return;
        }
        if (BtInputParser.isBtInput(rawUrl)) {
            TorrentMetadata matchedMeta = rawUrl.equals(currentParsedUrl) ? currentParsedTorrent : null;
            String filesSpec = (matchedMeta != null) ? customBtFilesSpec : null;
            taskManager.enqueueBt(rawUrl, matchedMeta, filesSpec, config.getOutputDir());
        } else {
            VideoInfo matchedInfo = rawUrl.equals(currentParsedUrl) ? currentParsedInfo : null;
            String formatSpec = (matchedInfo != null) ? customFormatSpec : null;
            String quality = getSelectedQualityValue();
            taskManager.enqueue(rawUrl, matchedInfo, quality, formatSpec, config.getOutputDir());
        }
        clearComposerPreviewState();
        if (currentPage == NavPage.COMPLETED_TASKS) {
            switchPage(NavPage.ALL_TASKS);
        }
    }

    private void enqueueParsedVideo() {
        if (currentParsedTorrent != null && currentParsedUrl != null) {
            taskManager.enqueueBt(currentParsedUrl, currentParsedTorrent, customBtFilesSpec, config.getOutputDir());
            clearComposerPreviewState();
            return;
        }
        if (currentParsedInfo == null || currentParsedUrl == null) {
            quickDownload();
            return;
        }
        taskManager.enqueue(currentParsedUrl, currentParsedInfo, getSelectedQualityValue(), customFormatSpec, config.getOutputDir());
        clearComposerPreviewState();
    }

    private void clearComposerPreviewState() {
        previewCard.setVisible(false);
        urlField.setText("");
        currentParsedInfo = null;
        currentParsedTorrent = null;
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
                    ? "完成的视频或 BT 任务将会展示在这里，点击即可快速打开所在文件夹"
                    : "粘贴 YouTube / Bilibili / 磁力链接 / InfoHash，或拖入 .torrent 文件 · 随时暂停与断点续传";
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
            sidebarActiveHint.setText("正在运行 " + running + " 个任务 · 上传上限 "
                    + (config.getBt().getMaxUploadRateKBps() > 0 ? config.getBt().getMaxUploadRateKBps() + " KB/s" : "不限"));
        } else {
            sidebarSpeedValue.setText("空闲 · 0 B/s");
            sidebarSpeedValue.setForeground(Theme.TEXT_SECONDARY);
            sidebarActiveHint.setText(activeOrPaused > 0
                    ? (activeOrPaused + " 个已暂停任务可续传")
                    : "断点续传与护盘限速已就绪");
        }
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
