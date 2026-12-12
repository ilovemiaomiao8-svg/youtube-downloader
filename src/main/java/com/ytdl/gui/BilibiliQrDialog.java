package com.ytdl.gui;

import com.ytdl.DownloadService;
import com.ytdl.bilibili.BilibiliQrLogin;
import javafx.application.Platform;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.image.Image;
import javafx.scene.image.ImageView;
import javafx.scene.layout.HBox;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import javafx.stage.Modality;
import javafx.stage.Stage;
import javafx.stage.Window;

import java.awt.image.BufferedImage;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Bilingual dark-themed JavaFX modal dialog rendering an in-app Bilibili QR code.
 */
public final class BilibiliQrDialog {

    private final DownloadService service;
    private final Stage stage;
    private final ImageView qrImageView;
    private final Label qrPlaceholderLabel;
    private final Label statusLabel;
    private final Button refreshBtn;
    private final AtomicBoolean cancelled = new AtomicBoolean(false);
    private boolean loginSucceeded = false;
    private Thread workerThread;

    public BilibiliQrDialog(Window owner, DownloadService service) {
        this.service = service;
        this.stage = new Stage();
        stage.setTitle(I18n.t("bili_qr.title"));
        stage.initModality(Modality.APPLICATION_MODAL);
        if (owner != null) {
            stage.initOwner(owner);
        }
        stage.setResizable(false);
        Theme.applyStageIcon(stage);

        VBox root = new VBox(16);
        root.setAlignment(Pos.CENTER);
        root.setPadding(new Insets(24, 28, 22, 28));
        root.getStyleClass().add("app-canvas");

        Label title = new Label(I18n.t("bili_qr.heading"));
        title.getStyleClass().add("section-heading");

        StackPane qrFrame = new StackPane();
        qrFrame.setPrefSize(244, 244);
        qrFrame.setMinSize(244, 244);
        qrFrame.setMaxSize(244, 244);
        qrFrame.setStyle("-fx-background-color: #FFFFFF; -fx-background-radius: 14px; "
                + "-fx-border-color: #303B50; -fx-border-radius: 14px; -fx-padding: 10;");

        qrImageView = new ImageView();
        qrImageView.setFitWidth(220);
        qrImageView.setFitHeight(220);
        qrImageView.setPreserveRatio(true);
        qrImageView.setSmooth(true);

        qrPlaceholderLabel = new Label(I18n.t("bili_qr.generating"));
        qrPlaceholderLabel.setStyle("-fx-text-fill: #64748B; -fx-font-size: 12px;");

        qrFrame.getChildren().addAll(qrImageView, qrPlaceholderLabel);

        statusLabel = new Label(I18n.t("bili_qr.connecting"));
        statusLabel.setStyle("-fx-font-size: 12.5px;");
        statusLabel.setTextFill(Theme.TEXT_SECONDARY);
        statusLabel.setWrapText(true);
        statusLabel.setMaxWidth(260);
        statusLabel.setAlignment(Pos.CENTER);

        HBox footer = new HBox(10);
        footer.setAlignment(Pos.CENTER);

        refreshBtn = Theme.secondaryButton(I18n.t("bili_qr.refresh"));
        refreshBtn.setOnAction(e -> startLoginFlow());

        Button cancelBtn = Theme.ghostButton(I18n.t("common.cancel"));
        cancelBtn.setOnAction(e -> {
            cancelAndStopWorker();
            stage.close();
        });

        footer.getChildren().addAll(refreshBtn, cancelBtn);
        root.getChildren().addAll(title, qrFrame, statusLabel, footer);

        Scene scene = new Scene(root, 324, 396);
        Theme.applyStylesheet(scene);
        stage.setScene(scene);

        stage.setOnCloseRequest(e -> cancelAndStopWorker());
        startLoginFlow();
    }

    public void showAndWait() {
        stage.showAndWait();
    }

    public boolean isLoginSucceeded() {
        return loginSucceeded;
    }

    private void cancelAndStopWorker() {
        cancelled.set(true);
        if (workerThread != null) {
            workerThread.interrupt();
        }
    }

    private void startLoginFlow() {
        cancelAndStopWorker();
        cancelled.set(false);
        refreshBtn.setDisable(true);
        qrImageView.setImage(null);
        qrPlaceholderLabel.setVisible(true);
        statusLabel.setTextFill(Theme.TEXT_SECONDARY);
        statusLabel.setText(I18n.t("bili_qr.connecting"));

        workerThread = new Thread(() -> {
            try {
                service.loginBilibiliForGui(new BilibiliQrLogin.GuiQrCallback() {
                    @Override
                    public void onQrReady(BufferedImage qrImage, String loginUrl) {
                        Image fxImg = Theme.toFxImage(qrImage);
                        Platform.runLater(() -> {
                            qrPlaceholderLabel.setVisible(false);
                            qrImageView.setImage(fxImg);
                            refreshBtn.setDisable(false);
                        });
                    }

                    @Override
                    public void onStatusChange(String statusMessage) {
                        Platform.runLater(() -> {
                            statusLabel.setTextFill(Theme.PILL_BLUE_FG);
                            statusLabel.setText(statusMessage);
                        });
                    }

                    @Override
                    public boolean isCancelled() {
                        return cancelled.get() || Thread.currentThread().isInterrupted();
                    }
                });
                loginSucceeded = true;
                Platform.runLater(stage::close);
            } catch (Exception ex) {
                if (!cancelled.get()) {
                    Platform.runLater(() -> {
                        statusLabel.setTextFill(Theme.PILL_RED_FG);
                        statusLabel.setText(ex.getMessage() != null ? ex.getMessage() : I18n.t("bili_qr.fail"));
                        refreshBtn.setDisable(false);
                    });
                }
            }
        }, "ytdl-bili-qr");
        workerThread.setDaemon(true);
        workerThread.start();
    }
}
