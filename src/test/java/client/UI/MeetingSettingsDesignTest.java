package client.UI;

import client.UI.dialogs.CameraSettingsDialog;
import client.media.*;
import common.meeting.*;
import javafx.application.Platform;
import javafx.scene.Scene;
import javafx.scene.control.*;
import javafx.scene.layout.*;
import javafx.stage.Stage;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BiFunction;

import static org.junit.jupiter.api.Assertions.*;

class MeetingSettingsDesignTest {
    @TempDir Path temp;
    @BeforeAll static void toolkit() throws Exception { support.FxTestSupport.start(); }
    private static void fx(Runnable action) throws Exception {
        var task = new FutureTask<>(action, null); Platform.runLater(task); task.get(15, TimeUnit.SECONDS);
    }
    private static RoomResponse state(boolean locked, boolean approval) {
        return new RoomResponse(true, "OK", "", new RoomView(1, "Test", "MMR-TEST", 10,
                locked, approval, false), null, null, null, false);
    }

    private final class Fixture implements AutoCloseable {
        final AtomicInteger requests = new AtomicInteger(), deviceDiscovery = new AtomicInteger();
        final VideoCallController video;
        final Stage owner = new Stage();
        final CameraSettingsDialog dialog;
        Fixture(boolean host, BiFunction<Boolean, Boolean, CompletableFuture<RoomResponse>> change) {
            video = new VideoCallController((type, body, id) -> {
                requests.incrementAndGet(); return CompletableFuture.failedFuture(new AssertionError("No signaling in UI tests"));
            }, () -> null, () -> "self", new CameraConsentStore(temp.resolve("camera.properties")),
                    () -> { deviceDiscovery.incrementAndGet(); return List.of(); }, true,
                    new MicrophoneConsentStore(temp.resolve("microphone.properties")));
            owner.setScene(new Scene(new StackPane(), 1000, 900));
            owner.setTitle("Kiểm tra giao diện cài đặt"); owner.show();
            dialog = new CameraSettingsDialog(owner, video, state(false, true), host, change,
                    new VBox(new Button("Nghe bù cuộc họp")));
            dialog.show();
            dialog.getDialogPane().applyCss(); dialog.getDialogPane().layout();
        }
        ToggleButton locked() { return (ToggleButton) dialog.getDialogPane().lookup("#room-locked"); }
        @Override public void close() { dialog.close(); owner.close(); video.close(); }
    }

    @Test void sectionsUseExistingDeviceControlsAndOpeningDoesNotStartMedia() throws Exception {
        var ref = new Fixture[1];
        try {
            fx(() -> {
                ThemeManager.setLight(true);
                var f = new Fixture(true, null); ref[0] = f;
                var pane = f.dialog.getDialogPane();
                assertEquals(javafx.scene.paint.Color.TRANSPARENT, pane.getScene().getFill());
                var light = pane.getBackground().getFills().getFirst().getFill();
                assertFalse(light.isOpaque());
                assertNotNull(pane.lookup("#room-settings-section"));
                for (var id : List.of("#room-locked", "#room-approval", "#audio-ai-denoise")) {
                    var toggle = assertInstanceOf(ToggleButton.class, pane.lookup(id));
                    assertEquals(44, toggle.getWidth(), 1);
                }
                assertNotNull(pane.lookup("#audio-input-device"));
                assertNotNull(pane.lookup("#audio-output-device"));
                assertNotNull(pane.lookup("#video-camera-device"));
                assertNotNull(pane.lookup("#audio-microphone-toggle"));
                assertNotNull(pane.lookup("#video-camera-toggle"));
                support.FxTestSupport.snapshot(pane, "target/meeting-settings-light.png");
                ((Button) pane.lookup("#theme-dark")).fire();
                assertFalse(ThemeManager.isLight());
                pane.applyCss(); pane.layout();
                assertEquals(javafx.scene.paint.Color.TRANSPARENT, pane.getScene().getFill());
                var dark = pane.getBackground().getFills().getFirst().getFill();
                assertFalse(dark.isOpaque());
                assertNotEquals(light, dark);
                support.FxTestSupport.snapshot(pane, "target/meeting-settings-dark.png");
                ((Button) pane.lookup("#theme-light")).fire();
                assertTrue(ThemeManager.isLight());
            });
            fx(() -> {
                var f = ref[0];
                assertFalse(f.video.cameraRequestedProperty().get());
                assertFalse(f.video.audio().requestedProperty().get());
                assertEquals(0, f.requests.get()); assertEquals(0, f.deviceDiscovery.get());
                var quality = (Label) f.dialog.getDialogPane().lookup("#adaptive-video-quality");
                ((Button) f.dialog.getDialogPane().lookup("#meeting-settings-done")).fire();
                assertFalse(f.dialog.isShowing()); assertFalse(quality.textProperty().isBound());
                assertFalse(f.video.cameraRequestedProperty().get());
            });
        } finally { fx(() -> { if (ref[0] != null) ref[0].close(); ThemeManager.setLight(true); }); }
    }

    @Test void roomInfoOpensBelowTitleBarWithBothCopyActions() throws Exception {
        fx(() -> {
            var owner = new Stage();
            try {
                var anchor = new client.UI.components.IconButton("alert-circle", "Thông tin phòng");
                var root = new StackPane(anchor);
                StackPane.setAlignment(anchor, javafx.geometry.Pos.TOP_RIGHT);
                var scene = new Scene(root, 800, 500);
                scene.getStylesheets().add(getClass().getResource("/styles/app.css").toExternalForm());
                owner.setScene(scene);
                owner.show();
                var details = new client.UI.dialogs.RoomDetails("MMR-123", "https://localhost:9443/?room=MMR-123");
                var menu = details.showBelow(anchor);
                assertTrue(menu.isShowing());
                assertTrue(menu.isAutoHide());
                assertTrue(menu.getY() >= anchor.localToScreen(anchor.getBoundsInLocal()).getMaxY() - 2);
                assertEquals("MMR-123", ((TextField) details.lookup("#room-code")).getText());
                assertEquals("https://localhost:9443/?room=MMR-123",
                        ((TextField) details.lookup("#room-link")).getText());
                assertFalse(details.lookup("#copy-room-link").isDisabled());
                assertFalse(details.lookup("#copy-room-code").isDisabled());
                menu.hide();
            } finally {
                owner.close();
            }
        });
    }

    @Test void meetingOptionsUseCompactRoomStyleAndClose() throws Exception {
        fx(() -> {
            var owner = new Stage();
            owner.setScene(new Scene(new StackPane(), 800, 610));
            owner.show();
            try {
                for (var icon : List.of("volume", "assistant")) {
                    var dialog = new Dialog<Void>();
                    dialog.initOwner(owner);
                    var body = new VBox(10);
                    for (int i = 0; i < (icon.equals("volume") ? 4 : 24); i++)
                        body.getChildren().add(new client.UI.components.Ui.SwitchRow("Tùy chọn", false));
                    client.UI.components.Ui.meetingOptions(dialog,
                            icon.equals("volume") ? "Nghe bù cuộc họp" : "Trợ lý thông minh", icon, body);
                    dialog.show();
                    var pane = dialog.getDialogPane();
                    assertTrue(pane.getStyleClass().contains("meeting-settings-dialog"));
                    assertTrue(pane.getBackground().getFills().getFirst().getFill().isOpaque());
                    assertTrue(dialog.getHeight() < owner.getHeight());
                    assertEquals("Xong", ((Button) pane.lookupButton(ButtonType.CLOSE)).getText());
                    ((Button) pane.lookup(".settings-header .icon-button")).fire();
                    assertFalse(dialog.isShowing());
                }
            } finally { owner.close(); }
        });
    }

    @Test void membersCannotManageRoomAndModalFitsSmallerOwner() throws Exception {
        fx(() -> {
            try (var f = new Fixture(false, (a, b) -> { fail("Member cannot change room"); return null; })) {
                var management = f.dialog.getDialogPane().lookup("#room-settings-section");
                assertNull(f.dialog.getDialogPane().lookup("#copy-room-link"));
                assertNull(f.dialog.getDialogPane().lookup("#copy-room-code"));
                assertFalse(management.isVisible()); assertFalse(management.isManaged());
                f.owner.setWidth(620); f.owner.setHeight(650);
                f.dialog.close();
                // Verify the supplied owner dimensions also constrain a newly opened dialog.
                var small = new CameraSettingsDialog(f.owner, f.video, state(false, true), false, null);
                small.show(); small.getDialogPane().applyCss(); small.getDialogPane().layout();
                assertTrue(small.getDialogPane().getScene().getWindow().getWidth() <= 620);
                assertTrue(small.getDialogPane().getScene().getWindow().getHeight() <= 650);
                support.FxTestSupport.snapshot(small.getDialogPane(), "target/meeting-settings-narrow.png");
                ((Button) small.getDialogPane().lookup("#close-meeting-settings")).fire();
                assertFalse(small.isShowing());
            }
        });
    }

    @Test void roomSettingsWaitForConfirmationAndFailedChangeRestoresServerState() throws Exception {
        var response = new CompletableFuture<RoomResponse>();
        var ref = new Fixture[1];
        var changes = new AtomicInteger();
        try {
            fx(() -> {
                var f = new Fixture(true, (lock, approval) -> {
                    assertEquals(Boolean.TRUE, lock); assertNull(approval); changes.incrementAndGet(); return response;
                }); ref[0] = f;
                f.locked().fire();
                assertTrue(f.locked().isSelected()); assertTrue(f.locked().isDisabled()); assertEquals(1, changes.get());
                response.completeExceptionally(new IllegalStateException("Test failure"));
            });
            fx(() -> {
                var f = ref[0];
                assertFalse(f.locked().isSelected()); assertFalse(f.locked().isDisabled());
                var pane = f.dialog.getDialogPane();
                pane.applyCss();
                pane.layout();
                var detail = (Label) pane.lookup(".toast-error .toast-body");
                assertNotNull(detail);
                assertFalse(detail.getText().isBlank());
                assertTrue(detail.getWidth() > 0);
                ((Button) pane.lookup(".toast-error .toast-close")).fire();
                assertNull(pane.lookup(".toast-error"));
            });
        } finally { fx(() -> { if (ref[0] != null) ref[0].close(); }); }
    }

    @Test void losingHostRoleWhileRequestIsPendingKeepsManagementHidden() throws Exception {
        var response = new CompletableFuture<RoomResponse>(); var ref = new Fixture[1];
        try {
            fx(() -> {
                var f = new Fixture(true, (a, b) -> response); ref[0] = f;
                f.locked().fire(); f.dialog.roomState(state(false, true), false);
                response.complete(state(true, true));
            });
            fx(() -> {
                var management = ref[0].dialog.getDialogPane().lookup("#room-settings-section");
                assertFalse(management.isVisible()); assertFalse(management.isManaged());
            });
        } finally { fx(() -> { if (ref[0] != null) ref[0].close(); }); }
    }
}
