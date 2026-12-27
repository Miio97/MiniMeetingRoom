package client.UI.components;

import client.UI.SceneManager;
import client.assistant.Assistant;
import client.assistant.LocalSpeech;
import client.media.VideoCallController;
import common.chat.ChatMessage;
import javafx.animation.*;
import javafx.application.Platform;
import javafx.beans.value.ChangeListener;
import javafx.geometry.Pos;
import javafx.scene.control.*;
import javafx.scene.layout.*;
import javafx.util.Duration;
import java.util.List;
import java.util.function.LongConsumer;
import java.util.prefs.Preferences;

public final class MeetingAssistant extends VBox implements AutoCloseable {
    private final SceneManager manager;
    private final Preferences prefs;
    private final VideoCallController video;
    private final Assistant state = new Assistant();
    private final Runnable share;
    private final LongConsumer jump;
    private final Button questions = Ui.button("?", "primary", this::questions);
    private final Button local = Ui.button("Camera cử chỉ · Tắt", "secondary", this::stopLocal);
    private final Button countdown = Ui.button("", "primary", state::keep);
    private final Timeline timer = new Timeline(new KeyFrame(Duration.millis(200), e -> tick()));
    private final ChangeListener<Boolean> minimized = (o, old, value) -> {
        if (value) { stopLocal(); remindSharing(); }
        else clearMention();
    };
    private long lastName, lastShare, started;
    private boolean closed, unavailable, opening, handPending, failed;
    private LocalSpeech speech;
    private Dialog<Void> list;
    private VBox rows;

    public MeetingAssistant(SceneManager manager, Runnable share, LongConsumer jump) {
        this.manager = manager;
        this.share = share;
        this.jump = jump;
        video = manager.sfuSession().video();
        prefs = Assistant.settings(manager.authenticatedUser().id());
        setAlignment(Pos.TOP_RIGHT);
        setMaxSize(USE_PREF_SIZE, USE_PREF_SIZE);
        setPickOnBounds(false);
        setSpacing(6);
        for (Button b : List.of(questions, local, countdown)) {
            b.setVisible(false);
            b.managedProperty().bind(b.visibleProperty());
            getChildren().add(b);
        }
        questions.setAccessibleText("Câu hỏi chưa xử lý");
        manager.stage().iconifiedProperty().addListener(minimized);
        timer.setCycleCount(Animation.INDEFINITE);
        timer.play();
        tick();
    }

    public static void settings(SceneManager manager, MeetingAssistant room) {
        var p = Assistant.settings(manager.authenticatedUser().id());
        Dialog<Void> d = new Dialog<>();
        d.initOwner(manager.stage());
        var fields = Ui.column(10, Ui.label("Thông báo và lời nhắc", "settings-section-title"));
        var aliases = new TextField(p.get("aliases", ""));
        aliases.setPromptText("Ví dụ  Khoa, anh Khoa, HieuHoc");
        aliases.setTextFormatter(new TextFormatter<>(c -> c.getControlNewText().length() <= 180 ? c : null));
        aliases.textProperty().addListener((o,a,b) -> p.put("aliases", b));
        fields.getChildren().addAll(option(p, "names", "Báo khi có người gọi tên tôi", true),
                Ui.field("Tên gọi thêm, cách nhau bằng dấu phẩy", aliases),
                option(p, "sound", "Phát âm báo khi được gọi", true),
                option(p, "questions", "Hiện câu hỏi trong chat", true),
                option(p, "share", "Nhắc khi quên chia sẻ màn hình", true),
                option(p, "switch", "Nhắc khi chuyển phòng lúc đang chia sẻ", true),
                option(p, "minimize", "Nhắc khi thu nhỏ lúc đang chia sẻ", true));
        var voice = option(p, "voice", "Nhận diện giọng nói cục bộ", false);
        voice.setDisable(!LocalSpeech.installed());
        var media = Ui.column(10, Ui.label("Giọng nói", "settings-section-title"), voice, Ui.label(voice.isDisabled()
                ? "Thiếu tệp giọng nói. Hãy giải nén lại toàn bộ bản Desktop."
                : "Dùng âm thanh phòng kể cả tab nền và mic khi đang bật.", "muted"));
        var seconds = new Spinner<Integer>(6, 120, Math.clamp(p.getInt("seconds", 10), 6, 120));
        seconds.valueProperty().addListener((o,a,b) -> p.putInt("seconds", b));
        var gesture = option(p, "gestures", "Giơ tay khi giữ lòng bàn tay mở 1 giây", false);
        media.getChildren().addAll(new Separator(), Ui.label("Camera và cử chỉ", "settings-section-title"),
                option(p, "privacy", "Tắt camera khi không thấy mặt", false),
                Ui.field("Thời gian vắng mặt (giây)", seconds), gesture);
        if (room != null) {
            Button start = Ui.button("Mở camera chỉ để nhận cử chỉ", "secondary", () -> {
                d.close();
                room.startLocal();
            });
            start.disableProperty().bind(gesture.toggle.selectedProperty().not()
                    .or(room.video.cameraRequestedProperty()).or(room.video.cameraPendingProperty()));
            if (!room.video.gestureOnly() && !room.opening) media.getChildren().add(start);
            if (room.state.quietUntil > now()) fields.getChildren().add(Ui.button("Hiện lại câu hỏi", "secondary",
                    () -> { room.state.quietUntil = 0; d.close(); }));
        }
        Ui.meetingOptions(d, "Trợ lý thông minh", "assistant",
                columns(fields, media, manager.stage().getWidth() >= 800), 890);
        d.show();
    }

    static VBox columns(VBox notifications, VBox media, boolean wide) {
        for (var column : List.of(notifications, media)) {
            column.setMinWidth(0);
            column.getStyleClass().add("settings-room-options");
        }
        if (!wide) return Ui.column(12, notifications, media);
        var grid = new GridPane();
        grid.setHgap(14);
        for (var column : List.of(notifications, media)) {
            var constraint = new ColumnConstraints();
            constraint.setPercentWidth(50);
            grid.getColumnConstraints().add(constraint);
        }
        grid.addRow(0, notifications, media);
        return Ui.column(0, grid);
    }

    private static Ui.SwitchRow option(Preferences p, String key, String label, boolean enabled) {
        var row = new Ui.SwitchRow(label, p.getBoolean(key, enabled));
        row.toggle.setOnAction(e -> p.putBoolean(key, row.toggle.isSelected()));
        return row;
    }

    private static long now() { return System.nanoTime() / 1_000_000; }
    private boolean enabled(String key) { return prefs.getBoolean(key, true); }
    private void clearMention() { if (manager.tabSelected()) manager.clearMention(); }

    private java.util.function.Consumer<String> marker = label -> {};
    public void onMarker(java.util.function.Consumer<String> value) { marker = value; }

    public boolean chat(ChatMessage m) {
        if (closed || !state.receive(m, enabled("questions"))) return false;
        refreshQuestions();
        if (state.pending.containsKey(m.id())) marker.accept("Câu hỏi");
        return checkText(false, m.text(), m.id());
    }

    private boolean checkText(boolean own, String line, long id) {
        if (closed) return false;
        long time = now();
        String names = manager.user() + "," + manager.username() + "," + prefs.get("aliases", "");
        boolean mention = !own && enabled("names") &&
                (id == 0 ? Assistant.spokenName(line, names) : Assistant.named(line, names));
        if (enabled("share") && !video.screen().sharingNow() && !video.screen().requestedProperty().get()
                && (id == 0 ? Assistant.spokenShare(line, own) : Assistant.shareCue(line, own))
                && (lastShare == 0 || time - lastShare >= 30000)) {
            lastShare = time;
            manager.assistantNotice(manager.room().name(), "Chưa chia sẻ màn hình · Chọn nguồn", false, () -> {
                if (!closed && !video.screen().sharingNow() && !video.screen().requestedProperty().get()) share.run();
            });
        }
        if (!mention || lastName != 0 && time - lastName < 15000) return false;
        lastName = time;
        marker.accept("Gọi tên");
        manager.assistantNotice(manager.room().name(), "Có người gọi tên bạn", true, () -> {
            if (!closed && id > 0) jump.accept(id);
        });
        if (enabled("sound")) Sounds.play(Sounds.Kind.CHAT);
        return true;
    }

    public void remindSharing() {
        if (closed || !video.screen().sharingNow()
                || !enabled(manager.stage().isIconified() ? "minimize" : "switch")) return;
        manager.assistantNotice(manager.room().name(), "Vẫn đang chia sẻ · Bấm để xem hoặc dừng", false, () -> {
            if (closed || !video.screen().sharingNow()) return;
            var stop = new ButtonType("Dừng chia sẻ");
            var dialog = new Alert(Alert.AlertType.CONFIRMATION, "Bạn vẫn đang chia sẻ màn hình.", stop,
                    new ButtonType("Tiếp tục", ButtonBar.ButtonData.CANCEL_CLOSE));
            dialog.initOwner(manager.stage());
            Ui.style(dialog);
            if (dialog.showAndWait().orElse(null) == stop && !closed && video.screen().sharingNow())
                video.screen().stopShare();
        });
    }

    public void clearQuestions() { state.pending.clear(); refreshQuestions(); }
    private void refreshQuestions() {
        if (rows == null) return;
        rows.getChildren().clear();
        if (state.pending.isEmpty()) { list.close(); return; }
        for (var m : state.pending.values()) {
            var text = Ui.button(m.name() + "  ·  " + m.text(), "secondary", () -> {
                list.close();
                jump.accept(m.id());
            });
            text.setMaxWidth(410);
            text.setWrapText(true);
            var hide = new MenuButton("Không quan tâm");
            for (int minutes : new int[]{0, 5, 15, 30, -1}) {
                var item = new MenuItem(minutes == 0 ? "Chỉ câu này" : minutes < 0
                        ? "Đến khi rời phòng" : "Ẩn trong " + minutes + " phút");
                item.setOnAction(e -> {
                    state.pending.remove(m.id());
                    if (minutes != 0) {
                        state.quietUntil = minutes < 0 ? Long.MAX_VALUE : now() + minutes * 60000L;
                        list.close();
                    } else refreshQuestions();
                });
                hide.getItems().add(item);
            }
            rows.getChildren().addAll(text, Ui.row(8, Ui.button("Đã trả lời", "primary", () -> {
                state.pending.remove(m.id());
                refreshQuestions();
            }), hide));
        }
    }

    private void questions() {
        if (state.pending.isEmpty() || list != null) return;
        list = new Dialog<>();
        list.initOwner(manager.stage());
        list.setHeaderText("Câu hỏi trong phòng");
        rows = Ui.column(10);
        var scroll = Ui.scroll(rows);
        scroll.setPrefSize(440, 350);
        list.getDialogPane().setContent(scroll);
        list.getDialogPane().getButtonTypes().add(ButtonType.CLOSE);
        Ui.style(list);
        list.setOnHidden(e -> { list = null; rows = null; });
        refreshQuestions();
        list.show();
    }

    private void startLocal() {
        if (closed || !manager.tabSelected() || video.cameraRequestedProperty().get()) return;
        var yes = new ButtonType("Cho phép");
        var dialog = new Alert(Alert.AlertType.CONFIRMATION,
                "Mở camera trên máy để nhận cử chỉ? Hình ảnh không phát vào phòng.", yes, ButtonType.CANCEL);
        dialog.initOwner(manager.stage());
        Ui.style(dialog);
        if (dialog.showAndWait().orElse(null) != yes || closed || !manager.tabSelected()) return;
        opening = true;
        tick();
        video.startGestures().whenComplete((v,e) -> Platform.runLater(() -> {
            if (closed) return;
            if (opening && e != null) manager.notices().warning("Không mở được camera cử chỉ.");
            opening = false;
        }));
    }

    public void stopLocal() {
        opening = false;
        video.stopGestures();
    }
    public void manual() { state.manual(); }

    private void voice() {
        boolean mic = enabled("share"), remote = enabled("names") || mic;
        boolean on = prefs.getBoolean("voice", false) && remote;
        if (!on) failed = false;
        if (on && !failed && speech == null && LocalSpeech.installed()) {
            speech = new LocalSpeech((own, line) -> Platform.runLater(() -> {
                if (!closed && speech != null && prefs.getBoolean("voice", false)) checkText(own, line, 0);
            }), () -> Platform.runLater(() -> {
                if (!closed) {
                    failed = true;
                    manager.notices().warning("Không nạp được gói giọng nói. Chat vẫn hoạt động.");
                }
            }));
        }
        if ((!on || failed) && speech != null) { speech.close(); speech = null; }
        video.audio().assistant(speech, speech != null && speech.ready && remote, speech != null && speech.ready && mic);
    }

    private void tick() {
        if (closed) return;
        voice();
        int count = state.pending.size();
        questions.setVisible(enabled("questions") && count > 0 && now() >= state.quietUntil);
        if (questions.isVisible()) questions.setText("?  " + count);
        boolean gestures = prefs.getBoolean("gestures", false);
        boolean privacy = prefs.getBoolean("privacy", false);
        if (!gestures && (video.gestureOnly() || opening)) stopLocal();
        local.setVisible(video.gestureOnly() || opening);
        var effects = video.effects();
        effects.checkPalm = gestures;
        effects.checkFace = privacy;
        var frame = effects.observation;
        long time = now();
        if (!(privacy || gestures) || !(video.gestureOnly() || video.publishingProperty().get())) {
            state.reset();
            started = 0;
            unavailable = false;
            countdown.setVisible(false);
            return;
        }
        if (started == 0) started = time;
        if (frame == null || time - frame.time() > 1000) {
            countdown.setVisible(false);
            if (!unavailable && time - (frame == null ? started : frame.time()) > 6000) {
                unavailable = true;
                manager.notices().warning("Chưa nhận được kết quả nhận diện camera.");
                if (video.gestureOnly()) stopLocal();
            }
            return;
        }
        unavailable = false;
        if (handPending) return;
        int seconds = prefs.getInt("seconds", 10);
        var session = manager.sfuSession();
        if (session == null) return;
        boolean up = session.interaction().hands().contains(session.selfParticipantId());
        var action = state.update(frame, privacy, seconds, gestures, up);
        int left = privacy ? state.countdown(time, seconds) : 0;
        countdown.setVisible(left > 0);
        if (left > 0) countdown.setText("Tắt sau " + left + "s · Giữ camera");
        if (action == Assistant.Action.STOP) {
            video.privacyStop().whenComplete((v,e) -> Platform.runLater(() -> {
                if (!closed) manager.notices().warning(e == null ? "Đã tắt camera khi bạn vắng mặt." : "Hãy kiểm tra lại camera.");
            }));
        } else if (action != Assistant.Action.NONE) {
            handPending = true;
            session.setHand(action == Assistant.Action.RAISE).whenComplete((v,e) -> Platform.runLater(() -> {
                handPending = false;
                if (e != null) state.manual();
            }));
        }
    }

    @Override public void close() {
        closed = true;
        timer.stop();
        manager.stage().iconifiedProperty().removeListener(minimized);
        if (list != null) list.close();
        video.effects().checkPalm = video.effects().checkFace = false;
        stopLocal();
        video.audio().assistant(null, false, false);
        if (speech != null) speech.close();
    }
}
