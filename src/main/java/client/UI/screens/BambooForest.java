package client.UI.screens;

import javafx.animation.*;
import javafx.scene.Group;
import javafx.scene.layout.Pane;
import javafx.scene.paint.*;
import javafx.scene.shape.Rectangle;
import javafx.scene.shape.SVGPath;
import javafx.scene.transform.Rotate;
import javafx.scene.transform.Scale;
import javafx.util.Duration;

/** Only rotate the leafy branches. Stems and distant silhouettes stay still. */
final class BambooForest extends Pane {
    private final Group forest = new Group();
    private final Scale scale = new Scale();
    private final Timeline breeze = new Timeline();

    BambooForest() {
        setMouseTransparent(true);
        setMinSize(0, 0);
        var clip = new Rectangle();
        clip.widthProperty().bind(widthProperty());
        clip.heightProperty().bind(heightProperty());
        setClip(clip);
        forest.setManaged(false);
        forest.getTransforms().add(scale);
        getChildren().add(forest);
        stalk(1160, -12, 18, .08);
        stalk(1250, -6, 22, .13);
        stalk(1430, 9, 18, .23);
        stalk(12, 8, 15, .09);
        stalk(1360, -4, 32, .96);
        stalk(1440, 5, 19, .76);
        branch(1380, 110, 205, 1.45, .96);
        branch(1375, 105, 164, 1.02, .85);
        branch(1395, 350, 218, .84, .9);
        branch(1400, 356, 157, .68, .82);
        branch(1440, 544, 155, 1.1, .86);
        branch(1420, 644, 194, .95, .66);
        branch(1270, 130, 180, 1.35, .09);
        branch(1350, 610, 217, 1.1, .1);
        branch(1220, 735, 206, 1.3, .12);
        branch(0, 100, 20, .82, .12);
        branch(0, 20, 57, .91, .1);
        branch(-12, 590, -54, .66, .72);
        branch(-12, 595, 7, .71, .63);
        branch(0, 728, -23, .9, .18);
        breeze.getKeyFrames().add(new KeyFrame(Duration.seconds(4)));
        breeze.setCycleCount(Animation.INDEFINITE);
    }

    @Override protected void layoutChildren() {
        scale.setX(getWidth() / 1440);
        scale.setY(getHeight() / 720);
    }

    void active(boolean showing) {
        if (showing) breeze.play();
        else breeze.pause();
    }

    void stop() { breeze.stop(); }

    private void stalk(double x, double angle, double width, double opacity) {
        var stem = new Group();
        stem.setTranslateX(x);
        stem.getTransforms().add(new Rotate(angle, 0, 0));
        stem.setOpacity(opacity);
        var paint = new LinearGradient(0, 0, 1, 0, true, CycleMethod.NO_CYCLE,
                new Stop(0, Color.web("#307936")), new Stop(.35, Color.web("#91c85c")),
                new Stop(.78, Color.web("#4b993a")), new Stop(1, Color.web("#23642c")));
        for (int y = -120; y < 740; y += 156) {
            var tube = new Rectangle(0, y, width, 154);
            tube.setArcWidth(9);
            tube.setArcHeight(9);
            tube.setFill(paint);
            var ring = new Rectangle(-2, y, width + 4, 5);
            ring.setFill(paint);
            stem.getChildren().addAll(tube, ring);
        }
        forest.getChildren().add(stem);
    }

    private void branch(double x, double y, double angle, double size, double opacity) {
        var twig = new Group();
        twig.setTranslateX(x);
        twig.setTranslateY(y);
        twig.setOpacity(opacity);
        var pivot = new Rotate(angle, 0, 0);
        twig.getTransforms().addAll(pivot, new Scale(size, size));
        var stem = new SVGPath();
        stem.setContent("M0 0 Q95 -48 198 -17 Q95 -44 0 4Z");
        stem.setFill(Color.web("#398039"));
        twig.getChildren().add(stem);
        double[] angles = {-71, 50, -44, 73, -28, 52, -13, 31};
        for (int i = 0; i < angles.length; i++) {
            var leaf = new SVGPath();
            leaf.setContent("M0 0 Q41 -19 98 14 Q61 6 39 8 Q13 7 0 0Z");
            double start = 22 + i * 22;
            double t = start / 198;
            leaf.setTranslateX(start);
            leaf.setTranslateY(-96 * t * (1 - t) - 17 * t * t);
            double length = .78 + .22 * Math.sin(i * 1.7);
            leaf.getTransforms().addAll(new Rotate(angles[i], 0, 0), new Scale(length, length));
            leaf.setFill(new LinearGradient(0, 0, 1, .5, true, CycleMethod.NO_CYCLE,
                    new Stop(0, Color.web(i % 2 == 0 ? "#2f7a37" : "#5eac45")),
                    new Stop(1, Color.web("#b1da7b"))));
            twig.getChildren().add(leaf);
        }
        forest.getChildren().add(twig);
        double amplitude = 3.8 / size;
        for (int i = 0; i <= 4; i++) {
            double tilt = angle + Math.sin(i * Math.PI / 2) * amplitude;
            breeze.getKeyFrames().add(new KeyFrame(Duration.millis(750 * i),
                    new KeyValue(pivot.angleProperty(), tilt, Interpolator.EASE_BOTH)));
        }
    }
}
