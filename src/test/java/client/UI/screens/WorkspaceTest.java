package client.UI.screens;

import client.UI.SceneManager;
import client.auth.AuthClient;
import client.auth.DeviceSessionStore;
import client.filetransfer.FileTransferClient;
import client.meeting.MeetingSession;
import client.recording.RecordingLibrary;
import common.auth.AuthResponse;
import common.auth.AuthUser;
import javafx.application.Platform;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.TextField;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
import javafx.scene.layout.Region;
import javafx.stage.Stage;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import support.FxTestSupport;

import javax.net.ssl.SSLContext;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

class WorkspaceTest {
    private static void fx(Runnable test) throws Exception {
        FxTestSupport.start();
        var task = new FutureTask<Void>(test, null);
        Platform.runLater(task);
        task.get(15, TimeUnit.SECONDS);
    }

    @Test void bookingNeedsValidTitleTimeAndOptionalPin() throws Exception {
        fx(() -> {
            var form = new BookingForm(() -> {});
            var submit = (Button) form.lookup("#schedule-submit");
            form.title.setText("Kế hoạch");
            assertTrue(submit.isDisabled());
            form.slots(List.of(Instant.now().plusSeconds(3600).toString()));
            assertFalse(submit.isDisabled());
            assertTrue(form.protect.isSelected());
            form.protect.fire();
            assertFalse(form.protect.isSelected());
            assertFalse(submit.isDisabled());
            assertNull(form.lookup(".password-field"));
            form.title.setText("x".repeat(101));
            assertTrue(submit.isDisabled());
            form.reset();
            assertTrue(submit.isDisabled());
            assertTrue(form.protect.isSelected());
        });
    }

    @Test void localVideoSelectionAndSearch(@TempDir Path folder) throws Exception {
        var path = Files.createFile(folder.resolve("Kế hoạch.MP4"));
        assertTrue(RecordingsScreen.readable(path));
        var a = new RecordingsScreen.Video(path, Instant.EPOCH, 0);
        var b = new RecordingsScreen.Video(folder.resolve("B.mp4"), Instant.now(), 1);
        assertEquals(List.of(b,a), RecordingsScreen.filter(List.of(a,b), "", true));
        assertEquals(List.of(a), RecordingsScreen.filter(List.of(a,b), "  KẾ ", false));
        assertTrue(RecordingsScreen.filter(List.of(a,b), "absent", true).isEmpty());
        Files.move(path, folder.resolve("moved.mp4"));
        assertFalse(RecordingsScreen.readable(path));
        assertFalse(RecordingsScreen.readable(Files.createFile(folder.resolve("x.mp4.exe"))));
    }

    @Test void savedRecordingsAreRediscoveredPerAccount(@TempDir Path root) throws Exception {
        var library = new RecordingLibrary(root, 101);
        var saved = Files.write(library.destination("Họp nhóm: 1/2?"), new byte[]{1, 2, 3});
        assertEquals(root.resolve("minimeeting/record/101"), saved.getParent());
        assertTrue(saved.getFileName().toString().startsWith("Họp nhóm- 1-2-"));
        var other = Files.write(new RecordingLibrary(root, 102).destination("Riêng"), new byte[]{1});
        var outside = Files.write(root.resolve("external.mp4"), new byte[]{1});
        var text = Files.createFile(library.directory().resolve("notes.txt"));
        Files.createFile(library.directory().resolve("empty.mp4"));
        Files.createDirectory(library.directory().resolve("folder.mp4"));
        var videos = RecordingsScreen.scan(new RecordingLibrary(root, 101));
        assertEquals(1, videos.size());
        assertEquals(saved, videos.getFirst().path());
        assertEquals(3, videos.getFirst().bytes());
        assertEquals(videos, RecordingsScreen.filter(videos, "HỌP NHÓM", true));
        var day = client.UI.VietnamTime.formatDateTime(videos.getFirst().added().toString()).substring(0, 10);
        assertEquals(videos, RecordingsScreen.filter(videos, day, true));
        for (var file : List.of(other, outside, text, library.directory().resolve("../102").resolve(other.getFileName()))) {
            assertThrows(IOException.class, () -> library.moveToTrash(file));
            assertTrue(Files.exists(file));
        }
        Files.move(saved, root.resolve("moved.mp4"));
        assertTrue(RecordingsScreen.scan(library).isEmpty());
    }

    @Test void responsiveCardCounts() throws Exception {
        fx(() -> {
            var grid = new CardGrid(5, 212, 166);
            for (int i = 0; i < 5; i++) grid.getChildren().add(new Region());
            for (int width : new int[]{1192,1352}) {
                grid.resize(width, grid.prefHeight(width));
                grid.layout();
                assertEquals(166, grid.prefHeight(width));
                assertEquals(0, grid.getChildren().getLast().getLayoutY());
            }
            assertTrue(grid.prefHeight(940) > 166);
        });
    }

    @Test void exploreKeepsWallpaperVisibleBelowHeader() throws Exception {
        var auth = new AuthClient("127.0.0.1", 1, SSLContext.getDefault(), 500);
        fx(() -> {
            var manager = new SceneManager(new Stage(), auth, new FileTransferClient(),
                    (token, expiry) -> new MeetingSession(token, expiry, listener -> {
                        throw new IOException("offline");
                    }), DeviceSessionStore.noop());
            try {
                manager.acceptSession(AuthResponse.ok("OK", new AuthUser(1, "test", "Test", null),
                        "test-session", Instant.now().plusSeconds(900).toString()));
                var screen = new ExploreWorkspace(manager);
                try {
                    new Scene(screen, 1280, 720);
                    screen.applyCss();
                    screen.layout();
                    var editor = (javafx.scene.web.WebView) screen.lookup("WebView");
                    assertEquals(javafx.scene.paint.Color.TRANSPARENT, editor.getPageFill());
                    var header = screen.lookup(".topbar");
                    for (var layer : screen.lookupAll(".workspace-background")) {
                        if (layer.getEffect() instanceof javafx.scene.effect.BoxBlur) {
                            assertTrue(layer.getClip().getBoundsInParent().getMaxY()
                                    <= header.getBoundsInParent().getMaxY() + 22);
                        }
                    }
                } finally {
                    screen.dispose();
                }
            } finally {
                manager.shutdown();
            }
        });
    }

    @Test void exploreEscapeRestoresSearchAndFocus() throws Exception {
        var auth = new AuthClient("127.0.0.1", 1, SSLContext.getDefault(), 500);
        fx(() -> {
            var manager = new SceneManager(new Stage(), auth, new FileTransferClient(),
                    (token, expiry) -> new MeetingSession(token, expiry, listener -> {
                        throw new IOException("offline");
                    }), DeviceSessionStore.noop());
            try {
                manager.acceptSession(AuthResponse.ok("OK", new AuthUser(1, "test", "Test", null),
                        "test-session", Instant.now().plusSeconds(900).toString()));
                var screen = new RecordingsScreen(manager, Map.of());
                var scene = new Scene(screen, 1280, 720);
                screen.applyCss();
                screen.layout();
                var search = (TextField) screen.lookup(".text-field");
                search.setText("abc");
                var explore = (Button) screen.lookupAll(".tab-link").stream()
                        .filter(n -> "Khám phá".equals(((Button)n).getText())).findFirst().orElseThrow();
                var close = new Button("Đóng");
                var panel = new javafx.scene.layout.VBox(close);
                var dismiss = screen.overlay(panel, explore, false, () -> {});
                close.setOnAction(e -> dismiss.run());
                close.requestFocus();
                assertNotNull(screen.lookup(".shade"));
                scene.getFocusOwner().fireEvent(new KeyEvent(KeyEvent.KEY_PRESSED, "", "", KeyCode.ESCAPE,
                        false, false, false, false));
                assertNull(screen.lookup(".shade"));
                assertSame(explore, scene.getFocusOwner());
                assertEquals("abc", search.getText());
                screen.dispose();
            } finally {
                manager.shutdown();
            }
        });
    }

    @Test void meetingTypePickerUsesNamedIcons() throws Exception {
        fx(() -> {
            var form = new BookingForm(() -> {});
            assertEquals(5, form.lookupAll(".swatch").size());
            assertEquals("CLASSROOM", MeetingKind.of("EDUCATION").type().name());
            assertEquals("SOCIAL", MeetingKind.of("ENTERTAINMENT").type().name());
            assertEquals("WEBINAR", MeetingKind.of("PRESENTATION").type().name());
            var ids = new java.util.HashSet<Integer>();
            for (var node : form.lookupAll(".swatch")) {
                var button = (javafx.scene.control.ToggleButton) node;
                assertNotNull(button.getGraphic());
                button.fire();
                assertTrue(ids.add(form.types.valueProperty().get().id));
                assertEquals(form.types.valueProperty().get(), MeetingKind.of(form.types.code()).type());
                assertEquals(form.types.valueProperty().get().label, button.getAccessibleText());
                assertEquals(form.types.valueProperty().get().label, button.getTooltip().getText());
            }
        });
    }

    @Test void createRoomUsesTheSameFiveTypesAndPersonalCapacity() throws Exception {
        var auth = new AuthClient("127.0.0.1", 1, SSLContext.getDefault(), 500);
        fx(() -> {
            var manager = new SceneManager(new Stage(), auth, new FileTransferClient(),
                    (token, expiry) -> new MeetingSession(token, expiry, listener -> {
                        throw new IOException("offline");
                    }), DeviceSessionStore.noop());
            try {
                var owner = new javafx.scene.layout.StackPane();
                owner.getStyleClass().add("room-theme");
                manager.stage().setScene(new Scene(owner, 1280, 720));
                var dialog = new client.UI.dialogs.CreateRoomDialog(manager);
                var pane = dialog.getDialogPane();
                dialog.show();
                try {
                    var picker = (client.UI.dialogs.RoomTypePicker) pane.lookup("#room-type");
                    org.junit.jupiter.api.Assertions.assertNull(pane.lookup("#room-capacity"));
                    assertEquals(5, picker.lookupAll(".swatch").size());
                    for (var type : common.meeting.RoomType.values()) {
                        var button = (javafx.scene.control.ToggleButton) picker.lookup("#room-type-" + type.name());
                        button.fire();
                        assertTrue(button.isSelected());
                        assertEquals(type.name(), picker.code());
                    }
                    support.FxTestSupport.snapshot(pane, "target/create-room-types.png");
                } finally { dialog.close(); }
            } finally { manager.shutdown(); }
        });
    }

    @Test void workspaceBellAndWeekStayOnThePage() throws Exception {
        var auth = new AuthClient("127.0.0.1", 1, SSLContext.getDefault(), 500);
        fx(() -> {
            var manager = new SceneManager(new Stage(), auth, new FileTransferClient(),
                    (token, expiry) -> new MeetingSession(token, expiry, listener -> {
                        throw new IOException("offline");
                    }), DeviceSessionStore.noop());
            try {
                manager.acceptSession(AuthResponse.ok("OK", new AuthUser(1, "test", "Test", null),
                        "test-session", Instant.now().plusSeconds(900).toString()));
                var screen = new RecordingsScreen(manager, Map.of());
                var scene = new Scene(screen, 1280, 720);
                manager.stage().setScene(scene);
                screen.applyCss();
                screen.layout();
                assertEquals(5, screen.lookupAll(".tab-link").size());
                for (var tab : screen.lookupAll(".tab-link")) assertNull(((Button)tab).getGraphic());
                var bell = (Button) screen.lookup(".inbox-bell");
                bell.fire();
                screen.applyCss();
                screen.layout();
                var inbox = screen.lookup(".inbox");
                assertTrue(inbox.localToScene(inbox.getBoundsInLocal()).getMinX() > 600);
                assertNull(screen.lookup(".shade"));
                assertFalse(screen.body.isDisabled());
                scene.getFocusOwner().fireEvent(new KeyEvent(KeyEvent.KEY_PRESSED, "", "", KeyCode.ESCAPE,
                        false, false, false, false));
                assertNull(screen.lookup(".inbox"));
                assertSame(bell, scene.getFocusOwner());

                var week = new WeekCard(manager);
                assertEquals(7, week.lookupAll(".week-day").size());
                var number = (Button) week.lookup(".week-number");
                String start = number.getText();
                var next = (Button) week.lookupAll(".icon-button").stream()
                        .filter(n -> "Tuần sau".equals(n.getAccessibleText())).findFirst().orElseThrow();
                next.fire();
                assertNotEquals(start, number.getText());
                ((Button) week.lookup(".text-button")).fire();
                assertEquals(start, number.getText());
                week.dispose();
                screen.dispose();
            } finally {
                manager.shutdown();
            }
        });
    }
}
