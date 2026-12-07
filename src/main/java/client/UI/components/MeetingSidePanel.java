package client.UI.components;

import javafx.animation.*;
import javafx.beans.property.ReadOnlyBooleanProperty;
import javafx.beans.property.ReadOnlyBooleanWrapper;
import javafx.geometry.Insets;
import javafx.scene.control.TabPane;
import javafx.scene.layout.*;
import javafx.scene.shape.Rectangle;
import javafx.util.Duration;

/** Room tools are opt-in; a collapsed panel occupies no space in the meeting gallery. */
public final class MeetingSidePanel extends VBox implements AutoCloseable {
    private final TabPane tabs;
    private final ReadOnlyBooleanWrapper expanded = new ReadOnlyBooleanWrapper(false);
    private Timeline animation;

    public MeetingSidePanel(TabPane tabs) {
        this.tabs = tabs;
        setId("meeting-side-panel");
        getStyleClass().add("meeting-panel");
        var close = new IconButton("close", "Đóng panel trong cuộc họp");
        close.setId("close-meeting-panel");
        close.setOnAction(e -> toggle(-1));
        var header = Ui.row(8, Ui.label("Trong cuộc họp", "strong"), Ui.spacer(), close);
        header.setPadding(new Insets(16));
        getChildren().addAll(header, tabs);
        VBox.setVgrow(tabs, Priority.ALWAYS);
        setMinWidth(0); setPrefWidth(0); setMaxWidth(336);
        setVisible(false); setManaged(false); setOpacity(0);
        var clip = new Rectangle();
        clip.widthProperty().bind(widthProperty());
        clip.heightProperty().bind(heightProperty());
        setClip(clip);
    }

    public boolean isExpanded() { return expanded.get(); }
    public ReadOnlyBooleanProperty expandedProperty() { return expanded.getReadOnlyProperty(); }

    public void toggle() {
        toggle(isExpanded() ? -1 : Math.max(0, tabs.getSelectionModel().getSelectedIndex()));
    }

    public void toggle(int tab) {
        boolean open = tab >= 0 && (!isExpanded() || tabs.getSelectionModel().getSelectedIndex() != tab);
        if (tab >= 0) tabs.getSelectionModel().select(tab);
        if (animation != null) animation.stop();
        expanded.set(open);
        setVisible(true); setManaged(true);
        animation = new Timeline(new KeyFrame(Duration.millis(200),
                new KeyValue(prefWidthProperty(), open ? 336 : 0, Interpolator.EASE_BOTH),
                new KeyValue(opacityProperty(), open ? 1 : 0, Interpolator.EASE_BOTH)));
        animation.setOnFinished(e -> { setVisible(isExpanded()); setManaged(isExpanded()); });
        animation.play();
    }

    @Override public void close() { if (animation != null) animation.stop(); }
}
