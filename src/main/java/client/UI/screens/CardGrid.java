package client.UI.screens;

import javafx.scene.layout.VBox;

/** Keep one child per item, including when the window changes width. */
final class CardGrid extends VBox {
    private final int limit, minimum, height;
    private static final int GAP = 12;

    CardGrid(int limit, int minimum, int height) {
        this.limit = limit;
        this.minimum = minimum;
        this.height = height;
        setMinWidth(0);
        setMinHeight(USE_PREF_SIZE);
    }

    private int columns(double width) {
        return Math.clamp((int) (width + GAP) / (minimum + GAP), 1, limit);
    }

    @Override public javafx.geometry.Orientation getContentBias() {
        return javafx.geometry.Orientation.HORIZONTAL;
    }

    @Override protected double computePrefHeight(double width) {
        int rows = Math.ceilDiv(getChildren().size(), columns(width));
        return Math.max(0, rows * (height + GAP) - GAP);
    }

    @Override protected void layoutChildren() {
        int cols = columns(getWidth());
        double w = (getWidth() + GAP) / cols;
        int index = 0;
        for (var item : getChildren()) {
            item.resizeRelocate((index % cols) * w, (index / cols) * (height + GAP), w - GAP, height);
            index++;
        }
    }
}
