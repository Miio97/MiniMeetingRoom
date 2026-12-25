package client.UI.dialogs;

import client.UI.ThemeManager;
import client.UI.components.Ui;
import client.UI.model.LegacyDeviceOptions;

import javafx.scene.control.*;
import javafx.scene.layout.VBox;
import javafx.stage.Window;

public final class DeviceSettingsDialog extends Dialog<Void> {
    public DeviceSettingsDialog(Window owner, VBox details) {
        this(owner);
        var content = (VBox) getDialogPane().getContent();
        content.getChildren().addFirst(details);
        var scroll = Ui.scroll(content);
        scroll.setPrefViewportHeight(Math.min(560, Math.max(200, owner.getHeight() - 210)));
        getDialogPane().setContent(scroll);
    }

    public DeviceSettingsDialog(Window owner) {
        this(owner, null, null, null, null);
    }

    public DeviceSettingsDialog(
            Window owner,
            common.meeting.RoomView room,
            java.util.function.Consumer<Boolean> lock,
            java.util.function.Consumer<Boolean> approval,
            Runnable end) {
        initOwner(owner);
        setTitle("Cài đặt");
        setHeaderText("Tùy chỉnh trải nghiệm");
        Ui.style(this);
        Slider volume = new Slider(0, 100, 75);
        Label level = Ui.label("75%", "accent-text");
        level.textProperty().bind(volume.valueProperty().asString("%.0f%%"));
        var noise = new Ui.SwitchRow("Khử tiếng ồn (mô phỏng)", true);
        VBox appearance =
                Ui.column(
                        8,
                        Ui.label("Giao diện", "subtitle"),
                        Ui.row(
                                12,
                                Ui.label("Chế độ hiển thị", "field-label"),
                                Ui.spacer(),
                                ThemeManager.selector()));
        VBox content =
                Ui.column(
                        16,
                        appearance,
                        new Separator(),
                        Ui.label("Âm thanh & hình ảnh", "subtitle"),
                        Ui.field("Camera", Ui.devices(LegacyDeviceOptions.cameras())),
                        Ui.field("Microphone", Ui.devices(LegacyDeviceOptions.microphones())),
                        Ui.field("Loa", Ui.devices(LegacyDeviceOptions.speakers())),
                        Ui.row(12, Ui.label("Âm lượng", "field-label"), Ui.spacer(), level),
                        volume,
                        noise,
                        Ui.label(
                                "Thiết bị giả lập, chưa truy cập camera hay microphone.",
                                "caption"));
        if (room != null) {
            var lockRow = new Ui.SwitchRow("Khóa phòng", room.locked());
            var locked = lockRow.toggle;
            locked.setOnAction(event -> lock.accept(locked.isSelected()));
            var approvalRow = new Ui.SwitchRow("Duyệt thành viên trước khi vào", room.approval());
            var required = approvalRow.toggle;
            required.setOnAction(event -> approval.accept(required.isSelected()));
            content.getChildren()
                    .addAll(
                            new Separator(),
                            Ui.label("Quản lý phòng", "subtitle"),
                            lockRow,
                            approvalRow);
        }
        content.setPrefWidth(420);
        getDialogPane().setContent(content);
        getDialogPane().getButtonTypes().add(ButtonType.CLOSE);
        ((Button) getDialogPane().lookupButton(ButtonType.CLOSE)).setText("Xong");
    }
}
