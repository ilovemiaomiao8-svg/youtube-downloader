package com.ytdl.gui;

import com.ytdl.util.FormatUtils;
import com.ytdl.youtube.StreamFormat;
import com.ytdl.youtube.VideoInfo;

import javax.swing.BorderFactory;
import javax.swing.JDialog;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTable;
import javax.swing.ListSelectionModel;
import javax.swing.table.DefaultTableCellRenderer;
import javax.swing.table.DefaultTableModel;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Frame;
import java.util.List;

/**
 * Dark-themed interactive format picker allowing selection of a single stream
 * or a custom Video + Audio mux pair.
 */
public final class FormatPickerDialog extends JDialog {

    private final List<StreamFormat> formats;
    private final JTable table;
    private String selectedFormatSpec;

    public FormatPickerDialog(Frame owner, VideoInfo info, boolean ffmpegAvailable) {
        super(owner, "自选音视频流格式 · " + info.getTitle(), true);
        this.formats = info.getFormats();

        JPanel root = new JPanel(new BorderLayout(0, 14));
        root.setBackground(Theme.BG_CANVAS);
        root.setBorder(BorderFactory.createEmptyBorder(18, 20, 18, 20));

        JLabel tip = new JLabel(
                "<html><span style='color:#94A3B8;'>单击选中 <b style='color:#F1F5F9;'>1 行</b> 下载单流；按住 "
                        + "<b style='color:#F1F5F9;'>Ctrl</b> 选中 <b style='color:#F1F5F9;'>1 个视频流 + 1 个音频流</b> 自动合并。当前引擎：</span>"
                        + "<b style='color:#93C5FD;'>" + (ffmpegAvailable ? "Pure-Java + FFmpeg" : "Pure-Java (H.264 + AAC)")
                        + "</b></html>");
        tip.setFont(Theme.FONT_SMALL);
        root.add(tip, BorderLayout.NORTH);

        String[] cols = {"itag", "类型", "分辨率 / 码率", "FPS", "编码", "容器", "大小", "纯Java支持"};
        DefaultTableModel model = new DefaultTableModel(cols, 0) {
            @Override
            public boolean isCellEditable(int row, int column) {
                return false;
            }
        };

        for (StreamFormat f : formats) {
            String pureJava = f.isProgressive()
                    ? "直下"
                    : ((f.isPureJavaMuxVideo() || f.isPureJavaMuxAudio()) ? "支持" : "需 FFmpeg");
            model.addRow(new Object[]{
                    f.getItag(),
                    f.getTypeLabel(),
                    f.getResolutionLabel(),
                    f.getFps() > 0 ? String.valueOf(f.getFps()) : "-",
                    f.getShortCodecLabel(),
                    f.getContainer().toUpperCase(),
                    FormatUtils.formatBytes(f.getContentLength()),
                    pureJava
            });
        }

        table = new JTable(model);
        table.setRowHeight(30);
        table.setSelectionMode(ListSelectionModel.MULTIPLE_INTERVAL_SELECTION);
        table.setBackground(Theme.BG_CARD);
        table.setForeground(Theme.TEXT_PRIMARY);
        table.setSelectionBackground(Theme.PILL_BLUE_BG);
        table.setSelectionForeground(Theme.PILL_BLUE_FG);
        table.setGridColor(Theme.BORDER_SUBTLE);
        table.setShowVerticalLines(false);
        table.setIntercellSpacing(new Dimension(0, 1));
        table.getTableHeader().setReorderingAllowed(false);
        table.getTableHeader().setBackground(Theme.BG_SIDEBAR);
        table.getTableHeader().setForeground(Theme.TEXT_SECONDARY);
        table.getTableHeader().setBorder(BorderFactory.createMatteBorder(0, 0, 1, 0, Theme.BORDER_DEFAULT));
        table.getTableHeader().setPreferredSize(new Dimension(0, 32));

        DefaultTableCellRenderer cellRenderer = new DefaultTableCellRenderer() {
            @Override
            public Component getTableCellRendererComponent(JTable t, Object value, boolean isSelected,
                                                           boolean hasFocus, int row, int column) {
                JLabel lbl = (JLabel) super.getTableCellRendererComponent(t, value, isSelected, false, row, column);
                lbl.setBorder(BorderFactory.createEmptyBorder(0, 10, 0, 10));
                if (!isSelected) {
                    lbl.setBackground(row % 2 == 0 ? Theme.BG_CARD : new Color(0x14, 0x19, 0x21));
                    lbl.setForeground(column == 0 ? Theme.ACCENT_CYAN : Theme.TEXT_PRIMARY);
                }
                return lbl;
            }
        };
        for (int i = 0; i < table.getColumnCount(); i++) {
            table.getColumnModel().getColumn(i).setCellRenderer(cellRenderer);
        }

        Theme.RoundedCardPanel tableWrap = new Theme.RoundedCardPanel(12);
        tableWrap.setLayout(new BorderLayout());
        tableWrap.setBorder(BorderFactory.createEmptyBorder(1, 1, 1, 1));
        JScrollPane scroll = new JScrollPane(table);
        Theme.styleDarkScrollPane(scroll, Theme.BG_CARD);
        scroll.setPreferredSize(new Dimension(780, 380));
        tableWrap.add(scroll, BorderLayout.CENTER);
        root.add(tableWrap, BorderLayout.CENTER);

        JPanel footer = new JPanel(new FlowLayout(FlowLayout.RIGHT, 10, 0));
        footer.setOpaque(false);

        Theme.ModernButton cancelBtn = Theme.ModernButton.ghost("取消");
        cancelBtn.addActionListener(e -> dispose());

        Theme.ModernButton confirmBtn = Theme.ModernButton.primary("使用选中格式");
        confirmBtn.addActionListener(e -> onConfirm(ffmpegAvailable));

        footer.add(cancelBtn);
        footer.add(confirmBtn);
        root.add(footer, BorderLayout.SOUTH);

        setContentPane(root);
        pack();
        setLocationRelativeTo(owner);
    }

    private void onConfirm(boolean ffmpegAvailable) {
        int[] rows = table.getSelectedRows();
        if (rows.length == 0) {
            JOptionPane.showMessageDialog(this, "请至少选择 1 个格式行。", "提示", JOptionPane.INFORMATION_MESSAGE);
            return;
        }
        if (rows.length == 1) {
            StreamFormat f = formats.get(rows[0]);
            selectedFormatSpec = String.valueOf(f.getItag());
            dispose();
            return;
        }
        if (rows.length == 2) {
            StreamFormat a = formats.get(rows[0]);
            StreamFormat b = formats.get(rows[1]);
            StreamFormat video = a.isVideoOnly() ? a : (b.isVideoOnly() ? b : null);
            StreamFormat audio = a.isAudioOnly() ? a : (b.isAudioOnly() ? b : null);
            if (video == null || audio == null) {
                JOptionPane.showMessageDialog(this,
                        "合并下载需要选择 1 个「Video Only」和 1 个「Audio Only」流。",
                        "选择无效", JOptionPane.WARNING_MESSAGE);
                return;
            }
            if (!(video.isPureJavaMuxVideo() && audio.isPureJavaMuxAudio()) && !ffmpegAvailable) {
                JOptionPane.showMessageDialog(this,
                        "所选组合 (" + video.getShortCodecLabel() + " + " + audio.getShortCodecLabel()
                                + ") 需要 FFmpeg 才能合并。未安装 FFmpeg 时请选择 H.264 + AAC 组合。",
                        "需要 FFmpeg", JOptionPane.WARNING_MESSAGE);
                return;
            }
            selectedFormatSpec = video.getItag() + "+" + audio.getItag();
            dispose();
            return;
        }
        JOptionPane.showMessageDialog(this, "最多只能选择 2 行（1 个视频流 + 1 个音频流）。", "提示", JOptionPane.WARNING_MESSAGE);
    }

    public String getSelectedFormatSpec() {
        return selectedFormatSpec;
    }
}
