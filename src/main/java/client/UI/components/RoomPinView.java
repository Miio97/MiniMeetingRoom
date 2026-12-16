package client.UI.components;

import client.UI.SceneManager;
import javafx.animation.PauseTransition;
import javafx.application.Platform;
import common.signaling.SignalException;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonBar;
import javafx.scene.control.ButtonType;
import javafx.scene.control.Dialog;
import java.time.Instant;
import javafx.util.Duration;

/** Only fetch a room secret on demand. Never put it into the calendar or lobby cache. */
public final class RoomPinView {
    private RoomPinView() {}

    public static Button button(SceneManager manager, String code) {
        return button(manager, code, null, true);
    }

    public static javafx.scene.layout.HBox detailsRow(
            SceneManager manager, String code, Instant scheduledStart, boolean hasPin) {
        boolean[] has = {hasPin};
        boolean canCreate = !hasPin && scheduledStart != null && scheduledStart.isAfter(Instant.now());
        var value = Ui.label(hasPin ? "Mã PIN: ••••••" : canCreate ? "Chưa có mã PIN" : "Không có mã PIN",
                hasPin ? "strong" : "muted");
        var action = new Button(canCreate ? "Tạo PIN" : "Xem PIN");
        action.getStyleClass().addAll("secondary", "meeting-details-pin-btn");
        action.setVisible(hasPin || canCreate);
        action.setManaged(hasPin || canCreate);
        var timeout = new PauseTransition(Duration.seconds(15));
        Runnable hide = () -> {
            timeout.stop();
            if (has[0]) {
                value.setText("Mã PIN: ••••••");
                action.setText("Xem PIN");
            }
        };
        timeout.setOnFinished(e -> hide.run());
        action.sceneProperty().addListener((o, old, scene) -> {
            if (scene == null && timeout.getStatus() == javafx.animation.Animation.Status.RUNNING) hide.run();
        });
        action.visibleProperty().addListener((o, old, visible) -> {
            if (!visible && timeout.getStatus() == javafx.animation.Animation.Status.RUNNING) hide.run();
        });
        action.setOnAction(e -> {
            if ("Tạo PIN".equals(action.getText())) {
                resetRow(manager, code, action, value, has);
                return;
            }
            if (timeout.getStatus() == javafx.animation.Animation.Status.RUNNING) {
                hide.run();
                return;
            }
            action.setDisable(true);
            manager.sfuSession().viewRoomPin(code).whenComplete((pin, error) -> Platform.runLater(() -> {
                action.setDisable(false);
                if (action.getScene() == null || !action.isVisible()) return;
                if (error != null) {
                    if (scheduledStart != null && scheduledStart.isAfter(Instant.now())
                            && error instanceof SignalException signal && "PIN_UNAVAILABLE".equals(signal.code())) {
                        resetRow(manager, code, action, value, has);
                    } else if (action.getScene().getRoot() instanceof javafx.scene.layout.Pane root) {
                        ToastLayer.on(root).error(SceneManager.connectionError(error));
                    }
                    return;
                }
                if (pin.isEmpty()) {
                    has[0] = false;
                    value.setText("Không có mã PIN");
                    action.setVisible(false);
                    action.setManaged(false);
                } else {
                    has[0] = true;
                    value.setText("Mã PIN: " + pin);
                    action.setText("Ẩn");
                    timeout.playFromStart();
                }
            }));
        });
        var row = Ui.row(10, IconButton.icon("padlock"), value, Ui.spacer(), action);
        row.getStyleClass().addAll("meeting-details-time", "meeting-details-pin");
        return row;
    }

    private static void resetRow(SceneManager manager, String code, Button action,
                                 javafx.scene.control.Label value, boolean[] has) {
        var dialog = new Dialog<ButtonType>();
        dialog.initOwner(action.getScene().getWindow());
        dialog.setTitle("Tạo PIN mới");
        dialog.setContentText("Tạo PIN 6 chữ số cho lịch này? Hãy gửi mã mới cho khách.");
        var save = new ButtonType("Tạo PIN", ButtonBar.ButtonData.OK_DONE);
        dialog.getDialogPane().getButtonTypes().addAll(new ButtonType("Hủy", ButtonBar.ButtonData.CANCEL_CLOSE), save);
        Ui.style(dialog);
        dialog.showAndWait().filter(save::equals).ifPresent(ignored -> {
            if (action.getScene() == null) return;
            action.setDisable(true);
            manager.sfuSession().resetSchedulePin(code).whenComplete((ok, failure) -> Platform.runLater(() -> {
                action.setDisable(false);
                if (action.getScene() == null || !action.isVisible()) return;
                if (failure == null) {
                    has[0] = true;
                    value.getStyleClass().remove("muted");
                    if (!value.getStyleClass().contains("strong")) value.getStyleClass().add("strong");
                    action.setText("Xem PIN");
                    manager.invalidateSchedule();
                    action.fire();
                } else if (action.getScene().getRoot() instanceof javafx.scene.layout.Pane root) {
                    ToastLayer.on(root).error(SceneManager.connectionError(failure));
                }
            }));
        });
    }

    public static Button button(SceneManager manager, String code, Instant scheduledStart, boolean hasPin) {
        boolean create = !hasPin && scheduledStart != null && scheduledStart.isAfter(Instant.now());
        var button = new Button(create ? "Tạo PIN" : hasPin ? "Xem PIN" : "Không có PIN");
        if (!hasPin && !create) button.setDisable(true);
        button.getStyleClass().add("secondary");
        var timeout = new PauseTransition(Duration.seconds(15));
        Runnable hide = () -> {
            timeout.stop();
            button.setText("Xem PIN");
        };
        timeout.setOnFinished(e -> hide.run());
        button.sceneProperty().addListener((o, old, scene) -> {
            if (scene == null && timeout.getStatus() == javafx.animation.Animation.Status.RUNNING) hide.run();
        });
        button.visibleProperty().addListener((o, old, visible) -> {
            if (!visible && timeout.getStatus() == javafx.animation.Animation.Status.RUNNING) hide.run();
        });
        button.setOnAction(e -> {
            if ("Tạo PIN".equals(button.getText())) {
                reset(manager, code, button);
                return;
            }
            if (timeout.getStatus() == javafx.animation.Animation.Status.RUNNING) {
                hide.run();
                return;
            }
            button.setDisable(true);
            manager.sfuSession().viewRoomPin(code).whenComplete((pin, error) -> Platform.runLater(() -> {
                button.setDisable(false);
                if (button.getScene() == null || !button.isVisible()) return;
                if (error != null) {
                    if (scheduledStart != null && scheduledStart.isAfter(Instant.now())
                            && error instanceof SignalException signal && "PIN_UNAVAILABLE".equals(signal.code())) {
                        reset(manager, code, button);
                    } else if (button.getScene().getRoot() instanceof javafx.scene.layout.Pane root) {
                        ToastLayer.on(root).error(SceneManager.connectionError(error));
                    }
                    return;
                }
                button.setText(pin.isEmpty() ? "Phòng không có PIN" : "PIN: " + pin + "  ·  Ẩn");
                timeout.playFromStart();
            }));
        });
        return button;
    }

    private static void reset(SceneManager manager, String code, Button button) {
        var dialog = new Dialog<ButtonType>();
        dialog.initOwner(button.getScene().getWindow());
        dialog.setTitle("Tạo PIN mới");
        dialog.setContentText("Tạo PIN 6 chữ số cho lịch này? Hãy gửi mã mới cho khách.");
        var save = new ButtonType("Tạo PIN", ButtonBar.ButtonData.OK_DONE);
        dialog.getDialogPane().getButtonTypes().addAll(new ButtonType("Hủy", ButtonBar.ButtonData.CANCEL_CLOSE), save);
        Ui.style(dialog);
        dialog.showAndWait().filter(save::equals).ifPresent(action -> {
            if (button.getScene() == null) return;
            button.setDisable(true);
            manager.sfuSession().resetSchedulePin(code).whenComplete((ignored, failure) -> Platform.runLater(() -> {
                button.setDisable(false);
                if (button.getScene() == null || !button.isVisible()) return;
                if (failure == null) {
                    button.setText("Xem PIN");
                    manager.invalidateSchedule();
                    button.fire();
                }
                else if (button.getScene().getRoot() instanceof javafx.scene.layout.Pane root)
                    ToastLayer.on(root).error(SceneManager.connectionError(failure));
            }));
        });
    }
}
