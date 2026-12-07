package client.UI;

import client.UI.components.*;
import client.media.ScreenCallController;
import client.meeting.MeetingSession;
import javafx.application.Platform;
import javafx.scene.Scene;
import javafx.scene.SnapshotParameters;
import javafx.scene.canvas.Canvas;
import javafx.scene.paint.Color;
import javafx.stage.*;
import org.junit.jupiter.api.*;
import java.time.Instant;
import java.util.concurrent.*;
import static org.junit.jupiter.api.Assertions.*;

class FloatingShareClientTest {
    @Test void operationMenuMatchesDesignAndHiddenBarCanBeRestored() throws Exception {
        var ref=new FloatingShareControls[1]; var controller=new ScreenCallController((type,body,id)->CompletableFuture.failedFuture(new AssertionError("No network")),()->null,()->"self",true);
        var session=session(); var stage=new Stage[1]; var button=new javafx.scene.control.Button[1];
        try {
            fx(()->{
                ref[0]=new FloatingShareControls(session,controller,()->{},()->{}); ref[0].show();
                stage[0]=Window.getWindows().stream().filter(Stage.class::isInstance).map(Stage.class::cast).filter(w->"Điều khiển chia sẻ MiniMeeting".equals(w.getTitle())).findFirst().orElseThrow();
                button[0]=(javafx.scene.control.Button)stage[0].getScene().lookup("#share-operations"); button[0].fire();
            });
            Thread.sleep(100);
            fx(()->{
                var menu=button[0].getContextMenu();
                var names=menu.getItems().stream().map(javafx.scene.control.MenuItem::getText).toList();
                assertTrue(names.containsAll(java.util.List.of("Tạm dừng chia sẻ","Cho phép mọi người vẽ","Ẩn thanh điều khiển","Cài đặt âm thanh & nguồn","Dừng chia sẻ")));
                var popup=menu.getScene().getRoot(); popup.applyCss(); popup.layout(); support.FxTestSupport.snapshot(popup,"target/share-operations-menu.png");
                menu.getItems().stream().filter(i->"Ẩn thanh điều khiển".equals(i.getText())).findFirst().orElseThrow().fire(); menu.hide();
                var restore=(javafx.scene.control.Button)stage[0].getScene().lookup("#share-restore"); assertNotNull(restore); restore.fire();
                assertNotNull(stage[0].getScene().lookup("#share-main-controls"));
            });
        } finally { fx(()->{ if(ref[0]!=null)ref[0].close(); controller.close(); session.close(); }); }
    }
    @BeforeAll static void toolkit() throws Exception { support.FxTestSupport.start(); }
    private MeetingSession session() {
        return new MeetingSession("test", Instant.now().plusSeconds(60),
                listener -> { throw new java.io.IOException("No network"); }, ignored -> null);
    }
    private static void fx(Runnable action) throws Exception {
        var task = new FutureTask<>(action, null); Platform.runLater(task); task.get(15, TimeUnit.SECONDS);
    }

    @Test void desktopDrawModeHasAnInputSurfaceAndReleasesItInOperationMode() throws Exception {
        fx(() -> {
            var session = session();
            var overlay = new ScreenAnnotationOverlay(session, null, true);
            try {
                overlay.detachControls();
                new Scene(overlay, 800, 600); overlay.resize(800, 600); overlay.layout();
                var canvas = overlay.getChildren().stream().filter(Canvas.class::isInstance).map(Canvas.class::cast).findFirst().orElseThrow();
                var params = new SnapshotParameters(); params.setFill(Color.TRANSPARENT);
                overlay.drawing(true);
                assertFalse(canvas.isMouseTransparent());
                assertTrue(canvas.snapshot(params, null).getPixelReader().getColor(300, 200).getOpacity() > 0);
                overlay.drawing(false);
                assertTrue(canvas.isMouseTransparent());
                assertEquals(0, canvas.snapshot(params, null).getPixelReader().getColor(300, 200).getOpacity());
            } finally { overlay.close(); session.close(); }
        });
    }

    @Test void floatingToolbarIsCompactAndIndependentOfMainMeeting() throws Exception {
        fx(() -> {
            var session = session();
            var controller = new ScreenCallController((type, body, id) -> CompletableFuture.failedFuture(new AssertionError("No network")),
                    () -> null, () -> "self", true);
            var controls = new FloatingShareControls(session, controller, () -> {}, () -> {});
            try {
                controls.show();
                var stage = Window.getWindows().stream().filter(Stage.class::isInstance).map(Stage.class::cast)
                        .filter(w -> "Điều khiển chia sẻ MiniMeeting".equals(w.getTitle())).findFirst().orElseThrow();
                assertNotNull(stage.getOwner()); assertNull(((Stage) stage.getOwner()).getOwner()); assertTrue(stage.isAlwaysOnTop());
                assertTrue(stage.getWidth() <= 850); assertTrue(stage.getHeight() <= 240);
                var root = stage.getScene().getRoot(); root.applyCss(); root.layout();
                var image = root.snapshot(null, null);
                var buffered = new java.awt.image.BufferedImage((int) image.getWidth(), (int) image.getHeight(), java.awt.image.BufferedImage.TYPE_INT_ARGB);
                for (int y = 0; y < buffered.getHeight(); y++) for (int x = 0; x < buffered.getWidth(); x++)
                    buffered.setRGB(x, y, image.getPixelReader().getArgb(x, y));
                try { javax.imageio.ImageIO.write(buffered, "png", new java.io.File("target/floating-share-controls.png")); }
                catch (java.io.IOException failure) { throw new AssertionError(failure); }
            } finally { controls.close(); controller.close(); session.close(); }
        });
    }
}
