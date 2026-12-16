package com.ytdl.gui;

import com.ytdl.DownloadService;
import com.ytdl.bilibili.BilibiliSessionStore;
import com.ytdl.bt.TorrentMetadata;
import com.ytdl.bt.TrackerListUpdater;
import com.ytdl.cli.CliOptions;
import com.ytdl.cli.CliParser;
import com.ytdl.download.ChecksumVerifier;
import com.ytdl.media.PlaylistInfo;
import com.ytdl.net.DirectFileMetadata;
import com.ytdl.net.HttpHelper;
import com.ytdl.net.InputClassifier;
import com.ytdl.rpc.LocalRpcServer;
import com.ytdl.tools.ExternalToolsManager;
import com.ytdl.update.PortableSelfUpdater;
import com.ytdl.update.UpdateChecker;
import com.ytdl.update.UpdateInfo;
import com.ytdl.util.FormatUtils;
import com.ytdl.util.PowerActionManager;
import com.ytdl.youtube.VideoInfo;
import javafx.animation.KeyFrame;
import javafx.animation.Timeline;
import javafx.application.Application;
import javafx.application.Platform;
import javafx.collections.FXCollections;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.TextArea;
import javafx.scene.control.TextField;
import javafx.scene.control.Tooltip;
import javafx.scene.input.Clipboard;
import javafx.scene.input.Dragboard;
import javafx.scene.input.TransferMode;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.ColumnConstraints;
import javafx.scene.layout.FlowPane;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import javafx.scene.paint.Color;
import javafx.stage.DirectoryChooser;
import javafx.stage.FileChooser;
import javafx.stage.Stage;
import javafx.util.Duration;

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
import java.util.concurrent.atomic.AtomicReference;

/**
 * YTDL Studio modern desktop workspace powered by JavaFX 21 + AtlantaFX (PrimerDark).
 * Supports automatic OS locale detection and instant Chinese / English language switching.
 */
public final class MainWindow {

    private static final AtomicReference<CliOptions> PENDING_OPTIONS = new AtomicReference<>();
    private static final AtomicReference<MainWindow> ACTIVE_WINDOW = new AtomicReference<>();
    private static final AtomicReference<UpdateInfo> DETECTED_UPDATE = new AtomicReference<>();
    private static final AtomicReference<TrayManager> TRAY_MANAGER = new AtomicReference<>();
    private static final AtomicReference<LocalRpcServer> LOCAL_RPC_SERVER = new AtomicReference<>();
    private static final Set<String> NOTIFIED_COMPLETED_IDS = ConcurrentHashMap.newKeySet();
    private static volatile boolean INITIAL_COMPLETED_SEEDED = false;
    private static volatile boolean HAD_ACTIVE_TASKS = false;
    private static volatile PowerActionManager.PostQueueAction POST_QUEUE_ACTION = PowerActionManager.PostQueueAction.NONE;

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

    private static final String[] QUALITY_VALUES = {
            "best", "2160p", "1440p", "1080p", "720p", "480p", "progressive", "audio"
    };

    private static String[] qualityLabels() {
        return new String[]{
                I18n.t("composer.quality.best"),
                I18n.t("composer.quality.4k"),
                I18n.t("composer.quality.2k"),
                I18n.t("composer.quality.1080p"),
                I18n.t("composer.quality.720p"),
                I18n.t("composer.quality.480p"),
                I18n.t("composer.quality.360p"),
                I18n.t("composer.quality.audio")
        };
    }

    private final Stage stage;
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
    private final Label sidebarSpeedValue;
    private final Label sidebarActiveHint;
    private final Theme.PillBadge engineBadge;
    private final Button snailModeBtn;
    private final Button clipboardWatchBtn;
    private final Button biliStatusBtn;
    private final Button updateAlertBtn;
    private final ComboBox<String> postQueueActionCombo;
    private final ClipboardWatcher clipboardWatcher;

    // Workspace pages
    private final VBox downloadsPage;
    private final SynologyNasPanel synologyNasPanel;
    private final TorrentSearchPanel torrentSearchPanel;
    private final VBox logsPage;
    private final SettingsPanel settingsPanel;
    private NavPage currentPage = NavPage.ALL_TASKS;

    // Downloads page widgets
    private final Label pageHeadingLabel;
    private final VBox composerCard;
    private final TextField urlField;
    private final Button parseBtn;
    private final Button quickDownloadBtn;
    private final ComboBox<String> qualityCombo;
    private final Button directModeBtn;
    private final Button customFmtBtn;
    private final Button autoUploadNasBtn;
    private final Button outputDirChipBtn;

    private final VBox previewCard;
    private final Label previewTitleLabel;
    private final Label previewMetaLabel;
    private final Button parseAsBtBtn;
    private final GridPane directOptionsGrid;
    private final TextField directFilenameField;
    private final TextField directChecksumField;
    private final TextField directRefererField;
    private final TextField directHeadersField;
    private final HBox biliNoticeBar;
    private final Label biliNoticeLabel;
    private final Button noticeLoginBtn;

    private final VBox taskListContainer;
    private final Map<String, TaskCardPanel> cardMap = new LinkedHashMap<>();
    private final Set<String> dirtyTaskIds = ConcurrentHashMap.newKeySet();
    private final TextArea logArea;

    private volatile boolean composerUploadToNas;
    private volatile VideoInfo currentParsedInfo;
    private volatile TorrentMetadata currentParsedTorrent;
    private volatile DirectFileMetadata currentParsedDirect;
    private volatile String currentParsedUrl;
    private volatile String customFormatSpec;
    private volatile String customBtFilesSpec;
    private volatile boolean forceDirectMode;
    private boolean lastRenderedSnailState;
    private final Timeline uiRefreshTimeline;

    /**
     * JavaFX Application bootstrap class invoked indirectly by {@link MainWindow#launch(CliOptions)}
     * so {@code com.ytdl.Main} remains a non-Application launcher compatible with shaded fat JARs.
     */
    public static final class FxApplication extends Application {
        @Override
        public void start(Stage primaryStage) {
            Theme.installApplicationTheme();
            if (TrayManager.isSupported()) {
                Platform.setImplicitExit(false);
            }
            CliOptions opts = PENDING_OPTIONS.getAndSet(null);
            GuiConfig cfg = GuiConfig.load(opts);
            I18n.apply(cfg.getLanguageMode());
            DownloadTaskManager mgr = new DownloadTaskManager(cfg, new TaskStore());

            // Single persistent listener delegated to whichever MainWindow instance is active
            mgr.addListener(new DownloadTaskManager.TaskListener() {
                @Override
                public void onTaskListChanged() {
                    MainWindow w = ACTIVE_WINDOW.get();
                    if (w != null) {
                        Platform.runLater(w::rebuildTaskList);
                    }
                }

                @Override
                public void onTaskUpdated(DownloadTask task) {
                    MainWindow w = ACTIVE_WINDOW.get();
                    if (w != null) {
                        w.dirtyTaskIds.add(task.getId());
                    }
                }

                @Override
                public void onLog(String message) {
                    MainWindow w = ACTIVE_WINDOW.get();
                    if (w != null) {
                        Platform.runLater(() -> w.appendLog(message));
                    }
                }
            });

            String initUrl = (opts != null && opts.getUrl() != null) ? opts.getUrl().trim() : "";
            MainWindow window = new MainWindow(primaryStage, cfg, mgr, NavPage.ALL_TASKS, "", initUrl);
            window.showFirstTime();
        }
    }

    public static void launch(final CliOptions cliOptions) {
        PENDING_OPTIONS.set(cliOptions);
        Application.launch(FxApplication.class);
    }

    private MainWindow(Stage stage,
                       GuiConfig config,
                       DownloadTaskManager taskManager,
                       NavPage initialPage,
                       String preservedLogs,
                       String preservedUrl) {
        this.stage = stage;
        this.config = config;
        this.taskManager = taskManager;
        ACTIVE_WINDOW.set(this);

        stage.setTitle(I18n.t("app.title", CliParser.APP_VERSION));
        stage.setMinWidth(980);
        stage.setMinHeight(680);
        if (stage.getIcons().isEmpty()) {
            Theme.applyStageIcon(stage);
        }

        BorderPane root = new BorderPane();
        root.getStyleClass().add("app-canvas");

        // ==================================================================
        // 1. Left Sidebar (Navigation Rail + Live Status Dock)
        // ==================================================================
        BorderPane sidebar = new BorderPane();
        sidebar.getStyleClass().add("app-sidebar");
        sidebar.setPrefWidth(236);
        sidebar.setMinWidth(236);
        sidebar.setMaxWidth(236);

        // Brand header
        HBox brandPanel = new HBox(11);
        brandPanel.setAlignment(Pos.CENTER_LEFT);
        brandPanel.setPadding(new Insets(20, 16, 18, 16));

        VBox brandText = new VBox(1);
        Label brandTitle = new Label(I18n.t("app.brand.title"));
        brandTitle.getStyleClass().add("brand-title");
        Label brandSub = new Label(I18n.t("app.brand.sub", CliParser.APP_VERSION));
        brandSub.getStyleClass().add("brand-subtitle");
        brandText.getChildren().addAll(brandTitle, brandSub);
        brandPanel.getChildren().addAll(Icons.appLogo(30), brandText);
        sidebar.setTop(brandPanel);

        // Nav list
        VBox navList = new VBox(4);
        navList.setPadding(new Insets(4, 12, 12, 12));

        navList.getChildren().add(sidebarSectionLabel(I18n.t("nav.section.queue")));

        navAllBtn = new Theme.SidebarNavItem(I18n.t("nav.all"), Icons.download(15, Theme.TEXT_SECONDARY));
        navActiveBtn = new Theme.SidebarNavItem(I18n.t("nav.active"), Icons.bolt(15, Theme.TEXT_SECONDARY));
        navCompletedBtn = new Theme.SidebarNavItem(I18n.t("nav.completed"), Icons.checkCircle(15, Theme.TEXT_SECONDARY));

        navAllBtn.setOnAction(() -> switchPage(NavPage.ALL_TASKS));
        navActiveBtn.setOnAction(() -> switchPage(NavPage.ACTIVE_TASKS));
        navCompletedBtn.setOnAction(() -> switchPage(NavPage.COMPLETED_TASKS));

        navList.getChildren().addAll(navAllBtn, navActiveBtn, navCompletedBtn);

        Region navGap = new Region();
        navGap.setPrefHeight(16);
        navList.getChildren().addAll(navGap, sidebarSectionLabel(I18n.t("nav.section.workspace")));

        navNasBtn = new Theme.SidebarNavItem(I18n.t("nav.nas"), Icons.nasServer(15, Theme.TEXT_SECONDARY));
        navSearchBtn = new Theme.SidebarNavItem(I18n.t("nav.search"), Icons.search(15, Theme.TEXT_SECONDARY));
        navLogsBtn = new Theme.SidebarNavItem(I18n.t("nav.logs"), Icons.terminal(15, Theme.TEXT_SECONDARY));
        navSettingsBtn = new Theme.SidebarNavItem(I18n.t("nav.settings"), Icons.sliders(15, Theme.TEXT_SECONDARY));

        navNasBtn.setOnAction(() -> switchPage(NavPage.SYNOLOGY_NAS));
        navSearchBtn.setOnAction(() -> switchPage(NavPage.TORRENT_SEARCH));
        navLogsBtn.setOnAction(() -> switchPage(NavPage.LOGS));
        navSettingsBtn.setOnAction(() -> switchPage(NavPage.SETTINGS));

        navList.getChildren().addAll(navNasBtn, navSearchBtn, navLogsBtn, navSettingsBtn);
        sidebar.setCenter(navList);

        // Bottom live status dock inside sidebar
        VBox statusDock = new VBox(8);
        statusDock.getStyleClass().add("sidebar-dock");

        VBox speedCard = new VBox(4);
        speedCard.getStyleClass().add("speed-card");

        Label speedTitle = new Label(I18n.t("dock.speed.title"));
        speedTitle.setStyle("-fx-font-size: 11px; -fx-font-weight: bold;");
        speedTitle.setTextFill(Theme.TEXT_MUTED);

        sidebarSpeedValue = new Label(I18n.t("dock.speed.idle"));
        sidebarSpeedValue.getStyleClass().add("speed-readout");

        sidebarActiveHint = new Label(I18n.t("dock.hint.ready"));
        sidebarActiveHint.setStyle("-fx-font-size: 11px;");
        sidebarActiveHint.setTextFill(Theme.TEXT_MUTED);
        sidebarActiveHint.setWrapText(true);

        speedCard.getChildren().addAll(speedTitle, sidebarSpeedValue, sidebarActiveHint);

        engineBadge = new Theme.PillBadge(I18n.t("dock.engine.pure"), "pill-blue");

        snailModeBtn = new Button();
        snailModeBtn.getStyleClass().add("sidebar-pill");
        snailModeBtn.setMaxWidth(Double.MAX_VALUE);
        snailModeBtn.setGraphicTextGap(8);
        snailModeBtn.setTooltip(new Tooltip(I18n.t("dock.snail.tooltip")));
        snailModeBtn.setOnAction(e -> {
            taskManager.setSnailModeEnabled(!taskManager.isSnailModeEnabled());
            refreshSnailModeButton();
            updateSidebarMetrics(taskManager.getTasks());
        });

        clipboardWatchBtn = new Button();
        clipboardWatchBtn.getStyleClass().add("sidebar-pill");
        clipboardWatchBtn.setMaxWidth(Double.MAX_VALUE);
        clipboardWatchBtn.setGraphicTextGap(8);
        clipboardWatchBtn.setTooltip(new Tooltip(I18n.t("dock.clipboard.tooltip")));
        clipboardWatchBtn.setOnAction(e -> {
            boolean next = !config.isClipboardMonitorEnabled();
            config.setClipboardMonitorEnabled(next);
            config.save();
            applyClipboardWatcherState();
        });

        biliStatusBtn = new Button();
        biliStatusBtn.getStyleClass().add("sidebar-pill");
        biliStatusBtn.setMaxWidth(Double.MAX_VALUE);
        biliStatusBtn.setGraphicTextGap(8);
        biliStatusBtn.setOnAction(e -> openBilibiliQrLoginAndRefresh());

        updateAlertBtn = new Button();
        updateAlertBtn.getStyleClass().add("sidebar-pill");
        updateAlertBtn.setMaxWidth(Double.MAX_VALUE);
        updateAlertBtn.setGraphic(Icons.dot(8, Theme.ACCENT_GREEN));
        updateAlertBtn.setGraphicTextGap(8);
        updateAlertBtn.setTooltip(new Tooltip(I18n.t("dock.update.tooltip")));
        updateAlertBtn.setOnAction(e -> {
            UpdateInfo latest = DETECTED_UPDATE.get();
            if (latest != null) {
                presentUpdateDialog(latest);
            }
        });
        refreshUpdateBadge();

        Button langQuickBtn = new Button(I18n.t("dock.lang.label"));
        langQuickBtn.getStyleClass().add("sidebar-pill");
        langQuickBtn.setMaxWidth(Double.MAX_VALUE);
        langQuickBtn.setGraphic(Icons.dot(8, Theme.ACCENT_BLUE));
        langQuickBtn.setGraphicTextGap(8);
        langQuickBtn.setTooltip(new Tooltip(I18n.t("dock.lang.tooltip")));
        langQuickBtn.setOnAction(e -> {
            GuiConfig.LanguageMode next = I18n.isChinese()
                    ? GuiConfig.LanguageMode.EN_US
                    : GuiConfig.LanguageMode.ZH_CN;
            config.setLanguageMode(next);
            config.save();
            reloadForLanguageChange();
        });

        statusDock.getChildren().addAll(speedCard, engineBadge, updateAlertBtn, snailModeBtn, clipboardWatchBtn, biliStatusBtn, langQuickBtn);
        sidebar.setBottom(statusDock);
        root.setLeft(sidebar);

        // ==================================================================
        // 2. Right Main Workspace
        // ==================================================================

        // --- Page A: Downloads Workspace ---
        downloadsPage = new VBox(14);
        downloadsPage.getStyleClass().add("app-canvas");
        downloadsPage.setPadding(new Insets(22, 28, 18, 28));

        HBox topBar = new HBox(12);
        topBar.setAlignment(Pos.CENTER_LEFT);

        pageHeadingLabel = new Label(I18n.t("page.all.heading"));
        pageHeadingLabel.getStyleClass().add("page-hero");

        Region topSpacer = new Region();
        HBox.setHgrow(topSpacer, Priority.ALWAYS);

        Button pauseAllBtn = Theme.ghostButton(I18n.t("action.pause_all"));
        pauseAllBtn.setOnAction(e -> taskManager.pauseAll());

        Button resumeAllBtn = Theme.ghostButton(I18n.t("action.resume_all"));
        resumeAllBtn.setOnAction(e -> taskManager.resumeAll());

        Button clearDoneBtn = Theme.ghostButton(I18n.t("action.clear_done"));
        clearDoneBtn.setOnAction(e -> taskManager.clearCompleted());

        Button openOutBtn = Theme.secondaryButton(I18n.t("action.open_dir"));
        openOutBtn.setGraphic(Icons.folder(13, Theme.TEXT_SECONDARY));
        openOutBtn.setGraphicTextGap(6);
        openOutBtn.setOnAction(e -> openDefaultOutputDirectory());

        postQueueActionCombo = new ComboBox<>(FXCollections.observableArrayList(
                I18n.t("power.combo.none"),
                I18n.t("power.combo.sleep"),
                I18n.t("power.combo.shutdown")
        ));
        postQueueActionCombo.getStyleClass().add("dark-combo");
        postQueueActionCombo.setPrefWidth(148);
        postQueueActionCombo.setTooltip(new Tooltip(I18n.t("power.combo.tooltip")));
        syncPostQueueCombo();
        postQueueActionCombo.setOnAction(e -> {
            int idx = postQueueActionCombo.getSelectionModel().getSelectedIndex();
            if (idx == 1) {
                POST_QUEUE_ACTION = PowerActionManager.PostQueueAction.SLEEP;
            } else if (idx == 2) {
                POST_QUEUE_ACTION = PowerActionManager.PostQueueAction.SHUTDOWN;
            } else {
                POST_QUEUE_ACTION = PowerActionManager.PostQueueAction.NONE;
            }
        });

        topBar.getChildren().addAll(pageHeadingLabel, topSpacer, postQueueActionCombo, pauseAllBtn, resumeAllBtn, clearDoneBtn, openOutBtn);

        // Floating Command Composer Card
        composerCard = new VBox(0);
        composerCard.getStyleClass().add("composer-card");

        HBox inputRow = new HBox(8);
        inputRow.setAlignment(Pos.CENTER_LEFT);
        inputRow.getStyleClass().add("composer-input-row");

        urlField = new TextField();
        urlField.setPromptText(I18n.t("composer.placeholder"));
        urlField.getStyleClass().add("composer-input");
        urlField.setOnAction(e -> parseCurrentUrl());
        urlField.focusedProperty().addListener((obs, oldF, focused) -> {
            composerCard.getStyleClass().remove("composer-card-focused");
            if (focused) {
                composerCard.getStyleClass().add("composer-card-focused");
            }
        });
        HBox.setHgrow(urlField, Priority.ALWAYS);

        Button pasteBtn = Theme.ghostButton(I18n.t("composer.paste"));
        pasteBtn.setGraphic(Icons.clipboard(13, Theme.TEXT_SECONDARY));
        pasteBtn.setGraphicTextGap(5);
        pasteBtn.setOnAction(e -> pasteFromClipboard());

        parseBtn = Theme.secondaryButton(I18n.t("composer.parse"));
        parseBtn.setOnAction(e -> parseCurrentUrl());

        quickDownloadBtn = Theme.primaryButton(I18n.t("composer.download_now"));
        quickDownloadBtn.setGraphic(Icons.download(13, Color.WHITE));
        quickDownloadBtn.setGraphicTextGap(6);
        quickDownloadBtn.setOnAction(e -> quickDownload());

        inputRow.getChildren().addAll(urlField, pasteBtn, parseBtn, quickDownloadBtn);

        // Row 2: Responsive Auto-Wrapping FlowPane for Options & Tools
        FlowPane optionsStrip = new FlowPane(8, 8);
        optionsStrip.setAlignment(Pos.CENTER_LEFT);
        optionsStrip.getStyleClass().add("composer-options-bar");

        qualityCombo = new ComboBox<>(FXCollections.observableArrayList(qualityLabels()));
        qualityCombo.getSelectionModel().select(0);
        qualityCombo.getStyleClass().add("dark-combo");
        qualityCombo.setPrefWidth(152);
        qualityCombo.setOnAction(e -> {
            customFormatSpec = null;
            updateCustomFormatButton();
        });

        directModeBtn = Theme.chipButton(I18n.t("composer.mode.auto"));
        directModeBtn.setTooltip(new Tooltip(I18n.t("composer.mode.tooltip")));
        directModeBtn.setOnAction(e -> {
            forceDirectMode = !forceDirectMode;
            updateDirectModeButton();
        });

        customFmtBtn = Theme.chipButton(I18n.t("composer.fmt.default"));
        customFmtBtn.setOnAction(e -> openFormatPicker());

        Button openTorrentBtn = Theme.chipButton(I18n.t("composer.open_torrent"));
        openTorrentBtn.setGraphic(Icons.torrent(13, Theme.PILL_VIOLET_FG));
        openTorrentBtn.setGraphicTextGap(6);
        openTorrentBtn.setOnAction(e -> chooseTorrentFileAndParse());

        outputDirChipBtn = Theme.chipButton("");
        outputDirChipBtn.setGraphic(Icons.folder(13, Theme.TEXT_MUTED));
        outputDirChipBtn.setGraphicTextGap(6);
        outputDirChipBtn.setOnAction(e -> chooseQuickOutputDir());
        refreshOutputDirChip();

        composerUploadToNas = config.getNas().isConfigured() && config.getNas().isAutoUploadAfterDownload();
        autoUploadNasBtn = Theme.chipButton(I18n.t("composer.nas_auto"));
        autoUploadNasBtn.setGraphic(Icons.nasServer(12, Theme.TEXT_MUTED));
        autoUploadNasBtn.setGraphicTextGap(5);
        autoUploadNasBtn.setTooltip(new Tooltip(I18n.t("composer.nas_auto_tooltip")));
        autoUploadNasBtn.setOnAction(e -> {
            if (!composerUploadToNas && !config.getNas().isConfigured()) {
                boolean go = Theme.showConfirm(stage, I18n.t("dialog.nas_unconfigured.title"),
                        I18n.t("dialog.nas_unconfigured.msg"));
                if (go) {
                    switchPage(NavPage.SETTINGS);
                }
                return;
            }
            composerUploadToNas = !composerUploadToNas;
            refreshAutoUploadNasButton();
        });
        refreshAutoUploadNasButton();

        Button pushToNasBtn = Theme.chipButton(I18n.t("composer.push_nas"));
        pushToNasBtn.setGraphic(Icons.upload(12, Theme.PILL_BLUE_FG));
        pushToNasBtn.setGraphicTextGap(5);
        pushToNasBtn.setTooltip(new Tooltip(I18n.t("composer.push_nas_tooltip")));
        pushToNasBtn.setOnAction(e -> openNasDownloadStationWithComposerUrl());

        optionsStrip.getChildren().addAll(
                qualityCombo, directModeBtn, customFmtBtn, openTorrentBtn,
                outputDirChipBtn, autoUploadNasBtn, pushToNasBtn);

        composerCard.getChildren().addAll(inputRow, optionsStrip);

        // Video / BT / Direct Preview Card
        previewCard = new VBox(10);
        previewCard.getStyleClass().add("preview-card");
        setNodeVisible(previewCard, false);

        HBox previewMain = new HBox(12);
        previewMain.setAlignment(Pos.CENTER_LEFT);

        VBox previewText = new VBox(4);
        HBox.setHgrow(previewText, Priority.ALWAYS);

        previewTitleLabel = new Label();
        previewTitleLabel.getStyleClass().add("section-heading");
        previewTitleLabel.setWrapText(true);

        previewMetaLabel = new Label();
        previewMetaLabel.getStyleClass().add("muted-label");
        previewMetaLabel.setWrapText(true);
        previewText.getChildren().addAll(previewTitleLabel, previewMetaLabel);

        HBox previewBtns = new HBox(8);
        previewBtns.setAlignment(Pos.CENTER_RIGHT);

        parseAsBtBtn = Theme.secondaryButton(I18n.t("preview.parse_as_bt"));
        parseAsBtBtn.getStyleClass().add("btn-sm");
        setNodeVisible(parseAsBtBtn, false);
        parseAsBtBtn.setOnAction(e -> {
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

        Button enqueueBtn = Theme.primaryButton(I18n.t("preview.enqueue"));
        enqueueBtn.getStyleClass().add("btn-sm");
        enqueueBtn.setOnAction(e -> enqueueParsedVideo());

        Button closePreviewBtn = Theme.ghostButton(I18n.t("preview.collapse"));
        closePreviewBtn.getStyleClass().add("btn-sm");
        closePreviewBtn.setOnAction(e -> setNodeVisible(previewCard, false));

        previewBtns.getChildren().addAll(parseAsBtBtn, enqueueBtn, closePreviewBtn);
        previewMain.getChildren().addAll(previewText, previewBtns);

        // Inline Direct File options grid
        directOptionsGrid = new GridPane();
        directOptionsGrid.setHgap(10);
        directOptionsGrid.setVgap(8);
        ColumnConstraints c0 = new ColumnConstraints();
        c0.setPercentWidth(50);
        ColumnConstraints c1 = new ColumnConstraints();
        c1.setPercentWidth(50);
        directOptionsGrid.getColumnConstraints().addAll(c0, c1);
        setNodeVisible(directOptionsGrid, false);

        directFilenameField = Theme.createDarkTextField(I18n.t("preview.direct.filename"));
        directChecksumField = Theme.createDarkTextField(I18n.t("preview.direct.checksum"));
        directRefererField = Theme.createDarkTextField(I18n.t("preview.direct.referer"));
        directHeadersField = Theme.createDarkTextField(I18n.t("preview.direct.headers"));

        directOptionsGrid.add(directFilenameField, 0, 0);
        directOptionsGrid.add(directChecksumField, 1, 0);
        directOptionsGrid.add(directRefererField, 0, 1);
        directOptionsGrid.add(directHeadersField, 1, 1);

        biliNoticeBar = new HBox(10);
        biliNoticeBar.setAlignment(Pos.CENTER_LEFT);
        biliNoticeBar.getStyleClass().add("notice-bar-amber");
        setNodeVisible(biliNoticeBar, false);

        biliNoticeLabel = new Label();
        biliNoticeLabel.setStyle("-fx-font-size: 12px;");
        biliNoticeLabel.setTextFill(Theme.PILL_AMBER_FG);
        biliNoticeLabel.setWrapText(true);
        HBox.setHgrow(biliNoticeLabel, Priority.ALWAYS);

        noticeLoginBtn = Theme.secondaryButton(I18n.t("preview.unlock_hd"));
        noticeLoginBtn.getStyleClass().add("btn-sm");
        noticeLoginBtn.setOnAction(e -> openBilibiliQrLoginAndRefresh());

        biliNoticeBar.getChildren().addAll(biliNoticeLabel, noticeLoginBtn);
        previewCard.getChildren().addAll(previewMain, directOptionsGrid, biliNoticeBar);

        // Task feed list
        taskListContainer = new VBox(10);
        taskListContainer.setPadding(new Insets(2, 6, 12, 0));

        ScrollPane taskScroll = new ScrollPane(taskListContainer);
        taskScroll.getStyleClass().add("clean-scroll");
        taskScroll.setFitToWidth(true);
        taskScroll.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
        VBox.setVgrow(taskScroll, Priority.ALWAYS);

        downloadsPage.getChildren().addAll(topBar, composerCard, previewCard, taskScroll);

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

        // --- Page B: Full-Height Activity Log Terminal ---
        logsPage = new VBox(14);
        logsPage.getStyleClass().add("app-canvas");
        logsPage.setPadding(new Insets(22, 28, 20, 28));

        HBox logsHeader = new HBox(12);
        logsHeader.setAlignment(Pos.CENTER_LEFT);
        Label logsTitle = new Label(I18n.t("logs.heading"));
        logsTitle.getStyleClass().add("page-hero");
        Region logsSpacer = new Region();
        HBox.setHgrow(logsSpacer, Priority.ALWAYS);

        logArea = new TextArea();
        logArea.setEditable(false);
        logArea.setWrapText(false);
        logArea.getStyleClass().add("terminal-area");
        if (preservedLogs != null && !preservedLogs.isEmpty()) {
            logArea.setText(preservedLogs);
            logArea.positionCaret(logArea.getLength());
        }
        VBox.setVgrow(logArea, Priority.ALWAYS);

        Button clearLogBtn = Theme.secondaryButton(I18n.t("logs.clear"));
        clearLogBtn.setOnAction(e -> logArea.clear());

        logsHeader.getChildren().addAll(logsTitle, logsSpacer, clearLogBtn);

        VBox terminalCard = new VBox(logArea);
        terminalCard.getStyleClass().add("terminal-card");
        VBox.setVgrow(terminalCard, Priority.ALWAYS);

        logsPage.getChildren().addAll(logsHeader, terminalCard);

        // --- Page C: Inline Settings Page ---
        settingsPanel = new SettingsPanel(
                config,
                taskManager,
                () -> {
                    refreshOutputDirChip();
                    refreshSidebarStatus();
                    applyClipboardWatcherState();
                    syncLocalRpcServer();
                    synologyNasPanel.refreshHeaderFromConfig();
                    refreshAutoUploadNasButton();
                    appendLog(I18n.t("log.settings_updated", config.getThreads(), config.getMaxConcurrentTasks()));
                },
                this::reloadForLanguageChange,
                info -> {
                    DETECTED_UPDATE.set(info);
                    refreshUpdateBadge();
                    appendLog(I18n.t("log.update.available", info.getLatestVersion(), info.getCurrentVersion()));
                    presentUpdateDialog(info);
                }
        );

        StackPane workspaceHost = new StackPane(
                downloadsPage, synologyNasPanel, torrentSearchPanel, logsPage, settingsPanel);
        root.setCenter(workspaceHost);

        installDragAndDrop(root);

        Scene existingScene = stage.getScene();
        if (existingScene != null) {
            existingScene.setRoot(root);
            Theme.applyStylesheet(existingScene);
        } else {
            Scene scene = new Scene(root, 1180, 780);
            Theme.applyStylesheet(scene);
            stage.setScene(scene);
        }

        if (!INITIAL_COMPLETED_SEEDED) {
            INITIAL_COMPLETED_SEEDED = true;
            for (DownloadTask t : taskManager.getTasks()) {
                if (t.getStatus() == DownloadTask.Status.COMPLETED && t.getId() != null) {
                    NOTIFIED_COMPLETED_IDS.add(t.getId());
                }
            }
        }

        ensureTrayInitialized();
        syncLocalRpcServer();

        clipboardWatcher = new ClipboardWatcher(
                detected -> ClipboardToastDialog.show(
                        detected,
                        url -> {
                            restoreMainWindow();
                            switchPage(NavPage.ALL_TASKS);
                            urlField.setText(url);
                            appendLog(I18n.t("log.clipboard.download", url));
                            quickDownload();
                        },
                        url -> {
                            restoreMainWindow();
                            switchPage(NavPage.SYNOLOGY_NAS);
                            synologyNasPanel.prefillDownloadStationUrl(url);
                            appendLog(I18n.t("log.clipboard.nas", url));
                        }
                ),
                candidateUrl -> {
                    if (candidateUrl == null || candidateUrl.isEmpty()) {
                        return true;
                    }
                    String curField = urlField.getText() != null ? urlField.getText().trim() : "";
                    if (candidateUrl.equals(curField)) {
                        return true;
                    }
                    for (DownloadTask t : taskManager.getTasks()) {
                        if (candidateUrl.equals(t.getUrl()) && t.isActive()) {
                            return true;
                        }
                    }
                    return false;
                }
        );
        applyClipboardWatcherState();

        uiRefreshTimeline = new Timeline(new KeyFrame(Duration.millis(100), e -> flushDirtyTaskCards()));
        uiRefreshTimeline.setCycleCount(Timeline.INDEFINITE);
        uiRefreshTimeline.play();

        stage.setOnCloseRequest(e -> {
            e.consume();
            TrayManager tray = TRAY_MANAGER.get();
            if (config.isMinimizeToTrayOnClose() && tray != null && tray.isInstalled()) {
                stage.hide();
                tray.showMinimizedToTrayNoticeOnce();
                return;
            }
            performGracefulShutdown(null);
        });

        refreshSidebarStatus();
        switchPage(initialPage != null ? initialPage : NavPage.ALL_TASKS);

        if (preservedUrl != null && !preservedUrl.isEmpty()) {
            urlField.setText(preservedUrl);
        }
    }

    private void showFirstTime() {
        stage.centerOnScreen();
        stage.show();
        if (config.isAutoCheckUpdates()) {
            checkForUpdatesOnStartupAsync();
        }
        if (config.getBt().isAutoUpdateTrackers()
                && TrackerListUpdater.isRefreshDue(
                config.getBt().getLastTrackersUpdatedEpochMs(), System.currentTimeMillis())) {
            refreshBtTrackersOnStartupAsync();
        }
    }

    private void refreshBtTrackersOnStartupAsync() {
        Thread t = new Thread(() -> {
            try {
                TrackerListUpdater updater = new TrackerListUpdater(config.resolveProxyConfig());
                TrackerListUpdater.UpdateResult res = updater.updateDefaultCache(config.getBt().getTrackerListUrls());
                config.getBt().setLastTrackersUpdatedEpochMs(res.getUpdatedAtEpochMs());
                config.save();
                Platform.runLater(() -> {
                    MainWindow active = ACTIVE_WINDOW.get();
                    if (active != null) {
                        active.appendLog(I18n.t("log.bt_trackers.updated", res.getTrackers().size()));
                    }
                });
            } catch (Exception ex) {
                String msg = ex.getMessage() != null ? ex.getMessage() : ex.getClass().getSimpleName();
                Platform.runLater(() -> {
                    MainWindow active = ACTIVE_WINDOW.get();
                    if (active != null) {
                        active.appendLog(I18n.t("log.bt_trackers.fail", msg));
                    }
                });
            }
        }, "ytdl-bt-trackers-startup-update");
        t.setDaemon(true);
        t.start();
    }

    private void checkForUpdatesOnStartupAsync() {
        Thread t = new Thread(() -> {
            try {
                UpdateChecker checker = new UpdateChecker(config.resolveProxyConfig());
                UpdateInfo info = checker.checkLatest(CliParser.APP_VERSION);
                Platform.runLater(() -> {
                    MainWindow active = ACTIVE_WINDOW.get();
                    if (active == null || !active.stage.isShowing()) {
                        return;
                    }
                    if (info.isUpdateAvailable()) {
                        DETECTED_UPDATE.set(info);
                        active.refreshUpdateBadge();
                        active.appendLog(I18n.t("log.update.available", info.getLatestVersion(), info.getCurrentVersion()));
                        String skipped = config.getSkippedUpdateVersion();
                        if (!info.getLatestVersion().equalsIgnoreCase(skipped)) {
                            active.presentUpdateDialog(info);
                        }
                    } else if (info.isNoReleasePublished()) {
                        active.appendLog(I18n.t("log.update.no_release"));
                    } else {
                        active.appendLog(I18n.t("log.update.up_to_date", info.getCurrentVersion()));
                    }
                });
            } catch (Exception ex) {
                String msg = ex.getMessage() != null ? ex.getMessage() : ex.getClass().getSimpleName();
                Platform.runLater(() -> {
                    MainWindow active = ACTIVE_WINDOW.get();
                    if (active != null) {
                        active.appendLog(I18n.t("log.update.fail", msg));
                    }
                });
            }
        }, "ytdl-startup-update-check");
        t.setDaemon(true);
        t.start();
    }

    private void refreshUpdateBadge() {
        UpdateInfo info = DETECTED_UPDATE.get();
        boolean show = info != null && info.isUpdateAvailable();
        setNodeVisible(updateAlertBtn, show);
        if (show) {
            updateAlertBtn.setText(I18n.t("dock.update.available", info.getLatestVersion()));
        }
    }

    private void presentUpdateDialog(UpdateInfo info) {
        if (info == null) {
            return;
        }
        UpdateDialog.DialogResult dialogResult = UpdateDialog.showDialog(stage, info, config.resolveProxyConfig());
        UpdateDialog.Action action = dialogResult.getAction();
        if (action == UpdateDialog.Action.APPLY_PORTABLE_RESTART && dialogResult.getPreparedUpdate() != null) {
            appendLog(I18n.t("log.update.applying", info.getLatestVersion()));
            performGracefulShutdown(dialogResult.getPreparedUpdate());
        } else if (action == UpdateDialog.Action.DOWNLOAD_PORTABLE && info.hasDirectAssetDownload()) {
            taskManager.enqueueDirect(
                    info.getAssetDownloadUrl(),
                    null,
                    info.getAssetName(),
                    null,
                    info.getAssetSha256().isEmpty() ? null : info.getAssetSha256(),
                    config.getOutputDir());
            switchPage(NavPage.ALL_TASKS);
            appendLog(I18n.t("log.update.downloading", info.getAssetName()));
        } else if (action == UpdateDialog.Action.OPEN_RELEASE_PAGE) {
            Theme.openUrlInBrowser(info.getReleasePageUrl());
        } else if (action == UpdateDialog.Action.SKIP_VERSION) {
            config.setSkippedUpdateVersion(info.getLatestVersion());
            config.save();
            appendLog(I18n.t("log.update.skipped", info.getLatestVersion()));
        }
    }

    private void syncLocalRpcServer() {
        LocalRpcServer current = LOCAL_RPC_SERVER.get();
        if (!config.isRpcEnabled()) {
            if (current != null && LOCAL_RPC_SERVER.compareAndSet(current, null)) {
                current.stop();
                appendLog(I18n.t("log.rpc.stopped"));
            }
            return;
        }
        try {
            String plainToken = resolveOrCreateRpcToken();
            if (current != null && current.isRunning()
                    && current.getBoundPort() == config.getRpcPort()
                    && current.matchesToken(plainToken)) {
                return;
            }
            if (current != null) {
                current.stop();
                LOCAL_RPC_SERVER.compareAndSet(current, null);
            }
            LocalRpcServer next = new LocalRpcServer(config, taskManager, config.getRpcPort(), plainToken);
            next.start();
            LOCAL_RPC_SERVER.set(next);
            appendLog(I18n.t("log.rpc.started", next.getBoundPort()));
        } catch (Exception | LinkageError ex) {
            String msg = ex.getMessage() != null ? ex.getMessage() : ex.getClass().getSimpleName();
            appendLog(I18n.t("log.rpc.fail", msg));
        }
    }

    private String resolveOrCreateRpcToken() throws Exception {
        com.ytdl.nas.security.NasSecretStore store = taskManager.getNasFileService().getSecretStore();
        String enc = config.getEncryptedRpcToken();
        if (enc != null && !enc.isEmpty() && com.ytdl.nas.security.NasSecretStore.isEncryptedEnvelope(enc)) {
            try {
                String dec = store.decrypt(enc);
                if (dec != null && !dec.trim().isEmpty()) {
                    return dec.trim();
                }
            } catch (Exception ignored) {
            }
        }
        String fresh = LocalRpcServer.generateToken();
        config.setEncryptedRpcToken(store.encrypt(fresh));
        config.save();
        return fresh;
    }

    private void ensureTrayInitialized() {
        TrayManager existing = TRAY_MANAGER.get();
        if (existing != null) {
            existing.refreshLocale();
            return;
        }
        TrayManager manager = new TrayManager(new TrayManager.Callbacks() {
            @Override
            public void onShowWindow() {
                MainWindow w = ACTIVE_WINDOW.get();
                if (w != null) {
                    w.restoreMainWindow();
                }
            }

            @Override
            public void onPauseAll() {
                MainWindow w = ACTIVE_WINDOW.get();
                if (w != null) {
                    w.taskManager.pauseAll();
                }
            }

            @Override
            public void onResumeAll() {
                MainWindow w = ACTIVE_WINDOW.get();
                if (w != null) {
                    w.taskManager.resumeAll();
                }
            }

            @Override
            public void onToggleSnailMode() {
                MainWindow w = ACTIVE_WINDOW.get();
                if (w != null) {
                    w.taskManager.setSnailModeEnabled(!w.taskManager.isSnailModeEnabled());
                    w.refreshSnailModeButton();
                    w.updateSidebarMetrics(w.taskManager.getTasks());
                }
            }

            @Override
            public void onExitApp() {
                MainWindow w = ACTIVE_WINDOW.get();
                if (w != null) {
                    w.performGracefulShutdown(null);
                }
            }
        });
        if (TRAY_MANAGER.compareAndSet(null, manager)) {
            manager.install();
        }
    }

    private void restoreMainWindow() {
        if (!stage.isShowing()) {
            stage.show();
        }
        if (stage.isIconified()) {
            stage.setIconified(false);
        }
        stage.toFront();
        stage.requestFocus();
    }

    private void applyClipboardWatcherState() {
        boolean on = config.isClipboardMonitorEnabled();
        if (clipboardWatcher != null) {
            clipboardWatcher.setEnabled(on);
        }
        if (clipboardWatchBtn != null) {
            clipboardWatchBtn.getStyleClass().remove("chip-btn-cyan");
            if (on) {
                clipboardWatchBtn.setGraphic(Icons.dot(8, Theme.ACCENT_CYAN));
                clipboardWatchBtn.setText(I18n.t("dock.clipboard.on"));
                clipboardWatchBtn.setTextFill(Theme.ACCENT_CYAN);
                clipboardWatchBtn.getStyleClass().add("chip-btn-cyan");
            } else {
                clipboardWatchBtn.setGraphic(Icons.dot(8, Theme.TEXT_MUTED));
                clipboardWatchBtn.setText(I18n.t("dock.clipboard.off"));
                clipboardWatchBtn.setTextFill(Theme.TEXT_SECONDARY);
            }
        }
    }

    private void syncPostQueueCombo() {
        if (postQueueActionCombo == null) {
            return;
        }
        if (POST_QUEUE_ACTION == PowerActionManager.PostQueueAction.SLEEP) {
            postQueueActionCombo.getSelectionModel().select(1);
        } else if (POST_QUEUE_ACTION == PowerActionManager.PostQueueAction.SHUTDOWN) {
            postQueueActionCombo.getSelectionModel().select(2);
        } else {
            postQueueActionCombo.getSelectionModel().select(0);
        }
    }

    private void performGracefulShutdown(final PortableSelfUpdater.PreparedUpdate pendingSelfUpdate) {
        uiRefreshTimeline.stop();
        if (clipboardWatcher != null) {
            clipboardWatcher.stop();
        }
        TrayManager tray = TRAY_MANAGER.getAndSet(null);
        if (tray != null) {
            tray.dispose();
        }
        LocalRpcServer rpc = LOCAL_RPC_SERVER.getAndSet(null);
        if (rpc != null) {
            rpc.stop();
        }
        stage.hide();

        Thread shutdownThread = new Thread(() -> {
            try {
                taskManager.shutdown();
            } catch (Exception ignored) {
            }
            if (pendingSelfUpdate != null) {
                try {
                    new PortableSelfUpdater(config.resolveProxyConfig()).launchUpdaterScript(pendingSelfUpdate);
                } catch (Exception ignored) {
                }
            }
            Platform.exit();
            System.exit(0);
        }, "ytdl-gui-shutdown");
        shutdownThread.setDaemon(true);
        shutdownThread.start();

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

    /**
     * Rebuilds the UI in-place on the same Stage when the user switches language,
     * preserving active downloads, window geometry, logs, and current page.
     */
    private void reloadForLanguageChange() {
        uiRefreshTimeline.stop();
        if (clipboardWatcher != null) {
            clipboardWatcher.stop();
        }
        synologyNasPanel.onWorkspaceVisibilityChanged(false);
        I18n.apply(config.getLanguageMode());
        new MainWindow(stage, config, taskManager, currentPage, logArea.getText(), urlField.getText());
    }

    private static Label sidebarSectionLabel(String text) {
        Label lbl = new Label(text);
        lbl.getStyleClass().add("sidebar-section-label");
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

        boolean showDownloads = page == NavPage.ALL_TASKS
                || page == NavPage.ACTIVE_TASKS
                || page == NavPage.COMPLETED_TASKS;

        setNodeVisible(downloadsPage, showDownloads);
        setNodeVisible(synologyNasPanel, page == NavPage.SYNOLOGY_NAS);
        setNodeVisible(torrentSearchPanel, page == NavPage.TORRENT_SEARCH);
        setNodeVisible(logsPage, page == NavPage.LOGS);
        setNodeVisible(settingsPanel, page == NavPage.SETTINGS);

        synologyNasPanel.onWorkspaceVisibilityChanged(page == NavPage.SYNOLOGY_NAS);

        if (page == NavPage.SETTINGS) {
            settingsPanel.syncFromConfig();
        } else if (showDownloads) {
            if (page == NavPage.ALL_TASKS) {
                pageHeadingLabel.setText(I18n.t("page.all.heading"));
            } else if (page == NavPage.ACTIVE_TASKS) {
                pageHeadingLabel.setText(I18n.t("page.active.heading"));
            } else {
                pageHeadingLabel.setText(I18n.t("page.completed.heading"));
            }
            rebuildTaskList();
        }
    }

    private void refreshSidebarStatus() {
        try {
            DownloadService svc = taskManager.createService();
            if (svc.isFfmpegAvailable()) {
                engineBadge.update(I18n.t("dock.engine.ffmpeg"), "pill-green");
                engineBadge.setTooltip(new Tooltip(I18n.t("dock.engine.ffmpeg_tip")));
            } else {
                engineBadge.update(I18n.t("dock.engine.pure"), "pill-blue");
                engineBadge.setTooltip(new Tooltip(I18n.t("dock.engine.pure_tip")));
            }
        } catch (Exception ignored) {
        }

        boolean biliLoggedIn = BilibiliSessionStore.loadSavedCookieHeader() != null;
        if (biliLoggedIn) {
            biliStatusBtn.setGraphic(Icons.dot(8, Theme.ACCENT_GREEN));
            biliStatusBtn.setText(I18n.t("dock.bili.logged_in"));
            biliStatusBtn.setTextFill(Theme.PILL_GREEN_FG);
        } else {
            biliStatusBtn.setGraphic(Icons.dot(8, Theme.TEXT_MUTED));
            biliStatusBtn.setText(I18n.t("dock.bili.login"));
            biliStatusBtn.setTextFill(Theme.TEXT_SECONDARY);
        }
        refreshSnailModeButton();
    }

    private void refreshSnailModeButton() {
        lastRenderedSnailState = taskManager.isSnailModeEnabled();
        snailModeBtn.getStyleClass().remove("chip-btn-amber");
        if (taskManager.isSnailModeEnabled()) {
            long effective = taskManager.getEffectiveDirectRateLimitBytesPerSec();
            snailModeBtn.setGraphic(Icons.dot(8, Theme.ACCENT_AMBER));
            snailModeBtn.setText(I18n.t("dock.snail.on", FormatUtils.formatSpeed(effective)));
            snailModeBtn.setTextFill(Theme.PILL_AMBER_FG);
            snailModeBtn.getStyleClass().add("chip-btn-amber");
        } else {
            long configured = config.getDirectMaxDownBytesPerSec();
            snailModeBtn.setGraphic(Icons.dot(8, Theme.TEXT_MUTED));
            snailModeBtn.setText(configured > 0L
                    ? I18n.t("dock.snail.off_limit", FormatUtils.formatSpeed(configured))
                    : I18n.t("dock.snail.off_unlim"));
            snailModeBtn.setTextFill(Theme.TEXT_SECONDARY);
        }
    }

    private void refreshOutputDirChip() {
        File dir = new File(config.getOutputDir());
        String name = dir.getName().isEmpty() ? dir.getAbsolutePath() : dir.getName();
        if (name.length() > 18) {
            name = name.substring(0, 15) + "...";
        }
        outputDirChipBtn.setText(I18n.t("composer.dir_chip", name));
        outputDirChipBtn.setTooltip(new Tooltip(I18n.t("composer.dir_tooltip", dir.getAbsolutePath())));
    }

    private void pasteFromClipboard() {
        try {
            Clipboard cb = Clipboard.getSystemClipboard();
            if (cb.hasString()) {
                String raw = cb.getString();
                if (raw != null && !raw.trim().isEmpty()) {
                    if (InputClassifier.isMultiLineBatch(raw)) {
                        handleBatchText(raw, I18n.t("dialog.batch.clipboard"));
                    } else {
                        urlField.setText(raw.trim());
                        urlField.requestFocus();
                    }
                }
            }
        } catch (Exception ignored) {
        }
    }

    private void updateDirectModeButton() {
        if (forceDirectMode) {
            directModeBtn.setText(I18n.t("composer.mode.direct"));
            Theme.setChipVariant(directModeBtn, "chip-btn-cyan");
        } else {
            directModeBtn.setText(I18n.t("composer.mode.auto"));
            Theme.setChipVariant(directModeBtn, null);
        }
    }

    private void parseCurrentUrl() {
        final String rawUrl = urlField.getText().trim();
        if (rawUrl.isEmpty()) {
            Theme.showInfo(stage, I18n.t("common.tip"), I18n.t("dialog.input_empty.parse"));
            return;
        }

        final InputClassifier.Result classified = InputClassifier.classify(rawUrl, forceDirectMode);
        if (classified.getType() == InputClassifier.InputType.UNKNOWN) {
            Theme.showWarning(stage, I18n.t("dialog.input_invalid.title"),
                    I18n.t("dialog.input_invalid.msg", classified.getReason()));
            return;
        }
        if (classified.getType() == InputClassifier.InputType.BATCH_LIST) {
            importBatchFile(new File(classified.getNormalizedInput()));
            return;
        }

        final InputClassifier.InputType inputType = classified.getType();
        final String normalizedUrl = classified.getNormalizedInput();

        parseBtn.setDisable(true);
        quickDownloadBtn.setDisable(true);
        if (inputType == InputClassifier.InputType.BITTORRENT) {
            parseBtn.setText(I18n.t("composer.parsing_bt"));
            appendLog(I18n.t("log.parse_bt", normalizedUrl));
        } else if (inputType == InputClassifier.InputType.DIRECT_HTTP) {
            parseBtn.setText(I18n.t("composer.probing"));
            appendLog(I18n.t("log.parse_direct", normalizedUrl));
        } else {
            parseBtn.setText(I18n.t("composer.parsing"));
            appendLog(I18n.t("log.parse_video", normalizedUrl));
        }

        Thread t = new Thread(() -> {
            try {
                if (inputType == InputClassifier.InputType.BITTORRENT) {
                    TorrentMetadata meta = taskManager.fetchBtMetadata(normalizedUrl);
                    Platform.runLater(() -> {
                        currentParsedInfo = null;
                        currentParsedDirect = null;
                        currentParsedTorrent = meta;
                        currentParsedUrl = normalizedUrl;
                        customFormatSpec = null;
                        customBtFilesSpec = null;
                        updateCustomFormatButton();
                        showTorrentPreview(meta);
                        parseBtn.setDisable(false);
                        parseBtn.setText(I18n.t("composer.parse"));
                        quickDownloadBtn.setDisable(false);
                        appendLog(I18n.t("log.parse_bt_ok", meta.getName(), meta.getNonPadFileCount(),
                                FormatUtils.formatBytes(meta.getTotalSize())));
                    });
                } else if (inputType == InputClassifier.InputType.HLS_STREAM) {
                    Platform.runLater(() -> {
                        parseBtn.setDisable(false);
                        parseBtn.setText(I18n.t("composer.parse"));
                        quickDownloadBtn.setDisable(false);
                        DownloadTask hlsTask = taskManager.enqueueHls(normalizedUrl, null, null, config.getOutputDir());
                        applyComposerNasUploadFlag(hlsTask, null);
                        clearComposerPreviewState();
                        appendLog(I18n.t("log.hls.enqueued", normalizedUrl));
                    });
                } else if (inputType == InputClassifier.InputType.DIRECT_HTTP) {
                    if (config.isAutoYtDlpFallback()
                            && InputClassifier.isExternalMediaSiteUrl(normalizedUrl)
                            && ExternalToolsManager.resolveYtDlpExecutable() != null) {
                        Platform.runLater(() -> {
                            parseBtn.setDisable(false);
                            parseBtn.setText(I18n.t("composer.parse"));
                            quickDownloadBtn.setDisable(false);
                            DownloadTask extTask = taskManager.enqueueExternalMedia(
                                    normalizedUrl, getSelectedQualityValue(), config.getOutputDir());
                            applyComposerNasUploadFlag(extTask, null);
                            clearComposerPreviewState();
                            appendLog(I18n.t("log.ytdlp.enqueued", normalizedUrl));
                        });
                        return;
                    }
                    DirectFileMetadata meta = taskManager.probeDirect(normalizedUrl, null);
                    Platform.runLater(() -> {
                        currentParsedInfo = null;
                        currentParsedTorrent = null;
                        currentParsedDirect = meta;
                        currentParsedUrl = normalizedUrl;
                        customFormatSpec = null;
                        customBtFilesSpec = null;
                        updateCustomFormatButton();
                        showDirectPreview(meta);
                        parseBtn.setDisable(false);
                        parseBtn.setText(I18n.t("composer.parse"));
                        quickDownloadBtn.setDisable(false);
                        appendLog(I18n.t("log.parse_direct_ok",
                                meta.getSuggestedFilename(),
                                meta.isKnownLength() ? FormatUtils.formatBytes(meta.getContentLength())
                                        : I18n.t("preview.direct.size_unknown"),
                                meta.isSupportsRange() ? I18n.t("preview.direct.range_yes")
                                        : I18n.t("preview.direct.range_no")));
                    });
                } else {
                    // Check for multi-part Bilibili collection/bangumi or YouTube playlist first
                    PlaylistInfo playlist = taskManager.fetchPlaylistIfMulti(normalizedUrl, inputType);
                    if (playlist != null && playlist.isMultiItem()) {
                        Platform.runLater(() -> {
                            parseBtn.setDisable(false);
                            parseBtn.setText(I18n.t("composer.parse"));
                            quickDownloadBtn.setDisable(false);
                            List<PlaylistInfo.Entry> picked = PlaylistPickerDialog.chooseEntries(stage, playlist);
                            if (!picked.isEmpty()) {
                                String q = getSelectedQualityValue();
                                for (PlaylistInfo.Entry entry : picked) {
                                    DownloadTask pt = taskManager.enqueue(
                                            entry.getUrl(), null, q, null, config.getOutputDir());
                                    applyComposerNasUploadFlag(pt, null);
                                }
                                clearComposerPreviewState();
                                appendLog(I18n.t("log.playlist.enqueued", playlist.getTitle(), picked.size()));
                            }
                        });
                        return;
                    }
                    DownloadService svc = taskManager.createService();
                    VideoInfo info = svc.fetchInfoWithoutPrompt(normalizedUrl);
                    Platform.runLater(() -> {
                        currentParsedTorrent = null;
                        currentParsedDirect = null;
                        currentParsedInfo = info;
                        currentParsedUrl = normalizedUrl;
                        customFormatSpec = null;
                        customBtFilesSpec = null;
                        updateCustomFormatButton();
                        showVideoPreview(info);
                        parseBtn.setDisable(false);
                        parseBtn.setText(I18n.t("composer.parse"));
                        quickDownloadBtn.setDisable(false);
                        appendLog(I18n.t("log.parse_video_ok", info.getTitle(), info.getFormats().size()));
                    });
                }
            } catch (Exception ex) {
                Platform.runLater(() -> {
                    parseBtn.setDisable(false);
                    parseBtn.setText(I18n.t("composer.parse"));
                    quickDownloadBtn.setDisable(false);
                    String msg = ex.getMessage() != null ? ex.getMessage() : ex.getClass().getSimpleName();
                    appendLog(I18n.t("log.parse_fail", msg));
                    Theme.showError(stage, I18n.t("dialog.parse_fail.title"), I18n.t("dialog.parse_fail.msg", msg));
                });
            }
        }, "ytdl-gui-parse");
        t.setDaemon(true);
        t.start();
    }

    private void parseDirectAsBt(String btUrl) {
        parseBtn.setDisable(true);
        parseBtn.setText(I18n.t("composer.parsing_bt"));
        quickDownloadBtn.setDisable(true);
        appendLog(I18n.t("log.parse_as_bt", btUrl));
        Thread t = new Thread(() -> {
            try {
                TorrentMetadata meta = taskManager.fetchBtMetadata(btUrl);
                Platform.runLater(() -> {
                    currentParsedInfo = null;
                    currentParsedDirect = null;
                    currentParsedTorrent = meta;
                    currentParsedUrl = btUrl;
                    customFormatSpec = null;
                    customBtFilesSpec = null;
                    updateCustomFormatButton();
                    showTorrentPreview(meta);
                    parseBtn.setDisable(false);
                    parseBtn.setText(I18n.t("composer.parse"));
                    quickDownloadBtn.setDisable(false);
                    appendLog(I18n.t("log.parse_bt_simple_ok", meta.getName()));
                });
            } catch (Exception ex) {
                Platform.runLater(() -> {
                    parseBtn.setDisable(false);
                    parseBtn.setText(I18n.t("composer.parse"));
                    quickDownloadBtn.setDisable(false);
                    String msg = ex.getMessage() != null ? ex.getMessage() : ex.getClass().getSimpleName();
                    appendLog(I18n.t("log.parse_bt_fail", msg));
                    Theme.showError(stage, I18n.t("dialog.parse_fail.title"), I18n.t("dialog.parse_bt_fail.msg", msg));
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
        previewMetaLabel.setText(I18n.t("preview.bt.meta",
                FormatUtils.formatBytes(meta.getTotalSize()),
                meta.getNonPadFileCount(),
                meta.getNumPieces(),
                hashShort));
        setNodeVisible(directOptionsGrid, false);
        setNodeVisible(parseAsBtBtn, false);
        setNodeVisible(biliNoticeBar, false);
        setNodeVisible(previewCard, true);
    }

    private void showDirectPreview(DirectFileMetadata meta) {
        String name = meta.getSuggestedFilename() != null ? meta.getSuggestedFilename() : "download";
        previewTitleLabel.setText("[HTTP] " + name);
        String sizeStr = meta.isKnownLength()
                ? FormatUtils.formatBytes(meta.getContentLength())
                : I18n.t("preview.direct.size_unknown");
        String mimeStr = meta.getContentType() != null ? meta.getContentType() : "application/octet-stream";
        String rangeStr = meta.isSupportsRange()
                ? I18n.t("preview.direct.range_yes")
                : I18n.t("preview.direct.range_no");
        String metaLine = I18n.t("preview.direct.meta", sizeStr, mimeStr, rangeStr);
        if (meta.getServerDigest() != null) {
            metaLine += I18n.t("preview.direct.digest", meta.getServerDigest());
        }
        previewMetaLabel.setText(metaLine);

        directFilenameField.setText(name);
        directChecksumField.setText("");
        directRefererField.setText("");
        directHeadersField.setText("");
        setNodeVisible(directOptionsGrid, true);
        setNodeVisible(parseAsBtBtn, meta.isTorrentContent());

        if (meta.isHtmlWarning()) {
            biliNoticeLabel.setText(I18n.t("preview.direct.html_warn"));
            setNodeVisible(noticeLoginBtn, false);
            setNodeVisible(biliNoticeBar, true);
        } else {
            setNodeVisible(biliNoticeBar, false);
        }
        setNodeVisible(previewCard, true);
    }

    private void showVideoPreview(VideoInfo info) {
        previewTitleLabel.setText(info.getTitle());
        previewMetaLabel.setText(I18n.t("preview.video.meta",
                info.getAuthor(),
                FormatUtils.formatDuration(info.getLengthSeconds()),
                FormatUtils.formatCount(info.getViewCount()),
                info.getFormats().size()));
        setNodeVisible(directOptionsGrid, false);
        setNodeVisible(parseAsBtBtn, false);

        if (info.isLoginRecommended() && info.getQualityNotice() != null) {
            biliNoticeLabel.setText(info.getQualityNotice());
            setNodeVisible(noticeLoginBtn, true);
            setNodeVisible(biliNoticeBar, true);
        } else {
            setNodeVisible(biliNoticeBar, false);
        }
        setNodeVisible(previewCard, true);
    }

    private void chooseTorrentFileAndParse() {
        FileChooser fc = new FileChooser();
        fc.setTitle(I18n.t("dialog.choose_torrent"));
        fc.getExtensionFilters().add(new FileChooser.ExtensionFilter(I18n.t("dialog.torrent_filter"), "*.torrent"));
        File f = fc.showOpenDialog(stage);
        if (f != null) {
            urlField.setText(f.getAbsolutePath());
            parseCurrentUrl();
        }
    }

    private void installDragAndDrop(Node target) {
        target.setOnDragOver(event -> {
            Dragboard db = event.getDragboard();
            if (db.hasFiles() || db.hasString()) {
                event.acceptTransferModes(TransferMode.COPY_OR_MOVE);
            }
            event.consume();
        });

        target.setOnDragDropped(event -> {
            Dragboard db = event.getDragboard();
            boolean success = false;
            try {
                if (db.hasFiles()) {
                    List<File> files = db.getFiles();
                    List<File> txtFiles = new ArrayList<>();
                    List<File> torrentFiles = new ArrayList<>();
                    for (File f : files) {
                        if (f != null && f.isFile()) {
                            String lower = f.getName().toLowerCase(Locale.ROOT);
                            if (lower.endsWith(".txt")) {
                                txtFiles.add(f);
                            } else if (lower.endsWith(".torrent")) {
                                torrentFiles.add(f);
                            }
                        }
                    }
                    if (!txtFiles.isEmpty()) {
                        List<String> allLines = new ArrayList<>();
                        for (File txt : txtFiles) {
                            allLines.addAll(Files.readAllLines(txt.toPath(), StandardCharsets.UTF_8));
                        }
                        String label = txtFiles.size() == 1
                                ? txtFiles.get(0).getName()
                                : I18n.t("dialog.batch.txt_multi", txtFiles.size());
                        handleBatchLines(allLines, label);
                        success = true;
                    } else if (torrentFiles.size() == 1) {
                        switchPage(NavPage.ALL_TASKS);
                        urlField.setText(torrentFiles.get(0).getAbsolutePath());
                        parseCurrentUrl();
                        success = true;
                    } else if (torrentFiles.size() > 1) {
                        List<String> paths = new ArrayList<>();
                        for (File tf : torrentFiles) {
                            paths.add(tf.getAbsolutePath());
                        }
                        handleBatchLines(paths, I18n.t("dialog.batch.torrent_multi", torrentFiles.size()));
                        success = true;
                    }
                } else if (db.hasString()) {
                    String text = db.getString();
                    if (text != null && !text.trim().isEmpty()) {
                        if (InputClassifier.isMultiLineBatch(text)) {
                            handleBatchText(text, I18n.t("dialog.batch.drop_text"));
                        } else {
                            switchPage(NavPage.ALL_TASKS);
                            urlField.setText(text.trim());
                        }
                        success = true;
                    }
                }
            } catch (Exception ignored) {
            }
            event.setDropCompleted(success);
            event.consume();
        });
    }

    private void quickDownload() {
        quickDownloadWithRemoteDir(null);
    }

    private void quickDownloadWithRemoteDir(String remoteDirOverride) {
        String rawUrl = urlField.getText().trim();
        if (rawUrl.isEmpty()) {
            Theme.showInfo(stage, I18n.t("common.tip"), I18n.t("dialog.input_empty.dl"));
            return;
        }
        InputClassifier.Result classified = InputClassifier.classify(rawUrl, forceDirectMode);
        if (classified.getType() == InputClassifier.InputType.UNKNOWN) {
            Theme.showWarning(stage, I18n.t("dialog.input_invalid.title"),
                    I18n.t("dialog.input_invalid.msg", classified.getReason()));
            return;
        }
        if (classified.getType() == InputClassifier.InputType.BATCH_LIST) {
            importBatchFile(new File(classified.getNormalizedInput()));
            return;
        }
        String normalizedUrl = classified.getNormalizedInput();
        DownloadTask createdTask;
        if (classified.getType() == InputClassifier.InputType.BITTORRENT) {
            TorrentMetadata matchedMeta = normalizedUrl.equals(currentParsedUrl) ? currentParsedTorrent : null;
            String filesSpec = (matchedMeta != null) ? customBtFilesSpec : null;
            createdTask = taskManager.enqueueBt(normalizedUrl, matchedMeta, filesSpec, config.getOutputDir());
        } else if (classified.getType() == InputClassifier.InputType.HLS_STREAM) {
            createdTask = taskManager.enqueueHls(normalizedUrl, null, null, config.getOutputDir());
        } else if (classified.getType() == InputClassifier.InputType.DIRECT_HTTP) {
            if (config.isAutoYtDlpFallback()
                    && InputClassifier.isExternalMediaSiteUrl(normalizedUrl)
                    && ExternalToolsManager.resolveYtDlpExecutable() != null) {
                createdTask = taskManager.enqueueExternalMedia(
                        normalizedUrl, getSelectedQualityValue(), config.getOutputDir());
            } else {
                if (normalizedUrl.equals(currentParsedUrl) && currentParsedDirect != null) {
                    enqueueParsedDirect();
                    return;
                }
                createdTask = taskManager.enqueueDirect(normalizedUrl, null, null, null, null, config.getOutputDir());
            }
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
            autoUploadNasBtn.setText(I18n.t("composer.nas_auto_on"));
            autoUploadNasBtn.setGraphic(Icons.nasServer(12, Theme.PILL_GREEN_FG));
            Theme.setChipVariant(autoUploadNasBtn, "chip-btn-green");
        } else {
            autoUploadNasBtn.setText(I18n.t("composer.nas_auto"));
            autoUploadNasBtn.setGraphic(Icons.nasServer(12, Theme.TEXT_MUTED));
            Theme.setChipVariant(autoUploadNasBtn, null);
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
                Theme.showWarning(stage, I18n.t("dialog.checksum_invalid.title"),
                        I18n.t("dialog.checksum_invalid.msg", ex.getMessage()));
                return;
            }
        }
        Map<String, String> headers;
        try {
            headers = parseDirectHeadersFromUi();
        } catch (IllegalArgumentException ex) {
            Theme.showWarning(stage, I18n.t("dialog.header_invalid.title"),
                    I18n.t("dialog.header_invalid.msg", ex.getMessage()));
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
        Map<String, String> map = new LinkedHashMap<>();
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
                    throw new IllegalArgumentException(I18n.t("dialog.header_format_err", p));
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
        setNodeVisible(previewCard, false);
        setNodeVisible(directOptionsGrid, false);
        setNodeVisible(parseAsBtBtn, false);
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
            TorrentFilePickerDialog dlg = new TorrentFilePickerDialog(stage, currentParsedTorrent, customBtFilesSpec);
            dlg.showAndWait();
            if (dlg.isConfirmed()) {
                customBtFilesSpec = dlg.getSelectedFilesSpec();
                updateCustomFormatButton();
            }
            return;
        }
        if (currentParsedInfo == null) {
            Theme.showInfo(stage, I18n.t("common.tip"), I18n.t("dialog.fmt_need_parse"));
            return;
        }
        boolean ffmpegAvailable = false;
        try {
            ffmpegAvailable = taskManager.createService().isFfmpegAvailable();
        } catch (Exception ignored) {
        }
        FormatPickerDialog dlg = new FormatPickerDialog(stage, currentParsedInfo, ffmpegAvailable);
        dlg.showAndWait();
        if (dlg.getSelectedFormatSpec() != null) {
            customFormatSpec = dlg.getSelectedFormatSpec();
            updateCustomFormatButton();
        }
    }

    private void updateCustomFormatButton() {
        if (currentParsedTorrent != null) {
            if (customBtFilesSpec != null && !customBtFilesSpec.isEmpty()) {
                int count = customBtFilesSpec.split(",").length;
                customFmtBtn.setText(I18n.t("composer.fmt.bt_selected", count));
                Theme.setChipVariant(customFmtBtn, "chip-btn-violet");
            } else {
                customFmtBtn.setText(I18n.t("composer.fmt.bt_default"));
                Theme.setChipVariant(customFmtBtn, null);
            }
        } else if (customFormatSpec != null && !customFormatSpec.isEmpty()) {
            customFmtBtn.setText(I18n.t("composer.fmt.selected", customFormatSpec));
            Theme.setChipVariant(customFmtBtn, "chip-btn-blue");
        } else {
            customFmtBtn.setText(I18n.t("composer.fmt.default"));
            Theme.setChipVariant(customFmtBtn, null);
        }
    }

    private void openBilibiliQrLoginAndRefresh() {
        try {
            DownloadService svc = taskManager.createService();
            BilibiliQrDialog dlg = new BilibiliQrDialog(stage, svc);
            dlg.showAndWait();
            refreshSidebarStatus();
            settingsPanel.refreshBilibiliStatus();
            if (dlg.isLoginSucceeded()) {
                appendLog(I18n.t("log.bili_ok"));
                if (currentParsedUrl != null && previewCard.isVisible()) {
                    urlField.setText(currentParsedUrl);
                    parseCurrentUrl();
                }
            }
        } catch (Exception ex) {
            Theme.showError(stage, I18n.t("common.error"), I18n.t("dialog.bili_login_fail", ex.getMessage()));
        }
    }

    private void chooseQuickOutputDir() {
        DirectoryChooser dc = new DirectoryChooser();
        dc.setTitle(I18n.t("dialog.choose_save_dir"));
        File init = new File(config.getOutputDir());
        if (init.isDirectory()) {
            dc.setInitialDirectory(init);
        }
        File chosen = dc.showDialog(stage);
        if (chosen != null) {
            config.setOutputDir(chosen.getAbsolutePath());
            config.save();
            refreshOutputDirChip();
        }
    }

    private void openDefaultOutputDirectory() {
        Theme.openDirectoryInExplorer(new File(config.getOutputDir()));
    }

    private String getSelectedQualityValue() {
        int idx = qualityCombo.getSelectionModel().getSelectedIndex();
        if (idx >= 0 && idx < QUALITY_VALUES.length) {
            return QUALITY_VALUES[idx];
        }
        return "best";
    }

    private List<DownloadTask> filterTasks(List<DownloadTask> all) {
        if (currentPage == NavPage.ACTIVE_TASKS) {
            List<DownloadTask> res = new ArrayList<>();
            for (DownloadTask t : all) {
                if (t.getStatus() != DownloadTask.Status.COMPLETED) {
                    res.add(t);
                }
            }
            return res;
        }
        if (currentPage == NavPage.COMPLETED_TASKS) {
            List<DownloadTask> res = new ArrayList<>();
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
        taskListContainer.getChildren().clear();
        cardMap.clear();

        if (visibleTasks.isEmpty()) {
            VBox emptyWrap = new VBox(10);
            emptyWrap.setAlignment(Pos.CENTER);
            emptyWrap.setPadding(new Insets(86, 24, 86, 24));

            String headline = currentPage == NavPage.COMPLETED_TASKS
                    ? I18n.t("empty.completed.title") : I18n.t("empty.active.title");
            String desc = currentPage == NavPage.COMPLETED_TASKS
                    ? I18n.t("empty.completed.desc") : I18n.t("empty.active.desc");

            Label headLbl = new Label(headline);
            headLbl.setStyle("-fx-font-size: 18px; -fx-font-weight: bold; -fx-text-fill: #E2E8F0;");

            Label descLbl = new Label(desc);
            descLbl.setStyle("-fx-font-size: 13px; -fx-text-fill: #64748B;");
            descLbl.setWrapText(true);
            descLbl.setAlignment(Pos.CENTER);

            emptyWrap.getChildren().addAll(headLbl, descLbl);
            taskListContainer.getChildren().add(emptyWrap);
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
                        int pick = Theme.showOptionDialog(
                                stage,
                                I18n.t("dialog.remove_bt.title"),
                                I18n.t("dialog.remove_bt.msg", task.getTitle()),
                                I18n.t("dialog.remove_bt.keep"),
                                I18n.t("dialog.remove_bt.delete"),
                                I18n.t("common.cancel")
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
                cardMap.put(task.getId(), card);
                taskListContainer.getChildren().add(card);
            }
        }

        updateSidebarMetrics(allTasks);
    }

    private void flushDirtyTaskCards() {
        boolean needListRebuild = false;
        if (!dirtyTaskIds.isEmpty()) {
            for (String id : dirtyTaskIds) {
                dirtyTaskIds.remove(id);
                TaskCardPanel card = cardMap.get(id);
                if (card != null) {
                    card.updateFromTask();
                    if (currentPage == NavPage.ACTIVE_TASKS
                            && card.getTask().getStatus() == DownloadTask.Status.COMPLETED) {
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
                if (t.getId() != null && NOTIFIED_COMPLETED_IDS.add(t.getId())) {
                    TrayManager tray = TRAY_MANAGER.get();
                    if (tray != null && config.isDesktopNotificationsEnabled()) {
                        tray.showNotification(I18n.t("tray.notify.done_title"),
                                I18n.t("tray.notify.task_done", t.getTitle()));
                    }
                }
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
        if (lastRenderedSnailState != taskManager.isSnailModeEnabled()) {
            refreshSnailModeButton();
        }

        sidebarSpeedValue.getStyleClass().remove("speed-readout-active");
        if (running > 0) {
            String speedText = upSpeed > 1.0
                    ? ("↓ " + FormatUtils.formatSpeed(downSpeed) + " · ↑ " + FormatUtils.formatSpeed(upSpeed))
                    : FormatUtils.formatSpeed(downSpeed);
            sidebarSpeedValue.setText(speedText);
            sidebarSpeedValue.getStyleClass().add("speed-readout-active");
            String limitSuffix = taskManager.isSnailModeEnabled()
                    ? I18n.t("dock.hint.running_snail",
                    FormatUtils.formatSpeed(taskManager.getEffectiveDirectRateLimitBytesPerSec()))
                    : I18n.t("dock.hint.running_upload",
                    config.getBt().getMaxUploadRateKBps() > 0
                            ? config.getBt().getMaxUploadRateKBps() + " KB/s"
                            : I18n.t("common.none"));
            sidebarActiveHint.setText(I18n.t("dock.hint.running", running, limitSuffix));
        } else {
            sidebarSpeedValue.setText(I18n.t("dock.speed.idle"));
            if (taskManager.isSnailModeEnabled()) {
                sidebarActiveHint.setText(I18n.t("dock.hint.snail_on",
                        FormatUtils.formatSpeed(taskManager.getEffectiveDirectRateLimitBytesPerSec())));
            } else {
                sidebarActiveHint.setText(activeOrPaused > 0
                        ? I18n.t("dock.hint.paused", activeOrPaused)
                        : I18n.t("dock.hint.ready"));
            }
        }

        if (running > 0) {
            HAD_ACTIVE_TASKS = true;
        } else if (HAD_ACTIVE_TASKS) {
            HAD_ACTIVE_TASKS = false;
            if (completed > 0 && config.isDesktopNotificationsEnabled()) {
                TrayManager tray = TRAY_MANAGER.get();
                if (tray != null) {
                    tray.showNotification(I18n.t("tray.notify.done_title"), I18n.t("tray.notify.all_done"));
                }
            }
            PowerActionManager.PostQueueAction pendingPower = POST_QUEUE_ACTION;
            if (pendingPower != PowerActionManager.PostQueueAction.NONE) {
                POST_QUEUE_ACTION = PowerActionManager.PostQueueAction.NONE;
                syncPostQueueCombo();
                Platform.runLater(() -> triggerPostQueuePowerAction(pendingPower));
            }
        }
    }

    private void triggerPostQueuePowerAction(PowerActionManager.PostQueueAction action) {
        if (action == null || action == PowerActionManager.PostQueueAction.NONE) {
            return;
        }
        restoreMainWindow();
        boolean proceed = PowerActionCountdownDialog.awaitConfirmation(stage, action);
        if (!proceed) {
            appendLog(I18n.t("log.power.cancelled"));
            return;
        }
        try {
            appendLog(I18n.t("log.power.executing", action.name()));
            PowerActionManager.execute(action);
        } catch (Exception ex) {
            String msg = ex.getMessage() != null ? ex.getMessage() : ex.getClass().getSimpleName();
            appendLog(I18n.t("log.power.fail", msg));
            Theme.showError(stage, I18n.t("power.dialog.title"), I18n.t("log.power.fail", msg));
        }
    }

    private void importBatchFile(File txtFile) {
        if (txtFile == null || !txtFile.isFile()) {
            Theme.showWarning(stage, I18n.t("dialog.batch.import_fail"), I18n.t("dialog.batch.not_found"));
            return;
        }
        try {
            List<String> lines = Files.readAllLines(txtFile.toPath(), StandardCharsets.UTF_8);
            handleBatchLines(lines, txtFile.getName());
        } catch (Exception ex) {
            String msg = ex.getMessage() != null ? ex.getMessage() : ex.getClass().getSimpleName();
            appendLog(I18n.t("log.batch_read_fail", msg));
            Theme.showError(stage, I18n.t("dialog.batch.import_fail"), I18n.t("dialog.batch.read_fail", msg));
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
        List<String> previewLines = new ArrayList<>();

        for (InputClassifier.Result item : items) {
            InputClassifier.InputType t = item.getType();
            String tag = null;
            if (t == InputClassifier.InputType.DIRECT_HTTP) {
                directCount++;
                tag = "[HTTP]";
            } else if (t == InputClassifier.InputType.YOUTUBE || t == InputClassifier.InputType.BILIBILI) {
                videoCount++;
                tag = t == InputClassifier.InputType.BILIBILI ? "[Bili]" : "[YT]";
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
            Theme.showInfo(stage, I18n.t("dialog.batch.empty_title"),
                    I18n.t("dialog.batch.empty_msg", sourceLabel, ignoredCount));
            return;
        }

        StringBuilder msg = new StringBuilder();
        msg.append(I18n.t("dialog.batch.summary", sourceLabel, validCount, directCount, videoCount, btCount));
        if (ignoredCount > 0) {
            msg.append(I18n.t("dialog.batch.ignored", ignoredCount));
        }
        msg.append(I18n.t("dialog.batch.preview"));
        for (String line : previewLines) {
            msg.append("  ").append(line).append("\n");
        }
        if (validCount > previewLines.size()) {
            msg.append(I18n.t("dialog.batch.more", validCount - previewLines.size()));
        }
        msg.append(I18n.t("dialog.batch.ask"));

        if (!Theme.showConfirm(stage, I18n.t("dialog.batch.confirm_title", validCount), msg.toString())) {
            return;
        }

        int enqueued = taskManager.enqueueBatch(items, getSelectedQualityValue(), config.getOutputDir());
        clearComposerPreviewState();
        switchPage(NavPage.ALL_TASKS);
        appendLog(I18n.t("log.batch_enqueued", sourceLabel, enqueued));
    }

    private void promptAndRefreshDirectUrl(DownloadTask task) {
        if (task == null || !task.isDirectTask()) {
            return;
        }
        String input = Theme.showInputDialog(
                stage,
                I18n.t("dialog.refresh_url.title"),
                I18n.t("dialog.refresh_url.msg", task.getTitle()),
                task.getUrl()
        );
        if (input == null || input.trim().isEmpty()) {
            return;
        }
        final String newUrl = input.trim();
        appendLog(I18n.t("log.refresh_start", task.getTitle()));
        Thread t = new Thread(() -> {
            try {
                taskManager.refreshDirectUrl(task, newUrl);
                Platform.runLater(() -> appendLog(I18n.t("log.refresh_ok", task.getTitle())));
            } catch (Exception ex) {
                String msg = ex.getMessage() != null ? ex.getMessage() : ex.getClass().getSimpleName();
                Platform.runLater(() -> {
                    appendLog(I18n.t("log.refresh_fail", msg));
                    Theme.showError(stage, I18n.t("dialog.refresh_url.fail_title"),
                            I18n.t("dialog.refresh_url.fail_msg", msg));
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
            Theme.showWarning(stage, I18n.t("dialog.upload_nas.title"),
                    I18n.t("dialog.upload_nas.missing", task.getTargetFilePath()));
            return;
        }
        if (!config.getNas().isConfigured()
                || config.getNas().getProtocol() == com.ytdl.nas.NasConfig.NasProtocol.SMB_STAGING) {
            boolean go = Theme.showConfirm(stage, I18n.t("dialog.nas_unconfigured.title"),
                    I18n.t("dialog.nas_need_proto.msg"));
            if (go) {
                switchPage(NavPage.SETTINGS);
            }
            return;
        }
        String defaultDir = config.getNas().getDefaultRemoteDir();
        String chosenDir = NasRemoteFolderDialog.chooseFolder(
                stage,
                taskManager.getNasFileService(),
                config.getNas(),
                null,
                defaultDir);
        if (chosenDir == null || chosenDir.trim().isEmpty()) {
            return;
        }
        taskManager.enqueueNasUpload(localPayload, chosenDir.trim(), false);
        appendLog(I18n.t("log.nas_upload_queued", localPayload.getName(), chosenDir.trim()));
    }

    private void appendLog(String msg) {
        String line = "[" + LocalTime.now().format(TIME_FMT) + "] " + msg + "\n";
        logArea.appendText(line);
        if (logArea.getLength() > 60000) {
            logArea.deleteText(0, 15000);
        }
        logArea.positionCaret(logArea.getLength());
    }

    private static void setNodeVisible(Node n, boolean visible) {
        n.setVisible(visible);
        n.setManaged(visible);
    }
}
