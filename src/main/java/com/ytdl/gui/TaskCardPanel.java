package com.ytdl.gui;

import com.ytdl.util.FormatUtils;

import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.JLabel;
import javax.swing.JMenuItem;
import javax.swing.JPanel;
import javax.swing.JPopupMenu;
import javax.swing.SwingConstants;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Desktop;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Insets;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.io.File;
import java.util.Locale;

/**
 * Antigravity-styled dark task card with crisp typography, thin glowing progress bar,
 * real-time speed/ETA readout, resumable badge, and unobtrusive controls.
 */
public final class TaskCardPanel extends Theme.RoundedCardPanel {

    private static final Color PILL_CYAN_BG = new Color(0x0D, 0x2B, 0x35);

    public interface ActionHandler {
        void onPause(DownloadTask task);

        void onResume(DownloadTask task);

        void onRemove(DownloadTask task);

        default void onRefreshUrl(DownloadTask task) {
        }

        default void onUploadToNas(DownloadTask task) {
        }
    }

    private final DownloadTask task;
    private final JLabel titleLabel;
    private final Theme.PillBadge formatBadge;
    private final Theme.PillBadge resumeBadge;
    private final Theme.PillBadge nasSyncedBadge;

    private final Theme.SmoothProgressBar progressBar;
    private final JLabel percentLabel;

    private final JLabel statusDotLabel;
    private final JLabel metricsLabel;

    private final Theme.ModernButton refreshUrlBtn;
    private final Theme.ModernButton primaryActionBtn;
    private final Theme.ModernButton openFolderBtn;
    private final Theme.ModernButton removeBtn;

    public TaskCardPanel(DownloadTask task, ActionHandler handler) {
        super(12);
        this.task = task;
        enableHoverBorder(Theme.BORDER_HOVER);

        setLayout(new BorderLayout(0, 10));
        setBorder(BorderFactory.createEmptyBorder(14, 18, 14, 16));
        setMaximumSize(new Dimension(Integer.MAX_VALUE, 114));

        // ------------------------------------------------------------------
        // Top row: Platform + Title + Badges (left) | Action Buttons (right)
        // ------------------------------------------------------------------
        JPanel topRow = new JPanel(new BorderLayout(12, 0));
        topRow.setOpaque(false);

        JPanel titleCluster = new JPanel();
        titleCluster.setLayout(new BoxLayout(titleCluster, BoxLayout.X_AXIS));
        titleCluster.setOpaque(false);

        boolean isBili = "Bilibili".equalsIgnoreCase(task.getPlatform());
        boolean isBt = task.isBtTask();
        boolean isDirect = task.isDirectTask();
        boolean isNasPull = task.isNasPullTask();
        boolean isNasUpload = task.isNasUploadTask();
        String badgeLabel = isNasPull ? "NAS拉取"
                : (isNasUpload ? "NAS上传"
                : (isDirect ? "HTTP" : (isBt ? "BT" : (isBili ? "B站" : "YouTube"))));
        Color badgeBg = isNasPull ? PILL_CYAN_BG
                : (isNasUpload ? Theme.PILL_VIOLET_BG
                : (isDirect ? PILL_CYAN_BG : (isBt ? Theme.PILL_VIOLET_BG : (isBili ? Theme.PILL_PINK_BG : Theme.PILL_RED_BG))));
        Color badgeFg = isNasPull ? Theme.ACCENT_CYAN
                : (isNasUpload ? Theme.PILL_VIOLET_FG
                : (isDirect ? Theme.ACCENT_CYAN : (isBt ? Theme.PILL_VIOLET_FG : (isBili ? Theme.PILL_PINK_FG : Theme.PILL_RED_FG))));
        Theme.PillBadge platformBadge = new Theme.PillBadge(badgeLabel, badgeBg, badgeFg);

        titleLabel = new JLabel(task.getTitle());
        titleLabel.setFont(Theme.FONT_BODY_BOLD);
        titleLabel.setForeground(Theme.TEXT_PRIMARY);

        formatBadge = new Theme.PillBadge(task.getFormatSummary(), Theme.PILL_SLATE_BG, Theme.TEXT_SECONDARY);
        resumeBadge = new Theme.PillBadge("断点续传", Theme.PILL_AMBER_BG, Theme.PILL_AMBER_FG);
        resumeBadge.setVisible(false);
        nasSyncedBadge = new Theme.PillBadge("已同步 NAS", Theme.PILL_GREEN_BG, Theme.PILL_GREEN_FG);
        nasSyncedBadge.setVisible(false);

        titleCluster.add(platformBadge);
        titleCluster.add(Box.createHorizontalStrut(8));
        titleCluster.add(titleLabel);
        titleCluster.add(Box.createHorizontalStrut(10));
        titleCluster.add(formatBadge);
        titleCluster.add(Box.createHorizontalStrut(6));
        titleCluster.add(resumeBadge);
        titleCluster.add(Box.createHorizontalStrut(6));
        titleCluster.add(nasSyncedBadge);

        JPanel actions = new JPanel(new FlowLayout(FlowLayout.RIGHT, 6, 0));
        actions.setOpaque(false);

        refreshUrlBtn = Theme.ModernButton.secondary("更新链接");
        refreshUrlBtn.setMargin(new Insets(4, 10, 4, 10));
        refreshUrlBtn.setPalette(Theme.PILL_AMBER_BG, new Color(0x3D, 0x2E, 0x15),
                Theme.PILL_AMBER_FG, new Color(0x52, 0x3D, 0x16));
        refreshUrlBtn.setToolTipText("签发链接已过期？粘贴新直链校验并续传");
        refreshUrlBtn.addActionListener(e -> handler.onRefreshUrl(task));
        refreshUrlBtn.setVisible(false);

        primaryActionBtn = Theme.ModernButton.secondary("暂停");
        primaryActionBtn.setMargin(new Insets(4, 10, 4, 10));
        primaryActionBtn.addActionListener(e -> {
            if (task.canPause()) {
                handler.onPause(task);
            } else if (task.canResume()) {
                handler.onResume(task);
            }
        });

        openFolderBtn = Theme.ModernButton.secondary("打开目录");
        openFolderBtn.setIcon(Icons.folder(13, Theme.TEXT_SECONDARY));
        openFolderBtn.setIconTextGap(6);
        openFolderBtn.setMargin(new Insets(4, 10, 4, 10));
        openFolderBtn.addActionListener(e -> openOutputDirectory());

        removeBtn = Theme.ModernButton.dangerGhost("");
        removeBtn.setIcon(Icons.close(13, Theme.TEXT_MUTED));
        removeBtn.setToolTipText("移除任务");
        removeBtn.setMargin(new Insets(4, 7, 4, 7));
        removeBtn.addActionListener(e -> handler.onRemove(task));

        actions.add(refreshUrlBtn);
        actions.add(primaryActionBtn);
        actions.add(openFolderBtn);
        actions.add(removeBtn);

        topRow.add(titleCluster, BorderLayout.CENTER);
        topRow.add(actions, BorderLayout.EAST);
        add(topRow, BorderLayout.NORTH);

        // ------------------------------------------------------------------
        // Middle row: Thin glowing progress track + crisp tabular percent
        // ------------------------------------------------------------------
        JPanel progressRow = new JPanel(new BorderLayout(12, 0));
        progressRow.setOpaque(false);

        progressBar = new Theme.SmoothProgressBar();
        JPanel barAlign = new JPanel(new BorderLayout());
        barAlign.setOpaque(false);
        barAlign.setBorder(BorderFactory.createEmptyBorder(5, 0, 5, 0));
        barAlign.add(progressBar, BorderLayout.CENTER);

        percentLabel = new JLabel("0%", SwingConstants.RIGHT);
        percentLabel.setFont(Theme.FONT_MONO);
        percentLabel.setForeground(Theme.TEXT_PRIMARY);
        percentLabel.setPreferredSize(new Dimension(46, 18));

        progressRow.add(barAlign, BorderLayout.CENTER);
        progressRow.add(percentLabel, BorderLayout.EAST);
        add(progressRow, BorderLayout.CENTER);

        // ------------------------------------------------------------------
        // Bottom row: Status dot + Stage · Size · Speed · ETA
        // ------------------------------------------------------------------
        JPanel metaRow = new JPanel(new BorderLayout(8, 0));
        metaRow.setOpaque(false);

        statusDotLabel = new JLabel();
        statusDotLabel.setFont(Theme.FONT_SMALL_BOLD);
        statusDotLabel.setIconTextGap(6);

        metricsLabel = new JLabel();
        metricsLabel.setFont(Theme.FONT_SMALL);
        metricsLabel.setForeground(Theme.TEXT_SECONDARY);

        metaRow.add(statusDotLabel, BorderLayout.WEST);
        metaRow.add(metricsLabel, BorderLayout.CENTER);
        add(metaRow, BorderLayout.SOUTH);

        installContextMenu(handler, isDirect);

        updateFromTask();
    }

    private void installContextMenu(ActionHandler handler, boolean isDirect) {
        MouseAdapter trigger = new MouseAdapter() {
            private void maybeShow(MouseEvent e) {
                if (!e.isPopupTrigger()) {
                    return;
                }
                JPopupMenu popup = new JPopupMenu();
                boolean hasItem = false;
                if (isDirect && task.canResume()) {
                    JMenuItem refreshItem = new JMenuItem("更新下载链接继续...");
                    refreshItem.addActionListener(ev -> handler.onRefreshUrl(task));
                    popup.add(refreshItem);
                    hasItem = true;
                }
                if (task.getStatus() == DownloadTask.Status.COMPLETED
                        && !task.isNasUploadTask()
                        && task.getTargetFilePath() != null
                        && new File(task.getTargetFilePath()).exists()) {
                    JMenuItem uploadItem = new JMenuItem("上传到群晖 NAS...");
                    uploadItem.addActionListener(ev -> handler.onUploadToNas(task));
                    popup.add(uploadItem);
                    hasItem = true;
                }
                if (hasItem) {
                    popup.show(e.getComponent(), e.getX(), e.getY());
                }
            }

            @Override
            public void mousePressed(MouseEvent e) {
                maybeShow(e);
            }

            @Override
            public void mouseReleased(MouseEvent e) {
                maybeShow(e);
            }
        };
        addMouseListener(trigger);
        titleLabel.addMouseListener(trigger);
        metricsLabel.addMouseListener(trigger);
    }

    public DownloadTask getTask() {
        return task;
    }

    public void updateFromTask() {
        titleLabel.setText(truncate(task.getTitle(), 52));
        titleLabel.setToolTipText(task.getTitle());

        String fmt = task.getFormatSummary();
        if (fmt != null && !fmt.isEmpty()) {
            formatBadge.setText(truncate(fmt, 26));
            formatBadge.setToolTipText(fmt);
            formatBadge.setVisible(true);
        } else {
            formatBadge.setVisible(false);
        }

        DownloadTask.Status status = task.getStatus();
        resumeBadge.setVisible(task.isResumed() && status != DownloadTask.Status.COMPLETED);
        nasSyncedBadge.setVisible(task.isNasRemoteUploaded() || task.isNasTransferCompleted());

        updateStatusAndBar(status);
        updateMetrics(status);
        updateButtons(status);
    }

    private void updateStatusAndBar(DownloadTask.Status status) {
        double frac = task.getProgressFraction();
        String pctText = frac >= 0 ? (task.getProgressPercent() + "%") : "--%";

        switch (status) {
            case DOWNLOADING:
                statusDotLabel.setIcon(Icons.dot(8, Theme.ACCENT_BLUE));
                statusDotLabel.setForeground(Theme.PILL_BLUE_FG);
                statusDotLabel.setText("下载中");
                progressBar.setState(frac, Theme.ACCENT_BLUE, Theme.ACCENT_VIOLET);
                percentLabel.setText(pctText);
                percentLabel.setForeground(Theme.TEXT_PRIMARY);
                break;
            case MUXING:
                statusDotLabel.setIcon(Icons.dot(8, Theme.ACCENT_VIOLET));
                statusDotLabel.setForeground(Theme.PILL_VIOLET_FG);
                statusDotLabel.setText("合并中");
                progressBar.setState(1.0, Theme.ACCENT_VIOLET, Theme.ACCENT_CYAN);
                percentLabel.setText("99%");
                percentLabel.setForeground(Theme.PILL_VIOLET_FG);
                break;
            case SEEDING:
                statusDotLabel.setIcon(Icons.dot(8, Theme.ACCENT_CYAN));
                statusDotLabel.setForeground(Theme.ACCENT_CYAN);
                statusDotLabel.setText("做种中");
                progressBar.setState(1.0, Theme.ACCENT_CYAN, Theme.ACCENT_GREEN);
                percentLabel.setText("100%");
                percentLabel.setForeground(Theme.ACCENT_CYAN);
                break;
            case TRANSFERRING_TO_NAS:
                statusDotLabel.setIcon(Icons.dot(8, Theme.ACCENT_CYAN));
                statusDotLabel.setForeground(Theme.ACCENT_CYAN);
                statusDotLabel.setText("写入 NAS 中");
                progressBar.setState(frac >= 0 ? frac : 0.0, Theme.ACCENT_CYAN, Theme.ACCENT_GREEN);
                percentLabel.setText(pctText);
                percentLabel.setForeground(Theme.ACCENT_CYAN);
                break;
            case UPLOADING_TO_NAS:
                statusDotLabel.setIcon(Icons.dot(8, Theme.ACCENT_VIOLET));
                statusDotLabel.setForeground(Theme.PILL_VIOLET_FG);
                statusDotLabel.setText("上传 NAS 中");
                progressBar.setState(frac >= 0 ? frac : 0.0, Theme.ACCENT_VIOLET, Theme.ACCENT_BLUE);
                percentLabel.setText(pctText);
                percentLabel.setForeground(Theme.PILL_VIOLET_FG);
                break;
            case STAGED_PENDING_NAS:
                statusDotLabel.setIcon(Icons.dot(8, Theme.ACCENT_AMBER));
                statusDotLabel.setForeground(Theme.PILL_AMBER_FG);
                statusDotLabel.setText("待写入 NAS");
                progressBar.setState(Math.max(0.0, frac), Theme.ACCENT_AMBER, Theme.ACCENT_CYAN);
                percentLabel.setText(pctText);
                percentLabel.setForeground(Theme.PILL_AMBER_FG);
                break;
            case PARSING:
                statusDotLabel.setIcon(Icons.dot(8, Theme.ACCENT_CYAN));
                statusDotLabel.setForeground(Theme.ACCENT_CYAN);
                statusDotLabel.setText("解析中");
                progressBar.setState(0.12, Theme.ACCENT_CYAN, Theme.ACCENT_BLUE);
                percentLabel.setText("...");
                percentLabel.setForeground(Theme.TEXT_SECONDARY);
                break;
            case QUEUED:
                statusDotLabel.setIcon(Icons.dot(8, Theme.TEXT_MUTED));
                statusDotLabel.setForeground(Theme.TEXT_SECONDARY);
                statusDotLabel.setText("排队中");
                progressBar.setState(Math.max(0.0, frac), Theme.TEXT_MUTED, Theme.BORDER_HOVER);
                percentLabel.setText(pctText);
                percentLabel.setForeground(Theme.TEXT_MUTED);
                break;
            case PAUSED:
                statusDotLabel.setIcon(Icons.dot(8, Theme.ACCENT_AMBER));
                statusDotLabel.setForeground(Theme.PILL_AMBER_FG);
                statusDotLabel.setText("已暂停");
                progressBar.setState(Math.max(0.0, frac), Theme.ACCENT_AMBER, new Color(0xD9, 0x77, 0x06));
                percentLabel.setText(pctText);
                percentLabel.setForeground(Theme.PILL_AMBER_FG);
                break;
            case COMPLETED:
                statusDotLabel.setIcon(Icons.dot(8, Theme.ACCENT_GREEN));
                statusDotLabel.setForeground(Theme.PILL_GREEN_FG);
                statusDotLabel.setText("已完成");
                progressBar.setState(1.0, Theme.ACCENT_GREEN, new Color(0x34, 0xD3, 0x99));
                percentLabel.setText("100%");
                percentLabel.setForeground(Theme.PILL_GREEN_FG);
                break;
            case FAILED:
                statusDotLabel.setIcon(Icons.dot(8, Theme.ACCENT_RED));
                statusDotLabel.setForeground(Theme.PILL_RED_FG);
                statusDotLabel.setText("失败");
                progressBar.setState(Math.max(0.0, frac), Theme.ACCENT_RED, new Color(0xE1, 0x1D, 0x48));
                percentLabel.setText(pctText);
                percentLabel.setForeground(Theme.PILL_RED_FG);
                break;
        }
    }

    private void updateMetrics(DownloadTask.Status status) {
        if (status == DownloadTask.Status.FAILED) {
            String err = task.getErrorMessage() != null ? task.getErrorMessage() : "未知错误";
            metricsLabel.setForeground(Theme.PILL_RED_FG);
            metricsLabel.setText("·  " + truncate(err, 90));
            metricsLabel.setToolTipText(err);
            return;
        }

        metricsLabel.setForeground(Theme.TEXT_SECONDARY);
        StringBuilder sb = new StringBuilder();
        if (task.getStageLabel() != null && !task.getStageLabel().isEmpty()) {
            sb.append("·  ").append(task.getStageLabel());
        }

        long dl = (status == DownloadTask.Status.TRANSFERRING_TO_NAS || status == DownloadTask.Status.UPLOADING_TO_NAS)
                ? task.getNasTransferredBytes()
                : task.getDownloadedBytes();
        long total = (status == DownloadTask.Status.TRANSFERRING_TO_NAS || status == DownloadTask.Status.UPLOADING_TO_NAS)
                ? task.getNasTotalBytes()
                : task.getTotalBytes();
        if (total > 0) {
            sb.append("   ·   ").append(FormatUtils.formatBytes(dl)).append(" / ").append(FormatUtils.formatBytes(total));
        } else if (dl > 0) {
            sb.append("   ·   ").append(FormatUtils.formatBytes(dl));
        }

        if (status == DownloadTask.Status.DOWNLOADING
                || status == DownloadTask.Status.TRANSFERRING_TO_NAS
                || status == DownloadTask.Status.UPLOADING_TO_NAS) {
            if (status == DownloadTask.Status.DOWNLOADING && task.isBtTask()) {
                sb.append("   ·   ↓ ").append(FormatUtils.formatSpeed(task.getSpeedBytesPerSec()));
                sb.append("  ↑ ").append(FormatUtils.formatSpeed(task.getUploadSpeedBytesPerSec()));
                sb.append("   ·   节点 ").append(task.getPeerCount())
                        .append(" (种 ").append(task.getSeedCount()).append(")");
            } else {
                sb.append("   ·   ").append(FormatUtils.formatSpeed(task.getSpeedBytesPerSec()));
            }
            if (task.getEtaSeconds() >= 0) {
                sb.append("   ·   剩余 ").append(FormatUtils.formatDuration(task.getEtaSeconds()));
            }
        } else if (status == DownloadTask.Status.SEEDING) {
            sb.append("   ·   ↑ ").append(FormatUtils.formatSpeed(task.getUploadSpeedBytesPerSec()));
            sb.append("   ·   已上传 ").append(FormatUtils.formatBytes(task.getTotalUploadedBytes()));
            sb.append(String.format(Locale.US, " (%.2fx)", task.getShareRatio()));
            sb.append("   ·   节点 ").append(task.getPeerCount());
        }
        String text = sb.toString();
        metricsLabel.setText(text);
        metricsLabel.setToolTipText(text);
    }

    private void updateButtons(DownloadTask.Status status) {
        boolean showRefresh = task.isDirectTask() && task.isAuthExpired() && task.canResume();
        refreshUrlBtn.setVisible(showRefresh);

        if (status == DownloadTask.Status.COMPLETED) {
            primaryActionBtn.setVisible(false);
            openFolderBtn.setVisible(true);
        } else if (status == DownloadTask.Status.SEEDING) {
            primaryActionBtn.setVisible(true);
            primaryActionBtn.setIcon(Icons.pause(12, Theme.TEXT_PRIMARY));
            primaryActionBtn.setText("停止做种");
            primaryActionBtn.setPalette(Theme.BG_ELEVATED, new Color(0x27, 0x2F, 0x3E),
                    Theme.TEXT_PRIMARY, Theme.BORDER_DEFAULT);
            openFolderBtn.setVisible(true);
        } else if (task.canPause()) {
            primaryActionBtn.setVisible(true);
            primaryActionBtn.setIcon(Icons.pause(12, Theme.TEXT_PRIMARY));
            primaryActionBtn.setText("暂停");
            primaryActionBtn.setPalette(Theme.BG_ELEVATED, new Color(0x27, 0x2F, 0x3E),
                    Theme.TEXT_PRIMARY, Theme.BORDER_DEFAULT);
            openFolderBtn.setVisible(false);
        } else if (task.canResume()) {
            primaryActionBtn.setVisible(true);
            primaryActionBtn.setIcon(Icons.play(12, Color.WHITE));
            primaryActionBtn.setText(status == DownloadTask.Status.FAILED ? "重试续传" : "继续");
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
            File dir;
            if (target != null && target.isDirectory()) {
                dir = target;
            } else if (target != null && target.getParentFile() != null) {
                dir = target.getParentFile();
            } else {
                dir = new File(task.getOutputDir());
            }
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
