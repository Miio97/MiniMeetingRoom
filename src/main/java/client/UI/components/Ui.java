package client.UI.components;

import client.UI.ThemeManager;
import client.UI.util.DisplayFormat;

import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.*;
import javafx.scene.layout.*;
import javafx.scene.shape.Circle;

import java.util.List;

/** Các thành phần nhỏ dùng chung, giữ spacing và typography nhất quán. */
public final class Ui {
    private Ui() {}

    public static ToggleButton switchButton(String title, boolean selected) {
        var toggle = new ToggleButton();
        var knob = new javafx.scene.shape.Circle(8);
        knob.getStyleClass().add("switch-knob");
        knob.translateXProperty().bind(javafx.beans.binding.Bindings.when(toggle.selectedProperty())
                .then(9).otherwise(-9));
        toggle.setGraphic(knob);
        toggle.setAccessibleText(title);
        toggle.setSelected(selected);
        toggle.getStyleClass().add("meeting-switch");
        return toggle;
    }

    public static final class SwitchRow extends HBox {
        public final ToggleButton toggle;

        public SwitchRow(String title, boolean selected) {
            super(10);
            toggle = switchButton(title, selected);
            setAlignment(Pos.CENTER_LEFT);
            var label = Ui.label(title, "settings-switch-label");
            label.setMinWidth(0);
            label.setMaxWidth(Double.MAX_VALUE);
            HBox.setHgrow(label, Priority.ALWAYS);
            label.setLabelFor(toggle);
            label.disableProperty().bind(toggle.disabledProperty());
            label.setOnMouseClicked(e -> {
                if (e.getButton() == javafx.scene.input.MouseButton.PRIMARY) toggle.fire();
            });
            getChildren().addAll(label, toggle);
        }
    }

    public static Node brandIcon(Node fallback) {
        if (java.time.LocalDate.now().getMonthValue() != 12) return fallback;
        var url = Ui.class.getResource("/holiday.png");
        if (url == null) return fallback;
        var mark = new javafx.scene.image.ImageView(url.toExternalForm());
        mark.setFitWidth(36);
        mark.setFitHeight(36);
        mark.setPreserveRatio(true);
        mark.setAccessibleText("MiniMeeting");
        return mark;
    }

    public static Label label(String text, String style) {
        Label l = new Label(text);
        l.getStyleClass().add(style);
        l.setWrapText(true);
        return l;
    }

    public static Button button(String text, String style, Runnable action) {
        Button b = new Button(text);
        b.getStyleClass().add(style);
        b.setOnAction(e -> action.run());
        return b;
    }

    public static Region spacer() {
        Region s = new Region();
        HBox.setHgrow(s, Priority.ALWAYS);
        VBox.setVgrow(s, Priority.ALWAYS);
        return s;
    }

    public static HBox row(double spacing, Node... nodes) {
        HBox box = new HBox(spacing, nodes);
        box.setAlignment(Pos.CENTER_LEFT);
        return box;
    }

    public static VBox column(double spacing, Node... nodes) {
        return new VBox(spacing, nodes);
    }

    public static StackPane avatar(String name, double size) {
        Circle circle = new Circle(size / 2);
        circle.setStyle("-fx-fill: " + DisplayFormat.avatarGradient(name));
        Label letters = label(DisplayFormat.initials(name), "avatar-text");
        letters.setStyle("-fx-font-size: " + Math.max(12, size * .32) + "px");
        StackPane avatar = new StackPane(circle, letters);
        avatar.setMinSize(size, size);
        avatar.setMaxSize(size, size);
        return avatar;
    }

    public static ComboBox<String> devices(List<String> items) {
        ComboBox<String> box = new ComboBox<>();
        box.getItems().setAll(items);
        box.getSelectionModel().selectFirst();
        box.setMaxWidth(Double.MAX_VALUE);
        return box;
    }

    public static VBox field(String title, Node control) {
        return column(6, label(title, "field-label"), control);
    }

    public static ScrollPane scroll(Node node) {
        ScrollPane pane = new ScrollPane(node);
        pane.setFitToWidth(true);
        pane.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
        return pane;
    }

    public static void info(javafx.stage.Window owner, String title, String message) {
        if (owner.getScene().getRoot() instanceof Pane root)
            ToastLayer.on(root).show(title, message, null);
    }

    public static void style(Dialog<?> dialog) {
        // Keep native title bars on resizable dialogs without an in-content heading.
        style(dialog, ThemeManager.usesRoomTheme(dialog.getOwner())
                && (dialog instanceof Alert || dialog.getHeaderText() != null));
    }

    public static void meetingOptions(Dialog<Void> dialog, String title, String icon, VBox body) {
        meetingOptions(dialog, title, icon, body, 500);
    }

    public static void meetingOptions(Dialog<Void> dialog, String title, String icon, VBox body, double maxWidth) {
        dialog.setTitle(title);
        styleRoomDialog(dialog);
        var pane = dialog.getDialogPane();
        pane.getStyleClass().addAll("meeting-settings-dialog", "meeting-options");
        pane.getStylesheets().add(Ui.class.getResource("/styles/meeting-settings.css").toExternalForm());
        var close = new IconButton("close", "Đóng");
        close.setOnAction(e -> dialog.close());
        var header = row(10, IconButton.icon(icon), label(title, "settings-title"), spacer(), close);
        header.getStyleClass().add("settings-header");
        body.getStyleClass().add("settings-body");
        body.setMinWidth(0);
        var scroll = scroll(body);
        scroll.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
        scroll.setMinHeight(120);
        double width = Math.clamp(dialog.getOwner().getWidth() - 48, 340, maxWidth);
        pane.setPrefWidth(width);
        pane.setMaxWidth(width);
        scroll.setMaxHeight(Math.max(160, dialog.getOwner().getHeight() - 195));
        var layout = new BorderPane(scroll);
        layout.setTop(header);
        pane.setContent(layout);
        pane.getButtonTypes().add(ButtonType.CLOSE);
        var done = (Button) pane.lookupButton(ButtonType.CLOSE);
        done.setText("Xong");
        done.getStyleClass().add("primary");
    }

    public static void styleRoomDialog(Dialog<?> dialog) {
        style(dialog, true);
    }

    private static void style(Dialog<?> dialog, boolean room) {
        DialogPane pane = dialog.getDialogPane();
        String css = Ui.class.getResource("/styles/app.css").toExternalForm();
        if (!pane.getStylesheets().contains(css)) pane.getStylesheets().add(css);
        if (room && !pane.getStyleClass().contains("room-dialog")) {
            dialog.initStyle(javafx.stage.StageStyle.TRANSPARENT);
            pane.getStyleClass().addAll("room-theme", "room-dialog");
            pane.getStylesheets().add(Ui.class.getResource("/styles/room.css").toExternalForm());
            if (dialog instanceof Alert) dialog.setGraphic(null);
        }
        ThemeManager.attach(pane);
        if (pane.getScene() != null) ThemeManager.attachScene(pane.getScene());
        if (!pane.getProperties().containsKey("dialog-theme-scene-listener")) {
            pane.sceneProperty()
                    .addListener(
                            (obs, old, scene) -> {
                                if (scene != null) ThemeManager.attachScene(scene);
                            });
            pane.getProperties().put("dialog-theme-scene-listener", Boolean.TRUE);
        }
    }
}
