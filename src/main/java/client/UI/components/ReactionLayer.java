package client.UI.components;

import javafx.animation.*;
import javafx.geometry.Pos;
import javafx.scene.control.Label;
import javafx.scene.layout.*;
import javafx.util.Duration;

import java.util.Map;

public final class ReactionLayer extends Pane {
    private static final Map<String, String> EMOJI = Map.of(
            "LIKE", "👍", "CLAP", "👏", "HEART", "❤", "LAUGH", "😂",
            "WOW", "😮", "PARTY", "🎉", "HAND", "✋");

    public static String emoji(String kind) { return EMOJI.getOrDefault(kind, "👍"); }

    public ReactionLayer() {
        setMouseTransparent(true);
        setPickOnBounds(false);
    }

    public void show(String name, String kind) {
        double w = getWidth(), h = getHeight();
        if (w <= 0 || getChildren().size() > 30) return;
        Label icon = new Label(emoji(kind));
        icon.getStyleClass().add("reaction-icon");
        Label who = Ui.label(name, "caption");
        who.setWrapText(false);
        VBox box = new VBox(2, icon, who);
        box.setAlignment(Pos.CENTER);
        box.setLayoutX(w * (0.1 + 0.8 * Math.random()));
        box.setLayoutY(h - 130);
        getChildren().add(box);
        TranslateTransition move = new TranslateTransition(Duration.seconds(2.6), box);
        move.setByY(-Math.min(h * 0.6, 340));
        FadeTransition fade = new FadeTransition(Duration.seconds(2.6), box);
        fade.setFromValue(1);
        fade.setToValue(0);
        ParallelTransition all = new ParallelTransition(move, fade);
        all.setOnFinished(e -> getChildren().remove(box));
        all.play();
    }
}
