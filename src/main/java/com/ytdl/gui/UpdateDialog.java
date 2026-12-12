package com.ytdl.gui;

import com.ytdl.net.ProxyConfig;
import com.ytdl.update.PortableSelfUpdater;
import com.ytdl.update.UpdateInfo;
import com.ytdl.util.FormatUtils;
import javafx.application.Platform;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.ProgressBar;
import javafx.scene.control.TextArea;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import javafx.stage.Modality;
import javafx.stage.Stage;
import javafx.stage.Window;

import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Bilingual modal update notification dialog displaying release version, changelog,
 * direct portable download, and seamless in-place update & restart for portable installs.
 */
public final class UpdateDialog {

    public enum Action {
        APPLY_PORTABLE_RESTART,
        DOWNLOAD_PORTABLE,
        OPEN_RELEASE_PAGE,
        SKIP_VERSION,
        LATER
    }

    public static final class DialogResult {
        private final Action action;
        private final PortableSelfUpdater.PreparedUpdate preparedUpdate;

        public DialogResult(Action action, PortableSelfUpdater.PreparedUpdate preparedUpdate) {
            this.action = action != null ? action : Action.LATER;
            this.preparedUpdate = preparedUpdate;
        }

        public Action getAction() {
            return action;
        }

        public PortableSelfUpdater.PreparedUpdate getPreparedUpdate() {
            return preparedUpdate;
        }
    }

    private Action result = Action.LATER;
    private PortableSelfUpdater.PreparedUpdate preparedUpdate;
    private final Stage stage;
    private final AtomicBoolean updateCancelled = new AtomicBoolean(false);
    private volatile boolean selfUpdating = false;

    private UpdateDialog(Window owner, UpdateInfo info, ProxyConfig proxyConfig) {
        this.stage = new Stage();
        stage.setTitle(I18n.t("update.dialog.title"));
        stage.initModality(Modality.APPLICATION_MODAL);
        if (owner != null) {
            stage.initOwner(owner);
        }
        stage.setResizable(true);
        stage.setMinWidth(540);
        stage.setMinHeight(410);
        Theme.applyStageIcon(stage);

        Path portableDir = PortableSelfUpdater.detectPortableInstallDir();
        boolean canSelfUpdate = portableDir != null && info.hasDirectAssetDownload();

        VBox root = new VBox(14);
        root.setPadding(new Insets(18, 20, 18, 20));
        root.getStyleClass().add("app-canvas");

        // Header banner card
        VBox headerCard = new VBox(8);
        headerCard.getStyleClass().add("surface-card");
        headerCard.setPadding(new Insets(16, 18, 14, 18));

        HBox titleRow = new HBox(10);
        titleRow.setAlignment(Pos.CENTER_LEFT);

        Label heading = new Label(I18n.t("update.dialog.heading", info.getLatestVersion()));
        heading.getStyleClass().add("section-heading");

        Theme.PillBadge versionBadge = new Theme.PillBadge(
                "v" + info.getCurrentVersion() + "  ->  v" + info.getLatestVersion(),
                "pill-green");

        Region titleSpacer = new Region();
        HBox.setHgrow(titleSpacer, Priority.ALWAYS);

        titleRow.getChildren().addAll(heading, titleSpacer, versionBadge);

        StringBuilder meta = new StringBuilder();
        if (!info.getPublishedAt().isEmpty()) {
            meta.append(I18n.t("update.dialog.published", info.getPublishedAt()));
        }
        if (info.hasDirectAssetDownload()) {
            if (meta.length() > 0) {
                meta.append("  •  ");
            }
            String sizePart = info.getAssetSizeBytes() > 0
                    ? " (" + FormatUtils.formatBytes(info.getAssetSizeBytes()) + ")"
                    : "";
            meta.append(I18n.t("update.dialog.asset", info.getAssetName() + sizePart));
        }
        Label metaLabel = new Label(meta.toString());
        metaLabel.getStyleClass().add("muted-label");
        metaLabel.setWrapText(true);

        Label hintLabel = new Label(I18n.t("update.dialog.portable_hint"));
        hintLabel.setStyle("-fx-font-size: 12px;");
        hintLabel.setTextFill(Theme.ACCENT_CYAN);
        hintLabel.setWrapText(true);

        headerCard.getChildren().addAll(titleRow, metaLabel, hintLabel);

        // Release notes area
        Label notesTitle = new Label(I18n.t("update.dialog.notes_label"));
        notesTitle.getStyleClass().add("muted-label");

        String notesBody = info.getReleaseNotes();
        if (notesBody == null || notesBody.trim().isEmpty()) {
            notesBody = I18n.t("update.dialog.notes_empty");
        }
        TextArea notesArea = new TextArea(notesBody);
        notesArea.setEditable(false);
        notesArea.setWrapText(true);
        notesArea.getStyleClass().add("dark-textarea");
        notesArea.setPrefRowCount(8);
        VBox.setVgrow(notesArea, Priority.ALWAYS);

        // Inline self-update progress box (hidden until triggered)
        VBox progressBox = new VBox(6);
        progressBox.setVisible(false);
        progressBox.setManaged(false);
        Label progressStatusLabel = new Label("");
        progressStatusLabel.setStyle("-fx-font-size: 12px;");
        progressStatusLabel.setTextFill(Theme.PILL_BLUE_FG);
        progressStatusLabel.setWrapText(true);
        ProgressBar progressBar = new ProgressBar(0.0);
        progressBar.setMaxWidth(Double.MAX_VALUE);
        progressBar.setPrefHeight(8);
        progressBox.getChildren().addAll(progressStatusLabel, progressBar);

        // Action footer
        HBox footer = new HBox(10);
        footer.setAlignment(Pos.CENTER_RIGHT);

        Button skipBtn = Theme.ghostButton(I18n.t("update.dialog.skip"));
        skipBtn.setOnAction(e -> {
            result = Action.SKIP_VERSION;
            stage.close();
        });

        Region footerSpacer = new Region();
        HBox.setHgrow(footerSpacer, Priority.ALWAYS);

        Button laterBtn = Theme.secondaryButton(I18n.t("update.dialog.later"));
        laterBtn.setOnAction(e -> {
            updateCancelled.set(true);
            result = Action.LATER;
            stage.close();
        });

        Button openPageBtn = Theme.secondaryButton(I18n.t("update.dialog.open_page"));
        openPageBtn.setOnAction(e -> {
            result = Action.OPEN_RELEASE_PAGE;
            stage.close();
        });

        footer.getChildren().addAll(skipBtn, footerSpacer, laterBtn, openPageBtn);

        if (info.hasDirectAssetDownload()) {
            Button downloadOnlyBtn = canSelfUpdate
                    ? Theme.secondaryButton(I18n.t("update.dialog.download_only"))
                    : Theme.primaryButton(I18n.t("update.dialog.download_now"));
            downloadOnlyBtn.setOnAction(e -> {
                result = Action.DOWNLOAD_PORTABLE;
                stage.close();
            });
            footer.getChildren().add(downloadOnlyBtn);

            if (canSelfUpdate) {
                Button selfUpdateBtn = Theme.primaryButton(I18n.t("update.dialog.self_update"));
                selfUpdateBtn.setOnAction(e -> {
                    if (selfUpdating) {
                        return;
                    }
                    selfUpdating = true;
                    updateCancelled.set(false);
                    skipBtn.setDisable(true);
                    openPageBtn.setDisable(true);
                    downloadOnlyBtn.setDisable(true);
                    selfUpdateBtn.setDisable(true);
                    laterBtn.setText(I18n.t("common.cancel"));
                    progressBox.setVisible(true);
                    progressBox.setManaged(true);
                    progressBar.setProgress(ProgressBar.INDETERMINATE_PROGRESS);
                    progressStatusLabel.setTextFill(Theme.PILL_BLUE_FG);
                    progressStatusLabel.setText(I18n.t("update.self.downloading", "0 B",
                            info.getAssetSizeBytes() > 0 ? FormatUtils.formatBytes(info.getAssetSizeBytes()) : "?"));

                    Thread worker = new Thread(() -> {
                        try {
                            PortableSelfUpdater updater = new PortableSelfUpdater(proxyConfig);
                            PortableSelfUpdater.PreparedUpdate staged = updater.downloadAndStage(
                                    info,
                                    portableDir,
                                    (stageKey, done, total) -> Platform.runLater(() -> {
                                        if ("downloading".equals(stageKey)) {
                                            if (total > 0) {
                                                progressBar.setProgress(Math.min(1.0, done / (double) total));
                                                progressStatusLabel.setText(I18n.t("update.self.downloading",
                                                        FormatUtils.formatBytes(done), FormatUtils.formatBytes(total)));
                                            } else {
                                                progressBar.setProgress(ProgressBar.INDETERMINATE_PROGRESS);
                                                progressStatusLabel.setText(I18n.t("update.self.downloading",
                                                        FormatUtils.formatBytes(done), "?"));
                                            }
                                        } else if ("verifying".equals(stageKey)) {
                                            progressBar.setProgress(ProgressBar.INDETERMINATE_PROGRESS);
                                            progressStatusLabel.setText(I18n.t("update.self.verifying"));
                                        } else if ("extracting".equals(stageKey)) {
                                            progressBar.setProgress(ProgressBar.INDETERMINATE_PROGRESS);
                                            progressStatusLabel.setText(I18n.t("update.self.extracting"));
                                        }
                                    }),
                                    updateCancelled
                            );
                            Platform.runLater(() -> {
                                this.preparedUpdate = staged;
                                this.result = Action.APPLY_PORTABLE_RESTART;
                                stage.close();
                            });
                        } catch (Exception ex) {
                            String msg = ex.getMessage() != null ? ex.getMessage() : ex.getClass().getSimpleName();
                            Platform.runLater(() -> {
                                selfUpdating = false;
                                if (updateCancelled.get()) {
                                    return;
                                }
                                skipBtn.setDisable(false);
                                openPageBtn.setDisable(false);
                                downloadOnlyBtn.setDisable(false);
                                selfUpdateBtn.setDisable(false);
                                laterBtn.setText(I18n.t("update.dialog.later"));
                                progressBar.setProgress(0.0);
                                progressStatusLabel.setTextFill(Theme.ACCENT_RED);
                                progressStatusLabel.setText(I18n.t("update.self.fail", msg));
                            });
                        }
                    }, "ytdl-portable-self-updater");
                    worker.setDaemon(true);
                    worker.start();
                });
                footer.getChildren().add(selfUpdateBtn);
            }
        }

        stage.setOnCloseRequest(e -> updateCancelled.set(true));

        root.getChildren().addAll(headerCard, notesTitle, notesArea, progressBox, footer);

        Scene scene = new Scene(root, 620, 470);
        Theme.applyStylesheet(scene);
        stage.setScene(scene);
    }

    public static DialogResult showDialog(Window owner, UpdateInfo info, ProxyConfig proxyConfig) {
        if (info == null) {
            return new DialogResult(Action.LATER, null);
        }
        UpdateDialog dialog = new UpdateDialog(owner, info, proxyConfig);
        dialog.stage.showAndWait();
        return new DialogResult(dialog.result, dialog.preparedUpdate);
    }
}
