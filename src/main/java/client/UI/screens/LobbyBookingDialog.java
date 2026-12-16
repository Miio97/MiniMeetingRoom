package client.UI.screens;

import client.UI.SceneManager;
import client.UI.VietnamTime;
import client.UI.components.IconButton;
import client.UI.components.Ui;
import client.UI.dialogs.LobbyDialog;
import javafx.application.Platform;
import javafx.scene.control.DatePicker;
import javafx.util.converter.LocalDateStringConverter;

import java.time.Instant;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.stream.Collectors;

final class LobbyBookingDialog extends LobbyDialog<LocalDate> {
    private final SceneManager manager;
    private final DatePicker date;
    private final BookingForm form;
    private int revision;

    LobbyBookingDialog(SceneManager manager, LocalDate selected) {
        super(manager, "Lịch hẹn", 550);
        this.manager = manager;
        date = new DatePicker(selected);
        date.setId("booking-day");
        date.setEditable(false);
        date.setPrefWidth(156);
        date.setConverter(new LocalDateStringConverter(DateTimeFormatter.ofPattern("dd/MM/yyyy"), null));
        var refresh = new IconButton("reload", "Làm mới lịch");
        refresh.setOnAction(e -> load());
        var header = Ui.row(10, Ui.label(getTitle(), "subtitle"), Ui.spacer(), date, refresh);
        form = new BookingForm(this::book, header, cancelButton("Đóng"));
        getDialogPane().setContent(form);
        resizeOnVisibility(form.pin);
        date.setOnAction(e -> load());
        setOnShown(e -> load());
        setOnHidden(e -> { revision++; form.pin.clear(); });
    }

    private static LocalDate day(String instant) {
        return Instant.parse(instant).atZone(VietnamTime.ZONE).toLocalDate();
    }

    private void load() {
        if (pending || !isShowing()) return;
        int request = ++revision;
        var selected = date.getValue();
        form.slots(List.of());
        form.status.setText("Đang tải lịch hẹn…");
        manager.scheduleView(selected, true).whenComplete((board, error) -> Platform.runLater(() -> {
            if (request != revision || !isShowing()) return;
            if (error != null) {
                form.status.setText(SceneManager.connectionError(error));
                return;
            }
            form.slots(board.slots().stream().filter(s -> day(s).equals(selected)).toList());
            String agenda = board.meetings().stream().filter(m -> day(m.startsAt()).equals(selected))
                    .sorted(java.util.Comparator.comparing(m -> Instant.parse(m.startsAt())))
                    .map(m -> VietnamTime.formatTime(Instant.parse(m.startsAt())) + "  " + m.title())
                    .collect(Collectors.joining("\n"));
            String summary = agenda.isEmpty() ? "Chưa có lịch hẹn trong ngày này. Chọn khung giờ để đặt lịch." : agenda;
            if (form.time.getItems().isEmpty()) summary = (agenda.isEmpty() ? "" : agenda + "\n") + "Không còn giờ trống. Hãy chọn ngày khác.";
            form.status.setText(summary);
            form.status.setTooltip(new javafx.scene.control.Tooltip(summary));
        }));
    }

    private void book() {
        if (pending) return;
        var selected = date.getValue();
        String slot = form.time.getValue();
        if (slot == null || !day(slot).equals(selected)) return;
        pending = true;
        form.setDisable(true);
        manager.sfuSession().bookSchedule(form.title.getText().strip(), slot, form.secret(), form.types.code())
                .whenComplete((meeting, failure) -> Platform.runLater(() -> {
                    pending = false;
                    if (!isShowing()) return;
                    form.setDisable(false);
                    if (failure != null) {
                        form.status.setText(SceneManager.connectionError(failure));
                        form.status.setTooltip(null);
                        return;
                    }
                    manager.invalidateSchedule();
                    setResult(selected);
                    close();
                }));
    }
}
