package com.ytdl.gui;

import com.ytdl.DownloadService;
import com.ytdl.bilibili.BilibiliSessionStore;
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
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import javax.swing.Timer;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Desktop;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Toolkit;
import java.awt.datatransfer.DataFlavor;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.io.File;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Main desktop window for the YouTube & Bilibili High-Speed Video Downloader.
 */
public final class MainWindow extends JFrame {

    private static final DateTimeFormatter TIME_FMT = DateTimeFormatter.ofPattern("HH:mm:ss");

    private static final String[] QUALITY_LABELS = {
            "最佳画质 (推荐)",
            "4K 超清 (2160p)",
            "2K 超清 (1440p)",
            "1080p 全高清",
            "720p 高清",
            "480p 标清",
            "360p 快速直下",
            "仅音频 (M4A)"
    };
    private static final String[] QUALITY_VALUES = {
            "best", "2160p", "1440p", "1080p", "720p", "480p", "progressive", "audio"
    };

    private final GuiConfig config;
    private final DownloadTaskManager taskManager;

    // Header widgets
    private final Theme.PillBadge engineBadge;
    private final Theme.ModernButton biliAccountBtn;

    // Input & preview widgets
    private final JTextField urlField;
    private final Theme.ModernButton parseBtn;
    private final Theme.ModernButton quickDownloadBtn;
    private final JComboBox<String> qualityCombo;
    private final JLabel customFormatLabel;
    private final JTextField outputDirQuickField;

    private final Theme.RoundedCardPanel previewCard;
    private final JLabel previewTitleLabel;
    private final JLabel previewMetaLabel;
    private final JPanel biliNoticeBar;
    private final JLabel biliNoticeLabel;

    // Task list widgets
    private final JLabel taskHeaderLabel;
    private final Theme.PillBadge totalSpeedBadge;
    private final JPanel taskListContainer;
    private final Map<String, TaskCardPanel> cardMap = new LinkedHashMap<String, TaskCardPanel>();
    private final Set<String> dirtyTaskIds = ConcurrentHashMap.newKeySet();

    // Log drawer
    private final JPanel logPanel;
    private final JTextArea logArea;
    private final Theme.ModernButton toggleLogBtn;

    private volatile VideoInfo currentParsedInfo;
    private volatile String currentParsedUrl;
    private volatile String customFormatSpec;
    private final Timer uiRefreshTimer;

    public MainWindow(CliOptions initialCliOptions) {
        super("YouTube / Bilibili 视频下载器  v" + CliParser.APP_VERSION);
        this.config = GuiConfig.load(initialCliOptions);
        this.taskManager = new DownloadTaskManager(config, new TaskStore());

        setDefaultCloseOperation(DO_NOTHING_ON_CLOSE);
        setMinimumSize(new Dimension(920, 680));
        setPreferredSize(new Dimension(1020, 760));

        JPanel root = new JPanel(new BorderLayout());
        root.setBackground(Theme.BG_CANVAS);

        // ============================================================
        // 1. Header Bar
        // ============================================================
        JPanel header = new JPanel(new BorderLayout(12, 0));
        header.setBackground(Theme.BG_HEADER);
        header.setBorder(BorderFactory.createEmptyBorder(14, 20, 14, 20));

        JPanel brandBox = new JPanel(new FlowLayout(FlowLayout.LEFT, 10, 0));
        brandBox.setOpaque(false);

        JLabel appTitle = new JLabel("Video Downloader");
        appTitle.setFont(Theme.FONT_TITLE);
        appTitle.setForeground(Color.WHITE);

        Theme.PillBadge versionBadge = new Theme.PillBadge("v" + CliParser.APP_VERSION,
                new Color(0x1E, 0x3A, 0x8A), new Color(0xBF, 0xDB, 0xFE));
        engineBadge = new Theme.PillBadge("Pure-Java MP4",
                new Color(0x06, 0x4E, 0x3B), new Color(0xA7, 0xF3, 0xD0));

        brandBox.add(appTitle);
        brandBox.add(versionBadge);
        brandBox.add(engineBadge);

        JPanel headerActions = new JPanel(new FlowLayout(FlowLayout.RIGHT, 8, 0));
        headerActions.setOpaque(false);

        biliAccountBtn = Theme.ModernButton.headerGhost("B站扫码登录");
        biliAccountBtn.addActionListener(e -> openBilibiliQrLoginAndRefresh());

        Theme.ModernButton openDirBtn = Theme.ModernButton.headerGhost("打开下载目录");
        openDirBtn.addActionListener(e -> openDefaultOutputDirectory());

        Theme.ModernButton settingsBtn = Theme.ModernButton.headerGhost("偏好设置");
        settingsBtn.addActionListener(e -> openSettingsDialog());

        headerActions.add(biliAccountBtn);
        headerActions.add(openDirBtn);
        headerActions.add(settingsBtn);

        header.add(brandBox, BorderLayout.WEST);
        header.add(headerActions, BorderLayout.EAST);
        root.add(header, BorderLayout.NORTH);

        // ============================================================
        // 2. Main Content Container
        // ============================================================
        JPanel content = new JPanel(new BorderLayout(0, 14));
        content.setBackground(Theme.BG_CANVAS);
        content.setBorder(BorderFactory.createEmptyBorder(16, 20, 14, 20));

        JPanel topCards = new JPanel();
        topCards.setLayout(new BoxLayout(topCards, BoxLayout.Y_AXIS));
        topCards.setOpaque(false);

        // --- URL Input Card ---
        Theme.RoundedCardPanel inputCard = new Theme.RoundedCardPanel(12);
        inputCard.setLayout(new BorderLayout(0, 10));
        inputCard.setBorder(BorderFactory.createEmptyBorder(14, 16, 14, 16));

        JPanel urlRow = new JPanel(new BorderLayout(8, 0));
        urlRow.setOpaque(false);

        urlField = Theme.createStyledTextField("粘贴 YouTube 链接 / 视频ID，或 Bilibili 链接 / BV号");
        urlField.addActionListener(e -> parseCurrentUrl());

        JPanel urlButtons = new JPanel(new FlowLayout(FlowLayout.RIGHT, 8, 0));
        urlButtons.setOpaque(false);

        Theme.ModernButton pasteBtn = Theme.ModernButton.secondary("粘贴");
        pasteBtn.addActionListener(e -> pasteFromClipboard());

        parseBtn = Theme.ModernButton.secondary("解析视频");
        parseBtn.addActionListener(e -> parseCurrentUrl());

        quickDownloadBtn = Theme.ModernButton.primary("立即下载");
        quickDownloadBtn.addActionListener(e -> quickDownload());

        urlButtons.add(pasteBtn);
        urlButtons.add(parseBtn);
        urlButtons.add(quickDownloadBtn);

        urlRow.add(urlField, BorderLayout.CENTER);
        urlRow.add(urlButtons, BorderLayout.EAST);
        inputCard.add(urlRow, BorderLayout.NORTH);

        // Quick options strip (Quality + Output Dir)
        JPanel optionsRow = new JPanel(new BorderLayout(12, 0));
        optionsRow.setOpaque(false);

        JPanel leftOpts = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 0));
        leftOpts.setOpaque(false);

        JLabel qLbl = new JLabel("画质预设:");
        qLbl.setFont(Theme.FONT_SMALL_BOLD);
        qLbl.setForeground(Theme.TEXT_SECONDARY);

        qualityCombo = new JComboBox<String>(QUALITY_LABELS);
        qualityCombo.setPreferredSize(new Dimension(150, 30));
        qualityCombo.addActionListener(e -> {
            customFormatSpec = null;
            updateCustomFormatLabel();
        });

        Theme.ModernButton customFmtBtn = Theme.ModernButton.secondary("自定义流格式");
        customFmtBtn.setFont(Theme.FONT_SMALL_BOLD);
        customFmtBtn.addActionListener(e -> openFormatPicker());

        customFormatLabel = new JLabel();
        customFormatLabel.setFont(Theme.FONT_SMALL_BOLD);
        customFormatLabel.setForeground(Theme.ACCENT_BLUE);
        customFormatLabel.setVisible(false);

        leftOpts.add(qLbl);
        leftOpts.add(qualityCombo);
        leftOpts.add(customFmtBtn);
        leftOpts.add(customFormatLabel);

        JPanel rightOpts = new JPanel(new FlowLayout(FlowLayout.RIGHT, 6, 0));
        rightOpts.setOpaque(false);

        JLabel dirLbl = new JLabel("保存至:");
        dirLbl.setFont(Theme.FONT_SMALL_BOLD);
        dirLbl.setForeground(Theme.TEXT_SECONDARY);

        outputDirQuickField = Theme.createStyledTextField("保存目录");
        outputDirQuickField.setText(config.getOutputDir());
        outputDirQuickField.setPreferredSize(new Dimension(240, 30));

        Theme.ModernButton chooseDirBtn = Theme.ModernButton.secondary("更改");
        chooseDirBtn.setFont(Theme.FONT_SMALL_BOLD);
        chooseDirBtn.addActionListener(e -> chooseQuickOutputDir());

        rightOpts.add(dirLbl);
        rightOpts.add(outputDirQuickField);
        rightOpts.add(chooseDirBtn);

        optionsRow.add(leftOpts, BorderLayout.WEST);
        optionsRow.add(rightOpts, BorderLayout.EAST);
        inputCard.add(optionsRow, BorderLayout.SOUTH);

        topCards.add(inputCard);

        // --- Video Preview Card (shown after parsing) ---
        previewCard = new Theme.RoundedCardPanel(12);
        previewCard.setLayout(new BorderLayout(0, 8));
        previewCard.setBorder(BorderFactory.createEmptyBorder(12, 16, 12, 16));
        previewCard.setBorderColor(new Color(0xBF, 0xDB, 0xFE));
        previewCard.setBackground(Theme.SOFT_BLUE_BG);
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

        JPanel previewButtons = new JPanel(new FlowLayout(FlowLayout.RIGHT, 8, 0));
        previewButtons.setOpaque(false);

        Theme.ModernButton addQueueBtn = Theme.ModernButton.success("加入下载队列");
        addQueueBtn.addActionListener(e -> enqueueParsedVideo());

        Theme.ModernButton dismissPreviewBtn = Theme.ModernButton.secondary("收起");
        dismissPreviewBtn.addActionListener(e -> previewCard.setVisible(false));

        previewButtons.add(addQueueBtn);
        previewButtons.add(dismissPreviewBtn);

        previewMain.add(previewText, BorderLayout.CENTER);
        previewMain.add(previewButtons, BorderLayout.EAST);
        previewCard.add(previewMain, BorderLayout.CENTER);

        // Optional Bilibili login notice strip
        biliNoticeBar = new JPanel(new BorderLayout(10, 0));
        biliNoticeBar.setOpaque(true);
        biliNoticeBar.setBackground(Theme.SOFT_AMBER_BG);
        biliNoticeBar.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createLineBorder(new Color(0xFD, 0xE6, 0x8A), 1, true),
                BorderFactory.createEmptyBorder(6, 10, 6, 10)
        ));
        biliNoticeLabel = new JLabel();
        biliNoticeLabel.setFont(Theme.FONT_SMALL);
        biliNoticeLabel.setForeground(new Color(0x92, 0x40, 0x0E));

        Theme.ModernButton noticeLoginBtn = Theme.ModernButton.primary("扫码登录解锁高清");
        noticeLoginBtn.setFont(Theme.FONT_SMALL_BOLD);
        noticeLoginBtn.addActionListener(e -> openBilibiliQrLoginAndRefresh());

        biliNoticeBar.add(biliNoticeLabel, BorderLayout.CENTER);
        biliNoticeBar.add(noticeLoginBtn, BorderLayout.EAST);
        biliNoticeBar.setVisible(false);
        previewCard.add(biliNoticeBar, BorderLayout.SOUTH);

        topCards.add(Box.createVerticalStrut(10));
        topCards.add(previewCard);

        content.add(topCards, BorderLayout.NORTH);

        // ============================================================
        // 3. Task Queue Section
        // ============================================================
        JPanel taskSection = new JPanel(new BorderLayout(0, 8));
        taskSection.setOpaque(false);

        JPanel taskToolbar = new JPanel(new BorderLayout(10, 0));
        taskToolbar.setOpaque(false);

        JPanel leftToolbar = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 0));
        leftToolbar.setOpaque(false);

        taskHeaderLabel = new JLabel("下载任务");
        taskHeaderLabel.setFont(Theme.FONT_SECTION);
        taskHeaderLabel.setForeground(Theme.TEXT_PRIMARY);

        totalSpeedBadge = new Theme.PillBadge("空闲", Theme.SOFT_SLATE_BG, Theme.TEXT_MUTED);

        leftToolbar.add(taskHeaderLabel);
        leftToolbar.add(totalSpeedBadge);

        JPanel rightToolbar = new JPanel(new FlowLayout(FlowLayout.RIGHT, 6, 0));
        rightToolbar.setOpaque(false);

        Theme.ModernButton pauseAllBtn = Theme.ModernButton.secondary("全部暂停");
        pauseAllBtn.setFont(Theme.FONT_SMALL_BOLD);
        pauseAllBtn.addActionListener(e -> taskManager.pauseAll());

        Theme.ModernButton resumeAllBtn = Theme.ModernButton.secondary("全部继续");
        resumeAllBtn.setFont(Theme.FONT_SMALL_BOLD);
        resumeAllBtn.addActionListener(e -> taskManager.resumeAll());

        Theme.ModernButton clearDoneBtn = Theme.ModernButton.secondary("清除已完成");
        clearDoneBtn.setFont(Theme.FONT_SMALL_BOLD);
        clearDoneBtn.addActionListener(e -> taskManager.clearCompleted());

        toggleLogBtn = Theme.ModernButton.secondary("活动日志");
        toggleLogBtn.setFont(Theme.FONT_SMALL_BOLD);
        toggleLogBtn.addActionListener(e -> toggleLogPanel());

        rightToolbar.add(pauseAllBtn);
        rightToolbar.add(resumeAllBtn);
        rightToolbar.add(clearDoneBtn);
        rightToolbar.add(toggleLogBtn);

        taskToolbar.add(leftToolbar, BorderLayout.WEST);
        taskToolbar.add(rightToolbar, BorderLayout.EAST);
        taskSection.add(taskToolbar, BorderLayout.NORTH);

        taskListContainer = new JPanel();
        taskListContainer.setLayout(new BoxLayout(taskListContainer, BoxLayout.Y_AXIS));
        taskListContainer.setBackground(Theme.BG_CANVAS);
        taskListContainer.setBorder(BorderFactory.createEmptyBorder(2, 2, 10, 2));

        JScrollPane taskScroll = new JScrollPane(taskListContainer);
        taskScroll.setBorder(BorderFactory.createEmptyBorder());
        taskScroll.getViewport().setBackground(Theme.BG_CANVAS);
        taskScroll.getVerticalScrollBar().setUnitIncrement(18);
        taskSection.add(taskScroll, BorderLayout.CENTER);

        content.add(taskSection, BorderLayout.CENTER);

        // ============================================================
        // 4. Collapsible Log Drawer
        // ============================================================
        logPanel = new JPanel(new BorderLayout(0, 4));
        logPanel.setOpaque(false);
        logPanel.setVisible(false);

        logArea = new JTextArea(6, 80);
        logArea.setEditable(false);
        logArea.setFont(Theme.FONT_MONO);
        logArea.setBackground(new Color(0x0F, 0x17, 0x2A));
        logArea.setForeground(new Color(0xE2, 0xE8, 0xF0));
        logArea.setBorder(BorderFactory.createEmptyBorder(8, 10, 8, 10));

        JScrollPane logScroll = new JScrollPane(logArea);
        logScroll.setPreferredSize(new Dimension(900, 130));
        logScroll.setBorder(BorderFactory.createLineBorder(Theme.BORDER_COLOR));
        logPanel.add(logScroll, BorderLayout.CENTER);

        content.add(logPanel, BorderLayout.SOUTH);

        root.add(content, BorderLayout.CENTER);
        setContentPane(root);

        // Wire task manager callbacks (thread-safe dirty-set batching for high performance)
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

        // 100ms batched UI refresh timer keeps Swing EDT ultra-smooth even under 64 worker threads
        uiRefreshTimer = new Timer(100, e -> flushDirtyTaskCards());
        uiRefreshTimer.start();

        addWindowListener(new WindowAdapter() {
            @Override
            public void windowClosing(WindowEvent e) {
                uiRefreshTimer.stop();
                taskManager.shutdown();
                dispose();
                System.exit(0);
            }
        });

        refreshHeaderBadges();
        rebuildTaskList();
        pack();
        setLocationRelativeTo(null);

        if (initialCliOptions != null && initialCliOptions.getUrl() != null && !initialCliOptions.getUrl().trim().isEmpty()) {
            urlField.setText(initialCliOptions.getUrl().trim());
        }
    }

    private void refreshHeaderBadges() {
        try {
            DownloadService svc = taskManager.createService();
            if (svc.isFfmpegAvailable()) {
                engineBadge.updateBadge("Pure-Java + FFmpeg (4K)",
                        new Color(0x06, 0x4E, 0x3B), new Color(0xA7, 0xF3, 0xD0));
            } else {
                engineBadge.updateBadge("Pure-Java MP4 (1080p)",
                        new Color(0x1E, 0x3A, 0x8A), new Color(0xBF, 0xDB, 0xFE));
            }
        } catch (Exception ignored) {
        }

        boolean biliLoggedIn = BilibiliSessionStore.loadSavedCookieHeader() != null;
        biliAccountBtn.setText(biliLoggedIn ? "B站已登录" : "B站扫码登录");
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
            JOptionPane.showMessageDialog(this, "请先输入 YouTube 或 Bilibili 视频链接 / BV号。",
                    "提示", JOptionPane.INFORMATION_MESSAGE);
            return;
        }

        parseBtn.setEnabled(false);
        parseBtn.setText("解析中...");
        quickDownloadBtn.setEnabled(false);
        appendLog("开始解析视频: " + rawUrl);

        Thread t = new Thread(() -> {
            try {
                DownloadService svc = taskManager.createService();
                VideoInfo info = svc.fetchInfoWithoutPrompt(rawUrl);
                SwingUtilities.invokeLater(() -> {
                    currentParsedInfo = info;
                    currentParsedUrl = rawUrl;
                    customFormatSpec = null;
                    updateCustomFormatLabel();
                    showVideoPreview(info);
                    parseBtn.setEnabled(true);
                    parseBtn.setText("解析视频");
                    quickDownloadBtn.setEnabled(true);
                    appendLog("解析成功: " + info.getTitle() + " (" + info.getFormats().size() + " 个可用流)");
                });
            } catch (Exception ex) {
                SwingUtilities.invokeLater(() -> {
                    parseBtn.setEnabled(true);
                    parseBtn.setText("解析视频");
                    quickDownloadBtn.setEnabled(true);
                    String msg = ex.getMessage() != null ? ex.getMessage() : ex.getClass().getSimpleName();
                    appendLog("解析失败: " + msg);
                    JOptionPane.showMessageDialog(MainWindow.this, "解析视频失败:\n" + msg,
                            "解析失败", JOptionPane.ERROR_MESSAGE);
                });
            }
        }, "ytdl-gui-parse");
        t.setDaemon(true);
        t.start();
    }

    private void showVideoPreview(VideoInfo info) {
        previewTitleLabel.setText(info.getTitle());
        String meta = "作者: " + info.getAuthor()
                + "   |   时长: " + FormatUtils.formatDuration(info.getLengthSeconds())
                + "   |   播放: " + FormatUtils.formatCount(info.getViewCount())
                + "   |   可用流: " + info.getFormats().size() + " 个";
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
            JOptionPane.showMessageDialog(this, "请先输入视频链接或视频 ID。", "提示", JOptionPane.INFORMATION_MESSAGE);
            return;
        }
        VideoInfo matchedInfo = rawUrl.equals(currentParsedUrl) ? currentParsedInfo : null;
        String formatSpec = (matchedInfo != null) ? customFormatSpec : null;
        String quality = getSelectedQualityValue();
        String outputDir = getActiveOutputDir();

        taskManager.enqueue(rawUrl, matchedInfo, quality, formatSpec, outputDir);
        urlField.setText("");
        previewCard.setVisible(false);
        currentParsedInfo = null;
        currentParsedUrl = null;
        customFormatSpec = null;
        updateCustomFormatLabel();
    }

    private void enqueueParsedVideo() {
        if (currentParsedInfo == null || currentParsedUrl == null) {
            quickDownload();
            return;
        }
        taskManager.enqueue(currentParsedUrl, currentParsedInfo, getSelectedQualityValue(), customFormatSpec, getActiveOutputDir());
        previewCard.setVisible(false);
        urlField.setText("");
        currentParsedInfo = null;
        currentParsedUrl = null;
        customFormatSpec = null;
        updateCustomFormatLabel();
    }

    private void openFormatPicker() {
        if (currentParsedInfo == null) {
            JOptionPane.showMessageDialog(this, "请先点击「解析视频」，再选择自定义音视频流格式。",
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
            updateCustomFormatLabel();
        }
    }

    private void updateCustomFormatLabel() {
        if (customFormatSpec != null && !customFormatSpec.isEmpty()) {
            customFormatLabel.setText("已选流: -f " + customFormatSpec);
            customFormatLabel.setVisible(true);
        } else {
            customFormatLabel.setVisible(false);
        }
    }

    private void openBilibiliQrLoginAndRefresh() {
        try {
            DownloadService svc = taskManager.createService();
            BilibiliQrDialog dlg = new BilibiliQrDialog(this, svc);
            dlg.setVisible(true);
            refreshHeaderBadges();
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

    private void openSettingsDialog() {
        SettingsDialog dlg = new SettingsDialog(this, config, taskManager);
        dlg.setVisible(true);
        if (dlg.isSaved()) {
            outputDirQuickField.setText(config.getOutputDir());
            refreshHeaderBadges();
            appendLog("偏好设置已更新（线程数=" + config.getThreads() + ", 并发任务数=" + config.getMaxConcurrentTasks() + "）");
        }
    }

    private void chooseQuickOutputDir() {
        JFileChooser fc = new JFileChooser(new File(getActiveOutputDir()));
        fc.setFileSelectionMode(JFileChooser.DIRECTORIES_ONLY);
        fc.setDialogTitle("选择保存目录");
        if (fc.showOpenDialog(this) == JFileChooser.APPROVE_OPTION && fc.getSelectedFile() != null) {
            String dir = fc.getSelectedFile().getAbsolutePath();
            outputDirQuickField.setText(dir);
            config.setOutputDir(dir);
            config.save();
        }
    }

    private void openDefaultOutputDirectory() {
        try {
            File dir = new File(getActiveOutputDir());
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

    private String getActiveOutputDir() {
        String text = outputDirQuickField.getText().trim();
        return text.isEmpty() ? config.getOutputDir() : text;
    }

    private void rebuildTaskList() {
        List<DownloadTask> allTasks = taskManager.getTasks();
        taskListContainer.removeAll();
        cardMap.clear();

        if (allTasks.isEmpty()) {
            JPanel emptyPanel = new JPanel(new BorderLayout());
            emptyPanel.setOpaque(false);
            emptyPanel.setBorder(BorderFactory.createEmptyBorder(60, 20, 60, 20));
            JLabel emptyLbl = new JLabel(
                    "<html><center><div style='font-size:14px;color:#475569;font-weight:bold;'>暂无下载任务</div>"
                            + "<div style='margin-top:6px;color:#94A3B8;'>在上方粘贴 YouTube / Bilibili 链接即可开始高速多线程下载，支持随时暂停与断点续传</div></center></html>",
                    JLabel.CENTER);
            emptyPanel.add(emptyLbl, BorderLayout.CENTER);
            taskListContainer.add(emptyPanel);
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
                    boolean deletePartial = task.getStatus() != DownloadTask.Status.COMPLETED;
                    taskManager.removeTask(task, deletePartial);
                }
            };

            for (DownloadTask task : allTasks) {
                TaskCardPanel card = new TaskCardPanel(task, handler);
                cardMap.put(task.getId(), card);
                taskListContainer.add(card);
                taskListContainer.add(Box.createVerticalStrut(10));
            }
        }

        updateTaskSummaryBar(allTasks.size());
        taskListContainer.revalidate();
        taskListContainer.repaint();
    }

    private void flushDirtyTaskCards() {
        if (!dirtyTaskIds.isEmpty()) {
            for (String id : dirtyTaskIds) {
                dirtyTaskIds.remove(id);
                TaskCardPanel card = cardMap.get(id);
                if (card != null) {
                    card.updateFromTask();
                }
            }
        }
        updateTaskSummaryBar(cardMap.size());
    }

    private void updateTaskSummaryBar(int totalCount) {
        int active = taskManager.getActiveCount();
        taskHeaderLabel.setText("下载任务 (" + totalCount + ")");
        if (active > 0) {
            double speed = taskManager.getTotalActiveSpeed();
            totalSpeedBadge.updateBadge(
                    "进行中: " + active + "  |  总速度: " + FormatUtils.formatSpeed(speed),
                    Theme.SOFT_BLUE_BG, Theme.ACCENT_BLUE
            );
        } else {
            totalSpeedBadge.updateBadge("空闲", Theme.SOFT_SLATE_BG, Theme.TEXT_MUTED);
        }
    }

    private void toggleLogPanel() {
        boolean next = !logPanel.isVisible();
        logPanel.setVisible(next);
        toggleLogBtn.setText(next ? "隐藏日志" : "活动日志");
        revalidate();
        repaint();
    }

    private void appendLog(String msg) {
        String line = "[" + LocalTime.now().format(TIME_FMT) + "] " + msg + "\n";
        logArea.append(line);
        if (logArea.getDocument().getLength() > 40000) {
            try {
                logArea.replaceRange("", 0, 10000);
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
