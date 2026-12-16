package client.recording;

import javafx.application.Platform;
import javafx.scene.Scene;
import javafx.scene.layout.Background;
import javafx.scene.layout.Pane;
import javafx.scene.paint.Color;
import javafx.scene.shape.Rectangle;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import java.util.concurrent.*;
import static org.junit.jupiter.api.Assertions.*;

class MeetingFrameCaptureTest {
    @BeforeAll static void init() throws Exception { support.FxTestSupport.start(); }
    static <T> T fx(Callable<T> task) throws Exception {
        var future = new FutureTask<>(task); Platform.runLater(future); return future.get(15, TimeUnit.SECONDS);
    }
    static Pane scene(double width, double height) {
        var content = new Pane(new Rectangle(width / 2, height, Color.RED), new Rectangle(width / 2, height, Color.LIME));
        content.getChildren().get(1).setLayoutX(width / 2);
        content.setPrefSize(width, height); content.resize(width, height);
        return content;
    }
    static int rgb(byte[] frame, RecordingProfile profile, int x, int y) {
        int at = (y * profile.width + x) * 4;
        return (frame[at + 2] & 255) << 16 | (frame[at + 1] & 255) << 8 | frame[at] & 255;
    }
    @Test void recordsActualScenePixelsInsteadOfAllBlack() throws Exception {
        fx(() -> {
            var source = scene(960, 540); new Scene(source); source.applyCss(); source.layout();
            var frame = MeetingFrameCapture.capture(source, RecordingProfile.BALANCED);
            assertEquals(0xff0000, rgb(frame, RecordingProfile.BALANCED, 320, 360), "Left camera/source must be red");
            assertEquals(0x00ff00, rgb(frame, RecordingProfile.BALANCED, 960, 360), "Right camera/source must be green");
            return null;
        });
    }
    @Test void preservesAspectRatioAndExcludesParentSidebarWhenSourceIsOffset() throws Exception {
        fx(() -> {
            var source = scene(400, 400); source.relocate(200, 80);
            var parent = new Pane(new Rectangle(900, 650, Color.BLUE), source); new Scene(parent,900,650);
            parent.setBackground(Background.fill(Color.web("#f7f8fc")));
            parent.applyCss(); parent.layout();
            var frame = MeetingFrameCapture.capture(source, RecordingProfile.BALANCED);
            assertEquals(0xf7f8fc, rgb(frame, RecordingProfile.BALANCED, 20, 360), "Left margin");
            assertEquals(0xff0000, rgb(frame, RecordingProfile.BALANCED, 460, 360));
            assertEquals(0x00ff00, rgb(frame, RecordingProfile.BALANCED, 820, 360));
            assertEquals(0xf7f8fc, rgb(frame, RecordingProfile.BALANCED, 1260, 360), "Right margin");
            parent.setBackground(Background.fill(Color.web("#0f1117")));
            frame = MeetingFrameCapture.capture(source, RecordingProfile.BALANCED);
            assertEquals(0x0f1117, rgb(frame, RecordingProfile.BALANCED, 20, 360));
            return null;
        });
    }

    @Test void shareUsesFullSourceAndReflowsTilesWithoutStretchingOrCropping() throws Exception {
        fx(() -> {
            var stage = scene(640, 360);
            var root = new Pane(stage);
            root.setBackground(Background.fill(Color.web("#f7f8fc")));
            new Scene(root);
            var compositor = new MeetingFrameCapture();
            var tile = new Rectangle(160, 100, Color.BLUE);
            var profile = RecordingProfile.BALANCED;
            var wide = scene(960, 400).snapshot(null, null);
            var share = new MeetingFrameCapture.Share(() -> wide, "Toàn", java.util.List.of(tile));
            var frame = compositor.compose(stage, profile, share);
            assertEquals(0xf7f8fc, rgb(frame, profile, 640, 10));
            assertEquals(0xff0000, rgb(frame, profile, 2, 50), "Left edge at full width");
            assertEquals(0x00ff00, rgb(frame, profile, 1277, 576), "Bottom right edge");
            assertEquals(0xf7f8fc, rgb(frame, profile, 1277, 583), "1280 x 533 at 2.4:1");
            assertEquals(0x0000ff, rgb(frame, profile, 710, 630), "Tile below wide share");
            root.setBackground(Background.fill(Color.web("#0f1117")));
            var tall = scene(300, 600).snapshot(null, null);
            share = new MeetingFrameCapture.Share(() -> tall, "Toàn", java.util.List.of(tile));
            frame = compositor.compose(stage, profile, share);
            assertEquals(0x0f1117, rgb(frame, profile, 372, 360));
            assertEquals(0xff0000, rgb(frame, profile, 379, 2));
            assertEquals(0x00ff00, rgb(frame, profile, 734, 717), "360 x 720 at 1:2");
            assertEquals(0x0000ff, rgb(frame, profile, 820, 370), "Tile next to portrait share");
            frame = compositor.compose(stage, profile, null);
            assertEquals(0xff0000, rgb(frame, profile, 10, 50), "Return to stage after sharing");
            assertEquals(0x00ff00, rgb(frame, profile, 1277, 718));
            return null;
        });
    }
}
