package com.ytdl.gui;

import com.ytdl.DownloadService;
import com.ytdl.bilibili.BilibiliQrLogin;

import javax.swing.BorderFactory;
import javax.swing.ImageIcon;
import javax.swing.JDialog;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.SwingConstants;
import javax.swing.SwingUtilities;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Frame;
import java.awt.Image;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.awt.image.BufferedImage;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Dark-themed modal dialog rendering an in-app Bilibili QR code for high-quality login.
 */
public final class BilibiliQrDialog extends JDialog {

    private final DownloadService service;
    private final JLabel qrImageLabel;
    private final JLabel statusLabel;
    private final Theme.ModernButton refreshBtn;
    private final AtomicBoolean cancelled = new AtomicBoolean(false);
    private boolean loginSucceeded = false;
    private Thread workerThread;

    public BilibiliQrDialog(Frame owner, DownloadService service) {
        super(owner, "Bilibili 扫码登录", true);
        this.service = service;

        setDefaultCloseOperation(DISPOSE_ON_CLOSE);
        setResizable(false);

        JPanel root = new JPanel(new BorderLayout(0, 16));
        root.setBackground(Theme.BG_CANVAS);
        root.setBorder(BorderFactory.createEmptyBorder(22, 26, 20, 26));

        JLabel title = new JLabel("使用哔哩哔哩 App 扫码登录", SwingConstants.CENTER);
        title.setFont(Theme.FONT_SECTION);
        title.setForeground(Theme.TEXT_PRIMARY);
        root.add(title, BorderLayout.NORTH);

        JPanel center = new JPanel(new BorderLayout(0, 12));
        center.setOpaque(false);

        // White rounded backing so QR code scans instantly on dark UI
        Theme.RoundedCardPanel qrFrame = new Theme.RoundedCardPanel(14);
        qrFrame.setBackground(Color.WHITE);
        qrFrame.setBorderColor(Theme.BORDER_DEFAULT);
        qrFrame.setLayout(new BorderLayout());
        qrFrame.setBorder(BorderFactory.createEmptyBorder(10, 10, 10, 10));

        qrImageLabel = new JLabel("正在生成二维码...", SwingConstants.CENTER);
        qrImageLabel.setPreferredSize(new Dimension(224, 224));
        qrImageLabel.setFont(Theme.FONT_SMALL);
        qrImageLabel.setForeground(Theme.TEXT_MUTED);
        qrFrame.add(qrImageLabel, BorderLayout.CENTER);

        center.add(qrFrame, BorderLayout.CENTER);

        statusLabel = new JLabel("正在连接 Bilibili 登录服务...", SwingConstants.CENTER);
        statusLabel.setFont(Theme.FONT_SMALL);
        statusLabel.setForeground(Theme.TEXT_SECONDARY);
        center.add(statusLabel, BorderLayout.SOUTH);

        root.add(center, BorderLayout.CENTER);

        JPanel footer = new JPanel(new FlowLayout(FlowLayout.CENTER, 10, 0));
        footer.setOpaque(false);

        refreshBtn = Theme.ModernButton.secondary("刷新二维码");
        refreshBtn.addActionListener(e -> startLoginFlow());
        Theme.ModernButton cancelBtn = Theme.ModernButton.ghost("取消");
        cancelBtn.addActionListener(e -> {
            cancelled.set(true);
            dispose();
        });

        footer.add(refreshBtn);
        footer.add(cancelBtn);
        root.add(footer, BorderLayout.SOUTH);

        setContentPane(root);
        pack();
        setLocationRelativeTo(owner);

        addWindowListener(new WindowAdapter() {
            @Override
            public void windowClosing(WindowEvent e) {
                cancelled.set(true);
                if (workerThread != null) {
                    workerThread.interrupt();
                }
            }
        });

        startLoginFlow();
    }

    public boolean isLoginSucceeded() {
        return loginSucceeded;
    }

    private void startLoginFlow() {
        cancelled.set(true);
        if (workerThread != null) {
            workerThread.interrupt();
        }
        cancelled.set(false);
        refreshBtn.setEnabled(false);
        qrImageLabel.setIcon(null);
        qrImageLabel.setText("正在生成二维码...");
        statusLabel.setForeground(Theme.TEXT_SECONDARY);
        statusLabel.setText("正在连接 Bilibili 登录服务...");

        workerThread = new Thread(() -> {
            try {
                service.loginBilibiliForGui(new BilibiliQrLogin.GuiQrCallback() {
                    @Override
                    public void onQrReady(BufferedImage qrImage, String loginUrl) {
                        Image scaled = qrImage.getScaledInstance(220, 220, Image.SCALE_SMOOTH);
                        SwingUtilities.invokeLater(() -> {
                            qrImageLabel.setText(null);
                            qrImageLabel.setIcon(new ImageIcon(scaled));
                            refreshBtn.setEnabled(true);
                        });
                    }

                    @Override
                    public void onStatusChange(String statusMessage) {
                        SwingUtilities.invokeLater(() -> {
                            statusLabel.setForeground(Theme.PILL_BLUE_FG);
                            statusLabel.setText(statusMessage);
                        });
                    }

                    @Override
                    public boolean isCancelled() {
                        return cancelled.get() || Thread.currentThread().isInterrupted();
                    }
                });
                loginSucceeded = true;
                SwingUtilities.invokeLater(this::dispose);
            } catch (Exception ex) {
                if (!cancelled.get()) {
                    SwingUtilities.invokeLater(() -> {
                        statusLabel.setForeground(Theme.PILL_RED_FG);
                        statusLabel.setText(ex.getMessage() != null ? ex.getMessage() : "扫码登录失败");
                        refreshBtn.setEnabled(true);
                    });
                }
            }
        }, "ytdl-bili-qr");
        workerThread.setDaemon(true);
        workerThread.start();
    }
}
