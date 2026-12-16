package client.UI;

import client.UI.screens.LobbyScreen;
import client.auth.AuthClient;
import client.auth.DeviceSessionStore;
import client.filetransfer.FileTransferClient;
import client.meeting.MeetingSession;
import common.auth.AuthResponse;
import common.auth.AuthUser;
import common.meeting.ScheduledMeeting;
import common.room.RoomInfo;
import javafx.application.Platform;
import javafx.scene.control.Button;
import javafx.scene.layout.VBox;
import javafx.stage.Stage;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import support.FxTestSupport;

import javax.net.ssl.SSLContext;
import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.SocketTimeoutException;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class LobbyCacheNavigationTest {
    @TempDir Path directory;

    private static <T> T fx(Callable<T> task) throws Exception {
        var result = new FutureTask<>(task);
        Platform.runLater(result);
        return result.get(10, TimeUnit.SECONDS);
    }

    @Test void freshLobbyAndCalendarSkipNetworkAndManualRefreshContactsServer() throws Exception {
        FxTestSupport.start();
        String previous = System.setProperty("mmr.test.disableCatalog", "true");
        try (var requests = new ServerSocket(0, 10, InetAddress.getByName("127.0.0.1"))) {
            var auth = new AuthClient("127.0.0.1", requests.getLocalPort(), SSLContext.getDefault(), 1000);
            var store = new DeviceSessionStore(directory.resolve("sessions.properties"));
            var cache = store.lobbyCache(auth.cacheServer(), 27);
            var date = LocalDate.now().plusDays(2);
            var board = new ScheduledMeeting.Board(List.of(), List.of(), date.toString(), date.toString());
            cache.saveSchedule(board);
            cache.saveRooms(java.util.stream.LongStream.range(9, 13)
                    .mapToObj(id -> new RoomInfo(id, "Saved room " + id, "MMR-ABCD", 27,
                            Instant.now().toString(), "DA_DONG", false, 10, 0, List.of())).toList(), false);
            var signaling = new AtomicInteger();
            var manager = fx(() -> {
                var m = new SceneManager(new Stage(), auth, new FileTransferClient(), (token, expires) ->
                        new MeetingSession(token, expires, listener -> {
                            signaling.incrementAndGet();
                            throw new IOException("test signaling endpoint");
                        }), store);
                m.acceptSession(AuthResponse.ok("OK", new AuthUser(27, "user", "User", null),
                        "test-session", Instant.now().plusSeconds(900).toString()));
                return m;
            });
            var lobby = fx(() -> {
                var view = new LobbyScreen(manager);
                manager.stage().setScene(new javafx.scene.Scene(view, 1100, 700));
                view.applyCss();
                view.layout();
                return view;
            });
            try {
                awaitRooms(lobby, 3);
                fx(() -> { ((Button) lobby.lookup("#more-recent-rooms")).fire(); return null; });
                awaitRooms(lobby, 4);
                requests.setSoTimeout(250);
                assertThrows(SocketTimeoutException.class, requests::accept);
                assertEquals(board, fx(() -> manager.scheduleView(null, false)).get(3, TimeUnit.SECONDS));
                assertEquals(0, signaling.get());

                fx(() -> { manager.updateAccount(new AuthUser(27, "user", "Updated", null)); return null; });
                assertEquals("Updated", store.activeSession().orElseThrow().displayName());
                fx(() -> { ((Button) lobby.lookup("#refresh-rooms")).fire(); return null; });
                requests.setSoTimeout(3000);
                try (var request = requests.accept()) { assertTrue(request.isConnected()); }
                var reload = fx(() -> manager.scheduleView(date, true));
                assertThrows(ExecutionException.class, () -> reload.get(3, TimeUnit.SECONDS));
                assertEquals(1, signaling.get());
                fx(() -> {
                    var stage = manager.stage();
                    stage.setOpacity(0);
                    stage.show();
                    stage.setX(32);
                    stage.setY(45);
                    double x = stage.getX(), y = stage.getY(), w = stage.getWidth(), h = stage.getHeight();
                    manager.settingsAccount();
                    assertTrue(stage.isResizable());
                    assertEquals(x, stage.getX());
                    assertEquals(y, stage.getY());
                    assertEquals(w, stage.getWidth());
                    assertEquals(h, stage.getHeight());
                    assertEquals(1, stage.getScene().getRoot().getOpacity());
                    stage.hide();
                    return null;
                });
            } finally {
                fx(() -> { manager.stage().hide(); lobby.dispose(); manager.shutdown(); return null; });
            }
        } finally {
            if (previous == null) System.clearProperty("mmr.test.disableCatalog");
            else System.setProperty("mmr.test.disableCatalog", previous);
        }
    }

    private static void awaitRooms(LobbyScreen lobby, int expected) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (fx(() -> ((VBox) lobby.lookup("#recent-rooms")).getChildren().size()) != expected) {
            assertTrue(System.nanoTime() < deadline, "Expected " + expected + " cached rooms");
            Thread.sleep(15);
        }
    }
}
