package client.UI.dialogs;

import client.UI.components.Ui;
import common.meeting.RoomType;
import javafx.scene.control.ComboBox;
import javafx.scene.layout.VBox;

final class RoomTypePicker extends VBox {
    final ComboBox<RoomType> choice = new ComboBox<>();

    RoomTypePicker() {
        super(5);
        choice.getItems().addAll(RoomType.values());
        choice.setMaxWidth(Double.MAX_VALUE);
        choice.setId("room-type");
        var hint = Ui.label("", "caption");
        hint.setWrapText(true);
        choice.valueProperty().addListener((obs, old, type) ->
                hint.setText(type.description + " " + type.note));
        choice.setValue(RoomType.MEETING);
        getChildren().addAll(Ui.field("Loại phòng", choice), hint);
    }

    String code() { return choice.getValue().name(); }
}
