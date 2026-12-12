package com.ytdl.gui;

import com.ytdl.nas.NasConfig;
import com.ytdl.nas.NasFileService;
import com.ytdl.nas.NasRemoteEntry;
import com.ytdl.nas.SynologyPathUtil;
import com.ytdl.nas.dsm.SynologyApiException;
import com.ytdl.nas.dsm.SynologyDownloadStationClient;
import com.ytdl.nas.dsm.SynologyDownloadTask;
import com.ytdl.nas.security.NasTlsException;
import com.ytdl.util.FormatUtils;

import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.JFileChooser;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTable;
import javax.swing.ListSelectionModel;
import javax.swing.SwingWorker;
import javax.swing.Timer;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import javax.swing.filechooser.FileNameExtensionFilter;
import javax.swing.table.DefaultTableCellRenderer;
import javax.swing.table.DefaultTableModel;
import java.awt.BorderLayout;
import java.awt.CardLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Insets;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

/**
 * Dedicated Synology NAS workspace panel with two tabs:
 * <ol>
 *   <li>File Browser &amp; Multi-threaded Pull (breadcrumb nav, filter, mkdir, upload, recursive pull)</li>
 *   <li>Download Station Remote Offline Tasks (URL/Magnet/.torrent push, smart YouTube/Bilibili routing,
 *       pause/resume/delete, visibility-aware polling that stops when hidden or idle to protect NAS HDD sleep)</li>
 * </ol>
 */
public final class SynologyNasPanel extends JPanel {

    private static final String TAB_FILES = "FILES";
    private static final String TAB_DS = "DOWNLOAD_STATION";
    private static final int DS_POLL_INTERVAL_MS = 2500;

    private final GuiConfig config;
    private final DownloadTaskManager taskManager;
    private final Runnable onOpenSettings;
    private final Runnable onSwitchToDownloads;
    private final BiConsumer<String, String> onLocalDownloadThenUpload;
    private final Consumer<String> onLog;

    private final Theme.PillBadge connectionBadge;
    private final Theme.ModernButton tabFilesBtn;
    private final Theme.ModernButton tabDsBtn;
    private final CardLayout tabCardLayout = new CardLayout();
    private final JPanel tabContentPanel = new JPanel(tabCardLayout);

    private String activeTab = TAB_FILES;
    private boolean workspaceVisible = false;

    // Tab 1: File browser state & controls
    private String currentRemotePath = "/";
    private final List<NasRemoteEntry> allCurrentEntries = new ArrayList<NasRemoteEntry>();
    private final List<NasRemoteEntry> visibleEntries = new ArrayList<NasRemoteEntry>();
    private final JPanel breadcrumbPanel;
    private final Theme.PlaceholderTextField filterField;
    private final DefaultTableModel fileTableModel;
    private final JTable fileTable;
    private final JLabel fileStatusLabel;
    private final Theme.ModernButton upDirBtn;
    private final Theme.ModernButton mkdirBtn;
    private final Theme.ModernButton uploadFileBtn;
    private final Theme.ModernButton pullBtn;

    // Tab 2: Download Station state & controls
    private final List<SynologyDownloadTask> remoteTasks = new ArrayList<SynologyDownloadTask>();
    private final Theme.PlaceholderTextField dsInputField;
    private final Theme.PlaceholderTextField dsDestField;
    private final Theme.ModernButton dsPushBtn;
    private final DefaultTableModel dsTableModel;
    private final JTable dsTable;
    private final JLabel dsStatusLabel;
    private final Timer dsPollTimer;
    private volatile boolean dsRefreshInFlight = false;

    public SynologyNasPanel(GuiConfig config,
                            DownloadTaskManager taskManager,
                            Runnable onOpenSettings,
                            Runnable onSwitchToDownloads,
                            BiConsumer<String, String> onLocalDownloadThenUpload,
                            Consumer<String> onLog) {
        this.config = config;
        this.taskManager = taskManager;
        this.onOpenSettings = onOpenSettings;
        this.onSwitchToDownloads = onSwitchToDownloads;
        this.onLocalDownloadThenUpload = onLocalDownloadThenUpload;
        this.onLog = onLog;

        setLayout(new BorderLayout(0, 14));
        setBackground(Theme.BG_CANVAS);
        setBorder(BorderFactory.createEmptyBorder(22, 28, 20, 28));

        // ------------------------------------------------------------------
        // Top Header + Tab Switcher
        // ------------------------------------------------------------------
        JPanel topStack = new JPanel();
        topStack.setLayout(new BoxLayout(topStack, BoxLayout.Y_AXIS));
        topStack.setOpaque(false);

        JPanel header = new JPanel(new BorderLayout(12, 0));
        header.setOpaque(false);
        header.setAlignmentX(Component.LEFT_ALIGNMENT);

        JPanel titleStack = new JPanel();
        titleStack.setLayout(new BoxLayout(titleStack, BoxLayout.Y_AXIS));
        titleStack.setOpaque(false);

        JLabel title = new JLabel("群晖 NAS 工作区");
        title.setFont(Theme.FONT_HERO);
        title.setForeground(Theme.TEXT_PRIMARY);

        JLabel subtitle = new JLabel("浏览 NAS 共享文件并多线程断点拉取到本地，或推送磁力 / 直链至 Download Station 24×7 远程挂机");
        subtitle.setFont(Theme.FONT_SMALL);
        subtitle.setForeground(Theme.TEXT_MUTED);

        titleStack.add(title);
        titleStack.add(Box.createVerticalStrut(4));
        titleStack.add(subtitle);

        JPanel headerRight = new JPanel(new FlowLayout(FlowLayout.RIGHT, 8, 0));
        headerRight.setOpaque(false);

        connectionBadge = new Theme.PillBadge("未配置 NAS", Theme.PILL_SLATE_BG, Theme.TEXT_SECONDARY);
        Theme.ModernButton settingsBtn = Theme.ModernButton.secondary("NAS 连接设置");
        settingsBtn.addActionListener(e -> {
            if (onOpenSettings != null) {
                onOpenSettings.run();
            }
        });
        headerRight.add(connectionBadge);
        headerRight.add(settingsBtn);

        header.add(titleStack, BorderLayout.WEST);
        header.add(headerRight, BorderLayout.EAST);

        // Segmented tab bar
        JPanel tabBar = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 0));
        tabBar.setOpaque(false);
        tabBar.setAlignmentX(Component.LEFT_ALIGNMENT);

        tabFilesBtn = Theme.ModernButton.secondary("NAS 文件浏览与拉取");
        tabFilesBtn.addActionListener(e -> switchTab(TAB_FILES));

        tabDsBtn = Theme.ModernButton.secondary("Download Station 远程挂机");
        tabDsBtn.addActionListener(e -> switchTab(TAB_DS));

        tabBar.add(tabFilesBtn);
        tabBar.add(tabDsBtn);

        topStack.add(header);
        topStack.add(Box.createVerticalStrut(12));
        topStack.add(tabBar);
        add(topStack, BorderLayout.NORTH);

        // ------------------------------------------------------------------
        // Tab 1: File Browser & Multi-threaded Pull
        // ------------------------------------------------------------------
        JPanel filesTab = new JPanel(new BorderLayout(0, 10));
        filesTab.setOpaque(false);

        Theme.RoundedCardPanel browserToolbar = new Theme.RoundedCardPanel(10);
        browserToolbar.setLayout(new BorderLayout(10, 8));
        browserToolbar.setBorder(BorderFactory.createEmptyBorder(10, 12, 10, 12));

        breadcrumbPanel = new JPanel(new FlowLayout(FlowLayout.LEFT, 4, 0));
        breadcrumbPanel.setOpaque(false);

        JPanel browserControls = new JPanel(new FlowLayout(FlowLayout.RIGHT, 6, 0));
        browserControls.setOpaque(false);

        filterField = Theme.createDarkTextField("过滤当前目录...");
        filterField.setPreferredSize(new Dimension(170, 30));
        filterField.getDocument().addDocumentListener(new DocumentListener() {
            @Override
            public void insertUpdate(DocumentEvent e) {
                applyFileFilter();
            }

            @Override
            public void removeUpdate(DocumentEvent e) {
                applyFileFilter();
            }

            @Override
            public void changedUpdate(DocumentEvent e) {
                applyFileFilter();
            }
        });

        upDirBtn = Theme.ModernButton.secondary("上级");
        upDirBtn.addActionListener(e -> {
            if (!"/".equals(currentRemotePath)) {
                loadRemoteDirectory(SynologyPathUtil.parentPath(currentRemotePath));
            }
        });

        Theme.ModernButton refreshDirBtn = Theme.ModernButton.secondary("刷新");
        refreshDirBtn.addActionListener(e -> loadRemoteDirectory(currentRemotePath));

        mkdirBtn = Theme.ModernButton.secondary("新建文件夹");
        mkdirBtn.addActionListener(e -> promptCreateRemoteFolder());

        uploadFileBtn = Theme.ModernButton.secondary("上传本地文件...");
        uploadFileBtn.addActionListener(e -> promptUploadLocalFile());

        browserControls.add(filterField);
        browserControls.add(upDirBtn);
        browserControls.add(refreshDirBtn);
        browserControls.add(mkdirBtn);
        browserControls.add(uploadFileBtn);

        browserToolbar.add(breadcrumbPanel, BorderLayout.CENTER);
        browserToolbar.add(browserControls, BorderLayout.EAST);
        filesTab.add(browserToolbar, BorderLayout.NORTH);

        fileTableModel = new DefaultTableModel(new String[]{"名称", "类型", "大小", "修改时间"}, 0) {
            @Override
            public boolean isCellEditable(int row, int column) {
                return false;
            }
        };
        fileTable = createDarkTable(fileTableModel);
        fileTable.getColumnModel().getColumn(0).setPreferredWidth(380);
        fileTable.getColumnModel().getColumn(1).setPreferredWidth(90);
        fileTable.getColumnModel().getColumn(2).setPreferredWidth(110);
        fileTable.getColumnModel().getColumn(3).setPreferredWidth(150);
        fileTable.addMouseListener(new MouseAdapter() {
            @Override
            public void mouseClicked(MouseEvent e) {
                if (e.getClickCount() == 2) {
                    int row = fileTable.getSelectedRow();
                    if (row >= 0 && row < visibleEntries.size()) {
                        NasRemoteEntry entry = visibleEntries.get(row);
                        if (entry.isDirectory()) {
                            loadRemoteDirectory(entry.getPath());
                        } else {
                            pullSelectedEntries();
                        }
                    }
                }
            }
        });

        JScrollPane fileScroll = new JScrollPane(fileTable);
        Theme.styleDarkScrollPane(fileScroll, Theme.BG_CARD);
        fileScroll.setBorder(BorderFactory.createLineBorder(Theme.BORDER_SUBTLE, 1, true));
        filesTab.add(fileScroll, BorderLayout.CENTER);

        JPanel fileFooter = new JPanel(new BorderLayout(10, 0));
        fileFooter.setOpaque(false);

        fileStatusLabel = new JLabel("请先在「偏好设置」中启用并配置群晖 NAS 连接。");
        fileStatusLabel.setFont(Theme.FONT_SMALL);
        fileStatusLabel.setForeground(Theme.TEXT_MUTED);

        JPanel fileFooterBtns = new JPanel(new FlowLayout(FlowLayout.RIGHT, 8, 0));
        fileFooterBtns.setOpaque(false);

        pullBtn = Theme.ModernButton.primary("下载到本地（多线程续传）");
        pullBtn.setIcon(Icons.download(13, Color.WHITE));
        pullBtn.setIconTextGap(6);
        pullBtn.setMargin(new Insets(6, 14, 6, 14));
        pullBtn.addActionListener(e -> pullSelectedEntries());

        fileFooterBtns.add(pullBtn);
        fileFooter.add(fileStatusLabel, BorderLayout.CENTER);
        fileFooter.add(fileFooterBtns, BorderLayout.EAST);
        filesTab.add(fileFooter, BorderLayout.SOUTH);

        // ------------------------------------------------------------------
        // Tab 2: Download Station Remote Offline Tasks
        // ------------------------------------------------------------------
        JPanel dsTab = new JPanel(new BorderLayout(0, 12));
        dsTab.setOpaque(false);

        Theme.RoundedCardPanel pushCard = new Theme.RoundedCardPanel(10);
        pushCard.setLayout(new BoxLayout(pushCard, BoxLayout.Y_AXIS));
        pushCard.setBorder(BorderFactory.createEmptyBorder(12, 14, 12, 14));

        JPanel pushRow1 = new JPanel(new BorderLayout(8, 0));
        pushRow1.setOpaque(false);
        pushRow1.setAlignmentX(Component.LEFT_ALIGNMENT);

        dsInputField = Theme.createDarkTextField("粘贴 Magnet 磁力链接、HTTP/HTTPS 直链、FTP/ED2K 或本地 .torrent 文件路径...");
        dsInputField.addActionListener(e -> submitToDownloadStation());

        Theme.ModernButton chooseTorrentBtn = Theme.ModernButton.secondary("选择 .torrent");
        chooseTorrentBtn.addActionListener(e -> chooseTorrentFile());

        dsPushBtn = Theme.ModernButton.primary("提交到群晖挂机");
        dsPushBtn.setMargin(new Insets(6, 14, 6, 14));
        dsPushBtn.addActionListener(e -> submitToDownloadStation());

        JPanel pushRow1Btns = new JPanel(new FlowLayout(FlowLayout.RIGHT, 6, 0));
        pushRow1Btns.setOpaque(false);
        pushRow1Btns.add(chooseTorrentBtn);
        pushRow1Btns.add(dsPushBtn);

        pushRow1.add(dsInputField, BorderLayout.CENTER);
        pushRow1.add(pushRow1Btns, BorderLayout.EAST);

        JPanel pushRow2 = new JPanel(new BorderLayout(8, 0));
        pushRow2.setOpaque(false);
        pushRow2.setAlignmentX(Component.LEFT_ALIGNMENT);

        JLabel destLbl = new JLabel("群晖保存目录:");
        destLbl.setFont(Theme.FONT_SMALL_BOLD);
        destLbl.setForeground(Theme.TEXT_SECONDARY);

        dsDestField = Theme.createDarkTextField("例如 /downloads");
        dsDestField.setText(config.getNas().getDefaultRemoteDir());

        Theme.ModernButton browseDsDestBtn = Theme.ModernButton.secondary("选择 NAS 目录...");
        browseDsDestBtn.addActionListener(e -> chooseDsDestination());

        pushRow2.add(destLbl, BorderLayout.WEST);
        pushRow2.add(dsDestField, BorderLayout.CENTER);
        pushRow2.add(browseDsDestBtn, BorderLayout.EAST);

        pushCard.add(pushRow1);
        pushCard.add(Box.createVerticalStrut(8));
        pushCard.add(pushRow2);
        dsTab.add(pushCard, BorderLayout.NORTH);

        dsTableModel = new DefaultTableModel(
                new String[]{"任务名称", "状态", "进度", "大小", "下载速度", "目标目录", "类型"}, 0) {
            @Override
            public boolean isCellEditable(int row, int column) {
                return false;
            }
        };
        dsTable = createDarkTable(dsTableModel);
        dsTable.getColumnModel().getColumn(0).setPreferredWidth(280);
        dsTable.getColumnModel().getColumn(1).setPreferredWidth(85);
        dsTable.getColumnModel().getColumn(2).setPreferredWidth(70);
        dsTable.getColumnModel().getColumn(3).setPreferredWidth(95);
        dsTable.getColumnModel().getColumn(4).setPreferredWidth(95);
        dsTable.getColumnModel().getColumn(5).setPreferredWidth(140);
        dsTable.getColumnModel().getColumn(6).setPreferredWidth(55);

        JScrollPane dsScroll = new JScrollPane(dsTable);
        Theme.styleDarkScrollPane(dsScroll, Theme.BG_CARD);
        dsScroll.setBorder(BorderFactory.createLineBorder(Theme.BORDER_SUBTLE, 1, true));
        dsTab.add(dsScroll, BorderLayout.CENTER);

        JPanel dsFooter = new JPanel(new BorderLayout(8, 0));
        dsFooter.setOpaque(false);

        dsStatusLabel = new JLabel("仅在查看此页且存在进行中任务时自动轮询（空闲时自动停止，保护群晖硬盘休眠）");
        dsStatusLabel.setFont(Theme.FONT_SMALL);
        dsStatusLabel.setForeground(Theme.TEXT_MUTED);

        JPanel dsActions = new JPanel(new FlowLayout(FlowLayout.RIGHT, 6, 0));
        dsActions.setOpaque(false);

        Theme.ModernButton dsRefreshBtn = Theme.ModernButton.secondary("刷新");
        dsRefreshBtn.addActionListener(e -> refreshDownloadStationTasks(true));

        Theme.ModernButton dsPauseBtn = Theme.ModernButton.secondary("暂停");
        dsPauseBtn.addActionListener(e -> controlSelectedDsTask("pause"));

        Theme.ModernButton dsResumeBtn = Theme.ModernButton.secondary("继续");
        dsResumeBtn.addActionListener(e -> controlSelectedDsTask("resume"));

        Theme.ModernButton dsDeleteBtn = Theme.ModernButton.dangerGhost("删除");
        dsDeleteBtn.addActionListener(e -> controlSelectedDsTask("delete"));

        Theme.ModernButton dsOpenFolderBtn = Theme.ModernButton.secondary("浏览下载目录");
        dsOpenFolderBtn.addActionListener(e -> jumpToSelectedDsTaskDestination());

        dsActions.add(dsRefreshBtn);
        dsActions.add(dsPauseBtn);
        dsActions.add(dsResumeBtn);
        dsActions.add(dsOpenFolderBtn);
        dsActions.add(dsDeleteBtn);

        dsFooter.add(dsStatusLabel, BorderLayout.CENTER);
        dsFooter.add(dsActions, BorderLayout.EAST);
        dsTab.add(dsFooter, BorderLayout.SOUTH);

        tabContentPanel.setOpaque(false);
        tabContentPanel.add(filesTab, TAB_FILES);
        tabContentPanel.add(dsTab, TAB_DS);
        add(tabContentPanel, BorderLayout.CENTER);

        dsPollTimer = new Timer(DS_POLL_INTERVAL_MS, e -> {
            if (workspaceVisible && TAB_DS.equals(activeTab) && config.getNas().isConfigured()) {
                refreshDownloadStationTasks(false);
            } else {
                stopDsPolling();
            }
        });
        dsPollTimer.setRepeats(true);

        refreshHeaderFromConfig();
        rebuildBreadcrumbs();
        updateTabButtonStyles();
    }

    /**
     * Called by MainWindow whenever the user enters or leaves the Synology NAS workspace.
     */
    public void onWorkspaceVisibilityChanged(boolean visible) {
        this.workspaceVisible = visible;
        refreshHeaderFromConfig();
        if (!visible) {
            stopDsPolling();
            return;
        }
        if (config.getNas().isConfigured() && config.getNas().getProtocol() != NasConfig.NasProtocol.SMB_STAGING) {
            if (TAB_FILES.equals(activeTab)) {
                loadRemoteDirectory(currentRemotePath);
            } else {
                refreshDownloadStationTasks(true);
            }
        } else {
            fileStatusLabel.setText("请先点击右上角「NAS 连接设置」启用并配置群晖 NAS。");
            fileStatusLabel.setForeground(Theme.ACCENT_AMBER);
        }
    }

    public void refreshHeaderFromConfig() {
        NasConfig nas = config.getNas();
        if (nas != null && nas.isConfigured()) {
            String proto = nas.getProtocol() == NasConfig.NasProtocol.WEBDAV
                    ? "WebDAV"
                    : (nas.getProtocol() == NasConfig.NasProtocol.SMB_STAGING ? "SMB 暂存" : "DSM API");
            connectionBadge.updateBadge(proto + " · " + nas.getHost(), Theme.PILL_GREEN_BG, Theme.PILL_GREEN_FG);
            if (dsDestField.getText().trim().isEmpty()) {
                dsDestField.setText(nas.getDefaultRemoteDir());
            }
        } else {
            connectionBadge.updateBadge("未配置 NAS", Theme.PILL_SLATE_BG, Theme.TEXT_SECONDARY);
        }
    }

    public void prefillDownloadStationUrl(String rawUrl) {
        switchTab(TAB_DS);
        if (rawUrl != null && !rawUrl.trim().isEmpty()) {
            dsInputField.setText(rawUrl.trim());
        }
        dsDestField.setText(config.getNas().getDefaultRemoteDir());
    }

    private void switchTab(String tabName) {
        this.activeTab = tabName;
        tabCardLayout.show(tabContentPanel, tabName);
        updateTabButtonStyles();
        if (TAB_DS.equals(tabName)) {
            if (workspaceVisible && config.getNas().isConfigured()) {
                refreshDownloadStationTasks(true);
            }
        } else {
            stopDsPolling();
            if (workspaceVisible && config.getNas().isConfigured() && allCurrentEntries.isEmpty()) {
                loadRemoteDirectory(currentRemotePath);
            }
        }
    }

    private void updateTabButtonStyles() {
        if (TAB_FILES.equals(activeTab)) {
            tabFilesBtn.setPalette(Theme.PILL_BLUE_BG, Theme.PILL_BLUE_BG, Theme.PILL_BLUE_FG, Theme.ACCENT_BLUE);
            tabDsBtn.setPalette(Theme.BG_ELEVATED, Theme.BG_CARD_HOVER, Theme.TEXT_SECONDARY, Theme.BORDER_DEFAULT);
        } else {
            tabDsBtn.setPalette(Theme.PILL_BLUE_BG, Theme.PILL_BLUE_BG, Theme.PILL_BLUE_FG, Theme.ACCENT_BLUE);
            tabFilesBtn.setPalette(Theme.BG_ELEVATED, Theme.BG_CARD_HOVER, Theme.TEXT_SECONDARY, Theme.BORDER_DEFAULT);
        }
    }

    // ======================================================================
    // Tab 1: File Browser & Pull Actions
    // ======================================================================

    private void loadRemoteDirectory(final String targetPath) {
        if (!ensureRemoteProtocolReady()) {
            return;
        }
        final String normalized = SynologyPathUtil.toFileStationPath(targetPath);
        fileStatusLabel.setText("正在读取群晖目录 " + normalized + " ...");
        fileStatusLabel.setForeground(Theme.TEXT_SECONDARY);

        new SwingWorker<List<NasRemoteEntry>, Void>() {
            @Override
            protected List<NasRemoteEntry> doInBackground() throws Exception {
                return taskManager.getNasFileService().listDirectory(config.getNas(), null, normalized);
            }

            @Override
            protected void done() {
                try {
                    List<NasRemoteEntry> entries = get();
                    currentRemotePath = normalized;
                    allCurrentEntries.clear();
                    allCurrentEntries.addAll(entries);
                    rebuildBreadcrumbs();
                    applyFileFilter();
                    upDirBtn.setEnabled(!"/".equals(currentRemotePath));
                    mkdirBtn.setEnabled(!"/".equals(currentRemotePath));
                    uploadFileBtn.setEnabled(!"/".equals(currentRemotePath));
                    fileStatusLabel.setText("目录 " + currentRemotePath + " 共 " + entries.size() + " 项（双击文件夹进入，或选中文件/目录拉取到本地）");
                    fileStatusLabel.setForeground(Theme.TEXT_MUTED);
                } catch (Exception ex) {
                    Throwable cause = ex.getCause() != null ? ex.getCause() : ex;
                    if (handleInteractiveAuthOrTls(cause, () -> loadRemoteDirectory(normalized))) {
                        return;
                    }
                    fileStatusLabel.setText("读取目录失败: " + friendlyError(cause));
                    fileStatusLabel.setForeground(Theme.ACCENT_RED);
                }
            }
        }.execute();
    }

    private void rebuildBreadcrumbs() {
        breadcrumbPanel.removeAll();
        Theme.ModernButton rootBtn = Theme.ModernButton.subtlePill("NAS 根目录");
        rootBtn.setMargin(new Insets(3, 8, 3, 8));
        rootBtn.addActionListener(e -> loadRemoteDirectory("/"));
        breadcrumbPanel.add(rootBtn);

        if (!"/".equals(currentRemotePath)) {
            String[] parts = currentRemotePath.substring(1).split("/");
            StringBuilder acc = new StringBuilder();
            for (String part : parts) {
                if (part.isEmpty()) {
                    continue;
                }
                acc.append('/').append(part);
                final String segPath = acc.toString();

                JLabel sep = new JLabel("/");
                sep.setFont(Theme.FONT_SMALL);
                sep.setForeground(Theme.TEXT_MUTED);
                breadcrumbPanel.add(sep);

                Theme.ModernButton segBtn = Theme.ModernButton.subtlePill(part);
                segBtn.setMargin(new Insets(3, 8, 3, 8));
                segBtn.addActionListener(e -> loadRemoteDirectory(segPath));
                breadcrumbPanel.add(segBtn);
            }
        }
        breadcrumbPanel.revalidate();
        breadcrumbPanel.repaint();
    }

    private void applyFileFilter() {
        String q = filterField.getText().trim().toLowerCase(Locale.ROOT);
        visibleEntries.clear();
        fileTableModel.setRowCount(0);
        SimpleDateFormat sdf = new SimpleDateFormat("yyyy-MM-dd HH:mm");

        for (NasRemoteEntry e : allCurrentEntries) {
            if (!q.isEmpty() && !e.getName().toLowerCase(Locale.ROOT).contains(q)) {
                continue;
            }
            visibleEntries.add(e);
            String typeLabel = e.isShareRoot() ? "共享目录" : (e.isDirectory() ? "文件夹" : "文件");
            String sizeLabel = e.isDirectory() ? "-" : FormatUtils.formatBytes(e.getSizeBytes());
            String modLabel = e.getModifiedEpochMs() > 0
                    ? sdf.format(new Date(e.getModifiedEpochMs()))
                    : "-";
            fileTableModel.addRow(new Object[]{
                    (e.isDirectory() ? "[目录] " : "") + e.getName(),
                    typeLabel,
                    sizeLabel,
                    modLabel
            });
        }
    }

    private void promptCreateRemoteFolder() {
        if ("/".equals(currentRemotePath)) {
            return;
        }
        String name = JOptionPane.showInputDialog(this, "在 " + currentRemotePath + " 下新建文件夹：",
                "新建群晖文件夹", JOptionPane.PLAIN_MESSAGE);
        if (name == null || name.trim().isEmpty()) {
            return;
        }
        final String folderName = name.trim();
        fileStatusLabel.setText("正在创建文件夹 " + folderName + " ...");
        new SwingWorker<Void, Void>() {
            @Override
            protected Void doInBackground() throws Exception {
                taskManager.getNasFileService().createFolder(config.getNas(), null, currentRemotePath, folderName, true);
                return null;
            }

            @Override
            protected void done() {
                try {
                    get();
                    log("已在群晖创建文件夹: " + SynologyPathUtil.joinPath(currentRemotePath, folderName));
                    loadRemoteDirectory(currentRemotePath);
                } catch (Exception ex) {
                    Throwable cause = ex.getCause() != null ? ex.getCause() : ex;
                    if (handleInteractiveAuthOrTls(cause, () -> promptCreateRemoteFolder())) {
                        return;
                    }
                    JOptionPane.showMessageDialog(SynologyNasPanel.this,
                            "创建失败: " + friendlyError(cause), "错误", JOptionPane.ERROR_MESSAGE);
                }
            }
        }.execute();
    }

    private void promptUploadLocalFile() {
        if ("/".equals(currentRemotePath)) {
            JOptionPane.showMessageDialog(this, "请先进入一个共享文件夹后再上传文件。",
                    "提示", JOptionPane.INFORMATION_MESSAGE);
            return;
        }
        JFileChooser fc = new JFileChooser(new File(config.getOutputDir()));
        fc.setFileSelectionMode(JFileChooser.FILES_AND_DIRECTORIES);
        fc.setDialogTitle("选择要上传到 " + currentRemotePath + " 的本地文件或文件夹");
        if (fc.showOpenDialog(this) != JFileChooser.APPROVE_OPTION || fc.getSelectedFile() == null) {
            return;
        }
        File selected = fc.getSelectedFile();
        taskManager.enqueueNasUpload(selected, currentRemotePath, false);
        log("已加入 NAS 上传队列: " + selected.getName() + " -> " + currentRemotePath);
        if (onSwitchToDownloads != null) {
            onSwitchToDownloads.run();
        }
    }

    private void pullSelectedEntries() {
        int[] rows = fileTable.getSelectedRows();
        if (rows == null || rows.length == 0) {
            JOptionPane.showMessageDialog(this, "请先在列表中选择至少一个文件或文件夹。",
                    "提示", JOptionPane.INFORMATION_MESSAGE);
            return;
        }
        final List<NasRemoteEntry> chosen = new ArrayList<NasRemoteEntry>();
        for (int r : rows) {
            if (r >= 0 && r < visibleEntries.size()) {
                chosen.add(visibleEntries.get(r));
            }
        }
        if (chosen.isEmpty()) {
            return;
        }

        final String localBaseDir = config.getOutputDir();
        pullBtn.setEnabled(false);
        fileStatusLabel.setText("正在准备从群晖拉取选中的 " + chosen.size() + " 项...");

        new SwingWorker<Integer, Void>() {
            @Override
            protected Integer doInBackground() throws Exception {
                int enqueued = 0;
                for (NasRemoteEntry entry : chosen) {
                    if (entry.isDirectory()) {
                        List<NasRemoteEntry> nestedFiles = taskManager.getNasFileService()
                                .listDirectoryRecursiveFiles(config.getNas(), null, entry.getPath());
                        String rootPrefix = entry.getPath();
                        File folderOutBase = new File(localBaseDir, entry.getName());
                        for (NasRemoteEntry f : nestedFiles) {
                            String relParent = SynologyPathUtil.parentPath(f.getPath());
                            String sub = relParent.startsWith(rootPrefix)
                                    ? relParent.substring(rootPrefix.length())
                                    : "";
                            while (sub.startsWith("/")) {
                                sub = sub.substring(1);
                            }
                            File outDir = sub.isEmpty() ? folderOutBase : new File(folderOutBase, sub.replace('/', File.separatorChar));
                            taskManager.enqueueNasPull(f.getPath(), outDir.getAbsolutePath());
                            enqueued++;
                        }
                    } else {
                        taskManager.enqueueNasPull(entry.getPath(), localBaseDir);
                        enqueued++;
                    }
                }
                return enqueued;
            }

            @Override
            protected void done() {
                pullBtn.setEnabled(true);
                try {
                    int count = get();
                    if (count == 0) {
                        fileStatusLabel.setText("所选目录中没有可下载的文件。");
                        return;
                    }
                    fileStatusLabel.setText("已将 " + count + " 个 NAS 文件加入多线程下载队列！");
                    fileStatusLabel.setForeground(Theme.PILL_GREEN_FG);
                    log("已将 " + count + " 个群晖文件加入本地多线程拉取队列");
                    if (onSwitchToDownloads != null) {
                        onSwitchToDownloads.run();
                    }
                } catch (Exception ex) {
                    Throwable cause = ex.getCause() != null ? ex.getCause() : ex;
                    fileStatusLabel.setText("创建拉取任务失败: " + friendlyError(cause));
                    fileStatusLabel.setForeground(Theme.ACCENT_RED);
                }
            }
        }.execute();
    }

    // ======================================================================
    // Tab 2: Download Station Remote Offline Actions
    // ======================================================================

    private void chooseTorrentFile() {
        JFileChooser fc = new JFileChooser(new File(config.getOutputDir()));
        fc.setFileFilter(new FileNameExtensionFilter("BitTorrent 种子文件 (*.torrent)", "torrent"));
        fc.setDialogTitle("选择本地 .torrent 种子文件");
        if (fc.showOpenDialog(this) == JFileChooser.APPROVE_OPTION && fc.getSelectedFile() != null) {
            dsInputField.setText(fc.getSelectedFile().getAbsolutePath());
        }
    }

    private void chooseDsDestination() {
        if (!ensureRemoteProtocolReady()) {
            return;
        }
        String chosen = NasRemoteFolderDialog.chooseFolder(
                this,
                taskManager.getNasFileService(),
                config.getNas(),
                null,
                dsDestField.getText().trim());
        if (chosen != null && !chosen.isEmpty()) {
            dsDestField.setText(chosen);
        }
    }

    private void submitToDownloadStation() {
        if (!ensureDsmProtocolReady()) {
            return;
        }
        final String rawInput = dsInputField.getText().trim();
        if (rawInput.isEmpty()) {
            JOptionPane.showMessageDialog(this, "请先输入磁力链接、直链或选择本地 .torrent 文件。",
                    "提示", JOptionPane.WARNING_MESSAGE);
            return;
        }
        final String destDir = dsDestField.getText().trim().isEmpty()
                ? config.getNas().getDefaultRemoteDir() : dsDestField.getText().trim();

        // Smart routing for YouTube / Bilibili URLs
        if (SynologyDownloadStationClient.shouldPreferLocalDownloadThenUpload(rawInput)) {
            int choice = JOptionPane.showOptionDialog(
                    this,
                    "群晖 Download Station 无法直接解析并混流 YouTube / Bilibili 视频。\n\n"
                            + "推荐改用“本机高速下载 + 完成后自动上传到群晖 NAS (" + destDir + ")”！",
                    "智能下载路由建议",
                    JOptionPane.YES_NO_OPTION,
                    JOptionPane.INFORMATION_MESSAGE,
                    null,
                    new String[]{"本机下载并自动传 NAS", "取消"},
                    "本机下载并自动传 NAS");
            if (choice == 0 && onLocalDownloadThenUpload != null) {
                dsInputField.setText("");
                onLocalDownloadThenUpload.accept(rawInput, destDir);
            }
            return;
        }

        dsPushBtn.setEnabled(false);
        dsStatusLabel.setText("正在推送任务到群晖 Download Station...");
        dsStatusLabel.setForeground(Theme.TEXT_SECONDARY);

        new SwingWorker<Void, Void>() {
            @Override
            protected Void doInBackground() throws Exception {
                String lower = rawInput.toLowerCase(Locale.ROOT);
                boolean isUri = lower.startsWith("http://") || lower.startsWith("https://")
                        || lower.startsWith("magnet:") || lower.startsWith("ftp://")
                        || lower.startsWith("ftps://") || lower.startsWith("ed2k://");
                Path maybeTorrent = null;
                if (!isUri && lower.endsWith(".torrent")) {
                    try {
                        Path p = Paths.get(rawInput);
                        if (Files.isRegularFile(p)) {
                            maybeTorrent = p;
                        }
                    } catch (Exception ignored) {
                    }
                }
                if (maybeTorrent != null) {
                    taskManager.getNasFileService().pushTorrentToDownloadStation(
                            config.getNas(), null, maybeTorrent, destDir);
                } else {
                    taskManager.getNasFileService().pushUrlToDownloadStation(
                            config.getNas(), null, rawInput, destDir);
                }
                return null;
            }

            @Override
            protected void done() {
                dsPushBtn.setEnabled(true);
                try {
                    get();
                    dsInputField.setText("");
                    dsStatusLabel.setText("✓ 已成功提交到群晖 Download Station -> " + destDir);
                    dsStatusLabel.setForeground(Theme.PILL_GREEN_FG);
                    log("已推送任务至群晖 Download Station: " + destDir);
                    refreshDownloadStationTasks(true);
                } catch (Exception ex) {
                    Throwable cause = ex.getCause() != null ? ex.getCause() : ex;
                    if (handleInteractiveAuthOrTls(cause, () -> submitToDownloadStation())) {
                        return;
                    }
                    dsStatusLabel.setText("推送失败: " + friendlyError(cause));
                    dsStatusLabel.setForeground(Theme.ACCENT_RED);
                }
            }
        }.execute();
    }

    private void refreshDownloadStationTasks(final boolean userInitiated) {
        if (!config.getNas().isConfigured() || config.getNas().getProtocol() != NasConfig.NasProtocol.DSM_API) {
            stopDsPolling();
            if (userInitiated) {
                dsStatusLabel.setText("Download Station 远程挂机仅支持 DSM Web API 协议（请在设置中切换协议）。");
                dsStatusLabel.setForeground(Theme.ACCENT_AMBER);
            }
            return;
        }
        if (dsRefreshInFlight) {
            return;
        }
        dsRefreshInFlight = true;

        new SwingWorker<List<SynologyDownloadTask>, Void>() {
            @Override
            protected List<SynologyDownloadTask> doInBackground() throws Exception {
                return taskManager.getNasFileService().listRemoteTasks(config.getNas(), null);
            }

            @Override
            protected void done() {
                dsRefreshInFlight = false;
                try {
                    List<SynologyDownloadTask> tasks = get();
                    String prevSelectedId = getSelectedDsTaskId();

                    remoteTasks.clear();
                    remoteTasks.addAll(tasks);
                    dsTableModel.setRowCount(0);
                    int activeCount = 0;
                    int restoreRow = -1;

                    for (int i = 0; i < tasks.size(); i++) {
                        SynologyDownloadTask t = tasks.get(i);
                        if (isPollingActiveStatus(t)) {
                            activeCount++;
                        }
                        if (prevSelectedId != null && prevSelectedId.equals(t.getId())) {
                            restoreRow = i;
                        }
                        String prog = String.format(Locale.US, "%.1f%%", t.getProgressFraction() * 100.0);
                        String size = t.getSizeBytes() > 0 ? FormatUtils.formatBytes(t.getSizeBytes()) : "-";
                        String speed = t.getDownloadSpeedBps() > 0
                                ? FormatUtils.formatBytes(t.getDownloadSpeedBps()) + "/s" : "-";
                        dsTableModel.addRow(new Object[]{
                                t.getTitle(),
                                t.getLocalizedStatus(),
                                prog,
                                size,
                                speed,
                                t.getDestination(),
                                t.getType().toUpperCase(Locale.ROOT)
                        });
                    }
                    if (restoreRow >= 0 && restoreRow < dsTable.getRowCount()) {
                        dsTable.setRowSelectionInterval(restoreRow, restoreRow);
                    }

                    if (activeCount > 0 && workspaceVisible && TAB_DS.equals(activeTab)) {
                        startDsPolling();
                        dsStatusLabel.setText("共 " + tasks.size() + " 个远程任务（" + activeCount + " 个活跃 · 正在每 2.5 秒自动刷新）");
                        dsStatusLabel.setForeground(Theme.TEXT_SECONDARY);
                    } else {
                        stopDsPolling();
                        dsStatusLabel.setText("共 " + tasks.size() + " 个远程任务（无进行中任务，已自动停止轮询以保护硬盘休眠）");
                        dsStatusLabel.setForeground(Theme.TEXT_MUTED);
                    }
                } catch (Exception ex) {
                    stopDsPolling();
                    Throwable cause = ex.getCause() != null ? ex.getCause() : ex;
                    if (userInitiated && handleInteractiveAuthOrTls(cause, () -> refreshDownloadStationTasks(true))) {
                        return;
                    }
                    dsStatusLabel.setText("获取远程任务失败: " + friendlyError(cause));
                    dsStatusLabel.setForeground(Theme.ACCENT_RED);
                }
            }
        }.execute();
    }

    private void controlSelectedDsTask(final String action) {
        int row = dsTable.getSelectedRow();
        if (row < 0 || row >= remoteTasks.size()) {
            JOptionPane.showMessageDialog(this, "请先选择一个远程挂机任务。", "提示", JOptionPane.INFORMATION_MESSAGE);
            return;
        }
        final SynologyDownloadTask task = remoteTasks.get(row);
        if ("delete".equals(action)) {
            int ok = JOptionPane.showConfirmDialog(this,
                    "确定从群晖 Download Station 删除任务「" + task.getTitle() + "」吗？（不会删除已下载完成的磁盘文件）",
                    "删除远程任务", JOptionPane.YES_NO_OPTION);
            if (ok != JOptionPane.YES_OPTION) {
                return;
            }
        }
        dsStatusLabel.setText("正在执行操作: " + action + " ...");
        new SwingWorker<Void, Void>() {
            @Override
            protected Void doInBackground() throws Exception {
                if ("pause".equals(action)) {
                    taskManager.getNasFileService().pauseRemoteTask(config.getNas(), null, task.getId());
                } else if ("resume".equals(action)) {
                    taskManager.getNasFileService().resumeRemoteTask(config.getNas(), null, task.getId());
                } else if ("delete".equals(action)) {
                    taskManager.getNasFileService().deleteRemoteTask(config.getNas(), null, task.getId(), false);
                }
                return null;
            }

            @Override
            protected void done() {
                try {
                    get();
                    refreshDownloadStationTasks(true);
                } catch (Exception ex) {
                    Throwable cause = ex.getCause() != null ? ex.getCause() : ex;
                    dsStatusLabel.setText("任务操作失败: " + friendlyError(cause));
                    dsStatusLabel.setForeground(Theme.ACCENT_RED);
                }
            }
        }.execute();
    }

    private void jumpToSelectedDsTaskDestination() {
        int row = dsTable.getSelectedRow();
        if (row < 0 || row >= remoteTasks.size()) {
            JOptionPane.showMessageDialog(this, "请先选择一个远程任务。", "提示", JOptionPane.INFORMATION_MESSAGE);
            return;
        }
        String dest = remoteTasks.get(row).getDestination();
        switchTab(TAB_FILES);
        loadRemoteDirectory(dest != null && !dest.isEmpty() ? dest : "/");
    }

    private String getSelectedDsTaskId() {
        int row = dsTable.getSelectedRow();
        if (row >= 0 && row < remoteTasks.size()) {
            return remoteTasks.get(row).getId();
        }
        return null;
    }

    private static boolean isPollingActiveStatus(SynologyDownloadTask t) {
        if (t == null || t.isFinished()) {
            return false;
        }
        String s = t.getStatus() != null ? t.getStatus().toLowerCase(Locale.ROOT) : "";
        return !"paused".equals(s) && !"error".equals(s) && !"finished".equals(s);
    }

    private void startDsPolling() {
        if (!dsPollTimer.isRunning()) {
            dsPollTimer.start();
        }
    }

    private void stopDsPolling() {
        if (dsPollTimer.isRunning()) {
            dsPollTimer.stop();
        }
    }

    // ======================================================================
    // Shared Helpers & Interactive TLS/2FA Recovery
    // ======================================================================

    private boolean ensureRemoteProtocolReady() {
        NasConfig nas = config.getNas();
        if (nas == null || !nas.isConfigured()) {
            fileStatusLabel.setText("请先在「偏好设置」中启用并配置群晖 NAS 连接。");
            fileStatusLabel.setForeground(Theme.ACCENT_AMBER);
            return false;
        }
        if (nas.getProtocol() == NasConfig.NasProtocol.SMB_STAGING) {
            fileStatusLabel.setText("当前为仅 SMB 暂存模式，文件浏览需在设置中切换为 DSM Web API 或 WebDAV。");
            fileStatusLabel.setForeground(Theme.ACCENT_AMBER);
            return false;
        }
        return true;
    }

    private boolean ensureDsmProtocolReady() {
        NasConfig nas = config.getNas();
        if (nas == null || !nas.isConfigured()) {
            dsStatusLabel.setText("请先在「偏好设置」中启用并配置群晖 NAS。");
            dsStatusLabel.setForeground(Theme.ACCENT_AMBER);
            return false;
        }
        if (nas.getProtocol() != NasConfig.NasProtocol.DSM_API) {
            dsStatusLabel.setText("Download Station 远程挂机需要 DSM Web API 协议。");
            dsStatusLabel.setForeground(Theme.ACCENT_AMBER);
            return false;
        }
        return true;
    }

    private boolean handleInteractiveAuthOrTls(Throwable cause, Runnable retryAction) {
        if (cause instanceof NasTlsException) {
            NasTlsException tlsEx = (NasTlsException) cause;
            if (NasCertTrustDialog.showAndConfirm(this, tlsEx)) {
                config.getNas().setTrustedCertSha256(tlsEx.getSha256Fingerprint());
                config.save();
                retryAction.run();
                return true;
            }
            return false;
        }
        if (cause instanceof SynologyApiException && ((SynologyApiException) cause).isOtpRequired()) {
            String otp = NasOtpDialog.promptOtp(this, config.getNas().getUsername());
            if (otp != null && !otp.isEmpty()) {
                new SwingWorker<Void, Void>() {
                    @Override
                    protected Void doInBackground() throws Exception {
                        NasFileService.ConnectionTestResult res = taskManager.getNasFileService()
                                .testConnection(config.getNas(), null, otp);
                        if (res.isSavedTrustedDeviceToken()) {
                            config.save();
                        }
                        return null;
                    }

                    @Override
                    protected void done() {
                        try {
                            get();
                            retryAction.run();
                        } catch (Exception ex) {
                            Throwable c = ex.getCause() != null ? ex.getCause() : ex;
                            JOptionPane.showMessageDialog(SynologyNasPanel.this,
                                    "2FA 登录失败: " + friendlyError(c), "验证失败", JOptionPane.ERROR_MESSAGE);
                        }
                    }
                }.execute();
                return true;
            }
        }
        return false;
    }

    private static JTable createDarkTable(DefaultTableModel model) {
        JTable table = new JTable(model);
        table.setBackground(Theme.BG_CARD);
        table.setForeground(Theme.TEXT_PRIMARY);
        table.setSelectionBackground(Theme.PILL_BLUE_BG);
        table.setSelectionForeground(Theme.TEXT_PRIMARY);
        table.setGridColor(Theme.BORDER_SUBTLE);
        table.setRowHeight(32);
        table.setShowVerticalLines(false);
        table.setFillsViewportHeight(true);
        table.setSelectionMode(ListSelectionModel.MULTIPLE_INTERVAL_SELECTION);
        table.getTableHeader().setBackground(Theme.BG_SIDEBAR);
        table.getTableHeader().setForeground(Theme.TEXT_SECONDARY);
        table.getTableHeader().setFont(Theme.FONT_SMALL_BOLD);
        table.getTableHeader().setReorderingAllowed(false);

        DefaultTableCellRenderer cellRenderer = new DefaultTableCellRenderer() {
            @Override
            public Component getTableCellRendererComponent(JTable tbl, Object value, boolean isSelected,
                                                           boolean hasFocus, int row, int column) {
                JLabel lbl = (JLabel) super.getTableCellRendererComponent(tbl, value, isSelected, false, row, column);
                lbl.setBorder(BorderFactory.createEmptyBorder(0, 10, 0, 10));
                if (!isSelected) {
                    lbl.setBackground(row % 2 == 0 ? Theme.BG_CARD : Theme.BG_CARD_HOVER);
                    lbl.setForeground(column == 0 ? Theme.TEXT_PRIMARY : Theme.TEXT_SECONDARY);
                }
                return lbl;
            }
        };
        for (int i = 0; i < table.getColumnCount(); i++) {
            table.getColumnModel().getColumn(i).setCellRenderer(cellRenderer);
        }
        return table;
    }

    private static String friendlyError(Throwable cause) {
        if (cause == null) {
            return "未知错误";
        }
        if (cause instanceof SynologyApiException) {
            return ((SynologyApiException) cause).getUserMessage();
        }
        return cause.getMessage() != null ? cause.getMessage() : cause.getClass().getSimpleName();
    }

    private void log(String msg) {
        if (onLog != null) {
            onLog.accept(msg);
        }
    }
}
