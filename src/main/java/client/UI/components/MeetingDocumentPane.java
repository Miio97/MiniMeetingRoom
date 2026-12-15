package client.UI.components;

import client.UI.SceneManager;
import client.meeting.MeetingSession;
import client.meeting.RoomInteraction;
import com.google.gson.JsonObject;
import javafx.application.Platform;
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
        this.session = session;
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
        VBox header = new VBox(8, Ui.label("Tài liệu trong phòng họp", "subtitle"),
                Ui.label("Lưu cho cả phòng để chia sẻ; lưu về máy để giữ lại sau cuộc họp.", "caption"), title, actions);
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

    private void edited() {
        if (loading) return;
        dirty = true;
        status.setText(conflict ? "Có bản mới từ thành viên khác. Lưu bản của bạn về máy trước khi tải bản mới."
                : "Chưa lưu · Bấm Lưu cho cả phòng để chia sẻ (tối đa 16.000 ký tự).");
    }

    private void load(JsonObject doc) {
        loading = true;
        title.setText(doc.get("title").getAsString());
        text.setText(doc.get("text").getAsString());
        revision = doc.get("revision").getAsInt();
        loading = false;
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
            if (dirty || saving) {
                if (doc.get("revision").getAsInt() > revision) {
                    conflict = true;
                    save.setDisable(true);
                    status.setText("Có bản mới từ thành viên khác. Bản đang soạn được giữ lại; hãy lưu về máy rồi tải bản mới.");
                }
            } else load(doc);
        });
    }

    private void save() {
        if (saving || conflict || closed) return;
        var body = new JsonObject();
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
            conflict = latest.get("revision").getAsInt() > revision;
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
            Ui.style(confirm);
            if (confirm.showAndWait().orElse(ButtonType.CANCEL) != ButtonType.OK) return;
        }
        // Keep editing disabled during the read so a late reply cannot discard fresh input.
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
        session.interaction().removeListener(this);
    }
}
