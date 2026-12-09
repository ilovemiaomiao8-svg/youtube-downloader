package com.ytdl.gui;

import com.ytdl.DownloadService;
import com.ytdl.bilibili.BilibiliSessionStore;

import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.JCheckBox;
import javax.swing.JComboBox;
import javax.swing.JFileChooser;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JSpinner;
import javax.swing.SpinnerNumberModel;
import javax.swing.Timer;
import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.Insets;
import java.io.File;

/**
 * Clean inline settings page embedded inside the main Antigravity-style workspace.
 */
public final class SettingsPanel extends JPanel {

    private final JFrame owner;
    private final GuiConfig config;
    private final DownloadTaskManager taskManager;
    private final Runnable onSavedCallback;

    private final Theme.PlaceholderTextField outputDirField;
    private final JSpinner threadsSpinner;
    private final JSpinner concurrentSpinner;
    private final JComboBox<String> proxyModeCombo;
    private final Theme.PlaceholderTextField proxyUrlField;
    private final Theme.PlaceholderTextField cookiesField;
    private final Theme.PlaceholderTextField ffmpegField;
    private final JCheckBox overwriteCheck;
    private final JLabel biliStatusLabel;
    private final JLabel savedToastLabel;

    public SettingsPanel(JFrame owner,
                         GuiConfig config,
                         DownloadTaskManager taskManager,
                         Runnable onSavedCallback) {
        this.owner = owner;
        this.config = config;
        this.taskManager = taskManager;
        this.onSavedCallback = onSavedCallback;

        setLayout(new BorderLayout(0, 16));
        setBackground(Theme.BG_CANVAS);
        setBorder(BorderFactory.createEmptyBorder(24, 28, 24, 28));

        // Header
        JPanel header = new JPanel(new BorderLayout());
        header.setOpaque(false);

        JPanel titleStack = new JPanel();
        titleStack.setLayout(new BoxLayout(titleStack, BoxLayout.Y_AXIS));
        titleStack.setOpaque(false);
        JLabel title = new JLabel("偏好设置");
        title.setFont(Theme.FONT_HERO);
        title.setForeground(Theme.TEXT_PRIMARY);
        JLabel subtitle = new JLabel("配置下载性能、保存路径、网络代理及平台登录状态");
        subtitle.setFont(Theme.FONT_SMALL);
        subtitle.setForeground(Theme.TEXT_MUTED);
        titleStack.add(title);
        titleStack.add(Box.createVerticalStrut(4));
        titleStack.add(subtitle);

        JPanel headerRight = new JPanel(new FlowLayout(FlowLayout.RIGHT, 10, 0));
        headerRight.setOpaque(false);

        savedToastLabel = new JLabel("✓ 已保存");
        savedToastLabel.setFont(Theme.FONT_SMALL_BOLD);
        savedToastLabel.setForeground(Theme.PILL_GREEN_FG);
        savedToastLabel.setVisible(false);

        Theme.ModernButton saveBtn = Theme.ModernButton.primary("保存设置");
        saveBtn.addActionListener(e -> onSave());

        headerRight.add(savedToastLabel);
        headerRight.add(saveBtn);

        header.add(titleStack, BorderLayout.WEST);
        header.add(headerRight, BorderLayout.EAST);
        add(header, BorderLayout.NORTH);

        // Scrollable settings cards
        JPanel content = new JPanel();
        content.setLayout(new BoxLayout(content, BoxLayout.Y_AXIS));
        content.setBackground(Theme.BG_CANVAS);

        // --- Card 1: Storage & Performance ---
        Theme.RoundedCardPanel perfCard = createSectionCard("存储与下载性能");
        JPanel perfForm = createGridPanel();
        GridBagConstraints gbc = createGbc();
        int r = 0;

        outputDirField = Theme.createDarkTextField("默认视频保存目录");
        outputDirField.setText(config.getOutputDir());
        Theme.ModernButton browseDirBtn = Theme.ModernButton.secondary("浏览...");
        browseDirBtn.addActionListener(e -> chooseDirectory(outputDirField));
        addRow(perfForm, gbc, r++, "默认下载目录", wrapWithButton(outputDirField, browseDirBtn));

        threadsSpinner = createDarkSpinner(config.getThreads(), 1, 16);
        concurrentSpinner = createDarkSpinner(config.getMaxConcurrentTasks(), 1, 4);
        JPanel spinRow = new JPanel(new FlowLayout(FlowLayout.LEFT, 12, 0));
        spinRow.setOpaque(false);
        spinRow.add(mutedLabel("单任务分片线程 (1-16):"));
        spinRow.add(threadsSpinner);
        spinRow.add(Box.createHorizontalStrut(8));
        spinRow.add(mutedLabel("同时下载任务数 (1-4):"));
        spinRow.add(concurrentSpinner);
        addRow(perfForm, gbc, r++, "并发性能参数", spinRow);

        overwriteCheck = new JCheckBox("目标文件已存在时直接覆盖（取消勾选则自动编号，如 Title (1).mp4）");
        overwriteCheck.setOpaque(false);
        overwriteCheck.setForeground(Theme.TEXT_SECONDARY);
        overwriteCheck.setFont(Theme.FONT_SMALL);
        overwriteCheck.setFocusPainted(false);
        overwriteCheck.setSelected(config.isOverwrite());
        addRow(perfForm, gbc, r++, "文件冲突策略", overwriteCheck);

        perfCard.add(perfForm, BorderLayout.CENTER);
        content.add(perfCard);
        content.add(Box.createVerticalStrut(14));

        // --- Card 2: Network & Tools ---
        Theme.RoundedCardPanel netCard = createSectionCard("网络代理与外部工具");
        JPanel netForm = createGridPanel();
        gbc = createGbc();
        r = 0;

        proxyModeCombo = new JComboBox<String>(new String[]{
                "自动检测（环境变量 / Windows 系统代理）",
                "手动指定代理地址",
                "直连（禁用代理）"
        });
        Theme.styleDarkComboBox(proxyModeCombo);
        proxyModeCombo.setPreferredSize(new Dimension(340, 34));
        if (config.getProxyMode() == GuiConfig.ProxyMode.MANUAL) {
            proxyModeCombo.setSelectedIndex(1);
        } else if (config.getProxyMode() == GuiConfig.ProxyMode.DIRECT) {
            proxyModeCombo.setSelectedIndex(2);
        } else {
            proxyModeCombo.setSelectedIndex(0);
        }
        addRow(netForm, gbc, r++, "网络代理模式", proxyModeCombo);

        proxyUrlField = Theme.createDarkTextField("例如 http://127.0.0.1:12450 或 socks5://127.0.0.1:7897");
        proxyUrlField.setText(config.getManualProxyUrl());
        proxyUrlField.setEnabled(proxyModeCombo.getSelectedIndex() == 1);
        proxyModeCombo.addActionListener(e -> proxyUrlField.setEnabled(proxyModeCombo.getSelectedIndex() == 1));
        addRow(netForm, gbc, r++, "手动代理地址", proxyUrlField);

        cookiesField = Theme.createDarkTextField("可选：Netscape cookies.txt 路径（用于受限视频）");
        cookiesField.setText(config.getCookiesPath());
        Theme.ModernButton browseCookiesBtn = Theme.ModernButton.secondary("选择...");
        browseCookiesBtn.addActionListener(e -> chooseFile(cookiesField, "选择 cookies.txt"));
        addRow(netForm, gbc, r++, "Cookies 文件", wrapWithButton(cookiesField, browseCookiesBtn));

        ffmpegField = Theme.createDarkTextField("可选：留空则自动检测 PATH，未安装也可纯 Java 合并 1080p");
        ffmpegField.setText(config.getFfmpegPath());
        Theme.ModernButton browseFfmpegBtn = Theme.ModernButton.secondary("选择...");
        browseFfmpegBtn.addActionListener(e -> chooseFile(ffmpegField, "选择 ffmpeg 可执行文件"));
        addRow(netForm, gbc, r++, "FFmpeg 路径", wrapWithButton(ffmpegField, browseFfmpegBtn));

        netCard.add(netForm, BorderLayout.CENTER);
        content.add(netCard);
        content.add(Box.createVerticalStrut(14));

        // --- Card 3: Bilibili Account ---
        Theme.RoundedCardPanel biliCard = createSectionCard("Bilibili 账号会话");
        JPanel biliBody = new JPanel(new BorderLayout(12, 0));
        biliBody.setOpaque(false);

        biliStatusLabel = new JLabel();
        biliStatusLabel.setFont(Theme.FONT_BODY);
        biliStatusLabel.setIconTextGap(8);
        refreshBilibiliStatus();

        JPanel biliBtns = new JPanel(new FlowLayout(FlowLayout.RIGHT, 8, 0));
        biliBtns.setOpaque(false);

        Theme.ModernButton qrBtn = Theme.ModernButton.secondary("扫码登录 B站");
        qrBtn.addActionListener(e -> openBilibiliQr());

        Theme.ModernButton logoutBtn = Theme.ModernButton.dangerGhost("清除登录状态");
        logoutBtn.addActionListener(e -> {
            BilibiliSessionStore.clearSavedCookies();
            refreshBilibiliStatus();
            if (onSavedCallback != null) {
                onSavedCallback.run();
            }
        });

        biliBtns.add(qrBtn);
        biliBtns.add(logoutBtn);

        biliBody.add(biliStatusLabel, BorderLayout.CENTER);
        biliBody.add(biliBtns, BorderLayout.EAST);
        biliCard.add(biliBody, BorderLayout.CENTER);

        content.add(biliCard);
        content.add(Box.createVerticalGlue());

        JScrollPane scroll = new JScrollPane(content);
        Theme.styleDarkScrollPane(scroll, Theme.BG_CANVAS);
        add(scroll, BorderLayout.CENTER);
    }

    public void syncFromConfig() {
        outputDirField.setText(config.getOutputDir());
        threadsSpinner.setValue(config.getThreads());
        concurrentSpinner.setValue(config.getMaxConcurrentTasks());
        refreshBilibiliStatus();
    }

    public void refreshBilibiliStatus() {
        boolean loggedIn = BilibiliSessionStore.loadSavedCookieHeader() != null;
        if (loggedIn) {
            biliStatusLabel.setIcon(Icons.dot(9, Theme.ACCENT_GREEN));
            biliStatusLabel.setForeground(Theme.PILL_GREEN_FG);
            biliStatusLabel.setText("已登录 · 已保存本地 Cookie，可解锁 1080p / 4K 高画质");
        } else {
            biliStatusLabel.setIcon(Icons.dot(9, Theme.TEXT_MUTED));
            biliStatusLabel.setForeground(Theme.TEXT_SECONDARY);
            biliStatusLabel.setText("未登录 · 当前游客模式最高 480p，扫码一次即可自动保存");
        }
    }

    private void openBilibiliQr() {
        try {
            DownloadService svc = taskManager.createService();
            BilibiliQrDialog dlg = new BilibiliQrDialog(owner, svc);
            dlg.setVisible(true);
            refreshBilibiliStatus();
            if (onSavedCallback != null) {
                onSavedCallback.run();
            }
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

        try {
            config.resolveProxyConfig();
        } catch (IllegalArgumentException ex) {
            JOptionPane.showMessageDialog(this, "代理地址格式无效: " + ex.getMessage(),
                    "配置错误", JOptionPane.ERROR_MESSAGE);
            return;
        }

        taskManager.applyConfigChanges();
        if (onSavedCallback != null) {
            onSavedCallback.run();
        }

        savedToastLabel.setVisible(true);
        Timer t = new Timer(2200, ev -> savedToastLabel.setVisible(false));
        t.setRepeats(false);
        t.start();
    }

    private Theme.RoundedCardPanel createSectionCard(String heading) {
        Theme.RoundedCardPanel card = new Theme.RoundedCardPanel(12);
        card.setLayout(new BorderLayout(0, 14));
        card.setBorder(BorderFactory.createEmptyBorder(18, 20, 18, 20));
        card.setAlignmentX(Component.LEFT_ALIGNMENT);
        card.setMaximumSize(new Dimension(Integer.MAX_VALUE, 360));

        JLabel title = new JLabel(heading);
        title.setFont(Theme.FONT_SECTION);
        title.setForeground(Theme.TEXT_PRIMARY);
        card.add(title, BorderLayout.NORTH);
        return card;
    }

    private JPanel createGridPanel() {
        JPanel p = new JPanel(new GridBagLayout());
        p.setOpaque(false);
        return p;
    }

    private GridBagConstraints createGbc() {
        GridBagConstraints gbc = new GridBagConstraints();
        gbc.insets = new Insets(6, 4, 6, 8);
        gbc.anchor = GridBagConstraints.WEST;
        gbc.fill = GridBagConstraints.HORIZONTAL;
        return gbc;
    }

    private void addRow(JPanel panel, GridBagConstraints gbc, int row, String labelText, Component comp) {
        gbc.gridy = row;
        gbc.gridx = 0;
        gbc.weightx = 0.0;
        JLabel label = new JLabel(labelText);
        label.setFont(Theme.FONT_SMALL_BOLD);
        label.setForeground(Theme.TEXT_SECONDARY);
        label.setPreferredSize(new Dimension(115, 24));
        panel.add(label, gbc);

        gbc.gridx = 1;
        gbc.weightx = 1.0;
        panel.add(comp, gbc);
    }

    private JLabel mutedLabel(String text) {
        JLabel l = new JLabel(text);
        l.setFont(Theme.FONT_SMALL);
        l.setForeground(Theme.TEXT_SECONDARY);
        return l;
    }

    private JSpinner createDarkSpinner(int value, int min, int max) {
        JSpinner sp = new JSpinner(new SpinnerNumberModel(value, min, max, 1));
        sp.setPreferredSize(new Dimension(68, 30));
        sp.setBorder(BorderFactory.createLineBorder(Theme.BORDER_DEFAULT, 1, true));
        if (sp.getEditor() instanceof JSpinner.DefaultEditor) {
            JSpinner.DefaultEditor ed = (JSpinner.DefaultEditor) sp.getEditor();
            ed.getTextField().setBackground(Theme.BG_INPUT);
            ed.getTextField().setForeground(Theme.TEXT_PRIMARY);
            ed.getTextField().setCaretColor(Theme.ACCENT_BLUE);
        }
        return sp;
    }

    private JPanel wrapWithButton(Component field, Theme.ModernButton btn) {
        JPanel p = new JPanel(new BorderLayout(8, 0));
        p.setOpaque(false);
        p.add(field, BorderLayout.CENTER);
        p.add(btn, BorderLayout.EAST);
        return p;
    }

    private void chooseDirectory(Theme.PlaceholderTextField target) {
        JFileChooser fc = new JFileChooser(new File(target.getText().trim()));
        fc.setFileSelectionMode(JFileChooser.DIRECTORIES_ONLY);
        fc.setDialogTitle("选择下载保存目录");
        if (fc.showOpenDialog(this) == JFileChooser.APPROVE_OPTION && fc.getSelectedFile() != null) {
            target.setText(fc.getSelectedFile().getAbsolutePath());
        }
    }

    private void chooseFile(Theme.PlaceholderTextField target, String title) {
        JFileChooser fc = new JFileChooser();
        fc.setFileSelectionMode(JFileChooser.FILES_ONLY);
        fc.setDialogTitle(title);
        if (fc.showOpenDialog(this) == JFileChooser.APPROVE_OPTION && fc.getSelectedFile() != null) {
            target.setText(fc.getSelectedFile().getAbsolutePath());
        }
    }
}
