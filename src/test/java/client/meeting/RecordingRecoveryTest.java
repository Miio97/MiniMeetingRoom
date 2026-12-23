package client.meeting;

import client.UI.components.RecordingControls;
import client.recording.DesktopRecorder;
import client.recording.RecordingLibrary;
import client.signalingapi.SignalingClient;
import com.google.gson.*;
import common.meeting.CreateRoomParams;
import common.signaling.SignalWire;
import javafx.application.Platform;
import javafx.scene.Scene;
import javafx.scene.control.*;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.StackPane;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import server.auth.*;
import server.meeting.*;
import server.signalingapi.*;
import server.web.WebRoomInteropTest;
import server.web.WebTestSupport;

import java.net.InetSocketAddress;
import java.nio.file.*;
import java.sql.DriverManager;
import java.time.*;
import java.util.UUID;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;

import static org.junit.jupiter.api.Assertions.*;

class RecordingRecoveryTest {
    @TempDir Path directory;

    private static <T> T fx(Callable<T> task) throws Exception {
        var work = new FutureTask<>(task);
        Platform.runLater(work);
        return work.get(10, TimeUnit.SECONDS);
    }

    private static void await(Callable<Boolean> condition) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(12);
        while (!fx(condition)) {
            assertTrue(System.nanoTime() < deadline, "Timed out waiting for recording state");
            Thread.sleep(30);
        }
    }

    private RecordingControls controls(MeetingSession session) throws Exception {
        return fx(() -> {
            var content = new StackPane();
            var controls = new RecordingControls(session, content, new RecordingLibrary(directory, 42),
                    System.out::println, (title, detail) -> System.out.println(title + " · " + detail));
            var root = new BorderPane(content, null, null, controls, null);
            var scene = new Scene(root, 640, 420);
            scene.getStylesheets().add(RecordingControls.class.getResource("/styles/app.css").toExternalForm());
            root.applyCss();
            root.layout();
            return controls;
        });
    }

    private DesktopRecorder start(RecordingControls panel) throws Exception {
        var field = RecordingControls.class.getDeclaredField("recorder");
        field.setAccessible(true);
        fx(() -> {
            var menu = ((CustomMenuItem) panel.getItems().getFirst()).getContent();
            ((Button) menu.lookup("#recording-primary-action")).fire();
            return null;
        });
        await(() -> field.get(panel) != null && !panel.isDisabled());
        var recorder = fx(() -> (DesktopRecorder) field.get(panel));
        assertEquals(directory.resolve("minimeeting/record/42"), recorder.destination.getParent());
        assertTrue(recorder.destination.getFileName().toString().matches("Recording_\\d{8}_\\d{6}_\\d{3}\\.mp4"));
        Thread.sleep(350);
        return recorder;
    }

    private static void toggle(RecordingControls panel, boolean paused) throws Exception {
        fx(() -> {
            var menu = ((CustomMenuItem) panel.getItems().getFirst()).getContent();
            var button = (Button) menu.lookup("#recording-pause-action");
            assertTrue(button.isVisible());
            assertEquals(paused ? "Tạm dừng ghi" : "Tiếp tục ghi", button.getText());
            button.fire();
            return null;
        });
        await(() -> !panel.isDisabled());
    }

    @Test void recoverPauseRevokeLeaveAndExpire() throws Exception {
        try { DesktopRecorder.ffmpeg(); } catch (Exception absent) { Assumptions.abort("FFmpeg required"); }
        support.FxTestSupport.start();
        var url = "jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=MySQL;DATABASE_TO_UPPER=false;DB_CLOSE_DELAY=-1";
        ConnectionProvider db = () -> DriverManager.getConnection(url);
        WebRoomInteropTest.schema(db);
        var clock = Clock.systemUTC();
        var tls = WebTestSupport.clientTls();
        var server = new AtomicReference<SignalingServer>();
        var link = new AtomicReference<SignalingClient>();
        var offline = new AtomicBoolean();
        var json = new Gson();
        try (var rooms = new RoomService(new RoomRepository(db), clock, "rec-test", new byte[32],
                     e -> server.get().event(e.recipientConnectionId(), e.type(), e.roomId(), e.revision(),
                             json.toJsonTree(e.body()).getAsJsonObject()));
             var handler = new MeetingHandler(rooms, null, db, null);
             var signals = new SignalingServer(WebTestSupport.serverTls(directory), new InetSocketAddress("127.0.0.1", 0),
                     new SessionValidator(db, clock), handler, rooms.serverEpoch(), SignalingServer.Options.defaults())) {
            server.set(signals); rooms.start(); signals.start();
            var settings = new SignalingClient.Settings("localhost", signals.port(), directory.resolve("unused.cer"), SignalWire.DEFAULT_MAX_BYTES);
            var expires = Instant.now().plusSeconds(300);
            var grace = Duration.ofSeconds(6); // Same MeetingSession expiry path, shortened for the test suite.
            try (var host = new MeetingSession("A".repeat(43), expires, listener -> new SignalingClient(settings, tls, listener));
                 var guest = new MeetingSession("B".repeat(43), expires, listener -> {
                     if (offline.get()) throw new java.io.IOException("Simulated network loss");
                     var transport = new SignalingClient(settings, tls, listener);
                     link.set(transport);
                     return transport;
                 }, ignored -> null, grace)) {
                var preview = host.create(new CreateRoomParams("Recording", "1234", 4, false)).get(10, TimeUnit.SECONDS);
                host.join(false, false).get(10, TimeUnit.SECONDS);
                guest.lookup(preview.joinCode(), "1234").get(10, TimeUnit.SECONDS);
                guest.join(false, false).get(10, TimeUnit.SECONDS);
                var permission = new JsonObject();
                permission.addProperty("targetParticipantId", guest.selfParticipantId());
                permission.addProperty("allowed", true);
                host.recordingRequest("RECORDING_PERMISSION", permission).get(10, TimeUnit.SECONDS);
                var panel = controls(guest);
                try {
                    await(() -> guest.recordingProperty().get().has("allowed")
                            && guest.recordingProperty().get().getAsJsonArray("allowed").size() == 1);
                    var first = start(panel);
                    link.get().close();
                    await(() -> first.isPaused() && guest.stateProperty().get() == MeetingSession.State.RECONNECTING);
                    await(() -> !first.isPaused() && guest.recordingConnected());
                    toggle(panel, true);
                    link.get().close();
                    await(() -> guest.stateProperty().get() == MeetingSession.State.RECONNECTING);
                    await(() -> guest.recordingConnected() && !panel.isDisabled());
                    assertTrue(first.isPaused());
                    toggle(panel, false);
                    assertFalse(first.isPaused());
                    offline.set(true);
                    link.get().close();
                    await(() -> first.isPaused());
                    permission.addProperty("allowed", false);
                    host.recordingRequest("RECORDING_PERMISSION", permission).get(10, TimeUnit.SECONDS);
                    assertFalse(first.completion().isDone());
                    offline.set(false);
                    assertTrue(Files.size(first.completion().get(15, TimeUnit.SECONDS)) > 0);

                    permission.addProperty("allowed", true);
                    host.recordingRequest("RECORDING_PERMISSION", permission).get(10, TimeUnit.SECONDS);
                    await(() -> guest.recordingProperty().get().getAsJsonArray("allowed").size() == 1);
                    var second = start(panel);
                    assertNotEquals(first.destination, second.destination);
                    toggle(panel, true);
                    guest.leave().get(10, TimeUnit.SECONDS);
                    assertTrue(Files.size(second.completion().get(15, TimeUnit.SECONDS)) > 0);
                } finally { fx(() -> { panel.close(); return null; }); }

                guest.lookup(preview.joinCode(), "1234").get(10, TimeUnit.SECONDS);
                guest.join(false, false).get(10, TimeUnit.SECONDS);
                permission.addProperty("targetParticipantId", guest.selfParticipantId());
                host.recordingRequest("RECORDING_PERMISSION", permission).get(10, TimeUnit.SECONDS);
                var last = controls(guest);
                try {
                    await(() -> guest.recordingProperty().get().has("allowed")
                            && guest.recordingProperty().get().getAsJsonArray("allowed").size() == 1);
                    var timeout = start(last);
                    offline.set(true);
                    link.get().close();
                    await(timeout::isPaused);
                    assertThrows(TimeoutException.class, () -> timeout.completion().get(grace.toSeconds() - 2, TimeUnit.SECONDS));
                    assertTrue(Files.size(timeout.completion().get(15, TimeUnit.SECONDS)) > 0);
                    assertNull(guest.snapshot());
                } finally { fx(() -> { last.close(); return null; }); }
            }
        } finally {
            try (var connection = db.getConnection(); var sql = connection.createStatement()) { sql.execute("DROP ALL OBJECTS"); }
        }
    }
}
