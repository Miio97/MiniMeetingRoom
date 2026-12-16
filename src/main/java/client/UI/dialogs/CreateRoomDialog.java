package client.UI.dialogs;

import client.UI.components.ToastLayer;

import client.UI.SceneManager;
import client.UI.components.Ui;

import common.room.RoomInfo;
import common.room.RoomValidation;

import javafx.event.ActionEvent;
import javafx.scene.control.*;
import javafx.scene.layout.VBox;

/** Chỉ đóng thành công sau khi server tạo phòng và thêm chủ phòng. */
public final class CreateRoomDialog extends LobbyDialog<RoomInfo> {

    public CreateRoomDialog(SceneManager manager) {
        super(manager, "Tạo phòng mới", 520);
        TextField name = new TextField();
        name.setPromptText("Ví dụ: Họp nhóm sản phẩm");
        name.setId("room-name");
        PasswordField pin = new PasswordField();
        pin.setPromptText("PIN gồm 4–6 chữ số");
        pin.setId("room-pin");
        ToggleButton protect = new ToggleButton("Yêu cầu PIN", client.UI.components.IconButton.icon("padlock"));
        protect.setMaxWidth(Double.MAX_VALUE);
        protect.setSelected(!manager.usesSignalingRooms());
        protect.setDisable(!manager.usesSignalingRooms());
        var pinField = Ui.field("PIN", pin);
        pinField.visibleProperty().bind(protect.selectedProperty());
        pinField.managedProperty().bind(pinField.visibleProperty());
        resizeOnVisibility(pinField);
        var emails = new TextArea();
        emails.setPromptText("Mời qua email (tùy chọn)");
        emails.setPrefRowCount(1);
        emails.setPrefHeight(42);
        var invitation = Ui.column(5, emails, Ui.label("Tối đa 100 email, cách nhau bằng dấu phẩy hoặc xuống dòng.", "caption"));
        invitation.setVisible(manager.usesSignalingRooms());
        invitation.setManaged(invitation.isVisible());
        var capacity = new ComboBox<Integer>();
        int maximum = manager.maxRoomCapacity();
        for (int i = RoomValidation.MIN_CAPACITY; i <= maximum; i++) capacity.getItems().add(i);
        capacity.setValue(Math.min(maximum, RoomValidation.DEFAULT_CAPACITY));
        capacity.setConverter(new javafx.util.StringConverter<>() {
            public String toString(Integer value) { return value == null ? "" : value + " người"; }
            public Integer fromString(String value) { return capacity.getValue(); }
        });
        var types = new RoomTypePicker(false);
        types.setVisible(manager.usesSignalingRooms());
        types.setManaged(types.isVisible());
        types.valueProperty().addListener((obs, old, type) -> {
            boolean pair = type == common.meeting.RoomType.PERSONAL;
            capacity.setDisable(pair);
            if (pair) capacity.setValue(2);
            else if (old == common.meeting.RoomType.PERSONAL)
                capacity.setValue(Math.min(manager.maxRoomCapacity(), RoomValidation.DEFAULT_CAPACITY));
        });
        capacity.setId("room-capacity");
        capacity.setEditable(false);
        capacity.setMaxWidth(Double.MAX_VALUE);
        capacity.setAccessibleText("Số người tối đa trong phòng");
        Label error = Ui.label("", "error-text");
        error.setWrapText(true);
        error.setId("create-room-error");
        var limitField = Ui.field("Số người tối đa (bao gồm chủ phòng)", capacity);
        javafx.scene.layout.HBox.setHgrow(limitField, javafx.scene.layout.Priority.ALWAYS);
        var security = Ui.field("Bảo mật", protect);
        security.setMinWidth(150);
        Button cancel = cancelButton("Hủy");
        Button submit = Ui.button("Tạo phòng", "primary", () -> {});
        submit.setDefaultButton(true);
        submit.setMinWidth(Button.USE_PREF_SIZE);
        submit.setId("create-room-submit");
        var actions = Ui.row(10, Ui.label("Mã phòng được máy chủ tạo tự động.", "caption"),
                Ui.spacer(), cancel, submit);
        VBox content = Ui.column(15, Ui.label(getTitle(), "subtitle"), Ui.field("Tên phòng", name),
                invitation, Ui.row(12, limitField, security), pinField, types, error, actions);
        error.managedProperty().bind(error.textProperty().isNotEmpty());
        resizeOnVisibility(error);
        getDialogPane().setContent(content);
        submit.addEventFilter(
                ActionEvent.ACTION,
                event -> {
                    event.consume();
                    if (pending) return;
                    String validation = RoomValidation.nameError(name.getText());
                    if (validation == null && protect.isSelected()) validation = RoomValidation.pinError(pin.getText());
                    if (validation == null)
                        validation = RoomValidation.capacityError(capacity.getValue());
                    if (validation != null) {
                        error.setText(validation);
                        return;
                    }
                    String roomName = name.getText();
                    String roomPin = protect.isSelected() ? pin.getText() : "";
                    int limit = capacity.getValue();
                    pending = true;
                    content.setDisable(true);
                    submit.setDisable(true);
                    cancel.setDisable(true);
                    submit.setText("Đang tạo…");
                    error.setText("");
                    manager.requestCreateRoom(
                            roomName,
                            roomPin,
                            limit,
                            false, types.code(),
                            room -> {
                                pending = false;
                                content.setDisable(false);
                                submit.setDisable(false);
                                cancel.setDisable(false);
                                submit.setText("Tạo phòng");
                                pin.clear();
                                if (!emails.getText().isBlank())
                                    client.UI.components.InboxView.invite(manager, emails.getText());
                                setResult(room);
                                close();
                            },
                            cause -> {
                                pending = false;
                                content.setDisable(false);
                                submit.setDisable(false);
                                cancel.setDisable(false);
                                submit.setText("Tạo phòng");
                                ToastLayer.on(getDialogPane()).error(SceneManager.connectionError(cause));
                            });
                });
        setOnHidden(event -> pin.clear());
    }
}
