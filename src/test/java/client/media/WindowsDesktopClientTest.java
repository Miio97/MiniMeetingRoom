package client.media;

import javafx.application.Platform;
import javafx.geometry.Rectangle2D;
import javafx.scene.Scene;
import javafx.scene.control.Label;
import javafx.stage.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import java.util.UUID;
import java.util.concurrent.*;
import static org.junit.jupiter.api.Assertions.*;

class WindowsDesktopClientTest {
    @Test @EnabledOnOs(OS.WINDOWS) void screenIdsReturnedByCaptureSdkHaveDrawableBounds() throws Exception {
        var task = new FutureTask<Void>(() -> {
            var screens = ScreenVideoInput.choices().stream().filter(s -> !s.window()).toList();
            assertFalse(screens.isEmpty());
            for (var screen : screens) {
                var bounds = WindowsDesktop.sourceBounds(screen);
                System.out.println("CAPTURE_SOURCE id=" + screen.id() + " bounds=" + bounds);
                assertTrue(bounds.isPresent(), "Capture source " + screen.id() + " must resolve to a drawable screen");
            }
            return null;
        });
        Platform.runLater(task); task.get(20, TimeUnit.SECONDS);
    }
    @BeforeAll static void toolkit() throws Exception { support.FxTestSupport.start(); }
    @Test void geometryConvertsRelativeToMonitorAtDifferentDpi() {
        var result = WindowsDesktop.toLogical(new Rectangle2D(2100, 150, 600, 450),
                new Rectangle2D(1920, 0, 2560, 1440), new Rectangle2D(1920, 0, 1706, 960), 1.5, 1.5);
        assertEquals(new Rectangle2D(2040, 100, 400, 300), result);
    }
    @Test @EnabledOnOs(OS.WINDOWS) void ownOverlayIsCaptureExcludedAndMousePassThroughCanToggle() throws Exception {
        var task = new FutureTask<Void>(() -> {
            var stage = new Stage(StageStyle.TRANSPARENT);
            stage.setTitle("MiniMeeting-native-test-" + UUID.randomUUID());
            stage.setScene(new Scene(new Label("Kiểm tra lớp vẽ"), 320, 120));
            stage.setX(120); stage.setY(120); stage.show();
            try {
                long handle = WindowsDesktop.ownWindow(stage.getTitle());
                assertNotEquals(0, handle);
                assertEquals(ProcessHandle.current().pid(), WindowsDesktop.processId(handle));
                assertTrue(WindowsDesktop.excludeFromCapture(handle));
                assertTrue(WindowsDesktop.clickThrough(handle, true));
                assertTrue(WindowsDesktop.clickThrough(handle, false));
                var bounds = WindowsDesktop.sourceBounds(new ScreenVideoInput.Choice("test", handle, true));
                assertTrue(bounds.isPresent());
                assertTrue(bounds.orElseThrow().getWidth() >= 300);
                assertTrue(WindowsDesktop.sourceBounds(new ScreenVideoInput.Choice("màn hình", 0, false)).isPresent());
            } finally { stage.close(); }
            return null;
        });
        Platform.runLater(task); task.get(15, TimeUnit.SECONDS);
    }
}
