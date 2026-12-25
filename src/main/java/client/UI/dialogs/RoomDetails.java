package client.UI.dialogs;

import client.UI.components.Ui;
import javafx.geometry.Side;
import javafx.scene.control.Button;
import javafx.scene.control.ContextMenu;
import javafx.scene.control.CustomMenuItem;
import javafx.scene.control.TextField;
import javafx.scene.input.Clipboard;
import javafx.scene.input.ClipboardContent;
import javafx.scene.layout.*;

public final class RoomDetails extends VBox {
    public RoomDetails(String code, String link) {
        super(8);
        setMinWidth(0);
        getChildren().add(Ui.label("Thông tin phòng", "settings-section-title"));
        addValue("Mã phòng", "code", code);
        addValue("Liên kết mời", "link", link);
    }

    public ContextMenu showBelow(Button anchor) {
        setPrefWidth(330);
        var item = new CustomMenuItem(this, false);
        item.setStyle("-fx-background-color:transparent; -fx-padding:6;");
        var menu = new ContextMenu(item);
        menu.setConsumeAutoHidingEvents(true);
        var bounds = anchor.localToScreen(anchor.getBoundsInLocal());
        menu.show(anchor, Side.BOTTOM, 0, 5);
        menu.setX(Math.max(anchor.getScene().getWindow().getX(), bounds.getMaxX() - menu.getWidth()));
        return menu;
    }

    private void addValue(String title, String key, String value) {
        var field = new TextField(value == null ? "Kiểm tra địa chỉ máy chủ và cổng web" : value);
        field.setId("room-" + key);
        field.setAccessibleText(title);
        field.setEditable(false);
        field.setMinWidth(0);
        HBox.setHgrow(field, Priority.ALWAYS);
        var copy = new Button("Sao chép");
        copy.setId("copy-room-" + key);
        copy.setAccessibleText("Sao chép " + title.toLowerCase(java.util.Locale.ROOT));
        copy.setDisable(value == null);
        copy.setMinWidth(USE_PREF_SIZE);
        copy.getStyleClass().add("secondary");
        var reset = new javafx.animation.PauseTransition(javafx.util.Duration.seconds(2));
        reset.setOnFinished(e -> copy.setText("Sao chép"));
        copy.setOnAction(e -> {
            var data = new ClipboardContent();
            data.putString(value);
            copy.setText(Clipboard.getSystemClipboard().setContent(data) ? "Đã chép" : "Thử lại");
            reset.playFromStart();
        });
        getChildren().addAll(Ui.label(title, "settings-subtitle"), Ui.row(8, field, copy));
    }
}
