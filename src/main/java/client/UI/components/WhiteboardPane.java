package client.UI.components;

import client.UI.SceneManager;
import client.meeting.MeetingSession;
import client.meeting.RoomInteraction;

import com.google.gson.*;

import javafx.animation.Animation;
import javafx.animation.PauseTransition;
import javafx.application.Platform;
import javafx.scene.canvas.Canvas;
import javafx.scene.canvas.GraphicsContext;
import javafx.scene.control.*;
import javafx.scene.input.MouseButton;
import javafx.scene.input.MouseEvent;
import javafx.scene.layout.*;
import javafx.scene.paint.Color;
import javafx.scene.shape.Circle;
import javafx.scene.shape.StrokeLineCap;
import javafx.scene.shape.StrokeLineJoin;
import javafx.util.Duration;

import java.util.*;

public final class WhiteboardPane extends BorderPane implements RoomInteraction.Listener, AutoCloseable {
    private static final String[] COLORS = {"#1F2430", "#E5484D", "#0984E3", "#2ECC71", "#6C5CE7", "#FF9F43"};

    private record Pt(String id, String color, int width, boolean eraser, double x, double y) {}

    private final MeetingSession session;
    private final RoomInteraction model;
    private final String self;
    private final Pane holder = new Pane();
    private final Canvas canvas = new Canvas();
    private final ArrayDeque<Pt> outbox = new ArrayDeque<>();
    private final PauseTransition pump = new PauseTransition(Duration.millis(60)); // <= ~16 request/s
    private final Label error = Ui.label("", "error-text");
    private final Button clear;
    private final javafx.beans.value.ChangeListener<Object> hostListener;
    private String color = COLORS[0], strokeId;
    private int width = 4, strokePoints;
    private boolean eraser, inFlight, closed;

    public WhiteboardPane(MeetingSession session, Runnable onClose) {
        this.session = session;
        this.model = session.interaction();
        this.self = session.selfParticipantId();

        holder.setMinSize(0, 0);
        holder.getStyleClass().add("whiteboard-holder");
        holder.getChildren().add(canvas);
        holder.widthProperty().addListener((o, a, w) -> resize());
        holder.heightProperty().addListener((o, a, h) -> resize());
        canvas.setOnMousePressed(this::pressed);
        canvas.setOnMouseDragged(this::dragged);
        canvas.setOnMouseReleased(e -> strokeId = null);
        pump.setOnFinished(e -> send());

        ToggleButton eraserButton = new ToggleButton("Tẩy");
        eraserButton.setOnAction(e -> eraser = eraserButton.isSelected());
        HBox tools = Ui.row(8);
        for (String c : COLORS) {
            Button b = new Button();
            b.setGraphic(new Circle(9, Color.web(c)));
            b.getStyleClass().add("small-button");
            b.setOnAction(e -> { color = c; eraser = false; eraserButton.setSelected(false); });
            tools.getChildren().add(b);
        }
        ComboBox<Integer> sizes = new ComboBox<>();
        sizes.getItems().setAll(2, 4, 8, 14);
        sizes.setValue(4);
        sizes.valueProperty().addListener((o, a, v) -> { if (v != null) width = v; });
        clear = Ui.button("Xóa hết", "danger", this::clearAll);
        tools.getChildren().addAll(eraserButton, sizes, Ui.button("Hoàn tác", "secondary", this::undo),
                clear, Ui.spacer(), Ui.button("Đóng bảng", "secondary", onClose));
        tools.setMinHeight(40);

        hostListener = (o, a, b) -> clear.setVisible(session.isHost());
        session.roomProperty().addListener(hostListener);
        clear.setVisible(session.isHost());
        clear.managedProperty().bind(clear.visibleProperty());

        error.managedProperty().bind(error.textProperty().isNotEmpty());
        error.visibleProperty().bind(error.managedProperty());
        setTop(tools);
        setCenter(holder);
        setBottom(error);
        setMinSize(0, 0);
        model.addListener(this);
    }

    // ---- hình học ----
    private double[] rect() {
        double w = canvas.getWidth(), h = canvas.getHeight();
        double bw = Math.min(w, h * 16 / 9), bh = bw * 9 / 16;
        return new double[] {(w - bw) / 2, (h - bh) / 2, bw, bh};
    }

    private void resize() {
        canvas.setWidth(holder.getWidth());
        canvas.setHeight(holder.getHeight());
        paintAll();
    }

    // ---- vẽ ----
    @Override public void redraw() { Platform.runLater(this::paintAll); }

    @Override public void stroke(RoomInteraction.Stroke s, int from) {
        Platform.runLater(() -> {
            var g = canvas.getGraphicsContext2D();
            var r = rect();
            g.save();
            g.beginPath(); g.rect(r[0], r[1], r[2], r[3]); g.clip();
            draw(g, s, from, r);
            g.restore();
        });
    }

    private void paintAll() {
        var g = canvas.getGraphicsContext2D();
        g.clearRect(0, 0, canvas.getWidth(), canvas.getHeight());
        var r = rect();
        g.setFill(Color.WHITE);
        g.fillRoundRect(r[0], r[1], r[2], r[3], 12, 12);
        g.save();
        g.beginPath(); g.rect(r[0], r[1], r[2], r[3]); g.clip();
        for (var s : model.strokes()) draw(g, s, 0, r);
        g.restore();
    }

    private void draw(GraphicsContext g, RoomInteraction.Stroke s, int from, double[] r) {
        var pts = s.points;
        int n = pts.size();
        if (n == 0) return;
        Color c = s.eraser ? Color.WHITE : Color.web(s.color);
        double lw = Math.max(1, s.width * r[2] / 960.0);
        g.setStroke(c); g.setFill(c); g.setLineWidth(lw);
        g.setLineCap(StrokeLineCap.ROUND); g.setLineJoin(StrokeLineJoin.ROUND);
        if (n == 1) {
            var p = pts.get(0);
            g.fillOval(r[0] + p[0] * r[2] - lw / 2, r[1] + p[1] * r[3] - lw / 2, lw, lw);
            return;
        }
        int start = Math.max(0, from - 1);
        g.beginPath();
        var p0 = pts.get(start);
        g.moveTo(r[0] + p0[0] * r[2], r[1] + p0[1] * r[3]);
        for (int i = start + 1; i < n; i++) {
            var p = pts.get(i);
            g.lineTo(r[0] + p[0] * r[2], r[1] + p[1] * r[3]);
        }
        g.stroke();
    }

    // ---- chuột ----
    private void pressed(MouseEvent e) {
        if (e.getButton() != MouseButton.PRIMARY) return;
        var r = rect();
        if (e.getX() < r[0] || e.getY() < r[1] || e.getX() > r[0] + r[2] || e.getY() > r[1] + r[3]) return;
        strokeId = UUID.randomUUID().toString();
        strokePoints = 0;
        add(e);
    }

    private void dragged(MouseEvent e) {
        if (strokeId == null) return;
        if (strokePoints >= 1500) { strokeId = UUID.randomUUID().toString(); strokePoints = 0; } // server giới hạn 2000 điểm/nét
        add(e);
    }

    private void add(MouseEvent e) {
        var r = rect();
        double x = Math.round(clamp((e.getX() - r[0]) / r[2]) * 1000) / 1000.0;
        double y = Math.round(clamp((e.getY() - r[1]) / r[3]) * 1000) / 1000.0;
        model.append(strokeId, self, color, width, eraser, List.of(new double[] {x, y})); // vẽ local ngay
        outbox.add(new Pt(strokeId, color, width, eraser, x, y));
        strokePoints++;
        if (!inFlight && pump.getStatus() != Animation.Status.RUNNING) pump.playFromStart();
    }

    private static double clamp(double v) { return Math.max(0, Math.min(1, v)); }

    // ---- gửi: tối đa 1 request trong lúc chờ reply, gom điểm để giữ đúng thứ tự ----
    private void send() {
        if (closed || inFlight || outbox.isEmpty()) return;
        Pt first = outbox.peek();
        var flat = new JsonArray();
        int n = 0;
        while (!outbox.isEmpty() && n < 150 && outbox.peek().id().equals(first.id())) {
            var p = outbox.poll();
            flat.add(p.x());
            flat.add(p.y());
            n++;
        }
        var body = new JsonObject();
        body.addProperty("id", first.id());
        body.addProperty("color", first.color());
        body.addProperty("width", first.width());
        body.addProperty("eraser", first.eraser());
        body.add("pts", flat);
        inFlight = true;
        session.interact("WB_STROKE", body).whenComplete((r, e) -> Platform.runLater(() -> {
            inFlight = false;
            error.setText(e == null ? "" : SceneManager.connectionError(e));
            if (!outbox.isEmpty() && !closed) pump.playFromStart();
        }));
    }

    private void undo() {
        session.interact("WB_UNDO", new JsonObject()).whenComplete((r, e) -> Platform.runLater(() -> {
            if (e != null) { error.setText(SceneManager.connectionError(e)); return; }
            String id = r.get("id").getAsString();
            if (!id.isEmpty()) model.remove(id);
        }));
    }

    private void clearAll() {
        session.interact("WB_CLEAR", new JsonObject()).whenComplete((r, e) -> Platform.runLater(() -> {
            if (e != null) error.setText(SceneManager.connectionError(e));
            else model.clearBoard();
        }));
    }

    @Override
    public void close() {
        closed = true;
        pump.stop();
        outbox.clear();
        model.removeListener(this);
        session.roomProperty().removeListener(hostListener);
    }
}
