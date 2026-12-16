package client.UI.dialogs;

import client.UI.components.ToastLayer;

import client.UI.SceneManager;
import client.UI.VietnamTime;
import client.UI.components.Ui;
import common.meeting.ScheduledMeeting;
import common.room.RoomInfo;
import javafx.application.Platform;
import javafx.geometry.Rectangle2D;
import javafx.scene.Node;
import javafx.scene.control.*;
import javafx.scene.layout.*;
import javafx.stage.Screen;
import javafx.stage.Stage;
import javafx.util.StringConverter;
import javafx.util.converter.LocalDateStringConverter;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.time.format.ResolverStyle;
import java.time.temporal.ChronoUnit;
import java.util.Objects;

public final class ScheduleDialog extends Dialog<RoomInfo> {
    private static final double DIALOG_WIDTH = 980;
    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("dd/MM/uuuu");
    private static final DateTimeFormatter TIME =
            DateTimeFormatter.ofPattern("HH:mm").withResolverStyle(ResolverStyle.STRICT);
    private final SceneManager manager;
    private final String ownerToken;
    private final RoomTypePicker types = new RoomTypePicker();
    private final TextField title = new TextField();
    private final DatePicker startDate = new DatePicker();
    private final ComboBox<String> slots = new ComboBox<>();
    private final ComboBox<String> endTime = new ComboBox<>();
    private final ListView<ScheduledMeeting> meetings = new ListView<>();
    private final PasswordField pin = new PasswordField(), bookingPin = new PasswordField();
    private final javafx.scene.control.CheckBox protect = new javafx.scene.control.CheckBox("Yêu cầu PIN");
    private final Label status = Ui.label("", "muted");
    private final GridPane content;
    private LocalDate earliestDate;
    private String suggestedEnd;
    private boolean pending;

    public ScheduleDialog(SceneManager manager) {
        this.manager = manager;
        ownerToken = manager.sessionToken();
        initOwner(manager.stage());
        setTitle("Lịch hẹn");
        Ui.style(this);
        getDialogPane().getStyleClass().add("schedule-dialog");
        getDialogPane().getStylesheets().add(
                getClass().getResource("/styles/schedule.css").toExternalForm());
        getDialogPane().getButtonTypes().add(ButtonType.CLOSE);
        ((Button) getDialogPane().lookupButton(ButtonType.CLOSE)).setText("Đóng");
        setResultConverter(button -> null);

        startDate.setConverter(new LocalDateStringConverter(DATE, DATE));
        startDate.setPromptText("dd/mm/yyyy");
        startDate.setEditable(false);
        startDate.setMaxWidth(Double.MAX_VALUE);
        startDate.setDayCellFactory(picker -> new DateCell() {
            @Override
            public void updateItem(LocalDate day, boolean empty) {
                super.updateItem(day, empty);
                setDisable(empty || day == null || earliestDate != null && day.isBefore(earliestDate));
            }
        });
        startDate.valueProperty().addListener((observable, before, after) -> {
            if (pending) return;
            slots.setValue(null);
            slots.getItems().clear();
            load(null, false);
        });
        slots.setPromptText("HH:mm");
        slots.setMaxWidth(Double.MAX_VALUE);
        slots.setVisibleRowCount(8);
        slots.setConverter(new StringConverter<>() {
            @Override
            public String toString(String value) {
                return value == null ? "" : VietnamTime.formatTime(Instant.parse(value));
            }

            @Override
            public String fromString(String value) {
                return value;
            }
        });
        slots.valueProperty().addListener((observable, before, after) -> suggestEnd(after));
        endTime.setEditable(true);
        endTime.getEditor().setPromptText("HH:mm");
        endTime.setMaxWidth(Double.MAX_VALUE);
        endTime.setVisibleRowCount(8);
        for (int minute = 0; minute < 24 * 60; minute += 15) {
            endTime.getItems().add(LocalTime.of(minute / 60, minute % 60).format(TIME));
        }
        title.setPromptText("Ví dụ: Họp nhóm dự án");
        var empty = Ui.column(4, Ui.label("Chưa có lịch hẹn", "strong"),
                Ui.label("Lịch bạn đặt sẽ xuất hiện tại đây.", "caption"));
        empty.setAlignment(javafx.geometry.Pos.CENTER);
        meetings.setPlaceholder(empty);
        meetings.setId("schedule-meetings");
        meetings.setMinHeight(110);
        meetings.setPrefHeight(180);
        VBox.setVgrow(meetings, Priority.ALWAYS);
        meetings.setCellFactory(view -> new ListCell<>() {
            {
                setWrapText(true);
                prefWidthProperty().bind(view.widthProperty().subtract(22));
            }

            @Override
            protected void updateItem(ScheduledMeeting meeting, boolean empty) {
                super.updateItem(meeting, empty);
                setText(empty || meeting == null ? null
                        : meeting.roomType().label + " · " + meeting.title() + " · " + meeting.joinCode()
                                + "\n" + VietnamTime.formatDateTime(meeting.startsAt())
                                + " – " + VietnamTime.formatDateTime(meeting.endsAt())
                                + (meeting.reserved() ? "" : " · Đã mở"));
            }
        });

        pin.setPromptText("PIN đã đặt");
        bookingPin.setPromptText("PIN 4–6 chữ số");
        bookingPin.setTextFormatter(new TextFormatter<String>(change ->
                change.getControlNewText().matches("[0-9]{0,6}") ? change : null));
        bookingPin.visibleProperty().bind(protect.selectedProperty());
        bookingPin.managedProperty().bind(bookingPin.visibleProperty());
        pin.setTextFormatter(new TextFormatter<String>(change ->
                change.getControlNewText().matches("[0-9]{0,6}") ? change : null));
        status.setWrapText(true);
        status.getStyleClass().add("schedule-status");
        status.setMinHeight(Region.USE_PREF_SIZE);
        status.visibleProperty().bind(status.textProperty().isNotEmpty());
        status.managedProperty().bind(status.visibleProperty());
        var timeFields = new GridPane();
        timeFields.setHgap(12);
        for (double width : new double[] {44, 28, 28}) {
            var column = new ColumnConstraints();
            column.setPercentWidth(width);
            column.setMinWidth(0);
            timeFields.getColumnConstraints().add(column);
        }
        timeFields.add(field("Ngày bắt đầu", startDate), 0, 0);
        timeFields.add(field("Giờ bắt đầu", slots), 1, 0);
        timeFields.add(field("Giờ kết thúc", endTime), 2, 0);
        var note = Ui.label("Giờ Việt Nam (UTC+7). Kết thúc sớm hơn giờ bắt đầu sẽ tính sang ngày hôm sau.", "caption");
        note.setMinHeight(Region.USE_PREF_SIZE);
        var booking = Ui.column(12,
                Ui.label("Đặt lịch mới", "strong"),
                Ui.field("Tên cuộc họp", title),
                types, timeFields, note, Ui.row(10, protect, bookingPin), Ui.spacer(),
                Ui.row(12, Ui.button("Đặt lịch hẹn", "primary", this::book)));
        booking.getStyleClass().add("schedule-section");
        var open = Ui.button("Mở phòng", "primary", this::open);
        open.disableProperty().bind(meetings.getSelectionModel().selectedItemProperty().isNull());
        var pinField = field("PIN mở phòng", pin);
        pinField.setVisible(false);
        pinField.managedProperty().bind(pinField.visibleProperty());
        meetings.getSelectionModel().selectedItemProperty().addListener((o, old, selected) -> {
            pin.clear();
            pinField.setVisible(selected != null && selected.hasPin());
        });
        HBox.setHgrow(pinField, Priority.ALWAYS);
        var openRow = Ui.row(12, pinField, open);
        openRow.setAlignment(javafx.geometry.Pos.BOTTOM_LEFT);
        var refresh = Ui.button("Làm mới", "secondary", () -> load(null, true));
        refresh.getStyleClass().add("small-button");
        var upcoming = Ui.column(12,
                Ui.row(12, Ui.label("Lịch đã đặt", "strong"), Ui.spacer(), refresh),
                meetings, openRow);
        upcoming.getStyleClass().add("schedule-section");
        content = new GridPane();
        content.setHgap(20);
        for (double width : new double[] {48, 52}) {
            var column = new ColumnConstraints();
            column.setPercentWidth(width);
            column.setMinWidth(0);
            content.getColumnConstraints().add(column);
        }
        booking.setMinWidth(0);
        upcoming.setMinWidth(0);
        content.add(booking, 0, 0);
        content.add(upcoming, 1, 0);
        GridPane.setVgrow(booking, Priority.ALWAYS);
        GridPane.setVgrow(upcoming, Priority.ALWAYS);
        content.setMinWidth(0);
        var scroll = Ui.scroll(content);
        scroll.setFitToHeight(true);
        scroll.getStyleClass().add("schedule-scroll");
        scroll.setMinHeight(100);
        scroll.setMinWidth(0);
        scroll.setPrefViewportHeight(340);
        var header = Ui.column(4, Ui.label("Lịch hẹn", "subtitle"),
                Ui.label("Đặt lịch và mở phòng họp của bạn.", "caption"));
        header.getStyleClass().add("schedule-header");
        var layout = new BorderPane(scroll);
        layout.setTop(header);
        layout.setBottom(status);
        getDialogPane().setContent(layout);
        getDialogPane().setPrefWidth(DIALOG_WIDTH);
        setResizable(true);
        setOnShown(event -> {
            fitWindow();
            load(null, false);
        });
        setOnCloseRequest(event -> {
            if (pending) event.consume();
        });
        setOnHidden(event -> pin.clear());
    }

    private static VBox field(String label, Node control) {
        var field = Ui.field(label, control);
        field.setMinWidth(0);
        field.setMaxWidth(Double.MAX_VALUE);
        return field;
    }

    private void fitWindow() {
        var owner = manager.stage();
        Rectangle2D screen = Screen.getScreensForRectangle(owner.getX(), owner.getY(),
                Math.max(1, owner.getWidth()), Math.max(1, owner.getHeight()))
                .stream().findFirst().orElse(Screen.getPrimary()).getVisualBounds();
        var window = (Stage) getDialogPane().getScene().getWindow();
        double width = Math.min(DIALOG_WIDTH, screen.getWidth() - 32);
        double height = Math.min(520, screen.getHeight() - 48);
        window.setWidth(width);
        window.setHeight(height);
        window.setMinWidth(Math.min(880, width));
        window.setMinHeight(Math.min(380, height));
        window.setX(Math.max(screen.getMinX() + 16, Math.min(
                owner.getX() + (owner.getWidth() - width) / 2, screen.getMaxX() - width - 16)));
        window.setY(Math.max(screen.getMinY() + 16, Math.min(
                owner.getY() + (owner.getHeight() - height) / 2, screen.getMaxY() - height - 16)));
    }

    private void load(String confirmation, boolean refresh) {
        busy(true);
        status.setText("Đang tải lịch hẹn…");
        LocalDate requestedDate = startDate.getValue();
        manager.scheduleView(requestedDate, refresh).whenComplete((board, failure) -> Platform.runLater(() -> {
            if (!Objects.equals(ownerToken, manager.sessionToken())) return;
            if (failure != null) {
                busy(false);
                status.setText("");
                if (confirmation != null) ToastLayer.on(getDialogPane()).success("Thành công", confirmation);
                ToastLayer.on(getDialogPane()).error(SceneManager.connectionError(failure));
                return;
            }
            ScheduledMeeting selected = meetings.getSelectionModel().getSelectedItem();
            earliestDate = board.earliestDate() != null
                    ? LocalDate.parse(board.earliestDate())
                    : board.slots().stream().findFirst()
                            .map(slot -> localDate(Instant.parse(slot))).orElseGet(VietnamTime::today);
            LocalDate visibleDate = board.date() != null
                    ? LocalDate.parse(board.date())
                    : Objects.requireNonNullElse(requestedDate, earliestDate);
            startDate.setValue(visibleDate);
            String selectedSlot = slots.getValue();
            slots.getItems().setAll(board.slots().stream()
                    .filter(slot -> localDate(Instant.parse(slot)).equals(visibleDate))
                    .toList());
            if (slots.getItems().contains(selectedSlot)) slots.setValue(selectedSlot);
            else slots.setValue(slots.getItems().isEmpty() ? null : slots.getItems().getFirst());
            suggestEnd(slots.getValue());
            meetings.getItems().setAll(board.meetings());
            if (selected != null) {
                board.meetings().stream().filter(m -> Objects.equals(m.joinCode(), selected.joinCode()))
                        .findFirst().ifPresent(meetings.getSelectionModel()::select);
            }
            busy(false);
            if (confirmation != null) ToastLayer.on(getDialogPane()).success("Thành công", confirmation);
            status.setText(slots.getItems().isEmpty() ? "Ngày này không còn khung giờ bắt đầu." : "");
        }));
    }

    private void suggestEnd(String slot) {
        if (slot == null) return;
        if (suggestedEnd != null && !suggestedEnd.equals(endTime.getEditor().getText())) return;
        suggestedEnd = VietnamTime.formatTime(Instant.parse(slot).plus(1, ChronoUnit.HOURS));
        endTime.setValue(suggestedEnd);
    }

    private static LocalDate localDate(Instant time) {
        return time.atZone(VietnamTime.ZONE).toLocalDate();
    }

    private void book() {
        String name = title.getText().strip();
        String slot = slots.getValue();
        if (name.isEmpty() || name.length() > 100 || slot == null) {
            status.setText("Nhập tên tối đa 100 ký tự và chọn giờ bắt đầu.");
            return;
        }
        LocalTime end;
        try {
            end = LocalTime.parse(endTime.getEditor().getText().strip(), TIME);
        } catch (DateTimeParseException failure) {
            status.setText("Nhập giờ kết thúc theo định dạng HH:mm.");
            return;
        }
        var start = Instant.parse(slot).atZone(VietnamTime.ZONE);
        if (end.equals(start.toLocalTime())) {
            status.setText("Giờ kết thúc phải khác giờ bắt đầu.");
            return;
        }
        LocalDate endDay = end.isBefore(start.toLocalTime())
                ? start.toLocalDate().plusDays(1) : start.toLocalDate();
        Instant endsAt = endDay.atTime(end).atZone(VietnamTime.ZONE).toInstant();

        String secret = protect.isSelected() ? bookingPin.getText() : "";
        if (protect.isSelected() && !secret.matches("[0-9]{4,6}")) {
            status.setText("PIN phải gồm 4–6 chữ số.");
            return;
        }
        busy(true);
        status.setText("Đang đặt phòng…");
        manager.sfuSession().bookSchedule(name, slot, endsAt.toString(), secret, types.code()).whenComplete((meeting, failure) -> Platform.runLater(() -> {
            if (!Objects.equals(ownerToken, manager.sessionToken())) return;
            if (failure != null) {
                busy(false);
                status.setText("");
                ToastLayer.on(getDialogPane()).error(SceneManager.connectionError(failure));
                return;
            }
            title.clear();
            bookingPin.clear();
            protect.setSelected(false);
            suggestedEnd = null;
            manager.invalidateSchedule();
            load("Đã đặt phòng " + meeting.joinCode()
                    + ". Bạn sẽ được nhắc trước giờ họp 10 phút.", true);
        }));
    }

    private void open() {
        ScheduledMeeting selected = meetings.getSelectionModel().getSelectedItem();
        String value = pin.getText().strip();
        if (selected == null || selected.hasPin() && !value.matches("[0-9]{4,6}")) {
            status.setText("Chọn lịch hẹn và nhập PIN đã đặt.");
            return;
        }

        busy(true);
        status.setText("Đang mở phòng…");
        manager.requestOpenSchedule(selected.joinCode(), value,
                room -> {
                    busy(false);
                    pin.clear();
                    setResult(room);
                    close();
                },
                cause -> {
                    busy(false);
                    pin.clear();
                    status.setText("");
                    ToastLayer.on(getDialogPane()).error(SceneManager.connectionError(cause));
                });
    }

    private void busy(boolean value) {
        pending = value;
        content.setDisable(value);
        getDialogPane().lookupButton(ButtonType.CLOSE).setDisable(value);
    }
}
