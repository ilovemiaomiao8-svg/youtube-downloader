package com.ytdl.gui;

import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JTextField;
import javax.swing.UIManager;
import javax.swing.border.Border;
import java.awt.Color;
import java.awt.Cursor;
import java.awt.Dimension;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.GradientPaint;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.GraphicsEnvironment;
import java.awt.Insets;
import java.awt.RenderingHints;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;

/**
 * Clean, modern Fluent-inspired light theme and custom high-DPI Swing widgets.
 */
public final class Theme {

    public static final Color BG_CANVAS = new Color(0xF3, 0xF5, 0xF9);
    public static final Color BG_CARD = Color.WHITE;
    public static final Color BG_HEADER = new Color(0x0F, 0x17, 0x2A);
    public static final Color BG_SUBTLE = new Color(0xF8, 0xFA, 0xFC);
    public static final Color BORDER_COLOR = new Color(0xE2, 0xE8, 0xF0);
    public static final Color BORDER_FOCUS = new Color(0x25, 0x63, 0xEB);

    public static final Color TEXT_PRIMARY = new Color(0x0F, 0x17, 0x2A);
    public static final Color TEXT_SECONDARY = new Color(0x47, 0x55, 0x69);
    public static final Color TEXT_MUTED = new Color(0x64, 0x74, 0x8B);

    public static final Color ACCENT_BLUE = new Color(0x25, 0x63, 0xEB);
    public static final Color ACCENT_BLUE_HOVER = new Color(0x1D, 0x4E, 0xD8);
    public static final Color ACCENT_INDIGO = new Color(0x4F, 0x46, 0xE5);
    public static final Color ACCENT_GREEN = new Color(0x10, 0xB9, 0x81);
    public static final Color ACCENT_AMBER = new Color(0xF5, 0x9E, 0x0B);
    public static final Color ACCENT_RED = new Color(0xEF, 0x44, 0x44);
    public static final Color ACCENT_PINK = new Color(0xFB, 0x72, 0x99); // Bilibili pink

    public static final Color SOFT_BLUE_BG = new Color(0xEF, 0xF6, 0xFF);
    public static final Color SOFT_GREEN_BG = new Color(0xEC, 0xFD, 0xF5);
    public static final Color SOFT_AMBER_BG = new Color(0xFF, 0xFB, 0xEB);
    public static final Color SOFT_RED_BG = new Color(0xFE, 0xF2, 0xF2);
    public static final Color SOFT_SLATE_BG = new Color(0xF1, 0xF5, 0xF9);

    private static final String UI_FONT_NAME = pickUiFontName();

    public static final Font FONT_TITLE = new Font(UI_FONT_NAME, Font.BOLD, 17);
    public static final Font FONT_SECTION = new Font(UI_FONT_NAME, Font.BOLD, 14);
    public static final Font FONT_BODY = new Font(UI_FONT_NAME, Font.PLAIN, 13);
    public static final Font FONT_BODY_BOLD = new Font(UI_FONT_NAME, Font.BOLD, 13);
    public static final Font FONT_SMALL = new Font(UI_FONT_NAME, Font.PLAIN, 12);
    public static final Font FONT_SMALL_BOLD = new Font(UI_FONT_NAME, Font.BOLD, 11);
    public static final Font FONT_MONO = new Font(Font.MONOSPACED, Font.PLAIN, 12);

    private Theme() {
    }

    public static void installLookAndFeel() {
        try {
            UIManager.setLookAndFeel(UIManager.getSystemLookAndFeelClassName());
        } catch (Exception ignored) {
        }
        UIManager.put("Panel.background", BG_CANVAS);
        UIManager.put("Label.font", FONT_BODY);
        UIManager.put("Button.font", FONT_BODY);
        UIManager.put("TextField.font", FONT_BODY);
        UIManager.put("ComboBox.font", FONT_BODY);
        UIManager.put("Table.font", FONT_SMALL);
        UIManager.put("TableHeader.font", FONT_SMALL_BOLD);
        UIManager.put("CheckBox.font", FONT_BODY);
    }

    private static String pickUiFontName() {
        try {
            String[] available = GraphicsEnvironment.getLocalGraphicsEnvironment().getAvailableFontFamilyNames();
            Set<String> set = new HashSet<String>(Arrays.asList(available));
            String[] preferred = {"Microsoft YaHei UI", "Microsoft YaHei", "PingFang SC", "Segoe UI", "SansSerif"};
            for (String name : preferred) {
                if (set.contains(name)) {
                    return name;
                }
            }
        } catch (Throwable ignored) {
        }
        return Font.SANS_SERIF;
    }

    public static JTextField createStyledTextField(String placeholderTooltip) {
        JTextField tf = new JTextField();
        tf.setFont(FONT_BODY);
        tf.setForeground(TEXT_PRIMARY);
        tf.setBackground(Color.WHITE);
        tf.setCaretColor(ACCENT_BLUE);
        tf.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createLineBorder(BORDER_COLOR, 1, true),
                BorderFactory.createEmptyBorder(7, 10, 7, 10)
        ));
        if (placeholderTooltip != null) {
            tf.setToolTipText(placeholderTooltip);
        }
        return tf;
    }

    public static Border createPadding(int top, int left, int bottom, int right) {
        return BorderFactory.createEmptyBorder(top, left, bottom, right);
    }

    /**
     * Rounded card panel with subtle border.
     */
    public static class RoundedCardPanel extends JPanel {
        private final int arc;
        private Color borderColor = BORDER_COLOR;

        public RoundedCardPanel(int arc) {
            this.arc = arc;
            setOpaque(false);
            setBackground(BG_CARD);
        }

        public void setBorderColor(Color borderColor) {
            this.borderColor = borderColor;
            repaint();
        }

        @Override
        protected void paintComponent(Graphics g) {
            Graphics2D g2 = (Graphics2D) g.create();
            try {
                g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                int w = getWidth();
                int h = getHeight();
                g2.setColor(getBackground());
                g2.fillRoundRect(0, 0, w - 1, h - 1, arc, arc);
                if (borderColor != null) {
                    g2.setColor(borderColor);
                    g2.drawRoundRect(0, 0, w - 1, h - 1, arc, arc);
                }
            } finally {
                g2.dispose();
            }
            super.paintComponent(g);
        }
    }

    /**
     * Modern flat rounded button with hover and disabled styling.
     */
    public static final class ModernButton extends JButton {
        private Color normalBg;
        private Color hoverBg;
        private Color borderColor;
        private boolean hovered;
        private final int arc;

        public ModernButton(String text, Color bg, Color hoverBg, Color fg, Color borderColor) {
            this(text, bg, hoverBg, fg, borderColor, 8);
        }

        public ModernButton(String text, Color bg, Color hoverBg, Color fg, Color borderColor, int arc) {
            super(text);
            this.normalBg = bg;
            this.hoverBg = hoverBg;
            this.borderColor = borderColor;
            this.arc = arc;
            setForeground(fg);
            setFont(FONT_BODY_BOLD);
            setFocusPainted(false);
            setBorderPainted(false);
            setContentAreaFilled(false);
            setOpaque(false);
            setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
            setMargin(new Insets(6, 14, 6, 14));

            addMouseListener(new MouseAdapter() {
                @Override
                public void mouseEntered(MouseEvent e) {
                    hovered = true;
                    repaint();
                }

                @Override
                public void mouseExited(MouseEvent e) {
                    hovered = false;
                    repaint();
                }
            });
        }

        public static ModernButton primary(String text) {
            return new ModernButton(text, ACCENT_BLUE, ACCENT_BLUE_HOVER, Color.WHITE, null);
        }

        public static ModernButton success(String text) {
            return new ModernButton(text, ACCENT_GREEN, new Color(0x05, 0x96, 0x69), Color.WHITE, null);
        }

        public static ModernButton secondary(String text) {
            return new ModernButton(text, Color.WHITE, SOFT_SLATE_BG, TEXT_PRIMARY, BORDER_COLOR);
        }

        public static ModernButton headerGhost(String text) {
            return new ModernButton(text, new Color(0x1E, 0x29, 0x3B), new Color(0x33, 0x41, 0x55),
                    Color.WHITE, new Color(0x33, 0x41, 0x55));
        }

        public static ModernButton dangerGhost(String text) {
            return new ModernButton(text, SOFT_RED_BG, new Color(0xFE, 0xE2, 0xE2), ACCENT_RED, new Color(0xFE, 0xCA, 0xCA));
        }

        public void setPalette(Color bg, Color hover, Color fg, Color border) {
            this.normalBg = bg;
            this.hoverBg = hover;
            this.borderColor = border;
            setForeground(fg);
            repaint();
        }

        @Override
        protected void paintComponent(Graphics g) {
            Graphics2D g2 = (Graphics2D) g.create();
            try {
                g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                Color fill;
                if (!isEnabled()) {
                    fill = new Color(0xE2, 0xE8, 0xF0);
                } else if (hovered) {
                    fill = hoverBg;
                } else {
                    fill = normalBg;
                }
                g2.setColor(fill);
                g2.fillRoundRect(0, 0, getWidth() - 1, getHeight() - 1, arc, arc);
                if (borderColor != null && isEnabled()) {
                    g2.setColor(borderColor);
                    g2.drawRoundRect(0, 0, getWidth() - 1, getHeight() - 1, arc, arc);
                }
            } finally {
                g2.dispose();
            }
            super.paintComponent(g);
        }
    }

    /**
     * Pill-shaped status or tag badge.
     */
    public static final class PillBadge extends JLabel {
        private Color pillBg;

        public PillBadge(String text, Color bg, Color fg) {
            super(text);
            this.pillBg = bg;
            setForeground(fg);
            setFont(FONT_SMALL_BOLD);
            setOpaque(false);
            setBorder(BorderFactory.createEmptyBorder(2, 8, 2, 8));
        }

        public void updateBadge(String text, Color bg, Color fg) {
            setText(text);
            this.pillBg = bg;
            setForeground(fg);
            repaint();
        }

        @Override
        protected void paintComponent(Graphics g) {
            Graphics2D g2 = (Graphics2D) g.create();
            try {
                g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                g2.setColor(pillBg);
                g2.fillRoundRect(0, 0, getWidth(), getHeight(), getHeight(), getHeight());
            } finally {
                g2.dispose();
            }
            super.paintComponent(g);
        }
    }

    /**
     * Smooth custom-painted rounded progress bar with gradient fill and centered label.
     */
    public static final class SmoothProgressBar extends JComponent {
        private double progress = 0.0; // 0..1, or <0 for indeterminate
        private Color startColor = ACCENT_BLUE;
        private Color endColor = new Color(0x3B, 0x82, 0xF6);
        private String overlayText = "0%";

        public SmoothProgressBar() {
            setPreferredSize(new Dimension(240, 16));
            setMinimumSize(new Dimension(120, 14));
            setOpaque(false);
        }

        public void setState(double progress, Color startColor, Color endColor, String overlayText) {
            this.progress = progress;
            this.startColor = startColor;
            this.endColor = endColor;
            this.overlayText = overlayText != null ? overlayText : "";
            repaint();
        }

        @Override
        protected void paintComponent(Graphics g) {
            Graphics2D g2 = (Graphics2D) g.create();
            try {
                g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                g2.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);

                int w = getWidth();
                int h = getHeight();
                int arc = h;

                // Track
                g2.setColor(new Color(0xE2, 0xE8, 0xF0));
                g2.fillRoundRect(0, 0, w, h, arc, arc);

                // Fill
                double clamped = progress < 0 ? 0.35 : Math.max(0.0, Math.min(1.0, progress));
                int fillW = (int) Math.round(w * clamped);
                if (fillW > 0) {
                    g2.setPaint(new GradientPaint(0, 0, startColor, Math.max(1, fillW), 0, endColor));
                    g2.fillRoundRect(0, 0, Math.max(fillW, Math.min(h, w)), h, arc, arc);
                }

                // Overlay percentage text
                if (!overlayText.isEmpty()) {
                    g2.setFont(FONT_SMALL_BOLD);
                    FontMetrics fm = g2.getFontMetrics();
                    int textW = fm.stringWidth(overlayText);
                    int textX = (w - textW) / 2;
                    int textY = (h - fm.getHeight()) / 2 + fm.getAscent();
                    g2.setColor(clamped >= 0.52 ? Color.WHITE : TEXT_PRIMARY);
                    g2.drawString(overlayText, textX, textY);
                }
            } finally {
                g2.dispose();
            }
        }
    }
}
