package client.UI;

import client.UI.components.*;
import client.media.*;
import client.meeting.MeetingSession;
import javafx.application.Platform;
import javafx.scene.Scene;
import javafx.scene.canvas.Canvas;
import javafx.scene.control.*;
import javafx.scene.input.*;
import javafx.stage.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.*;
import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.*;
import static org.junit.jupiter.api.Assertions.*;

@EnabledOnOs(OS.WINDOWS)
class ShareDrawingRegressionTest {
    @BeforeAll static void toolkit() throws Exception { support.FxTestSupport.start(); }
    private static void fx(Runnable action) throws Exception { var task = new FutureTask<>(action,null); Platform.runLater(task); task.get(15,TimeUnit.SECONDS); }
    private static MouseEvent mouse(javafx.event.EventType<MouseEvent> type, double x, double y, boolean down) {
        return new MouseEvent(type,x,y,x,y,MouseButton.PRIMARY,1,false,false,false,false,down,false,false,false,false,true,null);
    }
    @Test void drawingSurfaceReceivesPointerAndCannotCoverItsControls() throws Exception {
        var fixture = new Stage[1]; var ui = new FloatingShareControls[1]; var toolbar = new Stage[1]; var surface = new Stage[1];
        var session = new MeetingSession("test",Instant.now().plusSeconds(60), listener -> { throw new java.io.IOException("No network"); },ignored -> null);
        var controller = new ScreenCallController((type,body,id) -> CompletableFuture.failedFuture(new AssertionError("No network")), () -> null, () -> "self",true);
        try {
            fx(() -> {
                var window = new Stage(); fixture[0]=window; window.setTitle("Drawing-fixture-"+UUID.randomUUID());
                var display=Screen.getPrimary().getVisualBounds();
                window.setScene(new Scene(new Label("Nguồn chia sẻ kiểm thử"),display.getWidth()-80,display.getHeight()-60));
                // Keep the test source below the overlay but above unrelated desktop windows.
                window.setAlwaysOnTop(true);
                window.setX(40); window.setY(0); window.show();
                var choice = new ScreenVideoInput.Choice("test",WindowsDesktop.ownWindow(window.getTitle()),true);
                ui[0]=new FloatingShareControls(session,controller,() -> choice,() -> {},() -> {}); ui[0].show(); ui[0].setDrawing(true);
                toolbar[0]=Window.getWindows().stream().filter(Stage.class::isInstance).map(Stage.class::cast)
                        .filter(w -> "Điều khiển chia sẻ MiniMeeting".equals(w.getTitle())).findFirst().orElseThrow();
                surface[0]=(Stage)toolbar[0].getOwner();
                surface[0].toFront();
            });
            Thread.sleep(350); // Allow the transparent peer's pixels and native hit region to present.
            fx(() -> {
                long toolHandle=WindowsDesktop.ownWindow(toolbar[0].getTitle()), surfaceHandle=WindowsDesktop.ownWindow(surface[0].getTitle());
                assertEquals(toolHandle,WindowsDesktop.topLevelAt(toolHandle,.45,.20),"Drawing window must not cover main controls");
                assertEquals(toolHandle,WindowsDesktop.topLevelAt(toolHandle,.45,.80),"Drawing tools must remain clickable");
                assertEquals(surfaceHandle,WindowsDesktop.topLevelAt(surfaceHandle,.4,.6),"Blank drawing area must receive native mouse input");
                support.FxTestSupport.snapshot(toolbar[0].getScene().getRoot(),"target/floating-share-drawing.png");
                var overlay=(ScreenAnnotationOverlay)surface[0].getScene().getRoot();
                var canvas=overlay.getChildren().stream().filter(Canvas.class::isInstance).map(Canvas.class::cast).findFirst().orElseThrow();
                canvas.fireEvent(mouse(MouseEvent.MOUSE_PRESSED,120,120,true));
                canvas.fireEvent(mouse(MouseEvent.MOUSE_DRAGGED,180,160,true));
                canvas.fireEvent(mouse(MouseEvent.MOUSE_RELEASED,180,160,false));
                assertEquals(1,session.interaction().strokes("screen").size());
                assertTrue(session.interaction().strokes("screen").getFirst().points.size() >= 2);
                var operations=(Button)toolbar[0].getScene().lookup("#share-operations"); operations.fire(); operations.getContextMenu().hide();
            });
            Thread.sleep(150);
            fx(() -> {
                // Raising the source here could hide a drawing surface that still captures input.
                surface[0].toFront(); toolbar[0].toFront();
                long surfaceHandle=WindowsDesktop.ownWindow(surface[0].getTitle());
                assertEquals(WindowsDesktop.ownWindow(fixture[0].getTitle()),WindowsDesktop.topLevelAt(surfaceHandle,.4,.6),"Operation mode must release mouse to shared application");
                fixture[0].setIconified(true);
            });
            Thread.sleep(350);
            fx(() -> assertTrue(toolbar[0].isShowing(),"Controls must survive minimizing the shared window"));
        } finally {
            fx(() -> { if(ui[0]!=null)ui[0].close(); if(fixture[0]!=null)fixture[0].close(); controller.close(); session.close(); });
        }
    }
}
