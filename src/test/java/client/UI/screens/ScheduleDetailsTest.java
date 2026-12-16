package client.UI.screens;

import client.UI.SceneManager;
import client.auth.AuthClient;
import client.auth.DeviceSessionStore;
import client.filetransfer.FileTransferClient;
import client.meeting.MeetingSession;
import common.auth.AuthResponse;
import common.auth.AuthUser;
import common.meeting.ScheduledMeeting;
import javafx.application.Platform;
import javafx.scene.Node;
import javafx.scene.Scene;
import javafx.scene.input.*;
import javafx.stage.Stage;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import support.FxTestSupport;

import javax.net.ssl.SSLContext;
import java.nio.file.Path;
import java.time.Instant;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import static org.junit.jupiter.api.Assertions.*;

class ScheduleDetailsTest {
    @Test void onlyOutsidePressDismissesDetails(@TempDir Path dir) throws Exception {
        FxTestSupport.start();
        var task = new FutureTask<Void>(() -> {
            var stage = new Stage();
            var manager = new SceneManager(stage,
                    new AuthClient("127.0.0.1", 1, SSLContext.getDefault(), 1000),
                    new FileTransferClient(), (token, expiry) -> new MeetingSession(token, expiry,
                    listener -> { throw new java.io.IOException("Offline test"); }),
                    new DeviceSessionStore(dir.resolve("session.properties")));
            try {
                manager.acceptSession(AuthResponse.ok("OK", new AuthUser(27, "user", "User", null),
                        "test-session", Instant.now().plusSeconds(900).toString()));
                var view = new ScheduleScreen(manager);
                view.getStyleClass().add("light-mode");
                var scene = new Scene(view, 1264, 740);
                scene.getStylesheets().add(getClass().getResource("/styles/app.css").toExternalForm());
                stage.setScene(scene);
                try {
                    var meeting = new ScheduledMeeting("MMR-ABCD", "Thi CSDLNC", Instant.now().plusSeconds(600)
                            .toString(), true, true, "CLASSROOM");
                    view.details(meeting);
                    view.applyCss();
                    view.layout();
                    var panel = view.lookup("#meeting-details");
                    assertNotNull(panel);
                    assertNull(panel.lookup(".password-field"));
                    checkLayout(view, "upcoming");
                    press(panel);
                    assertSame(panel, view.lookup("#meeting-details"));
                    press(panel.getParent());
                    assertNull(view.lookup("#meeting-details"));
                    view.details(new ScheduledMeeting(meeting.joinCode(), meeting.title(),
                            meeting.startsAt(), false, false, meeting.roomType()));
                    checkLayout(view, "opened");
                    press(view.lookup("#meeting-details").getParent());
                    view.getStyleClass().remove("light-mode");
                    view.details(new ScheduledMeeting(meeting.joinCode(), "Cuộc họp nhóm ".repeat(7),
                            meeting.startsAt(), true, false, meeting.roomType()));
                    checkLayout(view, "long-title");
                } finally {
                    view.dispose();
                }
            } finally {
                manager.shutdown();
            }
            return null;
        });
        Platform.runLater(task);
        task.get(15, TimeUnit.SECONDS);
    }

    private static void checkLayout(ScheduleScreen view, String name) {
        view.applyCss();
        view.layout();
        var panel = view.lookup("#meeting-details");
        var icon = panel.lookup("#meeting-details-icon");
        var title = panel.lookup("#meeting-details-title");
        var titleBounds = title.localToScene(title.getBoundsInLocal());
        var iconBounds = icon.localToScene(icon.getBoundsInLocal());
        assertTrue(iconBounds.getMaxX() < titleBounds.getMinX());
        assertTrue(Math.abs(iconBounds.getCenterY() - titleBounds.getCenterY()) < 20);
        assertTrue(panel.lookup("#meeting-details-copy").getLayoutBounds().getHeight() < 76);
        assertTrue(panel.getLayoutBounds().getHeight() < 300);
        if (Boolean.getBoolean("mmr.details.snapshot")) {
            panel.setOpacity(1);
            FxTestSupport.snapshot(view, "target/details-" + name + ".png");
        }
    }

    private static void press(Node target) {
        target.fireEvent(new MouseEvent(MouseEvent.MOUSE_PRESSED, 2, 2, 2, 2,
                MouseButton.PRIMARY, 1, false, false, false, false, true, false, false,
                false, false, true, new PickResult(target, 2, 2)));
    }
}
