package client.media;

import client.effects.CameraEffects;
import dev.onvoid.webrtc.media.video.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import support.FxTestSupport;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.util.Base64;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

@EnabledOnOs(OS.WINDOWS)
class EffectsInputTest {
    private static final class Input implements VideoInput {
        CustomVideoSource source;
        public VideoTrackSource source() {
            if (source == null) source = new CustomVideoSource();
            return source;
        }
        public void start() {}
        public void close() { source.dispose(); }

        void send(int width) {
            var buffer = NativeI420Buffer.allocate(width, width * 9 / 16);
            try {
                for (var channel : new java.nio.ByteBuffer[]{
                        buffer.getDataY(), buffer.getDataU(), buffer.getDataV()})
                    while (channel.hasRemaining()) channel.put((byte) 128);
                source.pushFrame(new VideoFrame(buffer, System.nanoTime()));
            } finally {
                buffer.release();
            }
        }
    }

    @Test void cameraPassesThroughThenMasksEmptyRoomWithoutStickerPermission() throws Exception {
        FxTestSupport.start();
        var effects = new CameraEffects();
        var input = new Input();
        var red = new BufferedImage(32, 18, BufferedImage.TYPE_INT_RGB);
        for (int y = 0; y < 18; y++) for (int x = 0; x < 32; x++) red.setRGB(x, y, 0xff0000);
        var image = new ByteArrayOutputStream();
        ImageIO.write(red, "png", image);
        String url = "data:image/png;base64," + Base64.getEncoder().encodeToString(image.toByteArray());
        try (var session = new NativeVideoSession();
                var frames = new VideoFrameMailbox();
                var source = session.withEffects(input, effects, () -> false);
                var preview = session.preview(source, frames)) {
            source.start();
            var plain = new CompletableFuture<Integer>();
            var covered = new CompletableFuture<Integer>();
            frames.imageProperty().addListener((obs, old, value) -> {
                if (value == null) return;
                int pixel = value.getPixelReader().getArgb(5, 5);
                if (effects.settings().background() == null) plain.complete(pixel);
                else covered.complete(pixel);
            });
            input.send(320);
            int before = plain.get(5, TimeUnit.SECONDS);
            assertTrue((before & 255) > 100);
            effects.apply("{\"stickers\":[],\"background\":\"" + url + "\"}");
            for (int i = 0; i < 12; i++) {
                Thread.sleep(50);
                input.send(i < 6 ? 640 : 320);
            }
            int after = covered.get(5, TimeUnit.SECONDS);
            assertTrue(frames.receivedFrames() >= 12);
            assertTrue((after & 255) < 15 && ((after >> 16) & 255) > 230);
        }
    }
}
