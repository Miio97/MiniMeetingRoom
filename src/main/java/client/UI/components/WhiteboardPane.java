package client.UI.components;

import client.UI.SceneManager;
import client.meeting.MeetingSession;
import client.meeting.RoomInteraction;

import com.google.gson.*;

import javafx.animation.Animation;
import javafx.animation.PauseTransition;
import javafx.application.Platform;
import javafx.scene.Cursor;
import javafx.scene.canvas.Canvas;
import javafx.scene.canvas.GraphicsContext;
import javafx.scene.control.*;
import javafx.scene.input.MouseButton;
import javafx.scene.input.MouseEvent;
import javafx.scene.input.Clipboard;
import javafx.scene.input.ClipboardContent;
import javafx.scene.input.KeyCode;
import javafx.scene.layout.*;
import javafx.scene.paint.Color;
import javafx.scene.shape.Circle;
import javafx.scene.shape.StrokeLineCap;
import javafx.scene.shape.StrokeLineJoin;
import javafx.scene.text.Font;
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
    private final Canvas overlay = new Canvas();
    private final ArrayDeque<Pt> outbox = new ArrayDeque<>();
    private final PauseTransition pump = new PauseTransition(Duration.millis(60)); // <= ~16 request/s
    private final Label error = Ui.label("", "error-text");
    private boolean reloadPending, reloadFailed;
    private int boardWrites, reloadGeneration;
    private final Label viewOnlyBadge = Ui.label("Bạn chỉ có quyền xem", "caption");
    private final Button clear;
    private final MenuButton permissionMenu = new MenuButton("Quyền");
    private final javafx.beans.value.ChangeListener<Object> hostListener;
    private String color = COLORS[0], strokeId, activeKind = "PEN";
    private int width = 4, strokePoints;
    private boolean eraser, fillShape, inFlight, closed;
    private double dragStartX, dragStartY;
    private boolean draggingShape;
    private RoomInteraction.Stroke movingText;
    private double textOffsetX, textOffsetY;
    private final BoardImages images;
    private RoomInteraction.Stroke selected;
    private boolean resizingImage, imageUpload;
    private double pasteX = .12, pasteY = .18, objectX, objectY, objectW, objectH;
    private ToggleButton selectTool;
    private TextArea textEditor;
    private RoomInteraction.Stroke editingText;
    private double textX, textY;
    private int textSize;
    private String textColor;

    public WhiteboardPane(MeetingSession session, Runnable onClose) {
        this(session, onClose, null);
    }

    public WhiteboardPane(MeetingSession session, Runnable onClose, BoardImages images) {
        this.session = session;
        this.model = session.interaction();
        this.self = session.selfParticipantId();
        this.images = images;
        getStyleClass().add("whiteboard-pane");

        holder.setMinSize(0, 0);
        holder.getStyleClass().add("whiteboard-holder");
        overlay.setMouseTransparent(true);
        holder.getChildren().addAll(canvas, overlay);
        holder.widthProperty().addListener((o, a, w) -> resize());
        holder.heightProperty().addListener((o, a, h) -> resize());
        canvas.setOnMousePressed(this::pressed);
        canvas.setOnMouseDragged(this::dragged);
        canvas.setOnMouseReleased(this::released);
        canvas.setFocusTraversable(true);
        canvas.setOnMouseMoved(e -> { var r = rect(); pasteX = normX(e.getX(), r); pasteY = normY(e.getY(), r); });
        addEventFilter(MouseEvent.MOUSE_PRESSED, e -> {
            if (textEditor == null) return;
            for (javafx.scene.Node node = e.getTarget() instanceof javafx.scene.Node n ? n : null;
                    node != null; node = node.getParent()) {
                if (node == textEditor) return;
            }
            finishTextEditing(true);
        });
        addEventFilter(javafx.scene.input.KeyEvent.KEY_PRESSED, e -> {
            if (!e.isShortcutDown() || e.getTarget() instanceof TextInputControl) return;
            if (e.getCode() == KeyCode.V) { paste(); e.consume(); }
            else if (e.getCode() == KeyCode.C && selected != null) { copySelected(); e.consume(); }
        });
        pump.setOnFinished(e -> send());

        ToggleGroup toolGroup = new ToggleGroup();
        ToggleButton penBtn = toolButton("Bút", "PEN", false, toolGroup);
        penBtn.setSelected(true);
        ToggleButton shapeTool = toolButton("Hình", "RECT", false, toolGroup);
        MenuButton shapes = new MenuButton("Hình: Chữ nhật");
        shapes.getStyleClass().add("small-button");
        String[] kinds = {"LINE", "ARROW", "RECT", "ELLIPSE"};
        String[] names = {"Đường thẳng", "Mũi tên", "Chữ nhật", "Elip"};
        for (int i = 0; i < kinds.length; i++) {
            String kind = kinds[i], name = names[i];
            MenuItem item = new MenuItem(name);
            item.setOnAction(e -> {
                finishTextEditing(true);
                shapeTool.setSelected(true);
                activeKind = kind;
                eraser = false;
                refreshCursor();
                shapes.setText("Hình: " + name);
            });
            shapes.getItems().add(item);
        }
        ToggleButton textBtn = toolButton("Chữ", "TEXT", false, toolGroup);
        ToggleButton eraserBtn = toolButton("Tẩy", "PEN", true, toolGroup);
        selectTool = toolButton("Chọn", "SELECT", false, toolGroup);
        selectTool.setTooltip(new Tooltip("Kéo chữ/ảnh để di chuyển. Kéo góc dưới phải của ảnh để đổi kích thước. Ctrl+C để sao chép."));

        CheckBox fillBox = new CheckBox("Tô đặc");
        fillBox.setOnAction(e -> fillShape = fillBox.isSelected());

        FlowPane tools = new FlowPane(8, 8);
        tools.setPadding(new javafx.geometry.Insets(8));
        HBox palette = Ui.row(6);
        tools.getChildren().add(palette);
        for (String c : COLORS) {
            Button b = new Button();
            b.setGraphic(new Circle(8, Color.web(c)));
            b.getStyleClass().add("small-button");
            b.getStyleClass().add("board-color");
            b.setAccessibleText("Màu " + c);
            b.pseudoClassStateChanged(javafx.css.PseudoClass.getPseudoClass("selected"), c.equals(color));
            b.setOnAction(e -> {
                finishTextEditing(true);
                color = c;
                palette.getChildren().forEach(node -> node.pseudoClassStateChanged(
                        javafx.css.PseudoClass.getPseudoClass("selected"), node == b));
                if (eraser) penBtn.fire();
            });
            palette.getChildren().add(b);
        }
        ComboBox<Integer> sizes = new ComboBox<>();
        sizes.getItems().setAll(2, 4, 8, 14, 24);
        sizes.setValue(4);
        sizes.setPrefWidth(76);
        sizes.valueProperty().addListener((o, a, v) -> {
            finishTextEditing(true);
            if (v != null) width = v;
        });

        clear = Ui.button("Xóa hết", "danger", this::clearAll);
        permissionMenu.getStyleClass().add("small-button");
        permissionMenu.setOnShowing(e -> rebuildPermissionMenu());

        tools.getChildren().addAll(
                penBtn, shapes, textBtn, selectTool, eraserBtn,
                fillBox, Ui.row(6, new Label("Cỡ:"), sizes),
                Ui.button("Hoàn tác", "secondary", this::undo));
        var actions = new FlowPane(8, 8, clear, permissionMenu, viewOnlyBadge,
                Ui.button("Dán", "secondary", this::paste));
        HBox.setHgrow(actions, Priority.ALWAYS);
        var closeBoard = Ui.button("Đóng bảng", "secondary", () -> { finishTextEditing(true); onClose.run(); });
        closeBoard.setMinWidth(Region.USE_PREF_SIZE);
        var actionRow = new HBox(8, actions, closeBoard);
        var toolbars = new VBox(8, tools, actionRow);
        toolbars.getStyleClass().add("whiteboard-tools");
        for (var node : tools.getChildren()) {
            if (node instanceof Region region) region.setMinWidth(Region.USE_PREF_SIZE);
        }
        textBtn.setTooltip(new Tooltip("Bấm lên bảng để nhập chữ. Bấm ra ngoài hoặc Ctrl+Enter để lưu; Esc để hủy. Dùng Chọn để di chuyển chữ."));
        tools.setMinHeight(40);

        hostListener = (o, a, b) -> refreshControls();
        session.roomProperty().addListener(hostListener);
        refreshControls();

        error.managedProperty().bind(error.textProperty().isNotEmpty());
        error.visibleProperty().bind(error.managedProperty());
        error.setTooltip(new Tooltip("Bấm để thử tải lại các ảnh chưa tải được."));
        error.setOnMouseClicked(e -> {
            if (reloadFailed) reload();
            else if (images != null) { images.retryFailed(); error.setText(""); paintAll(); }
        });
        setTop(toolbars);
        BorderPane.setMargin(holder, new javafx.geometry.Insets(12, 0, 0, 0));
        setCenter(holder);
        setBottom(error);
        setMinSize(0, 0);
        model.addListener(this);
    }

    public void reload() {
        reloadGeneration++;
        reloadPending = true;
        reloadFailed = false;
        getTop().setDisable(true);
        getCenter().setDisable(true);
        error.setText("Đang tải bảng trắng…");
        reloadWhenReady();
    }

    private void reloadWhenReady() {
        if (closed || !reloadPending || boardWrites > 0 || !outbox.isEmpty() || imageUpload) return;
        reloadPending = false;
        int generation = reloadGeneration;
        session.reloadWhiteboard().whenComplete((unused, failure) -> Platform.runLater(() -> {
            if (closed || generation != reloadGeneration) return;
            reloadFailed = failure != null;
            getTop().setDisable(reloadFailed);
            getCenter().setDisable(reloadFailed);
            error.setText(failure == null ? "" : "Chưa tải được bảng trắng. Bấm vào đây để tải lại.");
            paintAll();
        }));
    }

    private java.util.concurrent.CompletableFuture<JsonObject> writeBoard(String type, JsonObject body) {
        boardWrites++;
        var sent = session.interact(type, body);
        sent.whenComplete((reply, failure) -> Platform.runLater(() -> {
            boardWrites--;
            // Let the write's FX callback apply its acknowledgement before starting the read.
            if (reloadPending) Platform.runLater(this::reloadWhenReady);
        }));
        return sent;
    }

    private ToggleButton toolButton(String label, String kind, boolean isEraser, ToggleGroup group) {
        ToggleButton btn = new ToggleButton(label);
        btn.getStyleClass().add("small-button");
        btn.setToggleGroup(group);
        btn.setOnAction(e -> {
            finishTextEditing(true);
            if (!btn.isSelected()) {
                btn.setSelected(true);
            }
            activeKind = kind;
            eraser = isEraser;
            refreshCursor();
        });
        return btn;
    }

    private boolean canDraw() {
        return session.isHost() || model.wbOpen() || (self != null && model.wbEditors().contains(self));
    }

    private void refreshControls() {
        boolean host = session.isHost();
        boolean writable = canDraw();
        clear.setVisible(host);
        clear.setManaged(host);
        permissionMenu.setVisible(host);
        permissionMenu.setManaged(host);
        viewOnlyBadge.setVisible(!writable);
        viewOnlyBadge.setManaged(!writable);
        canvas.setDisable(!writable);
        if (!writable) finishTextEditing(false);
        refreshCursor();
    }

    private void refreshCursor() {
        canvas.setCursor(canDraw() && "TEXT".equals(activeKind) ? Cursor.TEXT : Cursor.DEFAULT);
    }

    private void rebuildPermissionMenu() {
        permissionMenu.getItems().clear();
        CheckMenuItem openAll = new CheckMenuItem("Cho mọi người vẽ");
        openAll.setSelected(model.wbOpen());
        openAll.setOnAction(e -> sendPermissionOpen(openAll.isSelected()));
        permissionMenu.getItems().add(openAll);

        var snap = session.snapshot();
        if (snap != null && !snap.participants().isEmpty()) {
            permissionMenu.getItems().add(new SeparatorMenuItem());
            for (var p : snap.participants()) {
                if (p.participantId().equals(self)) continue;
                CheckMenuItem item = new CheckMenuItem(p.displayName());
                item.setSelected(model.wbEditors().contains(p.participantId()));
                item.setDisable(model.wbOpen());
                item.setOnAction(e -> sendPermissionEditor(p.participantId(), item.isSelected()));
                permissionMenu.getItems().add(item);
            }
        }
    }

    private void sendPermissionOpen(boolean open) {
        var body = new JsonObject();
        body.addProperty("open", open);
        session.interact("WB_PERMISSION", body)
                .whenComplete((r, e) -> Platform.runLater(() -> {
                    if (e != null) error.setText(SceneManager.connectionError(e));
                }));
    }

    private void sendPermissionEditor(String participantId, boolean allowed) {
        var body = new JsonObject();
        body.addProperty("targetParticipantId", participantId);
        body.addProperty("allowed", allowed);
        session.interact("WB_PERMISSION", body)
                .whenComplete((r, e) -> Platform.runLater(() -> {
                    if (e != null) error.setText(SceneManager.connectionError(e));
                }));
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
        overlay.setWidth(holder.getWidth());
        overlay.setHeight(holder.getHeight());
        layoutTextEditor();
        paintAll();
    }

    // ---- vẽ ----
    @Override public void redraw() { Platform.runLater(this::paintAll); }

    @Override public void permissions(boolean open, Set<String> editors) {
        Platform.runLater(this::refreshControls);
    }

    @Override public void stroke(RoomInteraction.Stroke s, int from) {
        if (!"board".equals(s.layer)) return;
        Platform.runLater(() -> {
            var g = canvas.getGraphicsContext2D();
            var r = rect();
            g.save();
            g.beginPath(); g.rect(r[0], r[1], r[2], r[3]); g.clip();
            drawItem(g, s, from, r);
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
        var strokes = model.strokes("board");
        if (images != null) images.retain(strokes.stream().filter(s -> "IMAGE".equals(s.kind)).map(s -> s.text).collect(java.util.stream.Collectors.toSet()));
        for (var s : strokes) {
            if (s != editingText) drawItem(g, s, 0, r);
        }
        g.restore();
    }

    private void drawItem(GraphicsContext g, RoomInteraction.Stroke s, int from, double[] r) {
        if (!"IMAGE".equals(s.kind)) { drawStroke(g, s, from, r); return; }
        if (s.points.size() < 2) return;
        var a = s.points.getFirst(); var b = s.points.get(1);
        double x = r[0]+a[0]*r[2], y = r[1]+a[1]*r[3], w = (b[0]-a[0])*r[2], h = (b[1]-a[1])*r[3];
        var image = images == null ? null : images.get(s.text, () -> { if (!closed) paintAll(); }, error::setText);
        if (image != null) g.drawImage(image, x, y, w, h);
        else {
            g.setStroke(Color.LIGHTGRAY); g.strokeRect(x, y, w, h);
            g.setFill(Color.GRAY); g.setFont(Font.font(13)); g.fillText("Đang tải ảnh…", x+6, y+20);
        }
        if (selected == s && "SELECT".equals(activeKind)) {
            g.setStroke(Color.web("#6C5CE7")); g.setLineWidth(2); g.strokeRect(x, y, w, h);
            g.setFill(Color.web("#6C5CE7")); g.fillRect(x+w-6, y+h-6, 12, 12);
        }
    }

    private RoomInteraction.Stroke objectAt(double x, double y, double[] r) {
        var text = textAt(x, y, r);
        var strokes = model.strokes("board");
        for (int i = strokes.size()-1; i >= 0; i--) {
            var s = strokes.get(i);
            if (s == text) return s;
            if (!"IMAGE".equals(s.kind) || s.points.size() < 2 || !(Objects.equals(self, s.owner) || session.isHost())) continue;
            var a = s.points.getFirst(); var b = s.points.get(1);
            if (x >= r[0]+a[0]*r[2]-8 && x <= r[0]+b[0]*r[2]+8
                    && y >= r[1]+a[1]*r[3]-8 && y <= r[1]+b[1]*r[3]+8) return s;
        }
        return null;
    }

    private void imagePosition(double nx, double ny) {
        if (resizingImage) {
            double ratio = objectH/objectW;
            double minWidth = Math.max(.01, .01/ratio);
            objectW = Math.max(minWidth, Math.min(1-objectX, nx-objectX));
            objectH = objectW*ratio;
            if (objectH > 1-objectY) { objectH = 1-objectY; objectW = objectH/ratio; }
        } else {
            objectX = Math.max(0, Math.min(1-objectW, nx-textOffsetX));
            objectY = Math.max(0, Math.min(1-objectH, ny-textOffsetY));
        }
    }

    private void paste() {
        if (!canDraw() || closed) { error.setText("Bạn chỉ có quyền xem bảng trắng."); return; }
        var clipboard = Clipboard.getSystemClipboard();
        if (clipboard.hasImage()) {
            if (images == null) { error.setText("Chức năng ảnh cần kết nối kênh tệp của phòng."); return; }
            if (imageUpload) { error.setText("Đang xử lý ảnh trước. Vui lòng chờ."); return; }
            if (model.strokes("board").stream().filter(s -> "IMAGE".equals(s.kind)).count() >= 12) {
                error.setText("Mỗi bảng hỗ trợ tối đa 12 ảnh. Hoàn tác hoặc xóa bớt ảnh trước."); return;
            }
            var image = clipboard.getImage();
            if (image == null) return;
            double x = pasteX, y = pasteY;
            imageUpload = true; error.setText("Đang thu nhỏ, nén và gửi ảnh…");
            images.upload(image).whenComplete((uploaded, failure) -> Platform.runLater(() -> {
                imageUpload = false;
                if (reloadPending) Platform.runLater(this::reloadWhenReady);
                if (closed) return;
                if (failure != null) { error.setText("Không dán được ảnh: " + failure.getMessage()); return; }
                if (!canDraw()) { error.setText("Quyền vẽ đã thay đổi. Ảnh đã gửi có trong mục Tệp."); return; }
                double w = .4, h = w * 16.0 / 9.0 * uploaded.height() / uploaded.width();
                if (h > .6) { w *= .6/h; h = .6; }
                w = Math.max(.01, w); h = Math.max(.01, h);
                double left = Math.min(x, 1-w), top = Math.min(y, 1-h);
                sendShapeOrText("IMAGE", false, uploaded.fileId(), 4,
                        List.of(new double[] {left, top}, new double[] {left+w, top+h}));
                selectTool.setSelected(true); activeKind = "SELECT"; eraser = false;
                refreshCursor();
            }));
        } else if (clipboard.hasString()) {
            String value = clipboard.getString().replace("\r\n", "\n").replace('\r', '\n').strip();
            if (value.isEmpty()) return;
            if (value.length() > 200) { error.setText("Mỗi khối chữ tối đa 200 ký tự. Hãy dùng Tài liệu cho nội dung dài."); return; }
            sendShapeOrText("TEXT", false, value, Math.max(10, Math.min(96, width*3)), List.of(new double[] {pasteX, pasteY}));
            selectTool.setSelected(true); activeKind = "SELECT"; eraser = false;
            refreshCursor();
        } else error.setText("Clipboard chưa có ảnh hoặc văn bản.");
        canvas.requestFocus();
    }

    private void copySelected() {
        var content = new ClipboardContent();
        if ("TEXT".equals(selected.kind)) content.putString(selected.text);
        else if ("IMAGE".equals(selected.kind) && images != null) {
            var image = images.get(selected.text, () -> {}, error::setText);
            if (image == null) { error.setText("Chờ ảnh tải xong rồi sao chép lại."); return; }
            content.putImage(image);
        } else return;
        Clipboard.getSystemClipboard().setContent(content);
    }

    public static void drawStroke(GraphicsContext g, RoomInteraction.Stroke s, int from, double[] r) {
        var pts = s.points;
        int n = pts.size();
        if (n == 0) return;
        Color c = s.eraser ? Color.WHITE : Color.web(s.color);
        double lw = Math.max(1, s.width * r[2] / 960.0);
        g.setStroke(c); g.setFill(c); g.setLineWidth(lw);
        g.setLineCap(StrokeLineCap.ROUND); g.setLineJoin(StrokeLineJoin.ROUND);

        switch (s.kind) {
            case "IMAGE" -> { return; }
            case "LINE", "ARROW" -> {
                if (n < 2) return;
                var a = pts.get(0);
                var b = pts.get(n - 1);
                double x1 = r[0] + a[0] * r[2], y1 = r[1] + a[1] * r[3];
                double x2 = r[0] + b[0] * r[2], y2 = r[1] + b[1] * r[3];
                g.strokeLine(x1, y1, x2, y2);
                if ("ARROW".equals(s.kind)) drawArrowHead(g, x1, y1, x2, y2, lw);
                return;
            }
            case "RECT" -> {
                if (n < 2) return;
                var a = pts.get(0);
                var b = pts.get(n - 1);
                double x1 = r[0] + a[0] * r[2], y1 = r[1] + a[1] * r[3];
                double x2 = r[0] + b[0] * r[2], y2 = r[1] + b[1] * r[3];
                double rx = Math.min(x1, x2), ry = Math.min(y1, y2);
                double rw = Math.abs(x2 - x1), rh = Math.abs(y2 - y1);
                if (s.fill) g.fillRect(rx, ry, rw, rh);
                else g.strokeRect(rx, ry, rw, rh);
                return;
            }
            case "ELLIPSE" -> {
                if (n < 2) return;
                var a = pts.get(0);
                var b = pts.get(n - 1);
                double x1 = r[0] + a[0] * r[2], y1 = r[1] + a[1] * r[3];
                double x2 = r[0] + b[0] * r[2], y2 = r[1] + b[1] * r[3];
                double rx = Math.min(x1, x2), ry = Math.min(y1, y2);
                double rw = Math.abs(x2 - x1), rh = Math.abs(y2 - y1);
                if (s.fill) g.fillOval(rx, ry, rw, rh);
                else g.strokeOval(rx, ry, rw, rh);
                return;
            }
            case "TEXT" -> {
                var p = pts.get(0);
                double fontSize = Math.max(10, s.width * r[2] / 960.0);
                g.setFont(Font.font(fontSize));
                double y = r[1] + p[1] * r[3];
                for (String line : s.text.split("\n", -1)) { g.fillText(line, r[0] + p[0] * r[2], y); y += fontSize * 1.25; }
                return;
            }
            default -> {}
        }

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

    private static void drawArrowHead(GraphicsContext g, double x1, double y1, double x2, double y2, double lw) {
        double angle = Math.atan2(y2 - y1, x2 - x1);
        double headLen = Math.max(10, lw * 3.2);
        double a1 = angle - Math.PI / 6;
        double a2 = angle + Math.PI / 6;
        g.strokeLine(x2, y2, x2 - headLen * Math.cos(a1), y2 - headLen * Math.sin(a1));
        g.strokeLine(x2, y2, x2 - headLen * Math.cos(a2), y2 - headLen * Math.sin(a2));
    }

    // ---- chuột ----
    private void pressed(MouseEvent e) {
        if (e.getButton() != MouseButton.PRIMARY || !canDraw()) return;
        finishTextEditing(true);
        canvas.requestFocus();
        var r = rect();
        if (e.getX() < r[0] || e.getY() < r[1] || e.getX() > r[0] + r[2] || e.getY() > r[1] + r[3]) return;
        double nx = normX(e.getX(), r), ny = normY(e.getY(), r);
        if ("SELECT".equals(activeKind)) {
            var hit = objectAt(e.getX(), e.getY(), r);
            selected = hit;
            paintAll();
            if (hit != null) {
                movingText = hit;
                textOffsetX = nx - hit.points.getFirst()[0]; textOffsetY = ny - hit.points.getFirst()[1];
                objectX = hit.points.getFirst()[0]; objectY = hit.points.getFirst()[1];
                if ("IMAGE".equals(hit.kind)) {
                    objectW = hit.points.get(1)[0] - objectX; objectH = hit.points.get(1)[1] - objectY;
                    resizingImage = Math.abs(e.getX() - (r[0]+hit.points.get(1)[0]*r[2])) < 18
                            && Math.abs(e.getY() - (r[1]+hit.points.get(1)[1]*r[3])) < 18;
                } else if (e.getClickCount() == 2) { movingText = null; editText(hit); }
            }
            return;
        }
        if ("TEXT".equals(activeKind)) {
            var hit = textAt(e.getX(), e.getY(), r);
            beginTextEditing(hit, nx, ny);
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
        if (!canDraw()) return;
        var r = rect();
        double nx = normX(e.getX(), r), ny = normY(e.getY(), r);
        if (movingText != null) {
            if ("IMAGE".equals(movingText.kind)) {
                imagePosition(nx, ny);
                var g = overlay.getGraphicsContext2D();
                g.clearRect(0, 0, overlay.getWidth(), overlay.getHeight());
                g.setStroke(Color.web("#6C5CE7")); g.setLineWidth(2);
                g.strokeRect(r[0]+objectX*r[2], r[1]+objectY*r[3], objectW*r[2], objectH*r[3]);
                return;
            }
            var g = overlay.getGraphicsContext2D();
            g.clearRect(0, 0, overlay.getWidth(), overlay.getHeight());
            g.setFill(Color.web(movingText.color));
            g.setFont(Font.font(Math.max(10, movingText.width * r[2] / 960.0)));
            g.fillText(movingText.text, r[0] + clamp(nx - textOffsetX) * r[2],
                    r[1] + clamp(ny - textOffsetY) * r[3]);
            return;
        }
        if (draggingShape) {
            drawPreview(nx, ny, r);
            return;
        }
        if (strokeId == null) return;
        if (strokePoints >= 1500) { strokeId = UUID.randomUUID().toString(); strokePoints = 0; }
        addPenPoint(nx, ny);
    }

    private void released(MouseEvent e) {
        if (movingText != null) {
            var text = movingText;
            movingText = null;
            overlay.getGraphicsContext2D().clearRect(0, 0, overlay.getWidth(), overlay.getHeight());
            var r = rect();
            if ("IMAGE".equals(text.kind)) {
                imagePosition(normX(e.getX(), r), normY(e.getY(), r));
                updateText(text, text.text, objectX, objectY);
                resizingImage = false;
                return;
            }
            updateText(text, text.text, clamp(normX(e.getX(), r) - textOffsetX),
                    clamp(normY(e.getY(), r) - textOffsetY));
            return;
        }
        if (draggingShape) {
            draggingShape = false;
            overlay.getGraphicsContext2D().clearRect(0, 0, overlay.getWidth(), overlay.getHeight());
            var r = rect();
            double nx = normX(e.getX(), r), ny = normY(e.getY(), r);
            sendShapeOrText(activeKind, fillShape, "", Math.min(40, width), List.of(
                    new double[] {dragStartX, dragStartY},
                    new double[] {nx, ny}));
        }
        strokeId = null;
    }

    private void drawPreview(double nx, double ny, double[] r) {
        var g = overlay.getGraphicsContext2D();
        g.clearRect(0, 0, overlay.getWidth(), overlay.getHeight());
        g.save();
        g.beginPath(); g.rect(r[0], r[1], r[2], r[3]); g.clip();
        double lw = Math.max(1, width * r[2] / 960.0);
        Color c = Color.web(color);
        g.setStroke(c); g.setFill(c); g.setLineWidth(lw);
        g.setLineCap(StrokeLineCap.ROUND); g.setLineJoin(StrokeLineJoin.ROUND);
        double x1 = r[0] + dragStartX * r[2], y1 = r[1] + dragStartY * r[3];
        double x2 = r[0] + nx * r[2], y2 = r[1] + ny * r[3];
        double rx = Math.min(x1, x2), ry = Math.min(y1, y2);
        double rw = Math.abs(x2 - x1), rh = Math.abs(y2 - y1);
        switch (activeKind) {
            case "LINE" -> g.strokeLine(x1, y1, x2, y2);
            case "ARROW" -> { g.strokeLine(x1, y1, x2, y2); drawArrowHead(g, x1, y1, x2, y2, lw); }
            case "RECT" -> { if (fillShape) g.fillRect(rx, ry, rw, rh); else g.strokeRect(rx, ry, rw, rh); }
            case "ELLIPSE" -> { if (fillShape) g.fillOval(rx, ry, rw, rh); else g.strokeOval(rx, ry, rw, rh); }
            default -> {}
        }
        g.restore();
    }

    private void beginTextEditing(RoomInteraction.Stroke existing, double nx, double ny) {
        if (closed || !canDraw()) return;
        finishTextEditing(true);
        selected = null;
        editingText = existing;
        textX = existing == null ? nx : existing.points.getFirst()[0];
        textY = existing == null ? ny : existing.points.getFirst()[1];
        textSize = existing == null ? Math.max(10, Math.min(96, width * 3)) : existing.width;
        textColor = existing == null ? color : existing.color;
        var editor = new TextArea(existing == null ? "" : existing.text);
        textEditor = editor;
        editor.setId("whiteboard-text-editor");
        editor.getStyleClass().add("whiteboard-text-editor");
        editor.setManaged(false);
        editor.setWrapText(false);
        editor.setAccessibleText("Nhập chữ trên bảng trắng");
        editor.setTextFormatter(new TextFormatter<String>(change ->
                change.getControlNewText().length() <= 200 ? change : null));
        editor.textProperty().addListener((o, a, b) -> layoutTextEditor());
        editor.addEventFilter(javafx.scene.input.KeyEvent.KEY_PRESSED, e -> {
            if (e.getCode() == KeyCode.ESCAPE) {
                finishTextEditing(false); canvas.requestFocus(); e.consume();
            } else if (e.getCode() == KeyCode.ENTER && e.isShortcutDown()) {
                finishTextEditing(true); canvas.requestFocus(); e.consume();
            }
        });
        editor.focusedProperty().addListener((o, a, focused) -> {
            if (!focused) Platform.runLater(() -> {
                if (textEditor == editor && !editor.isFocused()) finishTextEditing(true);
            });
        });
        holder.getChildren().add(editor);
        if (existing == null) {
            var r = rect();
            var measure = new javafx.scene.text.Text("Hg");
            measure.setFont(Font.font(Math.max(10, textSize * r[2] / 960.0)));
            textX = clamp(nx + 9 / r[2]);
            textY = clamp(ny + (measure.getBaselineOffset() + 7) / r[3]);
        }
        layoutTextEditor();
        paintAll();
        editor.requestFocus();
        editor.positionCaret(editor.getLength());
    }

    private void layoutTextEditor() {
        if (textEditor == null) return;
        var r = rect();
        if (r[2] <= 0 || r[3] <= 0) return;
        double size = Math.max(10, textSize * r[2] / 960.0);
        var measure = new javafx.scene.text.Text(textEditor.getText().isEmpty() ? "Hg" : textEditor.getText());
        measure.setFont(Font.font(size));
        double x = Math.max(r[0], Math.min(r[0] + r[2] - Math.min(240, r[2]), r[0] + textX * r[2] - 9));
        double y = Math.max(r[1], Math.min(r[1] + r[3] - Math.min(size * 1.25 + 18, r[3]),
                r[1] + textY * r[3] - measure.getBaselineOffset() - 7));
        // Keep the text anchor aligned with the editor, including clicks near a board edge.
        textX = clamp((x + 9 - r[0]) / r[2]);
        textY = clamp((y + measure.getBaselineOffset() + 7 - r[1]) / r[3]);
        double editorWidth = Math.min(r[0] + r[2] - x, Math.max(240, measure.getLayoutBounds().getWidth() + 26));
        double lines = textEditor.getText().split("\n", -1).length;
        double editorHeight = Math.min(r[1] + r[3] - y, Math.max(44, lines * size * 1.25 + 18));
        textEditor.setStyle("-fx-font-size: " + size + "px; -fx-text-fill: " + textColor + ";");
        textEditor.resizeRelocate(x, y, editorWidth, editorHeight);
    }

    private void finishTextEditing(boolean save) {
        if (textEditor == null) return;
        var editor = textEditor;
        var original = editingText;
        textEditor = null;
        editingText = null;
        holder.getChildren().remove(editor);
        String text = editor.getText().strip();
        if (save && !closed && canDraw() && !text.isEmpty()) {
            if (original == null) {
                sendShapeOrText("TEXT", false, text, textSize, List.of(new double[] {textX, textY}), textColor);
            } else if (model.strokes("board").contains(original)
                    && (!text.equals(original.text) || textX != original.points.getFirst()[0]
                    || textY != original.points.getFirst()[1])) {
                updateText(original, text, textX, textY);
            }
        }
        paintAll();
    }

    private RoomInteraction.Stroke textAt(double x, double y, double[] r) {
        var strokes = model.strokes("board");
        for (int i = strokes.size() - 1; i >= 0; i--) {
            var s = strokes.get(i);
            if (!"TEXT".equals(s.kind) || s.points.isEmpty() || !(Objects.equals(self, s.owner) || session.isHost())) continue;
            double size = Math.max(10, s.width * r[2] / 960.0);
            var measure = new javafx.scene.text.Text(s.text);
            measure.setFont(Font.font(size));
            double tx = r[0] + s.points.get(0)[0] * r[2], ty = r[1] + s.points.get(0)[1] * r[3];
            if (x >= tx - 4 && x <= tx + measure.getLayoutBounds().getWidth() + 4
                    && y >= ty - size && y <= ty + Math.max(size * .3, measure.getLayoutBounds().getHeight() - size)) return s;
        }
        return null;
    }

    private void editText(RoomInteraction.Stroke s) {
        beginTextEditing(s, s.points.getFirst()[0], s.points.getFirst()[1]);
    }

    private void updateText(RoomInteraction.Stroke s, String text, double x, double y) {
        if (!canDraw()) return;
        if (text.length() > 200) { error.setText("Chữ tối đa 200 ký tự."); return; }
        var body = new JsonObject();
        body.addProperty("id", s.id);
        body.addProperty("text", text);
        body.addProperty("x", x);
        body.addProperty("y", y);
        if ("IMAGE".equals(s.kind)) { body.addProperty("w", objectW); body.addProperty("h", objectH); }
        writeBoard("WB_TEXT_UPDATE", body).whenComplete((reply, failure) -> Platform.runLater(() -> {
            if (closed) return;
            error.setText(failure == null ? "" : SceneManager.connectionError(failure));
            if (failure == null) model.updateText(reply);
        }));
    }

    private void sendShapeOrText(String kind, boolean fill, String text, int w, List<double[]> pts) {
        sendShapeOrText(kind, fill, text, w, pts, color);
    }

    private void sendShapeOrText(String kind, boolean fill, String text, int w, List<double[]> pts, String strokeColor) {
        String id = UUID.randomUUID().toString();
        model.append(id, self, strokeColor, w, false, kind, fill, text, "board", pts);
        var flat = new JsonArray();
        for (double[] p : pts) {
            flat.add(p[0]);
            flat.add(p[1]);
        }
        var body = new JsonObject();
        body.addProperty("id", id);
        body.addProperty("color", strokeColor);
        body.addProperty("width", w);
        body.addProperty("eraser", false);
        body.addProperty("kind", kind);
        body.addProperty("fill", fill);
        body.addProperty("layer", "board");
        if ("TEXT".equals(kind) || "IMAGE".equals(kind)) body.addProperty("text", text);
        body.add("pts", flat);
        writeBoard("WB_STROKE", body).whenComplete((r, e) -> Platform.runLater(() -> {
            if (closed) return;
            if (e != null) model.remove(id, "board");
            error.setText(e == null ? "" : SceneManager.connectionError(e));
        }));
    }

    private void addPenPoint(double x, double y) {
        model.append(strokeId, self, color, width, eraser, "PEN", false, "", "board", List.of(new double[] {x, y}));
        outbox.add(new Pt(strokeId, color, width, eraser, x, y));
        strokePoints++;
        if (!inFlight && pump.getStatus() != Animation.Status.RUNNING) pump.playFromStart();
    }

    private static double normX(double px, double[] r) {
        return Math.round(clamp((px - r[0]) / r[2]) * 1000) / 1000.0;
    }

    private static double normY(double py, double[] r) {
        return Math.round(clamp((py - r[1]) / r[3]) * 1000) / 1000.0;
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
        body.addProperty("kind", "PEN");
        body.addProperty("layer", "board");
        body.add("pts", flat);
        inFlight = true;
        writeBoard("WB_STROKE", body).whenComplete((r, e) -> Platform.runLater(() -> {
            inFlight = false;
            error.setText(e == null ? "" : SceneManager.connectionError(e));
            if (!outbox.isEmpty() && !closed) pump.playFromStart();
        }));
    }

    private void undo() {
        var body = new JsonObject();
        body.addProperty("layer", "board");
        writeBoard("WB_UNDO", body).whenComplete((r, e) -> Platform.runLater(() -> {
            if (e != null) { error.setText(SceneManager.connectionError(e)); return; }
            String id = r.get("id").getAsString();
            if (!id.isEmpty()) model.remove(id, "board");
        }));
    }

    private void clearAll() {
        var body = new JsonObject();
        body.addProperty("layer", "board");
        writeBoard("WB_CLEAR", body).whenComplete((r, e) -> Platform.runLater(() -> {
            if (e != null) error.setText(SceneManager.connectionError(e));
            else model.clearBoard("board");
        }));
    }

    @Override
    public void close() {
        closed = true;
        finishTextEditing(false);
        pump.stop();
        outbox.clear();
        model.removeListener(this);
        if (images != null) images.close();
        session.roomProperty().removeListener(hostListener);
    }
}
