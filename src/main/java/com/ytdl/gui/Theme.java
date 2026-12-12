package com.ytdl.gui;

import atlantafx.base.theme.PrimerDark;
import javafx.application.Application;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.Scene;
import javafx.scene.control.Alert;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonBar;
import javafx.scene.control.ButtonType;
import javafx.scene.control.DialogPane;
import javafx.scene.control.Label;
import javafx.scene.control.TextField;
import javafx.scene.control.TextInputDialog;
import javafx.scene.image.Image;
import javafx.scene.image.PixelWriter;
import javafx.scene.image.WritableImage;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import javafx.scene.paint.Color;
import javafx.stage.Stage;
import javafx.stage.Window;

import java.awt.Desktop;
import java.awt.image.BufferedImage;
import java.io.File;
import java.net.URI;
import java.net.URL;
import java.util.Optional;

/**
 * AtlantaFX (PrimerDark) theme manager, color palette constants, and reusable JavaFX UI builders.
 */
public final class Theme {

    public static final String STYLESHEET_RESOURCE = "/com/ytdl/gui/styles.css";

    // Core dark palette (used for dynamic JavaFX Color references & vector icons)
    public static final Color BG_CANVAS = Color.web("#0D1117");
    public static final Color BG_SIDEBAR = Color.web("#11161F");
    public static final Color BG_CARD = Color.web("#151B25");
    public static final Color BG_INPUT = Color.web("#0E131B");
    public static final Color BG_ELEVATED = Color.web("#1D2534");

    public static final Color TEXT_PRIMARY = Color.web("#F1F5F9");
    public static final Color TEXT_SECONDARY = Color.web("#94A3B8");
    public static final Color TEXT_MUTED = Color.web("#64748B");

    public static final Color ACCENT_BLUE = Color.web("#3B82F6");
    public static final Color ACCENT_VIOLET = Color.web("#6366F1");
    public static final Color ACCENT_CYAN = Color.web("#22D3EE");
    public static final Color ACCENT_GREEN = Color.web("#10B981");
    public static final Color ACCENT_AMBER = Color.web("#F59E0B");
    public static final Color ACCENT_RED = Color.web("#F43F5E");
    public static final Color ACCENT_PINK = Color.web("#FB7299");

    public static final Color PILL_BLUE_FG = Color.web("#93C5FD");
    public static final Color PILL_VIOLET_FG = Color.web("#A5B4FC");
    public static final Color PILL_GREEN_FG = Color.web("#6EE7B7");
    public static final Color PILL_AMBER_FG = Color.web("#FCD34D");
    public static final Color PILL_RED_FG = Color.web("#FDA4AF");

    private Theme() {
    }

    /**
     * Installs AtlantaFX PrimerDark globally as the JavaFX user-agent stylesheet.
     */
    public static void installApplicationTheme() {
        Application.setUserAgentStylesheet(new PrimerDark().getUserAgentStylesheet());
    }

    /**
     * Applies YTDL Studio's custom stylesheet to a Scene.
     */
    public static void applyStylesheet(Scene scene) {
        if (scene == null) {
            return;
        }
        URL cssUrl = Theme.class.getResource(STYLESHEET_RESOURCE);
        if (cssUrl != null) {
            String ext = cssUrl.toExternalForm();
            if (!scene.getStylesheets().contains(ext)) {
                scene.getStylesheets().add(ext);
            }
        }
    }

    /**
     * Applies YTDL Studio's stylesheet and stage icon to a dialog pane.
     */
    public static void styleDialogPane(DialogPane pane) {
        if (pane == null) {
            return;
        }
        URL cssUrl = Theme.class.getResource(STYLESHEET_RESOURCE);
        if (cssUrl != null) {
            String ext = cssUrl.toExternalForm();
            if (!pane.getStylesheets().contains(ext)) {
                pane.getStylesheets().add(ext);
            }
        }
        pane.setStyle("-fx-background-color: #151B25;");
    }

    // ----------------------------------------------------------------------
    // Button Factories
    // ----------------------------------------------------------------------

    public static Button primaryButton(String text) {
        Button b = new Button(text);
        b.getStyleClass().add("btn-primary");
        return b;
    }

    public static Button secondaryButton(String text) {
        Button b = new Button(text);
        b.getStyleClass().add("btn-secondary");
        return b;
    }

    public static Button ghostButton(String text) {
        Button b = new Button(text);
        b.getStyleClass().add("btn-ghost");
        return b;
    }

    public static Button dangerGhostButton(String text) {
        Button b = new Button(text);
        b.getStyleClass().add("btn-danger-ghost");
        return b;
    }

    public static Button dangerButton(String text) {
        Button b = new Button(text);
        b.getStyleClass().add("btn-danger");
        return b;
    }

    public static Button chipButton(String text) {
        Button b = new Button(text);
        b.getStyleClass().add("chip-btn");
        return b;
    }

    public static void setChipVariant(Button btn, String activeVariantClass) {
        btn.getStyleClass().removeAll(
                "chip-btn-blue", "chip-btn-cyan", "chip-btn-green",
                "chip-btn-amber", "chip-btn-violet");
        if (activeVariantClass != null && !activeVariantClass.isEmpty()) {
            btn.getStyleClass().add(activeVariantClass);
        }
    }

    public static TextField createDarkTextField(String prompt) {
        TextField tf = new TextField();
        tf.setPromptText(prompt);
        tf.getStyleClass().add("dark-field");
        return tf;
    }

    // ----------------------------------------------------------------------
    // Pill Badge
    // ----------------------------------------------------------------------

    public static final class PillBadge extends Label {
        private static final String[] VARIANTS = {
                "pill-blue", "pill-violet", "pill-cyan", "pill-green",
                "pill-amber", "pill-red", "pill-pink", "pill-slate"
        };

        public PillBadge(String text, String variantClass) {
            super(text);
            getStyleClass().addAll("pill", variantClass);
        }

        public void update(String text, String variantClass) {
            setText(text);
            getStyleClass().removeAll(VARIANTS);
            getStyleClass().add(variantClass);
        }
    }

    // ----------------------------------------------------------------------
    // Sidebar Navigation Item
    // ----------------------------------------------------------------------

    public static final class SidebarNavItem extends HBox {
        private final Region indicator;
        private final Label titleLabel;
        private final Label badgeLabel;
        private Runnable onAction;

        public SidebarNavItem(String title, Node icon) {
            super(10);
            setAlignment(Pos.CENTER_LEFT);
            setMaxWidth(Double.MAX_VALUE);
            getStyleClass().add("nav-item");

            indicator = new Region();
            indicator.setPrefSize(3, 18);
            indicator.setMinSize(3, 18);
            indicator.setMaxSize(3, 18);
            indicator.getStyleClass().add("nav-indicator");

            titleLabel = new Label(title);
            titleLabel.getStyleClass().add("nav-label");

            Region spacer = new Region();
            HBox.setHgrow(spacer, Priority.ALWAYS);

            badgeLabel = new Label();
            badgeLabel.getStyleClass().add("nav-badge");
            badgeLabel.setVisible(false);
            badgeLabel.setManaged(false);

            getChildren().addAll(indicator, icon, titleLabel, spacer, badgeLabel);

            setOnMouseClicked(e -> {
                if (onAction != null) {
                    onAction.run();
                }
            });
        }

        public void setOnAction(Runnable r) {
            this.onAction = r;
        }

        public void setActive(boolean active) {
            getStyleClass().remove("nav-item-active");
            if (active) {
                getStyleClass().add("nav-item-active");
            }
        }

        public void setBadgeText(String text) {
            boolean show = text != null && !text.isEmpty();
            badgeLabel.setText(show ? text : "");
            badgeLabel.setVisible(show);
            badgeLabel.setManaged(show);
        }
    }

    // ----------------------------------------------------------------------
    // Smooth Gradient Progress Bar
    // ----------------------------------------------------------------------

    public static final class SmoothProgressBar extends StackPane {
        private static final String[] BAR_VARIANTS = {
                "smooth-progress-bar-blue", "smooth-progress-bar-violet",
                "smooth-progress-bar-cyan", "smooth-progress-bar-amber",
                "smooth-progress-bar-green", "smooth-progress-bar-red",
                "smooth-progress-bar-muted"
        };

        private final Region fill;
        private double progress = 0.0;

        public SmoothProgressBar() {
            setPrefHeight(7);
            setMinHeight(7);
            setMaxHeight(7);
            setAlignment(Pos.CENTER_LEFT);
            getStyleClass().add("smooth-progress-track");

            fill = new Region();
            fill.setPrefHeight(7);
            fill.setMinHeight(7);
            fill.setMaxHeight(7);
            fill.getStyleClass().add("smooth-progress-bar-blue");
            getChildren().add(fill);

            widthProperty().addListener((obs, oldW, newW) -> updateFillWidth());
        }

        public void setState(double progress, String barVariantClass) {
            this.progress = progress;
            fill.getStyleClass().removeAll(BAR_VARIANTS);
            fill.getStyleClass().add(barVariantClass);
            updateFillWidth();
        }

        private void updateFillWidth() {
            double totalW = getWidth();
            if (totalW <= 0) {
                return;
            }
            double clamped = progress < 0 ? 0.30 : Math.max(0.0, Math.min(1.0, progress));
            double fillW = clamped <= 0.0 ? 0.0 : Math.max(7.0, totalW * clamped);
            fill.setMinWidth(fillW);
            fill.setPrefWidth(fillW);
            fill.setMaxWidth(fillW);
        }
    }

    // ----------------------------------------------------------------------
    // Dark Styled Dialog Helpers (Replacing Swing JOptionPane)
    // ----------------------------------------------------------------------

    public static void showInfo(Window owner, String title, String message) {
        showAlert(owner, Alert.AlertType.INFORMATION, title, message);
    }

    public static void showWarning(Window owner, String title, String message) {
        showAlert(owner, Alert.AlertType.WARNING, title, message);
    }

    public static void showError(Window owner, String title, String message) {
        showAlert(owner, Alert.AlertType.ERROR, title, message);
    }

    private static void showAlert(Window owner, Alert.AlertType type, String title, String message) {
        Alert alert = new Alert(type);
        if (owner != null) {
            alert.initOwner(owner);
        }
        alert.setTitle(title);
        alert.setHeaderText(null);
        alert.setContentText(message);
        styleDialogPane(alert.getDialogPane());
        alert.getDialogPane().setMinWidth(380);
        alert.showAndWait();
    }

    public static boolean showConfirm(Window owner, String title, String message) {
        Alert alert = new Alert(Alert.AlertType.CONFIRMATION);
        if (owner != null) {
            alert.initOwner(owner);
        }
        alert.setTitle(title);
        alert.setHeaderText(null);
        alert.setContentText(message);
        ButtonType okBtn = new ButtonType(I18n.t("common.ok"), ButtonBar.ButtonData.OK_DONE);
        ButtonType cancelBtn = new ButtonType(I18n.t("common.cancel"), ButtonBar.ButtonData.CANCEL_CLOSE);
        alert.getButtonTypes().setAll(okBtn, cancelBtn);
        styleDialogPane(alert.getDialogPane());
        alert.getDialogPane().setMinWidth(400);
        Optional<ButtonType> res = alert.showAndWait();
        return res.isPresent() && res.get() == okBtn;
    }

    public static int showOptionDialog(Window owner, String title, String message, String... options) {
        Alert alert = new Alert(Alert.AlertType.CONFIRMATION);
        if (owner != null) {
            alert.initOwner(owner);
        }
        alert.setTitle(title);
        alert.setHeaderText(null);
        alert.setContentText(message);
        ButtonType[] types = new ButtonType[options.length];
        for (int i = 0; i < options.length; i++) {
            ButtonBar.ButtonData data = (i == options.length - 1)
                    ? ButtonBar.ButtonData.CANCEL_CLOSE
                    : ButtonBar.ButtonData.OTHER;
            types[i] = new ButtonType(options[i], data);
        }
        alert.getButtonTypes().setAll(types);
        styleDialogPane(alert.getDialogPane());
        alert.getDialogPane().setMinWidth(440);
        Optional<ButtonType> res = alert.showAndWait();
        if (!res.isPresent()) {
            return -1;
        }
        for (int i = 0; i < types.length; i++) {
            if (types[i] == res.get()) {
                return i;
            }
        }
        return -1;
    }

    public static String showInputDialog(Window owner, String title, String message, String defaultValue) {
        TextInputDialog dialog = new TextInputDialog(defaultValue != null ? defaultValue : "");
        if (owner != null) {
            dialog.initOwner(owner);
        }
        dialog.setTitle(title);
        dialog.setHeaderText(null);
        dialog.setContentText(message);
        styleDialogPane(dialog.getDialogPane());
        dialog.getDialogPane().setMinWidth(420);
        Optional<String> res = dialog.showAndWait();
        return res.orElse(null);
    }

    // ----------------------------------------------------------------------
    // Pure-Java Utilities
    // ----------------------------------------------------------------------

    /**
     * Converts an AWT BufferedImage into a JavaFX Image without requiring javafx-swing.
     */
    public static Image toFxImage(BufferedImage src) {
        if (src == null) {
            return null;
        }
        int w = src.getWidth();
        int h = src.getHeight();
        WritableImage wi = new WritableImage(w, h);
        PixelWriter pw = wi.getPixelWriter();
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                pw.setArgb(x, y, src.getRGB(x, y));
            }
        }
        return wi;
    }

    /**
     * Opens a local directory in the OS file explorer on a daemon thread so FX UI never stalls.
     */
    public static void openDirectoryInExplorer(File dir) {
        if (dir == null) {
            return;
        }
        Thread t = new Thread(() -> {
            try {
                if (!dir.exists()) {
                    dir.mkdirs();
                }
                if (Desktop.isDesktopSupported()) {
                    Desktop.getDesktop().open(dir);
                }
            } catch (Exception ignored) {
            }
        }, "ytdl-open-dir");
        t.setDaemon(true);
        t.start();
    }

    /**
     * Opens an HTTP/HTTPS URL in the user's default web browser on a daemon thread so FX UI never stalls.
     */
    public static void openUrlInBrowser(String url) {
        if (url == null || url.trim().isEmpty()) {
            return;
        }
        final String trimmed = url.trim();
        if (!trimmed.startsWith("https://") && !trimmed.startsWith("http://")) {
            return;
        }
        Thread t = new Thread(() -> {
            try {
                URI uri = URI.create(trimmed);
                if (Desktop.isDesktopSupported() && Desktop.getDesktop().isSupported(Desktop.Action.BROWSE)) {
                    Desktop.getDesktop().browse(uri);
                }
            } catch (Exception ignored) {
            }
        }, "ytdl-open-url");
        t.setDaemon(true);
        t.start();
    }

    /**
     * Applies the standard stage icon if available.
     */
    public static void applyStageIcon(Stage stage) {
        if (stage == null) {
            return;
        }
        try {
            stage.getIcons().add(Icons.createStageIcon());
        } catch (Throwable ignored) {
        }
    }
}
