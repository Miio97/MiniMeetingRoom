package client.UI.components;

import client.meeting.MeetingSession;
import client.recording.*;
import common.meeting.RoomSnapshot;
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
    private boolean busy, closed, manuallyPaused;
    private long command;
    private long generation;
    private Timeline capture;
    private final javafx.beans.property.ReadOnlyStringWrapper status = new javafx.beans.property.ReadOnlyStringWrapper("");
    public javafx.beans.property.ReadOnlyStringProperty statusProperty() { return status.getReadOnlyProperty(); }
    private final Timeline clock = new Timeline(new KeyFrame(Duration.seconds(1), e -> updateIndicator()));
    private FadeTransition recordPulse;
    private final ComboBox<RecordingProfile> quality = new ComboBox<>();
    private final Label menuState = Ui.label("Chưa ghi hình", "recording-menu-state");
    private final Label menuTime = Ui.label("", "recording-time");
    private final Label permissionHint = Ui.label("", "caption");
    private final Button action = new Button();
    private final Button pause = new Button();
    private final VBox permissionList = new VBox(10);
    private final VBox permissions = new VBox(10);
    private ScrollPane permissionScroll;
    private VBox qualityField;
    private final Tooltip tip = new Tooltip();
    private final ChangeListener<JsonObject> changes = (o, a, b) -> refresh();
    private final ChangeListener<RoomSnapshot> roomChanges = (o, a, b) -> {
        if (b == null || a == null || !java.util.Objects.equals(a.hostParticipantId(), b.hostParticipantId())
                || a.participants().size() != b.participants().size()) refresh();
    };
    private final ChangeListener<MeetingSession.State> connection = (o, a, b) -> connectionChanged(b);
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
        recordPulse = new FadeTransition(Duration.millis(850), getGraphic());
        recordPulse.setFromValue(1.0);
        recordPulse.setToValue(0.45);
        recordPulse.setAutoReverse(true);
        recordPulse.setCycleCount(Animation.INDEFINITE);
        recordPulse.setInterpolator(Interpolator.EASE_BOTH);
        getStylesheets().add(getClass().getResource("/styles/recording.css").toExternalForm());
        buildMenu();
        setOnShowing(e -> refresh());
        session.recordingProperty().addListener(changes);
        session.roomProperty().addListener(roomChanges);
        session.stateProperty().addListener(connection);
        clock.setCycleCount(Animation.INDEFINITE); clock.play();
        request("RECORDING_SYNC", new JsonObject()); refresh();
    }
    private boolean contains(String field, String id) {
        var state = session.recordingProperty().get();
        return state.has(field) && state.getAsJsonArray(field).asList().stream().anyMatch(v -> v.getAsString().equals(id));
    }
    private boolean allowed() { return session.isHost() || contains("allowed", session.selfParticipantId()); }
    private String names(String field) {
        var room = session.snapshot();
        return room == null ? "" : room.participants().stream()
                .filter(p -> recorder != null && p.participantId().equals(session.selfParticipantId())
                        ? recorder.isPaused() == field.equals("paused") : contains(field, p.participantId()))
                .map(p -> p.displayName())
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
        pause.setId("recording-pause-action"); pause.getStyleClass().add("primary");
        pause.setMaxWidth(Double.MAX_VALUE);
        pause.setOnAction(e -> {
            if (busy || recorder == null) return;
            manuallyPaused = !recorder.isPaused();
            if (manuallyPaused) pauseCapture();
            changeRecording(manuallyPaused ? "RECORDING_PAUSE" : "RECORDING_RESUME");
        });
        var scroll = Ui.scroll(permissionList);
        permissionScroll = scroll;
        scroll.setId("recording-permissions-list");
        scroll.setPrefViewportHeight(160); scroll.setMaxHeight(160); scroll.setMinHeight(0);
        permissions.getChildren().addAll(new Separator(), Ui.label("Quyền ghi hình", "recording-section-title"), scroll);
        var body = Ui.column(14, heading,
                Ui.label("Lưu hình ảnh và âm thanh cuộc họp trên máy của bạn.", "caption"),
                state, qualityField, pause, action, permissionHint, permissions);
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
        String names = names("active"), pausedNames = names("paused");
        boolean paused = recorder != null && recorder.isPaused();
        boolean active = recorder != null && !paused || !names.isEmpty();
        String duration = recorder == null ? "" : duration(recorder.elapsedSeconds());
        String label = active ? "● Đang ghi" + (names.isEmpty() ? "" : " · " + names) : "";
        if (paused || !pausedNames.isEmpty()) label += (active ? "  |  " : "") + "Ⅱ Tạm dừng ghi"
                + (pausedNames.isEmpty() ? "" : " · " + pausedNames);
        if (paused && session.stateProperty().get() == MeetingSession.State.RECONNECTING)
            label = "Ⅱ Tạm dừng ghi · Đang kết nối lại";
        status.set(label + (duration.isEmpty() ? "" : " · " + duration));
        pseudoClassStateChanged(PseudoClass.getPseudoClass("recording"), active);
        if (recordPulse != null) {
            if (active) {
                if (recordPulse.getStatus() != Animation.Status.RUNNING) recordPulse.play();
            } else if (recordPulse.getStatus() == Animation.Status.RUNNING) {
                recordPulse.stop();
                if (getGraphic() != null) getGraphic().setOpacity(1.0);
            }
        }
        pseudoClassStateChanged(PseudoClass.getPseudoClass("requested"), !allowed() && contains("requested", session.selfParticipantId()));
        tip.setText(label.isEmpty() ? "Ghi hình cuộc họp" : label);
        setAccessibleText(tip.getText());
        menuState.setText(busy ? "Đang cập nhật…" : paused ? "Đã tạm dừng ghi" : recorder != null ? "Bạn đang ghi hình"
                : label.isEmpty() ? "Chưa ghi hình" : label);
        menuTime.setText(duration);
    }

    private static String duration(long seconds) {
        return seconds >= 3600 ? String.format("%02d:%02d:%02d", seconds / 3600, seconds / 60 % 60, seconds % 60)
                : String.format("%02d:%02d", seconds / 60, seconds % 60);
    }

    private void refresh() {
        if (closed) return;
        if (recorder != null && (session.snapshot() == null || !allowed())) { stop(); return; }
        updateIndicator();
        var room = session.snapshot();
        boolean pending = !allowed() && contains("requested", session.selfParticipantId());
        boolean connected = session.stateProperty().get() == MeetingSession.State.CONNECTED;
        permissions.setDisable(!connected || busy);
        quality.setDisable(!connected || busy);
        if (!connected) hide();
        qualityField.setVisible(allowed() && recorder == null); qualityField.setManaged(qualityField.isVisible());
        pause.setVisible(recorder != null); pause.setManaged(pause.isVisible());
        pause.setDisable(busy || !connected);
        pause.setText(recorder != null && recorder.isPaused() ? "Tiếp tục ghi" : "Tạm dừng ghi");
        action.setText(recorder != null ? "Dừng và lưu bản ghi" : busy ? "Đang chuẩn bị ghi…" : allowed()
                ? "Bắt đầu ghi hình" : pending ? "Đã gửi yêu cầu" : "Yêu cầu ghi hình");
        action.getStyleClass().removeAll("primary", "recording-stop");
        action.getStyleClass().add(recorder != null ? "recording-stop" : "primary");
        action.setDisable(busy || !connected || pending);
        permissionHint.setText(recorder != null && recorder.isPaused() ? "Tiếp tục để ghi thêm vào cùng tệp."
                : recorder != null ? "Tệp được hoàn tất khi bạn dừng ghi hình."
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
            var detail = Ui.label(contains("paused", person.participantId()) ? "Tạm dừng ghi"
                    : contains("active", person.participantId()) ? "Đang ghi hình"
                    : granted ? "Đã cho phép" : requested ? "Đang chờ duyệt" : "Chưa có quyền", "caption");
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
        setDisable(busy || !connected);
    }
    private void request(String type, JsonObject body) {
        session.recordingRequest(type, body).exceptionally(e -> { Platform.runLater(() -> notice.accept("Không thực hiện được thao tác ghi hình: " + e.getMessage())); return null; });
    }

    private void pauseCapture() {
        capture.stop();
        recorder.pause();
    }

    private void connectionChanged(MeetingSession.State state) {
        if (state == MeetingSession.State.RECONNECTING && recorder != null) {
            // MeetingSession owns the two-minute deadline and reports a terminal state on expiry.
            command++;
            busy = false;
            pauseCapture();
        } else if (state == MeetingSession.State.CONNECTED) {
            if (recorder != null && recorder.isPaused())
                changeRecording(manuallyPaused ? "RECORDING_PAUSE" : "RECORDING_RESUME");
        } else stop();
        refresh();
    }

    private void changeRecording(String type) {
        long pending = ++command;
        busy = true;
        refresh();
        if (recorder == null) return;
        session.recordingRequest(type, new JsonObject()).whenComplete((v, error) -> Platform.runLater(() -> {
            if (pending != command || closed || recorder == null) return;
            busy = false;
            // A failed request may arrive just before the connection listener announces recovery.
            if (!session.recordingConnected()) { pauseCapture(); return; }
            if (error != null) {
                if (error.getCause() instanceof common.signaling.SignalException signal
                        && signal.code().equals("REQUEST_TIMEOUT")) {
                    // A control request can time out before the heartbeat detects a lost link.
                    pauseCapture();
                    notice.accept("Đã tạm dừng ghi vì máy chủ chưa phản hồi.");
                    refresh();
                    return;
                }
                notice.accept("Không thể ghi hình. Kiểm tra lại quyền ghi hình.");
                stop();
                return;
            }
            if (!allowed()) { stop(); return; }
            if (type.equals("RECORDING_RESUME")) {
                snapshot(quality.getValue(), true);
                if (recorder != null) capture.play();
            }
            refresh();
        }));
    }

    private void start(RecordingProfile profile) {
        if (busy || closed || !allowed()) return;
        try { DesktopRecorder.ffmpeg(); } catch (Exception e) { notice.accept(e.getMessage()); return; }
        var chooser = new FileChooser(); chooser.setTitle("Lưu bản ghi cuộc họp");
        chooser.setInitialFileName("MiniMeeting-" + LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss")) + ".mp4");
        chooser.getExtensionFilters().add(new FileChooser.ExtensionFilter("MP4", "*.mp4"));
        var file = chooser.showSaveDialog(getScene().getWindow()); if (file == null) return;
        if (file.exists()) { notice.accept("Hãy chọn tên tệp mới để giữ bản ghi đã có."); return; }
        begin(file.toPath(), profile);
    }
    private void begin(java.nio.file.Path destination, RecordingProfile profile) {
        if (closed || !allowed() || !session.recordingConnected()) return;
        busy = true; long attempt = ++generation; refresh();
        CompletableFuture.supplyAsync(() -> {
            try { return new DesktopRecorder(destination, profile, message -> Platform.runLater(() -> {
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
            capture = new Timeline(new KeyFrame(Duration.millis(1000.0 / profile.fps), e -> snapshot(profile, false)));
            capture.setCycleCount(Animation.INDEFINITE); snapshot(profile, false);
            if (recorder != created) return;
            capture.play();
            created.ready().whenComplete((v, failure) -> Platform.runLater(() -> {
                if (closed || attempt != generation) return;
                if (failure != null) finish("Không bắt đầu được ghi hình: " + failure.getMessage());
                else if (!created.isPaused()) changeRecording("RECORDING_START");
            }));
        }));
    }
    private void snapshot(RecordingProfile profile, boolean resume) {
        if (recorder == null) return;
        if (getScene() == null || getScene().getWindow() instanceof javafx.stage.Stage stage && stage.isIconified()) {
            notice.accept("Đã dừng ghi vì cửa sổ cuộc họp bị thu nhỏ."); stop(); return;
        }
        try {
            var pixels = compositor.compose(content, profile, share);
            if (resume) recorder.resume(pixels);
            else recorder.frame(pixels);
        } catch (Exception e) { finish("Không chụp được vùng cuộc họp: " + e.getMessage()); }
    }
    public void stop() {
        finish(null);
    }
    private void finish(String failure) {
        generation++;
        command++;
        manuallyPaused = false;
        long finishing = generation;
        if (capture != null) { capture.stop(); capture = null; }
        compositor = null;
        if (recorder != null) {
            var old = recorder; recorder = null; old.close();
            if (session.recordingConnected()) request("RECORDING_STOP", new JsonObject());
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
        if (recordPulse != null) recordPulse.stop();
        if (getGraphic() != null) getGraphic().setOpacity(1.0);
        session.recordingProperty().removeListener(changes); session.stateProperty().removeListener(connection);
        session.roomProperty().removeListener(roomChanges);
    }
}
