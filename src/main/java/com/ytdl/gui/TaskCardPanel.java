package com.ytdl.gui;

import com.ytdl.util.FormatUtils;

import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.JLabel;
import javax.swing.JPanel;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Desktop;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.io.File;

/**
 * Reusable, zero-flicker task card rendering real-time download progress, speed, ETA,
 * resumable checkpoint badge, and pause/resume/open/delete controls.
 */
public final class TaskCardPanel extends Theme.RoundedCardPanel {

    public interface ActionHandler {
        void onPause(DownloadTask task);

        void onResume(DownloadTask task);

        void onRemove(DownloadTask task);
    }

    private final DownloadTask task;
    private final Theme.PillBadge platformBadge;
    private final JLabel titleLabel;
    private final Theme.PillBadge formatBadge;
    private final Theme.PillBadge resumeBadge;
    private final Theme.PillBadge statusBadge;

    private final Theme.SmoothProgressBar progressBar;
    private final JLabel metricsLabel;

    private final Theme.ModernButton primaryActionBtn;
    private final Theme.ModernButton openFolderBtn;
    private final Theme.ModernButton removeBtn;

    public TaskCardPanel(DownloadTask task, ActionHandler handler) {
        super(12);
        this.task = task;

        setLayout(new BorderLayout(0, 8));
        setBorder(BorderFactory.createEmptyBorder(12, 14, 12, 14));
        setMaximumSize(new Dimension(Integer.MAX_VALUE, 126));

        // Top row: Platform + Title (left) | Format + Resume + Status badges (right)
        JPanel topRow = new JPanel(new BorderLayout(10, 0));
        topRow.setOpaque(false);

        JPanel leftTitle = new JPanel();
        leftTitle.setLayout(new BoxLayout(leftTitle, BoxLayout.X_AXIS));
        leftTitle.setOpaque(false);

        boolean isBili = "Bilibili".equalsIgnoreCase(task.getPlatform());
        platformBadge = new Theme.PillBadge(
                isBili ? "Bilibili" : "YouTube",
                isBili ? new Color(0xFD, 0xF2, 0xF8) : Theme.SOFT_RED_BG,
                isBili ? Theme.ACCENT_PINK : Theme.ACCENT_RED
        );
        titleLabel = new JLabel(task.getTitle());
        titleLabel.setFont(Theme.FONT_BODY_BOLD);
        titleLabel.setForeground(Theme.TEXT_PRIMARY);

        leftTitle.add(platformBadge);
        leftTitle.add(Box.createHorizontalStrut(8));
        leftTitle.add(titleLabel);

        JPanel rightBadges = new JPanel(new FlowLayout(FlowLayout.RIGHT, 6, 0));
        rightBadges.setOpaque(false);

        formatBadge = new Theme.PillBadge(task.getFormatSummary(), Theme.SOFT_SLATE_BG, Theme.TEXT_SECONDARY);
        resumeBadge = new Theme.PillBadge("断点续传", Theme.SOFT_AMBER_BG, new Color(0xB4, 0x53, 0x09));
        resumeBadge.setVisible(false);
        statusBadge = new Theme.PillBadge(task.getStatus().getDisplayName(), Theme.SOFT_BLUE_BG, Theme.ACCENT_BLUE);

        rightBadges.add(formatBadge);
        rightBadges.add(resumeBadge);
        rightBadges.add(statusBadge);

        topRow.add(leftTitle, BorderLayout.CENTER);
        topRow.add(rightBadges, BorderLayout.EAST);
        add(topRow, BorderLayout.NORTH);

        // Middle row: Smooth custom progress bar
        progressBar = new Theme.SmoothProgressBar();
        add(progressBar, BorderLayout.CENTER);

        // Bottom row: Real-time metrics (left) + Action buttons (right)
        JPanel bottomRow = new JPanel(new BorderLayout(10, 0));
        bottomRow.setOpaque(false);

        metricsLabel = new JLabel();
        metricsLabel.setFont(Theme.FONT_SMALL);
        metricsLabel.setForeground(Theme.TEXT_SECONDARY);

        JPanel actions = new JPanel(new FlowLayout(FlowLayout.RIGHT, 6, 0));
        actions.setOpaque(false);

        primaryActionBtn = Theme.ModernButton.secondary("暂停");
        primaryActionBtn.setFont(Theme.FONT_SMALL_BOLD);
        primaryActionBtn.addActionListener(e -> {
            if (task.canPause()) {
                handler.onPause(task);
            } else if (task.canResume()) {
                handler.onResume(task);
            }
        });

        openFolderBtn = Theme.ModernButton.secondary("打开目录");
        openFolderBtn.setFont(Theme.FONT_SMALL_BOLD);
        openFolderBtn.addActionListener(e -> openOutputDirectory());

        removeBtn = Theme.ModernButton.dangerGhost("删除");
        removeBtn.setFont(Theme.FONT_SMALL_BOLD);
        removeBtn.addActionListener(e -> handler.onRemove(task));

        actions.add(primaryActionBtn);
        actions.add(openFolderBtn);
        actions.add(removeBtn);

        bottomRow.add(metricsLabel, BorderLayout.CENTER);
        bottomRow.add(actions, BorderLayout.EAST);
        add(bottomRow, BorderLayout.SOUTH);

        updateFromTask();
    }

    public DownloadTask getTask() {
        return task;
    }

    /**
     * Updates all visual indicators in-place on the Swing EDT without rebuilding components.
     */
    public void updateFromTask() {
        titleLabel.setText(truncate(task.getTitle(), 72));
        titleLabel.setToolTipText(task.getTitle());

        String fmt = task.getFormatSummary();
        if (fmt != null && !fmt.isEmpty()) {
            formatBadge.setText(truncate(fmt, 30));
            formatBadge.setToolTipText(fmt);
        }

        DownloadTask.Status status = task.getStatus();
        resumeBadge.setVisible(task.isResumed() && status != DownloadTask.Status.COMPLETED);

        updateStatusStyle(status);
        updateProgressBar(status);
        updateMetricsText(status);
        updateButtons(status);
    }

    private void updateStatusStyle(DownloadTask.Status status) {
        switch (status) {
            case DOWNLOADING:
                statusBadge.updateBadge("下载中", Theme.SOFT_BLUE_BG, Theme.ACCENT_BLUE);
                break;
            case MUXING:
                statusBadge.updateBadge("合并中", new Color(0xEE, 0xF2, 0xFF), Theme.ACCENT_INDIGO);
                break;
            case PARSING:
                statusBadge.updateBadge("解析中", Theme.SOFT_BLUE_BG, Theme.ACCENT_BLUE);
                break;
            case QUEUED:
                statusBadge.updateBadge("等待中", Theme.SOFT_SLATE_BG, Theme.TEXT_SECONDARY);
                break;
            case PAUSED:
                statusBadge.updateBadge("已暂停", Theme.SOFT_AMBER_BG, new Color(0xB4, 0x53, 0x09));
                break;
            case COMPLETED:
                statusBadge.updateBadge("已完成", Theme.SOFT_GREEN_BG, new Color(0x04, 0x78, 0x57));
                break;
            case FAILED:
                statusBadge.updateBadge("失败", Theme.SOFT_RED_BG, Theme.ACCENT_RED);
                break;
        }
    }

    private void updateProgressBar(DownloadTask.Status status) {
        double frac = task.getProgressFraction();
        String pctText = frac >= 0 ? (task.getProgressPercent() + "%") : "...";

        switch (status) {
            case COMPLETED:
                progressBar.setState(1.0, Theme.ACCENT_GREEN, new Color(0x34, 0xD3, 0x99), "100%");
                break;
            case PAUSED:
                progressBar.setState(Math.max(0.0, frac), Theme.ACCENT_AMBER, new Color(0xFB, 0xBF, 0x24),
                        frac >= 0 ? (pctText + " (已暂停)") : "已暂停");
                break;
            case FAILED:
                progressBar.setState(Math.max(0.0, frac), Theme.ACCENT_RED, new Color(0xF8, 0x71, 0x71),
                        frac >= 0 ? (pctText + " (已中断)") : "失败");
                break;
            case MUXING:
                progressBar.setState(1.0, Theme.ACCENT_INDIGO, new Color(0x81, 0x8C, 0xF8), "正在合并音视频...");
                break;
            case PARSING:
                progressBar.setState(0.08, Theme.ACCENT_BLUE, new Color(0x60, 0xA5, 0xFA), "正在解析...");
                break;
            default:
                progressBar.setState(frac, Theme.ACCENT_BLUE, new Color(0x3B, 0x82, 0xF6), pctText);
                break;
        }
    }

    private void updateMetricsText(DownloadTask.Status status) {
        if (status == DownloadTask.Status.FAILED) {
            String err = task.getErrorMessage() != null ? task.getErrorMessage() : "未知错误";
            metricsLabel.setForeground(Theme.ACCENT_RED);
            metricsLabel.setText("错误: " + truncate(err, 90));
            metricsLabel.setToolTipText(err);
            return;
        }

        metricsLabel.setForeground(Theme.TEXT_SECONDARY);
        StringBuilder sb = new StringBuilder();
        if (task.getStageLabel() != null && !task.getStageLabel().isEmpty()) {
            sb.append(task.getStageLabel());
        }

        long dl = task.getDownloadedBytes();
        long total = task.getTotalBytes();
        if (total > 0) {
            if (sb.length() > 0) {
                sb.append("   |   ");
            }
            sb.append(FormatUtils.formatBytes(dl)).append(" / ").append(FormatUtils.formatBytes(total));
        } else if (dl > 0) {
            if (sb.length() > 0) {
                sb.append("   |   ");
            }
            sb.append(FormatUtils.formatBytes(dl));
        }

        if (status == DownloadTask.Status.DOWNLOADING) {
            sb.append("   |   速度: ").append(FormatUtils.formatSpeed(task.getSpeedBytesPerSec()));
            if (task.getEtaSeconds() >= 0) {
                sb.append("   |   剩余: ").append(FormatUtils.formatDuration(task.getEtaSeconds()));
            }
        }
        metricsLabel.setText(sb.toString());
        metricsLabel.setToolTipText(sb.toString());
    }

    private void updateButtons(DownloadTask.Status status) {
        if (status == DownloadTask.Status.COMPLETED) {
            primaryActionBtn.setVisible(false);
            openFolderBtn.setVisible(true);
        } else if (task.canPause()) {
            primaryActionBtn.setVisible(true);
            primaryActionBtn.setText("暂停");
            primaryActionBtn.setPalette(Color.WHITE, Theme.SOFT_SLATE_BG, Theme.TEXT_PRIMARY, Theme.BORDER_COLOR);
            openFolderBtn.setVisible(false);
        } else if (task.canResume()) {
            primaryActionBtn.setVisible(true);
            primaryActionBtn.setText(status == DownloadTask.Status.FAILED ? "重试续传" : "继续下载");
            primaryActionBtn.setPalette(Theme.ACCENT_BLUE, Theme.ACCENT_BLUE_HOVER, Color.WHITE, null);
            openFolderBtn.setVisible(false);
        } else {
            primaryActionBtn.setVisible(false);
            openFolderBtn.setVisible(false);
        }
    }

    private void openOutputDirectory() {
        try {
            File target = task.getTargetFilePath() != null ? new File(task.getTargetFilePath()) : null;
            File dir = (target != null && target.getParentFile() != null)
                    ? target.getParentFile()
                    : new File(task.getOutputDir());
            if (dir.exists() && Desktop.isDesktopSupported()) {
                Desktop.getDesktop().open(dir);
            }
        } catch (Exception ignored) {
        }
    }

    private static String truncate(String text, int maxLen) {
        if (text == null || text.length() <= maxLen) {
            return text != null ? text : "";
        }
        return text.substring(0, maxLen - 3) + "...";
    }
}
