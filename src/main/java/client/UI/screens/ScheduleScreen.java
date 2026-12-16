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
    private final GridPane columns;
    private final VBox side;
    private final String token;
    private LocalDate date = VietnamTime.today();
    private List<ScheduledMeeting> meetings = List.of();
    private int openWindowMinutes = 10;
    private boolean list, disposed, pending;
    private int revision;
    private String loadState;
    private boolean loading;
    private Runnable dismissDetails;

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
        side = Ui.column(14, form, agenda);
        columns = columns(left, side, 68);
        var grid = columns;
        widthProperty().addListener(o -> resizeColumns());
        resizeColumns();
        main.getChildren().addAll(Ui.row(10, Ui.column(2, Ui.label("Lịch họp", "title"), summary),
                Ui.spacer(), mode, Ui.button("Hôm nay", "primary", () -> load(VietnamTime.today()))), grid);
        load(date);
    }

    private static LocalDate day(ScheduledMeeting m) {
        return Instant.parse(m.startsAt()).atZone(VietnamTime.ZONE).toLocalDate();
    }

    private void resizeColumns() {
        double ratio = Math.min(69, Math.max(56, 100 - 40200 / Math.max(1, getWidth() - 114)));
        columns.getColumnConstraints().get(0).setPercentWidth(list ? 100 : ratio);
        columns.getColumnConstraints().get(1).setPercentWidth(list ? 0 : 100 - ratio);
        columns.setHgap(list ? 0 : 18);
    }

    private void toggle() {
        list = !list;
        side.setVisible(!list);
        side.setManaged(!list);
        resizeColumns();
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
            openWindowMinutes = board.openWindowMinutes();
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
            String agenda = meetings.stream().filter(m -> day(m).equals(d))
                    .map(m -> DateTimeFormatter.ofPattern("HH:mm").withZone(VietnamTime.ZONE)
                            .format(Instant.parse(m.startsAt())) + "   " + m.title())
                    .collect(java.util.stream.Collectors.joining("\n"));
            if (!agenda.isEmpty()) {
                var tip = new Tooltip(agenda);
                tip.setShowDelay(javafx.util.Duration.millis(180));
                tip.setShowDuration(javafx.util.Duration.INDEFINITE);
                tip.setWrapText(true);
                tip.setMaxWidth(380);
                cell.setTooltip(tip);
            }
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

    void details(ScheduledMeeting m) {
        if (dismissDetails != null || !active()) return;
        var kind = MeetingKind.of(m.roomType());
        var title = Ui.label(m.title(), "subtitle");
        title.setId("meeting-details-title");
        title.setWrapText(false);
        title.setMaxWidth(350);
        var copy = Ui.button("", "text-button", () -> {
            var data = new javafx.scene.input.ClipboardContent();
            data.putString(m.joinCode());
            try {
                if (javafx.scene.input.Clipboard.getSystemClipboard().setContent(data))
                    ToastLayer.on(this).copied(m.joinCode());
                else ToastLayer.on(this).error("Không thể sao chép mã phòng");
            } catch (IllegalStateException unavailable) {
                ToastLayer.on(this).error("Không thể sao chép mã phòng");
            }
        });
        copy.setAccessibleText(m.title() + " – Sao chép mã phòng");
        copy.setId("meeting-details-copy");
        copy.setTooltip(new Tooltip(m.title() + " – Sao chép mã phòng"));
        var badge = kind.badge();
        badge.setId("meeting-details-icon");
        var category = Ui.label(kind.type().label, "muted");
        category.setWrapText(false);
        var labels = Ui.column(3, title, category);
        labels.setAlignment(Pos.CENTER_LEFT);
        labels.setMaxHeight(Region.USE_PREF_SIZE);
        var heading = Ui.row(12, badge, labels);
        heading.setMaxHeight(Region.USE_PREF_SIZE);
        copy.setGraphic(heading);
        // ButtonSkin measures a resizable graphic before the overlay gets its width.
        // Keep the clickable header to the two text lines and the room badge.
        copy.setPrefHeight(56);
        copy.setMinHeight(Region.USE_PREF_SIZE);
        copy.setMaxHeight(Region.USE_PREF_SIZE);
        var state = Ui.label("", "muted");
        var dateRow = Ui.row(10, Icons.icon("calendar", 18),
                Ui.label(VietnamTime.formatDateTime(m.startsAt()), "strong"), Ui.spacer(), state);
        dateRow.getStyleClass().add("meeting-details-time");
        var info = Ui.column(12, copy, dateRow);
        var hasPin = new javafx.beans.property.SimpleBooleanProperty(m.hasPin());
        if (m.hasPin() || m.reserved()) info.getChildren().add(RoomPinView.detailsRow(manager, m.joinCode(),
                m.reserved() ? Instant.parse(m.startsAt()) : null, hasPin));
        info.setId("meeting-details");
        info.getStyleClass().add("sheet");
        info.setAccessibleText("Chi tiết lịch họp");
        info.setMaxSize(480, Region.USE_PREF_SIZE);
        var editing = new Button("Chỉnh sửa");
        editing.getStyleClass().add("secondary");
        var cancelButton = new Button("Hủy lịch");
        cancelButton.getStyleClass().add("text-button");
        cancelButton.setId("meeting-details-cancel");
        cancelButton.visibleProperty().bind(editing.visibleProperty());
        editing.managedProperty().bind(editing.visibleProperty());
        cancelButton.managedProperty().bind(cancelButton.visibleProperty());
        var enter = new Button(m.reserved() ? "Mở phòng" : "Vào phòng");
        enter.getStyleClass().add("primary");
        enter.setDefaultButton(true);
        var start = Instant.parse(m.startsAt());
        var end = start.plus(java.time.Duration.ofMinutes(openWindowMinutes));
        var available = new javafx.beans.property.SimpleBooleanProperty();
        enter.disableProperty().bind(available.not());
        Runnable update = () -> {
            var now = Instant.now();
            boolean early = m.reserved() && now.isBefore(start);
            boolean expired = m.reserved() && !now.isBefore(end);
            editing.setVisible(early);
            available.set(!early && !expired);
            state.setText(!m.reserved() ? "Đã mở" : early ? "Chưa đến giờ"
                    : expired ? "Đã hết hạn" : "Có thể mở phòng");
        };
        if (m.reserved()) info.getChildren().add(Ui.label("Có thể mở phòng từ "
                + VietnamTime.formatTime(start) + " đến trước " + VietnamTime.formatTime(end)
                + " (giờ Việt Nam).", "caption"));
        update.run();
        var timer = new javafx.animation.Timeline(new javafx.animation.KeyFrame(
                javafx.util.Duration.seconds(1), e -> update.run()));
        timer.setCycleCount(javafx.animation.Animation.INDEFINITE);
        info.getChildren().add(Ui.row(10, cancelButton, Ui.spacer(), editing, enter));
        var source = getScene() == null ? null : getScene().getFocusOwner();
        var dismiss = overlay(info, source == null ? mode : source, false, () -> {
            timer.stop();
            dismissDetails = null;
        });
        dismissDetails = dismiss;
        editing.setOnAction(e -> {
            dismiss.run();
            if (!active()) return;
            if (list) toggle();
            form.edit(m);
            load(day(m));
            scroll.setVvalue(0);
        });
        cancelButton.setOnAction(e -> {
            dismiss.run();
            if (!active()) return;
            var confirm = new Alert(Alert.AlertType.CONFIRMATION, "Hủy cuộc họp này?", ButtonType.YES, ButtonType.NO);
            confirm.initOwner(manager.stage());
            Ui.style(confirm);
            if (confirm.showAndWait().orElse(ButtonType.NO) == ButtonType.YES && active())
                send(manager.sfuSession().changeSchedule(m.joinCode(), null, null, null, true), "Đã hủy lịch",
                        form.editing != null && form.editing.joinCode().equals(m.joinCode()));
        });
        enter.setOnAction(e -> {
            String pin = RoomPinView.prompt(manager.stage(), hasPin.get());
            if (pin == null) return;
            dismiss.run();
            if (!active()) return;
            busy(true);
            manager.requestOpenSchedule(m.joinCode(), pin, room -> {
                if (active()) manager.preJoin(room);
            }, failure -> {
                if (active()) {
                    busy(false);
                    ToastLayer.on(this).error(SceneManager.connectionError(failure));
                }
            });
        });
        timer.play();
        info.requestFocus();
    }

    private void save() {
        if (pending || loading || !active()) return;
        String name = form.title.getText().strip(), slot = form.time.getValue();
        if (!BookingForm.valid(name, slot)) return;
        if (form.editing == null)
            send(manager.sfuSession().bookSchedule(name, slot, form.protect.isSelected(), form.types.code()), "Đã đặt lịch", true);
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
        if (dismissDetails != null) dismissDetails.run();
    }
}
