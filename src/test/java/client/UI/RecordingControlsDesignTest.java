package client.UI;

import client.UI.components.*;
import client.auth.AuthClient;
import client.filetransfer.FileTransferClient;
import client.meeting.MeetingSession;
import client.recording.RecordingProfile;
import com.google.gson.JsonObject;
import common.auth.AuthResponse;
import common.auth.AuthUser;
import common.meeting.*;
import javafx.application.Platform;
import javafx.beans.property.ReadOnlyObjectWrapper;
import javafx.css.PseudoClass;
import javafx.scene.Scene;
import javafx.scene.control.*;
import javafx.scene.layout.*;
import javafx.stage.Stage;
import org.junit.jupiter.api.*;

import java.time.Instant;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.*;

import static org.junit.jupiter.api.Assertions.*;

class RecordingControlsDesignTest {
    @BeforeAll static void toolkit() throws Exception { support.FxTestSupport.start(); }
    private static void fx(Runnable action) throws Exception {
        var task = new FutureTask<>(action, null); Platform.runLater(task); task.get(15, TimeUnit.SECONDS);
    }
    private static void field(Object owner, String name, Object value) {
        try { var field = owner.getClass().getDeclaredField(name); field.setAccessible(true); field.set(owner, value); }
        catch (ReflectiveOperationException failure) { throw new AssertionError(failure); }
    }

    @Test void closingApplicationWaitsForAllLocalSavesWithoutBlockingFx() throws Exception {
        var auth = new AuthClient("127.0.0.1", 1, javax.net.ssl.SSLContext.getDefault(), 100);
        var exiting = new CountDownLatch(1);
        var first = new CompletableFuture<Path>();
        var last = new CompletableFuture<Path>();
        fx(() -> {
            var manager = new SceneManager(new Stage(), auth, new FileTransferClient(), null, exiting::countDown);
            manager.acceptSession(AuthResponse.ok("OK", new AuthUser(42, "test", "Test", null),
                    "test-session", Instant.now().plusSeconds(900).toString()));
            manager.recordingLibrary().track(first);
            manager.recordingLibrary().track(last);
            manager.closeApplication();
        });
        last.completeExceptionally(new java.io.IOException("Simulated failed save"));
        assertFalse(exiting.await(500, TimeUnit.MILLISECONDS));
        first.complete(Path.of("meeting.mp4"));
        assertTrue(exiting.await(5, TimeUnit.SECONDS));
    }
    @SuppressWarnings("unchecked")
    private static <T> ReadOnlyObjectWrapper<T> property(MeetingSession session, String name) {
        try { var field = MeetingSession.class.getDeclaredField(name); field.setAccessible(true); return (ReadOnlyObjectWrapper<T>) field.get(session); }
        catch (ReflectiveOperationException failure) { throw new AssertionError(failure); }
    }
    private static JsonObject recording(String requested, String allowed, String active) {
        var result = new JsonObject();
        result.add("requested", com.google.gson.JsonParser.parseString(requested));
        result.add("allowed", com.google.gson.JsonParser.parseString(allowed));
        result.add("active", com.google.gson.JsonParser.parseString(active));
        return result;
    }
    private static final class Fixture implements AutoCloseable {
        final MeetingSession session = new MeetingSession("test", Instant.now().plusSeconds(60),
                ignored -> { throw new java.io.IOException("No network in UI tests"); }, ignored -> null);
        final RecordingControls recording;
        final MeetingToolbar footer;
        final Stage stage = new Stage();
        final BorderPane root = new BorderPane();
        Fixture(boolean host) {
            field(session, "self", host ? "host" : "guest");
            field(session, "snapshot", new RoomSnapshot("test", "TEST", "Ghi hình cuộc họp", RoomStatus.ACTIVE,
                    false, 10, "host", 1, List.of(
                    new ParticipantView("host", "Chủ phòng", RoomRole.HOST, new MediaState(false, false, false, false, false, false)),
                    new ParticipantView("guest", "Thành viên có tên rất dài để kiểm tra bố cục", RoomRole.MEMBER, new MediaState(false, false, false, false, false, false)))));
            RecordingControlsDesignTest.<MeetingSession.State>property(session, "state").set(MeetingSession.State.CONNECTED);
            var controls = new ControlBar(false, false, () -> {}, () -> {}, () -> {}, () -> {}, () -> {}, () -> {}, () -> {});
            controls.compact(); controls.addExtra("smile", "Cảm xúc", () -> {}); controls.addExtra("hand", "Giơ tay", () -> {});
            recording = new RecordingControls(session, new StackPane(), client.recording.RecordingLibrary.local(1),
                    ignored -> {}, (title, detail) -> {});
            footer = new MeetingToolbar(controls, new Label(), new IconButton("grid", "Bố cục"), new IconButton("pen", "Bảng trắng"), new IconButton("file", "Tài liệu"), recording);
            root.getStyleClass().add("meeting-screen"); root.setBottom(footer);
            var scene = new Scene(root, 1100, 850);
            scene.getStylesheets().addAll(getClass().getResource("/styles/app.css").toExternalForm(), getClass().getResource("/styles/meeting.css").toExternalForm());
            ThemeManager.attach(root); stage.setScene(scene); stage.show(); root.applyCss(); root.layout();
        }
        VBox panel() { return (VBox) ((CustomMenuItem) recording.getItems().getFirst()).getContent(); }
        Button action() { return (Button) panel().lookup("#recording-primary-action"); }
        void update(JsonObject state) { RecordingControlsDesignTest.<JsonObject>property(session, "recording").set(state); }
        @Override public void close() { recording.close(); stage.close(); session.close(); }
    }

    @Test void hostGetsThemedPopoverWithStableQualityAndCompactButton() throws Exception {
        var ref = new Fixture[1];
        try {
            fx(() -> {
                ThemeManager.setLight(true); var f = new Fixture(true); ref[0] = f;
                f.update(recording("[\"guest\"]", "[]", "[]"));
                f.recording.show(); f.panel().applyCss(); f.panel().layout();
                assertEquals(40, f.recording.getWidth(), .5); assertEquals("", f.recording.getText());
                assertNotNull(f.recording.getGraphic());
                assertEquals(0, f.recording.lookup(".arrow-button").getLayoutBounds().getWidth(), .5);
                support.FxTestSupport.snapshot(f.footer, "target/recording-toolbar-light.png");
                assertEquals("Bắt đầu ghi hình", f.action().getText()); assertFalse(f.action().isDisabled());
                var quality = (ComboBox<?>) f.panel().lookup("#recording-quality");
                assertEquals(RecordingProfile.BALANCED, quality.getValue());
                assertTrue(f.panel().lookupAll(".button").stream().filter(Button.class::isInstance).map(Button.class::cast).anyMatch(b -> b.getText().equals("Duyệt")));
                support.FxTestSupport.snapshot(f.panel(), "target/recording-popover-light.png");
                var menu = f.recording.getItems().getFirst();
                f.update(recording("[]", "[\"guest\"]", "[\"guest\"]"));
                assertSame(menu, f.recording.getItems().getFirst(), "Live updates must retain controls and keyboard focus");
                assertTrue(f.recording.getPseudoClassStates().contains(PseudoClass.getPseudoClass("recording")));
                assertTrue(f.recording.statusProperty().get().contains("Thành viên"));
                var paused = recording("[]", "[\"guest\"]", "[]");
                paused.add("paused", com.google.gson.JsonParser.parseString("[\"guest\"]"));
                f.update(paused);
                assertTrue(f.recording.statusProperty().get().contains("Tạm dừng ghi"));
                assertFalse(f.recording.getPseudoClassStates().contains(PseudoClass.getPseudoClass("recording")));
                assertFalse(f.panel().lookup("#recording-pause-action").isManaged());
                ThemeManager.setLight(false); f.panel().applyCss(); f.panel().layout();
                support.FxTestSupport.snapshot(f.panel(), "target/recording-popover-dark.png");
                f.recording.hide();
                for (int width : new int[] {1440, 1000, 720}) {
                    f.root.resize(width, 850); f.root.applyCss(); f.root.layout();
                    for (var node : f.footer.lookupAll(".icon-button")) {
                        var bounds = node.localToScene(node.getLayoutBounds());
                        assertTrue(bounds.getMinX() >= -.5 && bounds.getMaxX() <= width + .5, "Clipped footer control at " + width);
                    }
                }
            });
        } finally { fx(() -> { if (ref[0] != null) ref[0].close(); ThemeManager.setLight(true); }); }
    }

    @Test void memberSeesPendingAndGrantedStatesWithoutStartingMedia() throws Exception {
        fx(() -> {
            try (var f = new Fixture(false)) {
                f.recording.show();
                assertEquals("Yêu cầu ghi hình", f.action().getText());
                assertFalse(f.panel().lookup("#recording-quality").getParent().isManaged());
                f.update(recording("[\"guest\"]", "[]", "[]"));
                assertEquals("Đã gửi yêu cầu", f.action().getText()); assertTrue(f.action().isDisabled());
                f.update(recording("[]", "[\"guest\"]", "[]"));
                assertEquals("Bắt đầu ghi hình", f.action().getText()); assertFalse(f.action().isDisabled());
                assertTrue(f.panel().lookup("#recording-quality").getParent().isManaged());
                assertEquals("", f.recording.statusProperty().get());
                try {
                    var media = MeetingSession.class.getDeclaredField("video"); media.setAccessible(true);
                    assertNull(media.get(f.session), "Opening recording UI must not initialize media");
                } catch (ReflectiveOperationException failure) { throw new AssertionError(failure); }
            }
        });
    }
}
