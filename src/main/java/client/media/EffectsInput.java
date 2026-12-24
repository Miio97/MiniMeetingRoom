package client.media;

import client.effects.CameraEffects;
import client.effects.CameraEffects.*;
import client.effects.MediaPipe;
import dev.onvoid.webrtc.PeerConnectionFactory;
import dev.onvoid.webrtc.media.FourCC;
import dev.onvoid.webrtc.media.video.*;

import java.awt.*;
import java.awt.image.BufferedImage;
import java.awt.image.DataBufferInt;
import java.nio.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;

/** The encoder and local preview share the same output. Never queue up camera frames for inference. */
final class EffectsInput implements VideoInput, VideoTrackSink {
    private record Result(Settings settings, long captured, MediaPipe.Detection detection, Sticker sticker) {}

    private final VideoInput input;
    private final CameraEffects effects;
    private final BooleanSupplier permission;
    private final VideoTrack camera;
    private final CustomVideoSource output = new CustomVideoSource();
    private final ExecutorService worker = Executors.newSingleThreadExecutor(
            Thread.ofPlatform().daemon().name("camera-effects").factory());
    private final AtomicBoolean busy = new AtomicBoolean(), closed = new AtomicBoolean();
    private volatile Result latest;
    private MediaPipe detector;
    private boolean masking;
    private Trigger trigger = new Trigger();
    private BufferedImage image, backdrop, original;
    private byte[] pixels;
    private volatile long retryAfter, nextCheck;

    EffectsInput(PeerConnectionFactory factory, VideoInput input, CameraEffects effects, BooleanSupplier permission) {
        this.input = input;
        this.effects = effects;
        this.permission = permission;
        camera = factory.createVideoTrack("effects-camera", input.source());
        camera.addSink(this);
    }

    @Override public VideoTrackSource source() { return output; }
    @Override public int width() { return input.width(); }
    @Override public int height() { return input.height(); }
    @Override public int fps() { return input.fps(); }
    @Override public void start() { input.start(); }

    @Override public void onVideoFrame(VideoFrame frame) {
        try {
            if (closed.get()) return;
            Settings settings = effects.settings();
            boolean allowed = permission.getAsBoolean();
            boolean face = effects.checkFace, palm = effects.checkPalm;
            if (!settings.active(allowed) && !face && !palm) {
                output.pushFrame(frame);
                return;
            }
            long now = System.nanoTime() / 1_000_000;
            if ((settings.face(allowed) || settings.pose(allowed) || ((face || palm) && now >= nextCheck))
                    && now >= retryAfter && busy.compareAndSet(false, true)) {
                nextCheck = now + 150;
                try {
                    int w = frame.buffer.getWidth(), h = frame.buffer.getHeight();
                    int sw = Math.min(480, w), sh = Math.max(2, (h * sw / w) & ~1);
                    byte[] rgba = new byte[sw * sh * 4];
                    boolean resize = w != sw || h != sh;
                    var small = resize ? frame.buffer.cropAndScale(0, 0, w, h, sw, sh) : frame.buffer;
                    try {
                        VideoBufferConverter.convertFromI420(small, rgba, FourCC.ABGR);
                    } finally {
                        if (resize) small.release();
                    }
                    worker.execute(() -> detect(settings, allowed, rgba, sw, sh, now, face, palm));
                } catch (Exception e) {
                    busy.set(false);
                    throw e;
                }
            }
            Result result = latest;
            if (result != null && (result.settings != settings || now - result.captured > 260)) result = null;
            if (settings.filter() == null && settings.background() == null && (result == null || result.sticker == null))
                output.pushFrame(frame);
            else render(frame, settings, result, allowed);
        } catch (Exception | LinkageError error) {
            System.err.println("Camera composition failed: " + error.getMessage());
        } finally {
            frame.release();
        }
    }

    private void detect(Settings settings, boolean allowed, byte[] rgba, int w, int h, long now, boolean face, boolean palm) {
        try {
            boolean mask = settings.background() != null;
            if (detector != null && masking != mask) {
                detector.close();
                detector = null;
            }
            if (detector == null) detector = new MediaPipe(mask);
            masking = mask;
            var detection = detector.detect(rgba, w, h, palm || settings.hands(allowed),
                    settings.pose(allowed), face || settings.face(allowed));
            if ((face || palm) && !closed.get() && face == effects.checkFace && palm == effects.checkPalm) {
                boolean open = detection.hands().stream().anyMatch(hand ->
                        "Open_Palm".equals(hand.gesture()) && hand.score() >= .65);
                effects.observation = new client.assistant.Assistant.Frame(now, detection.face() != null, open);
            }
            if (latest == null || latest.settings != settings || !allowed || now - latest.captured > 350)
                trigger = new Trigger();
            Sticker sticker = allowed ? trigger.update(settings, detection, now) : null;
            latest = new Result(settings, now, detection, sticker);
        } catch (Exception | LinkageError failure) {
            retryAfter = now + 5000;
            System.err.println("MediaPipe unavailable: " + failure.getMessage());
        } finally {
            busy.set(false);
        }
    }

    private void render(VideoFrame frame, Settings settings, Result result, boolean allowed) throws Exception {
        BufferedImage background = settings.background();
        int w = frame.buffer.getWidth(), h = frame.buffer.getHeight();
        if (image == null || image.getWidth() != w || image.getHeight() != h) {
            image = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
            pixels = new byte[w * h * 4];
            original = null;
        }
        VideoBufferConverter.convertFromI420(frame.buffer, pixels, FourCC.ARGB);
        IntBuffer colors = ByteBuffer.wrap(pixels).order(ByteOrder.LITTLE_ENDIAN).asIntBuffer();
        int[] data = ((DataBufferInt) image.getRaster().getDataBuffer()).getData();
        colors.get(0, data);
        if (background != null) {
            if (original != background) {
                backdrop = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
                Graphics2D g = backdrop.createGraphics();
                g.drawImage(background, 0, 0, w, h, null);
                g.dispose();
                original = background;
            }
            int[] bg = ((DataBufferInt) backdrop.getRaster().getDataBuffer()).getData();
            var detection = result == null ? null : result.detection;
            if (detection == null || detection.mask() == null) System.arraycopy(bg, 0, data, 0, bg.length);
            else for (int y = 0; y < h; y++) {
                int row = y * detection.height() / h * detection.width();
                for (int x = 0; x < w; x++) {
                    if (detection.mask()[row + x * detection.width() / w] < .5f)
                        data[y * w + x] = bg[y * w + x];
                }
            }
        }
        var face = result == null ? null : result.detection.face();
        if (settings.filter() != null) settings.filter().render(image, face);
        if (allowed && result != null && result.sticker != null) {
            var points = result.detection.pose();
            if (face != null) {
                points = new MediaPipe.Point[6];
                points[2] = face.middle(33, 133);
                points[5] = face.middle(362, 263);
            }
            overlay(image, result.sticker, points);
        }
        colors.put(0, data);
        var buffer = NativeI420Buffer.allocate(w, h);
        try {
            VideoBufferConverter.convertToI420(pixels, buffer, FourCC.ARGB);
            output.pushFrame(new VideoFrame(buffer, frame.rotation, frame.timestampNs));
        } finally {
            buffer.release();
        }
    }

    static void overlay(BufferedImage frame, Sticker sticker, MediaPipe.Point[] pose) {
        if (pose.length < 6 || pose[2].visibility() < .5 || pose[5].visibility() < .5) return;
        int w = frame.getWidth(), h = frame.getHeight();
        var left = pose[2].x() < pose[5].x() ? pose[2] : pose[5];
        var right = left == pose[2] ? pose[5] : pose[2];
        double dx = w * (right.x() - left.x()), dy = h * (right.y() - left.y());
        double eyes = Math.hypot(dx, dy);
        if (eyes < 3) return;
        int width = (int) Math.round(eyes * 3.2 * sticker.scale());
        int height = width * sticker.image().getHeight() / sticker.image().getWidth();
        int offset = (int) (eyes * switch (sticker.anchor()) {
            case "top" -> -1.65;
            case "face" -> .55;
            default -> 0;
        });
        Graphics2D g = frame.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
        g.translate(w * (left.x() + right.x()) / 2, h * (left.y() + right.y()) / 2);
        g.rotate(Math.atan2(dy, dx));
        g.drawImage(sticker.image(), -width / 2, offset - height / 2, width, height, null);
        g.dispose();
    }

    @Override public void close() {
        if (!closed.compareAndSet(false, true)) return;
        effects.observation = null;
        camera.removeSink(this);
        camera.dispose();
        input.close();
        output.dispose();
        worker.execute(() -> { if (detector != null) detector.close(); });
        worker.shutdown();
    }
}
