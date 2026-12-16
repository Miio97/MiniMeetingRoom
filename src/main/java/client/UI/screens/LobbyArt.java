package client.UI.screens;

import javafx.geometry.Rectangle2D;
import javafx.scene.Group;
import javafx.scene.image.Image;
import javafx.scene.image.ImageView;
import javafx.scene.layout.Region;
import javafx.scene.paint.Color;
import javafx.scene.shape.*;

final class LobbyArt extends Region {
    private static final Image PORTRAITS = new Image(LobbyArt.class.getResource("/orbit.png").toExternalForm());
    private final Group orbit = new Group();

    LobbyArt() {
        setMouseTransparent(true);
        setMinSize(0, 0);
        setPrefSize(280, 190);
        setMaxWidth(360);
        getChildren().add(orbit);
        for (int radius : new int[]{163, 122}) {
            var ring = new Ellipse(0, 0, radius, radius * .71);
            ring.setFill(null);
            ring.setStroke(Color.web("#d6ed96", .55));
            ring.setRotate(-18);
            orbit.getChildren().add(ring);
        }
        var center = new Circle(53, Color.web("#d6ed96"));
        center.setStroke(Color.WHITE);
        center.setStrokeWidth(2);
        center.setEffect(new javafx.scene.effect.DropShadow(30, Color.web("#d5f28c", .65)));
        var camera = new SVGPath();
        camera.setContent("M-21 -14H10V14H-21Z M12 -5L22 -13V13L12 5Z");
        camera.setFill(Color.web("#182e29"));
        orbit.getChildren().addAll(center, camera);
        double w = PORTRAITS.getWidth() / 3, h = PORTRAITS.getHeight() / 2;
        for (int i = 0; i < 6; ++i) {
            double a = i * Math.PI / 3 - Math.PI / 2;
            double x = 155 * Math.cos(a), y = 117 * Math.sin(a);
            var face = new ImageView(PORTRAITS);
            face.setViewport(new Rectangle2D(i % 3 * w, i / 3 * h, w, h));
            face.setFitWidth(56);
            face.setFitHeight(56);
            face.setClip(new Circle(28, 28, 28));
            face.relocate(x - 28, y - 28);
            orbit.getChildren().addAll(new Circle(x, y, 30, Color.WHITE), face);
        }
    }

    @Override protected void layoutChildren() {
        double scale = Math.min(getWidth() / 360, getHeight() / 304);
        orbit.setScaleX(scale);
        orbit.setScaleY(scale);
        orbit.setLayoutX(getWidth() / 2);
        orbit.setLayoutY(getHeight() / 2);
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
