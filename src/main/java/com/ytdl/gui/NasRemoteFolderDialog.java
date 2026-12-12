package com.ytdl.gui;

import com.ytdl.nas.NasConfig;
import com.ytdl.nas.NasFileService;
import com.ytdl.nas.NasRemoteEntry;
import com.ytdl.nas.SynologyPathUtil;
import javafx.application.Platform;
import javafx.collections.FXCollections;
import javafx.collections.ObservableList;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.ListCell;
import javafx.scene.control.ListView;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;
import javafx.stage.Modality;
import javafx.stage.Stage;
import javafx.stage.Window;

import java.util.ArrayList;
import java.util.List;

/**
 * Bilingual lightweight modal JavaFX Synology NAS remote folder picker.
 */
public final class NasRemoteFolderDialog {

    private static final class FolderItem {
        final String name;
        final String path;
        final boolean share;

        FolderItem(String name, String path, boolean share) {
            this.name = name;
            this.path = path;
            this.share = share;
        }
    }

    private final NasFileService nasFileService;
    private final NasConfig nasConfig;
    private final String passwordOverride;

    private String currentPath;
    private String selectedPath;

    private final Stage stage;
    private final Label pathLabel;
    private final Label statusLabel;
    private final ObservableList<FolderItem> items = FXCollections.observableArrayList();
    private final ListView<FolderItem> folderList;
    private final Button upBtn;
    private final Button newFolderBtn;

    private NasRemoteFolderDialog(Window owner,
                                  NasFileService nasFileService,
                                  NasConfig nasConfig,
                                  String passwordOverride,
                                  String initialPath) {
        this.nasFileService = nasFileService;
        this.nasConfig = nasConfig;
        this.passwordOverride = passwordOverride;
        this.currentPath = (initialPath != null && !initialPath.trim().isEmpty())
                ? SynologyPathUtil.toFileStationPath(initialPath)
                : "/";

        this.stage = new Stage();
        stage.setTitle(I18n.t("nas_folder.title"));
        stage.initModality(Modality.APPLICATION_MODAL);
        if (owner != null) {
            stage.initOwner(owner);
        }
        Theme.applyStageIcon(stage);

        VBox root = new VBox(12);
        root.setPadding(new Insets(16, 18, 16, 18));
        root.getStyleClass().add("app-canvas");

        HBox top = new HBox(8);
        top.setAlignment(Pos.CENTER_LEFT);

        pathLabel = new Label(currentPath);
        pathLabel.getStyleClass().add("mono-text");
        pathLabel.setTextFill(Theme.ACCENT_CYAN);
        pathLabel.setMaxWidth(Double.MAX_VALUE);
        pathLabel.setStyle("-fx-background-color: #0E131B; -fx-border-color: #293345; "
                + "-fx-border-radius: 8px; -fx-background-radius: 8px; -fx-padding: 6 10 6 10;");
        HBox.setHgrow(pathLabel, Priority.ALWAYS);

        upBtn = Theme.secondaryButton(I18n.t("nas_folder.up"));
        upBtn.getStyleClass().add("btn-sm");
        upBtn.setOnAction(e -> {
            if (!"/".equals(currentPath)) {
                loadDirectory(SynologyPathUtil.parentPath(currentPath));
            }
        });

        Button refreshBtn = Theme.secondaryButton(I18n.t("common.refresh"));
        refreshBtn.getStyleClass().add("btn-sm");
        refreshBtn.setOnAction(e -> loadDirectory(currentPath));

        newFolderBtn = Theme.secondaryButton(I18n.t("nas_folder.new_folder"));
        newFolderBtn.getStyleClass().add("btn-sm");
        newFolderBtn.setOnAction(e -> promptCreateFolder());

        top.getChildren().addAll(pathLabel, upBtn, refreshBtn, newFolderBtn);

        folderList = new ListView<>(items);
        folderList.getStyleClass().add("dark-list");
        folderList.setFixedCellSize(36);
        folderList.setCellFactory(lv -> new ListCell<FolderItem>() {
            @Override
            protected void updateItem(FolderItem item, boolean empty) {
                super.updateItem(item, empty);
                if (empty || item == null) {
                    setText(null);
                    setGraphic(null);
                } else {
                    setGraphic(Icons.folder(15, item.share ? Theme.ACCENT_CYAN : Theme.ACCENT_AMBER));
                    setGraphicTextGap(10);
                    setText(item.share ? (item.name + I18n.t("nas_folder.share_suffix")) : item.name);
                }
            }
        });
        folderList.setOnMouseClicked(e -> {
            if (e.getClickCount() == 2) {
                FolderItem sel = folderList.getSelectionModel().getSelectedItem();
                if (sel != null) {
                    loadDirectory(sel.path);
                }
            }
        });
        VBox.setVgrow(folderList, Priority.ALWAYS);

        HBox footer = new HBox(10);
        footer.setAlignment(Pos.CENTER_LEFT);

        statusLabel = new Label(I18n.t("nas_folder.hint"));
        statusLabel.getStyleClass().add("subtle-label");
        statusLabel.setMaxWidth(Double.MAX_VALUE);
        HBox.setHgrow(statusLabel, Priority.ALWAYS);

        Button cancelBtn = Theme.secondaryButton(I18n.t("common.cancel"));
        cancelBtn.setOnAction(e -> {
            selectedPath = null;
            stage.close();
        });

        Button selectBtn = Theme.primaryButton(I18n.t("nas_folder.select"));
        selectBtn.setOnAction(e -> {
            FolderItem sel = folderList.getSelectionModel().getSelectedItem();
            if (sel != null) {
                selectedPath = sel.path;
            } else if (!"/".equals(currentPath)) {
                selectedPath = currentPath;
            } else {
                Theme.showInfo(stage, I18n.t("common.tip"), I18n.t("nas_folder.need_share"));
                return;
            }
            stage.close();
        });

        footer.getChildren().addAll(statusLabel, cancelBtn, selectBtn);
        root.getChildren().addAll(top, folderList, footer);

        Scene scene = new Scene(root, 580, 440);
        Theme.applyStylesheet(scene);
        stage.setScene(scene);
        stage.setMinWidth(500);
        stage.setMinHeight(380);

        loadDirectory(this.currentPath);
    }

    public static String chooseFolder(Window owner,
                                      NasFileService nasFileService,
                                      NasConfig nasConfig,
                                      String passwordOverride,
                                      String initialPath) {
        NasRemoteFolderDialog dialog = new NasRemoteFolderDialog(
                owner, nasFileService, nasConfig, passwordOverride, initialPath);
        dialog.stage.showAndWait();
        return dialog.selectedPath;
    }

    private void loadDirectory(final String targetDir) {
        final String normalized = SynologyPathUtil.toFileStationPath(targetDir);
        pathLabel.setText(normalized);
        statusLabel.setText(I18n.t("nas_folder.loading"));
        statusLabel.setTextFill(Theme.TEXT_SECONDARY);
        upBtn.setDisable("/".equals(normalized));
        newFolderBtn.setDisable("/".equals(normalized));
        items.clear();

        Thread t = new Thread(() -> {
            try {
                List<NasRemoteEntry> entries = nasFileService.listDirectory(nasConfig, passwordOverride, normalized);
                List<FolderItem> dirs = new ArrayList<>();
                for (NasRemoteEntry entry : entries) {
                    if (entry.isDirectory()) {
                        dirs.add(new FolderItem(entry.getName(), entry.getPath(), entry.isShareRoot()));
                    }
                }
                Platform.runLater(() -> {
                    currentPath = normalized;
                    pathLabel.setText(currentPath);
                    upBtn.setDisable("/".equals(currentPath));
                    newFolderBtn.setDisable("/".equals(currentPath));
                    items.setAll(dirs);
                    statusLabel.setText(I18n.t("nas_folder.loaded", dirs.size()));
                    statusLabel.setTextFill(Theme.TEXT_MUTED);
                });
            } catch (Exception ex) {
                Platform.runLater(() -> {
                    if (!"/".equals(normalized)) {
                        loadDirectory("/");
                        return;
                    }
                    statusLabel.setText(I18n.t("nas_folder.load_fail", ex.getMessage()));
                    statusLabel.setTextFill(Theme.ACCENT_RED);
                });
            }
        }, "ytdl-nas-folder-load");
        t.setDaemon(true);
        t.start();
    }

    private void promptCreateFolder() {
        if ("/".equals(currentPath)) {
            return;
        }
        String name = Theme.showInputDialog(stage, I18n.t("nas_folder.new_folder"),
                I18n.t("nas_folder.mkdir_prompt", currentPath), "");
        if (name == null || name.trim().isEmpty()) {
            return;
        }
        final String folderName = name.trim();
        statusLabel.setText(I18n.t("nas_folder.mkdir_running", folderName));
        Thread t = new Thread(() -> {
            try {
                nasFileService.createFolder(nasConfig, passwordOverride, currentPath, folderName, true);
                Platform.runLater(() -> loadDirectory(currentPath));
            } catch (Exception ex) {
                Platform.runLater(() -> {
                    Theme.showError(stage, I18n.t("common.error"),
                            I18n.t("nas_folder.mkdir_fail_msg", ex.getMessage()));
                    statusLabel.setText(I18n.t("nas_folder.mkdir_fail_status", ex.getMessage()));
                    statusLabel.setTextFill(Theme.ACCENT_RED);
                });
            }
        }, "ytdl-nas-folder-mkdir");
        t.setDaemon(true);
        t.start();
    }
}
