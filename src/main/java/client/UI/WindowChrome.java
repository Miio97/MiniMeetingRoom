package client.UI;

import client.UI.components.IconButton;
import client.UI.components.Ui;
import javafx.beans.binding.Bindings;
import javafx.geometry.Insets;
import javafx.scene.Cursor;
import javafx.scene.Node;
import javafx.scene.Parent;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.Control;
import javafx.scene.control.Tooltip;
import javafx.scene.input.MouseButton;
import javafx.scene.input.MouseEvent;
import javafx.scene.layout.*;
import javafx.stage.Stage;
import javafx.stage.StageStyle;
import javafx.stage.WindowEvent;

/** Window decoration for the application's primary stage only. */
public final class WindowChrome {
    private WindowChrome() {}

    public static boolean custom(Stage stage) {
        return stage.getStyle() == StageStyle.UNDECORATED || stage.getStyle() == StageStyle.TRANSPARENT;
    }

    static final class Frame extends BorderPane {
        Frame(Stage stage, Parent view) {
            setCenter(view);
            var bar = Ui.row(8, Ui.brandIcon(IconButton.icon("camera")), Ui.spacer());
            decorate(stage, bar);
            setTop(bar);
        }
    }

    static Parent content(Parent root) {
        return root instanceof Frame frame ? (Parent) frame.getCenter() : root;
    }

    private static Button button(String id, String text, String hint, Runnable action) {
        var b = Ui.button(text, "window-control", action);
        b.setId(id);
        b.setAccessibleText(hint);
        b.setTooltip(new Tooltip(hint));
        b.setFocusTraversable(false);
        b.setMinSize(44, 40);
        b.setPrefSize(44, 40);
        b.setMaxSize(44, 40);
        return b;
    }

    private static void zoom(Stage stage) {
        if (stage.isFullScreen()) stage.setFullScreen(false);
        else if (stage.isResizable()) stage.setMaximized(!stage.isMaximized());
    }

    static void decorate(Stage stage, HBox bar) {
        bar.getStyleClass().add("window-title-bar");
        bar.setPadding(new Insets(0, 0, 0, 10));
        bar.setMinHeight(40);
        bar.setPrefHeight(40);
        bar.setMaxHeight(40);
        var minimize = button("window-minimize", "─", "Thu nhỏ", () -> stage.setIconified(true));
        var maximize = button("window-maximize", "", "Phóng to", () -> zoom(stage));
        var expanded = stage.maximizedProperty().or(stage.fullScreenProperty());
        maximize.textProperty().bind(Bindings.when(expanded).then("❐").otherwise("□"));
        maximize.accessibleTextProperty().bind(Bindings.when(expanded).then("Khôi phục").otherwise("Phóng to"));
        maximize.getTooltip().textProperty().bind(maximize.accessibleTextProperty());
        maximize.disableProperty().bind(stage.resizableProperty().not().and(stage.fullScreenProperty().not()));
        var close = button("window-close", "×", "Đóng ứng dụng",
                () -> stage.fireEvent(new WindowEvent(stage, WindowEvent.WINDOW_CLOSE_REQUEST)));
        var buttons = new HBox(minimize, maximize, close);
        buttons.setMinWidth(Region.USE_PREF_SIZE);
        bar.getChildren().add(buttons);

        var drag = new Object() {
            boolean moving;
            double x, y;
            boolean blank(Node node) {
                for (; node != null && node != bar; node = node.getParent()) {
                    if (node instanceof Control && !(node instanceof javafx.scene.control.Label)) return false;
                    if (node.getStyleClass().contains("room-chip")) return false;
                }
                return true;
            }
        };
        bar.addEventFilter(MouseEvent.MOUSE_PRESSED, e -> {
            drag.moving = e.getButton() == MouseButton.PRIMARY && drag.blank((Node) e.getTarget());
            if (!drag.moving) return;
            if (e.getClickCount() == 2) {
                drag.moving = false;
                zoom(stage);
            } else {
                drag.x = e.getScreenX() - stage.getX();
                drag.y = e.getScreenY() - stage.getY();
            }
            e.consume();
        });
        bar.addEventFilter(MouseEvent.MOUSE_DRAGGED, e -> {
            if (!drag.moving || !e.isPrimaryButtonDown() || stage.isFullScreen()) return;
            if (stage.isMaximized()) {
                double fraction = drag.x / stage.getWidth();
                stage.setMaximized(false);
                drag.x = stage.getWidth() * fraction;
            }
            stage.setX(e.getScreenX() - drag.x);
            stage.setY(e.getScreenY() - drag.y);
            e.consume();
        });
        bar.addEventFilter(MouseEvent.MOUSE_RELEASED, e -> drag.moving = false);
    }

    static void installResize(Stage stage, Scene scene) {
        if (stage.getStyle() == StageStyle.TRANSPARENT) {
            var corners = new javafx.scene.shape.Rectangle();
            corners.widthProperty().bind(scene.widthProperty());
            corners.heightProperty().bind(scene.heightProperty());
            corners.setArcWidth(16);
            corners.setArcHeight(16);
            var expanded = stage.maximizedProperty().or(stage.fullScreenProperty());
            Runnable update = () -> scene.getRoot().setClip(expanded.get() ? null : corners);
            scene.rootProperty().addListener((obs, old, root) -> {
                old.setClip(null);
                update.run();
            });
            expanded.addListener((obs, before, after) -> update.run());
            update.run();
        }
        var resize = new Object() {
            int horizontal, vertical;
            double x, y, width, height, mouseX, mouseY;
            boolean dragging;
            Cursor old;
            void update(MouseEvent e) {
                boolean allowed = stage.isResizable() && !stage.isFullScreen() && !stage.isMaximized();
                double px = e.getSceneX(), py = e.getSceneY();
                horizontal = !allowed ? 0 : px < 5 ? -1 : px >= scene.getWidth() - 5 ? 1 : 0;
                vertical = !allowed ? 0 : py < 5 ? -1 : py >= scene.getHeight() - 5 ? 1 : 0;
                if (horizontal == 0 && vertical == 0) {
                    if (old != null) scene.setCursor(old);
                    old = null;
                    return;
                }
                if (old == null) old = scene.getCursor() == null ? Cursor.DEFAULT : scene.getCursor();
                scene.setCursor(vertical == 0 ? Cursor.H_RESIZE : horizontal == 0 ? Cursor.V_RESIZE
                        : vertical == horizontal ? Cursor.NW_RESIZE : Cursor.NE_RESIZE);
            }
        };
        scene.addEventFilter(MouseEvent.MOUSE_MOVED, resize::update);
        scene.addEventFilter(MouseEvent.MOUSE_PRESSED, e -> {
            if (e.getButton() != MouseButton.PRIMARY) return;
            resize.update(e);
            resize.dragging = resize.horizontal != 0 || resize.vertical != 0;
            if (!resize.dragging) return;
            resize.x = stage.getX();
            resize.y = stage.getY();
            resize.width = stage.getWidth();
            resize.height = stage.getHeight();
            resize.mouseX = e.getScreenX();
            resize.mouseY = e.getScreenY();
            e.consume();
        });
        scene.addEventFilter(MouseEvent.MOUSE_DRAGGED, e -> {
            if (!resize.dragging || !e.isPrimaryButtonDown()) return;
            if (resize.horizontal != 0) {
                double w = Math.max(stage.getMinWidth(), resize.width + resize.horizontal * (e.getScreenX() - resize.mouseX));
                if (resize.horizontal < 0) stage.setX(resize.x + resize.width - w);
                stage.setWidth(w);
            }
            if (resize.vertical != 0) {
                double h = Math.max(stage.getMinHeight(), resize.height + resize.vertical * (e.getScreenY() - resize.mouseY));
                if (resize.vertical < 0) stage.setY(resize.y + resize.height - h);
                stage.setHeight(h);
            }
            e.consume();
        });
        scene.addEventFilter(MouseEvent.MOUSE_RELEASED, e -> {
            if (!resize.dragging) return;
            resize.dragging = false;
            resize.update(e);
            e.consume();
        });
    }
}
