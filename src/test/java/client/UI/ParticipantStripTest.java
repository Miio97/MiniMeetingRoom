package client.UI;

import client.UI.components.ParticipantStrip;
import javafx.application.Platform;
import javafx.scene.layout.Region;
import org.junit.jupiter.api.*;
import java.util.List;
import java.util.concurrent.*;
import static org.junit.jupiter.api.Assertions.*;

class ParticipantStripTest {
    @BeforeAll static void toolkit() throws Exception { support.FxTestSupport.start(); }
    private void fx(Runnable check) throws Exception {
        var task = new FutureTask<>(check, null); Platform.runLater(task); task.get(5, TimeUnit.SECONDS);
    }
    @Test void fewTilesKeepTheirSizeAndCenterInBothDirections() throws Exception {
        fx(() -> {
            for (boolean horizontal : List.of(true, false)) {
                var first = new Region(); var second = new Region();
                var strip = new ParticipantStrip(List.of(first, second), horizontal);
                strip.resize(horizontal ? 1000 : 176, horizontal ? 116 : 700);
                strip.layout();
                assertEquals(160, first.getWidth(), .01);
                assertEquals(100, first.getHeight(), .01);
                assertEquals(horizontal ? 336 : 8, first.getLayoutX(), .01);
                assertEquals(horizontal ? 8 : 246, first.getLayoutY(), .01);
                assertEquals(2, strip.getChildren().size());
            }
        });
    }
    @Test void fiveTilesShrinkToFitNarrowViewportWithoutOverflow() throws Exception {
        fx(() -> {
            var tiles = java.util.stream.IntStream.range(0,5).mapToObj(i -> new Region()).toList();
            var strip = new ParticipantStrip(tiles, true);
            strip.resize(390,116); strip.layout();
            assertTrue(tiles.getFirst().getWidth() <= 160);
            assertTrue(tiles.getLast().getLayoutX()+tiles.getLast().getWidth() <= 382);
            assertEquals(8, tiles.getFirst().getLayoutX(), .01);
        });
    }
}
