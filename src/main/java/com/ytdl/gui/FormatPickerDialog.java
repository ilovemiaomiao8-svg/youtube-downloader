package com.ytdl.gui;

import com.ytdl.util.FormatUtils;
import com.ytdl.youtube.StreamFormat;
import com.ytdl.youtube.VideoInfo;
import javafx.beans.property.SimpleStringProperty;
import javafx.collections.FXCollections;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.SelectionMode;
import javafx.scene.control.TableCell;
import javafx.scene.control.TableColumn;
import javafx.scene.control.TableView;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;
import javafx.stage.Modality;
import javafx.stage.Stage;
import javafx.stage.Window;

import java.util.List;

/**
 * Bilingual dark-themed JavaFX format picker dialog.
 */
public final class FormatPickerDialog {

    private final Stage stage;
    private final TableView<StreamFormat> table;
    private String selectedFormatSpec;

    public FormatPickerDialog(Window owner, VideoInfo info, boolean ffmpegAvailable) {
        this.stage = new Stage();
        stage.setTitle(I18n.t("fmt_picker.title", info.getTitle()));
        stage.initModality(Modality.APPLICATION_MODAL);
        if (owner != null) {
            stage.initOwner(owner);
        }
        Theme.applyStageIcon(stage);

        VBox root = new VBox(14);
        root.setPadding(new Insets(18, 20, 18, 20));
        root.getStyleClass().add("app-canvas");

        HBox tipRow = new HBox(8);
        tipRow.setAlignment(Pos.CENTER_LEFT);
        Label tip = new Label(I18n.t("fmt_picker.tip"));
        tip.getStyleClass().add("muted-label");
        Theme.PillBadge enginePill = new Theme.PillBadge(
                ffmpegAvailable ? I18n.t("fmt_picker.engine_ffmpeg") : I18n.t("fmt_picker.engine_pure"),
                ffmpegAvailable ? "pill-green" : "pill-blue");
        tipRow.getChildren().addAll(tip, enginePill);

        table = new TableView<>(FXCollections.observableArrayList(info.getFormats()));
        table.getStyleClass().add("dark-table");
        table.getSelectionModel().setSelectionMode(SelectionMode.MULTIPLE);
        table.setColumnResizePolicy(TableView.CONSTRAINED_RESIZE_POLICY_FLEX_LAST_COLUMN);
        VBox.setVgrow(table, Priority.ALWAYS);

        TableColumn<StreamFormat, String> itagCol = new TableColumn<>(I18n.t("fmt_picker.col.itag"));
        itagCol.setCellValueFactory(c -> new SimpleStringProperty(String.valueOf(c.getValue().getItag())));
        itagCol.setPrefWidth(72);
        itagCol.setCellFactory(col -> new TableCell<StreamFormat, String>() {
            @Override
            protected void updateItem(String item, boolean empty) {
                super.updateItem(item, empty);
                setText(empty ? null : item);
                setTextFill(Theme.ACCENT_CYAN);
            }
        });

        TableColumn<StreamFormat, String> typeCol = new TableColumn<>(I18n.t("fmt_picker.col.type"));
        typeCol.setCellValueFactory(c -> new SimpleStringProperty(c.getValue().getTypeLabel()));
        typeCol.setPrefWidth(110);

        TableColumn<StreamFormat, String> resCol = new TableColumn<>(I18n.t("fmt_picker.col.res"));
        resCol.setCellValueFactory(c -> new SimpleStringProperty(c.getValue().getResolutionLabel()));
        resCol.setPrefWidth(130);

        TableColumn<StreamFormat, String> fpsCol = new TableColumn<>(I18n.t("fmt_picker.col.fps"));
        fpsCol.setCellValueFactory(c -> new SimpleStringProperty(
                c.getValue().getFps() > 0 ? String.valueOf(c.getValue().getFps()) : "-"));
        fpsCol.setPrefWidth(60);

        TableColumn<StreamFormat, String> codecCol = new TableColumn<>(I18n.t("fmt_picker.col.codec"));
        codecCol.setCellValueFactory(c -> new SimpleStringProperty(c.getValue().getShortCodecLabel()));
        codecCol.setPrefWidth(120);

        TableColumn<StreamFormat, String> containerCol = new TableColumn<>(I18n.t("fmt_picker.col.container"));
        containerCol.setCellValueFactory(c -> new SimpleStringProperty(c.getValue().getContainer().toUpperCase()));
        containerCol.setPrefWidth(76);

        TableColumn<StreamFormat, String> sizeCol = new TableColumn<>(I18n.t("fmt_picker.col.size"));
        sizeCol.setCellValueFactory(c -> new SimpleStringProperty(FormatUtils.formatBytes(c.getValue().getContentLength())));
        sizeCol.setPrefWidth(100);

        TableColumn<StreamFormat, String> pureCol = new TableColumn<>(I18n.t("fmt_picker.col.pure"));
        pureCol.setCellValueFactory(c -> {
            StreamFormat f = c.getValue();
            String label = f.isProgressive()
                    ? I18n.t("fmt_picker.pure.direct")
                    : ((f.isPureJavaMuxVideo() || f.isPureJavaMuxAudio())
                    ? I18n.t("fmt_picker.pure.yes") : I18n.t("fmt_picker.pure.ffmpeg"));
            return new SimpleStringProperty(label);
        });
        pureCol.setPrefWidth(100);

        table.getColumns().addAll(itagCol, typeCol, resCol, fpsCol, codecCol, containerCol, sizeCol, pureCol);

        HBox footer = new HBox(10);
        footer.setAlignment(Pos.CENTER_RIGHT);

        Button cancelBtn = Theme.ghostButton(I18n.t("common.cancel"));
        cancelBtn.setOnAction(e -> stage.close());

        Button confirmBtn = Theme.primaryButton(I18n.t("fmt_picker.confirm"));
        confirmBtn.setOnAction(e -> onConfirm(ffmpegAvailable));

        footer.getChildren().addAll(cancelBtn, confirmBtn);
        root.getChildren().addAll(tipRow, table, footer);

        Scene scene = new Scene(root, 860, 480);
        Theme.applyStylesheet(scene);
        stage.setScene(scene);
        stage.setMinWidth(700);
        stage.setMinHeight(380);
    }

    public void showAndWait() {
        stage.showAndWait();
    }

    private void onConfirm(boolean ffmpegAvailable) {
        List<StreamFormat> chosen = table.getSelectionModel().getSelectedItems();
        if (chosen == null || chosen.isEmpty()) {
            Theme.showInfo(stage, I18n.t("common.tip"), I18n.t("fmt_picker.err.none"));
            return;
        }
        if (chosen.size() == 1) {
            selectedFormatSpec = String.valueOf(chosen.get(0).getItag());
            stage.close();
            return;
        }
        if (chosen.size() == 2) {
            StreamFormat a = chosen.get(0);
            StreamFormat b = chosen.get(1);
            StreamFormat video = a.isVideoOnly() ? a : (b.isVideoOnly() ? b : null);
            StreamFormat audio = a.isAudioOnly() ? a : (b.isAudioOnly() ? b : null);
            if (video == null || audio == null) {
                Theme.showWarning(stage, I18n.t("fmt_picker.err.invalid_title"), I18n.t("fmt_picker.err.pair"));
                return;
            }
            if (!(video.isPureJavaMuxVideo() && audio.isPureJavaMuxAudio()) && !ffmpegAvailable) {
                Theme.showWarning(stage, I18n.t("fmt_picker.err.ffmpeg_title"),
                        I18n.t("fmt_picker.err.ffmpeg_msg", video.getShortCodecLabel(), audio.getShortCodecLabel()));
                return;
            }
            selectedFormatSpec = video.getItag() + "+" + audio.getItag();
            stage.close();
            return;
        }
        Theme.showWarning(stage, I18n.t("common.tip"), I18n.t("fmt_picker.err.too_many"));
    }

    public String getSelectedFormatSpec() {
        return selectedFormatSpec;
    }
}
