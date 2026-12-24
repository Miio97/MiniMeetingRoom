package client.UI.components;

import client.UI.SceneManager;
import client.meeting.MeetingSession;
import client.meeting.RoomInteraction;

import com.google.gson.*;

import javafx.animation.Animation;
import javafx.animation.PauseTransition;
import javafx.application.Platform;
import javafx.geometry.Pos;
import javafx.scene.canvas.Canvas;
import javafx.scene.canvas.GraphicsContext;
import javafx.scene.control.*;
import javafx.scene.image.Image;
import javafx.scene.image.ImageView;
import javafx.scene.input.MouseButton;
import javafx.scene.input.MouseEvent;
import javafx.scene.layout.*;
import javafx.scene.paint.Color;
import javafx.scene.shape.Circle;
import javafx.util.Duration;

import java.util.*;

/** Transparent annotation overlay on top of the shared screen (layer = "screen"). */
public final class ScreenAnnotationOverlay extends StackPane
        implements RoomInteraction.Listener, AutoCloseable {
    private static final String[] COLORS = {"#FF5D5D", "#FFB020", "#2ECC71", "#0984E3", "#6C5CE7"};

    private record Pt(String id, String color, int width, double x, double y) {}

    private final MeetingSession session;
    private final RoomInteraction model;
    private final String self;
    private final ImageView imageView;
    private final Canvas canvas = new Canvas();
    private final Canvas preview = new Canvas();
    private final ArrayDeque<Pt> outbox = new ArrayDeque<>();
    private final PauseTransition pump = new PauseTransition(Duration.millis(60));
    private final ToggleButton drawToggle = new ToggleButton("Vẽ lên màn hình");
    private final FlowPane palette = new FlowPane(4, 4);
    private final Button clearBtn;
    private String color = COLORS[0], strokeId, activeKind = "PEN";
    private int strokePoints, strokeWidth = 4;
    private String erasing;
    private long lastErase;
    private double dragStartX, dragStartY;
    private boolean draggingShape, inFlight, closed;
    private final boolean desktopSurface;
    private final FlowPane bar;
    private final Label error = Ui.label("", "error-text");
    private final javafx.beans.value.ChangeListener<Image> imageListener = (o, a, b) -> paintAll();
    private final javafx.beans.value.ChangeListener<common.meeting.RoomSnapshot> roomListener;

    public ScreenAnnotationOverlay(MeetingSession session, ImageView imageView) {
        this(session, imageView, false);
    }

    public ScreenAnnotationOverlay(MeetingSession session, ImageView imageView, boolean desktopSurface) {
        this.session = session;
        this.model = session.interaction();
        this.self = session.selfParticipantId();
        this.imageView = imageView;
        this.desktopSurface = desktopSurface;
        roomListener = (o, a, b) -> {
            if (canDraw() != !drawToggle.isDisabled()) refreshMode();
        };
        session.roomProperty().addListener(roomListener);

        setMinSize(0, 0);
        setPickOnBounds(false);
        canvas.setMouseTransparent(true);
        canvas.widthProperty().bind(widthProperty());
        canvas.heightProperty().bind(heightProperty());
        preview.widthProperty().bind(widthProperty());
        preview.heightProperty().bind(heightProperty());
        preview.setMouseTransparent(true);
        widthProperty().addListener((o, a, b) -> paintAll());
        heightProperty().addListener((o, a, b) -> paintAll());
        if (imageView != null) {
            imageView.imageProperty().addListener(imageListener);
        }

        canvas.setOnMousePressed(this::pressed);
        canvas.setOnMouseDragged(this::dragged);
        canvas.setOnMouseReleased(this::released);
        pump.setOnFinished(e -> send());

        drawToggle.getStyleClass().add("small-button");
        drawToggle.setOnAction(e -> refreshMode());

        ToggleGroup tools = new ToggleGroup();
        ToggleButton pen = kindBtn("Bút", "PEN", tools);
        pen.setSelected(true);
        ToggleButton arrow = kindBtn("Mũi tên", "ARROW", tools);
        ToggleButton rect = kindBtn("Khung", "RECT", tools);
        ToggleButton text = kindBtn("Chữ", "TEXT", tools);

        palette.getChildren().addAll(pen, arrow, rect, text);
        for (String c : COLORS) {
            Button b = new Button();
            b.setGraphic(new Circle(6, Color.web(c)));
            b.getStyleClass().add("small-button");
            b.setOnAction(e -> color = c);
            palette.getChildren().add(b);
        }
        clearBtn = Ui.button("Xóa", "danger", this::clearAll);
        clearBtn.getStyleClass().add("small-button");
        Button undoBtn = Ui.button("Hoàn tác", "secondary", this::undo);
        undoBtn.getStyleClass().add("small-button");
        palette.getChildren().addAll(undoBtn, clearBtn);

        bar = new FlowPane(6, 6, drawToggle, palette, error);
        bar.getStyleClass().add("screen-annot-bar");
        bar.setMaxSize(USE_PREF_SIZE, USE_PREF_SIZE);
        StackPane.setAlignment(bar, Pos.TOP_RIGHT);
        if (!desktopSurface) StackPane.setMargin(bar, new javafx.geometry.Insets(0,58,0,0));

        getChildren().addAll(canvas, preview, bar);
        model.addListener(this);
        refreshMode();
        paintAll();
    }

    public javafx.scene.Node detachControls() { getChildren().remove(bar); return bar; }
    public javafx.beans.property.ReadOnlyBooleanProperty drawingProperty() { return drawToggle.selectedProperty(); }
    public boolean drawing() { return drawToggle.isSelected(); }
    public void drawing(boolean value) { drawToggle.setSelected(value); refreshMode(); }
    public javafx.beans.property.ReadOnlyStringProperty errorProperty() { return error.textProperty(); }
    public boolean canAnnotate() { return canDraw(); }

    public javafx.scene.Node drawingTools(Runnable onClose) {
        var tools = new ToggleGroup();
        var pen = ShareUi.toggle("pen", ""); pen.setId("share-tool-pen");
        pen.getStyleClass().addAll("share-icon-only", "share-pen"); pen.setTooltip(new Tooltip("Bút vẽ"));
        pen.setToggleGroup(tools); pen.setSelected(true);
        var eraser = ShareUi.toggle("eraser", "Tẩy"); eraser.setId("share-tool-eraser"); eraser.setToggleGroup(tools);
        pen.setOnAction(e -> { pen.setSelected(true); activeKind = "PEN"; });
        eraser.setOnAction(e -> { eraser.setSelected(true); activeKind = "ERASER"; });
        var shapes = new MenuButton("", ShareUi.icon("shapes"));
        shapes.getStyleClass().addAll("share-button", "share-icon-only"); shapes.setTooltip(new Tooltip("Hình và chữ"));
        String[] kinds = {"ARROW", "RECT", "LINE", "TEXT"};
        String[] names = {"Mũi tên", "Khung chữ nhật", "Đường thẳng", "Chữ"};
        for (int i = 0; i < kinds.length; i++) {
            String kind = kinds[i]; var item = new MenuItem(names[i]);
            item.setOnAction(e -> { tools.selectToggle(null); activeKind = kind; }); shapes.getItems().add(item);
        }
        var colors = new javafx.scene.layout.HBox(6);
        var colorGroup = new ToggleGroup();
        String[] paletteColors = {"#E5484D", "#0984E3", "#2ECC71", "#6C5CE7", "#FF9F43", "#1F2430"};
        color = paletteColors[0];
        for (String c : paletteColors) {
            var dot = new Circle(9, Color.web(c)); dot.setStroke(Color.color(1,1,1,.25));
            var swatch = new ToggleButton("", dot);
            swatch.getStyleClass().add("share-swatch"); swatch.setToggleGroup(colorGroup); swatch.setSelected(c.equals(color));
            swatch.setAccessibleText("Màu " + c); swatch.setOnAction(e -> { swatch.setSelected(true); color = c; if ("ERASER".equals(activeKind)) pen.fire(); });
            colors.getChildren().add(swatch);
        }
        colors.setAlignment(Pos.CENTER);
        var sizes = new javafx.scene.layout.HBox(2); sizes.setAlignment(Pos.CENTER);
        var sizeGroup = new ToggleGroup();
        for (int width : new int[] {2, 4, 8}) {
            var size = new ToggleButton("", new Circle(width/2.0+1, Color.web("#C5BAFF")));
            size.getStyleClass().add("share-width"); size.setToggleGroup(sizeGroup); size.setSelected(width == strokeWidth);
            size.setAccessibleText("Độ dày " + width); size.setOnAction(e -> { size.setSelected(true); strokeWidth = width; }); sizes.getChildren().add(size);
        }
        var undo = ShareUi.button("undo", "", this::undo); undo.getStyleClass().add("share-icon-only"); undo.setTooltip(new Tooltip("Hoàn tác nét của bạn"));
        var clear = ShareUi.button("trash", "Xóa", this::clearAll); clear.getStyleClass().add("share-clear");
        clear.disableProperty().bind(javafx.beans.binding.Bindings.createBooleanBinding(() -> !session.isHost(),session.roomProperty()));
        clear.setTooltip(new Tooltip("Chủ phòng có thể xóa tất cả chú thích"));
        var close = ShareUi.button("close", "", onClose); close.getStyleClass().add("share-icon-only"); close.setAccessibleText("Đóng công cụ vẽ");
        var row = ShareUi.row(pen, eraser, shapes, ShareUi.divider(), colors, ShareUi.divider(), sizes, ShareUi.divider(), undo, clear, close);
        row.getStyleClass().add("share-draw-bar"); row.setId("share-drawing-tools"); return row;
    }

    private ToggleButton kindBtn(String label, String kind, ToggleGroup group) {
        ToggleButton b = new ToggleButton(label);
        b.getStyleClass().add("small-button");
        b.setToggleGroup(group);
        b.setOnAction(e -> {
            if (!b.isSelected()) b.setSelected(true);
            activeKind = kind;
        });
        return b;
    }

    private boolean canDraw() {
        return session.isHost() || model.wbOpen() || (self != null && model.wbEditors().contains(self));
    }

    private void refreshMode() {
        boolean writable = canDraw();
        drawToggle.setDisable(!writable);
        if (!writable) drawToggle.setSelected(false);
        boolean active = drawToggle.isSelected() && writable;
        canvas.setMouseTransparent(!active);
        canvas.setCursor(active ? javafx.scene.Cursor.CROSSHAIR : javafx.scene.Cursor.DEFAULT);
        if (!active) {
            strokeId = null; draggingShape = false;
            preview.getGraphicsContext2D().clearRect(0, 0, preview.getWidth(), preview.getHeight());
        }
        palette.setVisible(active);
        palette.setManaged(active);
        clearBtn.setVisible(session.isHost());
        clearBtn.setManaged(session.isHost());
        paintAll();
    }

    private double[] rect() {
        double w = getWidth(), h = getHeight();
        if (w <= 0 || h <= 0) return new double[] {0, 0, 1, 1};
        if (desktopSurface) return new double[] {0, 0, w, h};
        if (imageView != null) {
            Image img = imageView.getImage();
            if (img != null && img.getWidth() > 0 && img.getHeight() > 0) {
                double maxW = Math.max(1, w - 16), maxH = Math.max(1, h - 16);
                double scale = Math.min(maxW / img.getWidth(), maxH / img.getHeight());
                double rw = img.getWidth() * scale, rh = img.getHeight() * scale;
                return new double[] {(w - rw) / 2, (h - rh) / 2, rw, rh};
            }
        }
        double bw = Math.min(w - 16, (h - 16) * 16 / 9), bh = bw * 9 / 16;
        return new double[] {(w - bw) / 2, (h - bh) / 2, Math.max(1, bw), Math.max(1, bh)};
    }

    @Override public void redraw() { Platform.runLater(this::paintAll); }

    @Override public void permissions(boolean open, Set<String> editors) {
        Platform.runLater(this::refreshMode);
    }

    @Override public void stroke(RoomInteraction.Stroke s, int from) {
        if (!"screen".equals(s.layer)) return;
        Platform.runLater(() -> {
            GraphicsContext g = canvas.getGraphicsContext2D();
            double[] r = rect();
            g.save();
            g.beginPath(); g.rect(r[0], r[1], r[2], r[3]); g.clip();
            WhiteboardPane.drawStroke(g, s, from, r);
            g.restore();
        });
    }

    private void paintAll() {
        GraphicsContext g = canvas.getGraphicsContext2D();
        g.clearRect(0, 0, canvas.getWidth(), canvas.getHeight());
        if (desktopSurface && drawToggle.isSelected()) {
            // Layered Windows do not receive hits on fully transparent pixels.
            // This almost transparent input surface is excluded from the captured video.
            g.setFill(Color.color(0, 0, 0, .015));
            g.fillRect(0, 0, canvas.getWidth(), canvas.getHeight());
        }
        double[] r = rect();
        g.save();
        g.beginPath(); g.rect(r[0], r[1], r[2], r[3]); g.clip();
        for (var s : model.strokes("screen")) WhiteboardPane.drawStroke(g, s, 0, r);
        g.restore();
    }

    private void pressed(MouseEvent e) {
        if (e.getButton() != MouseButton.PRIMARY || !drawToggle.isSelected() || !canDraw()) return;
        double[] r = rect();
        if (e.getX() < r[0] || e.getY() < r[1] || e.getX() > r[0] + r[2] || e.getY() > r[1] + r[3]) return;
        double nx = norm(e.getX(), r[0], r[2]), ny = norm(e.getY(), r[1], r[3]);
        if ("ERASER".equals(activeKind)) { eraseAt(e.getX(), e.getY(), r); return; }
        if ("TEXT".equals(activeKind)) {
            TextInputDialog d = new TextInputDialog();
            d.setTitle("Chú thích trên màn hình");
            d.setHeaderText("Nhập nội dung chú thích");
            if (getScene() != null) d.initOwner(getScene().getWindow());
            Ui.style(d);
            d.showAndWait().ifPresent(txt -> {
                String t = txt.trim();
                if (!t.isEmpty()) sendShapeOrText("TEXT", t.length() > 200 ? t.substring(0, 200) : t, 14, List.of(new double[] {nx, ny}));
            });
            return;
        }
        if (!"PEN".equals(activeKind)) {
            dragStartX = nx;
            dragStartY = ny;
            draggingShape = true;
            return;
        }
        strokeId = UUID.randomUUID().toString();
        strokePoints = 0;
        addPenPoint(nx, ny);
    }

    private void dragged(MouseEvent e) {
        if (!drawToggle.isSelected() || !canDraw()) return;
        double[] r = rect();
        double nx = norm(e.getX(), r[0], r[2]), ny = norm(e.getY(), r[1], r[3]);
        if ("ERASER".equals(activeKind)) { eraseAt(e.getX(), e.getY(), r); return; }
        if (draggingShape) { shapePreview(nx, ny, r); return; }
        if (strokeId == null) return;
        if (strokePoints >= 1500) { strokeId = UUID.randomUUID().toString(); strokePoints = 0; }
        addPenPoint(nx, ny);
    }

    private void released(MouseEvent e) {
        preview.getGraphicsContext2D().clearRect(0, 0, preview.getWidth(), preview.getHeight());
        if (draggingShape) {
            draggingShape = false;
            double[] r = rect();
            double nx = norm(e.getX(), r[0], r[2]), ny = norm(e.getY(), r[1], r[3]);
            if (drawToggle.isSelected() && canDraw()) sendShapeOrText(activeKind, "", strokeWidth, List.of(new double[] {dragStartX, dragStartY}, new double[] {nx, ny}));
        }
        strokeId = null;
    }

    private void addPenPoint(double x, double y) {
        model.append(strokeId, self, color, strokeWidth, false, "PEN", false, "", "screen", List.of(new double[] {x, y}));
        outbox.add(new Pt(strokeId, color, strokeWidth, x, y));
        strokePoints++;
        if (!inFlight && pump.getStatus() != Animation.Status.RUNNING) pump.playFromStart();
    }

    private void sendShapeOrText(String kind, String text, int w, List<double[]> pts) {
        String id = UUID.randomUUID().toString();
        model.append(id, self, color, w, false, kind, false, text, "screen", pts);
        var flat = new JsonArray();
        for (double[] p : pts) { flat.add(p[0]); flat.add(p[1]); }
        var body = new JsonObject();
        body.addProperty("id", id);
        body.addProperty("color", color);
        body.addProperty("width", w);
        body.addProperty("eraser", false);
        body.addProperty("kind", kind);
        body.addProperty("fill", false);
        body.addProperty("layer", "screen");
        if ("TEXT".equals(kind)) body.addProperty("text", text);
        body.add("pts", flat);
        session.interact("WB_STROKE", body).whenComplete((reply, failure) -> Platform.runLater(() -> {
            if (closed) return;
            if (failure != null) { model.remove(id, "screen"); error.setText(SceneManager.connectionError(failure)); }
            else error.setText("");
        }));
    }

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
        body.addProperty("eraser", false);
        body.addProperty("kind", "PEN");
        body.addProperty("layer", "screen");
        body.add("pts", flat);
        inFlight = true;
        session.interact("WB_STROKE", body).whenComplete((r, e) -> Platform.runLater(() -> {
            inFlight = false;
            if (closed) return;
            if (e != null) {
                outbox.clear();
                error.setText(SceneManager.connectionError(e));
                model.remove(first.id(), "screen");
            } else error.setText("");
            if (!outbox.isEmpty() && !closed) pump.playFromStart();
        }));
    }

    private void undo() {
        var body = new JsonObject();
        body.addProperty("layer", "screen");
        session.interact("WB_UNDO", body).whenComplete((r, e) -> Platform.runLater(() -> {
            if (e == null) {
                String id = r.get("id").getAsString();
                if (!id.isEmpty()) model.remove(id, "screen");
            }
        }));
    }

    private void shapePreview(double nx, double ny, double[] r) {
        var g = preview.getGraphicsContext2D();
        g.clearRect(0, 0, preview.getWidth(), preview.getHeight());
        g.setStroke(Color.web(color)); g.setLineWidth(strokeWidth);
        double x = r[0]+dragStartX*r[2], y = r[1]+dragStartY*r[3], endX = r[0]+nx*r[2], endY = r[1]+ny*r[3];
        if ("RECT".equals(activeKind)) g.strokeRect(Math.min(x,endX), Math.min(y,endY), Math.abs(endX-x), Math.abs(endY-y));
        else {
            g.strokeLine(x, y, endX, endY);
            if ("ARROW".equals(activeKind)) {
                double angle = Math.atan2(endY-y, endX-x), length = Math.max(10, strokeWidth*3);
                for (double a : new double[] {angle-Math.PI/6, angle+Math.PI/6})
                    g.strokeLine(endX, endY, endX-length*Math.cos(a), endY-length*Math.sin(a));
            }
        }
    }

    private void eraseAt(double x, double y, double[] r) {
        if (erasing != null || System.nanoTime()-lastErase < 100_000_000L) return;
        if (inFlight || !outbox.isEmpty()) { error.setText("Đang đồng bộ nét vẽ. Vui lòng tẩy lại sau giây lát."); return; }
        var strokes = model.strokes("screen");
        for (int i = strokes.size()-1; i >= 0; i--) {
            var s = strokes.get(i);
            if (!Objects.equals(self, s.owner) && !session.isHost()) continue;
            double distance = Double.MAX_VALUE;
            var points = s.points;
            for (int p = 0; p < points.size(); p++) {
                var a = points.get(p); var b = points.get(Math.max(0,p-1));
                double ax = r[0]+a[0]*r[2], ay = r[1]+a[1]*r[3], bx = r[0]+b[0]*r[2], by = r[1]+b[1]*r[3];
                double dx = ax-bx, dy = ay-by, denom = dx*dx+dy*dy;
                double t = denom == 0 ? 0 : Math.max(0, Math.min(1, ((x-bx)*dx+(y-by)*dy)/denom));
                distance = Math.min(distance, Math.hypot(x-(bx+t*dx), y-(by+t*dy)));
            }
            if ("RECT".equals(s.kind) && points.size() >= 2) {
                var a = points.getFirst(); var b = points.getLast();
                double left=r[0]+Math.min(a[0],b[0])*r[2], right=r[0]+Math.max(a[0],b[0])*r[2];
                double top=r[1]+Math.min(a[1],b[1])*r[3], bottom=r[1]+Math.max(a[1],b[1])*r[3];
                if (x >= left && x <= right && y >= top && y <= bottom)
                    distance = Math.min(Math.min(x-left,right-x),Math.min(y-top,bottom-y));
                else distance = Math.hypot(Math.max(0,Math.max(left-x,x-right)),Math.max(0,Math.max(top-y,y-bottom)));
            } else if ("TEXT".equals(s.kind) && !points.isEmpty()) {
                double size=Math.max(10,s.width*r[2]/960), left=r[0]+points.getFirst()[0]*r[2], baseline=r[1]+points.getFirst()[1]*r[3];
                var text=new javafx.scene.text.Text(s.text); text.setFont(javafx.scene.text.Font.font(size));
                if (x >= left-8 && x <= left+text.getLayoutBounds().getWidth()+8 && y >= baseline-size && y <= baseline+text.getLayoutBounds().getHeight()-size*.7) distance=0;
            }
            if (distance > 14 + s.width) continue;
            erasing = s.id;
            lastErase = System.nanoTime();
            var body = new JsonObject(); body.addProperty("id", s.id); body.addProperty("layer", "screen");
            session.interact("WB_ERASE", body).whenComplete((reply, failure) -> Platform.runLater(() -> {
                erasing = null;
                if (closed) return;
                if (failure == null) { model.remove(s.id, "screen"); error.setText(""); }
                else error.setText(SceneManager.connectionError(failure));
            }));
            return;
        }
    }

    private void clearAll() {
        var body = new JsonObject();
        body.addProperty("layer", "screen");
        session.interact("WB_CLEAR", body).whenComplete((r, e) -> Platform.runLater(() -> {
            if (e == null) model.clearBoard("screen");
        }));
    }

    private static double norm(double v, double origin, double len) {
        double c = Math.max(0, Math.min(1, (v - origin) / len));
        return Math.round(c * 1000) / 1000.0;
    }

    @Override
    public void close() {
        closed = true;
        pump.stop();
        outbox.clear();
        model.removeListener(this);
        session.roomProperty().removeListener(roomListener);
        if (imageView != null) imageView.imageProperty().removeListener(imageListener);
    }
}
