package client.UI;

import client.UI.components.AutoHideMeetingHeader;
import javafx.application.Platform;
import javafx.geometry.Pos;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.layout.*;
import javafx.stage.Stage;
import org.junit.jupiter.api.Test;
import support.FxTestSupport;
import java.util.concurrent.*;
import static org.junit.jupiter.api.Assertions.*;

class AutoHideMeetingHeaderTest {
    private static void fx(Runnable action) throws Exception {
        var task = new FutureTask<>(action, null);
        Platform.runLater(task); task.get(10, TimeUnit.SECONDS);
    }

    @Test void keyboardInteractionHoldsHeaderWithoutResizingVideo() throws Exception {
        FxTestSupport.start();
        var stage = new Stage[1];
        var header = new AutoHideMeetingHeader[1];
        var body = new StackPane();
        var copy = new Button("Sao chép mã phòng");
        var hidden = new CompletableFuture<Void>();
        try {
            fx(() -> {
                stage[0] = new Stage();
                header[0] = new AutoHideMeetingHeader(new HBox(copy));
                header[0].setPrefHeight(76);
                header[0].expandedProperty().addListener((o, before, open) -> {
                    if (!open) hidden.complete(null);
                });
                body.setFocusTraversable(true);
                var root = new StackPane(body, header[0], header[0].revealControl());
                StackPane.setAlignment(header[0], Pos.TOP_CENTER);
                StackPane.setAlignment(header[0].revealControl(), Pos.TOP_CENTER);
                stage[0].setScene(new Scene(root, 900, 600));
                stage[0].show();
            });
            fx(copy::requestFocus);
            Thread.sleep(3200);
            fx(() -> {
                assertTrue(header[0].isVisible(), "Keyboard focus must retain the header");
                assertEquals(600, body.getHeight(), 1);
                header[0].menuOpen(true);
                body.requestFocus();
            });
            Thread.sleep(3200);
            fx(() -> {
                assertTrue(header[0].expandedProperty().get(), "An open inbox keeps its anchor visible");
                header[0].menuOpen(false);
            });
            hidden.get(5, TimeUnit.SECONDS);
            Thread.sleep(300);
            fx(() -> {
                stage[0].getScene().getRoot().layout();
                assertFalse(header[0].isManaged());
                assertEquals(600, body.getHeight(), 1);
                assertTrue(header[0].revealControl().isVisible());
                var opens = new java.util.concurrent.atomic.AtomicInteger();
                header[0].expandedProperty().addListener((o, a, b) -> opens.incrementAndGet());
                for (int i = 0; i < 50; i++) ((Button) header[0].revealControl()).fire();
                assertEquals(1, opens.get());
                assertTrue(header[0].isManaged());
                assertTrue(header[0].isVisible());
                assertFalse(header[0].revealControl().isVisible());
                stage[0].getScene().getRoot().layout();
                assertEquals(600, body.getHeight(), 1);
            });
        } finally {
            fx(() -> {
                if (header[0] != null) header[0].close();
                if (stage[0] != null) stage[0].close();
            });
        }
    }
}
