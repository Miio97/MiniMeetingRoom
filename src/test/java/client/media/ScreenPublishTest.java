package client.media;

import com.google.gson.JsonObject;
import common.meeting.*;
import common.signaling.SignalException;
import dev.onvoid.webrtc.media.video.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import java.util.List;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicReference;
import static org.junit.jupiter.api.Assertions.*;

class ScreenPublishTest {
    @Test void libraryMismatchIsNotReportedAsServerOutage() {
        var failure = new CompletionException(new NoSuchFieldError("rid"));
        assertEquals("MEDIA_LIBRARY_INCOMPATIBLE", CameraErrors.screenCode(failure));
        assertTrue(CameraErrors.screenMessage(failure).contains("không tương thích"));
    }

    @Test @EnabledOnOs(OS.WINDOWS)
    void preparedPreviewReachesScreenPublishAndPreservesServerRejection() throws Exception {
        support.FxTestSupport.start();
        var host = new ParticipantView("host", "Host", RoomRole.HOST,
                new MediaState(false, false, false, false, false, false));
        var room = new RoomSnapshot("room", "TEST", "Test", RoomStatus.ACTIVE, false, 10,
                "host", 1, List.of(host));
        var offer = new AtomicReference<JsonObject>();
        var screen = new ScreenCallController((type, body, id) -> {
            if ("SCREEN_PUBLISH".equals(type)) {
                offer.set(body);
                return CompletableFuture.failedFuture(new SignalException("SHARE_IN_USE"));
            }
            var state = new JsonObject();
            state.add("sources", new JsonObject());
            state.add("pausedSources", new JsonObject());
            return CompletableFuture.completedFuture(state);
        }, () -> room, () -> "host", true);
        try {
            screen.enter();
            screen.previewInput(() -> new VideoInput() {
                final CustomVideoSource source = new CustomVideoSource();
                public VideoTrackSource source() { return source; }
                public void start() {
                    var frame = new VideoFrame(NativeI420Buffer.allocate(640, 360), System.nanoTime());
                    try { source.pushFrame(frame); } finally { frame.release(); }
                }
                public void close() { source.dispose(); }
            }).get(10, TimeUnit.SECONDS);
            assertNull(offer.get(), "Local preview must not publish");
            var failure = assertThrows(ExecutionException.class,
                    () -> screen.publishPreparedScreen().get(20, TimeUnit.SECONDS));
            assertEquals("SHARE_IN_USE", CameraErrors.screenCode(failure));
            assertTrue(offer.get().get("sdp").getAsString().contains("m=video"));
            assertTrue(offer.get().has("simulcast"));
        } finally {
            screen.close();
            screen.closeComplete().get(15, TimeUnit.SECONDS);
        }
    }
}
