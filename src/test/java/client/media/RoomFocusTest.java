package client.media;

import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.*;

class RoomFocusTest {
    @TempDir Path temp;

    @BeforeAll static void toolkit() throws Exception { support.FxTestSupport.start(); }

    private final AtomicInteger starts = new AtomicInteger();
    private final VideoCallController.Signaling signaling =
            (type, body, id) -> { throw new AssertionError("Unexpected " + type); };

    private AudioCallController microphone() throws Exception {
        var consent = new MicrophoneConsentStore(temp.resolve("audio.properties"));
        consent.access(true);
        // In the preview stage the controller prepares the device without publishing.
        return new AudioCallController(signaling, () -> null, () -> "self", true, consent,
                (headless, capture, mic, speaker) -> { starts.incrementAndGet(); return null; });
    }

    @Test void restoresOnlyAnEnabledMicAndRejectsBackgroundToggles() throws Exception {
        try (var mic = microphone()) {
            mic.toggle().get(5, TimeUnit.SECONDS);
            mic.roomFocus(false).get(5, TimeUnit.SECONDS);
            assertThrows(CancellationException.class, () -> mic.toggle().join());
            mic.roomFocus(true).get(5, TimeUnit.SECONDS);
            assertEquals(2, starts.get());
            mic.toggle().get(5, TimeUnit.SECONDS);
            mic.roomFocus(false).get(5, TimeUnit.SECONDS);
            mic.roomFocus(true).get(5, TimeUnit.SECONDS);
            assertEquals(2, starts.get(), "Manual mute must survive a tab switch");
        }
    }

    @Test void hostStopAndReconnectionClearSavedMicIntent() throws Exception {
        try (var mic = microphone()) {
            mic.toggle().get(5, TimeUnit.SECONDS);
            mic.roomFocus(false).get(5, TimeUnit.SECONDS);
            mic.hostStopped();
            mic.roomFocus(true).get(5, TimeUnit.SECONDS);
            assertEquals(1, starts.get());
            mic.toggle().get(5, TimeUnit.SECONDS);
            mic.roomFocus(false).get(5, TimeUnit.SECONDS);
            mic.controlConnected(false);
            mic.controlConnected(true);
            mic.roomFocus(true).get(5, TimeUnit.SECONDS);
            assertEquals(2, starts.get());
        }
    }

    @Test void switchingDuringStartupDoesNotRetryUntilForeground() throws Exception {
        var consent = new MicrophoneConsentStore(temp.resolve("slow.properties"));
        consent.access(true);
        var starting = new CompletableFuture<Void>();
        var release = new CompletableFuture<Void>();
        try (var mic = new AudioCallController(signaling, () -> null, () -> "self", true, consent,
                (headless, capture, device, speaker) -> {
                    starts.incrementAndGet();
                    starting.complete(null);
                    release.orTimeout(5, TimeUnit.SECONDS).join();
                    return null;
                })) {
            var activation = mic.toggle();
            starting.get(5, TimeUnit.SECONDS);
            var stopped = mic.roomFocus(false);
            assertFalse(stopped.isDone());
            release.complete(null);
            stopped.get(5, TimeUnit.SECONDS);
            activation.get(5, TimeUnit.SECONDS);
            assertEquals(1, starts.get());
            mic.roomFocus(true).get(5, TimeUnit.SECONDS);
            assertEquals(2, starts.get());
        } finally {
            release.complete(null);
        }
    }

    @Test void backgroundCannotStartCameraOrPreview() throws Exception {
        try (var video = new VideoCallController(signaling, () -> null, () -> "self",
                new CameraConsentStore(temp.resolve("camera.properties")), List::of, true,
                new MicrophoneConsentStore(temp.resolve("mic.properties")))) {
            video.roomFocus(false).get(5, TimeUnit.SECONDS);
            assertThrows(CancellationException.class, () -> video.toggleSelectedCamera().join());
            assertThrows(CancellationException.class, () -> video.toggleCamera(null, true).join());
            assertThrows(CancellationException.class, () -> video.toggleInput(() -> null, true).join());
            video.roomFocus(true).get(5, TimeUnit.SECONDS);
        }
    }
}
