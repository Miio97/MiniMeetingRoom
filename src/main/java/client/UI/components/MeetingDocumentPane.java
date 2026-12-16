package client.UI.components;

import client.UI.SceneManager;
import client.meeting.MeetingSession;
import client.meeting.RoomInteraction;
import com.google.gson.JsonObject;
import javafx.application.Platform;
import javafx.animation.PauseTransition;
import javafx.util.Duration;
import javafx.scene.image.Image;
import javafx.scene.image.ImageView;
import javafx.scene.input.*;
import javafx.scene.text.Text;
import javafx.scene.text.TextFlow;
import java.util.regex.Pattern;
import javafx.geometry.Insets;
import javafx.scene.control.*;
import javafx.scene.layout.*;
import javafx.stage.FileChooser;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

/** Shared room document. Revision checks preserve local edits when another member saves first. */
public final class MeetingDocumentPane extends BorderPane implements RoomInteraction.Listener, AutoCloseable {
    private final MeetingSession session;
    private final TextField title = new TextField();
    private final TextArea text = new TextArea();
    private final Label status = Ui.label("", "caption");
    private final Button save = Ui.button("Lưu cho cả phòng", "primary", this::save);
    private final Button reload = Ui.button("Tải bản mới", "secondary", this::reload);
    private int revision;
    private boolean loading, dirty, saving, conflict, closed;
    private JsonObject latest;

    public MeetingDocumentPane(MeetingSession session, Runnable onClose) {
        this(session, onClose, null);
    }

    private final PauseTransition timer = new PauseTransition(Duration.millis(900));
    private final BoardImages images;
    private final ToggleButton preview = new ToggleButton("Xem trước");

    public MeetingDocumentPane(MeetingSession session, Runnable onClose, BoardImages images) {
        this.session = session;
        this.images = images;
        timer.setOnFinished(e -> { if (dirty && latest != null) save(); });
        setMinSize(0, 0);
        title.setPromptText("Tiêu đề tài liệu");
        title.setId("meeting-document-title");
        text.setId("meeting-document-text");
        save.setId("meeting-document-save");
        title.setTextFormatter(limit(120));
        text.setTextFormatter(limit(16000));
        text.setWrapText(true);
        text.setPromptText("Viết ghi chú hoặc biên bản dùng chung cho phòng họp…");
        text.getStyleClass().add("docs-editor");
        FlowPane actions = new FlowPane(8, 8, save, reload,
                Ui.button("Lưu về máy", "secondary", this::export),
                Ui.button("Đóng tài liệu", "secondary", onClose));
        preview.setOnAction(e -> render());
        var tools = new FlowPane(5, 5, preview,
                tool("H1", () -> wrap("# ", "")), tool("B", () -> wrap("**", "**")),
                tool("I", () -> wrap("*", "*")), tool("•", () -> wrap("- ", "")),
                tool("☑", () -> wrap("- [ ] ", "")), tool("↶", text::undo), tool("↷", text::redo));
        if (images != null) {
            tools.getChildren().add(tool("+ Ảnh", () -> {
                FileChooser picker = new FileChooser();
                picker.getExtensionFilters().add(new FileChooser.ExtensionFilter("Ảnh", "*.jpg", "*.jpeg", "*.png"));
                var file = picker.showOpenDialog(getScene().getWindow());
                if (file != null) insert(new Image(file.toURI().toString(), 1280, 1280, true, true));
            }));
            text.addEventFilter(KeyEvent.KEY_PRESSED, e -> {
                if (e.isShortcutDown() && e.getCode() == KeyCode.V && Clipboard.getSystemClipboard().hasImage()) {
                    e.consume();
                    insert(Clipboard.getSystemClipboard().getImage());
                }
            });
            text.setOnDragOver(e -> {
                if (e.getDragboard().hasFiles()) { e.acceptTransferModes(TransferMode.COPY); e.consume(); }
            });
            text.setOnDragDropped(e -> {
                if (!e.getDragboard().hasFiles()) return;
                var file = e.getDragboard().getFiles().getFirst();
                insert(new Image(file.toURI().toString(), 1280, 1280, true, true));
                e.setDropCompleted(true);
                e.consume();
            });
        }
        VBox header = new VBox(8, Ui.label("Tài liệu trong phòng họp", "subtitle"),
                title, tools, actions);
        header.setPadding(new Insets(8, 0, 12, 0));
        status.setWrapText(true);
        setTop(header);
        setCenter(text);
        setBottom(status);
        title.textProperty().addListener((o, a, b) -> edited());
        text.textProperty().addListener((o, a, b) -> edited());
        session.interaction().addListener(this);
        latest = session.interaction().document();
        if (latest != null) load(latest);
        else { save.setDisable(true); reload(); }
    }

    private static TextFormatter<String> limit(int max) {
        return new TextFormatter<>(change -> change.getControlNewText().length() <= max ? change : null);
    }

    private Button tool(String name, Runnable action) {
        Button button = new Button(name);
        button.disableProperty().bind(text.disableProperty());
        button.setOnAction(e -> action.run());
        return button;
    }

    private void wrap(String prefix, String suffix) {
        preview.setSelected(false);
        render();
        int from = text.getSelection().getStart();
        if (suffix.isEmpty()) from = text.getText().lastIndexOf('\n', from - 1) + 1;
        int end = text.getSelection().getEnd();
        text.replaceText(from, end, prefix + text.getText(from, end) + suffix);
        text.positionCaret(end + prefix.length());
        text.requestFocus();
    }

    private void insert(Image image) {
        if (image.isError()) { status.setText("Không đọc được ảnh."); return; }
        images.upload(image).whenComplete((file, error) -> Platform.runLater(() -> {
            if (closed) return;
            if (error != null) { status.setText(error.getMessage()); return; }
            preview.setSelected(false);
            render();
            text.insertText(text.getCaretPosition(), "\n![75](mm:" + file.fileId() + ")\n");
        }));
    }

    private static final Pattern PICTURE = Pattern.compile("!\\[(25|50|75|100)\\]\\(mm:([0-9]{1,19})\\)");
    private static final Pattern EMPHASIS = Pattern.compile("\\*\\*([^*]+)\\*\\*|\\*([^*]+)\\*");

    private static TextFlow formatted(String line) {
        boolean heading = line.startsWith("# ");
        if (heading) line = line.substring(2);
        else if (line.startsWith("- ")) line = "• " + line.substring(2);
        var flow = new TextFlow();
        if (heading) flow.setStyle("-fx-font-size: 20px; -fx-font-weight: bold;");
        var m = EMPHASIS.matcher(line);
        int start = 0;
        while (m.find()) {
            var span = new Text(m.group(1) == null ? m.group(2) : m.group(1));
            span.setStyle(m.group(1) == null ? "-fx-font-style: italic;" : "-fx-font-weight: bold;");
            flow.getChildren().addAll(new Text(line.substring(start, m.start())), span);
            start = m.end();
        }
        flow.getChildren().add(new Text(line.substring(start)));
        for (var node : flow.getChildren()) node.setStyle(node.getStyle() + "-fx-fill: -fx-text-base-color;");
        return flow;
    }

    private void render() {
        if (closed) return;
        if (!preview.isSelected()) { setCenter(text); return; }
        var list = new VBox(8);
        int offset = 0;
        for (String line : text.getText().split("\n", -1)) {
            int start = offset;
            offset += line.length() + 1;
            var match = PICTURE.matcher(line);
            if (line.startsWith("- [ ] ") || line.startsWith("- [x] ")) {
                var box = new CheckBox();
                box.setSelected(line.charAt(3) == 'x');
                box.setOnAction(e -> text.replaceText(start + 3, start + 4, box.isSelected() ? "x" : " "));
                list.getChildren().add(new HBox(6, box, formatted(line.substring(6))));
            } else if (images != null && match.matches()) {
                String id = match.group(2);
                var image = images.get(id, this::render, status::setText);
                var view = new ImageView(image);
                view.setPreserveRatio(true);
                view.fitWidthProperty().bind(list.widthProperty().multiply(Integer.parseInt(match.group(1)) / 100.0));
                var sizes = new ComboBox<Integer>();
                sizes.getItems().addAll(25, 50, 75, 100);
                sizes.setValue(Integer.parseInt(match.group(1)));
                sizes.setOnAction(e -> text.replaceText(start, start + line.length(), "![" + sizes.getValue() + "](mm:" + id + ")"));
                list.getChildren().addAll(view, new HBox(8, sizes, new Label("%"), tool("Gỡ ảnh",
                        () -> text.deleteText(start, start + line.length()))));
            } else list.getChildren().add(formatted(line));
        }
        var scroll = new ScrollPane(list);
        scroll.setFitToWidth(true);
        if (getCenter() instanceof ScrollPane old) scroll.setVvalue(old.getVvalue());
        setCenter(scroll);
    }

    private void edited() {
        if (loading) return;
        dirty = true;
        if (!conflict) timer.playFromStart();
        if (preview.isSelected()) render();
        status.setText(conflict ? "Có bản mới từ thành viên khác. Lưu bản của bạn về máy trước khi tải bản mới."
                : "Đang soạn · Tự lưu sau 0,9 giây.");
    }

    private void load(JsonObject doc) {
        timer.stop();
        loading = true;
        title.setText(doc.get("title").getAsString());
        text.setText(doc.get("text").getAsString());
        revision = doc.get("revision").getAsInt();
        loading = false;
        render();
        dirty = false;
        conflict = false;
        save.setDisable(false);
        status.setText("Đã đồng bộ · phiên bản " + revision);
    }

    @Override public void document(JsonObject doc) {
        Platform.runLater(() -> {
            if (closed) return;
            if (doc.get("revision").getAsInt() < revision
                    || (latest != null && doc.get("revision").getAsInt() < latest.get("revision").getAsInt())) return;
            latest = doc;
            if (!dirty && !saving) load(doc);
            else if (!doc.has("format") && doc.get("revision").getAsInt() > revision) {
                conflict = true;
                save.setDisable(true);
                timer.stop();
                status.setText("Có bản mới. Bản nháp đã được giữ lại, hãy lưu về máy trước khi tải bản mới.");
            }
        });
    }

    private void save() {
        if (saving || conflict || closed) return;
        timer.stop();
        var body = new JsonObject();
        body.addProperty("format", 1);
        body.addProperty("title", title.getText());
        body.addProperty("text", text.getText());
        body.addProperty("revision", revision);
        saving = true;
        save.setDisable(true);
        reload.setDisable(true);
        status.setText("Đang lưu…");
        session.interact("DOC_SAVE", body).whenComplete((reply, failure) -> Platform.runLater(() -> {
            if (closed) return;
            saving = false;
            reload.setDisable(false);
            if (failure != null) {
                save.setDisable(conflict);
                status.setText(""); ToastLayer.forView(this).error(SceneManager.connectionError(failure));
                return;
            }
            // An event for a newer revision may have arrived before this reply.
            if (latest == null || reply.get("revision").getAsInt() >= latest.get("revision").getAsInt()) latest = reply;
            if (!reply.get("accepted").getAsBoolean()) {
                conflict = true;
                save.setDisable(true);
                status.setText("Thành viên khác đã lưu trước. Bản của bạn được giữ lại; lưu về máy rồi tải bản mới.");
                session.interaction().updateDocument(latest);
                return;
            }
            revision = reply.get("revision").getAsInt();
            dirty = !title.getText().equals(body.get("title").getAsString())
                    || !text.getText().equals(body.get("text").getAsString());
            if (!dirty) {
                if (!text.getText().equals(latest.get("text").getAsString())
                        || !title.getText().equals(latest.get("title").getAsString())) load(latest);
                else revision = latest.get("revision").getAsInt();
            }
            conflict = dirty && (latest.get("revision").getAsInt() > revision
                    || !body.get("text").equals(reply.get("text")) || !body.get("title").equals(reply.get("title")));
            if (dirty && !conflict) timer.playFromStart();
            save.setDisable(conflict);
            status.setText(conflict ? "Có bản mới hơn. Lưu bản đang soạn về máy rồi tải bản mới."
                    : dirty ? "Đã chia sẻ; còn thay đổi chưa lưu." : "Đã lưu cho cả phòng · phiên bản " + revision);
            session.interaction().updateDocument(latest);
        }));
    }

    private void reload() {
        if (saving || closed) return;
        if (dirty) {
            Alert confirm = new Alert(Alert.AlertType.CONFIRMATION,
                    "Thay nội dung đang soạn bằng bản đã lưu trong phòng? Bạn có thể Hủy và lưu về máy trước.",
                    ButtonType.OK, ButtonType.CANCEL);
            if (getScene() != null) confirm.initOwner(getScene().getWindow());
            Ui.style(confirm);
            if (confirm.showAndWait().orElse(ButtonType.CANCEL) != ButtonType.OK) return;
        }
        // Keep editing disabled during the read so a late reply cannot discard fresh input.
        timer.stop();
        title.setDisable(true); text.setDisable(true); reload.setDisable(true); save.setDisable(true);
        session.interact("DOC_GET", new JsonObject()).whenComplete((reply, failure) -> Platform.runLater(() -> {
            if (closed) return;
            title.setDisable(false); text.setDisable(false); reload.setDisable(false);
            if (failure != null) { save.setDisable(latest == null || conflict); status.setText(""); ToastLayer.forView(this).error(SceneManager.connectionError(failure)); return; }
            if (latest == null || reply.get("revision").getAsInt() >= latest.get("revision").getAsInt()) latest = reply;
            load(latest);
            session.interaction().updateDocument(latest);
        }));
    }

    private void export() {
        FileChooser chooser = new FileChooser();
        chooser.setTitle("Lưu tài liệu về máy");
        chooser.setInitialFileName("tai-lieu-cuoc-hop.txt");
        chooser.getExtensionFilters().add(new FileChooser.ExtensionFilter("Văn bản UTF-8 (*.txt)", "*.txt"));
        var file = chooser.showSaveDialog(getScene().getWindow());
        if (file == null) return;
        try {
            Files.writeString(file.toPath(), title.getText() + "\n\n" + text.getText(), StandardCharsets.UTF_8);
            ToastLayer.forView(this).success("Thành công", "Đã lưu về máy: " + file.getName());
        } catch (java.io.IOException e) { ToastLayer.forView(this).error("Không lưu được: " + e.getMessage()); }
    }

    @Override public void close() {
        closed = true;
        timer.stop();
        if (images != null) images.close();
        session.interaction().removeListener(this);
    }
}
