package com.ytdl.gui;

import com.ytdl.bt.BtInputParser;
import com.ytdl.bt.TorrentFileItem;
import com.ytdl.bt.TorrentMetadata;
import com.ytdl.util.FormatUtils;
import javafx.beans.property.BooleanProperty;
import javafx.beans.property.SimpleBooleanProperty;
import javafx.beans.property.SimpleStringProperty;
import javafx.collections.FXCollections;
import javafx.collections.ObservableList;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.TableCell;
import javafx.scene.control.TableColumn;
import javafx.scene.control.TableView;
import javafx.scene.control.cell.CheckBoxTableCell;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import javafx.stage.Modality;
import javafx.stage.Stage;
import javafx.stage.Window;

import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Set;

/**
 * Bilingual dark-themed JavaFX selective file picker dialog for multi-file BitTorrent archives.
 */
public final class TorrentFilePickerDialog {

    private static final String[] VIDEO_EXTS = {
            ".mp4", ".mkv", ".avi", ".mov", ".wmv", ".flv", ".webm", ".ts", ".m2ts", ".rmvb"
    };

    private static final class FileRow {
        final TorrentFileItem item;
        final BooleanProperty selected;

        FileRow(TorrentFileItem item, boolean initialSelected, Runnable onToggle) {
            this.item = item;
            this.selected = new SimpleBooleanProperty(initialSelected);
            this.selected.addListener((obs, oldV, newV) -> onToggle.run());
        }
    }

    private final Stage stage;
    private final ObservableList<FileRow> rows = FXCollections.observableArrayList();
    private final Label selectionSummaryLabel;
    private boolean confirmed = false;
    private String selectedFilesSpec;
    private int selectedCount;

    public TorrentFilePickerDialog(Window owner, TorrentMetadata metadata, String initialSelectionSpec) {
        this.stage = new Stage();
        stage.setTitle(I18n.t("bt_picker.title", metadata.getName()));
        stage.initModality(Modality.APPLICATION_MODAL);
        if (owner != null) {
            stage.initOwner(owner);
        }
        Theme.applyStageIcon(stage);

        Set<Integer> initialSelected = null;
        if (initialSelectionSpec != null && !initialSelectionSpec.trim().isEmpty()) {
            try {
                initialSelected = BtInputParser.parseFileSelectionSpec(initialSelectionSpec, metadata.getFiles().size());
            } catch (Exception ignored) {
            }
        }

        VBox root = new VBox(12);
        root.setPadding(new Insets(18, 20, 18, 20));
        root.getStyleClass().add("app-canvas");

        HBox topBar = new HBox(10);
        topBar.setAlignment(Pos.CENTER_LEFT);

        selectionSummaryLabel = new Label();
        selectionSummaryLabel.setStyle("-fx-font-size: 12.5px; -fx-font-weight: bold;");
        selectionSummaryLabel.setTextFill(Theme.PILL_BLUE_FG);

        Region spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);

        Button allBtn = Theme.secondaryButton(I18n.t("bt_picker.all"));
        allBtn.getStyleClass().add("btn-sm");
        Button noneBtn = Theme.secondaryButton(I18n.t("bt_picker.none"));
        noneBtn.getStyleClass().add("btn-sm");
        Button videoBtn = Theme.secondaryButton(I18n.t("bt_picker.video"));
        videoBtn.getStyleClass().add("btn-sm");
        Button invertBtn = Theme.ghostButton(I18n.t("bt_picker.invert"));
        invertBtn.getStyleClass().add("btn-sm");

        topBar.getChildren().addAll(selectionSummaryLabel, spacer, allBtn, noneBtn, videoBtn, invertBtn);

        for (TorrentFileItem item : metadata.getFiles()) {
            if (!item.isPadFile()) {
                boolean checked = (initialSelected == null || initialSelected.isEmpty())
                        || initialSelected.contains(item.getIndex());
                rows.add(new FileRow(item, checked, this::refreshSummary));
            }
        }

        TableView<FileRow> table = new TableView<>(rows);
        table.setEditable(true);
        table.getStyleClass().add("dark-table");
        table.setColumnResizePolicy(TableView.CONSTRAINED_RESIZE_POLICY_FLEX_LAST_COLUMN);
        VBox.setVgrow(table, Priority.ALWAYS);

        TableColumn<FileRow, Boolean> checkCol = new TableColumn<>(I18n.t("bt_picker.col.dl"));
        checkCol.setCellValueFactory(c -> c.getValue().selected);
        checkCol.setCellFactory(CheckBoxTableCell.forTableColumn(checkCol));
        checkCol.setEditable(true);
        checkCol.setMinWidth(58);
        checkCol.setMaxWidth(68);

        TableColumn<FileRow, String> idxCol = new TableColumn<>(I18n.t("bt_picker.col.idx"));
        idxCol.setCellValueFactory(c -> new SimpleStringProperty(String.valueOf(c.getValue().item.getIndex())));
        idxCol.setMinWidth(48);
        idxCol.setMaxWidth(64);
        idxCol.setCellFactory(col -> new TableCell<FileRow, String>() {
            @Override
            protected void updateItem(String item, boolean empty) {
                super.updateItem(item, empty);
                setText(empty ? null : item);
                setTextFill(Theme.ACCENT_CYAN);
            }
        });

        TableColumn<FileRow, String> pathCol = new TableColumn<>(I18n.t("bt_picker.col.path"));
        pathCol.setCellValueFactory(c -> new SimpleStringProperty(c.getValue().item.getPath()));
        pathCol.setPrefWidth(540);

        TableColumn<FileRow, String> sizeCol = new TableColumn<>(I18n.t("bt_picker.col.size"));
        sizeCol.setCellValueFactory(c -> new SimpleStringProperty(FormatUtils.formatBytes(c.getValue().item.getSizeBytes())));
        sizeCol.setMinWidth(95);
        sizeCol.setMaxWidth(120);

        table.getColumns().addAll(checkCol, idxCol, pathCol, sizeCol);

        allBtn.setOnAction(e -> rows.forEach(r -> r.selected.set(true)));
        noneBtn.setOnAction(e -> rows.forEach(r -> r.selected.set(false)));
        invertBtn.setOnAction(e -> rows.forEach(r -> r.selected.set(!r.selected.get())));
        videoBtn.setOnAction(e -> {
            for (FileRow r : rows) {
                String lower = r.item.getPath().toLowerCase(Locale.ROOT);
                boolean isVideo = false;
                for (String ext : VIDEO_EXTS) {
                    if (lower.endsWith(ext)) {
                        isVideo = true;
                        break;
                    }
                }
                r.selected.set(isVideo);
            }
        });

        HBox footer = new HBox(10);
        footer.setAlignment(Pos.CENTER_RIGHT);

        Button cancelBtn = Theme.ghostButton(I18n.t("common.cancel"));
        cancelBtn.setOnAction(e -> stage.close());

        Button confirmBtn = Theme.primaryButton(I18n.t("bt_picker.confirm"));
        confirmBtn.setOnAction(e -> onConfirm());

        footer.getChildren().addAll(cancelBtn, confirmBtn);
        root.getChildren().addAll(topBar, table, footer);

        refreshSummary();

        Scene scene = new Scene(root, 820, 500);
        Theme.applyStylesheet(scene);
        stage.setScene(scene);
        stage.setMinWidth(680);
        stage.setMinHeight(380);
    }

    public void showAndWait() {
        stage.showAndWait();
    }

    private void refreshSummary() {
        int count = 0;
        long bytes = 0L;
        for (FileRow r : rows) {
            if (r.selected.get()) {
                count++;
                bytes += r.item.getSizeBytes();
            }
        }
        selectionSummaryLabel.setText(I18n.t("bt_picker.summary", count, rows.size(), FormatUtils.formatBytes(bytes)));
    }

    private void onConfirm() {
        Set<Integer> indices = new LinkedHashSet<>();
        for (FileRow r : rows) {
            if (r.selected.get()) {
                indices.add(r.item.getIndex());
            }
        }
        if (indices.isEmpty()) {
            Theme.showWarning(stage, I18n.t("common.tip"), I18n.t("bt_picker.err.none"));
            return;
        }
        this.selectedCount = indices.size();
        this.selectedFilesSpec = (indices.size() == rows.size())
                ? null
                : BtInputParser.formatFileSelectionSpec(indices);
        this.confirmed = true;
        stage.close();
    }

    public boolean isConfirmed() {
        return confirmed;
    }

    public String getSelectedFilesSpec() {
        return selectedFilesSpec;
    }

    public int getSelectedCount() {
        return selectedCount;
    }
}
