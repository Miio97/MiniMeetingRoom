package client.UI.components;

import javafx.application.Platform;
import javafx.beans.value.ChangeListener;
import javafx.beans.value.ObservableValue;
import javafx.geometry.Bounds;
import javafx.scene.Node;
import javafx.scene.control.Tooltip;
import javafx.scene.effect.*;
import javafx.scene.paint.Color;
import javafx.stage.PopupWindow;
import javafx.stage.Stage;
import javafx.stage.Window;
import javafx.stage.WindowEvent;

import java.util.ArrayList;
import java.util.List;

/** Blur the live owner, never the foreground controls. No desktop capture or frame copies. */
public final class GlassBackdrop {
    private static final Object KEY = new Object();
    private final Node background;
    private final Effect original;
    private final List<Layer> layers = new ArrayList<>();
    private Effect applied;

    private GlassBackdrop(Node background) {
        this.background = background;
        original = background.getEffect();
    }

    private void refresh() {
        Effect chain = original;
        for (var layer : layers) {
            var blur = new BoxBlur(11, 11, 3);
            blur.setInput(chain);
            if (layer.mask == null) {
                chain = blur;
            } else {
                // Keep the source sharp outside the popover. SRC_ATOP takes its alpha
                // from the bottom input, so only the masked rectangle contributes.
                var patch = new Blend(BlendMode.SRC_ATOP, layer.mask, blur);
                chain = new Blend(BlendMode.SRC_OVER, chain, patch);
            }
        }
        if (!background.effectProperty().isBound()
                && (background.getEffect() == applied || background.getEffect() == original)) {
            background.setEffect(chain);
            applied = chain;
        }
        if (layers.isEmpty()) background.getProperties().remove(KEY);
    }

    private static final class Layer {
        final ColorInput mask;
        Layer(boolean local) {
            mask = local ? new ColorInput(0, 0, 0, 0, Color.GRAY) : null;
        }
    }

    /** A null panel means the entire owner belongs to a modal dialog. */
    public static Runnable show(Node background, Node panel) {
        if (background == null || background.effectProperty().isBound()) return () -> {};
        var state = (GlassBackdrop) background.getProperties().computeIfAbsent(KEY,
                ignored -> new GlassBackdrop(background));
        var layer = new Layer(panel != null);
        state.layers.add(layer);
        List<ObservableValue<?>> watched = new ArrayList<>();
        ChangeListener<Object> update = (property, before, after) -> position(background, panel, layer.mask);
        if (panel != null) {
            watched.add(panel.layoutBoundsProperty());
            watched.add(panel.localToSceneTransformProperty());
            watched.add(background.layoutBoundsProperty());
            if (panel.getScene() != background.getScene()) {
                for (var scene : List.of(panel.getScene(), background.getScene())) {
                    var window = scene.getWindow();
                    watched.add(window.xProperty());
                    watched.add(window.yProperty());
                    watched.add(window.widthProperty());
                    watched.add(window.heightProperty());
                }
            }
            watched.forEach(property -> property.addListener(update));
            position(background, panel, layer.mask);
        }
        state.refresh();
        return () -> {
            watched.forEach(property -> property.removeListener(update));
            if (state.layers.remove(layer)) state.refresh();
        };
    }

    private static void position(Node background, Node panel, ColorInput mask) {
        Bounds bounds;
        if (background.getScene() == panel.getScene()) {
            bounds = background.sceneToLocal(panel.localToScene(panel.getLayoutBounds()));
        } else {
            var screen = panel.localToScreen(panel.getLayoutBounds());
            if (screen == null) return;
            bounds = background.screenToLocal(screen);
        }
        if (bounds == null || !Double.isFinite(bounds.getMinX()) || !Double.isFinite(bounds.getMinY())) return;
        var area = background.getLayoutBounds();
        double x = Math.max(area.getMinX(), bounds.getMinX() + 2);
        double y = Math.max(area.getMinY(), bounds.getMinY() + 2);
        mask.setX(x);
        mask.setY(y);
        mask.setWidth(Math.max(0, Math.min(area.getMaxX(), bounds.getMaxX() - 2) - x));
        mask.setHeight(Math.max(0, Math.min(area.getMaxY(), bounds.getMaxY() - 2) - y));
    }

    public static void windowOpened(Window window) {
        if (window instanceof Tooltip) return;
        Window owner;
        boolean modal = window instanceof Stage;
        if (window instanceof Stage stage && stage.getScene().getRoot().getStyleClass().contains("room-dialog"))
            owner = stage.getOwner();
        else if (window instanceof PopupWindow popup && client.UI.ThemeManager.usesRoomTheme(popup.getOwnerWindow()))
            owner = popup.getOwnerWindow();
        else return;
        if (owner == null || owner.getScene() == null) return;
        var background = owner.getScene().getRoot();
        // Popup skins finish layout and choose the screen anchor during show().
        Platform.runLater(() -> {
            if (!window.isShowing() || background.getScene() == null || window.getProperties().containsKey(KEY)) return;
            var root = window.getScene().getRoot();
            Node panel = root.lookup(".meeting-device-popover");
            if (panel == null) panel = root;
            var release = show(background, modal ? null : panel);
            window.getProperties().put(KEY, release);
            window.addEventHandler(WindowEvent.WINDOW_HIDDEN, new javafx.event.EventHandler<>() {
                @Override public void handle(WindowEvent event) {
                    window.removeEventHandler(WindowEvent.WINDOW_HIDDEN, this);
                    window.getProperties().remove(KEY);
                    release.run();
                }
            });
        });
    }
}
