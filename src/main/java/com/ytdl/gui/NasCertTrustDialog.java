package com.ytdl.gui;

import com.ytdl.nas.security.NasTlsException;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.TextArea;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;
import javafx.stage.Modality;
import javafx.stage.Stage;
import javafx.stage.Window;

import java.text.SimpleDateFormat;
import java.util.Date;

/**
 * Bilingual modal TOFU TLS certificate fingerprint confirmation dialog for Synology NAS.
 */
public final class NasCertTrustDialog {

    private boolean trusted = false;
    private final Stage stage;

    private NasCertTrustDialog(Window owner, NasTlsException ex) {
        this.stage = new Stage();
        stage.setTitle(ex.isFingerprintChanged()
                ? I18n.t("nas_cert.title_changed") : I18n.t("nas_cert.title_new"));
        stage.initModality(Modality.APPLICATION_MODAL);
        if (owner != null) {
            stage.initOwner(owner);
        }
        Theme.applyStageIcon(stage);

        VBox root = new VBox(14);
        root.setPadding(new Insets(18, 20, 18, 20));
        root.getStyleClass().add("app-canvas");

        VBox banner = new VBox(4);
        banner.getStyleClass().add(ex.isFingerprintChanged() ? "notice-bar-red" : "notice-bar-amber");
        Label bannerTitle = new Label(ex.isFingerprintChanged()
                ? I18n.t("nas_cert.banner_changed_title")
                : I18n.t("nas_cert.banner_new_title"));
        bannerTitle.setStyle("-fx-font-weight: bold; -fx-font-size: 13px;");
        bannerTitle.setTextFill(ex.isFingerprintChanged() ? Theme.PILL_RED_FG : Theme.PILL_AMBER_FG);

        Label bannerSub = new Label(ex.isFingerprintChanged()
                ? I18n.t("nas_cert.banner_changed_sub")
                : I18n.t("nas_cert.banner_new_sub"));
        bannerSub.setWrapText(true);
        bannerSub.setStyle("-fx-font-size: 12px;");
        bannerSub.setTextFill(Theme.TEXT_PRIMARY);
        banner.getChildren().addAll(bannerTitle, bannerSub);

        VBox detailsCard = new VBox(8);
        detailsCard.getStyleClass().add("surface-card");
        detailsCard.setPadding(new Insets(14, 16, 14, 16));
        VBox.setVgrow(detailsCard, Priority.ALWAYS);

        detailsCard.getChildren().addAll(
                detailRow(I18n.t("nas_cert.row.target"), ex.getHost() + (ex.getPort() > 0 ? ":" + ex.getPort() : "")),
                detailRow(I18n.t("nas_cert.row.subject"), fallback(ex.getSubjectDn(), I18n.t("nas_cert.unknown_paren"))),
                detailRow(I18n.t("nas_cert.row.issuer"), fallback(ex.getIssuerDn(), I18n.t("nas_cert.unknown_paren"))),
                detailRow(I18n.t("nas_cert.row.validity"),
                        formatDate(ex.getNotBefore()) + I18n.t("nas_cert.validity_sep") + formatDate(ex.getNotAfter()))
        );

        Label fpLbl = new Label(ex.isFingerprintChanged() ? I18n.t("nas_cert.fp_new") : I18n.t("nas_cert.fp_cur"));
        fpLbl.getStyleClass().add("form-label");
        fpLbl.setPadding(new Insets(6, 0, 0, 0));
        detailsCard.getChildren().addAll(fpLbl,
                createMonoBox(ex.getSha256Fingerprint(), ex.isFingerprintChanged() ? "#FDA4AF" : "#22D3EE"));

        if (ex.isFingerprintChanged() && !ex.getExpectedFingerprint().isEmpty()) {
            Label oldLbl = new Label(I18n.t("nas_cert.fp_old"));
            oldLbl.getStyleClass().add("form-label");
            oldLbl.setPadding(new Insets(4, 0, 0, 0));
            detailsCard.getChildren().addAll(oldLbl, createMonoBox(ex.getExpectedFingerprint(), "#94A3B8"));
        }

        HBox footer = new HBox(10);
        footer.setAlignment(Pos.CENTER_RIGHT);

        Button cancelBtn = Theme.secondaryButton(I18n.t("nas_cert.cancel"));
        cancelBtn.setOnAction(e -> {
            trusted = false;
            stage.close();
        });

        Button trustBtn = ex.isFingerprintChanged()
                ? Theme.dangerButton(I18n.t("nas_cert.trust_changed"))
                : Theme.primaryButton(I18n.t("nas_cert.trust_new"));
        trustBtn.setOnAction(e -> {
            trusted = true;
            stage.close();
        });

        footer.getChildren().addAll(cancelBtn, trustBtn);
        root.getChildren().addAll(banner, detailsCard, footer);

        Scene scene = new Scene(root, 600, ex.isFingerprintChanged() ? 470 : 410);
        Theme.applyStylesheet(scene);
        stage.setScene(scene);
        stage.setMinWidth(540);
        stage.setMinHeight(380);
    }

    public static boolean showAndConfirm(Window owner, NasTlsException tlsException) {
        if (tlsException == null) {
            return false;
        }
        NasCertTrustDialog dialog = new NasCertTrustDialog(owner, tlsException);
        dialog.stage.showAndWait();
        return dialog.trusted;
    }

    private static HBox detailRow(String key, String value) {
        HBox row = new HBox(10);
        row.setAlignment(Pos.CENTER_LEFT);
        Label k = new Label(key);
        k.setMinWidth(130);
        k.setPrefWidth(130);
        k.setStyle("-fx-font-size: 12px; -fx-font-weight: bold;");
        k.setTextFill(Theme.TEXT_MUTED);

        Label v = new Label(value);
        v.setStyle("-fx-font-size: 12px;");
        v.setTextFill(Theme.TEXT_PRIMARY);
        v.setWrapText(true);
        HBox.setHgrow(v, Priority.ALWAYS);

        row.getChildren().addAll(k, v);
        return row;
    }

    private static TextArea createMonoBox(String text, String hexColor) {
        TextArea area = new TextArea(text != null ? text : "");
        area.setEditable(false);
        area.setWrapText(true);
        area.setPrefRowCount(2);
        area.setMaxHeight(62);
        area.getStyleClass().add("mono-text");
        area.setStyle("-fx-control-inner-background: #0E131B; -fx-text-fill: " + hexColor
                + "; -fx-border-color: #293345; -fx-border-radius: 8px; -fx-background-radius: 8px;");
        return area;
    }

    private static String formatDate(Date date) {
        if (date == null) {
            return I18n.t("common.unknown");
        }
        return new SimpleDateFormat("yyyy-MM-dd HH:mm").format(date);
    }

    private static String fallback(String s, String def) {
        return (s != null && !s.trim().isEmpty()) ? s.trim() : def;
    }
}
