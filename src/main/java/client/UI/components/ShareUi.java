package client.UI.components;

import javafx.geometry.Pos;
import javafx.scene.*;
import javafx.scene.control.*;
import javafx.scene.layout.*;
import javafx.scene.shape.*;
import javafx.stage.Stage;
import java.util.Map;

/** Local SVG icons and JavaFX styles derived from the supplied sharing popup designs. */
public final class ShareUi {
    private ShareUi() {}
    private static final Map<String, String> PATHS = Map.ofEntries(
        Map.entry("screen", "M3 4h18v13H3z M8 21h8 M12 17v4 M8 10h8 M13 7l3 3-3 3"),
        Map.entry("window", "M3 4h18v16H3z M3 8h18 M6 6h.1 M9 6h.1"),
        Map.entry("volume", "M11 5L6 9H2v6h4l5 4z M16 8a6 6 0 0 1 0 8 M19 5a10 10 0 0 1 0 14"),
        Map.entry("pen", "M4 16L16 4l4 4L8 20H4z M13 7l4 4"),
        Map.entry("eraser", "M3 13l9-9a2 2 0 0 1 3 0l6 6a2 2 0 0 1 0 3l-8 8H9z M7 9l10 10 M12 21h10"),
        Map.entry("trash", "M3 6h18 M8 6V3h8v3 M5 6l1 15h12l1-15 M10 10v7 M14 10v7"),
        Map.entry("undo", "M9 5L3 11l6 6 M3 11h10a7 7 0 0 1 7 7"),
        Map.entry("shapes", "M3 3h8v8H3z M20 17a4 4 0 1 1-8 0a4 4 0 1 1 8 0"),
        Map.entry("tune", "M3 6h18 M3 12h18 M3 18h18 M8 3v6 M16 9v6 M9 15v6"),
        Map.entry("stop", "M3 4h18v13H3z M8 21h8 M12 17v4 M8 8l8 5 M16 8l-8 5"),
        Map.entry("pause", "M8 5v14 M16 5v14"), Map.entry("play", "M7 4l14 8-14 8z"),
        Map.entry("check", "M4 12l5 5L20 6"), Map.entry("close", "M6 6l12 12 M18 6L6 18"),
        Map.entry("eye", "M2 12Q12 0 22 12Q12 24 2 12z M15 12a3 3 0 1 1-6 0a3 3 0 1 1 6 0"),
        Map.entry("meeting", "M3 5h13v14H3z M16 9l6-3v12l-6-3"));

    public static Node icon(String name) {
        var path = new SVGPath(); path.setContent(PATHS.getOrDefault(name, PATHS.get("screen")));
        path.getStyleClass().add("share-icon");
        path.setScaleX(.72); path.setScaleY(.72);
        var box = new StackPane(path); box.setMinSize(20, 20); box.setPrefSize(20, 20); box.setMaxSize(20, 20);
        return box;
    }
    public static Button button(String name, String text, Runnable action) {
        var button = new Button(text, icon(name)); button.getStyleClass().add("share-button");
        button.setOnAction(e -> action.run()); return button;
    }
    public static ToggleButton toggle(String name, String text) {
        var button = new ToggleButton(text, icon(name)); button.getStyleClass().add("share-button"); return button;
    }
    public static Region divider() {
        var line = new Region(); line.getStyleClass().add("share-divider"); return line;
    }
    public static void style(Scene scene) {
        scene.setFill(javafx.scene.paint.Color.TRANSPARENT);
        scene.getStylesheets().add(ShareUi.class.getResource("/styles/app.css").toExternalForm());
        scene.getStylesheets().add(ShareUi.class.getResource("/styles/share.css").toExternalForm());
        scene.getRoot().getStyleClass().addAll("share-root", "room-theme");
        client.UI.ThemeManager.attach(scene.getRoot());
    }
    public static HBox row(Node... children) {
        var row = new HBox(8, children); row.setAlignment(Pos.CENTER_LEFT); return row;
    }
    public static void draggable(Node handle, Stage stage) {
        double[] offset = new double[2];
        handle.setOnMousePressed(e -> { offset[0] = e.getScreenX()-stage.getX(); offset[1] = e.getScreenY()-stage.getY(); });
        handle.setOnMouseDragged(e -> { stage.setX(e.getScreenX()-offset[0]); stage.setY(e.getScreenY()-offset[1]); });
        handle.setStyle("-fx-cursor: move;");
    }
}
