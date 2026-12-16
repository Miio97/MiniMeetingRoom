package client.effects;

import client.effects.MediaPipe.Face;
import java.awt.*;
import java.awt.image.BufferedImage;
import java.awt.image.DataBufferInt;
import java.io.IOException;

/** Camera filter values are percentages. Face operations only touch a region around the eyes. */
public final class VideoFilter {
    public record Recipe(int amount, int brightness, int contrast, int saturation, int warmth,
                         int smooth, int glow, int eyes, int mouth, int cheeks, int head, int stretch,
                         int twist, String accessory, String art) {}

    private final Recipe recipe;
    private final BufferedImage art;
    private final double strength;

    public VideoFilter(Recipe recipe) throws IOException {
        this.recipe = recipe;
        strength = recipe.amount / 100.0;
        art = recipe.art == null || recipe.art.isEmpty() ? null : CameraEffects.decode(recipe.art);
    }

    public boolean needsFace() {
        var f = recipe;
        return art != null || f.smooth + f.glow + f.eyes + f.mouth + f.cheeks + f.head + f.stretch + f.twist > 0;
    }

    private static int clamp(double value) {
        return (int) Math.min(255, Math.max(0, value + .5));
    }

    private void tint(int[] pixels) {
        var f = recipe;
        if ((f.brightness | f.contrast | f.saturation | f.warmth) == 0) return;
        double contrast = 1 + strength * f.contrast / 100;
        double saturation = 1 + strength * f.saturation / 100;
        double offset = 128 * (1 - contrast) + strength * f.brightness * 1.5;
        double warmth = strength * f.warmth * .48;
        for (int i = 0; i < pixels.length; i++) {
            int p = pixels[i], r = (p >> 16) & 255, g = (p >> 8) & 255, b = p & 255;
            double grey = .299 * r + .587 * g + .114 * b;
            int red = clamp((grey + (r - grey) * saturation) * contrast + offset + warmth);
            int green = clamp((grey + (g - grey) * saturation) * contrast + offset);
            int blue = clamp((grey + (b - grey) * saturation) * contrast + offset - warmth);
            pixels[i] = 0xff000000 | red << 16 | green << 8 | blue;
        }
    }

    private static double falloff(double squared) {
        double k = Math.max(0, 1 - squared);
        return k * k;
    }

    public void render(BufferedImage frame, Face face) {
        int[] pixels = ((DataBufferInt) frame.getRaster().getDataBuffer()).getData();
        tint(pixels);
        if (face == null || !needsFace()) return;
        int w = frame.getWidth(), h = frame.getHeight();
        var l = face.middle(33, 133);
        var r = face.middle(362, 263);
        double dx = (r.x() - l.x()) * w, dy = (r.y() - l.y()) * h;
        double span = Math.hypot(dx, dy);
        if (span < 4) return;
        double cx = (l.x() + r.x()) * w / 2, cy = (l.y() + r.y()) * h / 2;
        var f = recipe;
        if (f.smooth + f.glow + f.eyes + f.mouth + f.cheeks + f.head + f.stretch + f.twist > 0) {
            int x0 = Math.max(0, (int) (cx - 2.4 * span)), y0 = Math.max(0, (int) (cy - 2.4 * span));
            int x1 = Math.min(w, (int) (cx + 2.4 * span)), y1 = Math.min(h, (int) (cy + 2.4 * span));
            int rw = x1 - x0, rh = y1 - y0;
            if (rw < 2 || rh < 2) return;
            int[] copy = new int[rw * rh];
            for (int y = 0; y < rh; y++) System.arraycopy(pixels, (y + y0) * w + x0, copy, y * rw, rw);
            double cos = dx / span, sin = dy / span;
            var lips = face.middle(13, 14);
            double lipX = ((lips.x() * w - cx) * cos + (lips.y() * h - cy) * sin) / span;
            double lipY = ((lips.y() * h - cy) * cos - (lips.x() * w - cx) * sin) / span;
            double k = strength / 100;
            int step = Math.max(1, (int) (span * .025));
            for (int y = y0; y < y1; y++) for (int x = x0; x < x1; x++) {
                // Work in eye-relative coordinates so local warps rotate with the face.
                double u = ((x - cx) * cos + (y - cy) * sin) / span;
                double v = ((y - cy) * cos - (x - cx) * sin) / span;
                double radius = u * u + (v - .3) * (v - .3);
                if (radius > 4) continue;
                double region = falloff(radius / 4) * k;
                double eye = Math.copySign(.5, u);
                double eyeWeight = falloff(((u - eye) * (u - eye) + v * v) / .21);
                double lipWeight = falloff(((u - lipX) * (u - lipX) + (v - lipY) * (v - lipY)) / .48);
                double a = u - region * (u * Math.min(80, .54 * f.head + .65 * f.cheeks) + (v - .3) * f.twist)
                        - k * (.62 * f.eyes * (u - eye) * eyeWeight + .75 * f.mouth * (u - lipX) * lipWeight);
                double b = v - region * ((v - .3) * Math.min(80, .54 * f.head + .7 * f.stretch) - u * f.twist)
                        - k * .62 * f.eyes * v * eyeWeight;
                int sx = Math.clamp(Math.round(cx + span * (a * cos - b * sin)) - x0, 0, rw - 1);
                int sy = Math.clamp(Math.round(cy + span * (a * sin + b * cos)) - y0, 0, rh - 1);
                int index = sy * rw + sx;
                int src = copy[index];
                double skin = Math.clamp((1 - u * u / 1.12 - (v - .3) * (v - .3) / 1.8) * 3, 0, 1)
                        * (1 - Math.max(eyeWeight, lipWeight)) * strength;
                if (skin > 0 && (f.smooth | f.glow) != 0 && sx >= step && sy >= step && sx + step < rw && sy + step < rh) {
                    int out = 0xff000000;
                    for (int shift = 0; shift <= 16; shift += 8) {
                        int c = (src >> shift) & 255;
                        double avg = (((copy[index - step] >> shift) & 255) + ((copy[index + step] >> shift) & 255)
                                + ((copy[index - rw * step] >> shift) & 255) + ((copy[index + rw * step] >> shift) & 255)) * .25;
                        out |= clamp(c + skin * (f.glow * .52 + f.smooth * (avg - c) * .008)) << shift;
                    }
                    src = out;
                }
                pixels[y * w + x] = src;
            }
        }
        if (art != null) {
            boolean nose = "pup".equals(f.accessory), ears = "cat".equals(f.accessory);
            double width = span * (nose ? .95 : 2.65);
            double offset = ears ? -1.38 - .18 * face.score("browInnerUp") : 0;
            Graphics2D g = frame.createGraphics();
            g.setComposite(AlphaComposite.SrcOver.derive((float) strength));
            g.translate(nose ? face.points()[1].x() * w : cx, nose ? face.points()[1].y() * h : cy);
            g.rotate(Math.atan2(dy, dx));
            g.drawImage(art, (int) (-width / 2), (int) (offset * span - width / 4),
                    (int) width, (int) (width / 2), null);
            g.dispose();
        }
    }
}
