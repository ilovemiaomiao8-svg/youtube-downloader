package com.ytdl.gui;

import com.ytdl.update.UpdateInfo;
import com.ytdl.util.FormatUtils;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.TextArea;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import javafx.stage.Modality;
import javafx.stage.Stage;
import javafx.stage.Window;

/**
 * Bilingual modal update notification dialog displaying release version, changelog,
 * and direct one-click portable download or GitHub Release page actions.
 */
public final class UpdateDialog {

    public enum Action {
        DOWNLOAD_PORTABLE,
        OPEN_RELEASE_PAGE,
        SKIP_VERSION,
        LATER
    }

    private Action result = Action.LATER;
    private final Stage stage;

    private UpdateDialog(Window owner, UpdateInfo info) {
        this.stage = new Stage();
        stage.setTitle(I18n.t("update.dialog.title"));
        stage.initModality(Modality.APPLICATION_MODAL);
        if (owner != null) {
            stage.initOwner(owner);
        }
        stage.setResizable(true);
        stage.setMinWidth(520);
        stage.setMinHeight(380);
        Theme.applyStageIcon(stage);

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
            Button downloadBtn = Theme.primaryButton(I18n.t("update.dialog.download_now"));
            downloadBtn.setOnAction(e -> {
                result = Action.DOWNLOAD_PORTABLE;
                stage.close();
            });
            footer.getChildren().add(downloadBtn);
        }

        root.getChildren().addAll(headerCard, notesTitle, notesArea, footer);

        Scene scene = new Scene(root, 580, 440);
        Theme.applyStylesheet(scene);
        stage.setScene(scene);
    }

    public static Action showDialog(Window owner, UpdateInfo info) {
        if (info == null) {
            return Action.LATER;
        }
        UpdateDialog dialog = new UpdateDialog(owner, info);
        dialog.stage.showAndWait();
        return dialog.result;
    }
}
