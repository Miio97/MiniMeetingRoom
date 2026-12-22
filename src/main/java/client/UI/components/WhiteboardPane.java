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
    private static final String[] COLORS = {"#000000","#17b9ba","#ff86bf","#9da9ff","#ffbf13"};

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
    private final Label viewOnlyBadge = Ui.label("Chỉ xem", "caption");
    private final Button clear;
    private final MenuButton permissionMenu = new MenuButton("Quyền");
    private final javafx.beans.value.ChangeListener<Object> hostListener;
    private String color = COLORS[0], strokeId, activeKind = "PEN";
    private int width = 4, strokePoints, fontSize = 24;
    private final ComboBox<Integer> fonts = new ComboBox<>(), sizes = new ComboBox<>();
    private final Label sample = new Label("Aa");
    private ToggleButton hand;
    private boolean spaceHeld, panning, writableBefore, paintPending;
    private volatile boolean foreground = true;
    private final javafx.animation.AnimationTimer repaint = new javafx.animation.AnimationTimer() {
        @Override public void handle(long now) {
            stop();
            paintPending = false;
            if (foreground && !closed) paintAll();
        }
    };

    private void requestPaint() {
        if (closed || !foreground || paintPending) return;
        paintPending = true;
        repaint.start();
    }

    public void foreground(boolean active) {
        foreground = active;
        spaceHeld = panning = false;
        if (active) requestPaint();
        else {
            repaint.stop();
            paintPending = false;
            pointers.values().forEach(p -> p.expiry.stop());
            pointers.clear();
            pointerLayer.getChildren().clear();
        }
    }
    private boolean eraser, fillShape, inFlight, closed;
    private double dragStartX, dragStartY;
    private boolean draggingShape;
    private RoomInteraction.Stroke movingText;
    private double textOffsetX, textOffsetY;
    private final BoardImages images;
    private RoomInteraction.Stroke selected;
    private boolean resizingImage, imageUpload;
    private double pasteX = .31, pasteY = .34, objectX, objectY, objectW, objectH;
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
        pointerLayer.setMouseTransparent(true);
        pointerLayer.setManaged(false);
        holder.getChildren().addAll(canvas, overlay, pointerLayer);
        canvas.addEventHandler(MouseEvent.MOUSE_MOVED, this::publishCursor);
        canvas.addEventHandler(MouseEvent.MOUSE_DRAGGED, this::publishCursor);
        holder.widthProperty().addListener((o, a, w) -> resize());
        holder.heightProperty().addListener((o, a, h) -> resize());
        canvas.addEventFilter(javafx.scene.input.KeyEvent.KEY_PRESSED, e -> {
            if (e.getCode() == KeyCode.SPACE) {
                spaceHeld = true;
                canvas.setCursor(Cursor.OPEN_HAND);
                e.consume();
            } else if (e.getCode() == KeyCode.ESCAPE) {
                cancelDraft();
                e.consume();
            }
        });
        canvas.setOnKeyReleased(e -> {
            if (e.getCode() == KeyCode.SPACE) { spaceHeld = false; refreshCursor(); }
        });
        canvas.focusedProperty().addListener((o,a,b) -> { if (!b) spaceHeld = false; });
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

        ToggleGroup group = new ToggleGroup();
        selectTool = toolButton("Chọn","SELECT",false,group);
        var pen = toolButton("Bút","PEN",false,group);
        pen.setSelected(true);
        hand = toolButton("Di chuyển","HAND",false,group);
        rail.getChildren().addAll(selectTool,hand,pen,
            toolButton("Đường thẳng","LINE",false,group),toolButton("Mũi tên","ARROW",false,group),
            toolButton("Chữ nhật","RECT",false,group),toolButton("Elip","ELLIPSE",false,group),
            toolButton("Chữ","TEXT",false,group), toolButton("Tẩy","PEN",true,group),
            glyph("Chèn ảnh","IMAGE",this::chooseImage));
        var current = glyph("Màu nét","COLOR",() -> { if (eraser) pen.fire(); toggleOptions(true); });
        current.setGraphic(swatch);
        rail.getChildren().addAll(current,glyph("Độ dày nét","SIZE",() -> toggleOptions(false)));
        rail.setAlignment(javafx.geometry.Pos.CENTER);
        scroll.setContent(rail);
        scroll.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
        scroll.setVbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
        scroll.setFitToWidth(true);
        scroll.setPannable(true);
        scroll.getStyleClass().add("board-palette");
        scroll.vvalueProperty().addListener((o,a,b)->positionOptions());

        for(String c:COLORS){
            var b=new Button();
            b.setGraphic(new Circle(9,Color.web(c)));
            b.setAccessibleText("Màu "+c);
            b.setStyle("-fx-background-color:transparent;-fx-border-width:0;-fx-padding:4;-fx-cursor:hand;");
            b.setOnAction(e->{color=c; swatch.setFill(Color.web(c)); sample.setTextFill(Color.web(c));});
            b.getStyleClass().add("board-swatch");
            options.getChildren().add(b);
        }
        fonts.getItems().addAll(10,12,14,16,18,20,24,28,32,36,48,64,72,96);
        fonts.setValue(fontSize);
        fonts.setAccessibleText("Cỡ chữ");
        fonts.setPrefWidth(80);
        fonts.setOnAction(e -> {
            if (fonts.getValue() == null) return;
            fontSize = fonts.getValue();
            sample.setFont(Font.font(Math.min(32, fontSize)));
            positionOptions();
        });
        sample.setFont(Font.font(fontSize));
        sample.setTextFill(Color.web(color));
        sizes.setAccessibleText("Độ dày nét");
        sizes.getItems().addAll(1,2,3,4,5,6,8,10,12,16,20,24,32,40);
        sizes.setValue(width);
        sizes.setPrefWidth(80);
        sizes.setOnAction(e->{if(sizes.getValue()!=null)width=sizes.getValue();});
        fill.setOnAction(e->fillShape=fill.isSelected());
        swatches = List.copyOf(options.getChildren());
        penOptions = Ui.row(4, sizes, new Label("px"));
        textOptions = Ui.row(4, sample, fonts, new Label("px"));
        history.getChildren().addAll(glyph("Hoàn tác","UNDO",this::undo),redoButton);
        redoButton.setDisable(true);
        zoomBar.getChildren().addAll(glyph("Thu nhỏ","MINUS",()->zoomBy(.8)),zoomLabel,glyph("Phóng to","PLUS",()->zoomBy(1.25)));
        zoomBar.getChildren().add(glyph("Vừa nội dung", "FIT", this::fitContent));
        zoomLabel.setOnAction(e->resetView()); zoomLabel.setTooltip(new Tooltip("Đặt lại góc nhìn"));
        zoomLabel.getStyleClass().add("board-tool"); zoomLabel.setMinWidth(52);
        clear = new Button("Xóa hết",symbol("DELETE"));
        clear.setOnAction(e->{
            Alert confirm=new Alert(Alert.AlertType.CONFIRMATION,"Xóa nội dung bảng cho mọi người?",ButtonType.CANCEL,ButtonType.OK);
            confirm.initOwner(getScene().getWindow());
            Ui.style(confirm);
            if(confirm.showAndWait().orElse(ButtonType.CANCEL)==ButtonType.OK)clearAll();
        });
        clear.getStyleClass().add("board-clear");
        for(Region box:List.of(scroll,history,zoomBar,options,clear)){
            box.setManaged(false);
            box.setEffect(new javafx.scene.effect.DropShadow(10,0,2,Color.web("#092e2629")));
            holder.getChildren().add(box);
        }
        permissionMenu.setText("Phân quyền");
        permissionMenu.setOnShowing(e->rebuildPermissionMenu());
        var title=new Label("Bảng trắng");
        title.getStyleClass().add("board-title");
        title.setMinWidth(0);
        var reset = new Button("Đặt lại góc nhìn", symbol("RESET"));
        reset.setId("board-reset");
        reset.setTooltip(new Tooltip("Đặt lại góc nhìn"));
        reset.setOnAction(e -> resetView());
        reset.contentDisplayProperty().bind(javafx.beans.binding.Bindings.when(widthProperty().lessThan(490))
                .then(ContentDisplay.GRAPHIC_ONLY).otherwise(ContentDisplay.TEXT_ONLY));
        var close = glyph("Đóng bảng", "CLOSE", () -> { finishTextEditing(true); onClose.run(); });
        close.setId("board-close");
        var toolbars = new HBox(8, title, viewOnlyBadge, Ui.spacer(), permissionMenu, reset, close);
        toolbars.getStyleClass().add("board-heading");
        options.getStyleClass().addAll("board-properties", "board-palette");
        options.setPrefWrapLength(375);
        options.setRowValignment(javafx.geometry.VPos.CENTER);
        toolbars.setAlignment(javafx.geometry.Pos.CENTER_LEFT);
        toolbars.setPadding(new javafx.geometry.Insets(5, 8, 5, 14));
        holder.setStyle("-fx-background-color:white;");
        options.setVisible(false);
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

        setCenter(holder);
        setBottom(error);
        setMinSize(0, 0);
        model.addListener(this);
    }

    private final VBox rail=new VBox(1);
    private final ScrollPane scroll=new ScrollPane();
    private final HBox history=bar(),zoomBar=bar();
    private final FlowPane options=new FlowPane(5, 5);
    private final Button zoomLabel=new Button("100%");
    private final CheckBox fill=new CheckBox("Tô đặc");
    private final Circle swatch=new Circle(9,Color.web(COLORS[0]));
    private final Deque<RoomInteraction.Stroke> undone=new ArrayDeque<>();
    private final Button redoButton=glyph("Làm lại","REDO",this::redo);
    private double zoom=1,panX,panY,lastX,lastY;
    private static HBox bar(){
        var box=new HBox(3);
        box.setAlignment(javafx.geometry.Pos.CENTER);
        box.getStyleClass().add("board-palette");
        return box;
    }
    private static javafx.scene.Node symbol(String key){
        var path=new javafx.scene.shape.SVGPath();
        path.setContent(switch(key){
            case "SELECT" -> "M2 2L20 9L12 12L9 20Z";
            case "HAND" -> "M5 11V5Q7 2 9 5V10V2Q11 0 13 2V10V4Q15 1 17 4V11V7Q21 5 21 9V15Q21 22 14 22H11L2 13Q1 9 5 11Z";
            case "PEN" -> "M2 20L3 15L16 2L20 6L7 19ZM13 5L17 9";
            case "LINE" -> "M3 19L19 3";
            case "ARROW" -> "M3 19L19 3H7M19 3V15";
            case "RECT" -> "M2 3H20V19H2Z";
            case "ELLIPSE" -> "M2 11A9 9 0 1 0 20 11A9 9 0 1 0 2 11";
            case "TEXT" -> "M3 5V2H19V5M11 2V20M7 20H15";
            case "ERASE" -> "M2 14L14 2L21 9L10 20H8ZM7 9L14 16M9 20H21";
            case "IMAGE" -> "M20 13V20H2V3H13M2 17L8 11L14 17M16 6H22M19 3V9";
            case "SIZE" -> "M3 5H20M3 11H20M3 16H20V18H3Z";
            case "UNDO" -> "M9 4L2 11L9 18M2 11H14Q20 11 20 18";
            case "REDO" -> "M13 4L20 11L13 18M20 11H8Q2 11 2 18";
            case "DELETE" -> "M3 5H19M8 5V2H14V5M5 5L6 20H16L17 5M9 9V16M13 9V16";
            case "FIT" -> "M3 9V3H9M13 3H19V9M19 13V19H13M9 19H3V13";
            case "RESET" -> "M3 10A8 8 0 1 1 5 17M3 3V10H10";
            case "PLUS" -> "M3 11H19M11 3V19";
            case "MINUS" -> "M3 11H19";
            default -> "M4 4L18 18M4 18L18 4";
        });
        path.setFill(null);path.getStyleClass().add("board-icon");path.setStrokeWidth(1.8);
        path.setStrokeLineCap(StrokeLineCap.ROUND);path.setStrokeLineJoin(StrokeLineJoin.ROUND);
        return path;
    }
    private static void decorate(ButtonBase b,String label,String key){
        b.setGraphic(symbol(key));b.setContentDisplay(ContentDisplay.GRAPHIC_ONLY);
        b.setTooltip(new Tooltip(label));b.setAccessibleText(label);
        b.setMinSize(34,34);b.setPrefSize(34,34);b.setMaxSize(34,34);
        b.getStyleClass().add("board-tool");
    }
    private static Button glyph(String label,String key,Runnable action){
        var b=new Button();decorate(b,label,key);b.setOnAction(e->action.run());return b;
    }
    private final List<javafx.scene.Node> swatches;
    private final HBox penOptions, textOptions;
    private boolean showingColors;

    private void toggleOptions(boolean colors) {
        if (!canDraw()) return;
        if ("SELECT".equals(activeKind) || "HAND".equals(activeKind)) {
            ((ToggleButton)rail.getChildren().get(2)).fire();
        }
        if (options.isVisible() && showingColors == colors) {
            options.setVisible(false);
            return;
        }
        showingColors = colors;
        if (colors) {
            options.getChildren().setAll(swatches);
            if ("RECT".equals(activeKind) || "ELLIPSE".equals(activeKind)) {
                options.getChildren().add(fill);
            }
        } else {
            options.getChildren().setAll("TEXT".equals(activeKind) ? textOptions : penOptions);
        }
        options.setVisible(true);
        positionOptions();
    }

    private void positionOptions(){
        if(!options.isVisible())return;
        options.applyCss();
        double available = Math.max(1, holder.getWidth() - 78);
        double natural = options.getChildren().stream().filter(javafx.scene.Node::isManaged)
                .mapToDouble(node -> Math.ceil(node.prefWidth(-1)) + options.getHgap()).sum();
        double width = Math.min(available, natural + options.getInsets().getLeft() + options.getInsets().getRight());
        options.resize(width, options.prefHeight(width));
        double y=scroll.getLayoutY()-scroll.getVvalue()*Math.max(0,rail.prefHeight(-1)-scroll.getHeight()+10);
        y += (rail.getChildren().size() - (showingColors ? 2 : 1)) * 35;
        options.relocate(68,Math.max(4,Math.min(holder.getHeight()-options.getHeight()-4,y)));
    }
    private void zoomBy(double factor){
        double next=Math.clamp(zoom*factor,MIN_ZOOM,4.0);
        panX*=next/zoom;panY*=next/zoom;zoom=next;
        zoomLabel.setText(Math.round(100*zoom)+"%");layoutTextEditor();paintAll();
    }
    private void cancelDraft() {
        finishTextEditing(false);
        draggingShape = resizingImage = panning = false;
        movingText = selected = null;
        strokeId = null;
        options.setVisible(false);
        overlay.getGraphicsContext2D().clearRect(0, 0, overlay.getWidth(), overlay.getHeight());
        requestPaint();
    }

    private void fitContent() {
        double w = canvas.getWidth(), h = canvas.getHeight();
        if (w <= 0 || h <= 0) return;
        double left = 1, top = 1, right = 0, bottom = 0;
        for (var stroke : model.strokes("board")) {
            if (stroke.eraser) continue;
            double pad = stroke.width / BOARD_WIDTH / 2;
            double extra = 0, above = pad * w / h, below = above;
            if ("TEXT".equals(stroke.kind)) {
                var measure = new javafx.scene.text.Text(stroke.text);
                measure.setFont(Font.font(stroke.width));
                extra = measure.getLayoutBounds().getWidth() / BOARD_WIDTH;
                above = 2 * pad * w / h;
                below = above * (stroke.text.split("\n", -1).length * 1.25 - 1);
            }
            for (var pt : stroke.points) {
                left = Math.min(left, pt[0] - pad);
                top = Math.min(top, pt[1] - above);
                right = Math.max(right, pt[0] + pad + extra);
                bottom = Math.max(bottom, pt[1] + below);
            }
        }
        options.setVisible(false);
        if (left > right) { resetView(); return; }
        zoom = Math.clamp(MIN_ZOOM * Math.min((1 - 96/w)/Math.max(.001,right-left),
                (1 - 128/h)/Math.max(.001,bottom-top)), MIN_ZOOM, 4);
        panX = (.5 - (left + right)/2) * w * zoom / MIN_ZOOM + 24;
        panY = (.5 - (top + bottom)/2) * h * zoom / MIN_ZOOM;
        zoomBy(1);
    }

    private final Pane pointerLayer = new Pane();
    private record Pointer(Label label, double x, double y, PauseTransition expiry) {}
    private final Map<String, Pointer> pointers = new HashMap<>();
    private long lastCursor;
    private volatile boolean sendingCursor;

    private void publishCursor(MouseEvent event) {
        long now = System.nanoTime();
        if (!foreground || closed || sendingCursor || now-lastCursor < 120_000_000L || !canDraw()) return;
        lastCursor = now;
        var bounds = rect();
        var body = new JsonObject();
        body.addProperty("x", normX(event.getX(), bounds));
        body.addProperty("y", normY(event.getY(), bounds));
        sendingCursor = true;
        session.interact("WB_CURSOR", body).whenComplete((reply, failure) -> sendingCursor = false);
    }

    @Override public void cursor(String id, double x, double y) {
        if (!foreground || closed) return;
        Platform.runLater(() -> {
            if (!foreground || closed || session.snapshot() == null) return;
            var old = pointers.get(id);
            if (old == null) {
                var person = session.snapshot().participants().stream()
                        .filter(p -> p.participantId().equals(id)).findFirst().orElse(null);
                if (person == null) return;
                var label = new Label("↖ " + person.displayName());
                label.setMaxWidth(150);
                label.setStyle("-fx-padding: 3 7; -fx-background-radius: 0 9 9 9; -fx-background-color: #12664f; -fx-text-fill: white;");
                pointerLayer.getChildren().add(label);
                var expiry = new PauseTransition(Duration.seconds(2));
                expiry.setOnFinished(e -> {
                    pointerLayer.getChildren().remove(label);
                    pointers.computeIfPresent(id, (key, p) -> p.label == label ? null : p);
                });
                old = new Pointer(label, x, y, expiry);
            }
            pointers.put(id, new Pointer(old.label, x, y, old.expiry));
            old.expiry.playFromStart();
            positionPointers();
        });
    }

    private void positionPointers() {
        var r = rect();
        pointerLayer.resize(canvas.getWidth(), canvas.getHeight());
        for (var p : pointers.values()) {
            double x = r[0]+p.x*r[2], y = r[1]+p.y*r[3];
            p.label.setVisible(x>=0 && y>=0 && x<canvas.getWidth() && y<canvas.getHeight());
            p.label.relocate(Math.min(x, canvas.getWidth()-p.label.prefWidth(-1)), Math.min(y, canvas.getHeight()-28));
        }
    }

    private void resetView(){panX=panY=0;zoom=1;zoomBy(1);}
    private void chooseImage(){
        if(!canDraw())return;
        var chooser=new javafx.stage.FileChooser();
        chooser.setTitle("Chèn ảnh");
        chooser.getExtensionFilters().add(new javafx.stage.FileChooser.ExtensionFilter("Ảnh","*.png","*.jpg","*.jpeg","*.gif","*.bmp"));
        var file=chooser.showOpenDialog(getScene().getWindow());
        if(file!=null){
            var image=new javafx.scene.image.Image(file.toURI().toString(),1920,1920,true,true);
            if(image.isError())ToastLayer.forView(this).warning("Không đọc được ảnh.");
            else insertImage(image);
        }
    }
    private void redo(){
        if(!canDraw()||undone.isEmpty()||inFlight||!outbox.isEmpty())return;
        var s=undone.pop();
        redoButton.setDisable(undone.isEmpty());
        if("PEN".equals(s.kind)){
            var id=UUID.randomUUID().toString();
            model.append(id,self,s.color,s.width,s.eraser,s.kind,s.fill,s.text,"board",s.points);
            for(var p:s.points)outbox.add(new Pt(id,s.color,s.width,s.eraser,p[0],p[1]));
            send();
        }else sendShapeOrText(s.kind,s.fill,s.text,s.width,s.points,s.color);
    }
    private void forgetRedo(){undone.clear();redoButton.setDisable(true);}

    public void reload() {
        reloadGeneration++;
        reloadPending = true;
        reloadFailed = false;
        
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
        decorate(btn,label,isEraser?"ERASE":kind);
        btn.setToggleGroup(group);
        btn.setOnAction(e -> {
            finishTextEditing(true);
            if (!btn.isSelected()) {
                btn.setSelected(true);
            }
            canvas.requestFocus();
            activeKind = kind;
            eraser = isEraser; options.setVisible(false);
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
        clear.setManaged(false);
        permissionMenu.setVisible(host);
        permissionMenu.setManaged(host);
        viewOnlyBadge.setVisible(!writable);
        viewOnlyBadge.setManaged(!writable);
        history.setVisible(writable);
        for(var node:rail.getChildren())node.setDisable(!writable && !"Di chuyển".equals(node.getAccessibleText()));
        for (var node : rail.getChildren()) {
            node.setVisible(writable || node == hand);
            node.setManaged(node.isVisible());
        }
        if (!writable) {
            if (writableBefore) {
                ToastLayer.forView(this).warning("Quyền vẽ đã bị thu hồi. Bạn chỉ có thể xem bảng.");
                outbox.clear();
                reload();
            }
            hand.setSelected(true);
            activeKind="HAND"; eraser=false; options.setVisible(false);
            cancelDraft();
        }
        writableBefore = writable;
        layoutTools();
        refreshCursor();
    }

    private void refreshCursor() {
        canvas.setCursor("HAND".equals(activeKind)?Cursor.OPEN_HAND:canDraw() && "TEXT".equals(activeKind) ? Cursor.TEXT : Cursor.DEFAULT);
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
                    if (e != null) ToastLayer.forView(this).error(SceneManager.connectionError(e));
                }));
    }

    private void sendPermissionEditor(String participantId, boolean allowed) {
        var body = new JsonObject();
        body.addProperty("targetParticipantId", participantId);
        body.addProperty("allowed", allowed);
        session.interact("WB_PERMISSION", body)
                .whenComplete((r, e) -> Platform.runLater(() -> {
                    if (e != null) ToastLayer.forView(this).error(SceneManager.connectionError(e));
                }));
    }

    // ---- hình học ----
    // The full normalized board fits at 50%. At 100% the viewport shows its central half.
    private static final double MIN_ZOOM = .5;
    private static final double BOARD_WIDTH = 960 / MIN_ZOOM;

    private double[] rect() {
        double w = canvas.getWidth(), h = canvas.getHeight();
        double bw = w * zoom / MIN_ZOOM, bh = h * zoom / MIN_ZOOM;
        double dx = (bw - w) / 2, dy = (bh - h) / 2;
        panX = Math.clamp(panX, -dx, dx);
        panY = Math.clamp(panY, -dy, dy);
        return new double[] {panX - dx, panY - dy, bw, bh};
    }

    private void layoutTools() {
        double h=holder.getHeight(),w=holder.getWidth();
        double rh=Math.max(0,Math.min(rail.getChildren().stream().filter(javafx.scene.Node::isManaged).count()*35+10,h-122));
        scroll.resizeRelocate(12,(h-rh)/2,46,rh);
        history.resizeRelocate(12,10,79,42);
        zoomBar.resizeRelocate(12,h-52,186,42);
        clear.resizeRelocate(w-124,h-52,110,42);
        positionOptions();
    }

    private void resize() {
        layoutTools();
        canvas.setWidth(holder.getWidth());
        canvas.setHeight(holder.getHeight());
        overlay.setWidth(holder.getWidth());
        overlay.setHeight(holder.getHeight());
        layoutTextEditor();
        requestPaint();
    }

    // ---- vẽ ----
    @Override public void redraw() { if (foreground) Platform.runLater(this::requestPaint); }

    @Override public void permissions(boolean open, Set<String> editors) {
        Platform.runLater(this::refreshControls);
    }

    @Override public void stroke(RoomInteraction.Stroke s, int from) {
        if (!foreground || !"board".equals(s.layer)) return;
        Platform.runLater(() -> {
            if (!foreground || closed || paintPending) return;
            var g = canvas.getGraphicsContext2D();
            var r = rect();
            g.save();
            g.beginPath(); g.rect(r[0], r[1], r[2], r[3]); g.clip();
            drawItem(g, s, from, r);
            g.restore();
        });
    }

    private void paintAll() {
        if (closed || !foreground) return;
        positionPointers();
        var g = canvas.getGraphicsContext2D();
        g.clearRect(0, 0, canvas.getWidth(), canvas.getHeight());
        var r = rect();
        g.setFill(Color.WHITE);
        g.fillRoundRect(r[0], r[1], r[2], r[3], 12, 12);
        g.setFill(Color.web("#d5e1db"));
        for(double x=12;x<canvas.getWidth();x+=24)
            for(double y=12;y<canvas.getHeight();y+=24)g.fillOval(x,y,1.5,1.5);
        g.save();
        g.beginPath(); g.rect(r[0], r[1], r[2], r[3]); g.clip();
        var strokes = model.strokes();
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
            g.setStroke(Color.web("#14745C")); g.setLineWidth(2); g.strokeRect(x, y, w, h);
            g.setFill(Color.web("#14745C")); g.fillRect(x+w-6, y+h-6, 12, 12);
        }
    }

    private RoomInteraction.Stroke objectAt(double x, double y, double[] r) {
        var text = textAt(x, y, r);
        var strokes = model.strokes();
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
        if (!canDraw() || closed) { ToastLayer.forView(this).warning("Chỉ xem bảng trắng."); return; }
        var clipboard = Clipboard.getSystemClipboard();
        if (clipboard.hasImage()) {
            insertImage(clipboard.getImage());
        } else if (clipboard.hasString()) {
            String value = clipboard.getString().replace("\r\n", "\n").replace('\r', '\n').strip();
            if (value.isEmpty()) return;
            if (value.length() > 200) { error.setText("Mỗi khối chữ tối đa 200 ký tự. Hãy dùng Tài liệu cho nội dung dài."); return; }
            sendShapeOrText("TEXT", false, value, fontSize, List.of(new double[] {pasteX, pasteY}));
            selectTool.setSelected(true); activeKind = "SELECT"; eraser = false; options.setVisible(false);
            refreshCursor();
        } else ToastLayer.forView(this).warning("Clipboard chưa có ảnh hoặc văn bản.");
        canvas.requestFocus();
    }

    private void insertImage(javafx.scene.image.Image image){
            if (images == null) { ToastLayer.forView(this).warning("Chức năng ảnh cần kết nối kênh tệp của phòng."); return; }
            if (imageUpload) { ToastLayer.forView(this).warning("Đang xử lý ảnh trước. Vui lòng chờ."); return; }
            if (model.strokes().stream().filter(s -> "IMAGE".equals(s.kind)).count() >= 12) {
                ToastLayer.forView(this).warning("Mỗi bảng hỗ trợ tối đa 12 ảnh. Hoàn tác hoặc xóa bớt ảnh trước."); return;
            }
            
            if (image == null) return;
            double x = pasteX, y = pasteY;
            imageUpload = true; error.setText("Đang thu nhỏ, nén và gửi ảnh…");
            images.upload(image).whenComplete((uploaded, failure) -> Platform.runLater(() -> {
                imageUpload = false;
                error.setText("");
                if (reloadPending) Platform.runLater(this::reloadWhenReady);
                if (closed) return;
                if (failure != null) { ToastLayer.forView(this).error("Không dán được ảnh: " + failure.getMessage()); return; }
                if (!canDraw()) { ToastLayer.forView(this).warning("Quyền vẽ đã thay đổi. Ảnh đã gửi có trong mục Tệp."); return; }
                double w = .2, h = w * canvas.getWidth() / Math.max(1, canvas.getHeight()) * uploaded.height() / uploaded.width();
                if (h > .3) { w *= .3/h; h = .3; }
                w = Math.max(.01, w); h = Math.max(.01, h);
                double left = Math.min(x, 1-w), top = Math.min(y, 1-h);
                sendShapeOrText("IMAGE", false, uploaded.fileId(), 4,
                        List.of(new double[] {left, top}, new double[] {left+w, top+h}));
                selectTool.setSelected(true); activeKind = "SELECT"; eraser = false; options.setVisible(false);
                refreshCursor();
            }));
    }
    private void copySelected() {
        var content = new ClipboardContent();
        if ("TEXT".equals(selected.kind)) content.putString(selected.text);
        else if ("IMAGE".equals(selected.kind) && images != null) {
            var image = images.get(selected.text, () -> {}, error::setText);
            if (image == null) { ToastLayer.forView(this).warning("Chờ ảnh tải xong rồi sao chép lại."); return; }
            content.putImage(image);
        } else return;
        Clipboard.getSystemClipboard().setContent(content);
    }

    public static void drawStroke(GraphicsContext g, RoomInteraction.Stroke s, int from, double[] r) {
        var pts = s.points;
        int n = pts.size();
        if (n == 0) return;
        Color c = s.eraser ? Color.WHITE : Color.web(s.color);
        double lw = Math.max(1, s.width * r[2] / BOARD_WIDTH);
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
                double fontSize = Math.max(10, s.width * r[2] / BOARD_WIDTH);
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
        if(e.getButton()!=MouseButton.PRIMARY)return;
        options.setVisible(false);
        canvas.requestFocus();
        panning = spaceHeld || "HAND".equals(activeKind);
        if(panning){lastX=e.getX();lastY=e.getY();return;}
        if(!canDraw())return;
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
        forgetRedo();strokeId = UUID.randomUUID().toString();
        strokePoints = 0;
        addPenPoint(nx, ny);
    }

    private void dragged(MouseEvent e) {
        if(panning){panX+=e.getX()-lastX;panY+=e.getY()-lastY;lastX=e.getX();lastY=e.getY();requestPaint();return;}
        if (!canDraw()) return;
        var r = rect();
        double nx = normX(e.getX(), r), ny = normY(e.getY(), r);
        if (movingText != null) {
            if ("IMAGE".equals(movingText.kind)) {
                imagePosition(nx, ny);
                var g = overlay.getGraphicsContext2D();
                g.clearRect(0, 0, overlay.getWidth(), overlay.getHeight());
                g.setStroke(Color.web("#14745C")); g.setLineWidth(2);
                g.strokeRect(r[0]+objectX*r[2], r[1]+objectY*r[3], objectW*r[2], objectH*r[3]);
                return;
            }
            var g = overlay.getGraphicsContext2D();
            g.clearRect(0, 0, overlay.getWidth(), overlay.getHeight());
            g.setFill(Color.web(movingText.color));
            g.setFont(Font.font(Math.max(10, movingText.width * r[2] / BOARD_WIDTH)));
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
        if (panning) { panning = false; return; }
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
        double lw = Math.max(1, width * r[2] / BOARD_WIDTH);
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
        textSize = existing == null ? fontSize : existing.width;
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
            measure.setFont(Font.font(Math.max(10, textSize * r[2] / BOARD_WIDTH)));
            textX = clamp(nx + 9 / r[2]);
            textY = clamp(ny + (measure.getBaselineOffset() + 7) / r[3]);
        }
        layoutTextEditor();
        requestPaint();
        editor.requestFocus();
        editor.positionCaret(editor.getLength());
    }

    private void layoutTextEditor() {
        if (textEditor == null) return;
        var r = rect();
        if (r[2] <= 0 || r[3] <= 0) return;
        double size = Math.max(10, textSize * r[2] / BOARD_WIDTH);
        var measure = new javafx.scene.text.Text(textEditor.getText().isEmpty() ? "Hg" : textEditor.getText());
        measure.setFont(Font.font(size));
        double w = canvas.getWidth(), h = canvas.getHeight();
        double x = Math.clamp(r[0] + textX * r[2] - 9, 0, Math.max(0, w - 240));
        double y = Math.clamp(r[1] + textY * r[3] - measure.getBaselineOffset() - 7,
                0, Math.max(0, h - Math.max(44, size * 1.25 + 18)));
        // Keep the text anchor aligned with the editor, including clicks near a board edge.
        textX = clamp((x + 9 - r[0]) / r[2]);
        textY = clamp((y + measure.getBaselineOffset() + 7 - r[1]) / r[3]);
        double editorWidth = Math.min(w - x, Math.max(240, measure.getLayoutBounds().getWidth() + 26));
        double lines = textEditor.getText().split("\n", -1).length;
        double editorHeight = Math.min(h - y, Math.max(44, lines * size * 1.25 + 18));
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
        if (save && !closed && canDraw() && !text.isEmpty()) { forgetRedo();
            if (original == null) {
                sendShapeOrText("TEXT", false, text, textSize, List.of(new double[] {textX, textY}), textColor);
            } else if (model.strokes().contains(original)
                    && (!text.equals(original.text) || textX != original.points.getFirst()[0]
                    || textY != original.points.getFirst()[1])) {
                updateText(original, text, textX, textY);
            }
        }
        paintAll();
    }

    private RoomInteraction.Stroke textAt(double x, double y, double[] r) {
        var strokes = model.strokes();
        for (int i = strokes.size() - 1; i >= 0; i--) {
            var s = strokes.get(i);
            if (!"TEXT".equals(s.kind) || s.points.isEmpty() || !(Objects.equals(self, s.owner) || session.isHost())) continue;
            double size = Math.max(10, s.width * r[2] / BOARD_WIDTH);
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
            error.setText("");
            if (failure != null) ToastLayer.forView(this).error(SceneManager.connectionError(failure));
            if (failure == null) model.updateText(reply);
        }));
    }

    private void sendShapeOrText(String kind, boolean fill, String text, int w, List<double[]> pts) {
        forgetRedo();sendShapeOrText(kind, fill, text, w, pts, color);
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
            if (e != null) model.remove(id);
            error.setText("");
            if (e != null) ToastLayer.forView(this).error(SceneManager.connectionError(e));
        }));
    }

    private void addPenPoint(double x, double y) {
        model.append(strokeId, self, color, width, eraser, "PEN", false, "", "board", List.of(new double[] {x, y}));
        outbox.add(new Pt(strokeId, color, width, eraser, x, y));
        strokePoints++;
        if (!inFlight && pump.getStatus() != Animation.Status.RUNNING) pump.playFromStart();
    }

    private static double normX(double px, double[] r) {
        return Math.round(clamp((px - r[0]) / r[2]) * 100000) / 100000.0;
    }

    private static double normY(double py, double[] r) {
        return Math.round(clamp((py - r[1]) / r[3]) * 100000) / 100000.0;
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
            error.setText("");
            if (e != null) ToastLayer.forView(this).error(SceneManager.connectionError(e));
            if (!outbox.isEmpty() && !closed) pump.playFromStart();
        }));
    }

    private void undo() {
        if(!canDraw()||closed||inFlight||!outbox.isEmpty())return;
        var body = new JsonObject();
        body.addProperty("layer", "board");
        writeBoard("WB_UNDO", body).whenComplete((r, e) -> Platform.runLater(() -> {
            if (e != null) { ToastLayer.forView(this).error(SceneManager.connectionError(e)); return; }
            String id = r.get("id").getAsString();
            if (!closed && !id.isEmpty()) {
                model.strokes().stream().filter(s->id.equals(s.id)).findFirst().ifPresent(s->{undone.push(s);redoButton.setDisable(false);});
                model.remove(id);
            }
        }));
    }

    private void clearAll() {
        var body = new JsonObject();
        body.addProperty("layer", "board");
        writeBoard("WB_CLEAR", body).whenComplete((r, e) -> Platform.runLater(() -> {
            if (e != null) ToastLayer.forView(this).error(SceneManager.connectionError(e));
            else {forgetRedo();model.clearBoard();}
        }));
    }

    @Override
    public void close() {
        foreground(false);
        closed = true;
        finishTextEditing(false);
        pump.stop();
        outbox.clear();
        model.removeListener(this);
        if (images != null) images.close();
        session.roomProperty().removeListener(hostListener);
    }
}
