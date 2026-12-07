package client.UI.dialogs;

import client.UI.ThemeManager;
import client.UI.components.*;
import client.media.VideoCallController;
import common.meeting.RoomResponse;
import javafx.application.Platform;
import javafx.beans.binding.Bindings;
import javafx.geometry.Pos;
import javafx.scene.control.*;
import javafx.scene.layout.*;
import javafx.scene.paint.Color;
import javafx.stage.*;

import java.util.concurrent.CompletableFuture;
import java.util.function.BiFunction;

/** In-meeting settings backed by the current call's device owners and confirmed room state. */
public final class CameraSettingsDialog extends Dialog<Void> {
    private final VBox management = new VBox(12);
    private final CheckBox locked = new CheckBox(), approval = new CheckBox();
    private final Label managementError = Ui.label("", "error-text");
    private RoomResponse confirmed;
    private boolean host, updating, hidden;

    public CameraSettingsDialog(Window owner, VideoCallController video) {
        this(owner, video, null, false, null);
    }

    public CameraSettingsDialog(Window owner, VideoCallController video, RoomResponse state,
            boolean host, BiFunction<Boolean, Boolean, CompletableFuture<RoomResponse>> change) {
        if (owner != null) initOwner(owner);
        initStyle(StageStyle.TRANSPARENT);
        setTitle("Cài đặt cuộc họp");
        Ui.style(this);
        var pane = getDialogPane();
        pane.setId("meeting-settings-dialog");
        pane.getStyleClass().add("meeting-settings-dialog");
        pane.getStylesheets().add(getClass().getResource("/styles/meeting-settings.css").toExternalForm());
        pane.setMinWidth(360);
        pane.setPrefWidth(620);
        pane.setMaxWidth(620);

        var close = new IconButton("close", "Đóng cài đặt");
        close.setId("close-meeting-settings");
        close.setOnAction(e -> close());
        var header = Ui.row(16,
                Ui.column(4, Ui.label("Cài đặt cuộc họp", "settings-title"),
                        Ui.label("Thiết bị, giao diện và phòng họp", "settings-subtitle")),
                Ui.spacer(), close);
        header.setAlignment(Pos.TOP_LEFT);
        header.getStyleClass().add("settings-header");

        locked.setId("room-locked");
        locked.setAccessibleText("Khóa phòng");
        approval.setId("room-approval");
        approval.setAccessibleText("Duyệt thành viên trước khi vào");
        management.setId("room-settings-section");
        managementError.visibleProperty().bind(managementError.textProperty().isNotEmpty());
        managementError.managedProperty().bind(managementError.visibleProperty());
        var hostBadge = Ui.label("Host", "settings-host-badge");
        var managementTitle = Ui.row(12, Ui.label("Quản lý phòng", "settings-section-title"), Ui.spacer(), hostBadge);
        var options = Ui.column(12,
                settingRow("Khóa phòng", "Ngăn thành viên mới tham gia bằng mã phòng", locked),
                new Separator(),
                settingRow("Duyệt thành viên trước khi vào", "Yêu cầu Host chấp nhận từ tab Chờ duyệt", approval));
        options.getStyleClass().add("settings-room-options");
        management.getChildren().addAll(managementTitle, options, managementError, new Separator());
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
        var cameraSection = Ui.column(12, cameraHeader, camera);
        var appearance = Ui.row(16,
                Ui.column(4, Ui.label("Giao diện", "settings-section-title"),
                        Ui.label("Chế độ hiển thị phòng họp", "settings-subtitle")),
                Ui.spacer(), ThemeManager.selector());
        var content = Ui.column(20, management, audio, new Separator(), cameraSection, new Separator(), appearance);
        content.getStyleClass().add("settings-body");
        content.setMinWidth(0);
        var scroll = Ui.scroll(content);
        scroll.setMinWidth(0);
        scroll.setMinHeight(160);
        scroll.setPrefViewportHeight(owner == null ? 600 : Math.max(200, Math.min(600, owner.getHeight() - 230)));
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
            pane.getScene().setFill(Color.TRANSPARENT);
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

    private HBox settingRow(String title, String description, CheckBox control) {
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
        managementError.setText("");
        change.apply(lock, requireApproval).whenComplete((state, failure) -> Platform.runLater(() -> {
            if (hidden) return;
            updating = false;
            if (failure == null && state != null && state.success() && state.room() != null) roomState(state, host);
            else {
                roomState(confirmed, host);
                managementError.setText(failure != null ? client.UI.SceneManager.connectionError(failure)
                        : state != null ? state.message() : "Không lưu được cài đặt phòng.");
            }
        }));
    }
}
