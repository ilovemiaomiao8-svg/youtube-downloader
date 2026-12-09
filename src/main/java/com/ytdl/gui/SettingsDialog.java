package com.ytdl.gui;

import com.ytdl.DownloadService;
import com.ytdl.bilibili.BilibiliSessionStore;

import javax.swing.BorderFactory;
import javax.swing.JCheckBox;
import javax.swing.JComboBox;
import javax.swing.JDialog;
import javax.swing.JFileChooser;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JSpinner;
import javax.swing.JTextField;
import javax.swing.SpinnerNumberModel;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.FlowLayout;
import java.awt.Frame;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.Insets;
import java.io.File;

/**
 * Clean settings dialog for download directory, concurrency/threads, proxy, cookies, FFmpeg, and Bilibili login.
 */
public final class SettingsDialog extends JDialog {

    private final GuiConfig config;
    private final DownloadTaskManager taskManager;
    private final JTextField outputDirField;
    private final JSpinner threadsSpinner;
    private final JSpinner concurrentSpinner;
    private final JComboBox<String> proxyModeCombo;
    private final JTextField proxyUrlField;
    private final JTextField cookiesField;
    private final JTextField ffmpegField;
    private final JCheckBox overwriteCheck;
    private final JLabel biliStatusLabel;
    private boolean saved = false;

    public SettingsDialog(Frame owner, GuiConfig config, DownloadTaskManager taskManager) {
        super(owner, "偏好设置", true);
        this.config = config;
        this.taskManager = taskManager;

        JPanel root = new JPanel(new BorderLayout(0, 14));
        root.setBackground(Theme.BG_CANVAS);
        root.setBorder(BorderFactory.createEmptyBorder(18, 20, 16, 20));

        Theme.RoundedCardPanel formCard = new Theme.RoundedCardPanel(12);
        formCard.setLayout(new GridBagLayout());
        formCard.setBorder(BorderFactory.createEmptyBorder(16, 18, 16, 18));

        GridBagConstraints gbc = new GridBagConstraints();
        gbc.insets = new Insets(6, 6, 6, 6);
        gbc.anchor = GridBagConstraints.WEST;
        gbc.fill = GridBagConstraints.HORIZONTAL;

        int row = 0;

        // Output Dir
        outputDirField = Theme.createStyledTextField("视频默认保存目录");
        outputDirField.setText(config.getOutputDir());
        Theme.ModernButton browseDirBtn = Theme.ModernButton.secondary("浏览...");
        browseDirBtn.addActionListener(e -> chooseDirectory(outputDirField));
        addRow(formCard, gbc, row++, "默认下载目录", wrapWithButton(outputDirField, browseDirBtn));

        // Threads & Max Concurrent Tasks
        threadsSpinner = new JSpinner(new SpinnerNumberModel(config.getThreads(), 1, 16, 1));
        concurrentSpinner = new JSpinner(new SpinnerNumberModel(config.getMaxConcurrentTasks(), 1, 4, 1));
        JPanel perfPanel = new JPanel(new FlowLayout(FlowLayout.LEFT, 10, 0));
        perfPanel.setOpaque(false);
        perfPanel.add(new JLabel("单任务分片线程:"));
        perfPanel.add(threadsSpinner);
        perfPanel.add(new JLabel("同时下载任务数:"));
        perfPanel.add(concurrentSpinner);
        addRow(formCard, gbc, row++, "下载性能配置", perfPanel);

        // Proxy mode
        proxyModeCombo = new JComboBox<String>(new String[]{
                "自动检测（环境变量 / Windows 系统代理）",
                "手动指定代理地址",
                "直连（禁用代理）"
        });
        if (config.getProxyMode() == GuiConfig.ProxyMode.MANUAL) {
            proxyModeCombo.setSelectedIndex(1);
        } else if (config.getProxyMode() == GuiConfig.ProxyMode.DIRECT) {
            proxyModeCombo.setSelectedIndex(2);
        } else {
            proxyModeCombo.setSelectedIndex(0);
        }
        addRow(formCard, gbc, row++, "网络代理模式", proxyModeCombo);

        proxyUrlField = Theme.createStyledTextField("例如 http://127.0.0.1:7897 或 socks5://127.0.0.1:7897");
        proxyUrlField.setText(config.getManualProxyUrl());
        proxyUrlField.setEnabled(proxyModeCombo.getSelectedIndex() == 1);
        proxyModeCombo.addActionListener(e -> proxyUrlField.setEnabled(proxyModeCombo.getSelectedIndex() == 1));
        addRow(formCard, gbc, row++, "手动代理地址", proxyUrlField);

        // Cookies file
        cookiesField = Theme.createStyledTextField("可选：Netscape cookies.txt 路径");
        cookiesField.setText(config.getCookiesPath());
        Theme.ModernButton browseCookiesBtn = Theme.ModernButton.secondary("选择...");
        browseCookiesBtn.addActionListener(e -> chooseFile(cookiesField, "选择 cookies.txt"));
        addRow(formCard, gbc, row++, "Cookies 文件", wrapWithButton(cookiesField, browseCookiesBtn));

        // FFmpeg path
        ffmpegField = Theme.createStyledTextField("可选：留空则自动检测 PATH，未安装也可纯 Java 合并 1080p MP4");
        ffmpegField.setText(config.getFfmpegPath());
        Theme.ModernButton browseFfmpegBtn = Theme.ModernButton.secondary("选择...");
        browseFfmpegBtn.addActionListener(e -> chooseFile(ffmpegField, "选择 ffmpeg 可执行文件"));
        addRow(formCard, gbc, row++, "FFmpeg 路径", wrapWithButton(ffmpegField, browseFfmpegBtn));

        // Overwrite checkbox
        overwriteCheck = new JCheckBox("若目标文件已存在则直接覆盖（取消勾选则自动编号，如 Title (1).mp4）");
        overwriteCheck.setOpaque(false);
        overwriteCheck.setSelected(config.isOverwrite());
        addRow(formCard, gbc, row++, "文件冲突策略", overwriteCheck);

        // Bilibili account status
        JPanel biliPanel = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 0));
        biliPanel.setOpaque(false);
        biliStatusLabel = new JLabel();
        biliStatusLabel.setFont(Theme.FONT_SMALL_BOLD);
        refreshBilibiliStatusLabel();

        Theme.ModernButton qrBtn = Theme.ModernButton.secondary("扫码登录 B站");
        qrBtn.addActionListener(e -> openBilibiliQrLogin(owner));

        Theme.ModernButton logoutBtn = Theme.ModernButton.dangerGhost("清除登录");
        logoutBtn.addActionListener(e -> {
            BilibiliSessionStore.clearSavedCookies();
            refreshBilibiliStatusLabel();
        });

        biliPanel.add(biliStatusLabel);
        biliPanel.add(qrBtn);
        biliPanel.add(logoutBtn);
        addRow(formCard, gbc, row++, "Bilibili 账号", biliPanel);

        root.add(formCard, BorderLayout.CENTER);

        JPanel footer = new JPanel(new FlowLayout(FlowLayout.RIGHT, 10, 0));
        footer.setOpaque(false);

        Theme.ModernButton cancelBtn = Theme.ModernButton.secondary("取消");
        cancelBtn.addActionListener(e -> dispose());

        Theme.ModernButton saveBtn = Theme.ModernButton.primary("保存设置");
        saveBtn.addActionListener(e -> onSave());

        footer.add(cancelBtn);
        footer.add(saveBtn);
        root.add(footer, BorderLayout.SOUTH);

        setContentPane(root);
        setMinimumSize(new java.awt.Dimension(640, 460));
        pack();
        setLocationRelativeTo(owner);
    }

    public boolean isSaved() {
        return saved;
    }

    private void refreshBilibiliStatusLabel() {
        boolean loggedIn = BilibiliSessionStore.loadSavedCookieHeader() != null;
        if (loggedIn) {
            biliStatusLabel.setText("已登录（已保存本地 Session）");
            biliStatusLabel.setForeground(Theme.ACCENT_GREEN);
        } else {
            biliStatusLabel.setText("未登录（游客最高 480p）");
            biliStatusLabel.setForeground(Theme.TEXT_MUTED);
        }
    }

    private void openBilibiliQrLogin(Frame owner) {
        try {
            DownloadService svc = taskManager.createService();
            BilibiliQrDialog dlg = new BilibiliQrDialog(owner, svc);
            dlg.setVisible(true);
            refreshBilibiliStatusLabel();
        } catch (Exception ex) {
            JOptionPane.showMessageDialog(this, "无法启动扫码登录: " + ex.getMessage(),
                    "错误", JOptionPane.ERROR_MESSAGE);
        }
    }

    private void onSave() {
        String outDir = outputDirField.getText().trim();
        if (outDir.isEmpty()) {
            JOptionPane.showMessageDialog(this, "下载目录不能为空。", "提示", JOptionPane.WARNING_MESSAGE);
            return;
        }
        int modeIdx = proxyModeCombo.getSelectedIndex();
        GuiConfig.ProxyMode mode = modeIdx == 1 ? GuiConfig.ProxyMode.MANUAL
                : (modeIdx == 2 ? GuiConfig.ProxyMode.DIRECT : GuiConfig.ProxyMode.AUTO);
        if (mode == GuiConfig.ProxyMode.MANUAL && proxyUrlField.getText().trim().isEmpty()) {
            JOptionPane.showMessageDialog(this, "手动代理模式下请输入代理地址。", "提示", JOptionPane.WARNING_MESSAGE);
            return;
        }

        config.setOutputDir(outDir);
        config.setThreads(((Number) threadsSpinner.getValue()).intValue());
        config.setMaxConcurrentTasks(((Number) concurrentSpinner.getValue()).intValue());
        config.setProxyMode(mode);
        config.setManualProxyUrl(proxyUrlField.getText().trim());
        config.setCookiesPath(cookiesField.getText().trim());
        config.setFfmpegPath(ffmpegField.getText().trim());
        config.setOverwrite(overwriteCheck.isSelected());

        // Validate proxy syntax before persisting
        try {
            config.resolveProxyConfig();
        } catch (IllegalArgumentException ex) {
            JOptionPane.showMessageDialog(this, "代理地址格式无效: " + ex.getMessage(),
                    "配置错误", JOptionPane.ERROR_MESSAGE);
            return;
        }

        taskManager.applyConfigChanges();
        saved = true;
        dispose();
    }

    private void addRow(JPanel panel, GridBagConstraints gbc, int row, String labelText, java.awt.Component comp) {
        gbc.gridy = row;
        gbc.gridx = 0;
        gbc.weightx = 0.0;
        JLabel label = new JLabel(labelText);
        label.setFont(Theme.FONT_BODY_BOLD);
        label.setForeground(Theme.TEXT_PRIMARY);
        panel.add(label, gbc);

        gbc.gridx = 1;
        gbc.weightx = 1.0;
        panel.add(comp, gbc);
    }

    private JPanel wrapWithButton(JTextField field, Theme.ModernButton btn) {
        JPanel p = new JPanel(new BorderLayout(8, 0));
        p.setOpaque(false);
        p.add(field, BorderLayout.CENTER);
        p.add(btn, BorderLayout.EAST);
        return p;
    }

    private void chooseDirectory(JTextField target) {
        JFileChooser fc = new JFileChooser(new File(target.getText().trim()));
        fc.setFileSelectionMode(JFileChooser.DIRECTORIES_ONLY);
        fc.setDialogTitle("选择下载保存目录");
        if (fc.showOpenDialog(this) == JFileChooser.APPROVE_OPTION && fc.getSelectedFile() != null) {
            target.setText(fc.getSelectedFile().getAbsolutePath());
        }
    }

    private void chooseFile(JTextField target, String title) {
        JFileChooser fc = new JFileChooser();
        fc.setFileSelectionMode(JFileChooser.FILES_ONLY);
        fc.setDialogTitle(title);
        if (fc.showOpenDialog(this) == JFileChooser.APPROVE_OPTION && fc.getSelectedFile() != null) {
            target.setText(fc.getSelectedFile().getAbsolutePath());
        }
    }
}
