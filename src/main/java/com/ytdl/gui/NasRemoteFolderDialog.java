package com.ytdl.gui;

import com.ytdl.nas.NasConfig;
import com.ytdl.nas.NasFileService;
import com.ytdl.nas.NasRemoteEntry;
import com.ytdl.nas.SynologyPathUtil;

import javax.swing.BorderFactory;
import javax.swing.DefaultListCellRenderer;
import javax.swing.DefaultListModel;
import javax.swing.JDialog;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.ListSelectionModel;
import javax.swing.SwingUtilities;
import javax.swing.SwingWorker;
import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Window;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.util.ArrayList;
import java.util.List;

/**
 * Lightweight modal Synology NAS remote folder picker backed by {@link NasFileService} on a
 * background {@link SwingWorker} so the EDT is never blocked.
 */
public final class NasRemoteFolderDialog extends JDialog {

    private final NasFileService nasFileService;
    private final NasConfig nasConfig;
    private final String passwordOverride;

    private String currentPath;
    private String selectedPath;

    private JLabel pathLabel;
    private JLabel statusLabel;
    private DefaultListModel<FolderItem> listModel;
    private JList<FolderItem> folderList;
    private Theme.ModernButton upBtn;
    private Theme.ModernButton newFolderBtn;
    private Theme.ModernButton selectBtn;

    private NasRemoteFolderDialog(Window owner,
                                  NasFileService nasFileService,
                                  NasConfig nasConfig,
                                  String passwordOverride,
                                  String initialPath) {
        super(owner, "选择群晖 NAS 远端目录", ModalityType.APPLICATION_MODAL);
        this.nasFileService = nasFileService;
        this.nasConfig = nasConfig;
        this.passwordOverride = passwordOverride;
        this.currentPath = (initialPath != null && !initialPath.trim().isEmpty())
                ? SynologyPathUtil.toFileStationPath(initialPath)
                : "/";
        buildUi();
        pack();
        setMinimumSize(new Dimension(520, 420));
        setLocationRelativeTo(owner);
        loadDirectory(this.currentPath);
    }

    public static String chooseFolder(Component parent,
                                      NasFileService nasFileService,
                                      NasConfig nasConfig,
                                      String passwordOverride,
                                      String initialPath) {
        Window owner = parent != null ? SwingUtilities.getWindowAncestor(parent) : null;
        NasRemoteFolderDialog dialog = new NasRemoteFolderDialog(
                owner, nasFileService, nasConfig, passwordOverride, initialPath);
        dialog.setVisible(true);
        return dialog.selectedPath;
    }

    private void buildUi() {
        JPanel root = new JPanel(new BorderLayout(0, 12));
        root.setBackground(Theme.BG_CANVAS);
        root.setBorder(BorderFactory.createEmptyBorder(16, 18, 16, 18));

        // Top bar
        JPanel top = new JPanel(new BorderLayout(8, 0));
        top.setOpaque(false);

        pathLabel = new JLabel(currentPath);
        pathLabel.setFont(Theme.FONT_MONO);
        pathLabel.setForeground(Theme.ACCENT_CYAN);
        pathLabel.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createLineBorder(Theme.BORDER_DEFAULT, 1, true),
                BorderFactory.createEmptyBorder(6, 10, 6, 10)
        ));
        pathLabel.setOpaque(true);
        pathLabel.setBackground(Theme.BG_INPUT);

        JPanel topActions = new JPanel(new FlowLayout(FlowLayout.RIGHT, 6, 0));
        topActions.setOpaque(false);

        upBtn = Theme.ModernButton.secondary("上级");
        upBtn.addActionListener(e -> {
            if (!"/".equals(currentPath)) {
                loadDirectory(SynologyPathUtil.parentPath(currentPath));
            }
        });

        Theme.ModernButton refreshBtn = Theme.ModernButton.secondary("刷新");
        refreshBtn.addActionListener(e -> loadDirectory(currentPath));

        newFolderBtn = Theme.ModernButton.secondary("新建文件夹");
        newFolderBtn.addActionListener(e -> promptCreateFolder());

        topActions.add(upBtn);
        topActions.add(refreshBtn);
        topActions.add(newFolderBtn);

        top.add(pathLabel, BorderLayout.CENTER);
        top.add(topActions, BorderLayout.EAST);
        root.add(top, BorderLayout.NORTH);

        // Folder list
        listModel = new DefaultListModel<FolderItem>();
        folderList = new JList<FolderItem>(listModel);
        folderList.setBackground(Theme.BG_CARD);
        folderList.setForeground(Theme.TEXT_PRIMARY);
        folderList.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        folderList.setFixedCellHeight(34);
        folderList.setCellRenderer(new DefaultListCellRenderer() {
            @Override
            public Component getListCellRendererComponent(JList<?> list, Object value, int index,
                                                          boolean isSelected, boolean cellHasFocus) {
                JLabel lbl = (JLabel) super.getListCellRendererComponent(list, value, index, isSelected, cellHasFocus);
                FolderItem item = (FolderItem) value;
                lbl.setIcon(Icons.folder(16, item.share ? Theme.ACCENT_CYAN : Theme.ACCENT_AMBER));
                lbl.setIconTextGap(10);
                lbl.setFont(Theme.FONT_BODY);
                lbl.setText(item.share ? (item.name + "  (共享文件夹)") : item.name);
                lbl.setBorder(BorderFactory.createEmptyBorder(4, 12, 4, 12));
                if (isSelected) {
                    lbl.setBackground(Theme.PILL_BLUE_BG);
                    lbl.setForeground(Theme.PILL_BLUE_FG);
                } else {
                    lbl.setBackground(Theme.BG_CARD);
                    lbl.setForeground(Theme.TEXT_PRIMARY);
                }
                return lbl;
            }
        });
        folderList.addMouseListener(new MouseAdapter() {
            @Override
            public void mouseClicked(MouseEvent e) {
                if (e.getClickCount() == 2) {
                    FolderItem sel = folderList.getSelectedValue();
                    if (sel != null) {
                        loadDirectory(sel.path);
                    }
                }
            }
        });

        JScrollPane scroll = new JScrollPane(folderList);
        Theme.styleDarkScrollPane(scroll, Theme.BG_CARD);
        scroll.setBorder(BorderFactory.createLineBorder(Theme.BORDER_SUBTLE, 1, true));
        root.add(scroll, BorderLayout.CENTER);

        // Footer
        JPanel footer = new JPanel(new BorderLayout(8, 0));
        footer.setOpaque(false);

        statusLabel = new JLabel("双击文件夹进入，或点击右侧按钮选择当前目录");
        statusLabel.setFont(Theme.FONT_SMALL);
        statusLabel.setForeground(Theme.TEXT_MUTED);

        JPanel btnRow = new JPanel(new FlowLayout(FlowLayout.RIGHT, 8, 0));
        btnRow.setOpaque(false);

        Theme.ModernButton cancelBtn = Theme.ModernButton.secondary("取消");
        cancelBtn.addActionListener(e -> {
            selectedPath = null;
            dispose();
        });

        selectBtn = Theme.ModernButton.primary("选择此目录");
        selectBtn.addActionListener(e -> {
            FolderItem sel = folderList.getSelectedValue();
            if (sel != null) {
                selectedPath = sel.path;
            } else if (!"/".equals(currentPath)) {
                selectedPath = currentPath;
            } else {
                JOptionPane.showMessageDialog(this, "请先进入或选中一个共享文件夹（如 /downloads）。",
                        "提示", JOptionPane.INFORMATION_MESSAGE);
                return;
            }
            dispose();
        });

        btnRow.add(cancelBtn);
        btnRow.add(selectBtn);

        footer.add(statusLabel, BorderLayout.CENTER);
        footer.add(btnRow, BorderLayout.EAST);
        root.add(footer, BorderLayout.SOUTH);

        setContentPane(root);
    }

    private void loadDirectory(final String targetDir) {
        final String normalized = SynologyPathUtil.toFileStationPath(targetDir);
        pathLabel.setText(normalized);
        statusLabel.setText("正在加载目录...");
        statusLabel.setForeground(Theme.TEXT_SECONDARY);
        upBtn.setEnabled(!"/".equals(normalized));
        newFolderBtn.setEnabled(!"/".equals(normalized));
        listModel.clear();

        new SwingWorker<List<NasRemoteEntry>, Void>() {
            @Override
            protected List<NasRemoteEntry> doInBackground() throws Exception {
                return nasFileService.listDirectory(nasConfig, passwordOverride, normalized);
            }

            @Override
            protected void done() {
                try {
                    List<NasRemoteEntry> entries = get();
                    currentPath = normalized;
                    pathLabel.setText(currentPath);
                    upBtn.setEnabled(!"/".equals(currentPath));
                    newFolderBtn.setEnabled(!"/".equals(currentPath));

                    List<FolderItem> dirs = new ArrayList<FolderItem>();
                    for (NasRemoteEntry entry : entries) {
                        if (entry.isDirectory()) {
                            dirs.add(new FolderItem(entry.getName(), entry.getPath(), entry.isShareRoot()));
                        }
                    }
                    listModel.clear();
                    for (FolderItem d : dirs) {
                        listModel.addElement(d);
                    }
                    statusLabel.setText("当前目录下共 " + dirs.size() + " 个子目录（双击进入）");
                    statusLabel.setForeground(Theme.TEXT_MUTED);
                } catch (Exception ex) {
                    Throwable cause = ex.getCause() != null ? ex.getCause() : ex;
                    if (!"/".equals(normalized)) {
                        // Fall back cleanly to root shares if initial saved folder does not exist yet
                        loadDirectory("/");
                        return;
                    }
                    statusLabel.setText("加载失败: " + cause.getMessage());
                    statusLabel.setForeground(Theme.ACCENT_RED);
                }
            }
        }.execute();
    }

    private void promptCreateFolder() {
        if ("/".equals(currentPath)) {
            return;
        }
        String name = JOptionPane.showInputDialog(this, "在 " + currentPath + " 下新建文件夹名称：", "新建文件夹",
                JOptionPane.PLAIN_MESSAGE);
        if (name == null || name.trim().isEmpty()) {
            return;
        }
        final String folderName = name.trim();
        statusLabel.setText("正在创建文件夹 " + folderName + " ...");
        new SwingWorker<Void, Void>() {
            @Override
            protected Void doInBackground() throws Exception {
                nasFileService.createFolder(nasConfig, passwordOverride, currentPath, folderName, true);
                return null;
            }

            @Override
            protected void done() {
                try {
                    get();
                    loadDirectory(currentPath);
                } catch (Exception ex) {
                    Throwable cause = ex.getCause() != null ? ex.getCause() : ex;
                    JOptionPane.showMessageDialog(NasRemoteFolderDialog.this,
                            "创建文件夹失败：" + cause.getMessage(), "错误", JOptionPane.ERROR_MESSAGE);
                    statusLabel.setText("创建失败: " + cause.getMessage());
                    statusLabel.setForeground(Theme.ACCENT_RED);
                }
            }
        }.execute();
    }

    private static final class FolderItem {
        final String name;
        final String path;
        final boolean share;

        FolderItem(String name, String path, boolean share) {
            this.name = name;
            this.path = path;
            this.share = share;
        }
    }
}
