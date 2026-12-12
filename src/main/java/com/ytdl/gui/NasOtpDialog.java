package com.ytdl.gui;

import javafx.application.Platform;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.TextField;
import javafx.scene.layout.HBox;
import javafx.scene.layout.VBox;
import javafx.stage.Modality;
import javafx.stage.Stage;
import javafx.stage.Window;

/**
 * Bilingual modal 6-digit Synology DSM 2-Step Verification (OTP) input dialog.
 */
public final class NasOtpDialog {

    private String otpCode;
    private final Stage stage;
    private final TextField otpField;
    private final Label errorLabel;

    private NasOtpDialog(Window owner, String username) {
        this.stage = new Stage();
        stage.setTitle(I18n.t("nas_otp.title"));
        stage.initModality(Modality.APPLICATION_MODAL);
        if (owner != null) {
            stage.initOwner(owner);
        }
        stage.setResizable(false);
        Theme.applyStageIcon(stage);

        VBox root = new VBox(14);
        root.setPadding(new Insets(18, 20, 18, 20));
        root.getStyleClass().add("app-canvas");

        VBox card = new VBox(10);
        card.getStyleClass().add("surface-card");
        card.setPadding(new Insets(16, 18, 14, 18));

        String userLabel = (username != null && !username.trim().isEmpty())
                ? I18n.t("nas_otp.account_named", username.trim())
                : I18n.t("nas_otp.account_default");
        Label title = new Label(I18n.t("nas_otp.heading", userLabel));
        title.getStyleClass().add("section-heading");

        Label desc = new Label(I18n.t("nas_otp.desc"));
        desc.setWrapText(true);
        desc.getStyleClass().add("muted-label");

        otpField = Theme.createDarkTextField(I18n.t("nas_otp.placeholder"));
        otpField.getStyleClass().add("mono-text");
        otpField.setOnAction(e -> submit());

        errorLabel = new Label(" ");
        errorLabel.setStyle("-fx-font-size: 12px;");
        errorLabel.setTextFill(Theme.ACCENT_RED);

        card.getChildren().addAll(title, desc, otpField, errorLabel);

        HBox footer = new HBox(10);
        footer.setAlignment(Pos.CENTER_RIGHT);

        Button cancelBtn = Theme.secondaryButton(I18n.t("common.cancel"));
        cancelBtn.setOnAction(e -> {
            otpCode = null;
            stage.close();
        });

        Button confirmBtn = Theme.primaryButton(I18n.t("nas_otp.confirm"));
        confirmBtn.setOnAction(e -> submit());

        footer.getChildren().addAll(cancelBtn, confirmBtn);
        root.getChildren().addAll(card, footer);

        Scene scene = new Scene(root, 450, 260);
        Theme.applyStylesheet(scene);
        stage.setScene(scene);

        Platform.runLater(otpField::requestFocus);
    }

    public static String promptOtp(Window owner, String username) {
        NasOtpDialog dialog = new NasOtpDialog(owner, username);
        dialog.stage.showAndWait();
        return dialog.otpCode;
    }

    private void submit() {
        String code = otpField.getText().trim().replace(" ", "");
        if (code.length() < 6) {
            errorLabel.setText(I18n.t("nas_otp.err_short"));
            return;
        }
        this.otpCode = code;
        stage.close();
    }
}
