package client.UI.screens;

import client.UI.SceneManager;
import client.UI.VietnamTime;
import client.UI.components.*;
import common.meeting.ScheduledMeeting;
import javafx.application.Platform;
import javafx.geometry.Pos;
import javafx.scene.control.*;
import javafx.scene.layout.*;
import javafx.scene.shape.Circle;
import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;

public final class ScheduleScreen extends Workspace {
    private final BookingForm form = new BookingForm(this::save);
    private final Label summary = Ui.label("", "muted");
    private final Label month = Ui.label("", "subtitle");
    private final VBox calendar = new VBox(8), upcoming = new VBox(8);
    private final Button mode = Ui.button("Danh sách", "secondary", this::toggle);
    private final String token;
    private LocalDate date = VietnamTime.today();
    private List<ScheduledMeeting> meetings = List.of();
    private boolean list, disposed, pending;
    private int revision;
    private String loadState;
    private boolean loading;

    public ScheduleScreen(SceneManager manager) {
        this(manager, VietnamTime.today(), null);
    }

    private String initialMeeting;

    public ScheduleScreen(SceneManager manager, LocalDate selected, String code) {
        super(manager, "calendar");
        date = selected;
        initialMeeting = code;
        token = manager.sessionToken();
        var prev = new IconButton("chevron-left", "Tháng trước");
        var next = new IconButton("chevron-right", "Tháng sau");
        prev.setOnAction(e -> load(date.minusMonths(1)));
        next.setOnAction(e -> load(date.plusMonths(1)));
        var left = sheet(Ui.row(8, month, Ui.spacer(), prev, next), calendar);
        left.getStyleClass().add("month");
        var agenda = sheet(Ui.row(6, Ui.label("Sắp diễn ra", "section-title"), Ui.spacer(),
                Ui.button("Làm mới", "text-button", () -> load(date))), upcoming);
        VBox.setVgrow(agenda, Priority.ALWAYS);
        var right = Ui.column(14, form, agenda);
        var grid = columns(left, right, 68);
        widthProperty().addListener((o, old, width) -> {
            double ratio = Math.min(69, Math.max(56, 100 - 40200 / Math.max(1, width.doubleValue() - 114)));
            grid.getColumnConstraints().get(0).setPercentWidth(ratio);
            grid.getColumnConstraints().get(1).setPercentWidth(100 - ratio);
        });
        main.getChildren().addAll(Ui.row(10, Ui.column(2, Ui.label("Lịch họp", "title"), summary),
                Ui.spacer(), mode, Ui.button("Hôm nay", "primary", () -> load(VietnamTime.today()))), grid);
        load(date);
    }

    private static LocalDate day(ScheduledMeeting m) {
        return Instant.parse(m.startsAt()).atZone(VietnamTime.ZONE).toLocalDate();
    }

    private void toggle() {
        list = !list;
        mode.setText(list ? "Lịch tháng" : "Danh sách");
        draw();
    }

    private void load(LocalDate selected) {
        if (pending || disposed) return;
        date = selected;
        loading = true;
        loadState = "Đang tải lịch…";
        int request = ++revision;
        form.date.setText(date.format(DateTimeFormatter.ofPattern("dd 'tháng' MM, uuuu")));
        form.status.setText("Đang tải lịch…");
        form.slots(List.of());
        upcoming.getChildren().setAll(Ui.label("Đang tải lịch…", "muted"));
        draw();
        manager.scheduleView(date, true).whenComplete((board, error) -> Platform.runLater(() -> {
            if (request != revision || !active()) return;
            loading = false;
            if (error != null) {
                meetings = List.of();
                var cause = error;
                while (cause.getCause() != null) cause = cause.getCause();
                String message = cause instanceof java.io.IOException || cause instanceof java.util.concurrent.TimeoutException
                        || cause instanceof common.signaling.SignalException s && s.code().startsWith("CONNECTION")
                        ? "Mất kết nối. Hãy thử lại." : "Không tải được lịch. " + SceneManager.connectionError(error);
                loadState = message;
                draw();
                upcoming.getChildren().setAll(Ui.label(message, "muted"));
                form.status.setText("Không tải được khung giờ.");
                return;
            }
            loadState = null;
            meetings = board.meetings().stream().sorted(java.util.Comparator.comparing(m -> Instant.parse(m.startsAt()))).toList();
            form.slots(board.slots().stream().filter(slot ->
                    Instant.parse(slot).atZone(VietnamTime.ZONE).toLocalDate().equals(date)).toList());
            if (form.editing != null && day(form.editing).equals(date)) {
                form.time.setValue(form.time.getItems().contains(form.editing.startsAt()) ? form.editing.startsAt() : null);
            }
            long n = meetings.stream().filter(m -> day(m).equals(date)).count();
            form.status.setText((n == 0 ? "Chưa có cuộc họp" : n + " cuộc họp")
                    + (form.time.getItems().isEmpty() ? "  ·  Hết khung giờ" : ""));
            draw();
            upcoming.getChildren().clear();
            for (var m : meetings) upcoming.getChildren().add(entry(m));
            if (initialMeeting != null) {
                String code = initialMeeting;
                initialMeeting = null;
                meetings.stream().filter(m -> code.equals(m.joinCode())).findFirst().ifPresent(this::details);
            }
            if (meetings.isEmpty()) {
                var empty = Ui.column(12, Icons.icon("calendar", 30), Ui.label("Chưa có lịch họp sắp tới", "muted"));
                empty.setAlignment(Pos.CENTER);
                empty.setPrefHeight(116);
                upcoming.getChildren().add(empty);
            }
        }));
    }

    private void draw() {
        var current = YearMonth.from(date);
        month.setText("Tháng " + date.getMonthValue() + ", " + date.getYear());
        var events = meetings.stream().filter(m -> YearMonth.from(day(m)).equals(current)).toList();
        summary.setText((loadState == null ? events.size() + " cuộc họp trong tháng" :
                loading ? loadState : "Lịch chưa cập nhật") + "  ·  Giờ Việt Nam");
        calendar.getChildren().clear();
        if (list) {
            if (loadState != null) {
                calendar.getChildren().add(Ui.label(loadState, "muted"));
                return;
            }
            for (var m : events) calendar.getChildren().add(entry(m));
            if (events.isEmpty()) calendar.getChildren().add(Ui.label("Tháng này chưa có lịch.", "muted"));
            return;
        }
        var grid = new GridPane();
        grid.setHgap(6);
        grid.setVgap(6);
        for (int i = 0; i < 7; i++) {
            var c = new ColumnConstraints();
            c.setPercentWidth(100.0 / 7);
            grid.getColumnConstraints().add(c);
            var label = Ui.label(i == 6 ? "CN" : "T" + (i + 2), "muted");
            GridPane.setHalignment(label, javafx.geometry.HPos.CENTER);
            grid.add(label, i, 0);
        }
        var first = current.atDay(1);
        int offset = first.getDayOfWeek().getValue() - 1;
        int rows = Math.ceilDiv(offset + current.lengthOfMonth(), 7);
        for (int i = 0; i < rows * 7; i++) {
            var d = first.plusDays(i - offset);
            var number = Ui.label(String.valueOf(d.getDayOfMonth()), "number");
            var marks = new HBox(4);
            marks.setAlignment(Pos.CENTER);
            events.stream().filter(m -> day(m).equals(d)).limit(4)
                    .forEach(m -> marks.getChildren().add(new Circle(4, MeetingKind.of(m.roomType()).color)));
            var content = Ui.column(6, number, marks);
            content.setAlignment(Pos.CENTER);
            var cell = Ui.button("", "day", () -> load(d));
            cell.setGraphic(content);
            cell.setAccessibleText(d.format(DateTimeFormatter.ofPattern("dd/MM/uuuu")));
            cell.setMinWidth(0);
            cell.setMaxWidth(Double.MAX_VALUE);
            cell.setPrefHeight(Math.floor(398.0 / rows));
            if (!YearMonth.from(d).equals(current)) cell.getStyleClass().add("outside");
            if (date.equals(d)) cell.getStyleClass().add("chosen");
            grid.add(cell, i % 7, i / 7 + 1);
        }
        calendar.getChildren().add(grid);
    }

    private Button entry(ScheduledMeeting meeting) {
        var b = Ui.button(meeting.title() + "   ·   " + VietnamTime.formatDateTime(meeting.startsAt())
                + (meeting.reserved() ? "" : "   ·   Đã mở"), "appointment", () -> details(meeting));
        b.setGraphic(MeetingKind.of(meeting.roomType()).icon(18));
        b.setTooltip(new Tooltip(meeting.title()));
        b.setMaxWidth(Double.MAX_VALUE);
        b.setMinWidth(0);
        return b;
    }

    private void details(ScheduledMeeting m) {
        var dialog = new Dialog<ButtonType>();
        dialog.initOwner(manager.stage());
        dialog.setTitle("Chi tiết lịch họp");
        dialog.setHeaderText("Chi tiết lịch họp");
        Ui.style(dialog);
        var edit = new ButtonType("Sửa");
        var cancel = new ButtonType("Hủy lịch");
        var open = new ButtonType("Mở phòng");
        var buttons = dialog.getDialogPane().getButtonTypes();
        if (m.reserved() && Instant.parse(m.startsAt()).isAfter(Instant.now())) buttons.addAll(edit, cancel);
        buttons.addAll(open, ButtonType.CLOSE);
        var info = Ui.column(10, Ui.label(m.title(), "subtitle"),
                Ui.label(VietnamTime.formatDateTime(m.startsAt()) + "  ·  " + m.joinCode(), "muted"));
        info.setPrefWidth(400);
        var pin = new PasswordField();
        if (m.hasPin()) {
            pin.setPromptText("PIN đã đặt");
            pin.setTextFormatter(new TextFormatter<String>(v -> v.getControlNewText().matches("[0-9]{0,6}") ? v : null));
            info.getChildren().add(pin);
            dialog.getDialogPane().lookupButton(open).disableProperty().bind(pin.lengthProperty().lessThan(4));
        }
        dialog.getDialogPane().setContent(info);
        var result = dialog.showAndWait().orElse(ButtonType.CLOSE);
        String secret = pin.getText();
        pin.clear();
        if (!active()) return;
        if (result == edit) {
            form.edit(m);
            load(day(m));
            scroll.setVvalue(0);
        } else if (result == cancel) {
            var confirm = new Alert(Alert.AlertType.CONFIRMATION, "Hủy cuộc họp này?", ButtonType.YES, ButtonType.NO);
            confirm.initOwner(manager.stage());
            Ui.style(confirm);
            if (confirm.showAndWait().orElse(ButtonType.NO) == ButtonType.YES && active())
                send(manager.sfuSession().changeSchedule(m.joinCode(), null, null, null, true), "Đã hủy lịch",
                        form.editing != null && form.editing.joinCode().equals(m.joinCode()));
        } else if (result == open) {
            busy(true);
            manager.requestOpenSchedule(m.joinCode(), secret, room -> {
                if (active()) manager.preJoin(room);
            }, failure -> {
                if (active()) {
                    busy(false);
                    ToastLayer.on(this).error(SceneManager.connectionError(failure));
                }
            });
        }
    }

    private void save() {
        if (pending || loading || !active()) return;
        String name = form.title.getText().strip(), slot = form.time.getValue();
        if (!BookingForm.valid(name, slot, form.protect.isSelected(), form.secret())) return;
        if (form.editing == null)
            send(manager.sfuSession().bookSchedule(name, slot, form.secret(), form.types.code()), "Đã đặt lịch", true);
        else
            send(manager.sfuSession().changeSchedule(form.editing.joinCode(), name, slot, form.types.code(), false),
                    "Đã cập nhật lịch", true);
    }

    private void send(CompletableFuture<?> request, String confirmation, boolean reset) {
        busy(true);
        request.whenComplete((result, error) -> Platform.runLater(() -> {
            if (!active()) return;
            busy(false);
            if (error != null) {
                ToastLayer.on(this).error(SceneManager.connectionError(error));
                return;
            }
            if (reset) form.reset();
            manager.invalidateSchedule();
            ToastLayer.on(this).success("Thành công", confirmation);
            load(date);
        }));
    }

    private boolean active() { return !disposed && Objects.equals(token, manager.sessionToken()); }

    private void busy(boolean sending) {
        pending = sending;
        body.setDisable(sending);
    }

    @Override public void dispose() {
        disposed = true;
        form.pin.clear();
    }
}
