package client.UI;

import client.UI.components.ToastLayer;
import common.meeting.Participant;
import javafx.application.Platform;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.layout.StackPane;
import org.junit.jupiter.api.Test;
import support.FxTestSupport;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.function.BiConsumer;

import static org.junit.jupiter.api.Assertions.*;

class ToastLayerTest {
    @Test void overlayFitsTheRootAndDeduplicatesWithoutMovingContent() throws Exception {
        FxTestSupport.start();
        var task = new FutureTask<Void>(() -> {
            var root = new javafx.scene.layout.BorderPane();
            var body = new StackPane();
            root.setCenter(body);
            var scene = new Scene(root, 800, 500);
            scene.getStylesheets().add(getClass().getResource("/styles/app.css").toExternalForm());
            root.applyCss(); root.layout();
            var bounds = body.getBoundsInParent();
            var layer = ToastLayer.on(root);
            for (int i = 0; i < 50; i++) layer.error("Lỗi kết nối");
            layer.success("Thành công", "Đã lưu");
            layer.success("Thành công", "Đã lưu");
            assertEquals(2, layer.getChildren().size());
            layer.warning("Mất kết nối");
            layer.show("Thông báo", "Đã chuyển thiết bị", null);
            root.applyCss(); root.layout();
            assertSame(layer, ToastLayer.forView(body));
            assertEquals(3, layer.getChildren().size());
            assertEquals(bounds, body.getBoundsInParent());
            assertEquals(784, layer.localToScene(layer.getLayoutBounds()).getMaxX(), 1);
            assertTrue(layer.getHeight() > 0);
            scene.setRoot(new StackPane());
            assertTrue(layer.getChildren().isEmpty());
            return null;
        });
        Platform.runLater(task);
        task.get(10, TimeUnit.SECONDS);
    }

    @Test void hostCanDismissOrDecideWithoutLosingTheQueue() throws Exception {
        FxTestSupport.start();
        var task = new FutureTask<Void>(() -> {
            var layer = new ToastLayer();
            var root = new StackPane(layer);
            var scene = new Scene(root, 424, 360);
            scene.getStylesheets().add(getClass().getResource("/styles/app.css").toExternalForm());
            root.getStyleClass().add("light-mode");
            var people = List.of(new Participant(1, "Nguyễn Minh Tuấn", false, false, false),
                    new Participant(2, "Trúc Ngọc", false, false, false));
            var calls = new ArrayList<String>();
            BiConsumer<String, Long> send = (action, target) -> calls.add(action + target);
            layer.admissions(people, false, send);
            layer.hand("Trúc Ngọc");
            layer.copied("MMR-KZUTF8ZSAXBGVBMB");
            root.applyCss(); root.layout();
            assertEquals(3, layer.getChildren().size());
            assertEquals(360, layer.getWidth(), 1);
            FxTestSupport.snapshot(root, "target/meeting-notices-light.png");
            root.getStyleClass().remove("light-mode");
            root.applyCss(); root.layout();
            FxTestSupport.snapshot(root, "target/meeting-notices-dark.png");
            layer.error("Lỗi kết nối");
            assertEquals(3, layer.getChildren().size());
            ((Button) layer.lookup("#toast-request-1").lookup(".toast-close")).fire();
            layer.admissions(people, true, send);
            assertTrue(calls.isEmpty());
            assertNull(layer.lookup("#toast-request-1"));
            assertTrue(layer.lookup("#toast-approve-2").isDisabled());
            ((Button) layer.lookup("#toast-reject-2")).fire();
            layer.admissions(List.of(), false, send);
            layer.admissions(people, false, send);
            layer.pending(true);
            assertTrue(layer.lookup("#toast-approve-1").isDisabled());
            layer.pending(false);
            ((Button) layer.lookup("#toast-approve-1")).fire();
            assertEquals(List.of("ROOM_PENDING_REJECT2", "ROOM_PENDING_APPROVE1"), calls);
            layer.dispose();
            return null;
        });
        Platform.runLater(task);
        task.get(15, TimeUnit.SECONDS);
    }
}
