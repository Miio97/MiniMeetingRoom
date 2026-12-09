package client.UI.components;

import javafx.scene.layout.Pane;
import javafx.scene.layout.Region;
import java.util.List;

/** Compact tiles stay centered, and only shrink when the viewport cannot fit them. */
public final class ParticipantStrip extends Pane {
    private final boolean horizontal;
    public ParticipantStrip(List<? extends Region> tiles, boolean horizontal) {
        this.horizontal = horizontal;
        getChildren().addAll(tiles);
        setMinSize(0, 0);
        if (horizontal) { setPrefHeight(116); setMaxHeight(116); }
        else { setPrefWidth(176); setMaxWidth(176); }
    }
    @Override protected void layoutChildren() {
        int count = getChildren().size();
        if (count == 0) return;
        double scale = Math.max(0, Math.min(1, Math.min(
                (getWidth() - 16 - (horizontal ? (count-1)*8 : 0)) / (horizontal ? count*160 : 160),
                (getHeight() - 16 - (horizontal ? 0 : (count-1)*8)) / (horizontal ? 100 : count*100))));
        double w = 160*scale, h = 100*scale;
        double x = (getWidth() - (horizontal ? count*w+(count-1)*8 : w))/2;
        double y = (getHeight() - (horizontal ? h : count*h+(count-1)*8))/2;
        for (var tile : getChildren()) {
            tile.resizeRelocate(x, y, w, h);
            if (horizontal) x += w+8; else y += h+8;
        }
    }
}
