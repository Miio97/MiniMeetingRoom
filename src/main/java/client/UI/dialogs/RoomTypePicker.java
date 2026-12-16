package client.UI.dialogs;

import client.UI.components.Ui;
import client.UI.screens.MeetingKind;
import common.meeting.RoomType;
import javafx.beans.property.ReadOnlyObjectProperty;
import javafx.beans.property.ReadOnlyObjectWrapper;
import javafx.scene.control.*;
import javafx.scene.layout.*;

import java.util.EnumMap;

/** One selection for instant rooms and scheduled meetings. */
public final class RoomTypePicker extends VBox {
    private final ReadOnlyObjectWrapper<RoomType> selected = new ReadOnlyObjectWrapper<>();
    private final EnumMap<RoomType, ToggleButton> buttons = new EnumMap<>(RoomType.class);

    public RoomTypePicker(boolean showHint) {
        super(8);
        setId("room-type");
        getStylesheets().add(getClass().getResource("/styles/room-types.css").toExternalForm());
        var heading = Ui.label("", "strong");
        heading.setGraphicTextGap(9);
        var row = new HBox(6);
        var group = new ToggleGroup();
        var hint = Ui.label("", "caption");
        for (var type : RoomType.values()) {
            var button = new ToggleButton("", new MeetingKind(type).icon(23));
            button.setId("room-type-" + type.name());
            button.getStyleClass().add("swatch");
            button.setAccessibleText(type.label);
            button.setTooltip(new Tooltip(type.label));
            button.setToggleGroup(group);
            button.setOnAction(event -> select(type));
            button.setMaxWidth(Double.MAX_VALUE);
            HBox.setHgrow(button, Priority.ALWAYS);
            buttons.put(type, button);
            row.getChildren().add(button);
        }
        selected.addListener((obs, old, type) -> {
            heading.setText(type.label);
            heading.setGraphic(new MeetingKind(type).icon(22));
            hint.setText(type.description + " " + type.note);
        });
        getChildren().addAll(heading, row);
        if (showHint) getChildren().add(hint);
        select(RoomType.MEETING);
    }

    public void select(RoomType type) {
        buttons.get(type).setSelected(true);
        selected.set(type);
    }

    public ReadOnlyObjectProperty<RoomType> valueProperty() { return selected.getReadOnlyProperty(); }
    public String code() { return selected.get().name(); }
}
