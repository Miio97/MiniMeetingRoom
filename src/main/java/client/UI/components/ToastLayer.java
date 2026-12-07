package client.UI.components;

import javafx.animation.FadeTransition;
import javafx.animation.PauseTransition;
import javafx.animation.SequentialTransition;
import javafx.geometry.Pos;
import javafx.scene.control.Label;
import javafx.scene.layout.VBox;
import javafx.util.Duration;

/** Top-right toast overlay for in-meeting chat, file, and hand-raise notifications. */
public final class ToastLayer extends VBox {
    private static final int MAX_TOASTS = 3;

    public ToastLayer() {
        super(8);
        setAlignment(Pos.TOP_RIGHT);
        setPickOnBounds(false);
        setMaxSize(USE_PREF_SIZE, USE_PREF_SIZE);
        getStyleClass().add("toast-layer");
    }

    public void show(String title, String body, Runnable onClick) {
        while (getChildren().size() >= MAX_TOASTS) {
            getChildren().removeFirst();
        }
        Label titleLabel = Ui.label(title == null ? "" : title, "toast-title");
        titleLabel.setWrapText(false);
        VBox card = new VBox(4, titleLabel);
        card.getStyleClass().add("toast");
        if (body != null && !body.isBlank()) {
            Label bodyLabel = Ui.label(body, "toast-body");
            bodyLabel.setWrapText(true);
            card.getChildren().add(bodyLabel);
        }
        if (onClick != null) {
            card.getStyleClass().add("toast-clickable");
            card.setOnMouseClicked(
                    e -> {
                        getChildren().remove(card);
                        onClick.run();
                    });
        }
        getChildren().add(card);

        PauseTransition hold = new PauseTransition(Duration.seconds(3.6));
        FadeTransition fade = new FadeTransition(Duration.millis(400), card);
        fade.setFromValue(1.0);
        fade.setToValue(0.0);
        SequentialTransition seq = new SequentialTransition(hold, fade);
        seq.setOnFinished(e -> getChildren().remove(card));
        seq.play();
    }
}
