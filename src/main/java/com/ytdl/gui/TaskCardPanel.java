package com.ytdl.gui;

import com.ytdl.util.FormatUtils;
import javafx.geometry.Pos;
import javafx.scene.control.Button;
import javafx.scene.control.ContextMenu;
import javafx.scene.control.Label;
import javafx.scene.control.MenuItem;
import javafx.scene.control.Tooltip;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import javafx.scene.paint.Color;

import java.io.File;
import java.util.Locale;

/**
 * Sleek JavaFX + AtlantaFX dark task card with glowing gradient progress bar,
 * real-time speed/ETA readout, resumable/NAS badges, context menu, and crisp action buttons.
 */
public final class TaskCardPanel extends VBox {

    public interface ActionHandler {
        void onPause(DownloadTask task);

        void onResume(DownloadTask task);

        void onRemove(DownloadTask task);

        default void onRefreshUrl(DownloadTask task) {
        }

        default void onUploadToNas(DownloadTask task) {
        }
    }

    private final DownloadTask task;
    private final Label titleLabel;
    private final Theme.PillBadge formatBadge;
    private final Theme.PillBadge resumeBadge;
    private final Theme.PillBadge nasSyncedBadge;

    private final Theme.SmoothProgressBar progressBar;
    private final Label percentLabel;

    private final Label statusDotLabel;
    private final Label metricsLabel;

    private final Button refreshUrlBtn;
    private final Button primaryActionBtn;
    private final Button openFolderBtn;
    private final Button removeBtn;

    public TaskCardPanel(DownloadTask task, ActionHandler handler) {
        super(10);
        this.task = task;
        getStyleClass().add("task-card");
        setMaxWidth(Double.MAX_VALUE);

        // Top row: Platform + Title + Badges (left) | Action Buttons (right)
        HBox topRow = new HBox(12);
        topRow.setAlignment(Pos.CENTER_LEFT);

        HBox titleCluster = new HBox(8);
        titleCluster.setAlignment(Pos.CENTER_LEFT);
        HBox.setHgrow(titleCluster, Priority.ALWAYS);

        boolean isBili = "Bilibili".equalsIgnoreCase(task.getPlatform());
        boolean isBt = task.isBtTask();
        boolean isDirect = task.isDirectTask();
        boolean isNasPull = task.isNasPullTask();
        boolean isNasUpload = task.isNasUploadTask();

        String badgeLabel = isNasPull ? I18n.t("task.badge.nas_pull")
                : (isNasUpload ? I18n.t("task.badge.nas_upload")
                : (isDirect ? I18n.t("task.badge.direct")
                : (isBt ? I18n.t("task.badge.bt")
                : (isBili ? I18n.t("task.badge.bili") : I18n.t("task.badge.youtube")))));
        String badgeClass = isNasPull ? "pill-cyan"
                : (isNasUpload ? "pill-violet"
                : (isDirect ? "pill-cyan" : (isBt ? "pill-violet" : (isBili ? "pill-pink" : "pill-red"))));

        Theme.PillBadge platformBadge = new Theme.PillBadge(badgeLabel, badgeClass);
        platformBadge.setMinWidth(Region.USE_PREF_SIZE);

        titleLabel = new Label(task.getTitle());
        titleLabel.setStyle("-fx-font-weight: bold; -fx-font-size: 13.5px; -fx-text-fill: #F1F5F9;");
        titleLabel.setMinWidth(60);

        formatBadge = new Theme.PillBadge(task.getFormatSummary(), "pill-slate");
        formatBadge.setMinWidth(Region.USE_PREF_SIZE);

        resumeBadge = new Theme.PillBadge(I18n.t("task.badge.resumed"), "pill-amber");
        resumeBadge.setMinWidth(Region.USE_PREF_SIZE);
        setNodeVisible(resumeBadge, false);

        nasSyncedBadge = new Theme.PillBadge(I18n.t("task.badge.nas_synced"), "pill-green");
        nasSyncedBadge.setMinWidth(Region.USE_PREF_SIZE);
        setNodeVisible(nasSyncedBadge, false);

        titleCluster.getChildren().addAll(platformBadge, titleLabel, formatBadge, resumeBadge, nasSyncedBadge);

        HBox actions = new HBox(6);
        actions.setAlignment(Pos.CENTER_RIGHT);
        actions.setMinWidth(Region.USE_PREF_SIZE);

        refreshUrlBtn = new Button(I18n.t("task.btn.refresh_url"));
        refreshUrlBtn.getStyleClass().addAll("btn-amber", "btn-sm");
        refreshUrlBtn.setTooltip(new Tooltip(I18n.t("task.btn.refresh_url_tip")));
        refreshUrlBtn.setOnAction(e -> handler.onRefreshUrl(task));
        setNodeVisible(refreshUrlBtn, false);

        primaryActionBtn = Theme.secondaryButton(I18n.t("task.btn.pause"));
        primaryActionBtn.getStyleClass().add("btn-sm");
        primaryActionBtn.setGraphicTextGap(5);
        primaryActionBtn.setOnAction(e -> {
            if (task.canPause()) {
                handler.onPause(task);
            } else if (task.canResume()) {
                handler.onResume(task);
            }
        });

        openFolderBtn = Theme.secondaryButton(I18n.t("task.btn.open_dir"));
        openFolderBtn.getStyleClass().add("btn-sm");
        openFolderBtn.setGraphic(Icons.folder(13, Theme.TEXT_SECONDARY));
        openFolderBtn.setGraphicTextGap(5);
        openFolderBtn.setOnAction(e -> openOutputDirectory());

        removeBtn = Theme.dangerGhostButton("");
        removeBtn.getStyleClass().add("btn-sm");
        removeBtn.setGraphic(Icons.close(13, Theme.TEXT_MUTED));
        removeBtn.setTooltip(new Tooltip(I18n.t("task.btn.remove_tip")));
        removeBtn.setOnAction(e -> handler.onRemove(task));

        actions.getChildren().addAll(refreshUrlBtn, primaryActionBtn, openFolderBtn, removeBtn);
        topRow.getChildren().addAll(titleCluster, actions);

        // Middle row: Smooth glowing gradient progress bar + percent readout
        HBox progressRow = new HBox(12);
        progressRow.setAlignment(Pos.CENTER_LEFT);

        progressBar = new Theme.SmoothProgressBar();
        HBox.setHgrow(progressBar, Priority.ALWAYS);

        percentLabel = new Label("0%");
        percentLabel.getStyleClass().add("mono-text");
        percentLabel.setMinWidth(44);
        percentLabel.setAlignment(Pos.CENTER_RIGHT);
        percentLabel.setTextFill(Theme.TEXT_PRIMARY);

        progressRow.getChildren().addAll(progressBar, percentLabel);

        // Bottom row: Status dot + Stage · Size · Speed · ETA
        HBox metaRow = new HBox(8);
        metaRow.setAlignment(Pos.CENTER_LEFT);

        statusDotLabel = new Label();
        statusDotLabel.setStyle("-fx-font-size: 11.5px; -fx-font-weight: bold;");
        statusDotLabel.setGraphicTextGap(6);
        statusDotLabel.setMinWidth(Region.USE_PREF_SIZE);

        metricsLabel = new Label();
        metricsLabel.setStyle("-fx-font-size: 12px;");
        metricsLabel.setTextFill(Theme.TEXT_SECONDARY);
        HBox.setHgrow(metricsLabel, Priority.ALWAYS);

        metaRow.getChildren().addAll(statusDotLabel, metricsLabel);

        getChildren().addAll(topRow, progressRow, metaRow);

        installContextMenu(handler, isDirect);
        updateFromTask();
    }

    private void installContextMenu(ActionHandler handler, boolean isDirect) {
        setOnContextMenuRequested(e -> {
            ContextMenu menu = new ContextMenu();
            if (isDirect && task.canResume()) {
                MenuItem refreshItem = new MenuItem(I18n.t("task.menu.refresh_url"));
                refreshItem.setOnAction(ev -> handler.onRefreshUrl(task));
                menu.getItems().add(refreshItem);
            }
            if (task.getStatus() == DownloadTask.Status.COMPLETED
                    && !task.isNasUploadTask()
                    && task.getTargetFilePath() != null
                    && new File(task.getTargetFilePath()).exists()) {
                MenuItem uploadItem = new MenuItem(I18n.t("task.menu.upload_nas"));
                uploadItem.setOnAction(ev -> handler.onUploadToNas(task));
                menu.getItems().add(uploadItem);
            }
            if (!menu.getItems().isEmpty()) {
                menu.show(this, e.getScreenX(), e.getScreenY());
            }
            e.consume();
        });
    }

    public DownloadTask getTask() {
        return task;
    }

    public void updateFromTask() {
        titleLabel.setText(truncate(task.getTitle(), 58));
        titleLabel.setTooltip(new Tooltip(task.getTitle()));

        String fmt = task.getFormatSummary();
        if (fmt != null && !fmt.isEmpty()) {
            formatBadge.setText(truncate(fmt, 26));
            formatBadge.setTooltip(new Tooltip(fmt));
            setNodeVisible(formatBadge, true);
        } else {
            setNodeVisible(formatBadge, false);
        }

        DownloadTask.Status status = task.getStatus();
        setNodeVisible(resumeBadge, task.isResumed() && status != DownloadTask.Status.COMPLETED);
        setNodeVisible(nasSyncedBadge, task.isNasRemoteUploaded() || task.isNasTransferCompleted());

        updateStatusAndBar(status);
        updateMetrics(status);
        updateButtons(status);
    }

    private void updateStatusAndBar(DownloadTask.Status status) {
        double frac = task.getProgressFraction();
        String pctText = frac >= 0 ? (task.getProgressPercent() + "%") : "--%";

        switch (status) {
            case DOWNLOADING:
                statusDotLabel.setGraphic(Icons.dot(8, Theme.ACCENT_BLUE));
                statusDotLabel.setTextFill(Theme.PILL_BLUE_FG);
                statusDotLabel.setText(I18n.t("task.status.downloading"));
                progressBar.setState(frac, "smooth-progress-bar-blue");
                percentLabel.setText(pctText);
                percentLabel.setTextFill(Theme.TEXT_PRIMARY);
                break;
            case MUXING:
                statusDotLabel.setGraphic(Icons.dot(8, Theme.ACCENT_VIOLET));
                statusDotLabel.setTextFill(Theme.PILL_VIOLET_FG);
                statusDotLabel.setText(I18n.t("task.status.muxing"));
                progressBar.setState(1.0, "smooth-progress-bar-violet");
                percentLabel.setText("99%");
                percentLabel.setTextFill(Theme.PILL_VIOLET_FG);
                break;
            case SEEDING:
                statusDotLabel.setGraphic(Icons.dot(8, Theme.ACCENT_CYAN));
                statusDotLabel.setTextFill(Theme.ACCENT_CYAN);
                statusDotLabel.setText(I18n.t("task.status.seeding"));
                progressBar.setState(1.0, "smooth-progress-bar-cyan");
                percentLabel.setText("100%");
                percentLabel.setTextFill(Theme.ACCENT_CYAN);
                break;
            case TRANSFERRING_TO_NAS:
                statusDotLabel.setGraphic(Icons.dot(8, Theme.ACCENT_CYAN));
                statusDotLabel.setTextFill(Theme.ACCENT_CYAN);
                statusDotLabel.setText(I18n.t("task.status.transfer_nas"));
                progressBar.setState(frac >= 0 ? frac : 0.0, "smooth-progress-bar-cyan");
                percentLabel.setText(pctText);
                percentLabel.setTextFill(Theme.ACCENT_CYAN);
                break;
            case UPLOADING_TO_NAS:
                statusDotLabel.setGraphic(Icons.dot(8, Theme.ACCENT_VIOLET));
                statusDotLabel.setTextFill(Theme.PILL_VIOLET_FG);
                statusDotLabel.setText(I18n.t("task.status.upload_nas"));
                progressBar.setState(frac >= 0 ? frac : 0.0, "smooth-progress-bar-violet");
                percentLabel.setText(pctText);
                percentLabel.setTextFill(Theme.PILL_VIOLET_FG);
                break;
            case STAGED_PENDING_NAS:
                statusDotLabel.setGraphic(Icons.dot(8, Theme.ACCENT_AMBER));
                statusDotLabel.setTextFill(Theme.PILL_AMBER_FG);
                statusDotLabel.setText(I18n.t("task.status.pending_nas"));
                progressBar.setState(Math.max(0.0, frac), "smooth-progress-bar-amber");
                percentLabel.setText(pctText);
                percentLabel.setTextFill(Theme.PILL_AMBER_FG);
                break;
            case PARSING:
                statusDotLabel.setGraphic(Icons.dot(8, Theme.ACCENT_CYAN));
                statusDotLabel.setTextFill(Theme.ACCENT_CYAN);
                statusDotLabel.setText(I18n.t("task.status.parsing"));
                progressBar.setState(0.12, "smooth-progress-bar-cyan");
                percentLabel.setText("...");
                percentLabel.setTextFill(Theme.TEXT_SECONDARY);
                break;
            case QUEUED:
                statusDotLabel.setGraphic(Icons.dot(8, Theme.TEXT_MUTED));
                statusDotLabel.setTextFill(Theme.TEXT_SECONDARY);
                statusDotLabel.setText(I18n.t("task.status.queued"));
                progressBar.setState(Math.max(0.0, frac), "smooth-progress-bar-muted");
                percentLabel.setText(pctText);
                percentLabel.setTextFill(Theme.TEXT_MUTED);
                break;
            case PAUSED:
                statusDotLabel.setGraphic(Icons.dot(8, Theme.ACCENT_AMBER));
                statusDotLabel.setTextFill(Theme.PILL_AMBER_FG);
                statusDotLabel.setText(I18n.t("task.status.paused"));
                progressBar.setState(Math.max(0.0, frac), "smooth-progress-bar-amber");
                percentLabel.setText(pctText);
                percentLabel.setTextFill(Theme.PILL_AMBER_FG);
                break;
            case COMPLETED:
                statusDotLabel.setGraphic(Icons.dot(8, Theme.ACCENT_GREEN));
                statusDotLabel.setTextFill(Theme.PILL_GREEN_FG);
                statusDotLabel.setText(I18n.t("task.status.completed"));
                progressBar.setState(1.0, "smooth-progress-bar-green");
                percentLabel.setText("100%");
                percentLabel.setTextFill(Theme.PILL_GREEN_FG);
                break;
            case FAILED:
                statusDotLabel.setGraphic(Icons.dot(8, Theme.ACCENT_RED));
                statusDotLabel.setTextFill(Theme.PILL_RED_FG);
                statusDotLabel.setText(I18n.t("task.status.failed"));
                progressBar.setState(Math.max(0.0, frac), "smooth-progress-bar-red");
                percentLabel.setText(pctText);
                percentLabel.setTextFill(Theme.PILL_RED_FG);
                break;
        }
    }

    private void updateMetrics(DownloadTask.Status status) {
        if (status == DownloadTask.Status.FAILED) {
            String err = task.getErrorMessage() != null ? task.getErrorMessage() : I18n.t("common.unknown_error");
            metricsLabel.setTextFill(Theme.PILL_RED_FG);
            metricsLabel.setText("·  " + truncate(err, 90));
            metricsLabel.setTooltip(new Tooltip(err));
            return;
        }

        metricsLabel.setTextFill(Theme.TEXT_SECONDARY);
        StringBuilder sb = new StringBuilder();
        if (task.getStageLabel() != null && !task.getStageLabel().isEmpty()) {
            sb.append("·  ").append(task.getStageLabel());
        }

        long dl = (status == DownloadTask.Status.TRANSFERRING_TO_NAS || status == DownloadTask.Status.UPLOADING_TO_NAS)
                ? task.getNasTransferredBytes()
                : task.getDownloadedBytes();
        long total = (status == DownloadTask.Status.TRANSFERRING_TO_NAS || status == DownloadTask.Status.UPLOADING_TO_NAS)
                ? task.getNasTotalBytes()
                : task.getTotalBytes();
        if (total > 0) {
            sb.append("   ·   ").append(FormatUtils.formatBytes(dl)).append(" / ").append(FormatUtils.formatBytes(total));
        } else if (dl > 0) {
            sb.append("   ·   ").append(FormatUtils.formatBytes(dl));
        }

        if (status == DownloadTask.Status.DOWNLOADING
                || status == DownloadTask.Status.TRANSFERRING_TO_NAS
                || status == DownloadTask.Status.UPLOADING_TO_NAS) {
            if (status == DownloadTask.Status.DOWNLOADING && task.isBtTask()) {
                sb.append("   ·   ↓ ").append(FormatUtils.formatSpeed(task.getSpeedBytesPerSec()));
                sb.append("  ↑ ").append(FormatUtils.formatSpeed(task.getUploadSpeedBytesPerSec()));
                sb.append("   ·   ").append(I18n.t("task.metric.peers", task.getPeerCount(), task.getSeedCount()));
            } else {
                sb.append("   ·   ").append(FormatUtils.formatSpeed(task.getSpeedBytesPerSec()));
            }
            if (task.getEtaSeconds() >= 0) {
                sb.append("   ·   ").append(I18n.t("task.metric.eta", FormatUtils.formatDuration(task.getEtaSeconds())));
            }
        } else if (status == DownloadTask.Status.SEEDING) {
            sb.append("   ·   ↑ ").append(FormatUtils.formatSpeed(task.getUploadSpeedBytesPerSec()));
            sb.append("   ·   ").append(I18n.t("task.metric.uploaded", FormatUtils.formatBytes(task.getTotalUploadedBytes())));
            sb.append(String.format(Locale.US, " (%.2fx)", task.getShareRatio()));
            sb.append("   ·   ").append(I18n.t("task.metric.peers_simple", task.getPeerCount()));
        }
        String text = sb.toString();
        metricsLabel.setText(text);
        metricsLabel.setTooltip(new Tooltip(text));
    }

    private void updateButtons(DownloadTask.Status status) {
        boolean showRefresh = task.isDirectTask() && task.isAuthExpired() && task.canResume();
        setNodeVisible(refreshUrlBtn, showRefresh);

        if (status == DownloadTask.Status.COMPLETED) {
            setNodeVisible(primaryActionBtn, false);
            setNodeVisible(openFolderBtn, true);
        } else if (status == DownloadTask.Status.SEEDING) {
            setNodeVisible(primaryActionBtn, true);
            primaryActionBtn.setGraphic(Icons.pause(11, Theme.TEXT_PRIMARY));
            primaryActionBtn.setText(I18n.t("task.btn.stop_seeding"));
            primaryActionBtn.getStyleClass().removeAll("btn-primary", "btn-secondary");
            primaryActionBtn.getStyleClass().add("btn-secondary");
            setNodeVisible(openFolderBtn, true);
        } else if (task.canPause()) {
            setNodeVisible(primaryActionBtn, true);
            primaryActionBtn.setGraphic(Icons.pause(11, Theme.TEXT_PRIMARY));
            primaryActionBtn.setText(I18n.t("task.btn.pause"));
            primaryActionBtn.getStyleClass().removeAll("btn-primary", "btn-secondary");
            primaryActionBtn.getStyleClass().add("btn-secondary");
            setNodeVisible(openFolderBtn, false);
        } else if (task.canResume()) {
            setNodeVisible(primaryActionBtn, true);
            primaryActionBtn.setGraphic(Icons.play(11, Color.WHITE));
            primaryActionBtn.setText(status == DownloadTask.Status.FAILED
                    ? I18n.t("task.btn.retry") : I18n.t("task.btn.resume"));
            primaryActionBtn.getStyleClass().removeAll("btn-primary", "btn-secondary");
            primaryActionBtn.getStyleClass().add("btn-primary");
            setNodeVisible(openFolderBtn, false);
        } else {
            setNodeVisible(primaryActionBtn, false);
            setNodeVisible(openFolderBtn, false);
        }
    }

    private void openOutputDirectory() {
        File target = task.getTargetFilePath() != null ? new File(task.getTargetFilePath()) : null;
        File dir;
        if (target != null && target.isDirectory()) {
            dir = target;
        } else if (target != null && target.getParentFile() != null) {
            dir = target.getParentFile();
        } else {
            dir = new File(task.getOutputDir());
        }
        Theme.openDirectoryInExplorer(dir);
    }

    private static void setNodeVisible(javafx.scene.Node n, boolean visible) {
        n.setVisible(visible);
        n.setManaged(visible);
    }

    private static String truncate(String text, int maxLen) {
        if (text == null || text.length() <= maxLen) {
            return text != null ? text : "";
        }
        return text.substring(0, maxLen - 3) + "...";
    }
}
