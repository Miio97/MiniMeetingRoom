package client.UI.dialogs;

import client.UI.components.ToastLayer;

import client.UI.components.*;
import client.media.*;
import javafx.application.Platform;
import javafx.geometry.*;
import javafx.scene.control.*;
import javafx.scene.image.ImageView;
import javafx.scene.layout.*;
import javafx.stage.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicLong;

/** Metadata-only listing, explicit source selection starts a local preview, confirmation publishes. */
public final class ScreenSourceDialog extends Dialog<ScreenVideoInput.Choice> {
    public ScreenSourceDialog(Window owner, ScreenCallController screen, String self) {
        if (owner != null) initOwner(owner);
        initStyle(StageStyle.TRANSPARENT);
        setTitle("Chia sẻ màn hình"); Ui.style(this);
        var pane = getDialogPane(); pane.getStyleClass().add("share-source-dialog");
        pane.getStylesheets().add(ShareUi.class.getResource("/styles/share.css").toExternalForm());
        pane.setPrefWidth(568);
        var selection = new AtomicLong(); boolean[] disposed = {false};
        var catalog = new ArrayList<ScreenVideoInput.Choice>();
        var title = Ui.label("Chia sẻ màn hình", "share-dialog-title");
        var subtitle = Ui.label("Chọn màn hình hoặc cửa sổ để chia sẻ", "share-muted"); subtitle.setStyle("-fx-font-size: 13px;");
        var close = ShareUi.button("close", "", () -> { setResult(null); close(); }); close.getStyleClass().add("share-icon-only"); close.setAccessibleText("Đóng");
        var header = ShareUi.row(new VBox(4, title, subtitle), Ui.spacer(), close);
        var modes = new ToggleGroup();
        var monitors = ShareUi.toggle("screen", "Toàn màn hình");
        var windows = ShareUi.toggle("window", "Cửa sổ ứng dụng");
        monitors.setId("screen-mode-monitors"); windows.setId("screen-mode-windows");
        monitors.setToggleGroup(modes); windows.setToggleGroup(modes); monitors.setSelected(true);
        monitors.setMaxWidth(Double.MAX_VALUE); windows.setMaxWidth(Double.MAX_VALUE);
        HBox.setHgrow(monitors, Priority.ALWAYS); HBox.setHgrow(windows, Priority.ALWAYS);
        var tabs = new HBox(4, monitors, windows); tabs.getStyleClass().add("share-source-tabs");
        var choices = new ComboBox<ScreenVideoInput.Choice>(); choices.setId("screen-source-choice");
        choices.setMaxWidth(Double.MAX_VALUE); choices.setPromptText("Chọn nguồn chia sẻ…");
        choices.setConverter(new javafx.util.StringConverter<>() {
            public String toString(ScreenVideoInput.Choice source) { return source == null ? "" : (source.window() ? "Cửa sổ: " : "Màn hình: ") + source.title(); }
            public ScreenVideoInput.Choice fromString(String value) { return null; }
        });
        var preview = new ImageView(); preview.setPreserveRatio(true); preview.setFitWidth(496); preview.setFitHeight(196);
        preview.imageProperty().bind(screen.frames(self).imageProperty());
        var previewTag = Ui.label("Xem trước cục bộ", "share-preview-tag");
        var previewFooter = Ui.label("Chưa phát vào cuộc họp", "share-muted");
        var placeholder = Ui.label("Chọn một nguồn để xem trước", "share-muted");
        placeholder.visibleProperty().bind(preview.imageProperty().isNull());
        var previewBox = new StackPane(preview, placeholder, previewTag, previewFooter);
        previewBox.getStyleClass().add("share-preview"); previewBox.setMinHeight(230); previewBox.setPrefHeight(230); previewBox.setMaxHeight(230);
        StackPane.setAlignment(previewTag, Pos.TOP_LEFT); StackPane.setAlignment(previewFooter, Pos.BOTTOM_CENTER);
        var error = Ui.label("", "error-text"); error.visibleProperty().bind(error.textProperty().isNotEmpty()); error.managedProperty().bind(error.visibleProperty());
        var share = new ButtonType("Chia sẻ", ButtonBar.ButtonData.OK_DONE);
        pane.getButtonTypes().addAll(ButtonType.CANCEL, share);
        ((Button) pane.lookupButton(ButtonType.CANCEL)).setText("Hủy");
        var start = (Button) pane.lookupButton(share); start.setId("screen-source-confirm"); start.setDisable(true);
        if (pane.lookup(".button-bar") instanceof ButtonBar buttons) buttons.setButtonOrder(ButtonBar.BUTTON_ORDER_NONE);
        var audio = new CheckBox("Chia sẻ âm thanh máy tính"); audio.setId("screen-system-audio");
        audio.setSelected(screen.systemAudioEnabledProperty().get()); audio.setDisable(!screen.systemAudioSupported());
        javafx.beans.value.ChangeListener<Boolean> audioListener = (o, a, b) -> audio.setSelected(b);
        screen.systemAudioEnabledProperty().addListener(audioListener);
        audio.setOnAction(e -> screen.setSystemAudioEnabled(audio.isSelected()).whenComplete((r, failure) -> Platform.runLater(() -> {
            if (!disposed[0] && failure != null) ToastLayer.on(pane).error("Không bật được âm thanh của nguồn đã chọn. Hãy thử lại.");
        })));
        var body = new VBox(16, header, new VBox(8, tabs, choices), previewBox, audio, error);
        pane.setContent(body);

        Runnable filter = () -> {
            var previous = choices.getValue();
            choices.getItems().setAll(catalog.stream().filter(s -> s.window() == windows.isSelected()).toList());
            if (previous != null && choices.getItems().contains(previous)) choices.setValue(previous);
            else { choices.getSelectionModel().clearSelection(); choices.setValue(null); }
            if (choices.getItems().isEmpty()) error.setText(windows.isSelected() ? "Không có cửa sổ ứng dụng để chia sẻ." : "Không tìm thấy màn hình.");
            else error.setText("");
        };
        monitors.setOnAction(e -> { monitors.setSelected(true); filter.run(); });
        windows.setOnAction(e -> { windows.setSelected(true); filter.run(); });
        choices.valueProperty().addListener((o, before, after) -> {
            long epoch = selection.incrementAndGet(); start.setDisable(true); error.setText("");
            if (after == null) { screen.endPreview(); previewTag.setText("Xem trước cục bộ"); return; }
            previewTag.setText("Xem trước cục bộ · " + after.title()); previewTag.setMaxWidth(430);
            audio.setText(after.window() ? "Chia sẻ âm thanh ứng dụng này" : "Chia sẻ âm thanh máy tính");
            screen.preview(after).whenComplete((r, failure) -> Platform.runLater(() -> {
                if (disposed[0] || selection.get() != epoch) return;
                if (failure != null) ToastLayer.on(pane).error(CameraErrors.screenMessage(failure)); else start.setDisable(false);
            }));
        });
        screen.choices().whenComplete((sources, failure) -> Platform.runLater(() -> {
            if (disposed[0]) return;
            if (failure != null) ToastLayer.on(pane).error(CameraErrors.screenMessage(failure));
            else { catalog.addAll(sources); filter.run(); }
        }));
        setResultConverter(button -> button == share ? choices.getValue() : null);
        setOnShown(e -> {
            var window = pane.getScene().getWindow();
            if (window instanceof Stage stage) { stage.setAlwaysOnTop(true); ShareUi.draggable(header, stage); }
            pane.getScene().setFill(javafx.scene.paint.Color.TRANSPARENT);
        });
        setOnHidden(e -> {
            disposed[0] = true; selection.incrementAndGet();
            screen.systemAudioEnabledProperty().removeListener(audioListener);
            preview.imageProperty().unbind(); preview.setImage(null);
            if (getResult() == null) { screen.setSystemAudioEnabled(false); screen.endPreview(); }
        });
    }
}
