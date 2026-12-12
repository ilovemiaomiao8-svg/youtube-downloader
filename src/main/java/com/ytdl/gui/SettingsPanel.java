package com.ytdl.gui;

import com.ytdl.DownloadService;
import com.ytdl.bilibili.BilibiliSessionStore;
import com.ytdl.bt.BtConfig;
import com.ytdl.bt.TrackerListUpdater;
import com.ytdl.cli.CliParser;
import com.ytdl.download.DownloadScheduler;
import com.ytdl.download.TokenBucketRateLimiter;
import com.ytdl.nas.MediaLibraryNotifier;
import com.ytdl.nas.NasConfig;
import com.ytdl.nas.NasFileService;
import com.ytdl.nas.NasRoutingRule;
import com.ytdl.nas.dsm.SynologyApiException;
import com.ytdl.nas.security.NasTlsException;
import com.ytdl.rpc.LocalRpcServer;
import com.ytdl.tools.ExternalToolsManager;
import com.ytdl.update.UpdateChecker;
import com.ytdl.update.UpdateInfo;
import com.ytdl.util.FileCategoryRouter;
import com.ytdl.util.FormatUtils;
import javafx.animation.PauseTransition;
import javafx.application.Platform;
import javafx.collections.FXCollections;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.CheckBox;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.control.PasswordField;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.Spinner;
import javafx.scene.control.SpinnerValueFactory;
import javafx.scene.control.TextArea;
import javafx.scene.control.TextField;
import javafx.scene.layout.ColumnConstraints;
import javafx.scene.layout.FlowPane;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import javafx.stage.DirectoryChooser;
import javafx.stage.FileChooser;
import javafx.stage.Window;
import javafx.util.Duration;

import java.io.File;
import java.util.function.Consumer;

/**
 * Clean bilingual inline JavaFX + AtlantaFX settings page embedded inside YTDL Studio.
 */
public final class SettingsPanel extends VBox {

    private final GuiConfig config;
    private final DownloadTaskManager taskManager;
    private final Runnable onSavedCallback;
    private final Runnable onLanguageChanged;
    private final Consumer<UpdateInfo> onUpdateFound;

    private final ComboBox<String> languageCombo;
    private final TextField outputDirField;
    private final Spinner<Integer> threadsSpinner;
    private final Spinner<Integer> concurrentSpinner;
    private final ComboBox<String> proxyModeCombo;
    private final TextField proxyUrlField;
    private final TextField cookiesField;
    private final TextField ffmpegField;
    private final CheckBox overwriteCheck;
    private final CheckBox minimizeToTrayCheck;
    private final CheckBox desktopNotifyCheck;
    private final CheckBox clipboardMonitorCheck;
    private final CheckBox autoCategorizeLocalCheck;
    private final TextArea localCategoryRulesArea;
    private final Label biliStatusLabel;
    private final Label savedToastLabel;

    // Direct HTTP
    private final TextField directRateLimitField;
    private final CheckBox blockPrivateNetCheck;

    // BitTorrent
    private final Spinner<Integer> btPortSpinner;
    private final CheckBox btDhtCheck;
    private final CheckBox btLsdCheck;
    private final Spinner<Integer> btMaxDownSpinner;
    private final Spinner<Integer> btMaxUpSpinner;
    private final Spinner<Integer> btUploadSlotsSpinner;
    private final Spinner<Integer> btMaxConnsSpinner;
    private final Spinner<Integer> btDiskQueueMbSpinner;
    private final Spinner<Integer> btDiskThreadsSpinner;
    private final CheckBox btSparseCheck;
    private final CheckBox btOsCacheCheck;
    private final CheckBox btSeedCheck;
    private final Spinner<Double> btSeedRatioSpinner;
    private final TextField btProxyField;
    private final CheckBox btDefaultTrackersCheck;
    private final TextArea btExtraTrackersArea;
    private final CheckBox btAutoUpdateTrackersCheck;
    private final TextArea btTrackerUrlsArea;
    private final Button btUpdateTrackersBtn;
    private final Label btTrackerStatusLabel;

    // Synology NAS
    private final ComboBox<String> nasProfileCombo;
    private final TextField nasProfileNameField;
    private final CheckBox nasEnabledCheck;
    private final ComboBox<String> nasProtocolCombo;
    private final TextField nasHostField;
    private final Spinner<Integer> nasPortSpinner;
    private final CheckBox nasHttpsCheck;
    private final TextField nasUserField;
    private final PasswordField nasPasswordField;
    private final Label nasPasswordHintLabel;
    private final Label nasCertStatusLabel;
    private final Label nasTestResultLabel;
    private final Button nasTestBtn;
    private final TextField nasDefaultRemoteDirField;
    private final CheckBox nasAutoUploadCheck;
    private final CheckBox nasDeleteLocalCheck;
    private final ComboBox<String> nasConflictCombo;
    private final ComboBox<String> nasStagingModeCombo;
    private final TextField nasStagingDirField;
    private final CheckBox nasEncrypted143Check;
    private final CheckBox nasAutoRouteCheck;
    private final TextArea nasRoutingRulesArea;
    private final ComboBox<String> nasMediaTypeCombo;
    private final TextField nasMediaUrlField;
    private final PasswordField nasMediaTokenField;
    private final Label nasMediaStatusLabel;
    private boolean nasClearSavedSecret = false;
    private String nasPendingTrustedCertSha256 = "";

    // Application & Updates
    private final CheckBox autoCheckUpdatesCheck;
    private final Button checkUpdateBtn;
    private final Label updateStatusLabel;

    // Media Extras & Optional Engines
    private final CheckBox downloadSubtitlesCheck;
    private final CheckBox downloadDanmakuCheck;
    private final CheckBox downloadThumbnailCheck;
    private final CheckBox autoYtDlpFallbackCheck;
    private final Button installYtDlpBtn;
    private final Button installFfmpegBtn;
    private final Label toolsStatusLabel;

    // Browser Extension & Local RPC
    private final CheckBox rpcEnabledCheck;
    private final Spinner<Integer> rpcPortSpinner;
    private final Label rpcStatusLabel;

    // Scheduled Downloads & Speed Windows
    private final CheckBox schedulerEnabledCheck;
    private final TextField schedulerStartField;
    private final TextField schedulerEndField;
    private final ComboBox<String> schedulerActionCombo;
    private final CheckBox schedulerAutoResumeCheck;
    private final CheckBox[] schedulerDayChecks = new CheckBox[7];
    private final Label schedulerStatusLabel;

    public SettingsPanel(GuiConfig config,
                         DownloadTaskManager taskManager,
                         Runnable onSavedCallback,
                         Runnable onLanguageChanged) {
        this(config, taskManager, onSavedCallback, onLanguageChanged, null);
    }

    public SettingsPanel(GuiConfig config,
                         DownloadTaskManager taskManager,
                         Runnable onSavedCallback,
                         Runnable onLanguageChanged,
                         Consumer<UpdateInfo> onUpdateFound) {
        super(16);
        this.config = config;
        this.taskManager = taskManager;
        this.onSavedCallback = onSavedCallback;
        this.onLanguageChanged = onLanguageChanged;
        this.onUpdateFound = onUpdateFound;

        getStyleClass().add("app-canvas");
        setPadding(new Insets(22, 28, 20, 28));

        // Header
        HBox header = new HBox(12);
        header.setAlignment(Pos.CENTER_LEFT);

        VBox titleStack = new VBox(4);
        Label title = new Label(I18n.t("settings.heading"));
        title.getStyleClass().add("page-hero");
        Label subtitle = new Label(I18n.t("settings.subtitle"));
        subtitle.getStyleClass().add("page-subtitle");
        titleStack.getChildren().addAll(title, subtitle);

        Region spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);

        savedToastLabel = new Label(I18n.t("settings.saved"));
        savedToastLabel.setStyle("-fx-font-weight: bold; -fx-font-size: 12.5px;");
        savedToastLabel.setTextFill(Theme.PILL_GREEN_FG);
        savedToastLabel.setVisible(false);

        Button saveBtn = Theme.primaryButton(I18n.t("settings.save_btn"));
        saveBtn.setOnAction(e -> onSave());

        header.getChildren().addAll(titleStack, spacer, savedToastLabel, saveBtn);

        VBox content = new VBox(14);
        content.setPadding(new Insets(0, 6, 12, 0));

        // --- Card 1: Storage, Language & Performance ---
        GridPane perfGrid = createFormGrid();
        int r = 0;

        languageCombo = new ComboBox<>(FXCollections.observableArrayList(
                I18n.t("settings.lang.auto"),
                I18n.t("settings.lang.zh"),
                I18n.t("settings.lang.en")
        ));
        languageCombo.getStyleClass().add("dark-combo");
        languageCombo.setPrefWidth(240);
        selectLanguageMode(config.getLanguageMode());
        addRow(perfGrid, r++, I18n.t("settings.lang.label"), languageCombo);

        outputDirField = Theme.createDarkTextField(I18n.t("settings.dir.placeholder"));
        outputDirField.setText(config.getOutputDir());
        Button browseDirBtn = Theme.secondaryButton(I18n.t("common.browse"));
        browseDirBtn.setOnAction(e -> chooseDirectory(outputDirField));
        addRow(perfGrid, r++, I18n.t("settings.dir.label"), withTrailingBtn(outputDirField, browseDirBtn));

        threadsSpinner = createIntSpinner(1, 16, config.getThreads(), 78);
        concurrentSpinner = createIntSpinner(1, 4, config.getMaxConcurrentTasks(), 78);
        FlowPane spinRow = createInlineFlow();
        spinRow.getChildren().addAll(
                mutedLabel(I18n.t("settings.perf.threads")), threadsSpinner,
                mutedLabel(I18n.t("settings.perf.concurrent")), concurrentSpinner);
        addRow(perfGrid, r++, I18n.t("settings.perf.label"), spinRow);

        overwriteCheck = new CheckBox(I18n.t("settings.conflict.overwrite"));
        overwriteCheck.setSelected(config.isOverwrite());
        addRow(perfGrid, r++, I18n.t("settings.conflict.label"), overwriteCheck);

        minimizeToTrayCheck = new CheckBox(I18n.t("settings.desktop.minimize_tray"));
        minimizeToTrayCheck.setSelected(config.isMinimizeToTrayOnClose());
        desktopNotifyCheck = new CheckBox(I18n.t("settings.desktop.notifications"));
        desktopNotifyCheck.setSelected(config.isDesktopNotificationsEnabled());
        clipboardMonitorCheck = new CheckBox(I18n.t("settings.desktop.clipboard"));
        clipboardMonitorCheck.setSelected(config.isClipboardMonitorEnabled());
        VBox desktopChecks = new VBox(6, minimizeToTrayCheck, desktopNotifyCheck, clipboardMonitorCheck);
        addRow(perfGrid, r++, I18n.t("settings.desktop.label"), desktopChecks);

        autoCategorizeLocalCheck = new CheckBox(I18n.t("settings.categorize.check"));
        autoCategorizeLocalCheck.setSelected(config.isAutoCategorizeLocalFiles());
        localCategoryRulesArea = new TextArea(config.getLocalCategoryRules());
        localCategoryRulesArea.setPrefRowCount(3);
        localCategoryRulesArea.setMaxHeight(82);
        localCategoryRulesArea.getStyleClass().add("mono-text");
        localCategoryRulesArea.setStyle("-fx-control-inner-background: #0E131B; -fx-border-color: #293345; -fx-border-radius: 8px;");
        VBox categorizeBox = new VBox(6, autoCategorizeLocalCheck, localCategoryRulesArea);
        addRow(perfGrid, r++, I18n.t("settings.categorize.label"), categorizeBox);

        content.getChildren().add(createSectionCard(I18n.t("settings.card.perf"), perfGrid));

        // --- Card 2: Network & Tools ---
        GridPane netGrid = createFormGrid();
        r = 0;

        proxyModeCombo = new ComboBox<>(FXCollections.observableArrayList(
                I18n.t("settings.proxy.auto"),
                I18n.t("settings.proxy.manual"),
                I18n.t("settings.proxy.direct")
        ));
        proxyModeCombo.getStyleClass().add("dark-combo");
        proxyModeCombo.setPrefWidth(340);
        selectProxyMode(config.getProxyMode());
        addRow(netGrid, r++, I18n.t("settings.proxy.mode_label"), proxyModeCombo);

        proxyUrlField = Theme.createDarkTextField(I18n.t("settings.proxy.url_placeholder"));
        proxyUrlField.setText(config.getManualProxyUrl());
        proxyUrlField.setDisable(proxyModeCombo.getSelectionModel().getSelectedIndex() != 1);
        proxyModeCombo.setOnAction(e -> proxyUrlField.setDisable(proxyModeCombo.getSelectionModel().getSelectedIndex() != 1));
        addRow(netGrid, r++, I18n.t("settings.proxy.url_label"), proxyUrlField);

        cookiesField = Theme.createDarkTextField(I18n.t("settings.cookies.placeholder"));
        cookiesField.setText(config.getCookiesPath());
        Button browseCookiesBtn = Theme.secondaryButton(I18n.t("common.select"));
        browseCookiesBtn.setOnAction(e -> chooseFile(cookiesField, I18n.t("settings.cookies.choose")));
        addRow(netGrid, r++, I18n.t("settings.cookies.label"), withTrailingBtn(cookiesField, browseCookiesBtn));

        ffmpegField = Theme.createDarkTextField(I18n.t("settings.ffmpeg.placeholder"));
        ffmpegField.setText(config.getFfmpegPath());
        Button browseFfmpegBtn = Theme.secondaryButton(I18n.t("common.select"));
        browseFfmpegBtn.setOnAction(e -> chooseFile(ffmpegField, I18n.t("settings.ffmpeg.choose")));
        addRow(netGrid, r++, I18n.t("settings.ffmpeg.label"), withTrailingBtn(ffmpegField, browseFfmpegBtn));

        content.getChildren().add(createSectionCard(I18n.t("settings.card.net"), netGrid));

        // --- Card 3: Direct HTTP/HTTPS ---
        GridPane directGrid = createFormGrid();
        r = 0;

        directRateLimitField = Theme.createDarkTextField(I18n.t("settings.direct.rate_placeholder"));
        directRateLimitField.setText(formatRateLimitForField(config.getDirectMaxDownBytesPerSec()));
        addRow(directGrid, r++, I18n.t("settings.direct.rate_label"), directRateLimitField);

        blockPrivateNetCheck = new CheckBox(I18n.t("settings.direct.ssrf_check"));
        blockPrivateNetCheck.setSelected(config.isBlockPrivateNet());
        addRow(directGrid, r++, I18n.t("settings.direct.ssrf_label"), blockPrivateNetCheck);

        content.getChildren().add(createSectionCard(I18n.t("settings.card.direct"), directGrid));

        // --- Card 4: BitTorrent ---
        BtConfig btCfg = config.getBt();
        GridPane btGrid = createFormGrid();
        r = 0;

        btPortSpinner = createIntSpinner(0, 65535, btCfg.getListenPort(), 92);
        btDhtCheck = new CheckBox(I18n.t("settings.bt.dht"));
        btDhtCheck.setSelected(btCfg.isEnableDht());
        btLsdCheck = new CheckBox(I18n.t("settings.bt.lsd"));
        btLsdCheck.setSelected(btCfg.isEnableLsd());
        FlowPane btNetRow = createInlineFlow();
        btNetRow.getChildren().addAll(mutedLabel(I18n.t("settings.bt.port")), btPortSpinner, btDhtCheck, btLsdCheck);
        addRow(btGrid, r++, I18n.t("settings.bt.net_label"), btNetRow);

        btMaxDownSpinner = createIntSpinner(0, 1048576, btCfg.getMaxDownloadRateKBps(), 102);
        btMaxUpSpinner = createIntSpinner(0, 1048576, btCfg.getMaxUploadRateKBps(), 102);
        FlowPane btRateRow = createInlineFlow();
        btRateRow.getChildren().addAll(
                mutedLabel(I18n.t("settings.bt.max_down")), btMaxDownSpinner,
                mutedLabel(I18n.t("settings.bt.max_up")), btMaxUpSpinner);
        addRow(btGrid, r++, I18n.t("settings.bt.rate_label"), btRateRow);

        btUploadSlotsSpinner = createIntSpinner(1, 32, btCfg.getMaxUploadSlots(), 76);
        btMaxConnsSpinner = createIntSpinner(10, 500, btCfg.getMaxConnections(), 84);
        btDiskQueueMbSpinner = createIntSpinner(4, 256, btCfg.getMaxQueuedDiskBytesMB(), 80);
        btDiskThreadsSpinner = createIntSpinner(1, 8, btCfg.getDiskIoThreads(), 72);
        FlowPane btGuardRow = createInlineFlow();
        btGuardRow.getChildren().addAll(
                mutedLabel(I18n.t("settings.bt.slots")), btUploadSlotsSpinner,
                mutedLabel(I18n.t("settings.bt.conns")), btMaxConnsSpinner,
                mutedLabel(I18n.t("settings.bt.queue")), btDiskQueueMbSpinner,
                mutedLabel(I18n.t("settings.bt.io")), btDiskThreadsSpinner);
        addRow(btGrid, r++, I18n.t("settings.bt.guard_label"), btGuardRow);

        btSparseCheck = new CheckBox(I18n.t("settings.bt.sparse"));
        btSparseCheck.setSelected(btCfg.isSparseAllocation());
        btOsCacheCheck = new CheckBox(I18n.t("settings.bt.os_cache"));
        btOsCacheCheck.setSelected(btCfg.isEnableOsCache());
        FlowPane btDiskFlagsRow = createInlineFlow();
        btDiskFlagsRow.getChildren().addAll(btSparseCheck, btOsCacheCheck);
        addRow(btGrid, r++, I18n.t("settings.bt.disk_label"), btDiskFlagsRow);

        btSeedCheck = new CheckBox(I18n.t("settings.bt.seed_check"));
        btSeedCheck.setSelected(btCfg.isSeedAfterComplete());
        btSeedRatioSpinner = new Spinner<>(new SpinnerValueFactory.DoubleSpinnerValueFactory(0.0, 20.0, btCfg.getSeedRatioLimit(), 0.1));
        btSeedRatioSpinner.setEditable(true);
        btSeedRatioSpinner.setPrefWidth(84);
        btSeedRatioSpinner.setDisable(!btCfg.isSeedAfterComplete());
        btSeedCheck.setOnAction(e -> btSeedRatioSpinner.setDisable(!btSeedCheck.isSelected()));
        FlowPane btSeedRow = createInlineFlow();
        btSeedRow.getChildren().addAll(btSeedCheck, mutedLabel(I18n.t("settings.bt.seed_ratio")), btSeedRatioSpinner);
        addRow(btGrid, r++, I18n.t("settings.bt.seed_label"), btSeedRow);

        btProxyField = Theme.createDarkTextField(I18n.t("settings.bt.proxy_placeholder"));
        btProxyField.setText(btCfg.getBtProxyUrl());
        addRow(btGrid, r++, I18n.t("settings.bt.proxy_label"), btProxyField);

        btDefaultTrackersCheck = new CheckBox(I18n.t("settings.bt.trackers_check"));
        btDefaultTrackersCheck.setSelected(btCfg.isUseDefaultTrackers());
        addRow(btGrid, r++, I18n.t("settings.bt.trackers_label"), btDefaultTrackersCheck);

        btExtraTrackersArea = new TextArea(btCfg.getExtraTrackers());
        btExtraTrackersArea.setPrefRowCount(3);
        btExtraTrackersArea.setMaxHeight(82);
        btExtraTrackersArea.getStyleClass().add("mono-text");
        btExtraTrackersArea.setStyle("-fx-control-inner-background: #0E131B; -fx-border-color: #293345; -fx-border-radius: 8px;");
        addRow(btGrid, r++, I18n.t("settings.bt.extra_trackers"), btExtraTrackersArea);

        btAutoUpdateTrackersCheck = new CheckBox(I18n.t("settings.bt.auto_update_trackers"));
        btAutoUpdateTrackersCheck.setSelected(btCfg.isAutoUpdateTrackers());
        btUpdateTrackersBtn = Theme.secondaryButton(I18n.t("settings.bt.update_trackers_now"));
        btUpdateTrackersBtn.setOnAction(e -> triggerBtTrackerUpdate());
        btTrackerStatusLabel = new Label("");
        btTrackerStatusLabel.getStyleClass().add("muted-label");
        btTrackerStatusLabel.setWrapText(true);
        refreshBtTrackerStatusLabel();
        FlowPane btTrackerActionRow = createInlineFlow();
        btTrackerActionRow.getChildren().addAll(btAutoUpdateTrackersCheck, btUpdateTrackersBtn, btTrackerStatusLabel);
        btTrackerUrlsArea = new TextArea(btCfg.getTrackerListUrls());
        btTrackerUrlsArea.setPrefRowCount(2);
        btTrackerUrlsArea.setMaxHeight(64);
        btTrackerUrlsArea.getStyleClass().add("mono-text");
        btTrackerUrlsArea.setStyle("-fx-control-inner-background: #0E131B; -fx-border-color: #293345; -fx-border-radius: 8px;");
        VBox btTrackerAutoBox = new VBox(6, btTrackerActionRow, btTrackerUrlsArea);
        addRow(btGrid, r++, I18n.t("settings.bt.tracker_sources"), btTrackerAutoBox);

        content.getChildren().add(createSectionCard(I18n.t("settings.card.bt"), btGrid));

        // --- Card 5: Synology NAS ---
        NasConfig nasCfg = config.getNas();
        nasPendingTrustedCertSha256 = nasCfg.getTrustedCertSha256();
        GridPane nasGrid = createFormGrid();
        r = 0;

        nasProfileCombo = new ComboBox<>();
        nasProfileCombo.getStyleClass().add("dark-combo");
        nasProfileCombo.setPrefWidth(165);
        nasProfileNameField = Theme.createDarkTextField(I18n.t("settings.nas.profile_placeholder"));
        nasProfileNameField.setText(nasCfg.getProfileName());
        nasProfileNameField.setPrefWidth(160);
        Button saveProfileBtn = Theme.secondaryButton(I18n.t("settings.nas.profile_save"));
        saveProfileBtn.setOnAction(e -> saveCurrentAsNasProfile());
        Button deleteProfileBtn = Theme.dangerGhostButton(I18n.t("settings.nas.profile_delete"));
        deleteProfileBtn.setOnAction(e -> deleteSelectedNasProfile());
        refreshNasProfileCombo();
        nasProfileCombo.setOnAction(e -> {
            String picked = nasProfileCombo.getSelectionModel().getSelectedItem();
            if (picked != null && !picked.equals(config.getNas().getProfileName())
                    && config.switchNasProfile(picked)) {
                config.save();
                taskManager.getNasFileService().resetSession();
                syncFromConfig();
                if (onSavedCallback != null) {
                    onSavedCallback.run();
                }
            }
        });
        FlowPane profileRow = createInlineFlow();
        profileRow.getChildren().addAll(nasProfileCombo, nasProfileNameField, saveProfileBtn, deleteProfileBtn);
        addRow(nasGrid, r++, I18n.t("settings.nas.profile_label"), profileRow);

        nasEnabledCheck = new CheckBox(I18n.t("settings.nas.enable_check"));
        nasEnabledCheck.setSelected(nasCfg.isEnabled());
        addRow(nasGrid, r++, I18n.t("settings.nas.enable_label"), nasEnabledCheck);

        nasProtocolCombo = new ComboBox<>(FXCollections.observableArrayList(
                I18n.t("settings.nas.proto_dsm"),
                I18n.t("settings.nas.proto_webdav"),
                I18n.t("settings.nas.proto_smb")
        ));
        nasProtocolCombo.getStyleClass().add("dark-combo");
        nasProtocolCombo.setPrefWidth(420);
        nasProtocolCombo.getSelectionModel().select(protocolToIndex(nasCfg.getProtocol()));
        addRow(nasGrid, r++, I18n.t("settings.nas.proto_label"), nasProtocolCombo);

        nasHostField = Theme.createDarkTextField(I18n.t("settings.nas.host_placeholder"));
        nasHostField.setText(nasCfg.getHost());
        HBox.setHgrow(nasHostField, Priority.ALWAYS);

        int initialPort = nasCfg.getProtocol() == NasConfig.NasProtocol.WEBDAV
                ? nasCfg.getWebdavPort() : nasCfg.getPort();
        nasPortSpinner = createIntSpinner(1, 65535, initialPort, 92);
        nasHttpsCheck = new CheckBox("HTTPS");
        nasHttpsCheck.setSelected(nasCfg.isUseHttps());

        HBox nasAddrRow = new HBox(8, nasHostField, mutedLabel(I18n.t("settings.nas.port")), nasPortSpinner, nasHttpsCheck);
        nasAddrRow.setAlignment(Pos.CENTER_LEFT);
        addRow(nasGrid, r++, I18n.t("settings.nas.addr_label"), nasAddrRow);

        Runnable syncDefaultNasPort = () -> {
            int curPort = getIntSpinnerValue(nasPortSpinner);
            boolean isDefaultPort = curPort == NasConfig.DEFAULT_DSM_HTTPS_PORT
                    || curPort == NasConfig.DEFAULT_DSM_HTTP_PORT
                    || curPort == NasConfig.DEFAULT_WEBDAV_HTTPS_PORT
                    || curPort == NasConfig.DEFAULT_WEBDAV_HTTP_PORT;
            if (isDefaultPort) {
                boolean webdav = nasProtocolCombo.getSelectionModel().getSelectedIndex() == 1;
                boolean https = nasHttpsCheck.isSelected();
                int nextPort = webdav
                        ? (https ? NasConfig.DEFAULT_WEBDAV_HTTPS_PORT : NasConfig.DEFAULT_WEBDAV_HTTP_PORT)
                        : (https ? NasConfig.DEFAULT_DSM_HTTPS_PORT : NasConfig.DEFAULT_DSM_HTTP_PORT);
                nasPortSpinner.getValueFactory().setValue(nextPort);
            }
        };
        nasProtocolCombo.setOnAction(e -> syncDefaultNasPort.run());
        nasHttpsCheck.setOnAction(e -> syncDefaultNasPort.run());

        nasUserField = Theme.createDarkTextField(I18n.t("settings.nas.user_placeholder"));
        nasUserField.setText(nasCfg.getUsername());
        nasUserField.setPrefWidth(165);

        nasPasswordField = new PasswordField();
        nasPasswordField.setPromptText(I18n.t("settings.nas.pwd_placeholder"));
        nasPasswordField.getStyleClass().add("dark-field");
        nasPasswordField.setPrefWidth(165);

        nasPasswordHintLabel = new Label();
        nasPasswordHintLabel.setStyle("-fx-font-size: 12px;");
        refreshNasPasswordHint();

        Button clearCredsBtn = Theme.dangerGhostButton(I18n.t("settings.nas.clear_creds"));
        clearCredsBtn.getStyleClass().add("btn-sm");
        clearCredsBtn.setOnAction(e -> {
            nasPasswordField.setText("");
            nasClearSavedSecret = true;
            config.getNas().setEncryptedSecret("");
            config.getNas().setEncryptedWebdavSecret("");
            config.getNas().setEncryptedDeviceToken("");
            taskManager.getNasFileService().resetSession();
            refreshNasPasswordHint();
        });

        FlowPane authRow = createInlineFlow();
        authRow.getChildren().addAll(nasUserField, mutedLabel(I18n.t("settings.nas.pwd_label")),
                nasPasswordField, nasPasswordHintLabel, clearCredsBtn);
        addRow(nasGrid, r++, I18n.t("settings.nas.auth_label"), authRow);

        nasTestBtn = Theme.secondaryButton(I18n.t("settings.nas.test_btn"));
        nasTestBtn.setOnAction(e -> runNasConnectionTest(null));

        nasCertStatusLabel = new Label();
        nasCertStatusLabel.setStyle("-fx-font-size: 12px;");
        refreshNasCertLabel();

        Button clearPinBtn = Theme.ghostButton(I18n.t("settings.nas.clear_pin"));
        clearPinBtn.getStyleClass().add("btn-sm");
        clearPinBtn.setOnAction(e -> {
            nasPendingTrustedCertSha256 = "";
            config.getNas().setTrustedCertSha256("");
            refreshNasCertLabel();
        });

        FlowPane certRow = createInlineFlow();
        certRow.getChildren().addAll(nasTestBtn, nasCertStatusLabel, clearPinBtn);
        addRow(nasGrid, r++, I18n.t("settings.nas.cert_label"), certRow);

        nasTestResultLabel = new Label(" ");
        nasTestResultLabel.setStyle("-fx-font-size: 12px;");
        nasTestResultLabel.setTextFill(Theme.TEXT_MUTED);
        nasTestResultLabel.setWrapText(true);
        addRow(nasGrid, r++, I18n.t("settings.nas.test_result_label"), nasTestResultLabel);

        nasDefaultRemoteDirField = Theme.createDarkTextField(I18n.t("settings.nas.remote_dir_placeholder"));
        nasDefaultRemoteDirField.setText(nasCfg.getDefaultRemoteDir());
        Button browseNasDirBtn = Theme.secondaryButton(I18n.t("settings.nas.browse_nas"));
        browseNasDirBtn.setOnAction(e -> openNasRemoteFolderPicker());
        addRow(nasGrid, r++, I18n.t("settings.nas.remote_dir_label"), withTrailingBtn(nasDefaultRemoteDirField, browseNasDirBtn));

        nasAutoUploadCheck = new CheckBox(I18n.t("settings.nas.auto_upload_check"));
        nasAutoUploadCheck.setSelected(nasCfg.isAutoUploadAfterDownload());
        nasDeleteLocalCheck = new CheckBox(I18n.t("settings.nas.delete_local_check"));
        nasDeleteLocalCheck.setSelected(nasCfg.isDeleteLocalAfterUpload());
        nasDeleteLocalCheck.setDisable(!nasCfg.isAutoUploadAfterDownload());
        nasAutoUploadCheck.setOnAction(e -> nasDeleteLocalCheck.setDisable(!nasAutoUploadCheck.isSelected()));
        FlowPane autoUploadRow = createInlineFlow();
        autoUploadRow.getChildren().addAll(nasAutoUploadCheck, nasDeleteLocalCheck);
        addRow(nasGrid, r++, I18n.t("settings.nas.auto_upload_label"), autoUploadRow);

        nasConflictCombo = new ComboBox<>(FXCollections.observableArrayList(
                I18n.t("settings.nas.conflict_rename"),
                I18n.t("settings.nas.conflict_overwrite"),
                I18n.t("settings.nas.conflict_skip")
        ));
        nasConflictCombo.getStyleClass().add("dark-combo");
        nasConflictCombo.setPrefWidth(215);
        nasConflictCombo.getSelectionModel().select(conflictToIndex(nasCfg.getConflictPolicy()));

        nasStagingModeCombo = new ComboBox<>(FXCollections.observableArrayList(
                I18n.t("settings.nas.staging_auto"),
                I18n.t("settings.nas.staging_always"),
                I18n.t("settings.nas.staging_disabled")
        ));
        nasStagingModeCombo.getStyleClass().add("dark-combo");
        nasStagingModeCombo.setPrefWidth(235);
        nasStagingModeCombo.getSelectionModel().select(stagingToIndex(nasCfg.getStagingMode()));

        FlowPane nasPolicyRow = createInlineFlow();
        nasPolicyRow.getChildren().addAll(
                mutedLabel(I18n.t("settings.nas.conflict_prefix")), nasConflictCombo,
                mutedLabel(I18n.t("settings.nas.staging_prefix")), nasStagingModeCombo);
        addRow(nasGrid, r++, I18n.t("settings.nas.policy_label"), nasPolicyRow);

        nasStagingDirField = Theme.createDarkTextField(I18n.t("settings.nas.staging_dir_placeholder"));
        nasStagingDirField.setText(nasCfg.getLocalStagingDir());
        Button browseStagingBtn = Theme.secondaryButton(I18n.t("common.browse"));
        browseStagingBtn.setOnAction(e -> chooseDirectory(nasStagingDirField));
        addRow(nasGrid, r++, I18n.t("settings.nas.staging_dir_label"), withTrailingBtn(nasStagingDirField, browseStagingBtn));

        nasEncrypted143Check = new CheckBox(I18n.t("settings.nas.enc_check"));
        nasEncrypted143Check.setSelected(nasCfg.isSynologyEncryptedMode());
        addRow(nasGrid, r++, I18n.t("settings.nas.enc_label"), nasEncrypted143Check);

        nasAutoRouteCheck = new CheckBox(I18n.t("settings.nas.route_check"));
        nasAutoRouteCheck.setSelected(nasCfg.isAutoRouteByFileType());
        String initialRulesText = nasCfg.getRoutingRules().isEmpty()
                ? NasRoutingRule.formatRulesText(NasRoutingRule.defaultRules())
                : NasRoutingRule.formatRulesText(nasCfg.getRoutingRules());
        nasRoutingRulesArea = new TextArea(initialRulesText);
        nasRoutingRulesArea.setPrefRowCount(3);
        nasRoutingRulesArea.setMaxHeight(78);
        nasRoutingRulesArea.getStyleClass().add("mono-text");
        nasRoutingRulesArea.setStyle("-fx-control-inner-background: #0E131B; -fx-border-color: #293345; -fx-border-radius: 8px;");
        VBox routeBox = new VBox(6, nasAutoRouteCheck, nasRoutingRulesArea);
        addRow(nasGrid, r++, I18n.t("settings.nas.route_label"), routeBox);

        nasMediaTypeCombo = new ComboBox<>(FXCollections.observableArrayList(
                I18n.t("settings.nas.media_none"),
                "Jellyfin",
                "Emby",
                "Plex"
        ));
        nasMediaTypeCombo.getStyleClass().add("dark-combo");
        nasMediaTypeCombo.setPrefWidth(130);
        nasMediaTypeCombo.getSelectionModel().select(mediaTypeToIndex(nasCfg.getMediaServerType()));

        nasMediaUrlField = Theme.createDarkTextField(I18n.t("settings.nas.media_url_placeholder"));
        nasMediaUrlField.setText(nasCfg.getMediaServerUrl());
        nasMediaUrlField.setPrefWidth(210);

        nasMediaTokenField = new PasswordField();
        nasMediaTokenField.getStyleClass().add("dark-field");
        nasMediaTokenField.setPromptText(I18n.t("settings.nas.media_token_placeholder"));
        nasMediaTokenField.setPrefWidth(165);

        Button testMediaBtn = Theme.secondaryButton(I18n.t("settings.nas.media_test"));
        testMediaBtn.setOnAction(e -> testMediaLibraryRefresh());

        nasMediaStatusLabel = new Label("");
        nasMediaStatusLabel.getStyleClass().add("muted-label");
        nasMediaStatusLabel.setWrapText(true);

        FlowPane mediaRow = createInlineFlow();
        mediaRow.getChildren().addAll(nasMediaTypeCombo, nasMediaUrlField, nasMediaTokenField, testMediaBtn);
        VBox mediaBox = new VBox(5, mediaRow, nasMediaStatusLabel);
        addRow(nasGrid, r++, I18n.t("settings.nas.media_label"), mediaBox);

        content.getChildren().add(createSectionCard(I18n.t("settings.card.nas"), nasGrid));

        // --- Card 6: Bilibili Account ---
        HBox biliBody = new HBox(12);
        biliBody.setAlignment(Pos.CENTER_LEFT);

        biliStatusLabel = new Label();
        biliStatusLabel.setGraphicTextGap(8);
        biliStatusLabel.setMaxWidth(Double.MAX_VALUE);
        HBox.setHgrow(biliStatusLabel, Priority.ALWAYS);
        refreshBilibiliStatus();

        Button qrBtn = Theme.secondaryButton(I18n.t("settings.bili.qr_btn"));
        qrBtn.setOnAction(e -> openBilibiliQr());

        Button logoutBtn = Theme.dangerGhostButton(I18n.t("settings.bili.logout_btn"));
        logoutBtn.setOnAction(e -> {
            BilibiliSessionStore.clearSavedCookies();
            refreshBilibiliStatus();
            if (onSavedCallback != null) {
                onSavedCallback.run();
            }
        });

        biliBody.getChildren().addAll(biliStatusLabel, qrBtn, logoutBtn);
        content.getChildren().add(createSectionCard(I18n.t("settings.card.bili"), biliBody));

        // --- Card 7: Application & Updates ---
        GridPane updateGrid = createFormGrid();
        r = 0;

        Label versionLabel = new Label(I18n.t("settings.updates.version_value", CliParser.APP_VERSION));
        versionLabel.getStyleClass().add("mono-text");
        versionLabel.setTextFill(Theme.TEXT_PRIMARY);
        addRow(updateGrid, r++, I18n.t("settings.updates.version_label"), versionLabel);

        autoCheckUpdatesCheck = new CheckBox(I18n.t("settings.updates.auto_check"));
        autoCheckUpdatesCheck.setSelected(config.isAutoCheckUpdates());
        addRow(updateGrid, r++, I18n.t("settings.updates.auto_label"), autoCheckUpdatesCheck);

        checkUpdateBtn = Theme.secondaryButton(I18n.t("settings.updates.check_btn"));
        checkUpdateBtn.setOnAction(e -> triggerManualUpdateCheck());

        Button openReleasesBtn = Theme.ghostButton(I18n.t("settings.updates.open_releases"));
        openReleasesBtn.setOnAction(e -> Theme.openUrlInBrowser(UpdateChecker.RELEASES_PAGE_URL));

        updateStatusLabel = new Label("");
        updateStatusLabel.getStyleClass().add("muted-label");
        updateStatusLabel.setWrapText(true);
        HBox.setHgrow(updateStatusLabel, Priority.ALWAYS);

        FlowPane updateActionRow = new FlowPane(10, 8, checkUpdateBtn, openReleasesBtn, updateStatusLabel);
        updateActionRow.setAlignment(Pos.CENTER_LEFT);
        addRow(updateGrid, r++, I18n.t("settings.updates.action_label"), updateActionRow);

        content.getChildren().add(createSectionCard(I18n.t("settings.card.updates"), updateGrid));

        // --- Card 8: Media Extras & Optional Engines (yt-dlp / FFmpeg) ---
        GridPane mediaGrid = createFormGrid();
        r = 0;

        downloadSubtitlesCheck = new CheckBox(I18n.t("settings.media.subtitles"));
        downloadSubtitlesCheck.setSelected(config.isDownloadSubtitles());
        downloadDanmakuCheck = new CheckBox(I18n.t("settings.media.danmaku"));
        downloadDanmakuCheck.setSelected(config.isDownloadDanmaku());
        downloadThumbnailCheck = new CheckBox(I18n.t("settings.media.thumbnail"));
        downloadThumbnailCheck.setSelected(config.isDownloadThumbnail());
        autoYtDlpFallbackCheck = new CheckBox(I18n.t("settings.media.ytdlp_fallback"));
        autoYtDlpFallbackCheck.setSelected(config.isAutoYtDlpFallback());
        VBox mediaChecks = new VBox(6,
                downloadSubtitlesCheck, downloadDanmakuCheck, downloadThumbnailCheck, autoYtDlpFallbackCheck);
        addRow(mediaGrid, r++, I18n.t("settings.media.extras_label"), mediaChecks);

        installYtDlpBtn = Theme.secondaryButton(I18n.t("settings.tools.install_ytdlp"));
        installYtDlpBtn.setOnAction(e -> installManagedYtDlp());

        installFfmpegBtn = Theme.secondaryButton(I18n.t("settings.tools.install_ffmpeg"));
        installFfmpegBtn.setOnAction(e -> installManagedFfmpeg());

        toolsStatusLabel = new Label("");
        toolsStatusLabel.getStyleClass().add("muted-label");
        toolsStatusLabel.setWrapText(true);
        refreshToolsStatusLabel();

        FlowPane toolsRow = new FlowPane(10, 8, installYtDlpBtn, installFfmpegBtn, toolsStatusLabel);
        toolsRow.setAlignment(Pos.CENTER_LEFT);
        addRow(mediaGrid, r++, I18n.t("settings.tools.label"), toolsRow);

        content.getChildren().add(createSectionCard(I18n.t("settings.card.media_tools"), mediaGrid));

        // --- Card 9: Browser Extension & Local RPC ---
        GridPane rpcGrid = createFormGrid();
        r = 0;

        rpcEnabledCheck = new CheckBox(I18n.t("settings.rpc.enable_check"));
        rpcEnabledCheck.setSelected(config.isRpcEnabled());
        rpcPortSpinner = createIntSpinner(1024, 65535, config.getRpcPort(), 96);
        FlowPane rpcTopRow = createInlineFlow();
        rpcTopRow.getChildren().addAll(rpcEnabledCheck, mutedLabel(I18n.t("settings.rpc.port_label")), rpcPortSpinner);
        addRow(rpcGrid, r++, I18n.t("settings.rpc.enable_label"), rpcTopRow);

        Button copyRpcTokenBtn = Theme.secondaryButton(I18n.t("settings.rpc.copy_token"));
        copyRpcTokenBtn.setOnAction(e -> copyOrResetRpcToken(false));

        Button resetRpcTokenBtn = Theme.ghostButton(I18n.t("settings.rpc.reset_token"));
        resetRpcTokenBtn.setOnAction(e -> copyOrResetRpcToken(true));

        rpcStatusLabel = new Label("");
        rpcStatusLabel.getStyleClass().add("muted-label");
        rpcStatusLabel.setWrapText(true);
        refreshRpcStatusLabel();

        FlowPane rpcActionRow = new FlowPane(10, 8, copyRpcTokenBtn, resetRpcTokenBtn, rpcStatusLabel);
        rpcActionRow.setAlignment(Pos.CENTER_LEFT);
        addRow(rpcGrid, r++, I18n.t("settings.rpc.token_label"), rpcActionRow);

        content.getChildren().add(createSectionCard(I18n.t("settings.card.rpc"), rpcGrid));

        // --- Card 10: Scheduled Downloads & Speed Windows ---
        DownloadScheduler.ScheduleConfig schedCfg = config.getSchedule();
        GridPane schedGrid = createFormGrid();
        r = 0;

        schedulerEnabledCheck = new CheckBox(I18n.t("settings.sched.enable_check"));
        schedulerEnabledCheck.setSelected(schedCfg.isEnabled());
        schedulerStatusLabel = new Label("");
        schedulerStatusLabel.getStyleClass().add("muted-label");
        schedulerStatusLabel.setWrapText(true);
        FlowPane schedTopRow = createInlineFlow();
        schedTopRow.getChildren().addAll(schedulerEnabledCheck, schedulerStatusLabel);
        addRow(schedGrid, r++, I18n.t("settings.sched.enable_label"), schedTopRow);

        schedulerStartField = Theme.createDarkTextField("08:00");
        schedulerStartField.setText(schedCfg.getQuietStart());
        schedulerStartField.setPrefWidth(88);
        schedulerEndField = Theme.createDarkTextField("23:59");
        schedulerEndField.setText(schedCfg.getQuietEnd());
        schedulerEndField.setPrefWidth(88);
        schedulerActionCombo = new ComboBox<>(FXCollections.observableArrayList(
                I18n.t("settings.sched.action_snail"),
                I18n.t("settings.sched.action_pause")
        ));
        schedulerActionCombo.getStyleClass().add("dark-combo");
        schedulerActionCombo.setPrefWidth(210);
        schedulerActionCombo.getSelectionModel().select(
                schedCfg.getQuietAction() == DownloadScheduler.QuietAction.PAUSE_ALL ? 1 : 0);
        FlowPane schedWindowRow = createInlineFlow();
        schedWindowRow.getChildren().addAll(
                mutedLabel(I18n.t("settings.sched.from")), schedulerStartField,
                mutedLabel(I18n.t("settings.sched.to")), schedulerEndField,
                mutedLabel(I18n.t("settings.sched.action")), schedulerActionCombo);
        addRow(schedGrid, r++, I18n.t("settings.sched.window_label"), schedWindowRow);

        schedulerAutoResumeCheck = new CheckBox(I18n.t("settings.sched.auto_resume"));
        schedulerAutoResumeCheck.setSelected(schedCfg.isAutoResumeOffPeak());
        addRow(schedGrid, r++, I18n.t("settings.sched.offpeak_label"), schedulerAutoResumeCheck);

        String[] dayKeys = {
                "settings.sched.day.mon", "settings.sched.day.tue", "settings.sched.day.wed",
                "settings.sched.day.thu", "settings.sched.day.fri", "settings.sched.day.sat",
                "settings.sched.day.sun"
        };
        java.util.Set<java.time.DayOfWeek> activeDays = schedCfg.resolveActiveDaySet();
        java.time.DayOfWeek[] allDays = java.time.DayOfWeek.values();
        FlowPane daysRow = createInlineFlow();
        for (int i = 0; i < 7; i++) {
            schedulerDayChecks[i] = new CheckBox(I18n.t(dayKeys[i]));
            schedulerDayChecks[i].setSelected(activeDays.contains(allDays[i]));
            daysRow.getChildren().add(schedulerDayChecks[i]);
        }
        addRow(schedGrid, r++, I18n.t("settings.sched.days_label"), daysRow);
        refreshSchedulerStatusLabel();

        content.getChildren().add(createSectionCard(I18n.t("settings.card.scheduler"), schedGrid));

        ScrollPane scroll = new ScrollPane(content);
        scroll.getStyleClass().add("clean-scroll");
        scroll.setFitToWidth(true);
        scroll.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
        VBox.setVgrow(scroll, Priority.ALWAYS);

        getChildren().addAll(header, scroll);
    }

    private Window ownerWindow() {
        return getScene() != null ? getScene().getWindow() : null;
    }

    public void syncFromConfig() {
        selectLanguageMode(config.getLanguageMode());
        outputDirField.setText(config.getOutputDir());
        threadsSpinner.getValueFactory().setValue(config.getThreads());
        concurrentSpinner.getValueFactory().setValue(config.getMaxConcurrentTasks());
        overwriteCheck.setSelected(config.isOverwrite());
        minimizeToTrayCheck.setSelected(config.isMinimizeToTrayOnClose());
        desktopNotifyCheck.setSelected(config.isDesktopNotificationsEnabled());
        clipboardMonitorCheck.setSelected(config.isClipboardMonitorEnabled());
        autoCategorizeLocalCheck.setSelected(config.isAutoCategorizeLocalFiles());
        localCategoryRulesArea.setText(config.getLocalCategoryRules());
        selectProxyMode(config.getProxyMode());
        proxyUrlField.setText(config.getManualProxyUrl());
        proxyUrlField.setDisable(proxyModeCombo.getSelectionModel().getSelectedIndex() != 1);
        cookiesField.setText(config.getCookiesPath());
        ffmpegField.setText(config.getFfmpegPath());
        directRateLimitField.setText(formatRateLimitForField(config.getDirectMaxDownBytesPerSec()));
        blockPrivateNetCheck.setSelected(config.isBlockPrivateNet());

        BtConfig bt = config.getBt();
        btPortSpinner.getValueFactory().setValue(bt.getListenPort());
        btDhtCheck.setSelected(bt.isEnableDht());
        btLsdCheck.setSelected(bt.isEnableLsd());
        btMaxDownSpinner.getValueFactory().setValue(bt.getMaxDownloadRateKBps());
        btMaxUpSpinner.getValueFactory().setValue(bt.getMaxUploadRateKBps());
        btUploadSlotsSpinner.getValueFactory().setValue(bt.getMaxUploadSlots());
        btMaxConnsSpinner.getValueFactory().setValue(bt.getMaxConnections());
        btDiskQueueMbSpinner.getValueFactory().setValue(bt.getMaxQueuedDiskBytesMB());
        btDiskThreadsSpinner.getValueFactory().setValue(bt.getDiskIoThreads());
        btSparseCheck.setSelected(bt.isSparseAllocation());
        btOsCacheCheck.setSelected(bt.isEnableOsCache());
        btSeedCheck.setSelected(bt.isSeedAfterComplete());
        btSeedRatioSpinner.getValueFactory().setValue(bt.getSeedRatioLimit());
        btSeedRatioSpinner.setDisable(!bt.isSeedAfterComplete());
        btProxyField.setText(bt.getBtProxyUrl());
        btDefaultTrackersCheck.setSelected(bt.isUseDefaultTrackers());
        btExtraTrackersArea.setText(bt.getExtraTrackers());
        btAutoUpdateTrackersCheck.setSelected(bt.isAutoUpdateTrackers());
        btTrackerUrlsArea.setText(bt.getTrackerListUrls());
        refreshBtTrackerStatusLabel();

        NasConfig nas = config.getNas();
        nasProfileNameField.setText(nas.getProfileName());
        refreshNasProfileCombo();
        nasEnabledCheck.setSelected(nas.isEnabled());
        nasProtocolCombo.getSelectionModel().select(protocolToIndex(nas.getProtocol()));
        nasHostField.setText(nas.getHost());
        nasHttpsCheck.setSelected(nas.isUseHttps());
        nasPortSpinner.getValueFactory().setValue(nas.getProtocol() == NasConfig.NasProtocol.WEBDAV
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
        nasDeleteLocalCheck.setDisable(!nas.isAutoUploadAfterDownload());
        nasConflictCombo.getSelectionModel().select(conflictToIndex(nas.getConflictPolicy()));
        nasStagingModeCombo.getSelectionModel().select(stagingToIndex(nas.getStagingMode()));
        nasStagingDirField.setText(nas.getLocalStagingDir());
        nasEncrypted143Check.setSelected(nas.isSynologyEncryptedMode());
        nasAutoRouteCheck.setSelected(nas.isAutoRouteByFileType());
        nasRoutingRulesArea.setText(nas.getRoutingRules().isEmpty()
                ? NasRoutingRule.formatRulesText(NasRoutingRule.defaultRules())
                : NasRoutingRule.formatRulesText(nas.getRoutingRules()));
        nasMediaTypeCombo.getSelectionModel().select(mediaTypeToIndex(nas.getMediaServerType()));
        nasMediaUrlField.setText(nas.getMediaServerUrl());
        nasMediaTokenField.setText("");
        autoCheckUpdatesCheck.setSelected(config.isAutoCheckUpdates());
        downloadSubtitlesCheck.setSelected(config.isDownloadSubtitles());
        downloadDanmakuCheck.setSelected(config.isDownloadDanmaku());
        downloadThumbnailCheck.setSelected(config.isDownloadThumbnail());
        autoYtDlpFallbackCheck.setSelected(config.isAutoYtDlpFallback());
        refreshToolsStatusLabel();
        rpcEnabledCheck.setSelected(config.isRpcEnabled());
        rpcPortSpinner.getValueFactory().setValue(config.getRpcPort());
        refreshRpcStatusLabel();

        DownloadScheduler.ScheduleConfig sched = config.getSchedule();
        schedulerEnabledCheck.setSelected(sched.isEnabled());
        schedulerStartField.setText(sched.getQuietStart());
        schedulerEndField.setText(sched.getQuietEnd());
        schedulerActionCombo.getSelectionModel().select(
                sched.getQuietAction() == DownloadScheduler.QuietAction.PAUSE_ALL ? 1 : 0);
        schedulerAutoResumeCheck.setSelected(sched.isAutoResumeOffPeak());
        java.util.Set<java.time.DayOfWeek> days = sched.resolveActiveDaySet();
        java.time.DayOfWeek[] allDays = java.time.DayOfWeek.values();
        for (int i = 0; i < 7; i++) {
            schedulerDayChecks[i].setSelected(days.contains(allDays[i]));
        }
        refreshSchedulerStatusLabel();

        refreshBilibiliStatus();
    }

    public void refreshBilibiliStatus() {
        boolean loggedIn = BilibiliSessionStore.loadSavedCookieHeader() != null;
        if (loggedIn) {
            biliStatusLabel.setGraphic(Icons.dot(9, Theme.ACCENT_GREEN));
            biliStatusLabel.setTextFill(Theme.PILL_GREEN_FG);
            biliStatusLabel.setText(I18n.t("settings.bili.logged_in"));
        } else {
            biliStatusLabel.setGraphic(Icons.dot(9, Theme.TEXT_MUTED));
            biliStatusLabel.setTextFill(Theme.TEXT_SECONDARY);
            biliStatusLabel.setText(I18n.t("settings.bili.logged_out"));
        }
    }

    private void triggerManualUpdateCheck() {
        checkUpdateBtn.setDisable(true);
        updateStatusLabel.setTextFill(Theme.TEXT_SECONDARY);
        updateStatusLabel.setText(I18n.t("settings.updates.checking"));

        Thread t = new Thread(() -> {
            try {
                UpdateChecker checker = new UpdateChecker(config.resolveProxyConfig());
                UpdateInfo info = checker.checkLatest(CliParser.APP_VERSION);
                Platform.runLater(() -> {
                    checkUpdateBtn.setDisable(false);
                    if (info.isUpdateAvailable()) {
                        updateStatusLabel.setTextFill(Theme.PILL_GREEN_FG);
                        updateStatusLabel.setText(I18n.t("settings.updates.found", info.getLatestVersion()));
                        if (onUpdateFound != null) {
                            onUpdateFound.accept(info);
                        }
                    } else if (info.isNoReleasePublished()) {
                        updateStatusLabel.setTextFill(Theme.TEXT_SECONDARY);
                        updateStatusLabel.setText(I18n.t("settings.updates.no_release", info.getCurrentVersion()));
                    } else {
                        updateStatusLabel.setTextFill(Theme.PILL_GREEN_FG);
                        updateStatusLabel.setText(I18n.t("settings.updates.up_to_date", info.getCurrentVersion()));
                    }
                });
            } catch (Exception ex) {
                String msg = ex.getMessage() != null ? ex.getMessage() : ex.getClass().getSimpleName();
                Platform.runLater(() -> {
                    checkUpdateBtn.setDisable(false);
                    updateStatusLabel.setTextFill(Theme.ACCENT_AMBER);
                    updateStatusLabel.setText(I18n.t("settings.updates.fail", msg));
                });
            }
        }, "ytdl-manual-update-check");
        t.setDaemon(true);
        t.start();
    }

    private void refreshToolsStatusLabel() {
        boolean hasYtDlp = ExternalToolsManager.resolveYtDlpExecutable() != null;
        boolean hasFfmpeg = ExternalToolsManager.resolveFfmpegExecutable(config.getFfmpegPath()) != null;
        String ytStr = hasYtDlp ? I18n.t("settings.tools.installed") : I18n.t("settings.tools.not_installed");
        String ffStr = hasFfmpeg ? I18n.t("settings.tools.installed") : I18n.t("settings.tools.not_installed");
        toolsStatusLabel.setTextFill((hasYtDlp && hasFfmpeg) ? Theme.PILL_GREEN_FG : Theme.TEXT_SECONDARY);
        toolsStatusLabel.setText(I18n.t("settings.tools.status", ytStr, ffStr));
    }

    private void installManagedYtDlp() {
        installYtDlpBtn.setDisable(true);
        toolsStatusLabel.setTextFill(Theme.PILL_BLUE_FG);
        toolsStatusLabel.setText(I18n.t("settings.tools.downloading", "yt-dlp", "0 B"));
        Thread t = new Thread(() -> {
            try {
                ExternalToolsManager mgr = new ExternalToolsManager(config.resolveProxyConfig());
                mgr.installOrUpdateYtDlp((done, total) -> Platform.runLater(() ->
                        toolsStatusLabel.setText(I18n.t("settings.tools.downloading", "yt-dlp",
                                FormatUtils.formatBytes(done)))));
                Platform.runLater(() -> {
                    installYtDlpBtn.setDisable(false);
                    refreshToolsStatusLabel();
                    if (onSavedCallback != null) {
                        onSavedCallback.run();
                    }
                });
            } catch (Exception ex) {
                String msg = ex.getMessage() != null ? ex.getMessage() : ex.getClass().getSimpleName();
                Platform.runLater(() -> {
                    installYtDlpBtn.setDisable(false);
                    toolsStatusLabel.setTextFill(Theme.ACCENT_RED);
                    toolsStatusLabel.setText(I18n.t("settings.tools.fail", "yt-dlp", msg));
                });
            }
        }, "ytdl-install-ytdlp");
        t.setDaemon(true);
        t.start();
    }

    private void installManagedFfmpeg() {
        installFfmpegBtn.setDisable(true);
        toolsStatusLabel.setTextFill(Theme.PILL_BLUE_FG);
        toolsStatusLabel.setText(I18n.t("settings.tools.downloading", "FFmpeg", "0 B"));
        Thread t = new Thread(() -> {
            try {
                ExternalToolsManager mgr = new ExternalToolsManager(config.resolveProxyConfig());
                mgr.installOrUpdateFfmpegWindows((done, total) -> Platform.runLater(() ->
                        toolsStatusLabel.setText(I18n.t("settings.tools.downloading", "FFmpeg",
                                FormatUtils.formatBytes(done)))));
                Platform.runLater(() -> {
                    installFfmpegBtn.setDisable(false);
                    refreshToolsStatusLabel();
                    if (onSavedCallback != null) {
                        onSavedCallback.run();
                    }
                });
            } catch (Exception ex) {
                String msg = ex.getMessage() != null ? ex.getMessage() : ex.getClass().getSimpleName();
                Platform.runLater(() -> {
                    installFfmpegBtn.setDisable(false);
                    toolsStatusLabel.setTextFill(Theme.ACCENT_RED);
                    toolsStatusLabel.setText(I18n.t("settings.tools.fail", "FFmpeg", msg));
                });
            }
        }, "ytdl-install-ffmpeg");
        t.setDaemon(true);
        t.start();
    }

    private void refreshRpcStatusLabel() {
        if (config.isRpcEnabled()) {
            rpcStatusLabel.setTextFill(Theme.PILL_GREEN_FG);
            rpcStatusLabel.setText(I18n.t("settings.rpc.status_on", config.getRpcPort()));
        } else {
            rpcStatusLabel.setTextFill(Theme.TEXT_SECONDARY);
            rpcStatusLabel.setText(I18n.t("settings.rpc.status_off"));
        }
    }

    private void refreshBtTrackerStatusLabel() {
        int cachedCount = TrackerListUpdater.loadDefaultCachedTrackers().size();
        long updatedMs = config.getBt().getLastTrackersUpdatedEpochMs();
        if (cachedCount > 0 && updatedMs > 0L) {
            String dateStr = java.time.Instant.ofEpochMilli(updatedMs)
                    .atZone(java.time.ZoneId.systemDefault())
                    .toLocalDate()
                    .toString();
            btTrackerStatusLabel.setTextFill(Theme.PILL_GREEN_FG);
            btTrackerStatusLabel.setText(I18n.t("settings.bt.trackers_status_cached", cachedCount, dateStr));
        } else {
            btTrackerStatusLabel.setTextFill(Theme.TEXT_SECONDARY);
            btTrackerStatusLabel.setText(I18n.t("settings.bt.trackers_status_builtin",
                    BtConfig.DEFAULT_PUBLIC_TRACKERS.size()));
        }
    }

    private void triggerBtTrackerUpdate() {
        btUpdateTrackersBtn.setDisable(true);
        btTrackerStatusLabel.setTextFill(Theme.PILL_BLUE_FG);
        btTrackerStatusLabel.setText(I18n.t("settings.bt.trackers_updating"));
        final String urlsText = btTrackerUrlsArea.getText();

        Thread t = new Thread(() -> {
            try {
                TrackerListUpdater updater = new TrackerListUpdater(config.resolveProxyConfig());
                TrackerListUpdater.UpdateResult res = updater.updateDefaultCache(urlsText);
                config.getBt().setTrackerListUrls(urlsText);
                config.getBt().setLastTrackersUpdatedEpochMs(res.getUpdatedAtEpochMs());
                config.save();
                Platform.runLater(() -> {
                    btUpdateTrackersBtn.setDisable(false);
                    btTrackerStatusLabel.setTextFill(Theme.PILL_GREEN_FG);
                    btTrackerStatusLabel.setText(I18n.t("settings.bt.trackers_updated_ok", res.getTrackers().size()));
                });
            } catch (Exception ex) {
                String msg = ex.getMessage() != null ? ex.getMessage() : ex.getClass().getSimpleName();
                Platform.runLater(() -> {
                    btUpdateTrackersBtn.setDisable(false);
                    btTrackerStatusLabel.setTextFill(Theme.ACCENT_RED);
                    btTrackerStatusLabel.setText(I18n.t("settings.bt.trackers_update_fail", msg));
                });
            }
        }, "ytdl-manual-bt-tracker-update");
        t.setDaemon(true);
        t.start();
    }

    private void refreshSchedulerStatusLabel() {
        DownloadScheduler.ScheduleConfig sched = config.getSchedule();
        if (!sched.isEnabled()) {
            schedulerStatusLabel.setTextFill(Theme.TEXT_SECONDARY);
            schedulerStatusLabel.setText(I18n.t("settings.sched.status_off"));
            return;
        }
        DownloadScheduler.ScheduleMode mode = DownloadScheduler.evaluate(java.time.LocalDateTime.now(), sched);
        if (mode == DownloadScheduler.ScheduleMode.QUIET_SNAIL) {
            schedulerStatusLabel.setTextFill(Theme.ACCENT_AMBER);
            schedulerStatusLabel.setText(I18n.t("settings.sched.status_quiet_snail"));
        } else if (mode == DownloadScheduler.ScheduleMode.QUIET_PAUSE) {
            schedulerStatusLabel.setTextFill(Theme.ACCENT_AMBER);
            schedulerStatusLabel.setText(I18n.t("settings.sched.status_quiet_pause"));
        } else {
            schedulerStatusLabel.setTextFill(Theme.PILL_GREEN_FG);
            schedulerStatusLabel.setText(I18n.t("settings.sched.status_offpeak"));
        }
    }

    private void copyOrResetRpcToken(boolean regenerate) {
        try {
            com.ytdl.nas.security.NasSecretStore store = taskManager.getNasFileService().getSecretStore();
            String plain = null;
            if (!regenerate && config.getEncryptedRpcToken() != null && !config.getEncryptedRpcToken().isEmpty()) {
                try {
                    plain = store.decrypt(config.getEncryptedRpcToken());
                } catch (Exception ignored) {
                }
            }
            if (plain == null || plain.trim().isEmpty()) {
                plain = LocalRpcServer.generateToken();
                config.setEncryptedRpcToken(store.encrypt(plain));
                config.save();
            }
            javafx.scene.input.ClipboardContent cc = new javafx.scene.input.ClipboardContent();
            cc.putString(plain);
            javafx.scene.input.Clipboard.getSystemClipboard().setContent(cc);
            rpcStatusLabel.setTextFill(Theme.PILL_GREEN_FG);
            rpcStatusLabel.setText(regenerate
                    ? I18n.t("settings.rpc.token_reset_ok")
                    : I18n.t("settings.rpc.token_copied"));
            if (regenerate && onSavedCallback != null) {
                onSavedCallback.run();
            }
        } catch (Exception ex) {
            rpcStatusLabel.setTextFill(Theme.ACCENT_RED);
            rpcStatusLabel.setText(I18n.t("settings.rpc.token_fail", ex.getMessage()));
        }
    }

    private static int mediaTypeToIndex(MediaLibraryNotifier.ServerType type) {
        if (type == MediaLibraryNotifier.ServerType.JELLYFIN) return 1;
        if (type == MediaLibraryNotifier.ServerType.EMBY) return 2;
        if (type == MediaLibraryNotifier.ServerType.PLEX) return 3;
        return 0;
    }

    private static MediaLibraryNotifier.ServerType indexToMediaType(int idx) {
        if (idx == 1) return MediaLibraryNotifier.ServerType.JELLYFIN;
        if (idx == 2) return MediaLibraryNotifier.ServerType.EMBY;
        if (idx == 3) return MediaLibraryNotifier.ServerType.PLEX;
        return MediaLibraryNotifier.ServerType.NONE;
    }

    private void refreshNasProfileCombo() {
        if (nasProfileCombo == null) {
            return;
        }
        java.util.List<String> names = new java.util.ArrayList<>();
        for (NasConfig p : config.getNasProfiles()) {
            if (p != null && !names.contains(p.getProfileName())) {
                names.add(p.getProfileName());
            }
        }
        String activeName = config.getNas().getProfileName();
        if (!names.contains(activeName)) {
            names.add(0, activeName);
        }
        nasProfileCombo.setItems(FXCollections.observableArrayList(names));
        nasProfileCombo.getSelectionModel().select(activeName);
    }

    private void saveCurrentAsNasProfile() {
        String name = nasProfileNameField.getText().trim();
        if (name.isEmpty()) {
            return;
        }
        onSave();
    }

    private void deleteSelectedNasProfile() {
        String picked = nasProfileCombo.getSelectionModel().getSelectedItem();
        if (picked != null && config.deleteNasProfile(picked)) {
            config.save();
            refreshNasProfileCombo();
        }
    }

    private void testMediaLibraryRefresh() {
        MediaLibraryNotifier.ServerType type = indexToMediaType(nasMediaTypeCombo.getSelectionModel().getSelectedIndex());
        if (type == MediaLibraryNotifier.ServerType.NONE) {
            nasMediaStatusLabel.setTextFill(Theme.TEXT_SECONDARY);
            nasMediaStatusLabel.setText(I18n.t("settings.nas.media_disabled"));
            return;
        }
        NasConfig tempCfg = config.getNas().copy();
        tempCfg.setMediaServerType(type);
        tempCfg.setMediaServerUrl(nasMediaUrlField.getText().trim());
        String tokenOverride = nasMediaTokenField.getText() != null ? nasMediaTokenField.getText().trim() : "";
        nasMediaStatusLabel.setTextFill(Theme.PILL_BLUE_FG);
        nasMediaStatusLabel.setText(I18n.t("settings.nas.media_testing"));

        Thread t = new Thread(() -> {
            try {
                taskManager.getNasFileService().notifyMediaLibraryIfConfigured(tempCfg,
                        tokenOverride.isEmpty() ? null : tokenOverride);
                Platform.runLater(() -> {
                    nasMediaStatusLabel.setTextFill(Theme.PILL_GREEN_FG);
                    nasMediaStatusLabel.setText(I18n.t("settings.nas.media_ok", type.name()));
                });
            } catch (Exception ex) {
                String msg = ex.getMessage() != null ? ex.getMessage() : ex.getClass().getSimpleName();
                Platform.runLater(() -> {
                    nasMediaStatusLabel.setTextFill(Theme.ACCENT_RED);
                    nasMediaStatusLabel.setText(I18n.t("settings.nas.media_fail", msg));
                });
            }
        }, "ytdl-media-lib-test");
        t.setDaemon(true);
        t.start();
    }

    private void openBilibiliQr() {
        try {
            DownloadService svc = taskManager.createService();
            BilibiliQrDialog dlg = new BilibiliQrDialog(ownerWindow(), svc);
            dlg.showAndWait();
            refreshBilibiliStatus();
            if (onSavedCallback != null) {
                onSavedCallback.run();
            }
        } catch (Exception ex) {
            Theme.showError(ownerWindow(), I18n.t("common.error"), I18n.t("settings.bili.qr_fail", ex.getMessage()));
        }
    }

    private void onSave() {
        String outDir = outputDirField.getText().trim();
        if (outDir.isEmpty()) {
            Theme.showWarning(ownerWindow(), I18n.t("common.tip"), I18n.t("settings.err.dir_empty"));
            return;
        }
        int modeIdx = proxyModeCombo.getSelectionModel().getSelectedIndex();
        GuiConfig.ProxyMode mode = modeIdx == 1 ? GuiConfig.ProxyMode.MANUAL
                : (modeIdx == 2 ? GuiConfig.ProxyMode.DIRECT : GuiConfig.ProxyMode.AUTO);
        if (mode == GuiConfig.ProxyMode.MANUAL && proxyUrlField.getText().trim().isEmpty()) {
            Theme.showWarning(ownerWindow(), I18n.t("common.tip"), I18n.t("settings.err.proxy_empty"));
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
                Theme.showError(ownerWindow(), I18n.t("settings.err.config_title"),
                        I18n.t("settings.err.rate_invalid", ex.getMessage()));
                return;
            }
        }

        if (schedulerEnabledCheck.isSelected()
                && (!DownloadScheduler.isValidTimeString(schedulerStartField.getText())
                || !DownloadScheduler.isValidTimeString(schedulerEndField.getText()))) {
            Theme.showError(ownerWindow(), I18n.t("settings.err.config_title"),
                    I18n.t("settings.sched.err_time"));
            return;
        }

        GuiConfig.LanguageMode prevLang = config.getLanguageMode();
        GuiConfig.LanguageMode nextLang = indexToLanguageMode(languageCombo.getSelectionModel().getSelectedIndex());
        config.setLanguageMode(nextLang);
        config.setOutputDir(outDir);
        config.setThreads(getIntSpinnerValue(threadsSpinner));
        config.setMaxConcurrentTasks(getIntSpinnerValue(concurrentSpinner));
        config.setProxyMode(mode);
        config.setManualProxyUrl(proxyUrlField.getText().trim());
        config.setCookiesPath(cookiesField.getText().trim());
        config.setFfmpegPath(ffmpegField.getText().trim());
        config.setOverwrite(overwriteCheck.isSelected());
        config.setMinimizeToTrayOnClose(minimizeToTrayCheck.isSelected());
        config.setDesktopNotificationsEnabled(desktopNotifyCheck.isSelected());
        config.setClipboardMonitorEnabled(clipboardMonitorCheck.isSelected());
        config.setAutoCategorizeLocalFiles(autoCategorizeLocalCheck.isSelected());
        config.setLocalCategoryRules(localCategoryRulesArea.getText().trim().isEmpty()
                ? FileCategoryRouter.DEFAULT_RULES_TEXT : localCategoryRulesArea.getText().trim());
        config.setDirectMaxDownBytesPerSec(directMaxRate);
        config.setBlockPrivateNet(blockPrivateNetCheck.isSelected());
        config.setAutoCheckUpdates(autoCheckUpdatesCheck.isSelected());
        config.setDownloadSubtitles(downloadSubtitlesCheck.isSelected());
        config.setDownloadDanmaku(downloadDanmakuCheck.isSelected());
        config.setDownloadThumbnail(downloadThumbnailCheck.isSelected());
        config.setAutoYtDlpFallback(autoYtDlpFallbackCheck.isSelected());
        config.setRpcEnabled(rpcEnabledCheck.isSelected());
        config.setRpcPort(getIntSpinnerValue(rpcPortSpinner));

        BtConfig bt = config.getBt();
        bt.setListenPort(getIntSpinnerValue(btPortSpinner));
        bt.setEnableDht(btDhtCheck.isSelected());
        bt.setEnableLsd(btLsdCheck.isSelected());
        bt.setMaxDownloadRateKBps(getIntSpinnerValue(btMaxDownSpinner));
        bt.setMaxUploadRateKBps(getIntSpinnerValue(btMaxUpSpinner));
        bt.setMaxUploadSlots(getIntSpinnerValue(btUploadSlotsSpinner));
        bt.setMaxConnections(getIntSpinnerValue(btMaxConnsSpinner));
        bt.setMaxQueuedDiskBytesMB(getIntSpinnerValue(btDiskQueueMbSpinner));
        bt.setDiskIoThreads(getIntSpinnerValue(btDiskThreadsSpinner));
        bt.setSparseAllocation(btSparseCheck.isSelected());
        bt.setEnableOsCache(btOsCacheCheck.isSelected());
        bt.setSeedAfterComplete(btSeedCheck.isSelected());
        bt.setSeedRatioLimit(getDoubleSpinnerValue(btSeedRatioSpinner));
        bt.setBtProxyUrl(btProxyField.getText().trim());
        bt.setUseDefaultTrackers(btDefaultTrackersCheck.isSelected());
        bt.setExtraTrackers(btExtraTrackersArea.getText());
        bt.setAutoUpdateTrackers(btAutoUpdateTrackersCheck.isSelected());
        bt.setTrackerListUrls(btTrackerUrlsArea.getText());
        bt.normalize();

        DownloadScheduler.ScheduleConfig sched = config.getSchedule();
        sched.setEnabled(schedulerEnabledCheck.isSelected());
        sched.setQuietStart(schedulerStartField.getText().trim());
        sched.setQuietEnd(schedulerEndField.getText().trim());
        sched.setQuietAction(schedulerActionCombo.getSelectionModel().getSelectedIndex() == 1
                ? DownloadScheduler.QuietAction.PAUSE_ALL : DownloadScheduler.QuietAction.SNAIL_MODE);
        sched.setAutoResumeOffPeak(schedulerAutoResumeCheck.isSelected());
        java.util.EnumSet<java.time.DayOfWeek> pickedDays = java.util.EnumSet.noneOf(java.time.DayOfWeek.class);
        java.time.DayOfWeek[] allDays = java.time.DayOfWeek.values();
        for (int i = 0; i < 7; i++) {
            if (schedulerDayChecks[i].isSelected()) {
                pickedDays.add(allDays[i]);
            }
        }
        sched.setActiveDays(DownloadScheduler.formatActiveDays(pickedDays));
        sched.normalize();
        refreshSchedulerStatusLabel();

        NasConfig nas = config.getNas();
        nas.setProfileName(nasProfileNameField.getText().trim());
        nas.setEnabled(nasEnabledCheck.isSelected());
        NasConfig.NasProtocol proto = indexToProtocol(nasProtocolCombo.getSelectionModel().getSelectedIndex());
        nas.setProtocol(proto);
        nas.setHost(nasHostField.getText().trim());
        nas.setUseHttps(nasHttpsCheck.isSelected());
        int chosenPort = getIntSpinnerValue(nasPortSpinner);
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
        nas.setConflictPolicy(indexToConflict(nasConflictCombo.getSelectionModel().getSelectedIndex()));
        nas.setStagingMode(indexToStaging(nasStagingModeCombo.getSelectionModel().getSelectedIndex()));
        nas.setLocalStagingDir(nasStagingDirField.getText().trim());
        nas.setSynologyEncryptedMode(nasEncrypted143Check.isSelected());
        nas.setAutoRouteByFileType(nasAutoRouteCheck.isSelected());
        nas.setRoutingRules(NasRoutingRule.parseRulesText(nasRoutingRulesArea.getText()));
        nas.setMediaServerType(indexToMediaType(nasMediaTypeCombo.getSelectionModel().getSelectedIndex()));
        nas.setMediaServerUrl(nasMediaUrlField.getText().trim());

        String plainMediaToken = nasMediaTokenField.getText();
        if (plainMediaToken != null && !plainMediaToken.trim().isEmpty()) {
            try {
                nas.setEncryptedMediaServerToken(
                        taskManager.getNasFileService().getSecretStore().encrypt(plainMediaToken.trim()));
                nasMediaTokenField.setText("");
            } catch (Exception ex) {
                Theme.showError(ownerWindow(), I18n.t("settings.err.secret_title"),
                        I18n.t("settings.err.secret_fail", ex.getMessage()));
                return;
            }
        }

        String plainPwd = nasPasswordField.getText();
        if (plainPwd != null && !plainPwd.isEmpty()) {
            try {
                String encrypted = taskManager.getNasFileService().getSecretStore().encrypt(plainPwd);
                nas.setEncryptedSecret(encrypted);
                nas.setEncryptedWebdavSecret(encrypted);
                nasClearSavedSecret = false;
                nasPasswordField.setText("");
            } catch (Exception ex) {
                Theme.showError(ownerWindow(), I18n.t("settings.err.secret_title"),
                        I18n.t("settings.err.secret_fail", ex.getMessage()));
                return;
            }
        } else if (nasClearSavedSecret) {
            nas.setEncryptedSecret("");
            nas.setEncryptedWebdavSecret("");
            nas.setEncryptedDeviceToken("");
            nasClearSavedSecret = false;
        }
        nas.normalize();
        config.upsertNasProfile(nas);
        refreshNasProfileCombo();
        taskManager.getNasFileService().resetSession();
        refreshNasPasswordHint();
        refreshNasCertLabel();

        try {
            config.resolveProxyConfig();
            taskManager.applyConfigChanges();
        } catch (IllegalArgumentException ex) {
            Theme.showError(ownerWindow(), I18n.t("settings.err.config_title"),
                    I18n.t("settings.err.invalid_params", ex.getMessage()));
            return;
        }

        if (prevLang != nextLang && onLanguageChanged != null) {
            onLanguageChanged.run();
            return;
        }

        if (onSavedCallback != null) {
            onSavedCallback.run();
        }

        savedToastLabel.setVisible(true);
        PauseTransition hideToast = new PauseTransition(Duration.seconds(2.2));
        hideToast.setOnFinished(ev -> savedToastLabel.setVisible(false));
        hideToast.play();
    }

    private void selectLanguageMode(GuiConfig.LanguageMode mode) {
        if (mode == GuiConfig.LanguageMode.ZH_CN) {
            languageCombo.getSelectionModel().select(1);
        } else if (mode == GuiConfig.LanguageMode.EN_US) {
            languageCombo.getSelectionModel().select(2);
        } else {
            languageCombo.getSelectionModel().select(0);
        }
    }

    private static GuiConfig.LanguageMode indexToLanguageMode(int idx) {
        if (idx == 1) {
            return GuiConfig.LanguageMode.ZH_CN;
        }
        if (idx == 2) {
            return GuiConfig.LanguageMode.EN_US;
        }
        return GuiConfig.LanguageMode.AUTO;
    }

    private void selectProxyMode(GuiConfig.ProxyMode mode) {
        if (mode == GuiConfig.ProxyMode.MANUAL) {
            proxyModeCombo.getSelectionModel().select(1);
        } else if (mode == GuiConfig.ProxyMode.DIRECT) {
            proxyModeCombo.getSelectionModel().select(2);
        } else {
            proxyModeCombo.getSelectionModel().select(0);
        }
    }

    private VBox createSectionCard(String heading, Node body) {
        VBox card = new VBox(14);
        card.getStyleClass().add("surface-card");
        card.setPadding(new Insets(18, 20, 18, 20));
        Label title = new Label(heading);
        title.getStyleClass().add("section-heading");
        card.getChildren().addAll(title, body);
        return card;
    }

    private GridPane createFormGrid() {
        GridPane grid = new GridPane();
        grid.setHgap(14);
        grid.setVgap(10);
        ColumnConstraints col0 = new ColumnConstraints();
        col0.setMinWidth(124);
        col0.setPrefWidth(124);
        ColumnConstraints col1 = new ColumnConstraints();
        col1.setHgrow(Priority.ALWAYS);
        grid.getColumnConstraints().addAll(col0, col1);
        return grid;
    }

    private void addRow(GridPane grid, int row, String labelText, Node control) {
        Label lbl = new Label(labelText);
        lbl.getStyleClass().add("form-label");
        grid.add(lbl, 0, row);
        grid.add(control, 1, row);
    }

    private static FlowPane createInlineFlow() {
        FlowPane fp = new FlowPane(10, 8);
        fp.setAlignment(Pos.CENTER_LEFT);
        return fp;
    }

    private static Label mutedLabel(String text) {
        Label l = new Label(text);
        l.getStyleClass().add("muted-label");
        return l;
    }

    private static Spinner<Integer> createIntSpinner(int min, int max, int initial, double width) {
        int clamped = Math.max(min, Math.min(max, initial));
        Spinner<Integer> sp = new Spinner<>(min, max, clamped);
        sp.setEditable(true);
        sp.setPrefWidth(width);
        return sp;
    }

    private static int getIntSpinnerValue(Spinner<Integer> sp) {
        try {
            sp.increment(0);
        } catch (Exception ignored) {
        }
        Integer v = sp.getValue();
        return v != null ? v : 0;
    }

    private static double getDoubleSpinnerValue(Spinner<Double> sp) {
        try {
            sp.increment(0);
        } catch (Exception ignored) {
        }
        Double v = sp.getValue();
        return v != null ? v : 0.0;
    }

    private static HBox withTrailingBtn(TextField field, Button btn) {
        HBox.setHgrow(field, Priority.ALWAYS);
        HBox box = new HBox(8, field, btn);
        box.setAlignment(Pos.CENTER_LEFT);
        return box;
    }

    private void chooseDirectory(TextField target) {
        DirectoryChooser dc = new DirectoryChooser();
        dc.setTitle(I18n.t("settings.choose_dir"));
        File init = new File(target.getText().trim());
        if (init.isDirectory()) {
            dc.setInitialDirectory(init);
        }
        File chosen = dc.showDialog(ownerWindow());
        if (chosen != null) {
            target.setText(chosen.getAbsolutePath());
        }
    }

    private void chooseFile(TextField target, String title) {
        FileChooser fc = new FileChooser();
        fc.setTitle(title);
        File chosen = fc.showOpenDialog(ownerWindow());
        if (chosen != null) {
            target.setText(chosen.getAbsolutePath());
        }
    }

    private NasConfig buildPreviewNasConfig() {
        NasConfig preview = new NasConfig();
        NasConfig current = config.getNas();
        preview.setEnabled(true);
        NasConfig.NasProtocol proto = indexToProtocol(nasProtocolCombo.getSelectionModel().getSelectedIndex());
        preview.setProtocol(proto);
        preview.setHost(nasHostField.getText().trim());
        preview.setUseHttps(nasHttpsCheck.isSelected());
        int port = getIntSpinnerValue(nasPortSpinner);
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
        String pwd = nasPasswordField.getText();
        return (pwd != null && !pwd.isEmpty()) ? pwd : null;
    }

    private void runNasConnectionTest(final String otpCode) {
        final NasConfig preview = buildPreviewNasConfig();
        if (preview.getProtocol() != NasConfig.NasProtocol.SMB_STAGING && preview.getHost().isEmpty()) {
            nasTestResultLabel.setTextFill(Theme.ACCENT_AMBER);
            nasTestResultLabel.setText(I18n.t("settings.nas.test_need_host"));
            return;
        }
        final String pwdOverride = readTempPasswordOverride();
        nasTestBtn.setDisable(true);
        nasTestResultLabel.setTextFill(Theme.TEXT_SECONDARY);
        nasTestResultLabel.setText(I18n.t("settings.nas.testing"));

        Thread t = new Thread(() -> {
            try {
                NasFileService.ConnectionTestResult res = taskManager.getNasFileService()
                        .testConnection(preview, pwdOverride, otpCode);
                Platform.runLater(() -> {
                    nasTestBtn.setDisable(false);
                    if (res.isSavedTrustedDeviceToken() && !preview.getEncryptedDeviceToken().isEmpty()) {
                        config.getNas().setEncryptedDeviceToken(preview.getEncryptedDeviceToken());
                        config.save();
                    }
                    String text = "✓ " + res.getSummary();
                    if (!res.getWarning().isEmpty()) {
                        text += I18n.t("settings.nas.test_warn", res.getWarning());
                    }
                    nasTestResultLabel.setTextFill(Theme.PILL_GREEN_FG);
                    nasTestResultLabel.setText(text);
                });
            } catch (Exception ex) {
                Platform.runLater(() -> {
                    nasTestBtn.setDisable(false);
                    if (ex instanceof NasTlsException) {
                        NasTlsException tlsEx = (NasTlsException) ex;
                        if (NasCertTrustDialog.showAndConfirm(ownerWindow(), tlsEx)) {
                            nasPendingTrustedCertSha256 = tlsEx.getSha256Fingerprint();
                            config.getNas().setTrustedCertSha256(nasPendingTrustedCertSha256);
                            config.save();
                            refreshNasCertLabel();
                            runNasConnectionTest(otpCode);
                            return;
                        }
                        nasTestResultLabel.setTextFill(Theme.ACCENT_AMBER);
                        nasTestResultLabel.setText(I18n.t("settings.nas.cert_cancelled"));
                        return;
                    }
                    if (ex instanceof SynologyApiException && ((SynologyApiException) ex).isOtpRequired()) {
                        String code = NasOtpDialog.promptOtp(ownerWindow(), preview.getUsername());
                        if (code != null && !code.isEmpty()) {
                            runNasConnectionTest(code);
                            return;
                        }
                        nasTestResultLabel.setTextFill(Theme.ACCENT_AMBER);
                        nasTestResultLabel.setText(I18n.t("settings.nas.otp_cancelled"));
                        return;
                    }
                    nasTestResultLabel.setTextFill(Theme.ACCENT_RED);
                    nasTestResultLabel.setText(I18n.t("settings.nas.test_fail",
                            ex.getMessage() != null ? ex.getMessage() : ex.getClass().getSimpleName()));
                });
            }
        }, "ytdl-nas-test");
        t.setDaemon(true);
        t.start();
    }

    private void openNasRemoteFolderPicker() {
        NasConfig preview = buildPreviewNasConfig();
        if (preview.getProtocol() == NasConfig.NasProtocol.SMB_STAGING) {
            Theme.showInfo(ownerWindow(), I18n.t("common.tip"), I18n.t("settings.nas.browse_smb"));
            return;
        }
        if (preview.getHost().isEmpty()) {
            Theme.showWarning(ownerWindow(), I18n.t("common.tip"), I18n.t("settings.nas.browse_need_host"));
            return;
        }
        String chosen = NasRemoteFolderDialog.chooseFolder(
                ownerWindow(),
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
            nasPasswordHintLabel.setTextFill(Theme.PILL_GREEN_FG);
            nasPasswordHintLabel.setText(I18n.t("settings.nas.pwd_saved"));
        } else {
            nasPasswordHintLabel.setTextFill(Theme.TEXT_MUTED);
            nasPasswordHintLabel.setText(I18n.t("settings.nas.pwd_none"));
        }
    }

    private void refreshNasCertLabel() {
        if (nasPendingTrustedCertSha256 != null && !nasPendingTrustedCertSha256.trim().isEmpty()) {
            String fp = nasPendingTrustedCertSha256.trim();
            String shortFp = fp.length() > 26 ? fp.substring(0, 26) + "..." : fp;
            nasCertStatusLabel.setTextFill(Theme.PILL_GREEN_FG);
            nasCertStatusLabel.setText(I18n.t("settings.nas.cert_pinned", shortFp));
        } else {
            nasCertStatusLabel.setTextFill(Theme.TEXT_MUTED);
            nasCertStatusLabel.setText(I18n.t("settings.nas.cert_none"));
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
