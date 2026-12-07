package client.UI;

import client.UI.components.*;
import client.auth.AuthClient;
import client.auth.DeviceSessionStore;
import client.filetransfer.FileTransferClient;
import client.meeting.MeetingSession;
import client.signalingapi.SignalingClient;
import common.auth.AuthResponse;
import common.auth.AuthUser;
import common.room.RoomInfo;
import com.google.gson.JsonObject;
import javafx.application.Platform;
import javafx.scene.Node;
import javafx.scene.Parent;
import javafx.scene.Scene;
import javafx.scene.canvas.Canvas;
import javafx.scene.control.ToggleButton;
import javafx.scene.image.Image;
import javafx.scene.image.WritableImage;
import javafx.scene.input.*;
import javafx.scene.layout.BorderPane;
import javafx.stage.Stage;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.BooleanSupplier;
import static org.junit.jupiter.api.Assertions.*;

/** Opt-in smoke check of the running server, using two existing device sessions.
 * Creates an isolated room and a small generated test image; never logs bearer tokens.
 */
@EnabledIfSystemProperty(named = "mmr.test.live.server", matches = "true")
class LiveWorkspaceServerTest {
    private static <T> T fx(Callable<T> action) throws Exception {
        var task = new FutureTask<>(action); Platform.runLater(task);
        return task.get(15, TimeUnit.SECONDS);
    }
    private static void await(BooleanSupplier condition, String message) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
        while (System.nanoTime() < deadline) {
            if (fx(condition::getAsBoolean)) return;
            Thread.sleep(50);
        }
        fail(message);
    }
    private static void stroke(Canvas canvas, double x1, double y1, double x2, double y2) {
        fireMouse(canvas,MouseEvent.MOUSE_PRESSED,x1,y1,true);
        fireMouse(canvas,MouseEvent.MOUSE_DRAGGED,x2,y2,true);
        fireMouse(canvas,MouseEvent.MOUSE_RELEASED,x2,y2,false);
    }
    private static void fireMouse(Canvas canvas, javafx.event.EventType<MouseEvent> type, double x, double y, boolean down) {
        var scene=canvas.localToScene(x,y);
        canvas.fireEvent(new MouseEvent(type,scene.getX(),scene.getY(),scene.getX(),scene.getY(),
                MouseButton.PRIMARY,1,false,false,false,false,down,false,false,false,false,true,
                new PickResult(canvas,scene.getX(),scene.getY())));
    }
    private static Canvas canvas(Node root) {
        if (root instanceof Canvas c) return c;
        if (root instanceof Parent p) for (Node child : p.getChildrenUnmodifiable()) {
            Canvas c = canvas(child); if(c != null) return c;
        }
        return null;
    }
    private static ToggleButton tool(Parent root, String label) {
        return root.lookupAll(".toggle-button").stream().filter(ToggleButton.class::isInstance)
                .map(ToggleButton.class::cast).filter(b -> label.equals(b.getText())).findFirst().orElseThrow();
    }
    private static JsonObject snapshot(MeetingSession session) throws Exception {
        var body = new JsonObject(); body.addProperty("after",0);
        return session.interact("INTERACTION_SYNC", body).get(20,TimeUnit.SECONDS);
    }
    @Test void imagePasteAndBothErasersSynchronizeThroughRunningServer() throws Exception {
        support.FxTestSupport.start();
        var directory = Path.of(System.getenv("LOCALAPPDATA"),"MiniMeetingRoom");
        var sessions = new ArrayList<DeviceSessionStore.SavedSession>();
        for (String filename : List.of("device-sessions.properties","device-sessions-2.properties")) {
            var saved = new DeviceSessionStore(directory.resolve(filename)).activeSession().orElseThrow();
            assertTrue(saved.expiresAt().isAfter(java.time.Instant.now()),"Saved session expired");
            sessions.add(saved);
        }
        assertNotEquals(sessions.get(0).userId(),sessions.get(1).userId(),"Two distinct existing accounts required");
        var managers = new SceneManager[2]; var windows = new Stage[2];
        var boards = new WhiteboardPane[2]; var images = new BoardImages[2];
        var overlays = new ScreenAnnotationOverlay[2];
        var previousClipboard = new HashMap<DataFormat,Object>();
        try {
            fx(() -> {
                var clipboard = Clipboard.getSystemClipboard();
                for (var format : clipboard.getContentTypes()) {
                    var value=clipboard.getContent(format); if(value!=null) previousClipboard.put(format,value);
                }
                for (int i=0;i<2;i++) {
                    var saved=sessions.get(i); var stage=new Stage(); windows[i]=stage;
                    stage.setTitle("Live workspace check - client "+(i+1));
                    managers[i]=new SceneManager(stage,new AuthClient(),new FileTransferClient(),
                            (token,expiry) -> new MeetingSession(token,expiry,SignalingClient::new,ignored -> null));
                    managers[i].acceptSession(AuthResponse.ok("Saved session",new AuthUser(saved.userId(),saved.username(),saved.displayName(),saved.email(),saved.emailVerified()),saved.token(),saved.expiresAt().toString()));
                }
                return null;
            });
            var created=new CompletableFuture<RoomInfo>();
            fx(() -> {managers[0].requestCreateRoom("Live whiteboard check "+System.currentTimeMillis(),"",4,false,created::complete,created::completeExceptionally);return null;});
            var room=created.get(35,TimeUnit.SECONDS);
            var joined=new CompletableFuture<RoomInfo>();
            fx(() -> {managers[1].requestJoinRoom(room.code(),"",joined::complete,joined::completeExceptionally);return null;});
            joined.get(35,TimeUnit.SECONDS);
            var sender=fx(managers[0]::sfuSession); var receiver=fx(managers[1]::sfuSession);
            System.out.println("LIVE_CHECK: two distinct clients joined the running server");
            fx(() -> {
                for(int i=0;i<2;i++) {
                    images[i]=new BoardImages(managers[i]);
                    boards[i]=new WhiteboardPane(managers[i].sfuSession(),() -> {},images[i]);
                    var scene=new Scene(boards[i],1000,650);
                    scene.getStylesheets().add(SceneManager.class.getResource("/styles/app.css").toExternalForm());
                    windows[i].setScene(scene); windows[i].show();
                    boards[i].applyCss(); boards[i].layout();
                }
                var generated=new WritableImage(160,90);
                for(int y=0;y<90;y++) for(int x=0;x<160;x++)
                    generated.getPixelWriter().setArgb(x,y,x<80 ? 0xff20b060 : 0xff8040d0);
                var content=new ClipboardContent(); content.putImage(generated);
                Clipboard.getSystemClipboard().setContent(content);
                boards[0].fireEvent(new KeyEvent(KeyEvent.KEY_PRESSED,"","",KeyCode.V,false,true,false,false));
                return null;
            });
            await(() -> receiver.interaction().strokes("board").stream().anyMatch(s -> "IMAGE".equals(s.kind)),"Image paste did not reach the second client");
            String fileId=receiver.interaction().strokes("board").stream().filter(s -> "IMAGE".equals(s.kind)).findFirst().orElseThrow().text;
            var downloaded=new Image[1]; var downloadError=new String[1];
            await(() -> { downloaded[0]=images[1].get(fileId,() -> {},message -> downloadError[0]=message); return downloaded[0]!=null; },"Receiver could not download the pasted image");
            assertNull(downloadError[0]);
            assertEquals(160,downloaded[0].getWidth()); assertEquals(90,downloaded[0].getHeight());
            assertEquals(0xff20b060,downloaded[0].getPixelReader().getArgb(10,10));
            assertEquals(0xff8040d0,downloaded[0].getPixelReader().getArgb(150,80));
            assertEquals("IMAGE",snapshot(sender).getAsJsonArray("strokes").get(0).getAsJsonObject().get("kind").getAsString());
            fx(() -> {for(int i=0;i<2;i++) support.FxTestSupport.snapshot(boards[i],"target/live-board-client"+(i+1)+".png");return null;});
            System.out.println("LIVE_CHECK: clipboard image uploaded, accepted by server, downloaded and decoded by receiver");

            fx(() -> {tool(boards[0],"Bút").fire();stroke(canvas(boards[0]),650,250,800,250);return null;});
            await(() -> receiver.interaction().strokes("board").stream().anyMatch(s -> "PEN".equals(s.kind) && !s.eraser),"Board pen did not synchronize");
            fx(() -> {tool(boards[0],"Tẩy").fire();stroke(canvas(boards[0]),725,230,725,270);return null;});
            await(() -> receiver.interaction().strokes("board").stream().anyMatch(s -> s.eraser),"Board eraser did not synchronize");
            assertTrue(snapshot(sender).getAsJsonArray("strokes").asList().stream().anyMatch(s -> s.getAsJsonObject().get("eraser").getAsBoolean()));
            fx(() -> {
                for(int i=0;i<2;i++) {
                    support.FxTestSupport.snapshot(boards[i],"target/live-board-erased-client"+(i+1)+".png");
                    var pixels=canvas(boards[i]).snapshot(null,null).getPixelReader();
                    assertEquals(0xffffff,pixels.getArgb(725,250)&0xffffff,"Eraser must clear the crossing pixels");
                    assertNotEquals(0xffffff,pixels.getArgb(700,250)&0xffffff,"Untouched part of the pen must remain");
                }
                return null;
            });
            System.out.println("LIVE_CHECK: whiteboard pen and eraser synchronized and stored on server");

            fx(() -> {
                for(int i=0;i<2;i++) {
                    overlays[i]=new ScreenAnnotationOverlay(managers[i].sfuSession(),null,true);
                    overlays[i].detachControls(); overlays[i].drawing(true);
                    var root=new BorderPane(overlays[i]); root.setTop(overlays[i].drawingTools(() -> {}));
                    windows[i].getScene().setRoot(root); root.applyCss();root.layout();
                }
                stroke(canvas(overlays[0]),120,120,180,160);return null;
            });
            await(() -> receiver.interaction().strokes("screen").size()==1 && receiver.interaction().strokes("screen").getFirst().points.size()>=2,"First screen stroke did not synchronize");
            fx(() -> {stroke(canvas(overlays[0]),350,250,420,300);return null;});
            await(() -> receiver.interaction().strokes("screen").size()==2 && receiver.interaction().strokes("screen").getLast().points.size()>=2,"Second screen stroke did not synchronize");
            String erasedId=sender.interaction().strokes("screen").getFirst().id;
            String retainedId=sender.interaction().strokes("screen").getLast().id;
            fx(() -> {
                ((ToggleButton)windows[0].getScene().lookup("#share-tool-eraser")).fire();
                stroke(canvas(overlays[0]),150,140,150,140); return null;
            });
            await(() -> sender.interaction().strokes("screen").size()==1 && receiver.interaction().strokes("screen").size()==1,"Screen eraser did not complete on both clients");
            assertEquals(retainedId,receiver.interaction().strokes("screen").getFirst().id);
            assertFalse(receiver.interaction().strokes("screen").stream().anyMatch(s -> erasedId.equals(s.id)));
            var stored=snapshot(sender).getAsJsonArray("screenStrokes");
            assertEquals(1,stored.size());assertEquals(retainedId,stored.get(0).getAsJsonObject().get("id").getAsString());
            fx(() -> {
                assertEquals("",overlays[0].errorProperty().get()); assertEquals("",overlays[1].errorProperty().get());
                for(int i=0;i<2;i++) support.FxTestSupport.snapshot(windows[i].getScene().getRoot(),"target/live-screen-erased-client"+(i+1)+".png");
                return null;
            });
            System.out.println("LIVE_CHECK: WB_ERASE succeeded; targeted screen stroke removed on both clients and server; other stroke retained");
        } finally {
            for(int i=1;i>=0;i--) if(managers[i]!=null) {
                var manager=managers[i];
                try {fx(manager::sfuSession).leave().get(20,TimeUnit.SECONDS);} catch(Exception ignored) {}
            }
            fx(() -> {
                for(int i=0;i<2;i++) {
                    if(overlays[i]!=null) overlays[i].close(); if(boards[i]!=null) boards[i].close();
                    if(images[i]!=null) images[i].close(); if(managers[i]!=null) managers[i].shutdown();
                    if(windows[i]!=null) windows[i].close();
                }
                Clipboard.getSystemClipboard().setContent(previousClipboard);return null;
            });
        }
    }
}
