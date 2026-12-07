package client.media;

import client.auth.DeviceSessionStore;
import client.meeting.MeetingSession;
import client.signalingapi.SignalingClient;
import common.meeting.CreateRoomParams;
import javafx.application.Platform;
import javafx.scene.Scene;
import javafx.scene.control.Label;
import javafx.scene.layout.StackPane;
import javafx.scene.paint.Color;
import javafx.stage.Stage;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.*;
import java.nio.file.Path;
import java.util.UUID;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import java.util.function.BooleanSupplier;
import static org.junit.jupiter.api.Assertions.*;

/** Explicit live check: uses the running server and one existing saved account. */
@EnabledOnOs(OS.WINDOWS)
@EnabledIfSystemProperty(named="mmr.test.live.server", matches="true")
class LiveScreenSourceSwitchTest {
    private static <T> T fx(Callable<T> action) throws Exception {
        var task=new FutureTask<>(action);Platform.runLater(task);return task.get(15,TimeUnit.SECONDS);
    }
    private static void await(BooleanSupplier ready,String message) throws Exception {
        long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(20);
        while(System.nanoTime()<deadline) {if(fx(ready::getAsBoolean))return;Thread.sleep(60);}
        fail(message);
    }
    private static boolean color(ScreenCallController screen,String self,boolean green) {
        var image=screen.frames(self).imageProperty().get();if(image==null)return false;
        var color=image.getPixelReader().getColor((int)image.getWidth()/2,(int)image.getHeight()/2);
        return green ? color.getGreen()>.5 && color.getRed()<.4 : color.getRed()>.35 && color.getBlue()>.5 && color.getGreen()<.4;
    }
    @Test void swapsCaptureWithoutRepublishingAndRetainsSourceIfNewWindowCannotCapture() throws Exception {
        support.FxTestSupport.start();
        var saved=new DeviceSessionStore(Path.of(System.getenv("LOCALAPPDATA"),"MiniMeetingRoom","device-sessions.properties")).activeSession().orElseThrow();
        var owner=new MeetingSession(saved.token(),saved.expiresAt(),SignalingClient::new,ignored -> null);
        var publish=new AtomicInteger();var stop=new AtomicInteger();
        var publication=new AtomicReference<String>();var controller=new ScreenCallController[1];var windows=new Stage[2];
        try {
            owner.create(new CreateRoomParams("Live source switch "+UUID.randomUUID(),"",3,false)).get(25,TimeUnit.SECONDS);
            owner.join(false,false).get(25,TimeUnit.SECONDS);
            var choices=fx(() -> {
                var result=new ScreenVideoInput.Choice[2];
                for(int i=0;i<2;i++) {
                    var stage=new Stage();windows[i]=stage;stage.setTitle("Source-switch-fixture-"+i+"-"+UUID.randomUUID());
                    var root=new StackPane(new Label(i==0 ? "Nguồn A" : "Nguồn B"));
                    root.setStyle("-fx-background-color: "+(i==0 ? "#20b060" : "#8040d0")+";");
                    stage.setScene(new Scene(root,640,360));stage.setX(i==0 ? 50 : 750);stage.setY(180);stage.show();
                    result[i]=new ScreenVideoInput.Choice(stage.getTitle(),WindowsDesktop.ownWindow(stage.getTitle()),true);
                }
                return result;
            });
            controller[0]=new ScreenCallController((type,body,id) -> {
                if("SCREEN_PUBLISH".equals(type))publish.incrementAndGet();
                if("SCREEN_STOP".equals(type))stop.incrementAndGet();
                return owner.videoRequest(type,body,id).thenApply(reply -> {
                    if("SCREEN_PUBLISH".equals(type))publication.set(reply.get("transport").getAsString());return reply;
                });
            },owner::snapshot,owner::selfParticipantId,false);
            var screen=controller[0];screen.enter();screen.controlConnected(true);
            screen.toggle(choices[0]).get(25,TimeUnit.SECONDS);
            await(() -> color(screen,owner.selfParticipantId(),true),"Initial capture did not show source A");
            assertEquals(1,publish.get());assertNotNull(publication.get());
            var switchedOff=new AtomicBoolean();
            fx(() -> {screen.requestedProperty().addListener((o,a,b) -> {if(!b)switchedOff.set(true);});return null;});
            screen.setSharingPaused(true).get(10,TimeUnit.SECONDS);
            screen.changeSource(choices[1]).get(15,TimeUnit.SECONDS);
            await(() -> color(screen,owner.selfParticipantId(),false),"Replacement capture did not show source B");
            assertEquals(choices[1],screen.selectedSource());assertEquals(1,publish.get());assertEquals(0,stop.get());
            assertFalse(switchedOff.get());assertTrue(fx(() -> screen.sharingPausedProperty().get()));
            assertFalse(fx(() -> screen.systemAudioEnabledProperty().get()));
            screen.setSharingPaused(false).get(10,TimeUnit.SECONDS);
            var failed=assertThrows(ExecutionException.class,() -> screen.changeSource(new ScreenVideoInput.Choice("Closed window",Long.MAX_VALUE,true)).get(15,TimeUnit.SECONDS));
            assertNotNull(failed.getCause());assertEquals(choices[1],screen.selectedSource());
            assertEquals(1,publish.get());assertEquals(0,stop.get());assertTrue(fx(() -> screen.requestedProperty().get()));
            await(() -> color(screen,owner.selfParticipantId(),false),"Old capture must continue after a bad source is selected");
            boolean confirmed=false;long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(10);
            while(System.nanoTime()<deadline) {
                var state=owner.videoRequest("SCREEN_STATE",new com.google.gson.JsonObject(),UUID.randomUUID().toString()).get(15,TimeUnit.SECONDS);
                if(state.has("publication") && publication.get().equals(state.get("publication").getAsString())) {confirmed=true;break;}
                Thread.sleep(150);
            }
            assertTrue(confirmed,"The same publication must still deliver RTP after changing source");
            fx(() -> {
                var view=new javafx.scene.image.ImageView(screen.frames(owner.selfParticipantId()).imageProperty().get());
                support.FxTestSupport.snapshot(view,"target/live-source-switched.png");return null;
            });
            System.out.println("LIVE_SOURCE_SWITCH: A -> B, same publication, sharing/pause preserved, unavailable source leaves B running");
        } finally {
            if(controller[0]!=null) {controller[0].close();controller[0].closeComplete().get(20,TimeUnit.SECONDS);}
            try {owner.leave().get(20,TimeUnit.SECONDS);} finally {owner.close();}
            fx(() -> {for(var window:windows)if(window!=null)window.close();return null;});
        }
    }
}
