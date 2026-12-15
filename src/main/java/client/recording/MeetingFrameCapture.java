package client.recording;

import javafx.geometry.Rectangle2D;
import javafx.scene.Node;
import javafx.scene.SnapshotParameters;
import javafx.scene.canvas.Canvas;
import javafx.scene.image.Image;
import javafx.scene.image.PixelFormat;
import javafx.scene.image.WritableImage;
import javafx.scene.layout.Region;
import javafx.scene.paint.Color;
import javafx.scene.text.Font;
import javafx.scene.text.TextAlignment;
import javafx.scene.transform.Affine;
import java.util.List;
import java.util.function.Supplier;

/** JavaFX meeting-area rasterization. Must be called on the FX application thread. */
public final class MeetingFrameCapture {
    public record Share(Supplier<Image> source, String presenter, List<? extends Node> tiles) {}

    private final Canvas canvas = new Canvas();
    private WritableImage output;

    private static Color background(Node content) {
        // The stage itself is transparent. Resolve its painted ancestor on each
        // capture so a theme change also updates the margins during a recording.
        for (Node node = content; node != null; node = node.getParent()) {
            if (node instanceof Region region && region.getBackground() != null) {
                for (var fill : region.getBackground().getFills().reversed()) {
                    if (fill.getFill() instanceof Color color && color.isOpaque()) return color;
                }
            }
        }
        return content.getScene() != null && content.getScene().getFill() instanceof Color color
                && color.isOpaque() ? color : Color.WHITE;
    }

    public static byte[] capture(Node content, RecordingProfile profile) {
        var bounds = content.getBoundsInParent();
        double width = bounds.getWidth(), height = bounds.getHeight();
        if (width <= 0 || height <= 0) throw new IllegalStateException("Vùng cuộc họp chưa hiển thị.");
        double scale = Math.min(profile.width / width, profile.height / height);
        var params = new SnapshotParameters();
        params.setFill(background(content));
        // Transform.affine's six arguments use a different order from Affine's constructor.
        // Set named matrix components so the vertical scale can never become zero.
        var transform = new Affine();
        transform.setMxx(scale);
        transform.setMyy(scale);
        transform.setTx((profile.width - width * scale) / 2 - bounds.getMinX() * scale);
        transform.setTy((profile.height - height * scale) / 2 - bounds.getMinY() * scale);
        params.setTransform(transform);
        params.setViewport(new Rectangle2D(0, 0, profile.width, profile.height));
        return pixels(content.snapshot(params, null), profile);
    }

    /** Compose from the original media frame, independent of the meeting window size. */
    public byte[] compose(Node content, RecordingProfile profile, Share share) {
        Image source = share == null ? null : share.source().get();
        if (source == null || source.getWidth() <= 0 || source.getHeight() <= 0)
            return capture(content, profile);

        int w = profile.width, h = profile.height;
        if (canvas.getWidth() != w || canvas.getHeight() != h) {
            canvas.setWidth(w);
            canvas.setHeight(h);
            output = new WritableImage(w, h);
        }
        var g = canvas.getGraphicsContext2D();
        Color bg = background(content);
        g.setFill(bg);
        g.fillRect(0, 0, w, h);
        // Reserve the shorter strip along the axis with spare space. Center the
        // whole group, so thumbnails stay next to the share even for ultrawide input.
        boolean below = source.getWidth() * h >= source.getHeight() * w;
        double gap = h * .01;
        int count = share.tiles().size();
        double strip = count == 0 ? 0 : (below ? h : w) * .13;
        double scale = Math.min((w - (below ? 0 : strip)) / source.getWidth(),
                (h - (below ? strip : 0)) / source.getHeight());
        double sw = source.getWidth() * scale, sh = source.getHeight() * scale;
        double x = (w - sw - (below ? 0 : strip)) / 2;
        double y = (h - sh - (below ? strip : 0)) / 2;
        g.drawImage(source, x, y, sw, sh);
        if (count > 0) {
            double tw = below ? (strip - gap) * 1.6 : strip - gap;
            double th = below ? strip - gap : tw / 1.6;
            double label = below ? tw : h * .055;
            double start = ((below ? w : h) - label - count * ((below ? tw : th) + gap)) / 2;
            double left = below ? start : x + sw + gap;
            double top = below ? y + sh + gap : start;
            g.setFill(bg.getBrightness() < .55 ? Color.WHITE : Color.web("#202332"));
            g.setFont(Font.font(h * .019));
            g.setTextAlign(TextAlignment.CENTER);
            g.fillText(share.presenter(), left + tw / 2, top + (below ? th : label) / 2 - gap / 2, tw);
            g.fillText("Đang chia sẻ", left + tw / 2, top + (below ? th : label) / 2 + gap * 1.8, tw);
            var params = new SnapshotParameters();
            params.setFill(bg);
            for (int i = 0; i < count; i++) {
                Node tile = share.tiles().get(i);
                if (!tile.isVisible() || tile.getBoundsInParent().isEmpty()) continue;
                var image = tile.snapshot(params, null);
                double fit = Math.min(tw / image.getWidth(), th / image.getHeight());
                double width = image.getWidth() * fit, height = image.getHeight() * fit;
                double tx = left + (below ? (i + 1) * (tw + gap) : 0);
                double ty = top + (below ? 0 : label + gap + i * (th + gap));
                g.drawImage(image, tx + (tw - width) / 2, ty + (th - height) / 2, width, height);
            }
        }
        return pixels(canvas.snapshot(null, output), profile);
    }

    private static byte[] pixels(Image image, RecordingProfile profile) {
        byte[] pixels = new byte[profile.width * profile.height * 4];
        image.getPixelReader().getPixels(0, 0, profile.width, profile.height,
                PixelFormat.getByteBgraInstance(), pixels, 0, profile.width * 4);
        return pixels;
    }
}
