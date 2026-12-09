package com.ytdl.gui;

import javax.swing.BorderFactory;
import javax.swing.DefaultListCellRenderer;
import javax.swing.Icon;
import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JPanel;
import javax.swing.JScrollBar;
import javax.swing.JScrollPane;
import javax.swing.JTextField;
import javax.swing.SwingConstants;
import javax.swing.UIManager;
import javax.swing.plaf.basic.BasicComboBoxUI;
import javax.swing.plaf.basic.BasicScrollBarUI;
import java.awt.Color;
import java.awt.Component;
import java.awt.Cursor;
import java.awt.Dimension;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.GradientPaint;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.GraphicsEnvironment;
import java.awt.Insets;
import java.awt.Rectangle;
import java.awt.RenderingHints;
import java.awt.event.FocusAdapter;
import java.awt.event.FocusEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;

/**
 * Antigravity-inspired sleek dark UI theme and high-DPI custom Swing components.
 */
public final class Theme {

    // Core dark surface hierarchy
    public static final Color BG_CANVAS = new Color(0x0D, 0x10, 0x15);
    public static final Color BG_SIDEBAR = new Color(0x12, 0x16, 0x1D);
    public static final Color BG_CARD = new Color(0x17, 0x1C, 0x24);
    public static final Color BG_CARD_HOVER = new Color(0x1C, 0x22, 0x2D);
    public static final Color BG_INPUT = new Color(0x11, 0x15, 0x1C);
    public static final Color BG_ELEVATED = new Color(0x1E, 0x24, 0x30);

    // Hairline borders
    public static final Color BORDER_SUBTLE = new Color(0x22, 0x28, 0x34);
    public static final Color BORDER_DEFAULT = new Color(0x2A, 0x32, 0x41);
    public static final Color BORDER_HOVER = new Color(0x39, 0x45, 0x5A);
    public static final Color BORDER_FOCUS = new Color(0x4F, 0x7C, 0xFF);

    // Typography colors
    public static final Color TEXT_PRIMARY = new Color(0xF1, 0xF5, 0xF9);
    public static final Color TEXT_SECONDARY = new Color(0x94, 0xA3, 0xB8);
    public static final Color TEXT_MUTED = new Color(0x64, 0x74, 0x8B);

    // Signature Antigravity accents
    public static final Color ACCENT_BLUE = new Color(0x3B, 0x82, 0xF6);
    public static final Color ACCENT_BLUE_HOVER = new Color(0x25, 0x63, 0xEB);
    public static final Color ACCENT_VIOLET = new Color(0x63, 0x66, 0xF1);
    public static final Color ACCENT_CYAN = new Color(0x22, 0xD3, 0xEE);
    public static final Color ACCENT_GREEN = new Color(0x10, 0xB9, 0x81);
    public static final Color ACCENT_AMBER = new Color(0xF5, 0x9E, 0x0B);
    public static final Color ACCENT_RED = new Color(0xF4, 0x3F, 0x5E);
    public static final Color ACCENT_PINK = new Color(0xFB, 0x72, 0x99);

    // Soft translucent-look dark pill backgrounds
    public static final Color PILL_BLUE_BG = new Color(0x17, 0x25, 0x42);
    public static final Color PILL_BLUE_FG = new Color(0x93, 0xC5, 0xFD);
    public static final Color PILL_VIOLET_BG = new Color(0x1F, 0x1E, 0x3D);
    public static final Color PILL_VIOLET_FG = new Color(0xA5, 0xB4, 0xFC);
    public static final Color PILL_GREEN_BG = new Color(0x0E, 0x2B, 0x25);
    public static final Color PILL_GREEN_FG = new Color(0x6E, 0xE7, 0xB7);
    public static final Color PILL_AMBER_BG = new Color(0x2E, 0x22, 0x10);
    public static final Color PILL_AMBER_FG = new Color(0xFC, 0xD3, 0x4D);
    public static final Color PILL_RED_BG = new Color(0x33, 0x16, 0x1E);
    public static final Color PILL_RED_FG = new Color(0xFD, 0xA4, 0xAF);
    public static final Color PILL_PINK_BG = new Color(0x33, 0x18, 0x27);
    public static final Color PILL_PINK_FG = new Color(0xF9, 0xA8, 0xD4);
    public static final Color PILL_SLATE_BG = new Color(0x1F, 0x26, 0x33);

    private static final String UI_FONT_NAME = pickUiFontName();

    public static final Font FONT_HERO = new Font(UI_FONT_NAME, Font.BOLD, 18);
    public static final Font FONT_TITLE = new Font(UI_FONT_NAME, Font.BOLD, 15);
    public static final Font FONT_SECTION = new Font(UI_FONT_NAME, Font.BOLD, 14);
    public static final Font FONT_BODY = new Font(UI_FONT_NAME, Font.PLAIN, 13);
    public static final Font FONT_BODY_BOLD = new Font(UI_FONT_NAME, Font.BOLD, 13);
    public static final Font FONT_SMALL = new Font(UI_FONT_NAME, Font.PLAIN, 12);
    public static final Font FONT_SMALL_BOLD = new Font(UI_FONT_NAME, Font.BOLD, 11);
    public static final Font FONT_MONO = new Font(pickMonoFontName(), Font.PLAIN, 12);

    private Theme() {
    }

    public static void installLookAndFeel() {
        try {
            UIManager.setLookAndFeel(UIManager.getCrossPlatformLookAndFeelClassName());
        } catch (Exception ignored) {
        }
        UIManager.put("Panel.background", BG_CANVAS);
        UIManager.put("Panel.foreground", TEXT_PRIMARY);
        UIManager.put("OptionPane.background", BG_CARD);
        UIManager.put("OptionPane.messageForeground", TEXT_PRIMARY);
        UIManager.put("Label.font", FONT_BODY);
        UIManager.put("Label.foreground", TEXT_PRIMARY);
        UIManager.put("Button.font", FONT_BODY);
        UIManager.put("TextField.font", FONT_BODY);
        UIManager.put("TextField.background", BG_INPUT);
        UIManager.put("TextField.foreground", TEXT_PRIMARY);
        UIManager.put("TextField.caretForeground", ACCENT_BLUE);
        UIManager.put("ComboBox.font", FONT_SMALL);
        UIManager.put("ComboBox.background", BG_ELEVATED);
        UIManager.put("ComboBox.foreground", TEXT_PRIMARY);
        UIManager.put("ComboBox.selectionBackground", PILL_BLUE_BG);
        UIManager.put("ComboBox.selectionForeground", PILL_BLUE_FG);
        UIManager.put("Table.font", FONT_SMALL);
        UIManager.put("Table.background", BG_CARD);
        UIManager.put("Table.foreground", TEXT_PRIMARY);
        UIManager.put("Table.selectionBackground", PILL_BLUE_BG);
        UIManager.put("Table.selectionForeground", TEXT_PRIMARY);
        UIManager.put("Table.gridColor", BORDER_SUBTLE);
        UIManager.put("TableHeader.font", FONT_SMALL_BOLD);
        UIManager.put("TableHeader.background", BG_SIDEBAR);
        UIManager.put("TableHeader.foreground", TEXT_SECONDARY);
        UIManager.put("CheckBox.font", FONT_BODY);
        UIManager.put("CheckBox.background", BG_CARD);
        UIManager.put("CheckBox.foreground", TEXT_PRIMARY);
        UIManager.put("Spinner.background", BG_INPUT);
        UIManager.put("Spinner.foreground", TEXT_PRIMARY);
        UIManager.put("PopupMenu.background", BG_CARD);
        UIManager.put("PopupMenu.border", BorderFactory.createLineBorder(BORDER_DEFAULT));
        UIManager.put("ToolTip.background", BG_ELEVATED);
        UIManager.put("ToolTip.foreground", TEXT_PRIMARY);
        UIManager.put("ToolTip.border", BorderFactory.createLineBorder(BORDER_DEFAULT));
    }

    private static String pickUiFontName() {
        try {
            String[] available = GraphicsEnvironment.getLocalGraphicsEnvironment().getAvailableFontFamilyNames();
            Set<String> set = new HashSet<String>(Arrays.asList(available));
            String[] preferred = {"Microsoft YaHei UI", "Segoe UI", "PingFang SC", "Microsoft YaHei", "SansSerif"};
            for (String name : preferred) {
                if (set.contains(name)) {
                    return name;
                }
            }
        } catch (Throwable ignored) {
        }
        return Font.SANS_SERIF;
    }

    private static String pickMonoFontName() {
        try {
            String[] available = GraphicsEnvironment.getLocalGraphicsEnvironment().getAvailableFontFamilyNames();
            Set<String> set = new HashSet<String>(Arrays.asList(available));
            String[] preferred = {"Cascadia Mono", "JetBrains Mono", "Consolas", "Menlo", Font.MONOSPACED};
            for (String name : preferred) {
                if (set.contains(name)) {
                    return name;
                }
            }
        } catch (Throwable ignored) {
        }
        return Font.MONOSPACED;
    }

    /**
     * Dark styled text field with placeholder support and smooth focus border.
     */
    public static PlaceholderTextField createDarkTextField(String placeholder) {
        PlaceholderTextField tf = new PlaceholderTextField(placeholder);
        tf.setFont(FONT_BODY);
        tf.setForeground(TEXT_PRIMARY);
        tf.setBackground(BG_INPUT);
        tf.setCaretColor(ACCENT_BLUE);
        tf.setSelectionColor(PILL_BLUE_BG);
        tf.setSelectedTextColor(TEXT_PRIMARY);
        tf.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createLineBorder(BORDER_DEFAULT, 1, true),
                BorderFactory.createEmptyBorder(8, 12, 8, 12)
        ));
        tf.addFocusListener(new FocusAdapter() {
            @Override
            public void focusGained(FocusEvent e) {
                tf.setBorder(BorderFactory.createCompoundBorder(
                        BorderFactory.createLineBorder(BORDER_FOCUS, 1, true),
                        BorderFactory.createEmptyBorder(8, 12, 8, 12)
                ));
            }

            @Override
            public void focusLost(FocusEvent e) {
                tf.setBorder(BorderFactory.createCompoundBorder(
                        BorderFactory.createLineBorder(BORDER_DEFAULT, 1, true),
                        BorderFactory.createEmptyBorder(8, 12, 8, 12)
                ));
            }
        });
        return tf;
    }

    /**
     * Styles a JComboBox to match the dark Antigravity aesthetic.
     */
    public static void styleDarkComboBox(JComboBox<String> combo) {
        combo.setFont(FONT_SMALL);
        combo.setForeground(TEXT_PRIMARY);
        combo.setBackground(BG_ELEVATED);
        combo.setFocusable(false);
        combo.setBorder(BorderFactory.createLineBorder(BORDER_DEFAULT, 1, true));
        combo.setUI(new BasicComboBoxUI() {
            @Override
            protected JButton createArrowButton() {
                JButton btn = new JButton("▾");
                btn.setFont(FONT_SMALL);
                btn.setForeground(TEXT_SECONDARY);
                btn.setBackground(BG_ELEVATED);
                btn.setBorder(BorderFactory.createEmptyBorder(0, 6, 0, 8));
                btn.setFocusPainted(false);
                btn.setContentAreaFilled(false);
                return btn;
            }
        });
        combo.setRenderer(new DefaultListCellRenderer() {
            @Override
            public Component getListCellRendererComponent(JList<?> list, Object value, int index,
                                                          boolean isSelected, boolean cellHasFocus) {
                JLabel lbl = (JLabel) super.getListCellRendererComponent(list, value, index, isSelected, cellHasFocus);
                lbl.setFont(FONT_SMALL);
                lbl.setBorder(BorderFactory.createEmptyBorder(6, 10, 6, 10));
                if (isSelected) {
                    lbl.setBackground(PILL_BLUE_BG);
                    lbl.setForeground(PILL_BLUE_FG);
                } else {
                    lbl.setBackground(index == -1 ? BG_ELEVATED : BG_CARD);
                    lbl.setForeground(TEXT_PRIMARY);
                }
                return lbl;
            }
        });
    }

    /**
     * Applies thin dark scrollbars to a JScrollPane.
     */
    public static void styleDarkScrollPane(JScrollPane scrollPane, Color viewportBg) {
        scrollPane.setBorder(BorderFactory.createEmptyBorder());
        scrollPane.setBackground(viewportBg);
        scrollPane.getViewport().setBackground(viewportBg);
        scrollPane.getVerticalScrollBar().setUnitIncrement(18);
        scrollPane.getVerticalScrollBar().setPreferredSize(new Dimension(8, 0));
        scrollPane.getHorizontalScrollBar().setPreferredSize(new Dimension(0, 8));
        scrollPane.getVerticalScrollBar().setUI(new ThinDarkScrollBarUI());
        scrollPane.getHorizontalScrollBar().setUI(new ThinDarkScrollBarUI());
    }

    private static final class ThinDarkScrollBarUI extends BasicScrollBarUI {
        @Override
        protected void configureScrollBarColors() {
            thumbColor = new Color(0x2D, 0x36, 0x46);
            trackColor = BG_CANVAS;
        }

        @Override
        protected JButton createDecreaseButton(int orientation) {
            return zeroButton();
        }

        @Override
        protected JButton createIncreaseButton(int orientation) {
            return zeroButton();
        }

        private JButton zeroButton() {
            JButton b = new JButton();
            b.setPreferredSize(new Dimension(0, 0));
            b.setMinimumSize(new Dimension(0, 0));
            b.setMaximumSize(new Dimension(0, 0));
            return b;
        }

        @Override
        protected void paintTrack(Graphics g, JComponent c, Rectangle r) {
            // Transparent track
        }

        @Override
        protected void paintThumb(Graphics g, JComponent c, Rectangle r) {
            if (r.isEmpty() || !scrollbar.isEnabled()) {
                return;
            }
            Graphics2D g2 = (Graphics2D) g.create();
            try {
                g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                g2.setColor(isDragging ? BORDER_HOVER : thumbColor);
                g2.fillRoundRect(r.x + 1, r.y + 1, Math.max(4, r.width - 2), Math.max(4, r.height - 2), 6, 6);
            } finally {
                g2.dispose();
            }
        }
    }

    /**
     * TextField with crisp subtle placeholder painting when empty.
     */
    public static final class PlaceholderTextField extends JTextField {
        private final String placeholder;

        public PlaceholderTextField(String placeholder) {
            this.placeholder = placeholder != null ? placeholder : "";
        }

        @Override
        protected void paintComponent(Graphics g) {
            super.paintComponent(g);
            if (getText().isEmpty() && !placeholder.isEmpty()) {
                Graphics2D g2 = (Graphics2D) g.create();
                try {
                    g2.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
                    g2.setColor(TEXT_MUTED);
                    g2.setFont(getFont());
                    Insets ins = getInsets();
                    FontMetrics fm = g2.getFontMetrics();
                    int y = (getHeight() - fm.getHeight()) / 2 + fm.getAscent();
                    g2.drawString(placeholder, ins.left + 1, y);
                } finally {
                    g2.dispose();
                }
            }
        }
    }

    /**
     * Rounded card panel with hairline border and optional hover highlight.
     */
    public static class RoundedCardPanel extends JPanel {
        private final int arc;
        private Color borderColor = BORDER_SUBTLE;
        private Color hoverBorderColor;
        private boolean hovered;

        public RoundedCardPanel(int arc) {
            this.arc = arc;
            setOpaque(false);
            setBackground(BG_CARD);
        }

        public void setBorderColor(Color borderColor) {
            this.borderColor = borderColor;
            repaint();
        }

        public void enableHoverBorder(Color hoverColor) {
            this.hoverBorderColor = hoverColor;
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

        @Override
        protected void paintComponent(Graphics g) {
            Graphics2D g2 = (Graphics2D) g.create();
            try {
                g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                int w = getWidth();
                int h = getHeight();
                g2.setColor(getBackground());
                g2.fillRoundRect(0, 0, w - 1, h - 1, arc, arc);
                Color bc = (hovered && hoverBorderColor != null) ? hoverBorderColor : borderColor;
                if (bc != null) {
                    g2.setColor(bc);
                    g2.drawRoundRect(0, 0, w - 1, h - 1, arc, arc);
                }
            } finally {
                g2.dispose();
            }
            super.paintComponent(g);
        }
    }

    /**
     * Sleek flat/gradient button with crisp hover transition.
     */
    public static final class ModernButton extends JButton {
        private Color normalBg;
        private Color hoverBg;
        private Color gradientEnd;
        private Color borderColor;
        private boolean hovered;
        private final int arc;

        public ModernButton(String text, Color bg, Color hoverBg, Color fg, Color borderColor, int arc) {
            super(text);
            this.normalBg = bg;
            this.hoverBg = hoverBg;
            this.borderColor = borderColor;
            this.arc = arc;
            setForeground(fg);
            setFont(FONT_SMALL_BOLD);
            setFocusPainted(false);
            setBorderPainted(false);
            setContentAreaFilled(false);
            setOpaque(false);
            setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
            setMargin(new Insets(6, 13, 6, 13));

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
            ModernButton b = new ModernButton(text, ACCENT_BLUE, ACCENT_BLUE_HOVER, Color.WHITE, null, 9);
            b.gradientEnd = ACCENT_VIOLET;
            b.setFont(FONT_BODY_BOLD);
            b.setMargin(new Insets(7, 16, 7, 16));
            return b;
        }

        public static ModernButton secondary(String text) {
            return new ModernButton(text, BG_ELEVATED, new Color(0x27, 0x2F, 0x3E), TEXT_PRIMARY, BORDER_DEFAULT, 8);
        }

        public static ModernButton ghost(String text) {
            return new ModernButton(text, new Color(0, 0, 0, 0), BG_ELEVATED, TEXT_SECONDARY, null, 8);
        }

        public static ModernButton subtlePill(String text) {
            return new ModernButton(text, BG_INPUT, BG_ELEVATED, TEXT_SECONDARY, BORDER_SUBTLE, 8);
        }

        public static ModernButton dangerGhost(String text) {
            return new ModernButton(text, new Color(0, 0, 0, 0), PILL_RED_BG, PILL_RED_FG, null, 8);
        }

        public void setPalette(Color bg, Color hover, Color fg, Color border) {
            this.normalBg = bg;
            this.hoverBg = hover;
            this.gradientEnd = null;
            this.borderColor = border;
            setForeground(fg);
            repaint();
        }

        @Override
        protected void paintComponent(Graphics g) {
            Graphics2D g2 = (Graphics2D) g.create();
            try {
                g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                int w = getWidth();
                int h = getHeight();
                if (!isEnabled()) {
                    g2.setColor(BG_ELEVATED);
                    g2.fillRoundRect(0, 0, w - 1, h - 1, arc, arc);
                } else if (gradientEnd != null) {
                    Color start = hovered ? ACCENT_BLUE_HOVER : normalBg;
                    Color end = hovered ? new Color(0x4F, 0x46, 0xE5) : gradientEnd;
                    g2.setPaint(new GradientPaint(0, 0, start, w, h, end));
                    g2.fillRoundRect(0, 0, w - 1, h - 1, arc, arc);
                } else {
                    Color fill = hovered ? hoverBg : normalBg;
                    if (fill.getAlpha() > 0) {
                        g2.setColor(fill);
                        g2.fillRoundRect(0, 0, w - 1, h - 1, arc, arc);
                    }
                    if (borderColor != null) {
                        g2.setColor(hovered ? BORDER_HOVER : borderColor);
                        g2.drawRoundRect(0, 0, w - 1, h - 1, arc, arc);
                    }
                }
            } finally {
                g2.dispose();
            }
            super.paintComponent(g);
        }
    }

    /**
     * Antigravity-style sidebar navigation button with active indicator bar and right count badge.
     */
    public static final class SidebarNavItem extends JButton {
        private boolean active;
        private boolean hovered;
        private String badgeText;

        public SidebarNavItem(String label, Icon icon) {
            super(label, icon);
            setHorizontalAlignment(SwingConstants.LEFT);
            setIconTextGap(10);
            setFont(FONT_BODY);
            setForeground(TEXT_SECONDARY);
            setFocusPainted(false);
            setBorderPainted(false);
            setContentAreaFilled(false);
            setOpaque(false);
            setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
            setBorder(BorderFactory.createEmptyBorder(9, 12, 9, 12));
            setMaximumSize(new Dimension(Integer.MAX_VALUE, 38));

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

        public void setActive(boolean active) {
            this.active = active;
            setFont(active ? FONT_BODY_BOLD : FONT_BODY);
            setForeground(active ? TEXT_PRIMARY : TEXT_SECONDARY);
            repaint();
        }

        public void setBadgeText(String badgeText) {
            this.badgeText = badgeText;
            repaint();
        }

        @Override
        protected void paintComponent(Graphics g) {
            Graphics2D g2 = (Graphics2D) g.create();
            try {
                g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                int w = getWidth();
                int h = getHeight();
                if (active) {
                    g2.setColor(BG_ELEVATED);
                    g2.fillRoundRect(0, 0, w, h, 8, 8);
                    g2.setPaint(new GradientPaint(0, 6, ACCENT_BLUE, 0, h - 6, ACCENT_VIOLET));
                    g2.fillRoundRect(0, 7, 3, h - 14, 3, 3);
                } else if (hovered) {
                    g2.setColor(new Color(0x18, 0x1E, 0x28));
                    g2.fillRoundRect(0, 0, w, h, 8, 8);
                }

                if (badgeText != null && !badgeText.isEmpty()) {
                    g2.setFont(FONT_SMALL_BOLD);
                    FontMetrics fm = g2.getFontMetrics();
                    int bw = Math.max(20, fm.stringWidth(badgeText) + 12);
                    int bh = 18;
                    int bx = w - bw - 8;
                    int by = (h - bh) / 2;
                    g2.setColor(active ? PILL_BLUE_BG : PILL_SLATE_BG);
                    g2.fillRoundRect(bx, by, bw, bh, bh, bh);
                    g2.setColor(active ? PILL_BLUE_FG : TEXT_SECONDARY);
                    int tx = bx + (bw - fm.stringWidth(badgeText)) / 2;
                    int ty = by + (bh - fm.getHeight()) / 2 + fm.getAscent();
                    g2.drawString(badgeText, tx, ty);
                }
            } finally {
                g2.dispose();
            }
            super.paintComponent(g);
        }
    }

    /**
     * Pill badge for status/platform/resume tags.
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
     * Sleek thin glowing gradient progress bar (Linear / Antigravity style).
     */
    public static final class SmoothProgressBar extends JComponent {
        private double progress = 0.0;
        private Color startColor = ACCENT_BLUE;
        private Color endColor = ACCENT_VIOLET;

        public SmoothProgressBar() {
            setPreferredSize(new Dimension(240, 7));
            setMinimumSize(new Dimension(100, 7));
            setOpaque(false);
        }

        public void setState(double progress, Color startColor, Color endColor) {
            this.progress = progress;
            this.startColor = startColor;
            this.endColor = endColor;
            repaint();
        }

        @Override
        protected void paintComponent(Graphics g) {
            Graphics2D g2 = (Graphics2D) g.create();
            try {
                g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                int w = getWidth();
                int h = getHeight();
                int arc = h;

                // Recessed dark track
                g2.setColor(new Color(0x23, 0x2A, 0x38));
                g2.fillRoundRect(0, 0, w, h, arc, arc);

                double clamped = progress < 0 ? 0.30 : Math.max(0.0, Math.min(1.0, progress));
                int fillW = (int) Math.round(w * clamped);
                if (fillW > 0) {
                    g2.setPaint(new GradientPaint(0, 0, startColor, Math.max(1, fillW), 0, endColor));
                    g2.fillRoundRect(0, 0, Math.max(fillW, Math.min(h, w)), h, arc, arc);
                }
            } finally {
                g2.dispose();
            }
        }
    }
}
