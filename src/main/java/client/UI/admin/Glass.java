package client.UI.admin;

import com.google.gson.*;

import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.*;
import javafx.scene.layout.*;
import javafx.scene.paint.Color;
import javafx.scene.shape.*;

import java.util.concurrent.CompletableFuture;

final class Glass {
    private Glass() {}

    interface Api {
        CompletableFuture<JsonObject> call(String action, JsonObject body);
    }

    static String str(JsonObject o, String key) {
        return o.has(key) && !o.get(key).isJsonNull() ? o.get(key).getAsString() : "";
    }

    static int num(JsonObject o, String key) {
        return o.has(key) ? o.get(key).getAsInt() : 0;
    }

    static boolean yes(JsonObject o, String key) {
        return o.has(key) && o.get(key).getAsBoolean();
    }

    static Label label(String text, String style) {
        var l = new Label(text);
        l.getStyleClass().add(style);
        return l;
    }

    static Label wrap(String text, String style) {
        var l = label(text, style);
        l.setWrapText(true);
        l.setMinHeight(Region.USE_PREF_SIZE);
        return l;
    }

    static Button button(String text, String style, Runnable run) {
        var b = new Button(text);
        b.getStyleClass().addAll(style.split(" "));
        b.setMinWidth(Region.USE_PREF_SIZE);
        b.setOnAction(e -> run.run());
        return b;
    }

    static HBox row(Node... nodes) {
        var box = new HBox(10, nodes);
        box.setAlignment(Pos.CENTER_LEFT);
        return box;
    }

    static VBox card(Node... nodes) {
        var box = new VBox(12, nodes);
        box.getStyleClass().add("pane-glass");
        return box;
    }

    static <T extends Region> T grow(T node) {
        node.setMaxWidth(Double.MAX_VALUE);
        HBox.setHgrow(node, Priority.ALWAYS);
        return node;
    }

    static Region gap() {
        return grow(new Region());
    }

    static TextField field(String value, String hint) {
        var f = new TextField(value);
        f.setPromptText(hint);
        f.setPrefColumnCount(12);
        return grow(f);
    }

    static Node icon(String name, String color) {
        var path = new SVGPath();
        path.setContent(
                switch (name) {
                    case "dashboard" ->
                            "M2 2H10V10H2Z M14 2H22V10H14Z M2 14H10V22H2Z M14 14H22V22H14Z";
                    case "settings" ->
                            "M3 6H7 M13 6H21 M7 3H13V9H7Z M3 17H13 M19 17H21 M13 14H19V20H13Z";
                    case "explore" ->
                            "M10 4Q10 12 2 13Q10 14 10 22Q11 14 19 13Q11 12 10 4Z M19 2V8 M16 5H22";
                    case "help" ->
                            "M3 5Q3 2 6 2H18Q21 2 21 5V15Q21 18 18 18H11L5 22V18Q3 18 3 15Z M8 8H16"
                                + " M8 12H13";
                    case "trash" -> "M2 5H22 M9 5V2H15V5 M5 5L6 22H18L19 5 M10 10V17 M14 10V17";
                    case "exit" -> "M10 3H4V21H10 M9 12H22L17 7 M22 12L17 17";
                    case "reload" -> "M21 5V11H15 M21 11A9 9 0 1 0 19 18";
                    case "bell" -> "M3 18H21L19 15V10A7 7 0 0 0 5 10V15Z M10 21Q12 23 14 21";
                    case "collapse" -> "M2 4H22V20H2Z M9 4V20 M17 9L14 12L17 15";
                    case "expand" -> "M2 4H22V20H2Z M9 4V20 M14 9L17 12L14 15";
                    case "server" -> "M2 3H22V10H2Z M2 14H22V21H2Z M6 6H8 M6 17H8";
                    case "search" -> "M17 10A7 7 0 1 1 3 10A7 7 0 1 1 17 10 M15 15L22 22";
                    default -> "M3 5H15V19H3Z M15 10L22 6V18L15 14";
                });
        path.setFill(Color.TRANSPARENT);
        path.setStroke(Color.web(color));
        path.setStrokeWidth(2);
        path.setStrokeLineJoin(StrokeLineJoin.ROUND);
        path.setStrokeLineCap(StrokeLineCap.ROUND);
        path.setScaleX(.78);
        path.setScaleY(.78);
        var frame = new StackPane(path);
        frame.setMinSize(21, 21);
        frame.setPrefSize(21, 21);
        frame.setMaxSize(21, 21);
        return frame;
    }

    static Button round(String name, String tip, Runnable run) {
        var b = button("", "round", run);
        b.setGraphic(icon(name, "white"));
        b.setTooltip(new Tooltip(tip));
        b.setAccessibleText(tip);
        return b;
    }

    static void styleDialog(Dialog<?> dialog) {
        var pane = dialog.getDialogPane();
        pane.getStyleClass().add("admin-dialog");
        pane.getStylesheets().add(Glass.class.getResource("/styles/admin.css").toExternalForm());
    }

    static boolean confirm(Node node, String title, String detail) {
        var a = new Alert(Alert.AlertType.CONFIRMATION, detail, ButtonType.CANCEL, ButtonType.OK);
        styleDialog(a);
        if (detail.lines().count() > 8) {
            var list = new Label(detail);
            list.setWrapText(true);
            list.setMinHeight(Region.USE_PREF_SIZE);
            var pane = new ScrollPane(list);
            pane.setFitToWidth(true);
            pane.setPrefViewportWidth(460);
            pane.setPrefViewportHeight(300);
            a.getDialogPane().setContent(pane);
            a.setResizable(true);
        }
        a.setHeaderText(title);
        a.setTitle("Xác nhận");
        a.initOwner(node.getScene().getWindow());
        return a.showAndWait().orElse(ButtonType.CANCEL) == ButtonType.OK;
    }
}
