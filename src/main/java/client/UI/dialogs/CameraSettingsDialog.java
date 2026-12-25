package client.UI.dialogs;

import client.UI.components.ToastLayer;

import client.UI.ThemeManager;
import client.UI.components.*;
import client.media.VideoCallController;
import common.meeting.RoomResponse;
import javafx.application.Platform;
import javafx.beans.binding.Bindings;
import javafx.geometry.Pos;
import javafx.scene.control.*;
import javafx.scene.layout.*;
import javafx.stage.*;

import java.util.concurrent.CompletableFuture;
import java.util.function.BiFunction;

/** In-meeting settings backed by the current call's device owners and confirmed room state. */
public final class CameraSettingsDialog extends Dialog<Void> {
    private final VBox management = new VBox(8);
    private final ToggleButton locked = Ui.switchButton("Khóa phòng", false);
    private final ToggleButton approval = Ui.switchButton("Duyệt thành viên trước khi vào", false);
    private RoomResponse confirmed;
    private boolean host, updating, hidden;

    public CameraSettingsDialog(Window owner, VideoCallController video) {
        this(owner, video, null, false, null);
    }

    public CameraSettingsDialog(Window owner, VideoCallController video, RoomResponse state,
            boolean host, BiFunction<Boolean, Boolean, CompletableFuture<RoomResponse>> change) {
        this(owner, video, state, host, change, null);
    }

    public CameraSettingsDialog(Window owner, VideoCallController video, RoomResponse state,
            boolean host, BiFunction<Boolean, Boolean, CompletableFuture<RoomResponse>> change, VBox details) {
        if (owner != null) initOwner(owner);
        setTitle("Cài đặt cuộc họp");
        var pane = getDialogPane();
        pane.setId("meeting-settings-dialog");
        pane.getStyleClass().add("meeting-settings-dialog");
        Ui.styleRoomDialog(this);
        pane.getStylesheets().add(getClass().getResource("/styles/meeting-settings.css").toExternalForm());
        pane.setMinWidth(360);
        pane.setPrefWidth(620);
        pane.setMaxWidth(620);

        var close = new IconButton("close", "Đóng cài đặt");
        close.setId("close-meeting-settings");
        close.setOnAction(e -> close());
        var header = Ui.row(8, Ui.label("Cài đặt cuộc họp", "settings-title"), Ui.spacer());
        if (details != null) header.getChildren().add(details);
        header.getChildren().add(close);
        header.setAlignment(Pos.CENTER_LEFT);
        header.getStyleClass().add("settings-header");

        locked.setId("room-locked");
        approval.setId("room-approval");
        management.setId("room-settings-section");
        var hostBadge = Ui.label("Host", "settings-host-badge");
        var managementTitle = Ui.row(12, Ui.label("Quản lý phòng", "settings-section-title"), Ui.spacer(), hostBadge);
        var options = Ui.column(8,
                settingRow("Khóa phòng", "Ngăn thành viên mới tham gia bằng mã phòng", locked),
                new Separator(),
                settingRow("Duyệt thành viên trước khi vào", "Yêu cầu Host chấp nhận từ tab Chờ duyệt", approval));
        options.getStyleClass().add("settings-room-options");
        management.getChildren().addAll(managementTitle, options);
        locked.setOnAction(e -> changeSettings(locked.isSelected(), null, change));
        approval.setOnAction(e -> changeSettings(null, approval.isSelected(), change));
        roomState(state, host);

        var audio = new AudioControls(video.audio());
        audio.useMeetingLayout();
        var camera = new CameraControls(video, false);
        camera.useMeetingLayout();
        var quality = Ui.label("", "settings-quality");
        quality.setId("adaptive-video-quality");
        quality.setWrapText(false);
        quality.textProperty().bind(Bindings.createStringBinding(
                () -> "Chất lượng tự động: " + video.qualityProperty().get().label, video.qualityProperty()));
        var cameraHeader = Ui.row(12, Ui.label("Camera", "settings-section-title"), Ui.spacer(), quality);
        var cameraSection = Ui.column(6, cameraHeader, camera);
        var appearance = Ui.row(16,
                Ui.column(4, Ui.label("Giao diện", "settings-section-title"),
                        Ui.label("Chế độ hiển thị phòng họp", "settings-subtitle")),
                Ui.spacer(), ThemeManager.selector());
        var content = Ui.column(10, management, audio, new Separator(), cameraSection, new Separator(), appearance);
        content.getStyleClass().add("settings-body");
        content.setMinWidth(0);
        // Measure wrapped descriptions at the dialog width, not the scroll pane's unconstrained width.
        var scroll = new ScrollPane(content) {
            @Override protected double computePrefHeight(double width) {
                double viewportWidth = width > 0 ? width : pane.getPrefWidth() - 2;
                return Math.ceil(content.prefHeight(viewportWidth)) + snappedTopInset() + snappedBottomInset();
            }
        };
        scroll.setFitToWidth(true);
        scroll.setMinWidth(0);
        scroll.setMinHeight(160);
        double available = owner == null ? 600 : Math.max(200, owner.getHeight() - 195);
        scroll.setMaxHeight(available);
        scroll.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
        var layout = new BorderPane(scroll);
        layout.setTop(header);
        pane.setContent(layout);
        pane.getButtonTypes().add(ButtonType.CLOSE);
        var done = (Button) pane.lookupButton(ButtonType.CLOSE);
        done.setId("meeting-settings-done");
        done.setText("Xong");
        done.getStyleClass().add("primary");
        setOnShown(e -> {
            var stage = (Stage) pane.getScene().getWindow();
            if (owner != null && owner.getWidth() > 0) {
                stage.setWidth(Math.min(620, Math.max(360, owner.getWidth() - 48)));
                if (owner.getHeight() > 300) stage.setHeight(Math.min(stage.getHeight(), owner.getHeight() - 48));
                stage.setX(owner.getX() + (owner.getWidth() - stage.getWidth()) / 2);
                stage.setY(owner.getY() + (owner.getHeight() - stage.getHeight()) / 2);
            }
        });
        setOnHidden(e -> {
            hidden = true;
            camera.dispose(); audio.dispose(); quality.textProperty().unbind();
        });
    }

    private HBox settingRow(String title, String description, ToggleButton control) {
        var text = Ui.column(4, Ui.label(title, "settings-option-title"), Ui.label(description, "settings-subtitle"));
        text.setMinWidth(0); HBox.setHgrow(text, Priority.ALWAYS);
        return Ui.row(16, text, control);
    }

    public void roomState(RoomResponse state, boolean host) {
        this.host = host;
        if (state != null && state.success() && state.room() != null) confirmed = state;
        management.setVisible(host && confirmed != null);
        management.setManaged(management.isVisible());
        management.setDisable(!host || updating);
        if (!updating && confirmed != null) {
            locked.setSelected(confirmed.room().locked());
            approval.setSelected(confirmed.room().approval());
        }
    }

    private void changeSettings(Boolean lock, Boolean requireApproval,
            BiFunction<Boolean, Boolean, CompletableFuture<RoomResponse>> change) {
        if (updating || !host || confirmed == null || change == null) {
            roomState(confirmed, host);
            return;
        }
        updating = true;
        management.setDisable(true);
        change.apply(lock, requireApproval).whenComplete((state, failure) -> Platform.runLater(() -> {
            if (hidden) return;
            updating = false;
            if (failure == null && state != null && state.success() && state.room() != null) roomState(state, host);
            else {
                roomState(confirmed, host);
                ToastLayer.on(getDialogPane()).error(failure != null ? client.UI.SceneManager.connectionError(failure)
                        : state != null ? state.message() : "Không lưu được cài đặt phòng.");
            }
        }));
    }
}
