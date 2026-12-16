package client.UI;

import client.UI.components.GlassBackdrop;
import javafx.application.Platform;
import javafx.scene.Scene;
import javafx.scene.effect.ColorAdjust;
import javafx.scene.layout.Pane;
import javafx.scene.paint.Color;
import javafx.scene.shape.Rectangle;
import org.junit.jupiter.api.Test;
import support.FxTestSupport;

import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

class GlassBackdropTest {
    @Test void dropdownTracksPositionAndRestoresPriorEffectAcrossNestedLayers() throws Exception {
        FxTestSupport.start();
        var task = new FutureTask<Void>(() -> {
            var owner = new Pane(new Rectangle(100, 100, Color.BLACK));
            for (int x = 0; x < 100; x += 4) {
                var line = new Rectangle(x, 0, 2, 100);
                line.setFill(Color.WHITE);
                owner.getChildren().add(line);
            }
            var original = new ColorAdjust();
            owner.setEffect(original);
            var panel = new Rectangle(40, 60);
            var overlay = new Pane(panel);
            new Scene(new Pane(owner, overlay), 100, 100);
            owner.resize(100, 100);
            var close = GlassBackdrop.show(owner, panel);
            assertNull(panel.getEffect());
            var pixels = owner.snapshot(null, null).getPixelReader();
            assertEquals(.5, pixels.getColor(20, 30).getRed(), .12);
            assertEquals(1, pixels.getColor(80, 30).getRed(), .01);
            panel.setTranslateX(20);
            overlay.setLayoutX(40);
            pixels = owner.snapshot(null, null).getPixelReader();
            assertEquals(1, pixels.getColor(20, 30).getRed(), .01);
            assertEquals(.5, pixels.getColor(80, 30).getRed(), .12);
            // Changes behind the open glass must be visible without taking another backdrop.
            owner.getChildren().clear();
            owner.getChildren().add(new Rectangle(100, 100, Color.RED));
            pixels = owner.snapshot(null, null).getPixelReader();
            assertEquals(0, pixels.getColor(80, 30).getGreen(), .01);
            var closeModal = GlassBackdrop.show(owner, null);
            close.run();
            assertNotSame(original, owner.getEffect());
            closeModal.run();
            assertSame(original, owner.getEffect());
            return null;
        });
        Platform.runLater(task);
        task.get(10, TimeUnit.SECONDS);
    }
}
