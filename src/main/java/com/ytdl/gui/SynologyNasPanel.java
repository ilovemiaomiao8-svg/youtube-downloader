package com.ytdl.gui;

import com.ytdl.nas.NasConfig;
import com.ytdl.nas.NasFileService;
import com.ytdl.nas.NasRemoteEntry;
import com.ytdl.nas.NasVolumeInfo;
import com.ytdl.nas.SynologyPathUtil;
import com.ytdl.nas.dsm.SynologyApiException;
import com.ytdl.nas.dsm.SynologyDownloadStationClient;
import com.ytdl.nas.dsm.SynologyDownloadTask;
import com.ytdl.nas.security.NasTlsException;
import com.ytdl.util.FormatUtils;
import javafx.animation.KeyFrame;
import javafx.animation.Timeline;
import javafx.application.Platform;
import javafx.beans.property.SimpleStringProperty;
import javafx.collections.FXCollections;
import javafx.collections.ObservableList;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.control.Button;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.control.SelectionMode;
import javafx.scene.control.TableColumn;
import javafx.scene.control.TableView;
import javafx.scene.control.TextField;
import javafx.scene.layout.FlowPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import javafx.scene.paint.Color;
import javafx.stage.FileChooser;
import javafx.stage.Window;
import javafx.util.Duration;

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
 * Dedicated bilingual JavaFX + AtlantaFX Synology NAS workspace panel.
 */
public final class SynologyNasPanel extends VBox {

    private static final String TAB_FILES = "FILES";
    private static final String TAB_DS = "DOWNLOAD_STATION";
    private static final double DS_POLL_INTERVAL_SEC = 2.5;

    private final GuiConfig config;
    private final DownloadTaskManager taskManager;
    private final Runnable onOpenSettings;
    private final Runnable onSwitchToDownloads;
    private final BiConsumer<String, String> onLocalDownloadThenUpload;
    private final Consumer<String> onLog;

    private final Theme.PillBadge connectionBadge;
    private final Theme.PillBadge volumeBadge;
    private final ComboBox<String> profileSwitchCombo;
    private final Button tabFilesBtn;
    private final Button tabDsBtn;
    private final VBox filesTab;
    private final VBox dsTab;

    private String activeTab = TAB_FILES;
    private boolean workspaceVisible = false;

    // Tab 1: File browser
    private String currentRemotePath = "/";
    private final List<NasRemoteEntry> allCurrentEntries = new ArrayList<>();
    private final ObservableList<NasRemoteEntry> visibleEntries = FXCollections.observableArrayList();
    private final FlowPane breadcrumbPane;
    private final TextField filterField;
    private final TableView<NasRemoteEntry> fileTable;
    private final Label fileStatusLabel;
    private final Button upDirBtn;
    private final Button mkdirBtn;
    private final Button uploadFileBtn;
    private final Button pullBtn;

    // Tab 2: Download Station
    private final ObservableList<SynologyDownloadTask> remoteTasks = FXCollections.observableArrayList();
    private final TextField dsInputField;
    private final TextField dsDestField;
    private final Button dsPushBtn;
    private final TableView<SynologyDownloadTask> dsTable;
    private final Label dsStatusLabel;
    private final Timeline dsPollTimeline;
    private volatile boolean dsRefreshInFlight = false;

    public SynologyNasPanel(GuiConfig config,
                            DownloadTaskManager taskManager,
                            Runnable onOpenSettings,
                            Runnable onSwitchToDownloads,
                            BiConsumer<String, String> onLocalDownloadThenUpload,
                            Consumer<String> onLog) {
        super(14);
        this.config = config;
        this.taskManager = taskManager;
        this.onOpenSettings = onOpenSettings;
        this.onSwitchToDownloads = onSwitchToDownloads;
        this.onLocalDownloadThenUpload = onLocalDownloadThenUpload;
        this.onLog = onLog;

        getStyleClass().add("app-canvas");
        setPadding(new Insets(22, 28, 20, 28));

        HBox header = new HBox(12);
        header.setAlignment(Pos.CENTER_LEFT);

        VBox titleStack = new VBox(4);
        Label title = new Label(I18n.t("nas.heading"));
        title.getStyleClass().add("page-hero");
        Label subtitle = new Label(I18n.t("nas.subtitle"));
        subtitle.getStyleClass().add("page-subtitle");
        titleStack.getChildren().addAll(title, subtitle);

        Region headerSpacer = new Region();
        HBox.setHgrow(headerSpacer, Priority.ALWAYS);

        connectionBadge = new Theme.PillBadge(I18n.t("nas.badge.unconfigured"), "pill-slate");
        volumeBadge = new Theme.PillBadge("", "pill-blue");
        volumeBadge.setVisible(false);
        volumeBadge.setManaged(false);

        profileSwitchCombo = new ComboBox<>();
        profileSwitchCombo.getStyleClass().add("dark-combo");
        profileSwitchCombo.setPrefWidth(148);
        profileSwitchCombo.setOnAction(e -> {
            String picked = profileSwitchCombo.getSelectionModel().getSelectedItem();
            if (picked != null && !picked.equals(config.getNas().getProfileName())
                    && config.switchNasProfile(picked)) {
                config.save();
                taskManager.getNasFileService().resetSession();
                refreshHeaderFromConfig();
                if (workspaceVisible && config.getNas().isConfigured()) {
                    loadRemoteDirectory("/");
                    refreshVolumeBadgeAsync();
                }
            }
        });

        Button settingsBtn = Theme.secondaryButton(I18n.t("nas.btn.settings"));
        settingsBtn.setOnAction(e -> {
            if (onOpenSettings != null) {
                onOpenSettings.run();
            }
        });
        header.getChildren().addAll(titleStack, headerSpacer, profileSwitchCombo, volumeBadge, connectionBadge, settingsBtn);

        HBox tabBar = new HBox(8);
        tabBar.setAlignment(Pos.CENTER_LEFT);

        tabFilesBtn = new Button(I18n.t("nas.tab.files"));
        tabFilesBtn.getStyleClass().add("seg-tab");
        tabFilesBtn.setOnAction(e -> switchTab(TAB_FILES));

        tabDsBtn = new Button(I18n.t("nas.tab.ds"));
        tabDsBtn.getStyleClass().add("seg-tab");
        tabDsBtn.setOnAction(e -> switchTab(TAB_DS));

        tabBar.getChildren().addAll(tabFilesBtn, tabDsBtn);

        // Tab 1: File Browser
        filesTab = new VBox(10);
        VBox.setVgrow(filesTab, Priority.ALWAYS);

        VBox browserToolbar = new VBox(8);
        browserToolbar.getStyleClass().add("surface-card");
        browserToolbar.setPadding(new Insets(10, 12, 10, 12));

        breadcrumbPane = new FlowPane(5, 5);
        breadcrumbPane.setAlignment(Pos.CENTER_LEFT);

        FlowPane browserControls = new FlowPane(8, 6);
        browserControls.setAlignment(Pos.CENTER_LEFT);

        filterField = Theme.createDarkTextField(I18n.t("nas.filter.placeholder"));
        filterField.setPrefWidth(210);
        filterField.textProperty().addListener((obs, oldV, newV) -> applyFileFilter());

        upDirBtn = Theme.secondaryButton(I18n.t("nas.btn.up"));
        upDirBtn.getStyleClass().add("btn-sm");
        upDirBtn.setOnAction(e -> {
            if (!"/".equals(currentRemotePath)) {
                loadRemoteDirectory(SynologyPathUtil.parentPath(currentRemotePath));
            }
        });

        Button refreshDirBtn = Theme.secondaryButton(I18n.t("common.refresh"));
        refreshDirBtn.getStyleClass().add("btn-sm");
        refreshDirBtn.setOnAction(e -> loadRemoteDirectory(currentRemotePath));

        mkdirBtn = Theme.secondaryButton(I18n.t("nas.btn.mkdir"));
        mkdirBtn.getStyleClass().add("btn-sm");
        mkdirBtn.setOnAction(e -> promptCreateRemoteFolder());

        uploadFileBtn = Theme.secondaryButton(I18n.t("nas.btn.upload"));
        uploadFileBtn.getStyleClass().add("btn-sm");
        uploadFileBtn.setGraphic(Icons.upload(12, Theme.TEXT_SECONDARY));
        uploadFileBtn.setGraphicTextGap(5);
        uploadFileBtn.setOnAction(e -> promptUploadLocalFile());

        browserControls.getChildren().addAll(filterField, upDirBtn, refreshDirBtn, mkdirBtn, uploadFileBtn);
        browserToolbar.getChildren().addAll(breadcrumbPane, browserControls);

        SimpleDateFormat sdf = new SimpleDateFormat("yyyy-MM-dd HH:mm");
        fileTable = new TableView<>(visibleEntries);
        fileTable.getStyleClass().add("dark-table");
        fileTable.getSelectionModel().setSelectionMode(SelectionMode.MULTIPLE);
        fileTable.setPlaceholder(new Label(I18n.t("nas.table.files_empty")));
        fileTable.setColumnResizePolicy(TableView.CONSTRAINED_RESIZE_POLICY_FLEX_LAST_COLUMN);
        VBox.setVgrow(fileTable, Priority.ALWAYS);

        TableColumn<NasRemoteEntry, String> nameCol = new TableColumn<>(I18n.t("nas.col.name"));
        nameCol.setCellValueFactory(c -> new SimpleStringProperty(
                (c.getValue().isDirectory() ? I18n.t("nas.dir_prefix") : "") + c.getValue().getName()));
        nameCol.setPrefWidth(380);

        TableColumn<NasRemoteEntry, String> typeCol = new TableColumn<>(I18n.t("nas.col.type"));
        typeCol.setCellValueFactory(c -> {
            NasRemoteEntry e = c.getValue();
            return new SimpleStringProperty(e.isShareRoot() ? I18n.t("nas.type.share")
                    : (e.isDirectory() ? I18n.t("nas.type.dir") : I18n.t("nas.type.file")));
        });
        typeCol.setPrefWidth(100);

        TableColumn<NasRemoteEntry, String> sizeCol = new TableColumn<>(I18n.t("nas.col.size"));
        sizeCol.setCellValueFactory(c -> new SimpleStringProperty(
                c.getValue().isDirectory() ? "-" : FormatUtils.formatBytes(c.getValue().getSizeBytes())));
        sizeCol.setPrefWidth(110);

        TableColumn<NasRemoteEntry, String> modCol = new TableColumn<>(I18n.t("nas.col.modified"));
        modCol.setCellValueFactory(c -> new SimpleStringProperty(
                c.getValue().getModifiedEpochMs() > 0
                        ? sdf.format(new Date(c.getValue().getModifiedEpochMs())) : "-"));
        modCol.setPrefWidth(150);

        fileTable.getColumns().addAll(nameCol, typeCol, sizeCol, modCol);
        fileTable.setOnMouseClicked(e -> {
            if (e.getClickCount() == 2) {
                NasRemoteEntry entry = fileTable.getSelectionModel().getSelectedItem();
                if (entry != null) {
                    if (entry.isDirectory()) {
                        loadRemoteDirectory(entry.getPath());
                    } else {
                        pullSelectedEntries();
                    }
                }
            }
        });

        HBox fileFooter = new HBox(10);
        fileFooter.setAlignment(Pos.CENTER_LEFT);

        fileStatusLabel = new Label(I18n.t("nas.status.need_setup"));
        fileStatusLabel.getStyleClass().add("subtle-label");
        fileStatusLabel.setMaxWidth(Double.MAX_VALUE);
        HBox.setHgrow(fileStatusLabel, Priority.ALWAYS);

        pullBtn = Theme.primaryButton(I18n.t("nas.btn.pull"));
        pullBtn.setGraphic(Icons.download(13, Color.WHITE));
        pullBtn.setGraphicTextGap(6);
        pullBtn.setOnAction(e -> pullSelectedEntries());

        fileFooter.getChildren().addAll(fileStatusLabel, pullBtn);
        filesTab.getChildren().addAll(browserToolbar, fileTable, fileFooter);

        // Tab 2: Download Station
        dsTab = new VBox(12);
        VBox.setVgrow(dsTab, Priority.ALWAYS);

        VBox pushCard = new VBox(10);
        pushCard.getStyleClass().add("surface-card");
        pushCard.setPadding(new Insets(12, 14, 12, 14));

        HBox pushRow1 = new HBox(8);
        pushRow1.setAlignment(Pos.CENTER_LEFT);

        dsInputField = Theme.createDarkTextField(I18n.t("nas.ds.input_placeholder"));
        dsInputField.setOnAction(e -> submitToDownloadStation());
        HBox.setHgrow(dsInputField, Priority.ALWAYS);

        Button chooseTorrentBtn = Theme.secondaryButton(I18n.t("nas.ds.choose_torrent"));
        chooseTorrentBtn.setOnAction(e -> chooseTorrentFile());

        dsPushBtn = Theme.primaryButton(I18n.t("nas.ds.submit"));
        dsPushBtn.setOnAction(e -> submitToDownloadStation());

        pushRow1.getChildren().addAll(dsInputField, chooseTorrentBtn, dsPushBtn);

        HBox pushRow2 = new HBox(8);
        pushRow2.setAlignment(Pos.CENTER_LEFT);

        Label destLbl = new Label(I18n.t("nas.ds.dest_label"));
        destLbl.getStyleClass().add("form-label");

        dsDestField = Theme.createDarkTextField(I18n.t("nas.ds.dest_placeholder"));
        dsDestField.setText(config.getNas().getDefaultRemoteDir());
        HBox.setHgrow(dsDestField, Priority.ALWAYS);

        Button browseDsDestBtn = Theme.secondaryButton(I18n.t("nas.ds.browse_dest"));
        browseDsDestBtn.setOnAction(e -> chooseDsDestination());

        pushRow2.getChildren().addAll(destLbl, dsDestField, browseDsDestBtn);
        pushCard.getChildren().addAll(pushRow1, pushRow2);

        dsTable = new TableView<>(remoteTasks);
        dsTable.getStyleClass().add("dark-table");
        dsTable.setPlaceholder(new Label(I18n.t("nas.ds.table_empty")));
        dsTable.setColumnResizePolicy(TableView.CONSTRAINED_RESIZE_POLICY_FLEX_LAST_COLUMN);
        VBox.setVgrow(dsTable, Priority.ALWAYS);

        TableColumn<SynologyDownloadTask, String> dsTitleCol = new TableColumn<>(I18n.t("nas.ds.col.title"));
        dsTitleCol.setCellValueFactory(c -> new SimpleStringProperty(c.getValue().getTitle()));
        dsTitleCol.setPrefWidth(270);

        TableColumn<SynologyDownloadTask, String> dsStatusCol = new TableColumn<>(I18n.t("nas.ds.col.status"));
        dsStatusCol.setCellValueFactory(c -> new SimpleStringProperty(
                I18n.isChinese() ? c.getValue().getLocalizedStatus() : c.getValue().getStatus()));
        dsStatusCol.setPrefWidth(88);

        TableColumn<SynologyDownloadTask, String> dsProgCol = new TableColumn<>(I18n.t("nas.ds.col.progress"));
        dsProgCol.setCellValueFactory(c -> new SimpleStringProperty(
                String.format(Locale.US, "%.1f%%", c.getValue().getProgressFraction() * 100.0)));
        dsProgCol.setPrefWidth(72);

        TableColumn<SynologyDownloadTask, String> dsSizeCol = new TableColumn<>(I18n.t("nas.ds.col.size"));
        dsSizeCol.setCellValueFactory(c -> new SimpleStringProperty(
                c.getValue().getSizeBytes() > 0 ? FormatUtils.formatBytes(c.getValue().getSizeBytes()) : "-"));
        dsSizeCol.setPrefWidth(95);

        TableColumn<SynologyDownloadTask, String> dsSpeedCol = new TableColumn<>(I18n.t("nas.ds.col.speed"));
        dsSpeedCol.setCellValueFactory(c -> new SimpleStringProperty(
                c.getValue().getDownloadSpeedBps() > 0
                        ? FormatUtils.formatBytes(c.getValue().getDownloadSpeedBps()) + "/s" : "-"));
        dsSpeedCol.setPrefWidth(95);

        TableColumn<SynologyDownloadTask, String> dsDestCol = new TableColumn<>(I18n.t("nas.ds.col.dest"));
        dsDestCol.setCellValueFactory(c -> new SimpleStringProperty(c.getValue().getDestination()));
        dsDestCol.setPrefWidth(135);

        TableColumn<SynologyDownloadTask, String> dsTypeCol = new TableColumn<>(I18n.t("nas.ds.col.type"));
        dsTypeCol.setCellValueFactory(c -> new SimpleStringProperty(c.getValue().getType().toUpperCase(Locale.ROOT)));
        dsTypeCol.setPrefWidth(60);

        dsTable.getColumns().addAll(dsTitleCol, dsStatusCol, dsProgCol, dsSizeCol, dsSpeedCol, dsDestCol, dsTypeCol);

        HBox dsFooter = new HBox(10);
        dsFooter.setAlignment(Pos.CENTER_LEFT);

        dsStatusLabel = new Label(I18n.t("nas.ds.status.idle_tip"));
        dsStatusLabel.getStyleClass().add("subtle-label");
        dsStatusLabel.setMaxWidth(Double.MAX_VALUE);
        HBox.setHgrow(dsStatusLabel, Priority.ALWAYS);

        HBox dsActions = new HBox(6);
        dsActions.setAlignment(Pos.CENTER_RIGHT);

        Button dsRefreshBtn = Theme.secondaryButton(I18n.t("common.refresh"));
        dsRefreshBtn.getStyleClass().add("btn-sm");
        dsRefreshBtn.setOnAction(e -> refreshDownloadStationTasks(true));

        Button dsPauseBtn = Theme.secondaryButton(I18n.t("nas.ds.btn.pause"));
        dsPauseBtn.getStyleClass().add("btn-sm");
        dsPauseBtn.setOnAction(e -> controlSelectedDsTask("pause"));

        Button dsResumeBtn = Theme.secondaryButton(I18n.t("nas.ds.btn.resume"));
        dsResumeBtn.getStyleClass().add("btn-sm");
        dsResumeBtn.setOnAction(e -> controlSelectedDsTask("resume"));

        Button dsOpenFolderBtn = Theme.secondaryButton(I18n.t("nas.ds.btn.browse"));
        dsOpenFolderBtn.getStyleClass().add("btn-sm");
        dsOpenFolderBtn.setOnAction(e -> jumpToSelectedDsTaskDestination());

        Button dsDeleteBtn = Theme.dangerGhostButton(I18n.t("nas.ds.btn.delete"));
        dsDeleteBtn.getStyleClass().add("btn-sm");
        dsDeleteBtn.setOnAction(e -> controlSelectedDsTask("delete"));

        dsActions.getChildren().addAll(dsRefreshBtn, dsPauseBtn, dsResumeBtn, dsOpenFolderBtn, dsDeleteBtn);
        dsFooter.getChildren().addAll(dsStatusLabel, dsActions);
        dsTab.getChildren().addAll(pushCard, dsTable, dsFooter);

        StackPane tabContentHost = new StackPane(filesTab, dsTab);
        VBox.setVgrow(tabContentHost, Priority.ALWAYS);

        getChildren().addAll(header, tabBar, tabContentHost);

        dsPollTimeline = new Timeline(new KeyFrame(Duration.seconds(DS_POLL_INTERVAL_SEC), e -> {
            if (workspaceVisible && TAB_DS.equals(activeTab) && config.getNas().isConfigured()) {
                refreshDownloadStationTasks(false);
            } else {
                stopDsPolling();
            }
        }));
        dsPollTimeline.setCycleCount(Timeline.INDEFINITE);

        refreshHeaderFromConfig();
        rebuildBreadcrumbs();
        switchTab(TAB_FILES);
    }

    private Window ownerWindow() {
        return getScene() != null ? getScene().getWindow() : null;
    }

    public void onWorkspaceVisibilityChanged(boolean visible) {
        this.workspaceVisible = visible;
        refreshHeaderFromConfig();
        if (!visible) {
            stopDsPolling();
            return;
        }
        if (config.getNas().isConfigured() && config.getNas().getProtocol() != NasConfig.NasProtocol.SMB_STAGING) {
            refreshVolumeBadgeAsync();
            if (TAB_FILES.equals(activeTab)) {
                loadRemoteDirectory(currentRemotePath);
            } else {
                refreshDownloadStationTasks(true);
            }
        } else {
            fileStatusLabel.setText(I18n.t("nas.status.click_setup"));
            fileStatusLabel.setTextFill(Theme.ACCENT_AMBER);
        }
    }

    public void refreshHeaderFromConfig() {
        NasConfig nas = config.getNas();
        List<String> profileNames = new ArrayList<>();
        for (NasConfig p : config.getNasProfiles()) {
            if (p != null && !profileNames.contains(p.getProfileName())) {
                profileNames.add(p.getProfileName());
            }
        }
        if (nas != null && !profileNames.contains(nas.getProfileName())) {
            profileNames.add(0, nas.getProfileName());
        }
        boolean showProfiles = profileNames.size() > 1;
        profileSwitchCombo.setVisible(showProfiles);
        profileSwitchCombo.setManaged(showProfiles);
        if (showProfiles) {
            profileSwitchCombo.setItems(FXCollections.observableArrayList(profileNames));
            profileSwitchCombo.getSelectionModel().select(nas != null ? nas.getProfileName() : profileNames.get(0));
        }

        if (nas != null && nas.isConfigured()) {
            String proto = nas.getProtocol() == NasConfig.NasProtocol.WEBDAV
                    ? "WebDAV"
                    : (nas.getProtocol() == NasConfig.NasProtocol.SMB_STAGING
                    ? I18n.t("nas.badge.smb") : "DSM API");
            connectionBadge.update(proto + " · " + nas.getHost(), "pill-green");
            if (dsDestField.getText().trim().isEmpty()) {
                dsDestField.setText(nas.getDefaultRemoteDir());
            }
        } else {
            connectionBadge.update(I18n.t("nas.badge.unconfigured"), "pill-slate");
            volumeBadge.setVisible(false);
            volumeBadge.setManaged(false);
        }
    }

    private void refreshVolumeBadgeAsync() {
        NasConfig nas = config.getNas();
        if (nas == null || !nas.isConfigured() || nas.getProtocol() != NasConfig.NasProtocol.DSM_API) {
            volumeBadge.setVisible(false);
            volumeBadge.setManaged(false);
            return;
        }
        Thread t = new Thread(() -> {
            NasVolumeInfo vol = taskManager.getNasFileService().queryVolumeInfoForPath(
                    nas, null, nas.getDefaultRemoteDir());
            Platform.runLater(() -> {
                if (vol != null && vol.hasCapacityData()) {
                    volumeBadge.setVisible(true);
                    volumeBadge.setManaged(true);
                    String text = I18n.t("nas.badge.volume_free",
                            FormatUtils.formatBytes(vol.getFreeBytes()),
                            FormatUtils.formatBytes(vol.getTotalBytes()));
                    volumeBadge.update(text, vol.isLowSpace() ? "pill-amber" : "pill-blue");
                } else {
                    volumeBadge.setVisible(false);
                    volumeBadge.setManaged(false);
                }
            });
        }, "ytdl-nas-volume-check");
        t.setDaemon(true);
        t.start();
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
        boolean isFiles = TAB_FILES.equals(tabName);
        filesTab.setVisible(isFiles);
        filesTab.setManaged(isFiles);
        dsTab.setVisible(!isFiles);
        dsTab.setManaged(!isFiles);

        tabFilesBtn.getStyleClass().remove("seg-tab-active");
        tabDsBtn.getStyleClass().remove("seg-tab-active");
        (isFiles ? tabFilesBtn : tabDsBtn).getStyleClass().add("seg-tab-active");

        if (!isFiles) {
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

    private void loadRemoteDirectory(final String targetPath) {
        if (!ensureRemoteProtocolReady()) {
            return;
        }
        final String normalized = SynologyPathUtil.toFileStationPath(targetPath);
        fileStatusLabel.setText(I18n.t("nas.status.loading", normalized));
        fileStatusLabel.setTextFill(Theme.TEXT_SECONDARY);

        Thread t = new Thread(() -> {
            try {
                List<NasRemoteEntry> entries = taskManager.getNasFileService()
                        .listDirectory(config.getNas(), null, normalized);
                Platform.runLater(() -> {
                    currentRemotePath = normalized;
                    allCurrentEntries.clear();
                    allCurrentEntries.addAll(entries);
                    rebuildBreadcrumbs();
                    applyFileFilter();
                    boolean isRoot = "/".equals(currentRemotePath);
                    upDirBtn.setDisable(isRoot);
                    mkdirBtn.setDisable(isRoot);
                    uploadFileBtn.setDisable(isRoot);
                    fileStatusLabel.setText(I18n.t("nas.status.loaded", currentRemotePath, entries.size()));
                    fileStatusLabel.setTextFill(Theme.TEXT_MUTED);
                });
            } catch (Exception ex) {
                Platform.runLater(() -> {
                    if (handleInteractiveAuthOrTls(ex, () -> loadRemoteDirectory(normalized))) {
                        return;
                    }
                    fileStatusLabel.setText(I18n.t("nas.status.load_fail", friendlyError(ex)));
                    fileStatusLabel.setTextFill(Theme.ACCENT_RED);
                });
            }
        }, "ytdl-nas-ls");
        t.setDaemon(true);
        t.start();
    }

    private void rebuildBreadcrumbs() {
        breadcrumbPane.getChildren().clear();
        Button rootBtn = Theme.chipButton(I18n.t("nas.root_crumb"));
        rootBtn.setOnAction(e -> loadRemoteDirectory("/"));
        breadcrumbPane.getChildren().add(rootBtn);

        if (!"/".equals(currentRemotePath)) {
            String[] parts = currentRemotePath.substring(1).split("/");
            StringBuilder acc = new StringBuilder();
            for (String part : parts) {
                if (part.isEmpty()) {
                    continue;
                }
                acc.append('/').append(part);
                final String segPath = acc.toString();

                Label sep = new Label("/");
                sep.getStyleClass().add("subtle-label");
                breadcrumbPane.getChildren().add(sep);

                Button segBtn = Theme.chipButton(part);
                segBtn.setOnAction(e -> loadRemoteDirectory(segPath));
                breadcrumbPane.getChildren().add(segBtn);
            }
        }
    }

    private void applyFileFilter() {
        String q = filterField.getText().trim().toLowerCase(Locale.ROOT);
        List<NasRemoteEntry> filtered = new ArrayList<>();
        for (NasRemoteEntry e : allCurrentEntries) {
            if (!q.isEmpty() && !e.getName().toLowerCase(Locale.ROOT).contains(q)) {
                continue;
            }
            filtered.add(e);
        }
        visibleEntries.setAll(filtered);
    }

    private void promptCreateRemoteFolder() {
        if ("/".equals(currentRemotePath)) {
            return;
        }
        String name = Theme.showInputDialog(ownerWindow(), I18n.t("nas.mkdir.title"),
                I18n.t("nas.mkdir.prompt", currentRemotePath), "");
        if (name == null || name.trim().isEmpty()) {
            return;
        }
        final String folderName = name.trim();
        fileStatusLabel.setText(I18n.t("nas.mkdir.running", folderName));
        Thread t = new Thread(() -> {
            try {
                taskManager.getNasFileService().createFolder(config.getNas(), null, currentRemotePath, folderName, true);
                Platform.runLater(() -> {
                    log(I18n.t("nas.mkdir.log", SynologyPathUtil.joinPath(currentRemotePath, folderName)));
                    loadRemoteDirectory(currentRemotePath);
                });
            } catch (Exception ex) {
                Platform.runLater(() -> {
                    if (handleInteractiveAuthOrTls(ex, this::promptCreateRemoteFolder)) {
                        return;
                    }
                    Theme.showError(ownerWindow(), I18n.t("common.error"),
                            I18n.t("nas.mkdir.fail", friendlyError(ex)));
                });
            }
        }, "ytdl-nas-mkdir");
        t.setDaemon(true);
        t.start();
    }

    private void promptUploadLocalFile() {
        if ("/".equals(currentRemotePath)) {
            Theme.showInfo(ownerWindow(), I18n.t("common.tip"), I18n.t("nas.upload.need_share"));
            return;
        }
        FileChooser fc = new FileChooser();
        fc.setTitle(I18n.t("nas.upload.choose_title", currentRemotePath));
        File initDir = new File(config.getOutputDir());
        if (initDir.isDirectory()) {
            fc.setInitialDirectory(initDir);
        }
        File selected = fc.showOpenDialog(ownerWindow());
        if (selected == null) {
            return;
        }
        taskManager.enqueueNasUpload(selected, currentRemotePath, false);
        log(I18n.t("log.nas_upload_queued", selected.getName(), currentRemotePath));
        if (onSwitchToDownloads != null) {
            onSwitchToDownloads.run();
        }
    }

    private void pullSelectedEntries() {
        List<NasRemoteEntry> chosen = new ArrayList<>(fileTable.getSelectionModel().getSelectedItems());
        if (chosen.isEmpty()) {
            Theme.showInfo(ownerWindow(), I18n.t("common.tip"), I18n.t("nas.pull.select_one"));
            return;
        }

        final String localBaseDir = config.getOutputDir();
        pullBtn.setDisable(true);
        fileStatusLabel.setText(I18n.t("nas.pull.preparing", chosen.size()));

        Thread t = new Thread(() -> {
            try {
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
                            File outDir = sub.isEmpty()
                                    ? folderOutBase
                                    : new File(folderOutBase, sub.replace('/', File.separatorChar));
                            taskManager.enqueueNasPull(f.getPath(), outDir.getAbsolutePath());
                            enqueued++;
                        }
                    } else {
                        taskManager.enqueueNasPull(entry.getPath(), localBaseDir);
                        enqueued++;
                    }
                }
                final int totalCount = enqueued;
                Platform.runLater(() -> {
                    pullBtn.setDisable(false);
                    if (totalCount == 0) {
                        fileStatusLabel.setText(I18n.t("nas.pull.no_files"));
                        return;
                    }
                    fileStatusLabel.setText(I18n.t("nas.pull.enqueued", totalCount));
                    fileStatusLabel.setTextFill(Theme.PILL_GREEN_FG);
                    log(I18n.t("nas.pull.log", totalCount));
                    if (onSwitchToDownloads != null) {
                        onSwitchToDownloads.run();
                    }
                });
            } catch (Exception ex) {
                Platform.runLater(() -> {
                    pullBtn.setDisable(false);
                    fileStatusLabel.setText(I18n.t("nas.pull.fail", friendlyError(ex)));
                    fileStatusLabel.setTextFill(Theme.ACCENT_RED);
                });
            }
        }, "ytdl-nas-pull");
        t.setDaemon(true);
        t.start();
    }

    private void chooseTorrentFile() {
        FileChooser fc = new FileChooser();
        fc.setTitle(I18n.t("nas.ds.choose_torrent_title"));
        fc.getExtensionFilters().add(new FileChooser.ExtensionFilter(I18n.t("dialog.torrent_filter"), "*.torrent"));
        File initDir = new File(config.getOutputDir());
        if (initDir.isDirectory()) {
            fc.setInitialDirectory(initDir);
        }
        File f = fc.showOpenDialog(ownerWindow());
        if (f != null) {
            dsInputField.setText(f.getAbsolutePath());
        }
    }

    private void chooseDsDestination() {
        if (!ensureRemoteProtocolReady()) {
            return;
        }
        String chosen = NasRemoteFolderDialog.chooseFolder(
                ownerWindow(),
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
            Theme.showWarning(ownerWindow(), I18n.t("common.tip"), I18n.t("nas.ds.empty_input"));
            return;
        }
        final String destDir = dsDestField.getText().trim().isEmpty()
                ? config.getNas().getDefaultRemoteDir() : dsDestField.getText().trim();

        if (SynologyDownloadStationClient.shouldPreferLocalDownloadThenUpload(rawInput)) {
            int choice = Theme.showOptionDialog(
                    ownerWindow(),
                    I18n.t("nas.ds.smart.title"),
                    I18n.t("nas.ds.smart.msg", destDir),
                    I18n.t("nas.ds.smart.accept"), I18n.t("common.cancel"));
            if (choice == 0 && onLocalDownloadThenUpload != null) {
                dsInputField.setText("");
                onLocalDownloadThenUpload.accept(rawInput, destDir);
            }
            return;
        }

        dsPushBtn.setDisable(true);
        dsStatusLabel.setText(I18n.t("nas.ds.pushing"));
        dsStatusLabel.setTextFill(Theme.TEXT_SECONDARY);

        Thread t = new Thread(() -> {
            try {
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
                Platform.runLater(() -> {
                    dsPushBtn.setDisable(false);
                    dsInputField.setText("");
                    dsStatusLabel.setText(I18n.t("nas.ds.push_ok", destDir));
                    dsStatusLabel.setTextFill(Theme.PILL_GREEN_FG);
                    log(I18n.t("nas.ds.push_log", destDir));
                    refreshDownloadStationTasks(true);
                });
            } catch (Exception ex) {
                Platform.runLater(() -> {
                    dsPushBtn.setDisable(false);
                    if (handleInteractiveAuthOrTls(ex, this::submitToDownloadStation)) {
                        return;
                    }
                    dsStatusLabel.setText(I18n.t("nas.ds.push_fail", friendlyError(ex)));
                    dsStatusLabel.setTextFill(Theme.ACCENT_RED);
                });
            }
        }, "ytdl-nas-ds-push");
        t.setDaemon(true);
        t.start();
    }

    private void refreshDownloadStationTasks(final boolean userInitiated) {
        if (!config.getNas().isConfigured() || config.getNas().getProtocol() != NasConfig.NasProtocol.DSM_API) {
            stopDsPolling();
            if (userInitiated) {
                dsStatusLabel.setText(I18n.t("nas.ds.need_dsm_settings"));
                dsStatusLabel.setTextFill(Theme.ACCENT_AMBER);
            }
            return;
        }
        if (dsRefreshInFlight) {
            return;
        }
        dsRefreshInFlight = true;

        Thread t = new Thread(() -> {
            try {
                List<SynologyDownloadTask> tasks = taskManager.getNasFileService()
                        .listRemoteTasks(config.getNas(), null);
                Platform.runLater(() -> {
                    dsRefreshInFlight = false;
                    SynologyDownloadTask prevSel = dsTable.getSelectionModel().getSelectedItem();
                    String prevSelectedId = prevSel != null ? prevSel.getId() : null;

                    remoteTasks.setAll(tasks);
                    int activeCount = 0;
                    int restoreIdx = -1;
                    for (int i = 0; i < tasks.size(); i++) {
                        SynologyDownloadTask item = tasks.get(i);
                        if (isPollingActiveStatus(item)) {
                            activeCount++;
                        }
                        if (prevSelectedId != null && prevSelectedId.equals(item.getId())) {
                            restoreIdx = i;
                        }
                    }
                    if (restoreIdx >= 0) {
                        dsTable.getSelectionModel().select(restoreIdx);
                    }
                    if (activeCount > 0 && workspaceVisible && TAB_DS.equals(activeTab)) {
                        startDsPolling();
                        dsStatusLabel.setText(I18n.t("nas.ds.list_active", tasks.size(), activeCount));
                        dsStatusLabel.setTextFill(Theme.TEXT_SECONDARY);
                    } else {
                        stopDsPolling();
                        dsStatusLabel.setText(I18n.t("nas.ds.list_idle", tasks.size()));
                        dsStatusLabel.setTextFill(Theme.TEXT_MUTED);
                    }
                });
            } catch (Exception ex) {
                Platform.runLater(() -> {
                    dsRefreshInFlight = false;
                    stopDsPolling();
                    if (userInitiated && handleInteractiveAuthOrTls(ex, () -> refreshDownloadStationTasks(true))) {
                        return;
                    }
                    dsStatusLabel.setText(I18n.t("nas.ds.list_fail", friendlyError(ex)));
                    dsStatusLabel.setTextFill(Theme.ACCENT_RED);
                });
            }
        }, "ytdl-nas-ds-list");
        t.setDaemon(true);
        t.start();
    }

    private void controlSelectedDsTask(final String action) {
        SynologyDownloadTask task = dsTable.getSelectionModel().getSelectedItem();
        if (task == null) {
            Theme.showInfo(ownerWindow(), I18n.t("common.tip"), I18n.t("nas.ds.select_task"));
            return;
        }
        if ("delete".equals(action)) {
            boolean ok = Theme.showConfirm(ownerWindow(), I18n.t("nas.ds.delete.title"),
                    I18n.t("nas.ds.delete.msg", task.getTitle()));
            if (!ok) {
                return;
            }
        }
        dsStatusLabel.setText(I18n.t("nas.ds.action_running", action));
        Thread t = new Thread(() -> {
            try {
                if ("pause".equals(action)) {
                    taskManager.getNasFileService().pauseRemoteTask(config.getNas(), null, task.getId());
                } else if ("resume".equals(action)) {
                    taskManager.getNasFileService().resumeRemoteTask(config.getNas(), null, task.getId());
                } else if ("delete".equals(action)) {
                    taskManager.getNasFileService().deleteRemoteTask(config.getNas(), null, task.getId(), false);
                }
                Platform.runLater(() -> refreshDownloadStationTasks(true));
            } catch (Exception ex) {
                Platform.runLater(() -> {
                    dsStatusLabel.setText(I18n.t("nas.ds.action_fail", friendlyError(ex)));
                    dsStatusLabel.setTextFill(Theme.ACCENT_RED);
                });
            }
        }, "ytdl-nas-ds-ctrl");
        t.setDaemon(true);
        t.start();
    }

    private void jumpToSelectedDsTaskDestination() {
        SynologyDownloadTask task = dsTable.getSelectionModel().getSelectedItem();
        if (task == null) {
            Theme.showInfo(ownerWindow(), I18n.t("common.tip"), I18n.t("nas.ds.select_task_simple"));
            return;
        }
        String dest = task.getDestination();
        switchTab(TAB_FILES);
        loadRemoteDirectory(dest != null && !dest.isEmpty() ? dest : "/");
    }

    private static boolean isPollingActiveStatus(SynologyDownloadTask t) {
        if (t == null || t.isFinished()) {
            return false;
        }
        String s = t.getStatus() != null ? t.getStatus().toLowerCase(Locale.ROOT) : "";
        return !"paused".equals(s) && !"error".equals(s) && !"finished".equals(s);
    }

    private void startDsPolling() {
        if (dsPollTimeline.getStatus() != Timeline.Status.RUNNING) {
            dsPollTimeline.play();
        }
    }

    private void stopDsPolling() {
        if (dsPollTimeline.getStatus() == Timeline.Status.RUNNING) {
            dsPollTimeline.stop();
        }
    }

    private boolean ensureRemoteProtocolReady() {
        NasConfig nas = config.getNas();
        if (nas == null || !nas.isConfigured()) {
            fileStatusLabel.setText(I18n.t("nas.status.need_setup"));
            fileStatusLabel.setTextFill(Theme.ACCENT_AMBER);
            return false;
        }
        if (nas.getProtocol() == NasConfig.NasProtocol.SMB_STAGING) {
            fileStatusLabel.setText(I18n.t("nas.status.smb_only"));
            fileStatusLabel.setTextFill(Theme.ACCENT_AMBER);
            return false;
        }
        return true;
    }

    private boolean ensureDsmProtocolReady() {
        NasConfig nas = config.getNas();
        if (nas == null || !nas.isConfigured()) {
            dsStatusLabel.setText(I18n.t("nas.ds.need_config"));
            dsStatusLabel.setTextFill(Theme.ACCENT_AMBER);
            return false;
        }
        if (nas.getProtocol() != NasConfig.NasProtocol.DSM_API) {
            dsStatusLabel.setText(I18n.t("nas.ds.need_dsm"));
            dsStatusLabel.setTextFill(Theme.ACCENT_AMBER);
            return false;
        }
        return true;
    }

    private boolean handleInteractiveAuthOrTls(Throwable cause, Runnable retryAction) {
        if (cause instanceof NasTlsException) {
            NasTlsException tlsEx = (NasTlsException) cause;
            if (NasCertTrustDialog.showAndConfirm(ownerWindow(), tlsEx)) {
                config.getNas().setTrustedCertSha256(tlsEx.getSha256Fingerprint());
                config.save();
                retryAction.run();
                return true;
            }
            return false;
        }
        if (cause instanceof SynologyApiException && ((SynologyApiException) cause).isOtpRequired()) {
            String otp = NasOtpDialog.promptOtp(ownerWindow(), config.getNas().getUsername());
            if (otp != null && !otp.isEmpty()) {
                Thread t = new Thread(() -> {
                    try {
                        NasFileService.ConnectionTestResult res = taskManager.getNasFileService()
                                .testConnection(config.getNas(), null, otp);
                        if (res.isSavedTrustedDeviceToken()) {
                            config.save();
                        }
                        Platform.runLater(retryAction);
                    } catch (Exception ex) {
                        Platform.runLater(() -> Theme.showError(ownerWindow(),
                                I18n.t("nas.otp.fail_title"),
                                I18n.t("nas.otp.fail_msg", friendlyError(ex))));
                    }
                }, "ytdl-nas-otp-verify");
                t.setDaemon(true);
                t.start();
                return true;
            }
        }
        return false;
    }

    private static String friendlyError(Throwable cause) {
        if (cause == null) {
            return I18n.t("common.unknown_error");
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
