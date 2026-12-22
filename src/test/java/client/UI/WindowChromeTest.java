package client.UI;

import javafx.application.Platform;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.Dialog;
import javafx.scene.input.MouseButton;
import javafx.scene.input.MouseEvent;
import javafx.scene.layout.Pane;
import javafx.stage.Stage;
import javafx.stage.StageStyle;
import org.junit.jupiter.api.Test;
import support.FxTestSupport;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import static org.junit.jupiter.api.Assertions.*;

class WindowChromeTest {
    @Test void dragResizeAndCloseOnlyAffectPrimaryWindow() throws Exception {
        FxTestSupport.start();
        var task = new FutureTask<Void>(() -> {
            var stage = new Stage(StageStyle.TRANSPARENT);
            stage.setOpacity(0);
            var pane = new Pane();
            var frame = new WindowChrome.Frame(stage, pane);
            var scene = new Scene(frame, 800, 500);
            stage.setScene(scene);
            WindowChrome.installResize(stage, scene);
            var requested = new AtomicBoolean();
            stage.setOnCloseRequest(event -> { requested.set(true); event.consume(); });
            try {
                stage.show();
                assertNotNull(frame.getClip());
                assertSame(pane, WindowChrome.content(frame));
                var bar = frame.getTop();
                double x = stage.getX(), y = stage.getY();
                bar.fireEvent(mouse(MouseEvent.MOUSE_PRESSED, 300, 20));
                bar.fireEvent(mouse(MouseEvent.MOUSE_DRAGGED, 325, 32));
                bar.fireEvent(mouse(MouseEvent.MOUSE_RELEASED, 325, 32));
                assertEquals(x + 25, stage.getX(), 1);
                assertEquals(y + 12, stage.getY(), 1);
                double w = scene.getWidth(), h = scene.getHeight();
                frame.fireEvent(mouse(MouseEvent.MOUSE_PRESSED, w - 1, h - 1));
                frame.fireEvent(mouse(MouseEvent.MOUSE_DRAGGED, w + 19, h + 9));
                frame.fireEvent(mouse(MouseEvent.MOUSE_RELEASED, w + 19, h + 9));
                assertEquals(w + 20, stage.getWidth(), 1);
                assertEquals(h + 10, stage.getHeight(), 1);
                var dialog = new Dialog<Void>();
                dialog.initOwner(stage);
                assertEquals(StageStyle.DECORATED, ((Stage) dialog.getDialogPane().getScene().getWindow()).getStyle());
                var maximize = (Button) frame.lookup("#window-maximize");
                maximize.fire();
                assertTrue(stage.isMaximized());
                assertNull(frame.getClip());
                maximize.fire();
                assertFalse(stage.isMaximized());
                assertNotNull(frame.getClip());
                ((Button) frame.lookup("#window-close")).fire();
                assertTrue(requested.get());
                assertTrue(stage.isShowing());
            } finally {
                stage.hide();
            }
            return null;
        });
        Platform.runLater(task);
        task.get(15, TimeUnit.SECONDS);
    }

    private static MouseEvent mouse(javafx.event.EventType<MouseEvent> type, double x, double y) {
        return new MouseEvent(type, x, y, x, y, MouseButton.PRIMARY, 1,
                false, false, false, false, type != MouseEvent.MOUSE_RELEASED,
                false, false, false, false, false, null);
    }
}
