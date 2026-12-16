package client.UI.screens;

import javafx.animation.*;
import javafx.beans.property.SimpleDoubleProperty;
import javafx.scene.canvas.Canvas;
import javafx.scene.canvas.GraphicsContext;
import javafx.scene.paint.*;
import javafx.scene.shape.StrokeLineCap;
import javafx.util.Duration;

/** Coordinates and timing follow the Flutter panda's 144 × 118 drawing. */
final class LoginPanda extends Canvas {
    private static final Color INK = Color.web("#202829"), PAD = Color.web("#475453");
    private final GraphicsContext g = getGraphicsContext2D();
    private final SimpleDoubleProperty hands = new SimpleDoubleProperty();
    private final SimpleDoubleProperty motion = new SimpleDoubleProperty();
    private final Timeline idle = new Timeline(
            new KeyFrame(Duration.ZERO, new KeyValue(motion, 0)),
            new KeyFrame(Duration.millis(1800), new KeyValue(motion, 1)),
            new KeyFrame(Duration.seconds(4)));
    private final Timeline cover = new Timeline();
    private final Timeline shake = new Timeline();
    private double dx, dy;
    private boolean smiling;

    LoginPanda() {
        super(168, 140);
        setId("login-panda");
        setMouseTransparent(true);
        motion.addListener(o -> draw());
        hands.addListener(o -> draw());
        idle.setCycleCount(Animation.INDEFINITE);
        for (int i = 0; i <= 8; i++) {
            double offset = i % 2 == 0 ? 0 : i % 4 == 1 ? 6 : -6;
            shake.getKeyFrames().add(new KeyFrame(Duration.millis(i * 52.5),
                    new KeyValue(translateXProperty(), offset, Interpolator.EASE_BOTH)));
        }
        draw();
    }

    void active(boolean showing) {
        if (showing) idle.play();
        else idle.pause();
    }

    void stop() {
        idle.stop();
        shake.stop();
        cover.stop();
    }

    void look(double x, double y) {
        double length = Math.max(85, Math.hypot(x, y));
        dx = x / length;
        dy = y / length;
        draw();
    }

    void cover(double fraction) {
        double current = hands.get();
        cover.stop();
        cover.getKeyFrames().setAll(new KeyFrame(Duration.ZERO, new KeyValue(hands, current)),
                new KeyFrame(Duration.millis(280), new KeyValue(hands, fraction, Interpolator.EASE_BOTH)));
        cover.playFromStart();
    }

    void reject() {
        shake.playFromStart();
    }

    void smile() {
        smiling = true;
        cover(0);
        draw();
    }

    private void oval(double x, double y, double rx, double ry, Paint paint) {
        g.setFill(paint);
        g.fillOval(x - rx, y - ry, rx * 2, ry * 2);
    }

    private void draw() {
        g.clearRect(0, 0, getWidth(), getHeight());
        g.save();
        g.translate(84, 1);
        g.scale(1.16, 1.16);
        double breath = Math.pow(Math.sin(Math.PI * motion.get()), 2);
        double blink = Math.max(0, 1 - Math.abs(motion.get() - .41) * 17);
        g.save();
        g.translate(2 * dx, 1.6 * dy - 2.4 * breath);
        for (int s = -1; s <= 1; s += 2) {
            oval(s * 42, 25, 19, 19, INK);
            oval(s * 42, 26, 11, 11, PAD);
        }
        g.beginPath();
        g.moveTo(0, 10);
        g.bezierCurveTo(35, 10, 57, 35, 57, 70);
        g.bezierCurveTo(57, 100, 32, 106, 0, 106);
        g.bezierCurveTo(-32, 106, -57, 100, -57, 70);
        g.bezierCurveTo(-57, 35, -35, 10, 0, 10);
        g.closePath();
        g.setFill(new LinearGradient(0, 10, 0, 106, false, CycleMethod.NO_CYCLE,
                new Stop(0, Color.WHITE), new Stop(.7, Color.web("#fcfcfa")), new Stop(1, Color.web("#e2ebe6"))));
        g.fill();
        g.setStroke(INK);
        g.setLineWidth(1.6);
        g.stroke();
        g.setLineCap(StrokeLineCap.ROUND);
        for (int s = -1; s <= 1; s += 2) {
            g.save();
            g.translate(s * 23, 58);
            g.rotate(-s * 32);
            oval(0, 0, 14, 18, INK);
            g.restore();
            oval(s * 40, 76, 7, 3.8, Color.web("#ffb9aa"));
            g.save();
            g.translate(s * 21, 56);
            g.scale(1, 1 - .94 * blink);
            oval(0, 0, 8.6, 9.2, Color.WHITE);
            g.translate(dx * 2.7, dy * 2.7);
            oval(0, 0, 6, 6.4, Color.web("#13201d"));
            oval(-2, -2.4, 2.2, 2.2, Color.WHITE);
            oval(2.6, 1.8, .9, .9, Color.WHITE);
            g.restore();
        }
        oval(0, 72, 7, 4.8, INK);
        g.setLineWidth(2.2);
        g.beginPath();
        g.moveTo(-10, 80);
        g.quadraticCurveTo(-6, smiling ? 94 : 87, 0, 80);
        g.quadraticCurveTo(6, smiling ? 94 : 87, 10, 80);
        g.moveTo(0, 80);
        g.lineTo(0, 75);
        g.stroke();
        g.restore();
        for (int s = -1; s <= 1; s += 2) {
            g.save();
            g.translate(s * (40 - 17 * hands.get()), 99 - 43 * hands.get());
            g.rotate(s * (11 + hands.get() * 16));
            oval(0, 0, 17, 18, INK);
            oval(0, 3, 9, 7.5, PAD);
            for (int x = -8; x <= 8; x += 8) oval(x, x == 0 ? -10 : -7, 3.2, 3.7, PAD);
            g.restore();
        }
        g.restore();
    }
}
