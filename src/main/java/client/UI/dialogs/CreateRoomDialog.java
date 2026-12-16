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
public final class CreateRoomDialog extends Dialog<RoomInfo> {
    private boolean pending;

    public CreateRoomDialog(SceneManager manager) {
        initOwner(manager.stage());
        setTitle("Tạo phòng mới");
        setHeaderText("Một không gian cho những ý tưởng mới");
        Ui.style(this);
        TextField name = new TextField();
        name.setPromptText("Ví dụ: Họp nhóm sản phẩm");
        name.setId("room-name");
        PasswordField pin = new PasswordField();
        pin.setPromptText("PIN gồm 4–6 chữ số");
        pin.setId("room-pin");
        CheckBox protect = new CheckBox("Yêu cầu PIN");
        protect.setSelected(!manager.usesSignalingRooms());
        protect.setDisable(!manager.usesSignalingRooms());
        var pinField = Ui.field("PIN", pin);
        pinField.visibleProperty().bind(protect.selectedProperty());
        pinField.managedProperty().bind(pinField.visibleProperty());
        var emails = client.UI.components.InboxView.emailField();
        emails.setVisible(manager.usesSignalingRooms());
        emails.setManaged(emails.isVisible());
        Spinner<Integer> capacity =
                new Spinner<>(
                        RoomValidation.MIN_CAPACITY,
                        manager.maxRoomCapacity(),
                        RoomValidation.DEFAULT_CAPACITY);
        var types = new RoomTypePicker();
        types.setVisible(manager.usesSignalingRooms());
        types.setManaged(types.isVisible());
        types.choice.valueProperty().addListener((obs, old, type) -> {
            boolean pair = type == common.meeting.RoomType.PERSONAL;
            capacity.setDisable(pair);
            if (pair) capacity.getValueFactory().setValue(2);
            else if (old == common.meeting.RoomType.PERSONAL)
                capacity.getValueFactory().setValue(Math.min(manager.maxRoomCapacity(), RoomValidation.DEFAULT_CAPACITY));
        });
        capacity.setId("room-capacity");
        capacity.setEditable(false);
        capacity.setMaxWidth(Double.MAX_VALUE);
        capacity.setAccessibleText("Số người tối đa trong phòng");
        Label error = Ui.label("", "error-text");
        error.setWrapText(true);
        error.setId("create-room-error");
        VBox content =
                Ui.column(
                        16,
                        Ui.field("Tên phòng", name),
                        types, protect, pinField, emails,
                        Ui.field("Số người tối đa (bao gồm chủ phòng)", capacity),
                        Ui.label("Mã phòng được máy chủ tạo tự động.", "caption"),
                        error);
        content.setPrefWidth(400);
        getDialogPane().setContent(content);
        ButtonType create = new ButtonType("Tạo phòng", ButtonBar.ButtonData.OK_DONE);
        getDialogPane().getButtonTypes().addAll(ButtonType.CANCEL, create);
        Button cancel = (Button) getDialogPane().lookupButton(ButtonType.CANCEL);
        cancel.setText("Hủy");
        Button submit = (Button) getDialogPane().lookupButton(create);
        submit.getStyleClass().add("primary");
        submit.setId("create-room-submit");
        setResultConverter(type -> null);
        setOnCloseRequest(
                event -> {
                    if (pending) event.consume();
                });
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
