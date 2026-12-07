package client.UI.components;

import javafx.geometry.Pos;
import javafx.scene.layout.*;

public final class ControlBar extends HBox {
    public final IconButton mic, camera, share, chat, users;
    private IconButton settings, leave;
    private Runnable deviceSettings;
    private Runnable audioSettings, cameraSettings;
    private IconButton audioPicker, cameraPicker;
    private HBox audioGroup, cameraGroup;
    private boolean micOn, cameraOn;
    private boolean compact;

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
        deviceSettings = onSettings;
        settings = add("settings", "Cài đặt", onSettings);
        settings.setId("meeting-settings");
        leave = add("phone", "Rời phòng", onLeave);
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
        if (compact) {
            IconButton button = new IconButton(icon, text);
            button.setOnAction(e -> action.run());
            getChildren().add(getChildren().indexOf(settings), button);
            return button;
        }
        int index = getChildren().size();
        IconButton button = add(icon, text, action);
        javafx.scene.Node item = getChildren().remove(index);
        getChildren().add(Math.max(0, index - 1), item);
        return button;
    }

    /** Retains the existing callbacks and state bindings in an icon-only capsule. */
    public void compact() {
        if (compact) return;
        compact = true;
        for (var button : new IconButton[] {mic, camera, share, chat, users, settings, leave}) {
            if (button.getParent() instanceof Pane parent) parent.getChildren().remove(button);
        }
        getChildren().clear();
        getStyleClass().add("meeting-controls");
        setSpacing(8);
        settings.setIcon("more");
        audioGroup = deviceGroup(mic, "Tùy chỉnh mic và loa", "meeting-audio-devices");
        cameraGroup = deviceGroup(camera, "Tùy chỉnh camera", "meeting-camera-devices");
        audioPicker = (IconButton) audioGroup.getChildren().getFirst();
        cameraPicker = (IconButton) cameraGroup.getChildren().getFirst();
        getChildren().addAll(audioGroup, cameraGroup, share, settings, leave);
        mic(micOn);
        camera(cameraOn);
    }

    private HBox deviceGroup(IconButton button, String label, String id) {
        var choose = new IconButton("chevron-up", label);
        choose.setId(id);
        choose.getStyleClass().add("meeting-device-picker");
        choose.setOnAction(e -> {
            Runnable action = button == mic ? audioSettings : cameraSettings;
            (action == null ? deviceSettings : action).run();
        });
        var group = new HBox(choose, button);
        group.getStyleClass().add("meeting-device-group");
        return group;
    }

    public void mic(boolean on) {
        micOn = on;
        mic.setIcon(on ? "mic" : "mic-off");
        mic.active(on);
        mic.setAccessibleText(on ? "Tắt micro" : "Bật micro");
        mic.getTooltip().setText(mic.getAccessibleText());
        if (audioGroup != null) audioGroup.pseudoClassStateChanged(javafx.css.PseudoClass.getPseudoClass("muted"), !on);
    }

    public void settingsActive(boolean active) { settings.active(active); }

    public void camera(boolean on) {
        cameraOn = on;
        camera.setIcon(on ? "camera" : "camera-off");
        camera.active(on);
        camera.setAccessibleText(on ? "Tắt camera" : "Bật camera");
        camera.getTooltip().setText(camera.getAccessibleText());
        if (cameraGroup != null) cameraGroup.pseudoClassStateChanged(javafx.css.PseudoClass.getPseudoClass("muted"), !on);
    }

    public void deviceActions(Runnable audio, Runnable camera) {
        audioSettings = audio;
        cameraSettings = camera;
    }

    public IconButton devicePicker(boolean audio) { return audio ? audioPicker : cameraPicker; }

    public void deviceMenuOpen(boolean audio, boolean open) {
        var picker = devicePicker(audio);
        if (picker == null) return;
        picker.setIcon(open ? "chevron-down" : "chevron-up");
        picker.active(open);
        picker.setAccessibleText((open ? "Đóng" : "Mở") + (audio ? " tùy chỉnh mic và loa" : " tùy chỉnh camera"));
    }
}
