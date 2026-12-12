package com.ytdl.gui;

import com.ytdl.nas.security.NasTlsException;

import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.JDialog;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JTextArea;
import javax.swing.SwingUtilities;
import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Window;
import java.text.SimpleDateFormat;
import java.util.Date;

/**
 * Modal TOFU (Trust-On-First-Use) TLS certificate fingerprint confirmation dialog for Synology NAS.
 * Displays a prominent red warning banner if a previously pinned SHA-256 fingerprint has changed.
 */
public final class NasCertTrustDialog extends JDialog {

    private boolean trusted = false;

    private NasCertTrustDialog(Window owner, NasTlsException tlsException) {
        super(owner,
                tlsException.isFingerprintChanged() ? "警告：群晖 NAS 证书指纹已变更" : "验证群晖 NAS 自签名证书",
                ModalityType.APPLICATION_MODAL);
        buildUi(tlsException);
        pack();
        setMinimumSize(new Dimension(560, 380));
        setLocationRelativeTo(owner);
    }

    public static boolean showAndConfirm(Component parent, NasTlsException tlsException) {
        if (tlsException == null) {
            return false;
        }
        Window owner = parent != null ? SwingUtilities.getWindowAncestor(parent) : null;
        NasCertTrustDialog dialog = new NasCertTrustDialog(owner, tlsException);
        dialog.setVisible(true);
        return dialog.trusted;
    }

    private void buildUi(NasTlsException ex) {
        JPanel root = new JPanel(new BorderLayout(0, 14));
        root.setBackground(Theme.BG_CANVAS);
        root.setBorder(BorderFactory.createEmptyBorder(18, 20, 18, 20));

        // Top banner
        Theme.RoundedCardPanel banner = new Theme.RoundedCardPanel(10);
        banner.setLayout(new BoxLayout(banner, BoxLayout.Y_AXIS));
        banner.setBorder(BorderFactory.createEmptyBorder(12, 14, 12, 14));
        if (ex.isFingerprintChanged()) {
            banner.setBackground(Theme.PILL_RED_BG);
            banner.setBorderColor(Theme.ACCENT_RED);
            JLabel title = new JLabel("严重警告：服务器证书 SHA-256 指纹与此前固定的指纹不一致！");
            title.setFont(Theme.FONT_BODY_BOLD);
            title.setForeground(Theme.PILL_RED_FG);
            title.setAlignmentX(Component.LEFT_ALIGNMENT);
            JLabel sub = new JLabel("<html>若您刚刚在群晖 DSM 中续期或更换了证书，可确认后重新固定；否则可能存在局域网中间人攻击风险，请勿轻易信任。</html>");
            sub.setFont(Theme.FONT_SMALL);
            sub.setForeground(Theme.TEXT_PRIMARY);
            sub.setAlignmentX(Component.LEFT_ALIGNMENT);
            banner.add(title);
            banner.add(Box.createVerticalStrut(4));
            banner.add(sub);
        } else {
            banner.setBackground(Theme.PILL_AMBER_BG);
            banner.setBorderColor(Theme.ACCENT_AMBER);
            JLabel title = new JLabel("首次连接：检测到群晖 NAS 使用自签名 HTTPS 证书");
            title.setFont(Theme.FONT_BODY_BOLD);
            title.setForeground(Theme.PILL_AMBER_FG);
            title.setAlignmentX(Component.LEFT_ALIGNMENT);
            JLabel sub = new JLabel("<html>请核对下方证书指纹。点击“信任并固定指纹”后，本软件将仅对该 NAS 主机采用 SHA-256 指纹固定（TOFU），不会降低任何全局 HTTPS 安全性。</html>");
            sub.setFont(Theme.FONT_SMALL);
            sub.setForeground(Theme.TEXT_PRIMARY);
            sub.setAlignmentX(Component.LEFT_ALIGNMENT);
            banner.add(title);
            banner.add(Box.createVerticalStrut(4));
            banner.add(sub);
        }
        root.add(banner, BorderLayout.NORTH);

        // Certificate details card
        Theme.RoundedCardPanel detailsCard = new Theme.RoundedCardPanel(10);
        detailsCard.setLayout(new BoxLayout(detailsCard, BoxLayout.Y_AXIS));
        detailsCard.setBorder(BorderFactory.createEmptyBorder(14, 16, 14, 16));

        addDetailRow(detailsCard, "目标地址", ex.getHost() + (ex.getPort() > 0 ? ":" + ex.getPort() : ""));
        addDetailRow(detailsCard, "证书主体 (Subject)", fallback(ex.getSubjectDn(), "（未知）"));
        addDetailRow(detailsCard, "签发机构 (Issuer)", fallback(ex.getIssuerDn(), "（未知）"));
        addDetailRow(detailsCard, "有效期", formatDate(ex.getNotBefore()) + "  至  " + formatDate(ex.getNotAfter()));

        detailsCard.add(Box.createVerticalStrut(8));
        JLabel fpLabel = new JLabel(ex.isFingerprintChanged() ? "当前收到的新 SHA-256 指纹：" : "证书 SHA-256 指纹：");
        fpLabel.setFont(Theme.FONT_SMALL_BOLD);
        fpLabel.setForeground(Theme.TEXT_SECONDARY);
        fpLabel.setAlignmentX(Component.LEFT_ALIGNMENT);
        detailsCard.add(fpLabel);
        detailsCard.add(Box.createVerticalStrut(4));
        detailsCard.add(createMonoBox(ex.getSha256Fingerprint(),
                ex.isFingerprintChanged() ? Theme.PILL_RED_FG : Theme.ACCENT_CYAN));

        if (ex.isFingerprintChanged() && !ex.getExpectedFingerprint().isEmpty()) {
            detailsCard.add(Box.createVerticalStrut(8));
            JLabel oldLabel = new JLabel("此前已信任的 SHA-256 指纹：");
            oldLabel.setFont(Theme.FONT_SMALL_BOLD);
            oldLabel.setForeground(Theme.TEXT_SECONDARY);
            oldLabel.setAlignmentX(Component.LEFT_ALIGNMENT);
            detailsCard.add(oldLabel);
            detailsCard.add(Box.createVerticalStrut(4));
            detailsCard.add(createMonoBox(ex.getExpectedFingerprint(), Theme.TEXT_SECONDARY));
        }

        root.add(detailsCard, BorderLayout.CENTER);

        // Footer buttons
        JPanel footer = new JPanel(new FlowLayout(FlowLayout.RIGHT, 10, 0));
        footer.setOpaque(false);

        Theme.ModernButton cancelBtn = Theme.ModernButton.secondary("取消连接");
        cancelBtn.addActionListener(e -> {
            trusted = false;
            dispose();
        });

        Theme.ModernButton trustBtn = Theme.ModernButton.primary(
                ex.isFingerprintChanged() ? "确认更换并固定新指纹" : "信任并固定指纹");
        if (ex.isFingerprintChanged()) {
            trustBtn.setPalette(Theme.ACCENT_RED, new java.awt.Color(0xDC, 0x26, 0x26),
                    java.awt.Color.WHITE, Theme.ACCENT_RED);
        }
        trustBtn.addActionListener(e -> {
            trusted = true;
            dispose();
        });

        footer.add(cancelBtn);
        footer.add(trustBtn);
        root.add(footer, BorderLayout.SOUTH);

        setContentPane(root);
    }

    private static void addDetailRow(JPanel parent, String key, String value) {
        JPanel row = new JPanel(new BorderLayout(10, 0));
        row.setOpaque(false);
        row.setAlignmentX(Component.LEFT_ALIGNMENT);
        row.setMaximumSize(new Dimension(Integer.MAX_VALUE, 26));

        JLabel k = new JLabel(key);
        k.setFont(Theme.FONT_SMALL_BOLD);
        k.setForeground(Theme.TEXT_MUTED);
        k.setPreferredSize(new Dimension(130, 22));

        JLabel v = new JLabel(value);
        v.setFont(Theme.FONT_SMALL);
        v.setForeground(Theme.TEXT_PRIMARY);

        row.add(k, BorderLayout.WEST);
        row.add(v, BorderLayout.CENTER);
        parent.add(row);
        parent.add(Box.createVerticalStrut(4));
    }

    private static JTextArea createMonoBox(String text, java.awt.Color fg) {
        JTextArea area = new JTextArea(text != null ? text : "");
        area.setFont(Theme.FONT_MONO);
        area.setForeground(fg);
        area.setBackground(Theme.BG_INPUT);
        area.setEditable(false);
        area.setLineWrap(true);
        area.setWrapStyleWord(false);
        area.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createLineBorder(Theme.BORDER_DEFAULT, 1, true),
                BorderFactory.createEmptyBorder(8, 10, 8, 10)
        ));
        area.setAlignmentX(Component.LEFT_ALIGNMENT);
        area.setMaximumSize(new Dimension(Integer.MAX_VALUE, 64));
        return area;
    }

    private static String formatDate(Date date) {
        if (date == null) {
            return "未知";
        }
        return new SimpleDateFormat("yyyy-MM-dd HH:mm").format(date);
    }

    private static String fallback(String s, String def) {
        return (s != null && !s.trim().isEmpty()) ? s.trim() : def;
    }
}
