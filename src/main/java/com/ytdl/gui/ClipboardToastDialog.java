package com.ytdl.gui;

import com.ytdl.net.InputClassifier;
import javafx.animation.PauseTransition;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.geometry.Rectangle2D;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import javafx.stage.Screen;
import javafx.stage.Stage;
import javafx.stage.StageStyle;
import javafx.util.Duration;

import java.util.function.Consumer;

/**
 * Lightweight, non-blocking bottom-right floating toast shown when the clipboard watcher
 * detects a downloadable link (YouTube, Bilibili, Magnet, Torrent, or Direct File URL).
 */
public final class ClipboardToastDialog {

    private static Stage activeToast;

    private ClipboardToastDialog() {
    }

    public static void show(InputClassifier.Result detected,
                            Consumer<String> onDownloadLocal,
                            Consumer<String> onPushToNas) {
        if (detected == null || detected.getNormalizedInput() == null) {
            return;
        }
        closeActive();

        final String url = detected.getNormalizedInput();
        Stage toast = new Stage(StageStyle.UNDECORATED);
        toast.setAlwaysOnTop(true);
        toast.setResizable(false);
        activeToast = toast;

        VBox card = new VBox(10);
        card.getStyleClass().add("surface-card");
        card.setPadding(new Insets(14, 16, 14, 16));
        card.setStyle("-fx-background-color: #151B25; -fx-border-color: #3B82F6; -fx-border-width: 1.2; -fx-border-radius: 10; -fx-background-radius: 10;");

        HBox header = new HBox(8);
        header.setAlignment(Pos.CENTER_LEFT);

        Label title = new Label(I18n.t("clipboard.toast.title"));
        title.setStyle("-fx-font-weight: bold; -fx-font-size: 13px;");
        title.setTextFill(Theme.TEXT_PRIMARY);

        Theme.PillBadge badge = new Theme.PillBadge(typeLabel(detected.getType()), "pill-blue");

        Region spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);

        Button closeBtn = Theme.ghostButton("×");
        closeBtn.getStyleClass().add("btn-sm");
        closeBtn.setOnAction(e -> closeActive());

        header.getChildren().addAll(title, badge, spacer, closeBtn);

        String displayUrl = url.length() > 74 ? url.substring(0, 71) + "..." : url;
        Label urlLabel = new Label(displayUrl);
        urlLabel.getStyleClass().add("mono-text");
        urlLabel.setTextFill(Theme.TEXT_SECONDARY);
        urlLabel.setStyle("-fx-font-size: 11.5px;");
        urlLabel.setWrapText(true);

        HBox actions = new HBox(8);
        actions.setAlignment(Pos.CENTER_RIGHT);

        Button dismissBtn = Theme.ghostButton(I18n.t("clipboard.toast.ignore"));
        dismissBtn.getStyleClass().add("btn-sm");
        dismissBtn.setOnAction(e -> closeActive());

        Button nasBtn = Theme.secondaryButton(I18n.t("clipboard.toast.push_nas"));
        nasBtn.getStyleClass().add("btn-sm");
        nasBtn.setOnAction(e -> {
            closeActive();
            if (onPushToNas != null) {
                onPushToNas.accept(url);
            }
        });

        Button downloadBtn = Theme.primaryButton(I18n.t("clipboard.toast.download"));
        downloadBtn.getStyleClass().add("btn-sm");
        downloadBtn.setOnAction(e -> {
            closeActive();
            if (onDownloadLocal != null) {
                onDownloadLocal.accept(url);
            }
        });

        actions.getChildren().addAll(dismissBtn, nasBtn, downloadBtn);
        card.getChildren().addAll(header, urlLabel, actions);

        Scene scene = new Scene(card, 420, 134);
        Theme.applyStylesheet(scene);
        toast.setScene(scene);

        Rectangle2D bounds = Screen.getPrimary().getVisualBounds();
        toast.setX(bounds.getMaxX() - 440);
        toast.setY(bounds.getMaxY() - 156);

        PauseTransition autoHide = new PauseTransition(Duration.seconds(12));
        autoHide.setOnFinished(e -> {
            if (activeToast == toast) {
                closeActive();
            }
        });
        toast.setOnHidden(e -> autoHide.stop());
        toast.show();
        autoHide.play();
    }

    public static void closeActive() {
        if (activeToast != null) {
            try {
                activeToast.close();
            } catch (Exception ignored) {
            }
            activeToast = null;
        }
    }

    private static String typeLabel(InputClassifier.InputType type) {
        if (type == null) {
            return "URL";
        }
        switch (type) {
            case YOUTUBE:
                return "YouTube";
            case BILIBILI:
                return "Bilibili";
            case BITTORRENT:
                return "BT";
            case HLS_STREAM:
                return "HLS";
            case DIRECT_HTTP:
                return "HTTP";
            default:
                return "URL";
        }
    }
}
