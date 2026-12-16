package com.ytdl.gui;

import javafx.application.Platform;

import javax.swing.JDialog;
import javax.swing.JMenuItem;
import javax.swing.JPopupMenu;
import javax.swing.SwingUtilities;
import javax.swing.event.PopupMenuEvent;
import javax.swing.event.PopupMenuListener;
import java.awt.EventQueue;
import java.awt.Font;
import java.awt.GraphicsConfiguration;
import java.awt.GraphicsDevice;
import java.awt.GraphicsEnvironment;
import java.awt.MouseInfo;
import java.awt.Point;
import java.awt.PointerInfo;
import java.awt.Rectangle;
import java.awt.SystemTray;
import java.awt.TrayIcon;
import java.awt.Window;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Cross-platform OS system tray manager providing resident background mode,
 * quick queue controls, and native desktop completion notifications.
 *
 * <p>The right-click menu is a Swing {@link JPopupMenu} rather than an AWT {@link java.awt.PopupMenu}.
 * Since JDK 18 the default charset is UTF-8, and on Windows AWT's native (heavyweight) menus pick
 * their font chain from that charset; the UTF-8 chain contains only Arial/Wingdings/Symbol, so every
 * CJK label renders as boxes (and {@code setFont} with a physical font is ignored by native peers).
 * Swing menus are painted with Java2D, which has proper CJK font fallback.
 */
public final class TrayManager {

    public interface Callbacks {
        void onShowWindow();

        void onPauseAll();

        void onResumeAll();

        void onToggleSnailMode();

        void onExitApp();
    }

    private final Callbacks callbacks;
    private final AtomicBoolean installed = new AtomicBoolean(false);
    private volatile TrayIcon trayIcon;
    private volatile boolean minimizedNoticeShown = false;

    // EDT-confined
    private JPopupMenu popupMenu;
    private JDialog popupHost;

    public TrayManager(Callbacks callbacks) {
        this.callbacks = callbacks;
    }

    public static boolean isSupported() {
        try {
            return !GraphicsEnvironment.isHeadless() && SystemTray.isSupported();
        } catch (Throwable ignored) {
            return false;
        }
    }

    /**
     * Installs the tray icon if supported and not already installed.
     */
    public void install() {
        if (!isSupported() || !installed.compareAndSet(false, true)) {
            return;
        }
        String tooltip = I18n.t("app.brand.title");
        EventQueue.invokeLater(() -> {
            try {
                popupMenu = buildPopupMenu();
                SystemTray tray = SystemTray.getSystemTray();
                java.awt.Dimension traySize = tray.getTrayIconSize();
                int iconSize = Math.max(16, Math.min(64, traySize != null ? traySize.width : 32));
                TrayIcon icon = new TrayIcon(Icons.createAppIconBufferedImage(iconSize), tooltip);
                icon.setImageAutoSize(true);
                icon.addActionListener(e -> Platform.runLater(callbacks::onShowWindow));
                icon.addMouseListener(new MouseAdapter() {
                    @Override
                    public void mousePressed(MouseEvent e) {
                        maybeShowPopup(e);
                    }

                    @Override
                    public void mouseReleased(MouseEvent e) {
                        maybeShowPopup(e);
                    }

                    @Override
                    public void mouseClicked(MouseEvent e) {
                        if (e.getButton() == MouseEvent.BUTTON1 && e.getClickCount() >= 1) {
                            Platform.runLater(callbacks::onShowWindow);
                        }
                    }
                });
                tray.add(icon);
                this.trayIcon = icon;
            } catch (Throwable ignored) {
                installed.set(false);
            }
        });
    }

    public boolean isInstalled() {
        return installed.get() && trayIcon != null;
    }

    /**
     * Rebuilds localized menu labels and tooltip after a runtime language switch.
     */
    public void refreshLocale() {
        TrayIcon icon = this.trayIcon;
        if (icon == null) {
            return;
        }
        String tooltip = I18n.t("app.brand.title");
        EventQueue.invokeLater(() -> {
            try {
                icon.setToolTip(tooltip);
                hidePopup();
                popupMenu = buildPopupMenu();
            } catch (Throwable ignored) {
            }
        });
    }

    /**
     * Displays a non-blocking OS desktop notification toast via the system tray.
     */
    public void showNotification(String title, String message) {
        TrayIcon icon = this.trayIcon;
        if (icon == null || message == null || message.trim().isEmpty()) {
            return;
        }
        final String safeTitle = (title != null && !title.trim().isEmpty()) ? title : I18n.t("app.brand.title");
        EventQueue.invokeLater(() -> {
            try {
                icon.displayMessage(safeTitle, message, TrayIcon.MessageType.INFO);
            } catch (Throwable ignored) {
            }
        });
    }

    /**
     * Shows a one-time notice the first time the window is minimized to the tray in a session.
     */
    public void showMinimizedToTrayNoticeOnce() {
        if (!minimizedNoticeShown) {
            minimizedNoticeShown = true;
            showNotification(I18n.t("app.brand.title"), I18n.t("tray.notice.minimized"));
        }
    }

    public void dispose() {
        TrayIcon icon = this.trayIcon;
        this.trayIcon = null;
        installed.set(false);
        EventQueue.invokeLater(() -> {
            try {
                hidePopup();
                if (popupHost != null) {
                    popupHost.dispose();
                    popupHost = null;
                }
                if (icon != null) {
                    SystemTray.getSystemTray().remove(icon);
                }
            } catch (Throwable ignored) {
            }
        });
    }

    // ------------------------------------------------------------------ popup handling (EDT)

    private void maybeShowPopup(MouseEvent e) {
        if (!e.isPopupTrigger() || popupMenu == null) {
            return;
        }
        Point p = resolvePopupLocation(e);
        SwingUtilities.invokeLater(() -> showPopupAt(p));
    }

    /**
     * Resolves the cursor location in Swing's logical (DPI-scaled) coordinate space.
     * On Windows HiDPI displays, {@code TrayIcon}'s {@link MouseEvent#getLocationOnScreen()}
     * returns raw physical pixels, which shifts the popup far to the bottom-right;
     * {@link MouseInfo#getPointerInfo()} returns properly scaled logical coordinates.
     */
    private static Point resolvePopupLocation(MouseEvent e) {
        try {
            PointerInfo pointer = MouseInfo.getPointerInfo();
            if (pointer != null && pointer.getLocation() != null) {
                return pointer.getLocation();
            }
        } catch (Throwable ignored) {
        }
        return e.getLocationOnScreen();
    }

    /**
     * Shows the Swing popup at the given logical screen point. A tiny undecorated, always-on-top
     * host dialog is used as the invoker so the popup can take focus and auto-dismiss when the
     * user clicks anywhere else (focus loss of the host).
     */
    private void showPopupAt(Point screenPoint) {
        if (popupMenu == null) {
            return;
        }
        java.awt.Dimension size = popupMenu.getPreferredSize();
        Rectangle screen = screenBoundsFor(screenPoint);
        // Prefer opening above the cursor (taskbar/tray is usually at the bottom),
        // keeping the menu fully inside the usable screen work area.
        int x = screenPoint.x;
        int y = screenPoint.y - size.height;
        if (x + size.width > screen.x + screen.width) {
            x = screenPoint.x - size.width;
        }
        if (y < screen.y) {
            y = screenPoint.y;
        }
        x = Math.max(screen.x, Math.min(x, screen.x + screen.width - size.width));
        y = Math.max(screen.y, Math.min(y, screen.y + screen.height - size.height));

        JDialog host = ensurePopupHost();
        host.setLocation(x, y);
        host.setVisible(true);
        host.toFront();

        popupMenu.show(host, 0, 0);
        host.requestFocus();
    }

    private JDialog ensurePopupHost() {
        if (popupHost == null) {
            JDialog host = new JDialog((Window) null);
            host.setUndecorated(true);
            host.setType(Window.Type.UTILITY);
            host.setAlwaysOnTop(true);
            host.setFocusableWindowState(true);
            host.setSize(1, 1);
            try {
                host.setOpacity(0f);
            } catch (Throwable ignored) {
                // translucency unsupported: a 1x1 undecorated window is effectively invisible anyway
            }
            host.addWindowFocusListener(new WindowAdapter() {
                @Override
                public void windowLostFocus(WindowEvent e) {
                    hidePopup();
                }
            });
            popupHost = host;
        }
        return popupHost;
    }

    private void hidePopup() {
        if (popupMenu != null && popupMenu.isVisible()) {
            popupMenu.setVisible(false);
        }
        if (popupHost != null && popupHost.isVisible()) {
            popupHost.setVisible(false);
        }
    }

    private static Rectangle screenBoundsFor(Point p) {
        try {
            for (GraphicsDevice gd : GraphicsEnvironment.getLocalGraphicsEnvironment().getScreenDevices()) {
                GraphicsConfiguration gc = gd.getDefaultConfiguration();
                Rectangle b = gc.getBounds();
                if (b.contains(p)) {
                    java.awt.Insets in = java.awt.Toolkit.getDefaultToolkit().getScreenInsets(gc);
                    return new Rectangle(b.x + in.left, b.y + in.top,
                            b.width - in.left - in.right, b.height - in.top - in.bottom);
                }
            }
        } catch (Throwable ignored) {
        }
        java.awt.Dimension d = java.awt.Toolkit.getDefaultToolkit().getScreenSize();
        return new Rectangle(0, 0, d.width, d.height);
    }

    private JPopupMenu buildPopupMenu() {
        JPopupMenu menu = new JPopupMenu();

        JMenuItem showItem = menuItem(I18n.t("tray.menu.show"), callbacks::onShowWindow);
        JMenuItem pauseAllItem = menuItem(I18n.t("tray.menu.pause_all"), callbacks::onPauseAll);
        JMenuItem resumeAllItem = menuItem(I18n.t("tray.menu.resume_all"), callbacks::onResumeAll);
        JMenuItem snailItem = menuItem(I18n.t("tray.menu.snail_toggle"), callbacks::onToggleSnailMode);
        JMenuItem exitItem = menuItem(I18n.t("tray.menu.exit"), callbacks::onExitApp);

        menu.add(showItem);
        menu.addSeparator();
        menu.add(pauseAllItem);
        menu.add(resumeAllItem);
        menu.add(snailItem);
        menu.addSeparator();
        menu.add(exitItem);

        Font font = pickMenuFont(showItem.getText(), pauseAllItem.getText(),
                resumeAllItem.getText(), snailItem.getText(), exitItem.getText());
        if (font != null) {
            for (java.awt.Component c : menu.getComponents()) {
                c.setFont(font);
            }
        }
        menu.addPopupMenuListener(new PopupMenuListener() {
            @Override
            public void popupMenuWillBecomeVisible(PopupMenuEvent e) {
            }

            @Override
            public void popupMenuWillBecomeInvisible(PopupMenuEvent e) {
                SwingUtilities.invokeLater(() -> {
                    if (popupHost != null) {
                        popupHost.setVisible(false);
                    }
                });
            }

            @Override
            public void popupMenuCanceled(PopupMenuEvent e) {
            }
        });
        return menu;
    }

    private JMenuItem menuItem(String label, Runnable action) {
        JMenuItem item = new JMenuItem(label);
        item.addActionListener(e -> {
            hidePopup();
            Platform.runLater(action);
        });
        return item;
    }

    private static final String[] MENU_FONT_CANDIDATES = {
            "Microsoft YaHei UI", "Microsoft YaHei", "Microsoft JhengHei UI", "Yu Gothic UI",
            "Malgun Gothic", "Segoe UI", "PingFang SC", "Hiragino Sans GB",
            "Noto Sans CJK SC", "Source Han Sans SC", "WenQuanYi Micro Hei"
    };
    private static volatile Set<String> installedFamilies;

    /**
     * Returns a nicer-looking installed UI font able to display all labels, falling back to the
     * Java2D logical {@code Dialog} font (which has CJK fallback) when none is found.
     */
    static Font pickMenuFont(String... labels) {
        StringBuilder all = new StringBuilder();
        for (String l : labels) {
            if (l != null) {
                all.append(l);
            }
        }
        String text = all.toString();
        try {
            Set<String> families = installedFamilies;
            if (families == null) {
                families = new HashSet<>(Arrays.asList(
                        GraphicsEnvironment.getLocalGraphicsEnvironment().getAvailableFontFamilyNames(java.util.Locale.ROOT)));
                installedFamilies = families;
            }
            for (String name : MENU_FONT_CANDIDATES) {
                if (!families.contains(name)) {
                    continue;
                }
                Font f = new Font(name, Font.PLAIN, 13);
                if (f.canDisplayUpTo(text) == -1) {
                    return f;
                }
            }
        } catch (Throwable ignored) {
        }
        return new Font(Font.DIALOG, Font.PLAIN, 13);
    }
}
