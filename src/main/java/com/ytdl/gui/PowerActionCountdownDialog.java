package com.ytdl.gui;

import com.ytdl.util.PowerActionManager;
import javafx.animation.KeyFrame;
import javafx.animation.Timeline;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.ProgressBar;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import javafx.stage.Modality;
import javafx.stage.Stage;
import javafx.stage.Window;
import javafx.util.Duration;

/**
 * 30-second cancelable safety countdown dialog shown before executing a post-queue
 * Sleep or Shutdown action.
 */
public final class PowerActionCountdownDialog {

    private static final int COUNTDOWN_SECONDS = 30;

    private final Stage stage;
    private Timeline countdownTimeline;
    private int secondsRemaining = COUNTDOWN_SECONDS;
    private boolean confirmed = false;

    private PowerActionCountdownDialog(Window owner, PowerActionManager.PostQueueAction action) {
        this.stage = new Stage();
        stage.setTitle(I18n.t("power.dialog.title"));
        stage.initModality(Modality.APPLICATION_MODAL);
        if (owner != null) {
            stage.initOwner(owner);
        }
        stage.setResizable(false);
        stage.setAlwaysOnTop(true);
        Theme.applyStageIcon(stage);

        String actionName = action == PowerActionManager.PostQueueAction.SHUTDOWN
                ? I18n.t("power.action.shutdown")
                : I18n.t("power.action.sleep");

        VBox root = new VBox(14);
        root.setPadding(new Insets(18, 20, 18, 20));
        root.getStyleClass().add("app-canvas");

        VBox card = new VBox(10);
        card.getStyleClass().add("surface-card");
        card.setPadding(new Insets(16, 18, 16, 18));

        Label heading = new Label(I18n.t("power.dialog.heading", actionName));
        heading.getStyleClass().add("section-heading");

        Label countdownLabel = new Label(I18n.t("power.dialog.countdown", actionName, secondsRemaining));
        countdownLabel.setWrapText(true);
        countdownLabel.setTextFill(Theme.PILL_AMBER_FG);
        countdownLabel.setStyle("-fx-font-size: 13px; -fx-font-weight: bold;");

        ProgressBar progressBar = new ProgressBar(1.0);
        progressBar.setMaxWidth(Double.MAX_VALUE);
        progressBar.setPrefHeight(8);

        card.getChildren().addAll(heading, countdownLabel, progressBar);

        HBox footer = new HBox(10);
        footer.setAlignment(Pos.CENTER_RIGHT);

        Region spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);

        Button cancelBtn = Theme.secondaryButton(I18n.t("power.dialog.cancel"));
        Button nowBtn = Theme.dangerButton(I18n.t("power.dialog.execute_now", actionName));

        footer.getChildren().addAll(spacer, cancelBtn, nowBtn);
        root.getChildren().addAll(card, footer);

        countdownTimeline = new Timeline(new KeyFrame(Duration.seconds(1), e -> {
            secondsRemaining--;
            progressBar.setProgress(Math.max(0.0, secondsRemaining / (double) COUNTDOWN_SECONDS));
            countdownLabel.setText(I18n.t("power.dialog.countdown", actionName, Math.max(0, secondsRemaining)));
            if (secondsRemaining <= 0) {
                countdownTimeline.stop();
                confirmed = true;
                stage.close();
            }
        }));
        countdownTimeline.setCycleCount(COUNTDOWN_SECONDS);

        cancelBtn.setOnAction(e -> {
            countdownTimeline.stop();
            confirmed = false;
            stage.close();
        });
        nowBtn.setOnAction(e -> {
            countdownTimeline.stop();
            confirmed = true;
            stage.close();
        });
        stage.setOnCloseRequest(e -> {
            countdownTimeline.stop();
            confirmed = false;
        });

        Scene scene = new Scene(root, 440, 210);
        Theme.applyStylesheet(scene);
        stage.setScene(scene);
        countdownTimeline.play();
    }

    /**
     * Displays the 30-second countdown dialog and returns {@code true} if the power action should proceed.
     */
    public static boolean awaitConfirmation(Window owner, PowerActionManager.PostQueueAction action) {
        if (action == null || action == PowerActionManager.PostQueueAction.NONE) {
            return false;
        }
        PowerActionCountdownDialog dialog = new PowerActionCountdownDialog(owner, action);
        dialog.stage.showAndWait();
        return dialog.confirmed;
    }
}
