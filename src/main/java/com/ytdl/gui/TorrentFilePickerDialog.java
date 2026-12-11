package com.ytdl.gui;

import com.ytdl.bt.BtInputParser;
import com.ytdl.bt.TorrentFileItem;
import com.ytdl.bt.TorrentMetadata;
import com.ytdl.util.FormatUtils;

import javax.swing.BorderFactory;
import javax.swing.JDialog;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTable;
import javax.swing.table.DefaultTableCellRenderer;
import javax.swing.table.DefaultTableModel;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Frame;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Dark-themed selective file picker dialog for multi-file BitTorrent archives.
 */
public final class TorrentFilePickerDialog extends JDialog {

    private static final String[] VIDEO_EXTS = {".mp4", ".mkv", ".avi", ".mov", ".wmv", ".flv", ".webm", ".ts", ".m2ts", ".rmvb"};

    private final List<TorrentFileItem> visibleFiles = new ArrayList<TorrentFileItem>();
    private final DefaultTableModel model;
    private final JLabel selectionSummaryLabel;
    private boolean confirmed = false;
    private String selectedFilesSpec;
    private int selectedCount;

    public TorrentFilePickerDialog(Frame owner, TorrentMetadata metadata, String initialSelectionSpec) {
        super(owner, "自选种子文件 · " + metadata.getName(), true);

        for (TorrentFileItem item : metadata.getFiles()) {
            if (!item.isPadFile()) {
                visibleFiles.add(item);
            }
        }

        Set<Integer> initialSelected = null;
        if (initialSelectionSpec != null && !initialSelectionSpec.trim().isEmpty()) {
            try {
                initialSelected = BtInputParser.parseFileSelectionSpec(initialSelectionSpec, metadata.getFiles().size());
            } catch (Exception ignored) {
            }
        }

        JPanel root = new JPanel(new BorderLayout(0, 12));
        root.setBackground(Theme.BG_CANVAS);
        root.setBorder(BorderFactory.createEmptyBorder(18, 20, 18, 20));

        // Top toolbar
        JPanel topBar = new JPanel(new BorderLayout(10, 0));
        topBar.setOpaque(false);

        selectionSummaryLabel = new JLabel();
        selectionSummaryLabel.setFont(Theme.FONT_SMALL_BOLD);
        selectionSummaryLabel.setForeground(Theme.PILL_BLUE_FG);

        JPanel quickBtns = new JPanel(new FlowLayout(FlowLayout.RIGHT, 6, 0));
        quickBtns.setOpaque(false);

        Theme.ModernButton allBtn = Theme.ModernButton.secondary("全选");
        Theme.ModernButton noneBtn = Theme.ModernButton.secondary("全不选");
        Theme.ModernButton videoBtn = Theme.ModernButton.secondary("仅选视频");
        Theme.ModernButton invertBtn = Theme.ModernButton.ghost("反选");

        quickBtns.add(allBtn);
        quickBtns.add(noneBtn);
        quickBtns.add(videoBtn);
        quickBtns.add(invertBtn);

        topBar.add(selectionSummaryLabel, BorderLayout.WEST);
        topBar.add(quickBtns, BorderLayout.EAST);
        root.add(topBar, BorderLayout.NORTH);

        // File table with checkbox column
        String[] cols = {"下载", "#", "文件路径", "大小"};
        model = new DefaultTableModel(cols, 0) {
            @Override
            public Class<?> getColumnClass(int columnIndex) {
                return columnIndex == 0 ? Boolean.class : String.class;
            }

            @Override
            public boolean isCellEditable(int row, int column) {
                return column == 0;
            }
        };

        for (TorrentFileItem item : visibleFiles) {
            boolean checked = (initialSelected == null || initialSelected.isEmpty())
                    || initialSelected.contains(item.getIndex());
            model.addRow(new Object[]{
                    checked,
                    String.valueOf(item.getIndex()),
                    item.getPath(),
                    FormatUtils.formatBytes(item.getSizeBytes())
            });
        }

        JTable table = new JTable(model);
        table.setRowHeight(28);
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

        table.getColumnModel().getColumn(0).setPreferredWidth(54);
        table.getColumnModel().getColumn(0).setMaxWidth(64);
        table.getColumnModel().getColumn(1).setPreferredWidth(46);
        table.getColumnModel().getColumn(1).setMaxWidth(60);
        table.getColumnModel().getColumn(2).setPreferredWidth(540);
        table.getColumnModel().getColumn(3).setPreferredWidth(100);
        table.getColumnModel().getColumn(3).setMaxWidth(120);

        DefaultTableCellRenderer textRenderer = new DefaultTableCellRenderer() {
            @Override
            public Component getTableCellRendererComponent(JTable t, Object value, boolean isSelected,
                                                           boolean hasFocus, int row, int column) {
                JLabel lbl = (JLabel) super.getTableCellRendererComponent(t, value, isSelected, false, row, column);
                lbl.setBorder(BorderFactory.createEmptyBorder(0, 8, 0, 8));
                if (!isSelected) {
                    lbl.setBackground(row % 2 == 0 ? Theme.BG_CARD : new Color(0x14, 0x19, 0x21));
                    lbl.setForeground(column == 1 ? Theme.ACCENT_CYAN
                            : (column == 3 ? Theme.TEXT_SECONDARY : Theme.TEXT_PRIMARY));
                }
                return lbl;
            }
        };
        for (int i = 1; i < table.getColumnCount(); i++) {
            table.getColumnModel().getColumn(i).setCellRenderer(textRenderer);
        }

        model.addTableModelListener(e -> refreshSummary());
        allBtn.addActionListener(e -> setAllChecked(true));
        noneBtn.addActionListener(e -> setAllChecked(false));
        invertBtn.addActionListener(e -> invertSelection());
        videoBtn.addActionListener(e -> selectVideoOnly());

        Theme.RoundedCardPanel tableWrap = new Theme.RoundedCardPanel(12);
        tableWrap.setLayout(new BorderLayout());
        tableWrap.setBorder(BorderFactory.createEmptyBorder(1, 1, 1, 1));
        JScrollPane scroll = new JScrollPane(table);
        Theme.styleDarkScrollPane(scroll, Theme.BG_CARD);
        scroll.setPreferredSize(new Dimension(780, 390));
        tableWrap.add(scroll, BorderLayout.CENTER);
        root.add(tableWrap, BorderLayout.CENTER);

        // Footer
        JPanel footer = new JPanel(new FlowLayout(FlowLayout.RIGHT, 10, 0));
        footer.setOpaque(false);

        Theme.ModernButton cancelBtn = Theme.ModernButton.ghost("取消");
        cancelBtn.addActionListener(e -> dispose());

        Theme.ModernButton confirmBtn = Theme.ModernButton.primary("确认文件选择");
        confirmBtn.addActionListener(e -> onConfirm());

        footer.add(cancelBtn);
        footer.add(confirmBtn);
        root.add(footer, BorderLayout.SOUTH);

        refreshSummary();
        setContentPane(root);
        pack();
        setLocationRelativeTo(owner);
    }

    private void setAllChecked(boolean checked) {
        for (int i = 0; i < model.getRowCount(); i++) {
            model.setValueAt(checked, i, 0);
        }
        refreshSummary();
    }

    private void invertSelection() {
        for (int i = 0; i < model.getRowCount(); i++) {
            Boolean cur = (Boolean) model.getValueAt(i, 0);
            model.setValueAt(!(cur != null && cur), i, 0);
        }
        refreshSummary();
    }

    private void selectVideoOnly() {
        for (int i = 0; i < visibleFiles.size(); i++) {
            String lower = visibleFiles.get(i).getPath().toLowerCase(Locale.ROOT);
            boolean isVideo = false;
            for (String ext : VIDEO_EXTS) {
                if (lower.endsWith(ext)) {
                    isVideo = true;
                    break;
                }
            }
            model.setValueAt(isVideo, i, 0);
        }
        refreshSummary();
    }

    private void refreshSummary() {
        int count = 0;
        long bytes = 0L;
        for (int i = 0; i < visibleFiles.size(); i++) {
            Boolean checked = (Boolean) model.getValueAt(i, 0);
            if (checked != null && checked) {
                count++;
                bytes += visibleFiles.get(i).getSizeBytes();
            }
        }
        selectionSummaryLabel.setText("已选 " + count + " / " + visibleFiles.size()
                + " 个文件  ·  合计 " + FormatUtils.formatBytes(bytes));
    }

    private void onConfirm() {
        Set<Integer> indices = new LinkedHashSet<Integer>();
        for (int i = 0; i < visibleFiles.size(); i++) {
            Boolean checked = (Boolean) model.getValueAt(i, 0);
            if (checked != null && checked) {
                indices.add(visibleFiles.get(i).getIndex());
            }
        }
        if (indices.isEmpty()) {
            JOptionPane.showMessageDialog(this, "请至少勾选 1 个需要下载的文件。", "提示", JOptionPane.WARNING_MESSAGE);
            return;
        }
        this.selectedCount = indices.size();
        this.selectedFilesSpec = (indices.size() == visibleFiles.size())
                ? null
                : BtInputParser.formatFileSelectionSpec(indices);
        this.confirmed = true;
        dispose();
    }

    public boolean isConfirmed() {
        return confirmed;
    }

    /**
     * Returns comma-separated selected file indices, or {@code null} when all files are selected.
     */
    public String getSelectedFilesSpec() {
        return selectedFilesSpec;
    }

    public int getSelectedCount() {
        return selectedCount;
    }
}
