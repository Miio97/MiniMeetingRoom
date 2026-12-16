package client.UI.screens;

import client.UI.SceneManager;
import client.UI.VietnamTime;
import client.UI.components.*;
import common.meeting.ScheduledMeeting;
import javafx.application.Platform;
import javafx.geometry.Pos;
import javafx.scene.control.*;
import javafx.scene.layout.*;
import java.time.*;
import java.util.List;

final class WeekCard extends VBox {
    private final SceneManager manager;
    private final Button number = Ui.button("", "week-number", () -> load(true));
    private final Button weekday = Ui.button("", "week-link", this::open);
    private final Label month = Ui.label("", "muted");
    private final Button previous = new IconButton("chevron-left", "Tuần trước");
    private final Button today = Ui.button("Hôm nay", "text-button", () -> pick(VietnamTime.today()));
    private final HBox days = new HBox(2);
    private final VBox agenda = new VBox(4);
    private LocalDate selected = VietnamTime.today();
    private List<ScheduledMeeting> events = List.of();
    private boolean loading, failed, disposed;

    WeekCard(SceneManager manager) {
        super(9);
        this.manager = manager;
        setMinWidth(0);
        getStyleClass().addAll("sheet", "week-card");
        var next = new IconButton("chevron-right", "Tuần sau");
        previous.setOnAction(e -> pick(selected.minusWeeks(1)));
        next.setOnAction(e -> pick(selected.plusWeeks(1)));
        number.setTooltip(new Tooltip("Làm mới lịch"));
        weekday.setTooltip(new Tooltip("Mở lịch ngày đang chọn"));
        today.managedProperty().bind(today.visibleProperty());
        var content = Ui.scroll(agenda);
        content.setPrefViewportHeight(98);
        content.setMinHeight(64);
        VBox.setVgrow(content, Priority.ALWAYS);
        getChildren().addAll(Ui.row(6, number, Ui.column(0, weekday, month), Ui.spacer(), previous, next),
                days, new Separator(), today, content);
        load(false);
    }

    void open() { manager.calendar(selected, null); }
    void book() {
        new LobbyBookingDialog(manager, selected).showAndWait().ifPresent(day -> {
            if (disposed) return;
            selected = day;
            load(true);
            manager.notices().success("Thành công", "Đã đặt lịch");
        });
    }

    void dispose() { disposed = true; }

    private void load(boolean refresh) {
        loading = true;
        number.setDisable(true);
        pick(selected);
        manager.scheduleView(null, refresh).whenComplete((board, failure) -> Platform.runLater(() -> {
            if (disposed) return;
            loading = false;
            number.setDisable(false);
            failed = failure != null;
            events = failed ? List.of() : board.meetings().stream()
                    .sorted(java.util.Comparator.comparing(m -> Instant.parse(m.startsAt()))).toList();
            pick(selected);
        }));
    }

    private static LocalDate day(ScheduledMeeting m) {
        return Instant.parse(m.startsAt()).atZone(VietnamTime.ZONE).toLocalDate();
    }

    private void pick(LocalDate date) {
        selected = date;
        var now = VietnamTime.today();
        var monday = date.minusDays(date.getDayOfWeek().getValue() - 1);
        previous.setDisable(!monday.isAfter(now));
        today.setVisible(!date.equals(now));
        number.setText(String.valueOf(date.getDayOfMonth()));
        weekday.setText(VietnamTime.formatLobbyDate(date).split(",")[0] + "  ↗");
        month.setText("Tháng " + date.getMonthValue() + ", " + date.getYear());
        days.getChildren().clear();
        for (int i = 0; i < 7; i++) {
            var d = monday.plusDays(i);
            var label = Ui.label(Integer.toString(d.getDayOfMonth()), "week-date");
            var tile = Ui.column(3, Ui.label(i == 6 ? "CN" : "T" + (i + 2), "strong"), label);
            tile.setAlignment(Pos.CENTER);
            var b = Ui.button("", "week-day", () -> pick(d));
            b.setGraphic(tile);
            b.setMinWidth(0);
            b.setPrefWidth(0);
            b.setMaxWidth(Double.MAX_VALUE);
            HBox.setHgrow(b, Priority.ALWAYS);
            b.setAccessibleText(VietnamTime.formatLobbyDate(d));
            if (date.equals(d)) label.getStyleClass().add("selected-date");
            if (d.equals(now)) label.getStyleClass().add("actual-date");
            if (events.stream().anyMatch(m -> day(m).equals(d))) {
                b.getStyleClass().add("has-events");
                b.setTooltip(new Tooltip("Có lịch hẹn"));
            }
            days.getChildren().add(b);
        }
        agenda.getChildren().clear();
        if (loading) agenda.getChildren().add(Ui.label("Đang tải lịch hẹn…", "muted"));
        else if (failed) agenda.getChildren().addAll(Ui.label("Không tải được lịch hẹn.", "muted"),
                Ui.button("Thử lại", "secondary", () -> load(true)));
        else {
            for (var event : events) {
                if (!day(event).equals(date)) continue;
                var b = Ui.button(VietnamTime.formatTime(Instant.parse(event.startsAt())) + "   " + event.title(),
                        "appointment", () -> manager.calendar(date, event.joinCode()));
                b.setGraphic(MeetingKind.of(event.roomType()).icon(17));
                b.setTooltip(new Tooltip(event.title()));
                b.setMinWidth(0);
                b.setMaxWidth(Double.MAX_VALUE);
                agenda.getChildren().add(b);
            }
            if (agenda.getChildren().isEmpty())
                agenda.getChildren().add(Ui.label("Không có lịch sắp tới trong ngày này.", "muted"));
        }
    }
}
