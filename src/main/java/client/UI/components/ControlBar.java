package client.UI.components;

import javafx.geometry.Pos;
import javafx.scene.layout.*;

public final class ControlBar extends HBox {
    public final IconButton mic, camera, share, chat, users;

    public ControlBar(
            boolean micOn,
            boolean cameraOn,
            Runnable onMic,
            Runnable onCamera,
            Runnable onShare,
            Runnable onChat,
            Runnable onUsers,
            Runnable onSettings,
            Runnable onLeave) {
        super(12);
        setAlignment(Pos.CENTER);
        getStyleClass().add("control-bar");
        setMaxWidth(USE_PREF_SIZE);
        mic = add("mic", "Mic", onMic);
        camera = add("camera", "Camera", onCamera);
        camera.setId("meeting-camera");
        mic.setId("meeting-mic");
        Region divider = new Region();
        divider.getStyleClass().add("control-divider");
        getChildren().add(divider);
        share = add("share", "Chia sẻ", onShare);
        share.setId("meeting-share");
        chat = add("chat", "Chat", onChat);
        users = add("users", "Thành viên", onUsers);
        add("settings", "Cài đặt", onSettings).setId("meeting-settings");
        IconButton leave = add("phone", "Rời phòng", onLeave);
        leave.setId("leave-meeting");
        leave.getStyleClass().add("danger-icon");
        mic(micOn);
        camera(cameraOn);
    }

    private IconButton add(String icon, String text, Runnable action) {
        IconButton b = new IconButton(icon, text);
        b.setOnAction(e -> action.run());
        VBox item = Ui.column(6, b, Ui.label(text, "control-label"));
        item.setAlignment(Pos.CENTER);
        getChildren().add(item);
        return b;
    }

    public IconButton addExtra(String icon, String text, Runnable action) {
        int index = getChildren().size();
        IconButton button = add(icon, text, action);
        javafx.scene.Node item = getChildren().remove(index);
        getChildren().add(Math.max(0, index - 1), item);
        return button;
    }

    public void mic(boolean on) {
        mic.setIcon(on ? "mic" : "mic-off");
        mic.active(on);
    }

    public void camera(boolean on) {
        camera.setIcon(on ? "camera" : "camera-off");
        camera.active(on);
    }
}
