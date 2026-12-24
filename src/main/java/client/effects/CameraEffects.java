package client.effects;

import client.effects.MediaPipe.*;
import com.google.gson.Gson;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.*;
import java.util.*;

/** One user's selections for one preview or meeting. Permission is checked separately on every frame. */
public final class CameraEffects {
    public volatile boolean checkFace, checkPalm;
    public volatile client.assistant.Assistant.Frame observation;
    private record Asset(String id, String src, String trigger, double[][] samples, double scale, String anchor) {}
    private record Selection(String manual, boolean auto, List<Asset> stickers, String background,
                             VideoFilter.Recipe filter) {}
    public record Sticker(BufferedImage image, String trigger, double[][] samples, double scale, String anchor) {}
    public record Settings(Sticker manual, List<Sticker> triggers, BufferedImage background, VideoFilter filter) {
        public Settings(Sticker manual, List<Sticker> triggers, BufferedImage background) {
            this(manual, triggers, background, null);
        }
        public boolean face(boolean allowed) {
            return filter != null && filter.needsFace()
                    || allowed && triggers.stream().anyMatch(s -> s.trigger.startsWith("Face_"));
        }
        public boolean hands(boolean allowed) {
            return allowed && triggers.stream().anyMatch(s -> !s.trigger.startsWith("Face_"));
        }
        public boolean pose(boolean allowed) {
            return background != null || allowed && ((!face(true) && (manual != null || !triggers.isEmpty()))
                    || triggers.stream().anyMatch(s -> "custom".equals(s.trigger)));
        }
        public boolean active(boolean allowed) {
            return filter != null || background != null || (allowed && (manual != null || !triggers.isEmpty()));
        }
    }

    private volatile Settings settings = new Settings(null, List.of(), null);

    public Settings settings() {
        return settings;
    }

    public void apply(String json) throws IOException {
        Selection selection = new Gson().fromJson(json, Selection.class);
        Sticker manual = null;
        List<Sticker> triggers = new ArrayList<>();
        for (Asset item : selection.stickers) {
            boolean automatic = selection.auto && !item.trigger.isEmpty();
            if (!automatic && !item.id.equals(selection.manual)) continue;
            Sticker sticker = new Sticker(decode(item.src), item.trigger, item.samples, item.scale, item.anchor);
            if (item.id.equals(selection.manual)) manual = sticker;
            if (automatic) triggers.add(sticker);
        }
        settings = new Settings(manual, List.copyOf(triggers),
                selection.background.isEmpty() ? null : decode(selection.background),
                selection.filter == null || selection.filter.amount() <= 0 ? null : new VideoFilter(selection.filter));
    }

    public static BufferedImage decode(String src) throws IOException {
        if (!src.startsWith("data:image/png;base64,") && !src.startsWith("data:image/jpeg;base64,"))
            throw new IOException("Invalid image type");
        byte[] bytes = Base64.getDecoder().decode(src.substring(src.indexOf(',') + 1));
        BufferedImage image = ImageIO.read(new ByteArrayInputStream(bytes));
        if (image == null) throw new IOException("Invalid image");
        return image;
    }

    /** Relative to shoulder centre and width. Hand shape uses a separate, palm-sized scale. */
    public static double[] features(Detection frame) {
        Point[] p = frame.pose();
        if (p.length < 17 || p[0].visibility() < .5 || p[11].visibility() < .5 || p[12].visibility() < .5)
            return null;
        double aspect = (double) frame.height() / frame.width();
        double cx = (p[11].x() + p[12].x()) / 2, cy = (p[11].y() + p[12].y()) / 2;
        double span = Math.hypot(p[11].x() - p[12].x(), (p[11].y() - p[12].y()) * aspect);
        if (span < .06) return null;
        double[] result = new double[10 + 12 * frame.hands().size()];
        int i = 0;
        for (int index : new int[]{0, 13, 14, 15, 16}) {
            boolean visible = p[index].visibility() >= .45;
            result[i++] = visible ? (p[index].x() - cx) / span : 0;
            result[i++] = visible ? (p[index].y() - cy) * aspect / span : 0;
        }
        for (Hand hand : frame.hands().stream().sorted(Comparator.comparingDouble(h -> h.points()[0].x())).toList()) {
            Point[] h = hand.points();
            result[i++] = (h[0].x() - cx) / span;
            result[i++] = (h[0].y() - cy) * aspect / span;
            double palm = Math.max(.01, Math.hypot(h[9].x() - h[0].x(), (h[9].y() - h[0].y()) * aspect));
            for (int index : new int[]{4, 8, 12, 16, 20}) {
                result[i++] = (h[index].x() - h[0].x()) / palm;
                result[i++] = (h[index].y() - h[0].y()) * aspect / palm;
            }
        }
        return result;
    }

    static Sticker match(List<Sticker> triggers, Detection frame) {
        double[] vector = features(frame);
        Sticker best = null;
        double limit = .19 * .19;
        for (Sticker sticker : triggers) {
            if (!"custom".equals(sticker.trigger) || vector == null) continue;
            for (double[] sample : sticker.samples) {
                if (vector.length != sample.length) continue;
                double sum = 0;
                int used = 0;
                for (int i = 0; i < sample.length; i += 2) {
                    // A hidden elbow or wrist is encoded as (0,0), not a point at shoulder centre.
                    if (i >= 2 && i < 10 && ((sample[i] == 0 && sample[i+1] == 0)
                            || (vector[i] == 0 && vector[i+1] == 0))) continue;
                    double x = sample[i] - vector[i], y = sample[i+1] - vector[i+1];
                    sum += x * x + y * y;
                    used += 2;
                }
                if (used >= 6 && sum / used < limit) {
                    best = sticker;
                    limit = sum / used;
                }
            }
        }
        if (best != null) return best;
        for (Hand hand : frame.hands()) {
            if (hand.score() < .6) continue;
            for (Sticker sticker : triggers)
                if (sticker.trigger.equals(hand.gesture())) return sticker;
        }
        return null;
    }

    public static final class Trigger {
        private Sticker pending, active;
        private final FaceGestures expressions = new FaceGestures();
        private long lastSeen;

        public Sticker update(Settings settings, Detection frame, long millis) {
            Sticker match = null;
            for (String label : expressions.labels(frame, millis)) {
                for (Sticker item : settings.triggers)
                    if (label.equals(item.trigger)) match = item;
                if (match != null) break;
            }
            if (match == null) match = match(settings.triggers, frame);
            // Bridge one very short detection gap. A slow inference must not extend a released pose.
            if (match != active && millis - lastSeen > 65) active = null;
            if (match != null && (match == pending || match == active)) {
                active = match;
                lastSeen = millis;
            }
            pending = match;
            return active == null ? settings.manual : active;
        }
    }
}
