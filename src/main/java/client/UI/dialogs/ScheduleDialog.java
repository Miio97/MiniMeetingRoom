package client.UI.dialogs;

import client.UI.SceneManager;
import client.UI.VietnamTime;
import client.UI.components.Ui;
import common.meeting.ScheduledMeeting;
import common.room.RoomInfo;
import javafx.application.Platform;
import javafx.scene.control.*;
import javafx.scene.layout.VBox;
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
    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("dd/MM/uuuu");
    private static final DateTimeFormatter TIME =
            DateTimeFormatter.ofPattern("HH:mm").withResolverStyle(ResolverStyle.STRICT);
    private final SceneManager manager;
    private final String ownerToken;
    private final TextField title = new TextField();
    private final DatePicker startDate = new DatePicker();
    private final ComboBox<String> slots = new ComboBox<>();
    private final TextField endTime = new TextField();
    private final ListView<ScheduledMeeting> meetings = new ListView<>();
    private final PasswordField pin = new PasswordField();
    private final Label status = Ui.label("", "muted");
    private final VBox content;
    private LocalDate earliestDate;
    private String suggestedEnd;
    private boolean pending;

    public ScheduleDialog(SceneManager manager) {
        this.manager = manager;
        ownerToken = manager.sessionToken();
        initOwner(manager.stage());
        setTitle("Lịch hẹn");
        Ui.style(this);
        getDialogPane().getButtonTypes().add(ButtonType.CLOSE);
        setResultConverter(button -> null);

        startDate.setConverter(new LocalDateStringConverter(DATE, DATE));
        startDate.setPromptText("dd/mm/yyyy");
        startDate.setEditable(false);
        startDate.setPrefWidth(160);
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
        endTime.setPromptText("HH:mm");
        endTime.setPrefColumnCount(6);
        meetings.setPlaceholder(new Label("Bạn chưa có lịch sắp tới."));
        meetings.setPrefHeight(140);
        meetings.setCellFactory(view -> new ListCell<>() {
            @Override
            protected void updateItem(ScheduledMeeting meeting, boolean empty) {
                super.updateItem(meeting, empty);
                setText(empty || meeting == null ? null
                        : meeting.title() + " · " + meeting.joinCode()
                                + "\n" + VietnamTime.formatDateTime(meeting.startsAt())
                                + " – " + VietnamTime.formatDateTime(meeting.endsAt())
                                + (meeting.reserved() ? "" : " · Đã mở"));
            }
        });

        pin.setPromptText("PIN 6 chữ số trong email");
        status.setWrapText(true);
        content = Ui.column(12,
                Ui.field("Tên cuộc họp", title),
                Ui.row(12, Ui.field("Ngày bắt đầu", startDate), Ui.field("Giờ bắt đầu", slots)),
                Ui.field("Giờ kết thúc", endTime),
                Ui.label("Giờ Việt Nam. Nếu giờ kết thúc sớm hơn giờ bắt đầu, lịch kết thúc vào ngày hôm sau.",
                        "caption"),
                Ui.row(8, Ui.button("Đặt phòng 20 người", "primary", this::book),
                        Ui.button("Làm mới", "secondary", () -> load(null, true))),
                Ui.field("Lịch đã đặt", meetings), Ui.field("PIN mở phòng", pin),
                Ui.button("Mở phòng đã chọn", "primary", this::open), status);
        content.setPrefWidth(460);
        getDialogPane().setContent(content);
        setOnShown(event -> load(null, false));
        setOnCloseRequest(event -> {
            if (pending) event.consume();
        });
        setOnHidden(event -> pin.clear());
    }

    private void load(String confirmation, boolean refresh) {
        busy(true);
        status.setText("Đang tải lịch hẹn…");
        LocalDate requestedDate = startDate.getValue();
        manager.scheduleView(requestedDate, refresh).whenComplete((board, failure) -> Platform.runLater(() -> {
            if (!Objects.equals(ownerToken, manager.sessionToken())) return;
            if (failure != null) {
                busy(false);
                status.setText(confirmation == null ? SceneManager.connectionError(failure) : confirmation);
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
            status.setText(confirmation != null ? confirmation
                    : slots.getItems().isEmpty() ? "Ngày này không còn khung giờ bắt đầu." : "");
        }));
    }

    private void suggestEnd(String slot) {
        if (slot == null) return;
        if (suggestedEnd != null && !suggestedEnd.equals(endTime.getText())) return;
        suggestedEnd = VietnamTime.formatTime(Instant.parse(slot).plus(1, ChronoUnit.HOURS));
        endTime.setText(suggestedEnd);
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
            end = LocalTime.parse(endTime.getText().strip(), TIME);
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

        busy(true);
        status.setText("Đang đặt phòng…");
        manager.sfuSession().bookSchedule(name, slot, endsAt.toString()).whenComplete((meeting, failure) -> Platform.runLater(() -> {
            if (!Objects.equals(ownerToken, manager.sessionToken())) return;
            if (failure != null) {
                busy(false);
                status.setText(SceneManager.connectionError(failure));
                return;
            }
            title.clear();
            suggestedEnd = null;
            manager.invalidateSchedule();
            load("Đã đặt phòng " + meeting.joinCode()
                    + ". PIN 6 số do hệ thống tạo sẽ được gửi qua email trước giờ họp 10 phút.", true);
        }));
    }

    private void open() {
        ScheduledMeeting selected = meetings.getSelectionModel().getSelectedItem();
        String value = pin.getText().strip();
        if (selected == null || !value.matches("[0-9]{6}")) {
            status.setText("Chọn lịch hẹn và nhập PIN 6 chữ số trong email.");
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
                    status.setText(SceneManager.connectionError(cause));
                });
    }

    private void busy(boolean value) {
        pending = value;
        content.setDisable(value);
        getDialogPane().lookupButton(ButtonType.CLOSE).setDisable(value);
    }
}
