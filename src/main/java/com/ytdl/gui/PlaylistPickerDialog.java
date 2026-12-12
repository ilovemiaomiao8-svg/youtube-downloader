package com.ytdl.gui;

import com.ytdl.media.PlaylistInfo;
import com.ytdl.util.FormatUtils;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.CheckBox;
import javafx.scene.control.Label;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.TextField;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import javafx.stage.Modality;
import javafx.stage.Stage;
import javafx.stage.Window;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * Bilingual modal playlist / multi-part video selector for Bilibili multi-P,
 * Bilibili bangumi seasons, and YouTube playlists.
 */
public final class PlaylistPickerDialog {

    private final Stage stage;
    private final List<CheckBox> checkBoxes = new ArrayList<>();
    private final List<PlaylistInfo.Entry> allEntries;
    private final List<HBox> rowNodes = new ArrayList<>();
    private final Button confirmBtn;
    private List<PlaylistInfo.Entry> selectedResult = Collections.emptyList();

    private PlaylistPickerDialog(Window owner, PlaylistInfo playlist) {
        this.allEntries = playlist.getEntries();
        this.stage = new Stage();
        stage.setTitle(I18n.t("playlist.dialog.title", playlist.getPlatform()));
        stage.initModality(Modality.APPLICATION_MODAL);
        if (owner != null) {
            stage.initOwner(owner);
        }
        stage.setMinWidth(580);
        stage.setMinHeight(460);
        Theme.applyStageIcon(stage);

        VBox root = new VBox(12);
        root.setPadding(new Insets(18, 20, 18, 20));
        root.getStyleClass().add("app-canvas");

        Label title = new Label(playlist.getTitle());
        title.getStyleClass().add("section-heading");
        title.setWrapText(true);

        Label subtitle = new Label(I18n.t("playlist.dialog.subtitle", playlist.getPlatform(), allEntries.size()));
        subtitle.getStyleClass().add("muted-label");

        HBox toolbar = new HBox(8);
        toolbar.setAlignment(Pos.CENTER_LEFT);

        TextField filterField = Theme.createDarkTextField(I18n.t("playlist.dialog.filter"));
        HBox.setHgrow(filterField, Priority.ALWAYS);

        Button selectAllBtn = Theme.secondaryButton(I18n.t("playlist.dialog.select_all"));
        selectAllBtn.getStyleClass().add("btn-sm");
        Button clearAllBtn = Theme.ghostButton(I18n.t("playlist.dialog.select_none"));
        clearAllBtn.getStyleClass().add("btn-sm");

        toolbar.getChildren().addAll(filterField, selectAllBtn, clearAllBtn);

        VBox listBox = new VBox(6);
        listBox.setPadding(new Insets(8));

        confirmBtn = Theme.primaryButton("");

        for (PlaylistInfo.Entry entry : allEntries) {
            HBox row = new HBox(10);
            row.setAlignment(Pos.CENTER_LEFT);
            row.setPadding(new Insets(6, 10, 6, 10));
            row.getStyleClass().add("surface-card");

            CheckBox cb = new CheckBox(String.format("%02d. %s", entry.getIndex(), entry.getTitle()));
            cb.setSelected(true);
            cb.setWrapText(true);
            cb.setMaxWidth(Double.MAX_VALUE);
            HBox.setHgrow(cb, Priority.ALWAYS);
            cb.selectedProperty().addListener((obs, o, n) -> refreshConfirmCount());

            String durText = entry.getDurationSeconds() > 0
                    ? FormatUtils.formatDuration(entry.getDurationSeconds())
                    : "";
            Label durLbl = new Label(durText);
            durLbl.getStyleClass().add("muted-label");
            durLbl.setMinWidth(48);
            durLbl.setAlignment(Pos.CENTER_RIGHT);

            row.getChildren().addAll(cb, durLbl);
            checkBoxes.add(cb);
            rowNodes.add(row);
            listBox.getChildren().add(row);
        }

        filterField.textProperty().addListener((obs, o, q) -> {
            String kw = q != null ? q.trim().toLowerCase(Locale.ROOT) : "";
            for (int i = 0; i < allEntries.size(); i++) {
                boolean match = kw.isEmpty()
                        || allEntries.get(i).getTitle().toLowerCase(Locale.ROOT).contains(kw);
                rowNodes.get(i).setVisible(match);
                rowNodes.get(i).setManaged(match);
            }
        });

        selectAllBtn.setOnAction(e -> {
            for (int i = 0; i < checkBoxes.size(); i++) {
                if (rowNodes.get(i).isVisible()) {
                    checkBoxes.get(i).setSelected(true);
                }
            }
            refreshConfirmCount();
        });
        clearAllBtn.setOnAction(e -> {
            for (int i = 0; i < checkBoxes.size(); i++) {
                if (rowNodes.get(i).isVisible()) {
                    checkBoxes.get(i).setSelected(false);
                }
            }
            refreshConfirmCount();
        });

        ScrollPane scroll = new ScrollPane(listBox);
        scroll.getStyleClass().add("clean-scroll");
        scroll.setFitToWidth(true);
        VBox.setVgrow(scroll, Priority.ALWAYS);

        HBox footer = new HBox(10);
        footer.setAlignment(Pos.CENTER_RIGHT);
        Region spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);

        Button cancelBtn = Theme.secondaryButton(I18n.t("common.cancel"));
        cancelBtn.setOnAction(e -> {
            selectedResult = Collections.emptyList();
            stage.close();
        });

        confirmBtn.setOnAction(e -> {
            List<PlaylistInfo.Entry> picked = new ArrayList<>();
            for (int i = 0; i < allEntries.size(); i++) {
                if (checkBoxes.get(i).isSelected()) {
                    picked.add(allEntries.get(i));
                }
            }
            selectedResult = picked;
            stage.close();
        });

        refreshConfirmCount();
        footer.getChildren().addAll(spacer, cancelBtn, confirmBtn);
        root.getChildren().addAll(title, subtitle, toolbar, scroll, footer);

        Scene scene = new Scene(root, 640, 520);
        Theme.applyStylesheet(scene);
        stage.setScene(scene);
    }

    private void refreshConfirmCount() {
        int count = 0;
        for (CheckBox cb : checkBoxes) {
            if (cb.isSelected()) {
                count++;
            }
        }
        confirmBtn.setText(I18n.t("playlist.dialog.confirm", count));
        confirmBtn.setDisable(count == 0);
    }

    public static List<PlaylistInfo.Entry> chooseEntries(Window owner, PlaylistInfo playlist) {
        if (playlist == null || playlist.getEntries().isEmpty()) {
            return Collections.emptyList();
        }
        PlaylistPickerDialog dlg = new PlaylistPickerDialog(owner, playlist);
        dlg.stage.showAndWait();
        return dlg.selectedResult;
    }
}
