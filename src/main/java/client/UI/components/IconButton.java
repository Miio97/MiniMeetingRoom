package client.UI.components;

import javafx.animation.ScaleTransition;
import javafx.scene.control.Button;
import javafx.scene.control.Tooltip;
import javafx.scene.layout.StackPane;
import javafx.scene.shape.SVGPath;
import javafx.util.Duration;

import java.util.Map;

/** Icon vector tự chứa; không cần font icon hay ảnh bên ngoài. */
public class IconButton extends Button {
    private static final Map<String, String> PATHS =
            Map.ofEntries(
                    Map.entry("padlock", "M5 10H19V21H5Z M8 10V7a4 4 0 0 1 8 0v3 M12 14v3"),
                    Map.entry("reload", "M20 10a8 8 0 1 0-1 7 M20 4v6h-6"),
                    Map.entry("gamepad", "M7 6H17Q20 6 21 11L22 17Q22 21 19 19L16 16H8L5 19Q2 21 2 17L3 11Q4 6 7 6Z M6 11H10 M8 9V13 M15 12h.5 M18 10h.5"),
                    Map.entry("record", "M21 12A9 9 0 1 1 3 12A9 9 0 1 1 21 12 M16 12A4 4 0 1 1 8 12A4 4 0 1 1 16 12"),
                    Map.entry("grid", "M3 3h7v7H3z M14 3h7v7h-7z M3 14h7v7H3z M14 14h7v7h-7z"),
                    Map.entry("pin", "M8 3h8 M9 3v6l-3 4v2h12v-2l-3-4V3 M12 15v7"),
                    Map.entry(
                            "mic",
                            "M9 5a3 3 0 0 1 6 0v7a3 3 0 0 1-6 0z M5 10v2a7 7 0 0 0 14 0v-2 M12 19v3"
                                    + " M8 22h8"),
                    Map.entry(
                            "mic-off",
                            "M9 5a3 3 0 0 1 6 0v7 M5 10v2a7 7 0 0 0 12 5 M12 19v3 M8 22h8 M2 2l20"
                                    + " 20"),
                    Map.entry("scan", "M3 8V3h5 M16 3h5v5 M21 16v5h-5 M8 21H3v-5 M3 12h18 M8 8h8 M8 16h8"),
                    Map.entry("camera", "M3 6h12v12H3z M15 10l6-4v12l-6-4z"),
                    Map.entry("assistant", "M12 3V7 M10 3H14 M6 7H18Q21 7 21 10V17Q21 20 18 20H6Q3 20 3 17V10Q3 7 6 7Z M8 12V14 M16 12V14 M1 12V15 M23 12V15"),
                    Map.entry("effects", "M9 4L11 10L17 12L11 14L9 20L7 14L1 12L7 10Z M18 2V8 M15 5H21 M19 16V22 M16 19H22"),
                    Map.entry("camera-off", "M3 6h12v12H3z M15 10l6-4v12l-6-4 M2 2l20 20"),
                    Map.entry("share", "M8 17H3V3h18v14h-5 M12 21V9 M8 13l4-4 4 4"),
                    Map.entry("chat", "M3 3h18v14H9l-6 4z M7 8h10 M7 12h7"),
                    Map.entry(
                            "users",
                            "M9 12a4 4 0 1 0 0-8 4 4 0 0 0 0 8 M2 21v-2a7 7 0 0 1 14 0v2 M17 5a4 4"
                                    + " 0 0 1 0 7 M19 15a5 5 0 0 1 3 5"),
                    // Bánh răng 8 răng đối xứng quanh (12,12), vòng tròn giữa không nối với viền.
                    Map.entry(
                            "settings",
                            "M9.528 4.392 L10.264 2.152 L13.736 2.152 L14.472 4.392 L15.632 4.872"
                                + " L17.736 3.808 L20.192 6.264 L19.128 8.368 L19.608 9.528 L21.848"
                                + " 10.264 L21.848 13.736 L19.608 14.472 L19.128 15.632 L20.192"
                                + " 17.736 L17.736 20.192 L15.632 19.128 L14.472 19.608 L13.736"
                                + " 21.848 L10.264 21.848 L9.528 19.608 L8.368 19.128 L6.264 20.192"
                                + " L3.808 17.736 L4.872 15.632 L4.392 14.472 L2.152 13.736 L2.152"
                                + " 10.264 L4.392 9.528 L4.872 8.368 L3.808 6.264 L6.264 3.808"
                                + " L8.368 4.872 Z M15.3 12 A3.3 3.3 0 1 0 8.7 12 A3.3 3.3 0 1 0"
                                + " 15.3 12 Z"),
                    Map.entry("phone", "M3 15v-4q9-8 18 0v4h-5v-4q-4-2-8 0v4z"),
                    Map.entry("link", "M10 13a5 5 0 0 0 7.54.54l3-3a5 5 0 0 0-7.07-7.07l-1.72 1.71 M14 11a5 5 0 0 0-7.54-.54l-3 3a5 5 0 0 0 7.07 7.07l1.71-1.71"),
                    Map.entry("copy", "M8 8h13v13H8z M16 4V2H2v14h2"),
                    Map.entry("send", "M2 3l20 9-20 9 4-9z M6 12h16"),
                    Map.entry("file", "M5 2h9l5 5v15H5z M14 2v6h5 M8 13h8 M8 17h8"),
                    Map.entry(
                            "volume",
                            "M11 5L6 9H2v6h4l5 4z M15.5 8.5a5 5 0 0 1 0 7 M18.5 6a8.5 8.5 0 0 1 0"
                                    + " 12"),
                    Map.entry("volume-off", "M11 5L6 9H2v6h4l5 4z M16 9l6 6 M22 9l-6 6"),
                    Map.entry("close", "M5 5l14 14 M19 5L5 19"),
                    Map.entry("plus", "M12 3v18 M3 12h18"),
                    Map.entry("arrow", "M5 12h14 M13 6l6 6-6 6"),
                    Map.entry("chevron-left", "M15 6l-6 6 6 6"),
                    Map.entry("chevron-up", "M6 15l6-6 6 6"),
                    Map.entry("chevron-down", "M6 9l6 6 6-6"),
                    Map.entry("more", "M12 4h.01 M12 12h.01 M12 20h.01"),
                    Map.entry("chevron-right", "M9 6l6 6-6 6"),
                    Map.entry("check", "M4 12l5 5L20 6"),
                    Map.entry("check-circle", "M22 12A10 10 0 1 1 2 12A10 10 0 1 1 22 12 M7 12l3 3 7-7"),
                    Map.entry("info-circle", "M22 12A10 10 0 1 1 2 12A10 10 0 1 1 22 12 M12 11v6 M12 7h.01"),
                    Map.entry("alert-circle", "M22 12A10 10 0 1 1 2 12A10 10 0 1 1 22 12 M12 7v6 M12 17h.01"),
                    Map.entry(
                            "eye",
                            "M2 12Q12 -2 22 12Q12 26 2 12Z M15 12A3 3 0 1 0 9 12A3 3 0 1 0 15 12"),
                    Map.entry(
                            "eye-off",
                            "M2 12Q12 -2 22 12Q12 26 2 12 M15 12A3 3 0 1 0 9 12 M2 2L22 22"),
                    Map.entry(
                            "calendar",
                            "M19 4h-1V2h-2v2H8V2H6v2H5c-1.1 0-2 .9-2 2v14c0 1.1.9 2 2 2h14c1.1 0"
                                + " 2-.9 2-2V6c0-1.1-.9-2-2-2zm0 16H5V10h14v10zm0-12H5V6h14v2z"),
                    Map.entry(
                            "trash",
                            "M3 6h18 M19 6v14a2 2 0 0 1-2 2H7a2 2 0 0 1-2-2V6 M8 6V4a2 2 0 0 1"
                                    + " 2-2h4a2 2 0 0 1 2 2v2 M10 11v6 M14 11v6"),
                    Map.entry(
                            "hand",
                            "M18 11V6a2 2 0 0 0-2-2a2 2 0 0 0-2 2 M14 10V4a2 2 0 0 0-2-2a2 2 0 0"
                                + " 0-2 2v2 M10 10.5V6a2 2 0 0 0-2-2a2 2 0 0 0-2 2v8 M18 8a2 2 0 1 1"
                                + " 4 0v6a8 8 0 0 1-8 8h-2c-2.8 0-4.5-.86-5.99-2.34l-3.6-3.6a2 2 0"
                                + " 0 1 2.83-2.82L7 15"),
                    Map.entry(
                            "smile",
                            "M22 12A10 10 0 1 1 2 12A10 10 0 1 1 22 12 M8 14s1.5 2 4 2s4-2 4-2 M9"
                                    + " 9h.01 M15 9h.01"),
                    Map.entry("pen", "M12 20h9 M16.5 3.5a2.12 2 0 0 1 3 3L7 19l-4 1l1-4z"));

    public IconButton(String icon, String tooltip) {
        getStyleClass().add("icon-button");
        setIcon(icon);
        setTooltip(new Tooltip(tooltip));
        setAccessibleText(tooltip);
        ScaleTransition scale = new ScaleTransition(Duration.millis(120), this);
        setOnMouseEntered(
                e -> {
                    scale.stop();
                    scale.setToX(1.05);
                    scale.setToY(1.05);
                    scale.play();
                });
        setOnMouseExited(
                e -> {
                    scale.stop();
                    scale.setToX(1);
                    scale.setToY(1);
                    scale.play();
                });
    }

    public void setIcon(String name) {
        setGraphic(icon(name));
    }

    public static StackPane icon(String name) {
        SVGPath path = new SVGPath();
        path.setContent(PATHS.getOrDefault(name, PATHS.get("file")));
        path.getStyleClass().add("vector-icon");
        StackPane wrapper = new StackPane(path);
        wrapper.setMinSize(24, 24);
        wrapper.setPrefSize(24, 24);
        wrapper.setMaxSize(24, 24);
        return wrapper;
    }

    public void active(boolean active) {
        pseudoClassStateChanged(javafx.css.PseudoClass.getPseudoClass("active"), active);
    }
}
