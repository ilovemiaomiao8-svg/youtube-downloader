package com.ytdl.gui;

import javafx.scene.Node;
import javafx.scene.image.Image;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import javafx.scene.paint.Color;
import javafx.scene.paint.CycleMethod;
import javafx.scene.paint.LinearGradient;
import javafx.scene.paint.Stop;
import javafx.scene.shape.Circle;
import javafx.scene.shape.Rectangle;
import javafx.scene.shape.SVGPath;
import javafx.scene.shape.StrokeLineCap;
import javafx.scene.shape.StrokeLineJoin;

/**
 * Crisp JavaFX vector SVG icons (HiDPI-safe, Lucide/Feather style, zero font-glyph issues).
 */
public final class Icons {

    private Icons() {
    }

    /**
     * Branded rounded gradient app logo node for the sidebar header.
     */
    public static Node appLogo(double size) {
        StackPane pane = new StackPane();
        pane.setPrefSize(size, size);
        pane.setMinSize(size, size);
        pane.setMaxSize(size, size);

        Rectangle bg = new Rectangle(size, size);
        bg.setArcWidth(size * 0.34);
        bg.setArcHeight(size * 0.34);
        bg.setFill(new LinearGradient(0, 0, 1, 1, true, CycleMethod.NO_CYCLE,
                new Stop(0, Color.web("#3B82F6")),
                new Stop(1, Color.web("#6366F1"))));

        SVGPath arrow = strokeIcon("M12 4 L12 15 M7 11 L12 16 L17 11 M5 19 L19 19",
                size * 0.62, Color.WHITE, 2.2);

        pane.getChildren().addAll(bg, arrow);
        return pane;
    }

    /**
     * Renders a crisp HiDPI app icon Image suitable for Stage.getIcons().
     */
    public static Image createStageIcon() {
        return Theme.toFxImage(createAppIconBufferedImage(64));
    }

    /**
     * Renders an AWT BufferedImage suitable for {@link java.awt.TrayIcon}.
     */
    public static java.awt.image.BufferedImage createAppIconBufferedImage(int size) {
        int s = Math.max(16, size);
        java.awt.image.BufferedImage bi = new java.awt.image.BufferedImage(
                s, s, java.awt.image.BufferedImage.TYPE_INT_ARGB);
        java.awt.Graphics2D g2 = bi.createGraphics();
        try {
            g2.setRenderingHint(java.awt.RenderingHints.KEY_ANTIALIASING,
                    java.awt.RenderingHints.VALUE_ANTIALIAS_ON);
            g2.setPaint(new java.awt.GradientPaint(
                    0, 0, new java.awt.Color(0x3B, 0x82, 0xF6),
                    s, s, new java.awt.Color(0x63, 0x66, 0xF1)));
            int pad = Math.max(1, s / 32);
            int arc = Math.max(4, (int) Math.round(s * 0.28));
            g2.fillRoundRect(pad, pad, s - pad * 2, s - pad * 2, arc, arc);

            g2.setColor(java.awt.Color.WHITE);
            float stroke = Math.max(1.8f, s * 0.082f);
            g2.setStroke(new java.awt.BasicStroke(
                    stroke, java.awt.BasicStroke.CAP_ROUND, java.awt.BasicStroke.JOIN_ROUND));
            int cx = s / 2;
            int topY = (int) Math.round(s * 0.25);
            int tipY = (int) Math.round(s * 0.63);
            int wingY = (int) Math.round(s * 0.45);
            int wingDx = (int) Math.round(s * 0.19);
            int barY = (int) Math.round(s * 0.77);
            int barHalf = (int) Math.round(s * 0.23);
            g2.drawLine(cx, topY, cx, tipY);
            g2.drawLine(cx - wingDx, wingY, cx, tipY + 1);
            g2.drawLine(cx + wingDx, wingY, cx, tipY + 1);
            g2.drawLine(cx - barHalf, barY, cx + barHalf, barY);
        } finally {
            g2.dispose();
        }
        return bi;
    }

    public static Node download(double size, Color color) {
        return wrapStroke("M12 3 L12 15 M7 10 L12 15 L17 10 M4 20 L20 20", size, color, 1.8);
    }

    public static Node bolt(double size, Color color) {
        return wrapStroke("M13 2 L4 14 L11 14 L10 22 L20 10 L13 10 Z", size, color, 1.7);
    }

    public static Node checkCircle(double size, Color color) {
        return wrapStroke("M21 12 A9 9 0 1 1 3 12 A9 9 0 1 1 21 12 M8.5 12.5 L11 15 L16 9.5", size, color, 1.7);
    }

    public static Node terminal(double size, Color color) {
        return wrapStroke("M3 5 H21 V19 H3 Z M7 10 L10 12.5 L7 15 M12 15 H17", size, color, 1.7);
    }

    public static Node sliders(double size, Color color) {
        return wrapStroke("M4 6 H20 M4 12 H20 M4 18 H20 M8 4 V8 M16 10 V14 M10 16 V20", size, color, 1.8);
    }

    public static Node search(double size, Color color) {
        return wrapStroke("M11 4 A7 7 0 1 0 11 18 A7 7 0 1 0 11 4 M16.5 16.5 L21 21", size, color, 1.8);
    }

    public static Node torrent(double size, Color color) {
        return wrapStroke("M12 3 A9 9 0 1 0 12 21 A9 9 0 1 0 12 3 M12 7 L12 17 M8.5 13.5 L12 17 L15.5 13.5",
                size, color, 1.7);
    }

    public static Node folder(double size, Color color) {
        return wrapStroke("M3 6 H9 L11 8.5 H21 V19 H3 Z", size, color, 1.7);
    }

    public static Node pause(double size, Color color) {
        return wrapFill("M6 4 H10 V20 H6 Z M14 4 H18 V20 H14 Z", size, color);
    }

    public static Node play(double size, Color color) {
        return wrapFill("M6 4 L20 12 L6 20 Z", size, color);
    }

    public static Node close(double size, Color color) {
        return wrapStroke("M6 6 L18 18 M18 6 L6 18", size, color, 1.9);
    }

    public static Node nasServer(double size, Color color) {
        return wrapStroke("M3 4 H21 V10.5 H3 Z M3 13.5 H21 V20 H3 Z M6.5 7.25 H7.5 M14.5 7.25 H17.5 M6.5 16.75 H7.5 M14.5 16.75 H17.5",
                size, color, 1.6);
    }

    public static Node clipboard(double size, Color color) {
        return wrapStroke("M9 3 H15 V6 H9 Z M6 5 H5 V20 H19 V5 H18", size, color, 1.7);
    }

    public static Node spark(double size, Color color) {
        return wrapStroke("M12 3 L14.5 9.5 L21 12 L14.5 14.5 L12 21 L9.5 14.5 L3 12 L9.5 9.5 Z", size, color, 1.6);
    }

    public static Node upload(double size, Color color) {
        return wrapStroke("M12 16 L12 4 M7 9 L12 4 L17 9 M4 20 L20 20", size, color, 1.8);
    }

    public static Node refresh(double size, Color color) {
        return wrapStroke("M20 11 A8 8 0 1 0 18.5 16.5 M20 5 V11 H14", size, color, 1.8);
    }

    public static Node dot(double size, Color color) {
        Circle c = new Circle(size / 2.0, color);
        StackPane wrap = new StackPane(c);
        wrap.setPrefSize(size, size);
        wrap.setMinSize(size, size);
        wrap.setMaxSize(size, size);
        return wrap;
    }

    private static Node wrapStroke(String svgContent, double size, Color color, double strokeWidth) {
        SVGPath path = strokeIcon(svgContent, size, color, strokeWidth);
        StackPane box = new StackPane(path);
        box.setPrefSize(size, size);
        box.setMinSize(size, size);
        box.setMaxSize(size, size);
        return box;
    }

    private static SVGPath strokeIcon(String svgContent, double size, Color color, double strokeWidth) {
        SVGPath path = new SVGPath();
        path.setContent(svgContent);
        path.setFill(Color.TRANSPARENT);
        path.setStroke(color);
        path.setStrokeWidth(strokeWidth);
        path.setStrokeLineCap(StrokeLineCap.ROUND);
        path.setStrokeLineJoin(StrokeLineJoin.ROUND);
        double scale = size / 24.0;
        path.setScaleX(scale);
        path.setScaleY(scale);
        return path;
    }

    private static Node wrapFill(String svgContent, double size, Color color) {
        SVGPath path = new SVGPath();
        path.setContent(svgContent);
        path.setFill(color);
        path.setStroke(Color.TRANSPARENT);
        double scale = size / 24.0;
        path.setScaleX(scale);
        path.setScaleY(scale);
        StackPane box = new StackPane(path);
        box.setPrefSize(size, size);
        box.setMinSize(size, size);
        box.setMaxSize(size, size);
        return box;
    }

    /**
     * Convenience wrapper to ensure custom icon graphics never distort layout bounds.
     */
    public static Region spacer(double width) {
        Region r = new Region();
        r.setMinWidth(width);
        r.setPrefWidth(width);
        return r;
    }
}
