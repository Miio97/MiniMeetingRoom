package client.UI;

import client.UI.components.*;
import client.media.*;
import javafx.application.Platform;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Scene;
import javafx.scene.control.*;
import javafx.scene.layout.*;
import javafx.stage.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class MeetingDeviceMenusTest {
    @TempDir Path temp;
    @BeforeAll static void toolkit() throws Exception { support.FxTestSupport.start(); }
    private static void fx(Runnable action) throws Exception {
        var task = new FutureTask<>(action, null); Platform.runLater(task); task.get(15, TimeUnit.SECONDS);
    }

    private final class Fixture implements AutoCloseable {
        final AtomicInteger signaling = new AtomicInteger(), discovery = new AtomicInteger(), settings = new AtomicInteger();
        final VideoCallController video = new VideoCallController((type, body, id) -> {
            signaling.incrementAndGet(); return CompletableFuture.failedFuture(new AssertionError("No media signaling expected"));
        }, () -> null, () -> "self", new CameraConsentStore(temp.resolve("camera.properties")),
                () -> { discovery.incrementAndGet(); return List.of(); }, true,
                new MicrophoneConsentStore(temp.resolve("microphone.properties")));
        final Stage stage = new Stage();
        final ControlBar controls = new ControlBar(false, false, () -> {}, () -> {}, () -> {},
                () -> {}, () -> {}, settings::incrementAndGet, () -> {});
        final MeetingToolbar footer;
        final MeetingDeviceMenus menus;
        final BorderPane root = new BorderPane();
        final StackPane workspace = new StackPane();
        Fixture() {
            controls.compact();
            controls.addExtra("smile", "Cảm xúc", () -> {});
            controls.addExtra("hand", "Giơ tay", () -> {});
            var error = new Label(); error.setManaged(false);
            footer = new MeetingToolbar(controls, error, new IconButton("pen", "Bảng trắng"), new IconButton("file", "Tài liệu"));
            root.getStyleClass().add("meeting-screen"); root.setBottom(footer); root.setCenter(workspace);
            workspace.getChildren().add(footer.revealControl());
            StackPane.setAlignment(footer.revealControl(), Pos.BOTTOM_RIGHT);
            StackPane.setMargin(footer.revealControl(), new Insets(12, 24, 12, 24));
            var scene = new Scene(root, 1100, 720);
            scene.getStylesheets().addAll(getClass().getResource("/styles/app.css").toExternalForm(),
                    getClass().getResource("/styles/meeting.css").toExternalForm());
            ThemeManager.attach(root); stage.setScene(scene); stage.show(); root.applyCss(); root.layout();
            menus = new MeetingDeviceMenus(controls, video, "self", settings::incrementAndGet);
            footer.visibleProperty().addListener((o, a, b) -> { if (!b) menus.hide(); });
        }
        Popup popup(String id) {
            return Window.getWindows().stream().filter(w -> w instanceof Popup && w.isShowing()
                    && w.getScene().getRoot().lookup("#" + id) != null).map(w -> (Popup) w).findFirst().orElseThrow();
        }
        @Override public void close() { menus.close(); stage.close(); video.close(); }
    }

    @Test void separateMenusKeepMediaOffAndDismissOnToggleResizeAndToolbarHide() throws Exception {
        var ref = new Fixture[1];
        try {
            fx(() -> {
                var f = new Fixture(); ref[0] = f;
                f.controls.devicePicker(true).fire();
                var audio = f.popup("meeting-audio-popover");
                assertNotNull(audio.getScene().getRoot().lookup("#audio-input-device"));
                assertNotNull(audio.getScene().getRoot().lookup("#audio-output-device"));
                assertNotNull(audio.getScene().getRoot().lookup("#meeting-test-speaker"));
                assertNull(audio.getScene().getRoot().lookup("#video-camera-device"));
                f.controls.devicePicker(true).fire(); assertFalse(audio.isShowing());
                f.controls.devicePicker(true).fire(); audio = f.popup("meeting-audio-popover");
                f.controls.devicePicker(false).fire(); assertFalse(audio.isShowing());
                var camera = f.popup("meeting-camera-popover");
                assertNotNull(camera.getScene().getRoot().lookup("#video-camera-device"));
                assertNull(camera.getScene().getRoot().lookup("#audio-input-device"));
                assertEquals("Camera đang tắt", ((Label) camera.getScene().getRoot().lookup("#meeting-camera-preview-state")).getText());
                f.stage.setWidth(f.stage.getWidth() - 10); assertFalse(camera.isShowing());
                f.controls.devicePicker(true).fire(); audio = f.popup("meeting-audio-popover");
                ((Button) f.root.lookup("#toggle-meeting-toolbar")).fire();
                assertFalse(audio.isShowing()); assertFalse(f.footer.isManaged());
                f.root.applyCss(); f.root.layout();
                var reveal = f.footer.revealControl().localToScene(f.footer.revealControl().getLayoutBounds());
                assertEquals(f.root.getWidth() - 24, reveal.getMaxX(), 1);
                assertEquals(f.root.getHeight() - 12, reveal.getMaxY(), 1);
                support.FxTestSupport.snapshot(f.root, "target/meeting-controls-hidden.png");
                f.footer.revealControl().fire();
                assertTrue(f.footer.isManaged());
            });
            fx(() -> {
                var f = ref[0];
                assertFalse(f.video.cameraRequestedProperty().get()); assertFalse(f.video.audio().requestedProperty().get());
                assertEquals(0, f.signaling.get()); assertEquals(0, f.discovery.get()); assertEquals(0, f.settings.get());
            });
        } finally { fx(() -> { if (ref[0] != null) ref[0].close(); }); }
    }

    @Test void popoversSitAboveTheirButtonsAndAdvancedSettingsCloseThem() throws Exception {
        var ref = new Fixture[1];
        try {
            fx(() -> { ThemeManager.setLight(true); ref[0] = new Fixture(); ref[0].controls.devicePicker(true).fire(); });
            fx(() -> {
                var f = ref[0]; var audio = f.popup("meeting-audio-popover");
                var bounds = f.controls.devicePicker(true).localToScreen(f.controls.devicePicker(true).getBoundsInLocal());
                assertTrue(audio.getY() + audio.getHeight() <= bounds.getMinY() + 2, "Audio menu should be above the footer");
                support.FxTestSupport.snapshot(audio.getScene().getRoot(), "target/meeting-audio-popover-light.png");
                ThemeManager.setLight(false); audio.getScene().getRoot().applyCss();
                support.FxTestSupport.snapshot(audio.getScene().getRoot(), "target/meeting-audio-popover-dark.png");
                ((Button) audio.getScene().getRoot().lookup("#meeting-audio-settings")).fire();
                assertFalse(audio.isShowing()); assertEquals(1, f.settings.get());
                f.controls.devicePicker(false).fire();
            });
            fx(() -> {
                var f = ref[0]; var camera = f.popup("meeting-camera-popover");
                support.FxTestSupport.snapshot(camera.getScene().getRoot(), "target/meeting-camera-popover-dark.png");
                ThemeManager.setLight(true); camera.getScene().getRoot().applyCss();
                support.FxTestSupport.snapshot(camera.getScene().getRoot(), "target/meeting-camera-popover-light.png");
                ((Button) camera.getScene().getRoot().lookup("#meeting-video-settings")).fire();
                assertFalse(camera.isShowing()); assertEquals(2, f.settings.get());
            });
        } finally { fx(() -> { if (ref[0] != null) ref[0].close(); ThemeManager.setLight(true); }); }
    }
}
