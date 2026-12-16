package client.UI.components;

import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.input.KeyCode;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;

/** In-scene sheet shared by the lobby and the auto-hiding meeting header. */
public final class GlassOverlay {
    private GlassOverlay() {}

    public static Runnable show(StackPane host, Region panel, Node source, Node modalBody, Runnable onHidden) {
        boolean dropdown = modalBody == null;
        var shade = new StackPane(panel);
        if (dropdown) {
            shade.setAlignment(Pos.TOP_RIGHT);
            shade.setPickOnBounds(true);
            var anchor = host.sceneToLocal(source.localToScene(source.getBoundsInLocal()));
            StackPane.setMargin(panel, new javafx.geometry.Insets(anchor.getMaxY() + 12,
                    Math.max(16, host.getWidth() - anchor.getMaxX() - 18), 14, 14));
        } else shade.getStyleClass().add("shade");
        var background = dropdown ? host.getChildren().getFirst() : modalBody;
        host.getChildren().add(shade);
        var release = GlassBackdrop.show(background, dropdown ? panel : null);
        Runnable dismiss = () -> {
            if (!host.getChildren().remove(shade)) return;
            release.run();
            if (!dropdown) modalBody.setDisable(false);
            onHidden.run();
            source.requestFocus();
        };
        shade.addEventFilter(javafx.scene.input.KeyEvent.KEY_PRESSED, event -> {
            if (event.getCode() == KeyCode.ESCAPE) {
                event.consume();
                dismiss.run();
            }
        });
        shade.setOnMousePressed(event -> {
            if (event.getTarget() == shade) {
                event.consume();
                dismiss.run();
            }
        });
        if (dropdown) {
            // The overlay intercepts clicks. A keyboard move back to the page closes the menu.
            shade.focusWithinProperty().addListener((o, before, focused) -> {
                if (!focused) javafx.application.Platform.runLater(() -> {
                    if (shade.getScene() == null || shade.isFocusWithin()) return;
                    var next = host.getScene().getFocusOwner();
                    if (next == null) return;
                    dismiss.run();
                    next.requestFocus();
                });
            });
        } else modalBody.setDisable(true);
        panel.applyCss();
        if (dropdown) {
            var slide = new javafx.animation.TranslateTransition(javafx.util.Duration.millis(135), panel);
            slide.setFromY(-9);
            slide.setToY(0);
            slide.play();
        }
        var fade = new javafx.animation.FadeTransition(javafx.util.Duration.millis(135), panel);
        fade.setFromValue(.35);
        fade.setToValue(1);
        fade.play();
        return dismiss;
    }

}
