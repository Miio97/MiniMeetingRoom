package client.UI.screens;

import client.UI.SceneManager;
import javafx.animation.AnimationTimer;
import javafx.beans.InvalidationListener;
import javafx.scene.Group;
import javafx.scene.canvas.Canvas;
import javafx.scene.canvas.GraphicsContext;
import javafx.scene.control.ScrollPane;
import javafx.scene.image.Image;
import javafx.scene.image.WritableImage;
import javafx.scene.layout.Region;
import javafx.scene.paint.*;
import javafx.scene.shape.ArcType;
import javafx.scene.shape.SVGPath;

import java.io.ByteArrayInputStream;
import java.time.LocalDate;
import java.util.Base64;

import static java.lang.Math.*;

/** Projected logo relief and two orbital paths. Geometry matches lobby_art.dart. */
final class LobbyArt extends Region {
    private static final Color LIME = Color.web("#e4ff92"), MINT = Color.web("#87ffdf");
    private static final Paint EDGE = gradient(0, 0, 1, 1, "#a2f6d6", "#228d72", "#095947");
    private static final Paint FACE = gradient(.14, 0, .8, 1, "#f6ffdc", "#daf6a6", "#7cdcb1");
    private static final Paint RIM = gradient(0, 0, .75, 1, "#ffffff", "#eaffc889", "#ccffef");
    private final Canvas canvas = new Canvas();
    private final SceneManager manager;
    private final ScrollPane viewport;
    private final InvalidationListener visibility = ignored -> updatePlayback();
    private final InvalidationListener branding = ignored -> loadLogo();
    private Image mark, relief;
    private boolean custom;
    private boolean running, disposed, roomsOpen;
    private double time, phase, tiltX, tiltY, targetX, targetY, hover;
    private long last;
    private final AnimationTimer timer = new AnimationTimer() {
        @Override public void handle(long now) {
            if (last != 0 && now - last < 30_000_000) return;
            double dt = last == 0 ? 0 : min(.08, (now - last) * 1e-9);
            last = now;
            time += dt;
            phase += dt * (roomsOpen ? .52 : .32);
            double ease = 1 - exp(-9 * dt);
            tiltX += (targetX - tiltX) * ease;
            tiltY += (targetY - tiltY) * ease;
            hover += ((isHover() ? 1 : 0) - hover) * ease;
            paint();
        }
    };

    LobbyArt(SceneManager manager, ScrollPane viewport) {
        this.manager = manager;
        this.viewport = viewport;
        setId("lobby-logo");
        setMinSize(0, 0);
        setPrefSize(320, 190);
        setMaxWidth(360);
        canvas.setManaged(false);
        getChildren().add(canvas);
        loadLogo();
        manager.appProfile().addListener(branding);
        sceneProperty().addListener(visibility);
        manager.stage().showingProperty().addListener(visibility);
        manager.stage().iconifiedProperty().addListener(visibility);
        viewport.vvalueProperty().addListener(visibility);
        viewport.viewportBoundsProperty().addListener(visibility);
        setOnMouseMoved(e -> {
            targetX = max(-1, min(1, 2 * e.getX() / getWidth() - 1));
            targetY = max(-1, min(1, 2 * e.getY() / getHeight() - 1));
        });
        setOnMouseExited(e -> targetX = targetY = 0);
    }

    void setRoomsOpen(boolean open) { roomsOpen = open; }

    private void loadLogo() {
        var profile = manager.appProfile().get();
        mark = null;
        if (profile.has("logo") && profile.get("logo").isJsonPrimitive()) {
            String data = profile.get("logo").getAsString();
            if (!data.isBlank()) {
                try {
                    mark = new Image(new ByteArrayInputStream(Base64.getDecoder().decode(data)), 360, 360, true, true);
                } catch (IllegalArgumentException ignored) { /* fall back to bundled artwork */ }
            }
        }
        custom = mark != null && mark.getPixelReader() != null;
        if (!custom) {
            String path = LocalDate.now().getMonthValue() == 12 ? "/holiday.png" : "/minimeeting.png";
            mark = new Image(getClass().getResource(path).toExternalForm(), 360, 360, true, true);
        }
        // Tint the silhouette once so the raised edges follow even a custom logo.
        var edge = new WritableImage((int) mark.getWidth(), (int) mark.getHeight());
        var pixels = mark.getPixelReader();
        var writer = edge.getPixelWriter();
        for (int y = 0; y < edge.getHeight(); y++)
            for (int x = 0; x < edge.getWidth(); x++)
                writer.setArgb(x, y, (pixels.getArgb(x, y) & 0xff000000) | 0x073d35);
        relief = edge;
    }

    private void updatePlayback() {
        boolean play = !disposed && getScene() != null && manager.stage().isShowing()
                && !manager.stage().isIconified() && getWidth() > 0 && getHeight() > 0
                && localToScene(getLayoutBounds()).intersects(viewport.localToScene(viewport.getLayoutBounds()));
        if (play == running) return;
        running = play;
        last = 0;
        if (play) timer.start();
        else timer.stop();
    }

    void dispose() {
        disposed = true;
        timer.stop();
        manager.appProfile().removeListener(branding);
        manager.stage().showingProperty().removeListener(visibility);
        manager.stage().iconifiedProperty().removeListener(visibility);
        viewport.vvalueProperty().removeListener(visibility);
        viewport.viewportBoundsProperty().removeListener(visibility);
    }

    @Override protected void layoutChildren() {
        canvas.setWidth(getWidth());
        canvas.setHeight(getHeight());
        paint();
        updatePlayback();
    }

    private void paint() {
        double w = getWidth(), h = getHeight();
        if (w <= 0 || h <= 0) return;
        var g = canvas.getGraphicsContext2D();
        g.clearRect(0, 0, w, h);
        double scale = min(w / 352, h / 216);
        double bob = sin(time * PI / 2);
        double intro = pow(1 - min(1, time / .8), 3);
        g.save();
        g.translate(w / 2, h / 2);
        g.scale(scale, scale);
        g.save();
        g.scale(1, .76);
        glow(g, 0, 0, 139, LIME, .23 + hover * .13);
        g.restore();
        g.save();
        g.translate(0, 92);
        g.scale(1 + .06 * bob, .15);
        glow(g, 0, 0, 74, Color.web("#03251d"), .58);
        g.restore();
        rings(g, false);
        g.save();
        double k = 1 - .33 * intro + .035 * hover;
        g.translate(0, -4 + 4.5 * bob);
        g.scale(k, k);
        g.rotate(-5 + 2 * sin(time * .83) - 14 * intro);
        double yaw = -.29 + .104 * sin(time * 1.15) + .26 * tiltX - .54 * intro;
        double pitch = .26 + .055 * cos(time) - .26 * tiltY;
        // Orthographic projection of the face axes and the perpendicular depth axis.
        g.transform(cos(yaw), 0, sin(yaw) * sin(pitch), cos(pitch), 0, 0);
        double dx = tan(yaw) / cos(pitch), dy = -tan(pitch);
        g.translate(-22 * dx, -22 * dy);
        g.setFill(EDGE);
        for (int z = -22; z < 0; z += 2) {
            g.fillRoundRect(-73, -73, 146, 146, 76, 76);
            g.translate(2 * dx, 2 * dy);
        }
        g.setFill(FACE);
        g.fillRoundRect(-73, -73, 146, 146, 76, 76);
        g.setStroke(RIM);
        g.setLineWidth(2);
        g.strokeRoundRect(-72, -72, 144, 144, 74, 74);
        g.setLineWidth(.8);
        g.setStroke(Color.web("#ffffff88"));
        g.strokeRoundRect(-68, -68, 136, 136, 66, 66);
        double span = (custom ? 114 : 146) / max(mark.getWidth(), mark.getHeight());
        double mw = mark.getWidth() * span, mh = mark.getHeight() * span;
        double x = -mw / 2, y = -mh / 2;
        for (int i = 0; i < 6; i++) {
            g.drawImage(relief, x, y, mw, mh);
            g.translate(dx, dy);
        }
        g.drawImage(mark, x, y, mw, mh);
        g.translate(-6 * dx, -6 * dy);
        double shine = -24 + 81 * sin(time * .94) + 29 * tiltX;
        g.setFill(new LinearGradient(shine - 43, -14, shine + 43, 14, false, CycleMethod.NO_CYCLE,
                new Stop(0, Color.TRANSPARENT), new Stop(.5, Color.web("#ffffff36")), new Stop(1, Color.TRANSPARENT)));
        g.fillRoundRect(-71, -71, 142, 142, 72, 72);
        g.restore();
        rings(g, true);
        g.restore();
    }

    private void rings(GraphicsContext g, boolean front) {
        for (int i = 0; i < 2; i++) {
            double rx = i == 0 ? 165 : 141, ry = i == 0 ? 76 : 80;
            Color color = i == 0 ? LIME : MINT;
            g.save();
            g.rotate((i == 0 ? -17 : 19) + 4 * sin(time * .48 + i) + tiltX * 4);
            g.setLineWidth(front ? 1.05 : .8);
            g.setStroke(color.deriveColor(0, 1, 1, front ? .68 : .38));
            g.strokeArc(-rx, -ry, 2 * rx, 2 * ry, front ? 180 : 0, 180, ArcType.OPEN);
            for (int j = 0; j < 4; j++) {
                double a = (i == 0 ? phase : -phase + .68) + j * PI / 2;
                if ((sin(a) >= 0) != front) continue;
                double px = rx * cos(a), py = ry * sin(a);
                double r = (j % 2 == 0 ? 3.6 : 2.4) * (1 + .24 * sin(a)) * (roomsOpen ? 1.18 : 1);
                glow(g, px, py, r * 4, color, roomsOpen ? .9 : .6);
                g.setFill(color);
                g.fillOval(px - r, py - r, 2 * r, 2 * r);
                g.setFill(Color.WHITE);
                g.fillOval(px - r * .65, py - r * .65, r, r);
            }
            g.restore();
        }
    }

    private static Paint gradient(double x, double y, double u, double v, String a, String b, String c) {
        return new LinearGradient(x, y, u, v, true, CycleMethod.NO_CYCLE,
                new Stop(0, Color.web(a)), new Stop(.52, Color.web(b)), new Stop(1, Color.web(c)));
    }

    private static void glow(GraphicsContext g, double x, double y, double radius, Color color, double opacity) {
        g.setFill(new RadialGradient(0, 0, x, y, radius, false, CycleMethod.NO_CYCLE,
                new Stop(0, color.deriveColor(0, 1, 1, opacity)), new Stop(1, Color.TRANSPARENT)));
        g.fillOval(x - radius, y - radius, radius * 2, radius * 2);
    }

    static Group symbol(boolean lock) {
        var path = new SVGPath();
        path.setContent(lock ? "M4 10H20V22H4Z M7 10V7A5 5 0 1 1 17 7V10 M12 15V17" :
                "M10 6H7A6 6 0 0 0 7 18H10 M14 6H17A6 6 0 0 1 17 18H14 M7 12H17");
        path.setFill(null);
        path.setStroke(Color.WHITE);
        path.setStrokeWidth(2.3);
        path.setScaleX(.8);
        path.setScaleY(.8);
        return new Group(path);
    }
}
