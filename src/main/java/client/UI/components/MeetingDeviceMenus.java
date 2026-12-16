package client.UI.components;

import client.UI.ThemeManager;
import client.media.VideoCallController;
import javafx.beans.value.ChangeListener;
import javafx.geometry.Insets;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import javafx.stage.Popup;
import javafx.stage.Screen;
import javafx.stage.Window;

/** One dismissible device popover at a time, anchored above its footer split button. */
public final class MeetingDeviceMenus implements AutoCloseable {
    private final ControlBar controls;
    private final VideoCallController video;
    private final String self;
    private final Runnable settings;
    private Popup popup;
    private Window owner;
    private boolean closed;
    private final ChangeListener<Number> ownerMoved = (o, a, b) -> hide();

    public MeetingDeviceMenus(ControlBar controls, VideoCallController video, String self, Runnable settings) {
        this.controls = controls; this.video = video; this.self = self; this.settings = settings;
        controls.deviceActions(() -> toggle(true), () -> toggle(false));
    }

    private void toggle(boolean audio) {
        if (closed) return;
        var anchor = controls.devicePicker(audio);
        // show(anchor, ...) leaves anchor clicks to this toggle handler.
        if (popup != null && popup.isShowing() && Boolean.valueOf(audio).equals(popup.getUserData())) {
            hide(); return;
        }
        hide();
        if (anchor.getScene() == null || anchor.isDisabled()) return;
        var bounds = anchor.localToScreen(anchor.getBoundsInLocal());
        if (bounds == null) return;
        Runnable advanced = () -> { hide(); settings.run(); };
        VBox content;
        Runnable dispose;
        if (audio) {
            var view = new AudioControls(video.audio());
            view.usePopoverLayout(advanced);
            content = view; dispose = view::dispose;
        } else {
            var view = new CameraControls(video, false);
            view.usePopoverLayout(self, advanced);
            content = view; dispose = view::dispose;
        }
        content.setId(audio ? "meeting-audio-popover" : "meeting-camera-popover");
        content.getStyleClass().add("meeting-device-popover");
        content.setPrefWidth(audio ? 340 : 300);
        content.setMinWidth(VBox.USE_PREF_SIZE); content.setMaxWidth(VBox.USE_PREF_SIZE);
        var surface = new StackPane(content);
        surface.getStyleClass().addAll("root", "meeting-screen", "room-theme", "device-menu-surface");
        surface.setPadding(new Insets(12));
        surface.getStylesheets().addAll(getClass().getResource("/styles/app.css").toExternalForm(),
                getClass().getResource("/styles/meeting.css").toExternalForm());
        ThemeManager.attach(surface);
        var current = new Popup();
        // Keep the gap above the toolbar even when CSS or a device list changes the height.
        current.setAnchorLocation(Popup.AnchorLocation.WINDOW_BOTTOM_LEFT);
        current.setUserData(audio);
        current.getContent().add(surface);
        current.setAutoHide(true); current.setHideOnEscape(true);
        current.setConsumeAutoHidingEvents(false);
        current.setOnHidden(e -> {
            controls.deviceMenuOpen(audio, false);
            dispose.run();
            if (popup == current) { detachOwner(); popup = null; }
        });
        popup = current;
        owner = anchor.getScene().getWindow();
        owner.xProperty().addListener(ownerMoved); owner.yProperty().addListener(ownerMoved);
        owner.widthProperty().addListener(ownerMoved); owner.heightProperty().addListener(ownerMoved);
        surface.applyCss();
        double width = content.getPrefWidth() + 24;
        var screens = Screen.getScreensForRectangle(bounds.getMinX(), bounds.getMinY(), 1, 1);
        var screen = (screens.isEmpty() ? Screen.getPrimary() : screens.getFirst()).getVisualBounds();
        double x = Math.max(screen.getMinX(), Math.min(bounds.getMinX() - 12, screen.getMaxX() - width));
        current.show(anchor, x, bounds.getMinY() - 4);
        controls.deviceMenuOpen(audio, true);
        content.requestFocus();
    }

    public void hide() { if (popup != null) popup.hide(); }

    private void detachOwner() {
        if (owner == null) return;
        owner.xProperty().removeListener(ownerMoved); owner.yProperty().removeListener(ownerMoved);
        owner.widthProperty().removeListener(ownerMoved); owner.heightProperty().removeListener(ownerMoved);
        owner = null;
    }

    @Override public void close() { closed = true; hide(); detachOwner(); }
}
