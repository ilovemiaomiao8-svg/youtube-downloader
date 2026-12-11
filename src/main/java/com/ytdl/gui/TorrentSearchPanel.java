package com.ytdl.gui;

import com.ytdl.bt.search.TorrentSearchResult;
import com.ytdl.bt.search.TorrentSearchService;
import com.ytdl.util.FormatUtils;

import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.JComboBox;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTable;
import javax.swing.ListSelectionModel;
import javax.swing.SwingUtilities;
import javax.swing.table.DefaultTableCellRenderer;
import javax.swing.table.DefaultTableModel;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Insets;
import java.awt.Toolkit;
import java.awt.datatransfer.StringSelection;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/**
 * Dedicated dark-themed Torrent Search page embedded in YTDL Studio,
 * querying multiple public torrent indexers in parallel through the global proxy.
 */
public final class TorrentSearchPanel extends JPanel {

    private static final String[] CATEGORY_LABELS = {"全部分类", "视频 / 影视", "动漫", "音频 / 音乐", "软件"};
    private static final String[] CATEGORY_VALUES = {"ALL", "VIDEO", "ANIME", "AUDIO", "SOFTWARE"};

    private static final String[] SORT_LABELS = {"做种数优先", "体积从大到小", "体积从小到大", "最新发布优先"};
    private static final TorrentSearchService.SortOrder[] SORT_VALUES = {
            TorrentSearchService.SortOrder.SEEDERS,
            TorrentSearchService.SortOrder.SIZE_DESC,
            TorrentSearchService.SortOrder.SIZE_ASC,
            TorrentSearchService.SortOrder.RECENT
    };

    private final GuiConfig config;
    private final Consumer<TorrentSearchResult> onQuickDownload;
    private final Consumer<TorrentSearchResult> onParseTorrent;
    private final Consumer<String> onLog;

    private final Theme.PlaceholderTextField searchField;
    private final JComboBox<String> categoryCombo;
    private final JComboBox<String> sortCombo;
    private final Theme.ModernButton searchBtn;
    private final JPanel statusBarPanel;
    private final JLabel statusSummaryLabel;

    private final DefaultTableModel tableModel;
    private final JTable resultsTable;
    private final List<TorrentSearchResult> currentResults = new ArrayList<TorrentSearchResult>();

    public TorrentSearchPanel(GuiConfig config,
                              Consumer<TorrentSearchResult> onQuickDownload,
                              Consumer<TorrentSearchResult> onParseTorrent,
                              Consumer<String> onLog) {
        this.config = config;
        this.onQuickDownload = onQuickDownload;
        this.onParseTorrent = onParseTorrent;
        this.onLog = onLog;

        setLayout(new BorderLayout(0, 14));
        setBackground(Theme.BG_CANVAS);
        setBorder(BorderFactory.createEmptyBorder(22, 28, 20, 28));

        // ------------------------------------------------------------------
        // Top Header + Search Bar Card
        // ------------------------------------------------------------------
        JPanel topStack = new JPanel();
        topStack.setLayout(new BoxLayout(topStack, BoxLayout.Y_AXIS));
        topStack.setOpaque(false);

        JPanel header = new JPanel(new BorderLayout());
        header.setOpaque(false);
        header.setAlignmentX(Component.LEFT_ALIGNMENT);

        JPanel titleStack = new JPanel();
        titleStack.setLayout(new BoxLayout(titleStack, BoxLayout.Y_AXIS));
        titleStack.setOpaque(false);

        JLabel title = new JLabel("种子搜索");
        title.setFont(Theme.FONT_HERO);
        title.setForeground(Theme.TEXT_PRIMARY);

        JLabel subtitle = new JLabel("并行检索 Apibay / Nyaa / SolidTorrents / YTS 公开源（自动复用全局代理，结果按 InfoHash 去重）");
        subtitle.setFont(Theme.FONT_SMALL);
        subtitle.setForeground(Theme.TEXT_MUTED);

        titleStack.add(title);
        titleStack.add(Box.createVerticalStrut(4));
        titleStack.add(subtitle);
        header.add(titleStack, BorderLayout.WEST);

        topStack.add(header);
        topStack.add(Box.createVerticalStrut(14));

        // Search composer card
        Theme.RoundedCardPanel searchCard = new Theme.RoundedCardPanel(12);
        searchCard.setBackground(Theme.BG_CARD);
        searchCard.setBorderColor(Theme.BORDER_DEFAULT);
        searchCard.setLayout(new BorderLayout(10, 0));
        searchCard.setBorder(BorderFactory.createEmptyBorder(10, 14, 10, 14));
        searchCard.setAlignmentX(Component.LEFT_ALIGNMENT);
        searchCard.setMaximumSize(new Dimension(Integer.MAX_VALUE, 56));

        searchField = new Theme.PlaceholderTextField("输入电影、剧集、动漫、开源镜像或软件关键词，按 Enter 搜索...");
        searchField.setFont(Theme.FONT_BODY);
        searchField.setForeground(Theme.TEXT_PRIMARY);
        searchField.setBackground(Theme.BG_CARD);
        searchField.setCaretColor(Theme.ACCENT_BLUE);
        searchField.setOpaque(false);
        searchField.setBorder(BorderFactory.createEmptyBorder(4, 4, 4, 8));
        searchField.addActionListener(e -> triggerSearch());

        JPanel controls = new JPanel(new FlowLayout(FlowLayout.RIGHT, 8, 0));
        controls.setOpaque(false);

        categoryCombo = new JComboBox<String>(CATEGORY_LABELS);
        Theme.styleDarkComboBox(categoryCombo);
        categoryCombo.setPreferredSize(new Dimension(112, 32));

        sortCombo = new JComboBox<String>(SORT_LABELS);
        Theme.styleDarkComboBox(sortCombo);
        sortCombo.setPreferredSize(new Dimension(118, 32));
        sortCombo.addActionListener(e -> reSortCurrentResults());

        searchBtn = Theme.ModernButton.primary("搜索种子");
        searchBtn.setIcon(Icons.search(13, Color.WHITE));
        searchBtn.setIconTextGap(6);
        searchBtn.setMargin(new Insets(6, 14, 6, 14));
        searchBtn.addActionListener(e -> triggerSearch());

        controls.add(categoryCombo);
        controls.add(sortCombo);
        controls.add(searchBtn);

        searchCard.add(searchField, BorderLayout.CENTER);
        searchCard.add(controls, BorderLayout.EAST);
        topStack.add(searchCard);
        topStack.add(Box.createVerticalStrut(10));

        // Provider status strip
        statusBarPanel = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 2));
        statusBarPanel.setOpaque(false);
        statusBarPanel.setAlignmentX(Component.LEFT_ALIGNMENT);
        statusSummaryLabel = new JLabel("就绪 · 输入关键词开始聚合搜索");
        statusSummaryLabel.setFont(Theme.FONT_SMALL);
        statusSummaryLabel.setForeground(Theme.TEXT_MUTED);
        statusBarPanel.add(statusSummaryLabel);
        topStack.add(statusBarPanel);

        add(topStack, BorderLayout.NORTH);

        // ------------------------------------------------------------------
        // Center: Results Table
        // ------------------------------------------------------------------
        String[] cols = {"种子标题", "体积", "做种", "下载中", "分类", "来源", "日期"};
        tableModel = new DefaultTableModel(cols, 0) {
            @Override
            public boolean isCellEditable(int row, int column) {
                return false;
            }
        };

        resultsTable = new JTable(tableModel);
        resultsTable.setRowHeight(32);
        resultsTable.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        resultsTable.setBackground(Theme.BG_CARD);
        resultsTable.setForeground(Theme.TEXT_PRIMARY);
        resultsTable.setSelectionBackground(Theme.PILL_BLUE_BG);
        resultsTable.setSelectionForeground(Theme.PILL_BLUE_FG);
        resultsTable.setGridColor(Theme.BORDER_SUBTLE);
        resultsTable.setShowVerticalLines(false);
        resultsTable.setIntercellSpacing(new Dimension(0, 1));
        resultsTable.getTableHeader().setReorderingAllowed(false);
        resultsTable.getTableHeader().setBackground(Theme.BG_SIDEBAR);
        resultsTable.getTableHeader().setForeground(Theme.TEXT_SECONDARY);
        resultsTable.getTableHeader().setBorder(BorderFactory.createMatteBorder(0, 0, 1, 0, Theme.BORDER_DEFAULT));
        resultsTable.getTableHeader().setPreferredSize(new Dimension(0, 34));

        resultsTable.getColumnModel().getColumn(0).setPreferredWidth(410);
        resultsTable.getColumnModel().getColumn(1).setPreferredWidth(84);
        resultsTable.getColumnModel().getColumn(2).setPreferredWidth(64);
        resultsTable.getColumnModel().getColumn(3).setPreferredWidth(64);
        resultsTable.getColumnModel().getColumn(4).setPreferredWidth(88);
        resultsTable.getColumnModel().getColumn(5).setPreferredWidth(92);
        resultsTable.getColumnModel().getColumn(6).setPreferredWidth(88);

        DefaultTableCellRenderer cellRenderer = new DefaultTableCellRenderer() {
            @Override
            public Component getTableCellRendererComponent(JTable t, Object value, boolean isSelected,
                                                           boolean hasFocus, int row, int column) {
                JLabel lbl = (JLabel) super.getTableCellRendererComponent(t, value, isSelected, false, row, column);
                lbl.setBorder(BorderFactory.createEmptyBorder(0, 10, 0, 10));
                if (!isSelected) {
                    lbl.setBackground(row % 2 == 0 ? Theme.BG_CARD : new Color(0x14, 0x19, 0x21));
                    if (column == 2) {
                        lbl.setForeground(Theme.PILL_GREEN_FG);
                    } else if (column == 5) {
                        lbl.setForeground(Theme.PILL_VIOLET_FG);
                    } else if (column == 1 || column == 3 || column == 4 || column == 6) {
                        lbl.setForeground(Theme.TEXT_SECONDARY);
                    } else {
                        lbl.setForeground(Theme.TEXT_PRIMARY);
                    }
                }
                if (column == 0 && value != null) {
                    lbl.setToolTipText(value.toString());
                } else {
                    lbl.setToolTipText(null);
                }
                return lbl;
            }
        };
        for (int i = 0; i < resultsTable.getColumnCount(); i++) {
            resultsTable.getColumnModel().getColumn(i).setCellRenderer(cellRenderer);
        }

        resultsTable.addMouseListener(new MouseAdapter() {
            @Override
            public void mouseClicked(MouseEvent e) {
                if (e.getClickCount() == 2 && resultsTable.getSelectedRow() >= 0) {
                    downloadSelected();
                }
            }
        });

        Theme.RoundedCardPanel tableCard = new Theme.RoundedCardPanel(12);
        tableCard.setLayout(new BorderLayout());
        tableCard.setBorder(BorderFactory.createEmptyBorder(1, 1, 1, 1));
        JScrollPane scroll = new JScrollPane(resultsTable);
        Theme.styleDarkScrollPane(scroll, Theme.BG_CARD);
        tableCard.add(scroll, BorderLayout.CENTER);
        add(tableCard, BorderLayout.CENTER);

        // ------------------------------------------------------------------
        // Bottom Action Strip
        // ------------------------------------------------------------------
        JPanel footer = new JPanel(new BorderLayout());
        footer.setOpaque(false);

        JLabel hintLabel = new JLabel("提示：双击任意结果可直接加入 BT 下载队列，或点击「解析选文件」预览种子内文件");
        hintLabel.setFont(Theme.FONT_SMALL);
        hintLabel.setForeground(Theme.TEXT_MUTED);

        JPanel actionBtns = new JPanel(new FlowLayout(FlowLayout.RIGHT, 8, 0));
        actionBtns.setOpaque(false);

        Theme.ModernButton copyMagnetBtn = Theme.ModernButton.ghost("复制磁力链接");
        copyMagnetBtn.addActionListener(e -> copySelectedMagnet());

        Theme.ModernButton parseBtn = Theme.ModernButton.secondary("解析选文件");
        parseBtn.addActionListener(e -> parseSelected());

        Theme.ModernButton dlBtn = Theme.ModernButton.primary("立即下载");
        dlBtn.addActionListener(e -> downloadSelected());

        actionBtns.add(copyMagnetBtn);
        actionBtns.add(parseBtn);
        actionBtns.add(dlBtn);

        footer.add(hintLabel, BorderLayout.WEST);
        footer.add(actionBtns, BorderLayout.EAST);
        add(footer, BorderLayout.SOUTH);
    }

    private void triggerSearch() {
        final String query = searchField.getText().trim();
        if (query.isEmpty()) {
            JOptionPane.showMessageDialog(this, "请先输入搜索关键词。", "提示", JOptionPane.INFORMATION_MESSAGE);
            return;
        }
        final String category = CATEGORY_VALUES[Math.max(0, categoryCombo.getSelectedIndex())];
        final TorrentSearchService.SortOrder sort = SORT_VALUES[Math.max(0, sortCombo.getSelectedIndex())];

        searchBtn.setEnabled(false);
        searchBtn.setText("搜索中...");
        statusBarPanel.removeAll();
        statusSummaryLabel.setText("正在并行检索公开种子源: \"" + query + "\" ...");
        statusBarPanel.add(statusSummaryLabel);
        statusBarPanel.revalidate();
        statusBarPanel.repaint();

        if (onLog != null) {
            onLog.accept("开始搜索 BT 种子: " + query);
        }

        Thread t = new Thread(() -> {
            TorrentSearchService service = new TorrentSearchService(config.resolveProxyConfig());
            TorrentSearchService.SearchResponse resp = service.search(query, category, sort, 25);
            SwingUtilities.invokeLater(() -> {
                searchBtn.setEnabled(true);
                searchBtn.setText("搜索种子");
                currentResults.clear();
                currentResults.addAll(resp.getResults());
                rebuildTableRows();
                renderStatusBadges(resp);
                if (onLog != null) {
                    onLog.accept("种子搜索完成 [" + query + "]: 共 " + currentResults.size() + " 条去重结果");
                }
            });
        }, "ytdl-gui-bt-search");
        t.setDaemon(true);
        t.start();
    }

    private void reSortCurrentResults() {
        if (currentResults.isEmpty()) {
            return;
        }
        TorrentSearchService.SortOrder sort = SORT_VALUES[Math.max(0, sortCombo.getSelectedIndex())];
        TorrentSearchService.sortResults(currentResults, sort);
        rebuildTableRows();
    }

    private void rebuildTableRows() {
        tableModel.setRowCount(0);
        for (TorrentSearchResult r : currentResults) {
            tableModel.addRow(new Object[]{
                    r.getTitle(),
                    FormatUtils.formatBytes(r.getSizeBytes()),
                    String.valueOf(r.getSeeders()),
                    String.valueOf(r.getLeechers()),
                    r.getCategory(),
                    r.getSource(),
                    r.getPublishedDate()
            });
        }
    }

    private void renderStatusBadges(TorrentSearchService.SearchResponse resp) {
        statusBarPanel.removeAll();
        statusSummaryLabel.setText("共 " + resp.getResults().size() + " 条结果 · 数据源：");
        statusBarPanel.add(statusSummaryLabel);
        for (Map.Entry<String, String> entry : resp.getProviderStatuses().entrySet()) {
            boolean ok = !entry.getValue().startsWith("不可达");
            Theme.PillBadge badge = new Theme.PillBadge(
                    entry.getKey() + ": " + entry.getValue(),
                    ok ? Theme.PILL_GREEN_BG : Theme.PILL_AMBER_BG,
                    ok ? Theme.PILL_GREEN_FG : Theme.PILL_AMBER_FG
            );
            statusBarPanel.add(badge);
        }
        statusBarPanel.revalidate();
        statusBarPanel.repaint();
    }

    private TorrentSearchResult getSelectedResult() {
        int row = resultsTable.getSelectedRow();
        if (row < 0 || row >= currentResults.size()) {
            JOptionPane.showMessageDialog(this, "请先在列表中选中一个种子。", "提示", JOptionPane.INFORMATION_MESSAGE);
            return null;
        }
        return currentResults.get(row);
    }

    private void downloadSelected() {
        TorrentSearchResult r = getSelectedResult();
        if (r != null && onQuickDownload != null) {
            onQuickDownload.accept(r);
        }
    }

    private void parseSelected() {
        TorrentSearchResult r = getSelectedResult();
        if (r != null && onParseTorrent != null) {
            onParseTorrent.accept(r);
        }
    }

    private void copySelectedMagnet() {
        TorrentSearchResult r = getSelectedResult();
        if (r == null) {
            return;
        }
        try {
            Toolkit.getDefaultToolkit().getSystemClipboard().setContents(new StringSelection(r.getMagnetUri()), null);
            JOptionPane.showMessageDialog(this, "已复制磁力链接到剪贴板！", "已复制", JOptionPane.INFORMATION_MESSAGE);
        } catch (Exception ex) {
            JOptionPane.showMessageDialog(this, "复制失败: " + ex.getMessage(), "错误", JOptionPane.ERROR_MESSAGE);
        }
    }
}
