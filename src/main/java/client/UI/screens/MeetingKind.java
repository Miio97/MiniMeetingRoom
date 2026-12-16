package client.UI.screens;

import javafx.scene.paint.Color;

import common.meeting.RoomType;
import javafx.scene.shape.StrokeLineCap;
import javafx.scene.shape.StrokeLineJoin;

/** JavaFX artwork for the shared database room types. */
public final class MeetingKind {
    private final RoomType type;
    final Color color;
    private final String path;

    public MeetingKind(RoomType type) {
        this.type = type;
        color = Color.web(switch (type) {
            case MEETING -> "#208ac0";
            case PERSONAL -> "#16886d";
            case SOCIAL -> "#db5384";
            case CLASSROOM -> "#8760d4";
            case WEBINAR -> "#d98221";
        });
        path = switch (type) {
            case MEETING -> "M12 4a3 3 0 1 0 0 6a3 3 0 1 0 0-6 M5 20v-1a7 6 0 0 1 14 0v1 M5 6a3 3 0 0 0 0 6 M1 18q0-4 4-4 M19 6a3 3 0 0 1 0 6 M23 18q0-4-4-4";
            case PERSONAL -> "M10 3a4 4 0 1 0 0 8a4 4 0 1 0 0-8 M2 21q0-8 8-8l2 .2 M15 15h7v6h-7z M16.5 15v-2a2 2 0 0 1 4 0v2";
            case SOCIAL -> "M7 6h10q3 0 4 5l1 6q0 4-4 1l-2-2H8l-2 2q-4 3-4-1l1-6q1-5 4-5Z M6 11h4 M8 9v4 M15 12h.5 M18 10h.5";
            case CLASSROOM -> "M2 9l10-5 10 5-10 5Z M6 11v6q6 5 12 0v-6 M22 9v8";
            case WEBINAR -> "M2 4h20 M4 4v12h16V4 M12 16v3 M8 22l4-3 4 3 M10 8l5 2-5 2Z";
        };
    }

    public javafx.scene.Node icon(int size) {
        var shape = new javafx.scene.shape.SVGPath();
        shape.setContent(path);
        shape.setFill(null);
        shape.setStroke(color);
        shape.setStrokeWidth(2);
        shape.setStrokeLineCap(StrokeLineCap.ROUND);
        shape.setStrokeLineJoin(StrokeLineJoin.ROUND);
        shape.getTransforms().add(new javafx.scene.transform.Scale(size / 24., size / 24.));
        var box = new javafx.scene.layout.StackPane(new javafx.scene.Group(shape));
        box.setMinSize(size, size);
        box.setMaxSize(size, size);
        return box;
    }

    javafx.scene.layout.StackPane badge() {
        var box = new javafx.scene.layout.StackPane(icon(21));
        box.setMinSize(38, 38);
        box.setMaxSize(38, 38);
        box.setBackground(new javafx.scene.layout.Background(new javafx.scene.layout.BackgroundFill(
                color.deriveColor(0, 1, 1, .15), new javafx.scene.layout.CornerRadii(12), null)));
        javafx.scene.control.Tooltip.install(box, new javafx.scene.control.Tooltip(type.label));
        return box;
    }

    public static MeetingKind of(String value) {
        try {
            return new MeetingKind(RoomType.fromCode(value));
        } catch (IllegalArgumentException unknown) {
            return new MeetingKind(RoomType.MEETING);
        }
    }

    public RoomType type() { return type; }
}
