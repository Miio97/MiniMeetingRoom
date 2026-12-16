package client.UI.screens;

import client.UI.VietnamTime;
import client.UI.components.Ui;
import client.UI.dialogs.RoomTypePicker;
import common.meeting.ScheduledMeeting;
import common.meeting.RoomType;
import javafx.scene.control.*;
import javafx.scene.layout.*;
import javafx.util.StringConverter;
import java.time.Instant;
import java.util.List;

final class BookingForm extends VBox {
    final Label date = Ui.label("", "section-title");
    final Label status = Ui.label("", "muted");
    final TextField title = new TextField();
    final ComboBox<String> time = new ComboBox<>();
    final ToggleButton protect = new ToggleButton("PIN");
    private final Button save, stop;
    final RoomTypePicker types = new RoomTypePicker(false);
    ScheduledMeeting editing;

    BookingForm(Runnable submit) {
        this(submit, null, null);
    }

    BookingForm(Runnable submit, HBox header, Button close) {
        super(header == null ? 10 : 14);
        getStyleClass().addAll("sheet", "booking");
        title.setPromptText("Tên cuộc họp");
        title.setAccessibleText("Tên cuộc họp");
        title.setMinWidth(0);
        HBox.setHgrow(title, Priority.ALWAYS);
        time.setPromptText("Giờ");
        time.setAccessibleText("Giờ Việt Nam");
        time.setMinWidth(100);
        time.setPrefWidth(106);
        time.setConverter(new StringConverter<>() {
            public String toString(String slot) { return slot == null ? "" : VietnamTime.formatTime(Instant.parse(slot)); }
            public String fromString(String text) { return text; }
        });
        protect.setSelected(true);
        protect.setMinWidth(USE_PREF_SIZE);
        protect.setTooltip(new Tooltip("Máy chủ tự tạo PIN 6 chữ số cho khách"));
        save = Ui.button("Thêm", "primary", submit);
        save.setId("schedule-submit");
        save.setMaxWidth(Double.MAX_VALUE);
        save.disableProperty().bind(javafx.beans.binding.Bindings.createBooleanBinding(
                () -> !valid(title.getText(), time.getValue()),
                title.textProperty(), time.valueProperty()));
        stop = Ui.button("Bỏ sửa", "text-button", this::reset);
        stop.managedProperty().bind(stop.visibleProperty());
        reset();
        var fields = Ui.row(8, title, time, protect);
        if (header == null) {
            getChildren().addAll(Ui.row(4, date, Ui.spacer(), stop), status, fields, types, save);
        } else {
            status.getStyleClass().add("agenda-summary");
            status.setMaxWidth(Double.MAX_VALUE);
            protect.setGraphic(client.UI.components.IconButton.icon("padlock"));
            save.setText("Đặt lịch");
            save.setDefaultButton(true);
            HBox.setHgrow(save, Priority.ALWAYS);
            getChildren().addAll(header, status, fields, types, Ui.row(10, close, save));
        }
    }

    static boolean valid(String title, String time) {
        return !title.isBlank() && title.strip().length() <= 100 && time != null;
    }

    void slots(List<String> values) {
        String previous = time.getValue();
        time.getItems().setAll(values);
        time.setValue(previous != null && values.contains(previous) ? previous : values.isEmpty() ? null : values.getFirst());
    }

    void edit(ScheduledMeeting target) {
        reset();
        editing = target;
        stop.setVisible(true);
        title.setText(target.title());
        types.select(MeetingKind.of(target.roomType()).type());
        protect.setSelected(target.hasPin());
        protect.setDisable(true);
        protect.setText(target.hasPin() ? "Có PIN" : "PIN");
        protect.setTooltip(new Tooltip("Giữ nguyên thiết lập PIN khi sửa"));
        save.setText("Lưu thay đổi");
    }

    void reset() {
        editing = null;
        title.clear();
        protect.setSelected(true);
        protect.setDisable(false);
        protect.setText("PIN");
        protect.setTooltip(new Tooltip("Máy chủ tự tạo PIN 6 chữ số cho khách"));
        stop.setVisible(false);
        types.select(RoomType.MEETING);
        save.setText("Thêm");
    }
}
