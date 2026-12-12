package com.ytdl.gui;

import com.ytdl.bt.search.TorrentSearchResult;
import com.ytdl.bt.search.TorrentSearchService;
import com.ytdl.util.FormatUtils;
import javafx.application.Platform;
import javafx.beans.property.SimpleStringProperty;
import javafx.collections.FXCollections;
import javafx.collections.ObservableList;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.control.Button;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.control.SelectionMode;
import javafx.scene.control.TableCell;
import javafx.scene.control.TableColumn;
import javafx.scene.control.TableView;
import javafx.scene.control.TextField;
import javafx.scene.control.Tooltip;
import javafx.scene.input.Clipboard;
import javafx.scene.input.ClipboardContent;
import javafx.scene.layout.FlowPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import javafx.scene.paint.Color;
import javafx.stage.Window;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/**
 * Dedicated bilingual JavaFX + AtlantaFX Torrent Search page embedded in YTDL Studio.
 */
public final class TorrentSearchPanel extends VBox {

    private static final String[] CATEGORY_VALUES = {"ALL", "VIDEO", "ANIME", "AUDIO", "SOFTWARE"};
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

    private final TextField searchField;
    private final ComboBox<String> categoryCombo;
    private final ComboBox<String> sortCombo;
    private final Button searchBtn;
    private final FlowPane statusBarPane;
    private final Label statusSummaryLabel;

    private final ObservableList<TorrentSearchResult> tableItems = FXCollections.observableArrayList();
    private final TableView<TorrentSearchResult> resultsTable;
    private final List<TorrentSearchResult> currentResults = new ArrayList<>();

    public TorrentSearchPanel(GuiConfig config,
                              Consumer<TorrentSearchResult> onQuickDownload,
                              Consumer<TorrentSearchResult> onParseTorrent,
                              Consumer<String> onLog) {
        super(14);
        this.config = config;
        this.onQuickDownload = onQuickDownload;
        this.onParseTorrent = onParseTorrent;
        this.onLog = onLog;

        getStyleClass().add("app-canvas");
        setPadding(new Insets(22, 28, 20, 28));

        VBox titleStack = new VBox(4);
        Label title = new Label(I18n.t("search.heading"));
        title.getStyleClass().add("page-hero");
        Label subtitle = new Label(I18n.t("search.subtitle"));
        subtitle.getStyleClass().add("page-subtitle");
        titleStack.getChildren().addAll(title, subtitle);

        HBox searchCard = new HBox(10);
        searchCard.getStyleClass().add("surface-card");
        searchCard.setAlignment(Pos.CENTER_LEFT);
        searchCard.setPadding(new Insets(10, 14, 10, 14));

        searchField = new TextField();
        searchField.setPromptText(I18n.t("search.placeholder"));
        searchField.getStyleClass().add("composer-input");
        searchField.setOnAction(e -> triggerSearch());
        HBox.setHgrow(searchField, Priority.ALWAYS);

        categoryCombo = new ComboBox<>(FXCollections.observableArrayList(
                I18n.t("search.cat.all"),
                I18n.t("search.cat.video"),
                I18n.t("search.cat.anime"),
                I18n.t("search.cat.audio"),
                I18n.t("search.cat.software")
        ));
        categoryCombo.getSelectionModel().select(0);
        categoryCombo.getStyleClass().add("dark-combo");
        categoryCombo.setPrefWidth(132);

        sortCombo = new ComboBox<>(FXCollections.observableArrayList(
                I18n.t("search.sort.seeders"),
                I18n.t("search.sort.size_desc"),
                I18n.t("search.sort.size_asc"),
                I18n.t("search.sort.recent")
        ));
        sortCombo.getSelectionModel().select(0);
        sortCombo.getStyleClass().add("dark-combo");
        sortCombo.setPrefWidth(138);
        sortCombo.setOnAction(e -> reSortCurrentResults());

        searchBtn = Theme.primaryButton(I18n.t("search.btn"));
        searchBtn.setGraphic(Icons.search(13, Color.WHITE));
        searchBtn.setGraphicTextGap(6);
        searchBtn.setOnAction(e -> triggerSearch());

        searchCard.getChildren().addAll(searchField, categoryCombo, sortCombo, searchBtn);

        statusBarPane = new FlowPane(8, 6);
        statusBarPane.setAlignment(Pos.CENTER_LEFT);
        statusSummaryLabel = new Label(I18n.t("search.status.ready"));
        statusSummaryLabel.getStyleClass().add("subtle-label");
        statusBarPane.getChildren().add(statusSummaryLabel);

        resultsTable = new TableView<>(tableItems);
        resultsTable.getStyleClass().add("dark-table");
        resultsTable.getSelectionModel().setSelectionMode(SelectionMode.SINGLE);
        resultsTable.setPlaceholder(new Label(I18n.t("search.table.empty")));
        resultsTable.setColumnResizePolicy(TableView.CONSTRAINED_RESIZE_POLICY_FLEX_LAST_COLUMN);
        VBox.setVgrow(resultsTable, Priority.ALWAYS);

        TableColumn<TorrentSearchResult, String> titleCol = new TableColumn<>(I18n.t("search.col.title"));
        titleCol.setCellValueFactory(c -> new SimpleStringProperty(c.getValue().getTitle()));
        titleCol.setPrefWidth(390);
        titleCol.setCellFactory(col -> new TableCell<TorrentSearchResult, String>() {
            @Override
            protected void updateItem(String item, boolean empty) {
                super.updateItem(item, empty);
                if (empty || item == null) {
                    setText(null);
                    setTooltip(null);
                } else {
                    setText(item);
                    setTextFill(Theme.TEXT_PRIMARY);
                    setTooltip(new Tooltip(item));
                }
            }
        });

        TableColumn<TorrentSearchResult, String> sizeCol = new TableColumn<>(I18n.t("search.col.size"));
        sizeCol.setCellValueFactory(c -> new SimpleStringProperty(FormatUtils.formatBytes(c.getValue().getSizeBytes())));
        sizeCol.setPrefWidth(88);

        TableColumn<TorrentSearchResult, String> seedCol = new TableColumn<>(I18n.t("search.col.seeders"));
        seedCol.setCellValueFactory(c -> new SimpleStringProperty(String.valueOf(c.getValue().getSeeders())));
        seedCol.setPrefWidth(66);
        seedCol.setCellFactory(col -> new TableCell<TorrentSearchResult, String>() {
            @Override
            protected void updateItem(String item, boolean empty) {
                super.updateItem(item, empty);
                setText(empty ? null : item);
                setTextFill(Theme.PILL_GREEN_FG);
            }
        });

        TableColumn<TorrentSearchResult, String> leechCol = new TableColumn<>(I18n.t("search.col.leechers"));
        leechCol.setCellValueFactory(c -> new SimpleStringProperty(String.valueOf(c.getValue().getLeechers())));
        leechCol.setPrefWidth(66);

        TableColumn<TorrentSearchResult, String> catCol = new TableColumn<>(I18n.t("search.col.category"));
        catCol.setCellValueFactory(c -> new SimpleStringProperty(c.getValue().getCategory()));
        catCol.setPrefWidth(88);

        TableColumn<TorrentSearchResult, String> srcCol = new TableColumn<>(I18n.t("search.col.source"));
        srcCol.setCellValueFactory(c -> new SimpleStringProperty(c.getValue().getSource()));
        srcCol.setPrefWidth(92);
        srcCol.setCellFactory(col -> new TableCell<TorrentSearchResult, String>() {
            @Override
            protected void updateItem(String item, boolean empty) {
                super.updateItem(item, empty);
                setText(empty ? null : item);
                setTextFill(Theme.PILL_VIOLET_FG);
            }
        });

        TableColumn<TorrentSearchResult, String> dateCol = new TableColumn<>(I18n.t("search.col.date"));
        dateCol.setCellValueFactory(c -> new SimpleStringProperty(c.getValue().getPublishedDate()));
        dateCol.setPrefWidth(92);

        resultsTable.getColumns().addAll(titleCol, sizeCol, seedCol, leechCol, catCol, srcCol, dateCol);
        resultsTable.setOnMouseClicked(e -> {
            if (e.getClickCount() == 2 && resultsTable.getSelectionModel().getSelectedItem() != null) {
                downloadSelected();
            }
        });

        HBox footer = new HBox(10);
        footer.setAlignment(Pos.CENTER_LEFT);

        Label hintLabel = new Label(I18n.t("search.hint"));
        hintLabel.getStyleClass().add("subtle-label");
        Region spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);

        Button copyMagnetBtn = Theme.ghostButton(I18n.t("search.btn.copy"));
        copyMagnetBtn.setOnAction(e -> copySelectedMagnet());

        Button parseBtn = Theme.secondaryButton(I18n.t("search.btn.parse"));
        parseBtn.setOnAction(e -> parseSelected());

        Button dlBtn = Theme.primaryButton(I18n.t("search.btn.download"));
        dlBtn.setOnAction(e -> downloadSelected());

        footer.getChildren().addAll(hintLabel, spacer, copyMagnetBtn, parseBtn, dlBtn);

        getChildren().addAll(titleStack, searchCard, statusBarPane, resultsTable, footer);
    }

    private Window ownerWindow() {
        return getScene() != null ? getScene().getWindow() : null;
    }

    private void triggerSearch() {
        final String query = searchField.getText().trim();
        if (query.isEmpty()) {
            Theme.showInfo(ownerWindow(), I18n.t("common.tip"), I18n.t("search.msg.empty_query"));
            return;
        }
        final String category = CATEGORY_VALUES[Math.max(0, categoryCombo.getSelectionModel().getSelectedIndex())];
        final TorrentSearchService.SortOrder sort = SORT_VALUES[Math.max(0, sortCombo.getSelectionModel().getSelectedIndex())];

        searchBtn.setDisable(true);
        searchBtn.setText(I18n.t("search.searching"));
        statusBarPane.getChildren().setAll(statusSummaryLabel);
        statusSummaryLabel.setText(I18n.t("search.status.running", query));

        if (onLog != null) {
            onLog.accept(I18n.t("search.log.start", query));
        }

        Thread t = new Thread(() -> {
            TorrentSearchService service = new TorrentSearchService(config.resolveProxyConfig());
            TorrentSearchService.SearchResponse resp = service.search(query, category, sort, 25);
            Platform.runLater(() -> {
                searchBtn.setDisable(false);
                searchBtn.setText(I18n.t("search.btn"));
                currentResults.clear();
                currentResults.addAll(resp.getResults());
                tableItems.setAll(currentResults);
                renderStatusBadges(resp);
                if (onLog != null) {
                    onLog.accept(I18n.t("search.log.done", query, currentResults.size()));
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
        TorrentSearchService.SortOrder sort = SORT_VALUES[Math.max(0, sortCombo.getSelectionModel().getSelectedIndex())];
        TorrentSearchService.sortResults(currentResults, sort);
        tableItems.setAll(currentResults);
    }

    private void renderStatusBadges(TorrentSearchService.SearchResponse resp) {
        statusBarPane.getChildren().clear();
        statusSummaryLabel.setText(I18n.t("search.status.done", resp.getResults().size()));
        statusBarPane.getChildren().add(statusSummaryLabel);
        for (Map.Entry<String, String> entry : resp.getProviderStatuses().entrySet()) {
            boolean ok = !entry.getValue().startsWith("不可达");
            Theme.PillBadge badge = new Theme.PillBadge(
                    entry.getKey() + ": " + entry.getValue(),
                    ok ? "pill-green" : "pill-amber");
            statusBarPane.getChildren().add(badge);
        }
    }

    private TorrentSearchResult getSelectedResult() {
        TorrentSearchResult r = resultsTable.getSelectionModel().getSelectedItem();
        if (r == null) {
            Theme.showInfo(ownerWindow(), I18n.t("common.tip"), I18n.t("search.msg.select_one"));
            return null;
        }
        return r;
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
            ClipboardContent content = new ClipboardContent();
            content.putString(r.getMagnetUri());
            Clipboard.getSystemClipboard().setContent(content);
            Theme.showInfo(ownerWindow(), I18n.t("search.msg.copied_title"), I18n.t("search.msg.copied_body"));
        } catch (Exception ex) {
            Theme.showError(ownerWindow(), I18n.t("common.error"), I18n.t("search.msg.copy_fail", ex.getMessage()));
        }
    }
}
