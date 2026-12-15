package client.UI.components;

import client.meeting.MeetingSession;
import client.recording.*;
import com.google.gson.*;
import javafx.animation.*;
import javafx.application.Platform;
import javafx.beans.value.ChangeListener;
import javafx.css.PseudoClass;
import javafx.geometry.Side;
import javafx.scene.Node;
import javafx.scene.control.*;
import javafx.scene.layout.*;
import javafx.stage.FileChooser;
import javafx.util.Duration;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;

/** Room-wide indicator, permission menu and local recorder lifecycle. All UI access stays on FX. */
public final class RecordingControls extends MenuButton implements AutoCloseable {
    private final MeetingSession session;
    private final Node content;
    private final Consumer<String> notice;
    private final java.util.function.BiConsumer<String, String> success;
    private DesktopRecorder recorder;
    private MeetingFrameCapture compositor;
    private MeetingFrameCapture.Share share;

    public void setRecordingShare(MeetingFrameCapture.Share share) {
        this.share = share;
    }
    private boolean busy, closed;
    private volatile long generation;
    private Timeline capture;
    private final javafx.beans.property.ReadOnlyStringWrapper status = new javafx.beans.property.ReadOnlyStringWrapper("");
    public javafx.beans.property.ReadOnlyStringProperty statusProperty() { return status.getReadOnlyProperty(); }
    private final Timeline clock = new Timeline(new KeyFrame(Duration.seconds(1), e -> updateIndicator()));
    private final ComboBox<RecordingProfile> quality = new ComboBox<>();
    private final Label menuState = Ui.label("Chưa ghi hình", "recording-menu-state");
    private final Label menuTime = Ui.label("", "recording-time");
    private final Label permissionHint = Ui.label("", "caption");
    private final Button action = new Button();
    private final VBox permissionList = new VBox(10);
    private final VBox permissions = new VBox(10);
    private ScrollPane permissionScroll;
    private VBox qualityField;
    private final Tooltip tip = new Tooltip();
    private final ChangeListener<JsonObject> changes = (o, a, b) -> refresh();
    private final ChangeListener<MeetingSession.State> connection = (o, a, b) -> {
        if (b != MeetingSession.State.CONNECTED) stop();
        refresh();
    };
    public RecordingControls(MeetingSession session, Node content, Consumer<String> notice) {
        this(session, content, notice, (title, detail) -> notice.accept(title + " · " + detail));
    }

    public RecordingControls(MeetingSession session, Node content, Consumer<String> notice,
            java.util.function.BiConsumer<String, String> success) {
        this.success = success;
        this.session = session; this.content = content; this.notice = notice;
        setId("meeting-recording"); setAccessibleText("Ghi hình và quyền ghi hình");
        getStyleClass().addAll("icon-button", "meeting-recording-button");
        setGraphic(IconButton.icon("record")); setText(""); setTooltip(tip); setPopupSide(Side.TOP);
        getStylesheets().add(getClass().getResource("/styles/recording.css").toExternalForm());
        buildMenu();
        session.recordingProperty().addListener(changes);
        session.stateProperty().addListener(connection);
        clock.setCycleCount(Animation.INDEFINITE); clock.play();
        request("RECORDING_SYNC", new JsonObject()); refresh();
    }
    private boolean contains(String field, String id) {
        var state = session.recordingProperty().get();
        return state.has(field) && state.getAsJsonArray(field).asList().stream().anyMatch(v -> v.getAsString().equals(id));
    }
    private boolean allowed() { return session.isHost() || contains("allowed", session.selfParticipantId()); }
    private String activeNames() {
        var room = session.snapshot();
        return room == null ? "" : room.participants().stream()
                .filter(p -> contains("active", p.participantId())).map(p -> p.displayName())
                .collect(java.util.stream.Collectors.joining(", "));
    }

    private void buildMenu() {
        var close = new IconButton("close", "Đóng tùy chỉnh ghi hình");
        close.setId("close-recording-menu"); close.setOnAction(e -> hide());
        var heading = Ui.row(10, IconButton.icon("record"), Ui.label("Ghi hình cuộc họp", "recording-title"), Ui.spacer(), close);
        quality.setId("recording-quality"); quality.setAccessibleText("Chất lượng bản ghi");
        quality.getItems().setAll(RecordingProfile.values()); quality.setValue(RecordingProfile.BALANCED);
        quality.setMaxWidth(Double.MAX_VALUE); quality.setMinWidth(0);
        qualityField = Ui.field("Chất lượng bản ghi", quality);
        var state = Ui.row(8, menuState, Ui.spacer(), menuTime);
        state.getStyleClass().add("recording-state-card");
        action.setId("recording-primary-action"); action.setMaxWidth(Double.MAX_VALUE);
        action.setOnAction(e -> {
            hide();
            if (recorder != null) stop();
            else if (allowed()) start(quality.getValue());
            else request("RECORDING_REQUEST", new JsonObject());
        });
        var scroll = Ui.scroll(permissionList);
        permissionScroll = scroll;
        scroll.setId("recording-permissions-list");
        scroll.setPrefViewportHeight(160); scroll.setMaxHeight(160); scroll.setMinHeight(0);
        permissions.getChildren().addAll(new Separator(), Ui.label("Quyền ghi hình", "recording-section-title"), scroll);
        var body = Ui.column(14, heading,
                Ui.label("Lưu hình ảnh và âm thanh cuộc họp trên máy của bạn.", "caption"),
                state, qualityField, action, permissionHint, permissions);
        body.setId("meeting-recording-popover");
        body.getStyleClass().addAll("root", "recording-popover");
        body.setMinWidth(320); body.setPrefWidth(340); body.setMaxWidth(340);
        body.getStylesheets().addAll(getClass().getResource("/styles/app.css").toExternalForm(),
                getClass().getResource("/styles/recording.css").toExternalForm());
        client.UI.ThemeManager.attach(body);
        var item = new CustomMenuItem(body, false);
        item.getStyleClass().add("recording-menu-item");
        getItems().setAll(item);
    }

    private void updateIndicator() {
        if (closed) return;
        String names = activeNames();
        boolean active = recorder != null || !names.isEmpty();
        String duration = recorder == null ? "" : duration(recorder.elapsedSeconds());
        status.set(!active ? "" : "● Đang ghi" + (names.isEmpty() ? "" : " · " + names)
                + (duration.isEmpty() ? "" : " · " + duration));
        pseudoClassStateChanged(PseudoClass.getPseudoClass("recording"), active);
        pseudoClassStateChanged(PseudoClass.getPseudoClass("requested"), !allowed() && contains("requested", session.selfParticipantId()));
        tip.setText(active ? "Đang ghi hình" + (names.isEmpty() ? "" : ": " + names)
                : "Ghi hình cuộc họp");
        setAccessibleText(tip.getText());
        menuState.setText(busy ? "Đang chuẩn bị ghi…" : recorder != null ? "Bạn đang ghi hình"
                : !names.isEmpty() ? "Đang ghi: " + names : "Chưa ghi hình");
        menuTime.setText(duration);
    }

    private static String duration(long seconds) {
        return seconds >= 3600 ? String.format("%02d:%02d:%02d", seconds / 3600, seconds / 60 % 60, seconds % 60)
                : String.format("%02d:%02d", seconds / 60, seconds % 60);
    }

    private void refresh() {
        if (closed) return;
        if (recorder != null && !allowed()) { stop(); return; }
        updateIndicator();
        var room = session.snapshot();
        boolean pending = !allowed() && contains("requested", session.selfParticipantId());
        boolean connected = session.stateProperty().get() == MeetingSession.State.CONNECTED;
        permissions.setDisable(!connected || busy);
        quality.setDisable(!connected || busy);
        if (!connected) hide();
        qualityField.setVisible(allowed() && recorder == null); qualityField.setManaged(qualityField.isVisible());
        action.setText(busy ? "Đang chuẩn bị ghi…" : recorder != null ? "Dừng và lưu bản ghi" : allowed()
                ? "Bắt đầu ghi hình" : pending ? "Đã gửi yêu cầu" : "Yêu cầu ghi hình");
        action.getStyleClass().removeAll("primary", "recording-stop");
        action.getStyleClass().add(recorder != null ? "recording-stop" : "primary");
        action.setDisable(busy || !connected || pending);
        permissionHint.setText(recorder != null ? "Tệp được hoàn tất khi bạn dừng ghi hình."
                : allowed() ? "Mặc định: Cân bằng · 720p/20. Chọn nơi lưu khi bắt đầu."
                : pending ? "Đang chờ chủ phòng duyệt yêu cầu của bạn." : "Cần chủ phòng cho phép trước khi ghi hình.");
        permissions.setVisible(session.isHost()); permissions.setManaged(permissions.isVisible());
        permissionList.getChildren().clear();
        if (session.isHost() && room != null) for (var person : room.participants()) {
            if (person.participantId().equals(session.selfParticipantId())) continue;
            boolean granted = contains("allowed", person.participantId());
            boolean requested = contains("requested", person.participantId());
            var name = Ui.label(person.displayName(), "recording-person-name");
            name.setMaxWidth(150);
            var detail = Ui.label(granted ? "Đã cho phép" : requested ? "Đang chờ duyệt" : "Chưa có quyền", "caption");
            var grant = Ui.button(granted ? "Thu hồi" : requested ? "Duyệt" : "Cho phép", "recording-permission-action", () -> {
                var body = new JsonObject(); body.addProperty("targetParticipantId", person.participantId()); body.addProperty("allowed", !granted);
                request("RECORDING_PERMISSION", body);
            });
            grant.setAccessibleText(grant.getText() + " ghi hình: " + person.displayName());
            var actions = Ui.row(6, grant);
            if (requested) actions.getChildren().add(Ui.button("Từ chối", "recording-permission-action", () -> {
                var body = new JsonObject(); body.addProperty("targetParticipantId", person.participantId()); body.addProperty("allowed", false);
                request("RECORDING_PERMISSION", body);
            }));
            var row = Ui.column(6, Ui.column(3, name, detail), actions);
            row.getStyleClass().add("recording-person");
            permissionList.getChildren().add(row);
        }
        if (permissionList.getChildren().isEmpty()) permissionList.getChildren().add(Ui.label("Chưa có thành viên cần cấp quyền.", "caption"));
        permissionScroll.setPrefViewportHeight(room == null || room.participants().size() <= 1 ? 30
                : room.participants().size() == 2 ? 124 : 160);
        setDisable(busy || session.stateProperty().get() != MeetingSession.State.CONNECTED);
    }
    private void request(String type, JsonObject body) {
        session.recordingRequest(type, body).exceptionally(e -> { Platform.runLater(() -> notice.accept("Không thực hiện được thao tác ghi hình: " + e.getMessage())); return null; });
    }
    private void start(RecordingProfile profile) {
        if (busy || closed || !allowed()) return;
        try { DesktopRecorder.ffmpeg(); } catch (Exception e) { notice.accept(e.getMessage()); return; }
        var chooser = new FileChooser(); chooser.setTitle("Lưu bản ghi cuộc họp");
        chooser.setInitialFileName("MiniMeeting-" + LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss")) + ".mp4");
        chooser.getExtensionFilters().add(new FileChooser.ExtensionFilter("MP4", "*.mp4"));
        var file = chooser.showSaveDialog(getScene().getWindow()); if (file == null) return;
        if (file.exists()) { notice.accept("Hãy chọn tên tệp mới để giữ bản ghi đã có."); return; }
        busy = true; long attempt = ++generation; refresh();
        CompletableFuture.supplyAsync(() -> {
            try { return new DesktopRecorder(file.toPath(), profile, message -> Platform.runLater(() -> {
                if (!closed && attempt == generation) finish(message);
            })); }
            catch (Exception e) { throw new java.util.concurrent.CompletionException(e); }
        }).whenComplete((created, error) -> Platform.runLater(() -> {
            if (error != null) {
                if (!closed && attempt == generation) { busy = false; notice.accept(error.getCause().getMessage()); refresh(); }
                return;
            }
            if (closed || attempt != generation || !allowed()) { created.close(); busy = false; refresh(); return; }
            recorder = created;
            compositor = new MeetingFrameCapture();
            capture = new Timeline(new KeyFrame(Duration.millis(1000.0 / profile.fps), e -> snapshot(profile)));
            capture.setCycleCount(Animation.INDEFINITE); snapshot(profile);
            if (recorder != created) return;
            capture.play();
            created.ready().thenCompose(v -> attempt == generation && !closed
                    ? session.recordingRequest("RECORDING_START", new JsonObject())
                    : CompletableFuture.failedFuture(new IllegalStateException("Đã hủy ghi hình")))
                    .whenComplete((v, failure) -> Platform.runLater(() -> {
                        if (closed || attempt != generation) return;
                        busy = false;
                        if (failure != null) finish("Không bắt đầu được ghi hình: " + failure.getMessage());
                        refresh();
                    }));
        }));
    }
    private void snapshot(RecordingProfile profile) {
        if (recorder == null) return;
        if (getScene() == null || getScene().getWindow() instanceof javafx.stage.Stage stage && stage.isIconified()) {
            notice.accept("Đã dừng ghi vì cửa sổ cuộc họp bị thu nhỏ."); stop(); return;
        }
        try {
            recorder.frame(compositor.compose(content, profile, share));
        } catch (Exception e) { finish("Không chụp được vùng cuộc họp: " + e.getMessage()); }
    }
    public void stop() {
        finish(null);
    }
    private void finish(String failure) {
        generation++;
        long finishing = generation;
        if (capture != null) { capture.stop(); capture = null; }
        compositor = null;
        if (recorder != null) {
            var old = recorder; recorder = null; old.close();
            request("RECORDING_STOP", new JsonObject());
            old.completion().whenComplete((path, error) -> Platform.runLater(() -> {
                if (!closed && generation == finishing && failure == null) {
                    if (error != null) notice.accept(error.getMessage());
                    else success.accept("Đã lưu bản ghi", path.toString());
                }
            }));
        }
        busy = false;
        if (failure != null) notice.accept(failure);
        refresh();
    }
    @Override public void close() {
        closed = true; hide(); stop(); clock.stop();
        session.recordingProperty().removeListener(changes); session.stateProperty().removeListener(connection);
    }
}
