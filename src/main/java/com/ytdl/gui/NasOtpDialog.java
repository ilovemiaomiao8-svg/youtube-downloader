package com.ytdl.gui;

import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.JDialog;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.SwingUtilities;
import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Window;

/**
 * Modal 6-digit Synology DSM 2-Step Verification (OTP) input dialog.
 */
public final class NasOtpDialog extends JDialog {

    private String otpCode;
    private Theme.PlaceholderTextField otpField;
    private JLabel errorLabel;

    private NasOtpDialog(Window owner, String username) {
        super(owner, "群晖 NAS 双重验证 (2FA / OTP)", ModalityType.APPLICATION_MODAL);
        buildUi(username);
        pack();
        setMinimumSize(new Dimension(420, 220));
        setLocationRelativeTo(owner);
    }

    public static String promptOtp(Component parent, String username) {
        Window owner = parent != null ? SwingUtilities.getWindowAncestor(parent) : null;
        NasOtpDialog dialog = new NasOtpDialog(owner, username);
        dialog.setVisible(true);
        return dialog.otpCode;
    }

    private void buildUi(String username) {
        JPanel root = new JPanel(new BorderLayout(0, 14));
        root.setBackground(Theme.BG_CANVAS);
        root.setBorder(BorderFactory.createEmptyBorder(18, 20, 18, 20));

        Theme.RoundedCardPanel card = new Theme.RoundedCardPanel(10);
        card.setLayout(new BoxLayout(card, BoxLayout.Y_AXIS));
        card.setBorder(BorderFactory.createEmptyBorder(14, 16, 14, 16));

        String userLabel = (username != null && !username.trim().isEmpty()) ? ("账号 " + username.trim()) : "群晖账号";
        JLabel title = new JLabel(userLabel + " 已开启双重验证 (2FA)");
        title.setFont(Theme.FONT_BODY_BOLD);
        title.setForeground(Theme.TEXT_PRIMARY);
        title.setAlignmentX(Component.LEFT_ALIGNMENT);

        JLabel desc = new JLabel("<html>请输入身份验证器（Synology Secure SignIn / Google Authenticator）上的 6 位动态验证码。验证通过后将自动加密保存受信任设备令牌（did），后续登录免重复输入。</html>");
        desc.setFont(Theme.FONT_SMALL);
        desc.setForeground(Theme.TEXT_SECONDARY);
        desc.setAlignmentX(Component.LEFT_ALIGNMENT);

        otpField = Theme.createDarkTextField("输入 6 位数字动态码，例如 123456");
        otpField.setFont(Theme.FONT_MONO);
        otpField.setAlignmentX(Component.LEFT_ALIGNMENT);
        otpField.setMaximumSize(new Dimension(Integer.MAX_VALUE, 38));
        otpField.addActionListener(e -> submit());

        errorLabel = new JLabel(" ");
        errorLabel.setFont(Theme.FONT_SMALL);
        errorLabel.setForeground(Theme.ACCENT_RED);
        errorLabel.setAlignmentX(Component.LEFT_ALIGNMENT);

        card.add(title);
        card.add(Box.createVerticalStrut(6));
        card.add(desc);
        card.add(Box.createVerticalStrut(12));
        card.add(otpField);
        card.add(Box.createVerticalStrut(6));
        card.add(errorLabel);

        root.add(card, BorderLayout.CENTER);

        JPanel footer = new JPanel(new FlowLayout(FlowLayout.RIGHT, 10, 0));
        footer.setOpaque(false);

        Theme.ModernButton cancelBtn = Theme.ModernButton.secondary("取消");
        cancelBtn.addActionListener(e -> {
            otpCode = null;
            dispose();
        });

        Theme.ModernButton confirmBtn = Theme.ModernButton.primary("验证并登录");
        confirmBtn.addActionListener(e -> submit());

        footer.add(cancelBtn);
        footer.add(confirmBtn);
        root.add(footer, BorderLayout.SOUTH);

        setContentPane(root);
        SwingUtilities.invokeLater(() -> otpField.requestFocusInWindow());
    }

    private void submit() {
        String code = otpField.getText().trim().replace(" ", "");
        if (code.length() < 6) {
            errorLabel.setText("请输入完整的 6 位数字验证码");
            return;
        }
        this.otpCode = code;
        dispose();
    }
}
