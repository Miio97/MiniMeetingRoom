package client.UI.components;

import javafx.animation.PauseTransition;
import javafx.animation.TranslateTransition;
import javafx.application.Platform;
import javafx.beans.property.ReadOnlyBooleanProperty;
import javafx.beans.property.ReadOnlyBooleanWrapper;
import javafx.beans.value.ChangeListener;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.Tooltip;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import javafx.util.Duration;

/** Collapses the room header after three seconds outside its controls. */
public final class AutoHideMeetingHeader extends VBox implements AutoCloseable {
    private final PauseTransition idle = new PauseTransition(Duration.seconds(3));
    private final ReadOnlyBooleanWrapper expanded = new ReadOnlyBooleanWrapper(true);
    private final Button reveal = new Button();
    private final PauseTransition dwell = new PauseTransition(Duration.millis(280));
    private final TranslateTransition slide = new TranslateTransition(Duration.millis(160), this);
    private final ChangeListener<Boolean> accessibility = (o, before, active) -> {
        if (active) showHeader();
        else schedule();
    };
    private boolean closed, menuOpen;

    public AutoHideMeetingHeader(Node content) {
        super(content);
        setId("meeting-auto-header");
        setMinHeight(0);
        setMaxHeight(USE_PREF_SIZE);
        reveal.setId("meeting-header-reveal");
        reveal.setAccessibleText("Hiện thông tin phòng");
        reveal.setTooltip(new Tooltip(reveal.getAccessibleText()));
        reveal.getStyleClass().add("meeting-header-reveal");
        var grip = new Region();
        grip.setMinSize(36, 4);
        grip.setMaxSize(36, 4);
        grip.getStyleClass().add("header-grip");
        reveal.setGraphic(grip);
        reveal.setMinSize(88, 24);
        reveal.setMaxSize(88, 24);
        reveal.setOnAction(e -> showHeader());
        reveal.hoverProperty().addListener((o, before, over) -> {
            if (over && !closed && !expanded.get()) dwell.playFromStart();
            else dwell.stop();
        });
        dwell.setOnFinished(e -> {
            if (reveal.isHover() && !reveal.isPressed()) showHeader();
        });
        reveal.visibleProperty().bind(expanded.not());
        reveal.managedProperty().bind(reveal.visibleProperty());
        slide.setOnFinished(e -> {
            if (!expanded.get()) {
                setVisible(false);
                setManaged(false);
            }
        });
        expanded.addListener((o, before, open) -> {
            slide.stop();
            setMouseTransparent(!open);
            if (open) {
                setVisible(true);
                setManaged(true);
            }
            slide.setToY(open ? 0 : -getHeight());
            slide.playFromStart();
        });
        hoverProperty().addListener((o, before, after) -> schedule());
        focusWithinProperty().addListener((o, before, after) -> schedule());
        idle.setOnFinished(e -> {
            if (!menuOpen && !isHover() && !isFocusWithin() && !Platform.isAccessibilityActive())
                expanded.set(false);
        });
        sceneProperty().addListener((o, before, after) -> {
            if (after == null) { idle.stop(); dwell.stop(); }
            else schedule();
        });
        Platform.accessibilityActiveProperty().addListener(accessibility);
    }

    public void showHeader() {
        if (closed || expanded.get()) return;
        dwell.stop();
        expanded.set(true);
        schedule();
    }

    public void menuOpen(boolean value) {
        menuOpen = value;
        schedule();
    }

    private void schedule() {
        idle.stop();
        if (!closed && !menuOpen && getScene() != null && expanded.get() && !isHover()
                && !isFocusWithin() && !Platform.isAccessibilityActive()) idle.playFromStart();
    }

    public ReadOnlyBooleanProperty expandedProperty() { return expanded.getReadOnlyProperty(); }
    public Node revealControl() { return reveal; }

    @Override public void close() {
        closed = true;
        idle.stop();
        Platform.accessibilityActiveProperty().removeListener(accessibility);
        reveal.visibleProperty().unbind();
        reveal.managedProperty().unbind();
        dwell.stop();
        slide.stop();
    }
}
