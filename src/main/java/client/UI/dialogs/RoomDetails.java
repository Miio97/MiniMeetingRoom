package client.UI.dialogs;

import client.UI.components.Ui;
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

    private void addValue(String title, String key, String value) {
        var field = new TextField(value == null ? "Kiểm tra địa chỉ máy chủ và cổng web" : value);
        field.setId("room-" + key);
        field.setAccessibleText(title);
        field.setEditable(false);
        field.setMinWidth(0);
        HBox.setHgrow(field, Priority.ALWAYS);
        var copy = new javafx.scene.control.Button("Sao chép");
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
