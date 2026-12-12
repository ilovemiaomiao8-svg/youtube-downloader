package com.ytdl.gui;

import javafx.application.Platform;

import java.awt.EventQueue;
import java.awt.MenuItem;
import java.awt.PopupMenu;
import java.awt.SystemTray;
import java.awt.TrayIcon;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Cross-platform OS system tray manager providing resident background mode,
 * quick queue controls, and native desktop completion notifications.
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

    public TrayManager(Callbacks callbacks) {
        this.callbacks = callbacks;
    }

    public static boolean isSupported() {
        try {
            return !java.awt.GraphicsEnvironment.isHeadless() && SystemTray.isSupported();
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
        PopupMenu menu = buildPopupMenu();
        EventQueue.invokeLater(() -> {
            try {
                SystemTray tray = SystemTray.getSystemTray();
                java.awt.Dimension traySize = tray.getTrayIconSize();
                int iconSize = Math.max(16, Math.min(64, traySize != null ? traySize.width : 32));
                TrayIcon icon = new TrayIcon(Icons.createAppIconBufferedImage(iconSize), tooltip, menu);
                icon.setImageAutoSize(true);
                icon.addActionListener(e -> Platform.runLater(callbacks::onShowWindow));
                icon.addMouseListener(new MouseAdapter() {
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
        PopupMenu menu = buildPopupMenu();
        EventQueue.invokeLater(() -> {
            try {
                icon.setToolTip(tooltip);
                icon.setPopupMenu(menu);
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
        if (icon != null) {
            EventQueue.invokeLater(() -> {
                try {
                    SystemTray.getSystemTray().remove(icon);
                } catch (Throwable ignored) {
                }
            });
        }
    }

    private PopupMenu buildPopupMenu() {
        PopupMenu menu = new PopupMenu();

        MenuItem showItem = new MenuItem(I18n.t("tray.menu.show"));
        showItem.addActionListener(e -> Platform.runLater(callbacks::onShowWindow));

        MenuItem pauseAllItem = new MenuItem(I18n.t("tray.menu.pause_all"));
        pauseAllItem.addActionListener(e -> Platform.runLater(callbacks::onPauseAll));

        MenuItem resumeAllItem = new MenuItem(I18n.t("tray.menu.resume_all"));
        resumeAllItem.addActionListener(e -> Platform.runLater(callbacks::onResumeAll));

        MenuItem snailItem = new MenuItem(I18n.t("tray.menu.snail_toggle"));
        snailItem.addActionListener(e -> Platform.runLater(callbacks::onToggleSnailMode));

        MenuItem exitItem = new MenuItem(I18n.t("tray.menu.exit"));
        exitItem.addActionListener(e -> Platform.runLater(callbacks::onExitApp));

        menu.add(showItem);
        menu.addSeparator();
        menu.add(pauseAllItem);
        menu.add(resumeAllItem);
        menu.add(snailItem);
        menu.addSeparator();
        menu.add(exitItem);
        return menu;
    }
}
