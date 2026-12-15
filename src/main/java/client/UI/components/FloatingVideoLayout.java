package client.UI.components;

import javafx.geometry.Insets;
import javafx.scene.Node;
import javafx.scene.layout.StackPane;

/** Anchor the thumbnail to the visible tile, excluding the grid's letterbox margins. */
public final class FloatingVideoLayout extends StackPane {
    private final Node main;
    private final StackPane frame;

    public FloatingVideoLayout(Node main, VideoTile thumbnail) {
        this.main = main;
        thumbnail.setMinSize(0, 0);
        frame = new StackPane(thumbnail);
        frame.setManaged(false);
        frame.setPadding(new Insets(2));
        frame.setStyle("-fx-background-color: rgba(255,255,255,.85); -fx-background-radius: 14;"
                + "-fx-effect: dropshadow(gaussian,rgba(0,0,0,.32),12,0,0,3);");
        getChildren().addAll(main, frame);
        setMinSize(0, 0);
    }

    @Override protected void layoutChildren() {
        super.layoutChildren();
        double x = main.getLayoutX(), y = main.getLayoutY();
        double width = main.getLayoutBounds().getWidth(), height = main.getLayoutBounds().getHeight();
        double footer = 0;
        if (main instanceof BalancedVideoGrid grid && grid.getChildren().size() == 1) {
            grid.layout();
            Node tile = grid.getChildren().getFirst();
            x += tile.getLayoutX();
            y += tile.getLayoutY();
            width = tile.getLayoutBounds().getWidth();
            height = tile.getLayoutBounds().getHeight();
            Node label = tile.lookup(".tile-footer");
            footer = label == null ? 40 : label.getLayoutBounds().getHeight();
        }
        double gap = Math.min(12, Math.min(width, height) * .04);
        double h = Math.max(0, Math.min(124, Math.min(width * .26, (height - footer) * .45)));
        double w = h * 184 / 124;
        frame.resizeRelocate(x + width - gap - w, y + height - footer - gap - h, w, h);
        frame.layout();
    }
}
