package client.UI.components;

import client.UI.SceneManager;
import client.assistant.Assistant;
import client.catchup.OpusReplay;
import client.media.AdaptiveVideoPolicy;
import client.meeting.MeetingSession;
import com.google.gson.JsonObject;
import javafx.animation.*;
import javafx.application.Platform;
import javafx.beans.value.ChangeListener;
import javafx.geometry.*;
import javafx.scene.control.*;
import javafx.scene.layout.*;
import javafx.util.Duration;
import java.util.*;
import java.util.prefs.Preferences;
import static client.catchup.CatchUpBuffer.now;

/** FX-thread owner. Only policy is shared with the room, never playback history. */
public final class CatchUpBar extends VBox implements AutoCloseable {
    private static final Set<CatchUpBar> rooms = new LinkedHashSet<>();
    private static long checkLoad, congestedUntil, previousCpu, previousTime;
    private static int highSamples;
    private final SceneManager manager;
    private final MeetingSession session;
    private final Preferences prefs;
    private final Timeline clock = new Timeline(new KeyFrame(Duration.millis(250), e -> update()));
    private final ChangeListener<JsonObject> policy = (o,b,value) -> permission(value);
    private final Label status = Ui.label("", "meeting-time");
    private final Button start = Ui.button("Nghe bù", "primary", this::listen);
    private final Button live = Ui.button("Trực tiếp", "secondary", this::goLive);
    private final Button pause = Ui.button("Tạm dừng", "secondary", this::togglePlayback);
    private final MenuButton marks = new MenuButton("Dấu mốc");
    private final Slider seek = new Slider(), volume = new Slider(0,1,.9);
    private final ComboBox<Double> rate = new ComboBox<>();
    private final CheckBox trim = new CheckBox("Rút ngắn im lặng");
    private final FlowPane tools = new FlowPane(6,4);
    private final HBox position = new HBox(8);
    private boolean enabled, closed, foreground = true, manual, priority, blocked, capturing,
            returning, listening, disconnected, syncing, warned, automatic, waitingMic;
    private long epoch = -1, missed = -1, authorization;
    private OpusReplay replay;
    private Dialog<Void> settings;
    private ToggleButton grant;
    private Button record;
    private ToggleButton auto, prefer;

    public CatchUpBar(SceneManager manager) {
        this.manager = manager;
        session = manager.sfuSession();
        prefs = Assistant.settings(manager.authenticatedUser().id());
        automatic = prefs.getBoolean("catchUpAuto", false);
        getStyleClass().add("recording-state-card");
        setSpacing(5);
        setPadding(new Insets(6,12,6,12));
        setAlignment(Pos.CENTER);
        managedProperty().bind(visibleProperty());
        setVisible(false);
        rate.getItems().addAll(1d,1.25,1.5,2d,2.5,3d);
        rate.setValue(1.5);
        rate.setAccessibleText("Tốc độ phát");
        rate.setOnAction(e -> restart());
        trim.setSelected(prefs.getBoolean("catchUpTrim",false));
        trim.setOnAction(e -> { prefs.putBoolean("catchUpTrim",trim.isSelected()); restart(); });
        volume.setPrefWidth(85);
        volume.setAccessibleText("Âm lượng nghe bù");
        volume.valueProperty().addListener((o,b,v) -> { if (replay != null) replay.volume = v.doubleValue(); });
        marks.setOnShowing(e -> refreshMarks());
        seek.setAccessibleText("Vị trí nghe bù");
        seek.setOnMouseReleased(e -> seek((long)seek.getValue()));
        seek.setOnKeyReleased(e -> seek((long)seek.getValue()));
        HBox.setHgrow(seek,Priority.ALWAYS);
        position.setAlignment(Pos.CENTER);
        position.getChildren().addAll(seek,marks);
        tools.setAlignment(Pos.CENTER);
        tools.getChildren().addAll(Ui.button("−10s","secondary",() -> seek(replay.cursor-10000)),pause,
                Ui.button("+10s","secondary",() -> seek(replay.cursor+10000)),rate,
                Ui.label("Loa","muted"),volume,trim);
        var row = new FlowPane(8,4,status,start,live, Ui.button("Nghe bù…","secondary",this::settings));
        row.setAlignment(Pos.CENTER);
        getChildren().addAll(row,position,tools);
        rooms.add(this);
        session.recordingProperty().addListener(policy);
        permission(session.recordingProperty().get());
        clock.setCycleCount(Animation.INDEFINITE);
        clock.play();
    }

    private void permission(JsonObject state) {
        boolean next = state.has("catchUp") && state.get("catchUp").getAsBoolean();
        long revision = state.has("catchUpEpoch") ? state.get("catchUpEpoch").getAsLong() : 0;
        next = next && (revision & 1) != 0;
        if (revision != epoch || enabled != next) {
            if (enabled || replay != null) reset();
            epoch = revision;
            enabled = next;
            if (enabled && !foreground && automatic) missed = now();
            if (foreground) manager.notices().success("Nghe bù", enabled
                    ? "Phòng cho phép lưu tạm 10 phút âm thanh trên máy cá nhân."
                    : "Đã tắt quyền nghe bù và xóa âm thanh tạm.");
        }
        update();
    }

    public void settings() {
        if (closed || settings != null) return;
        settings = new Dialog<>();
        settings.initOwner(manager.stage());
        var grantRow = new Ui.SwitchRow("Cho phép nghe bù trong phòng này", enabled);
        grant = grantRow.toggle;
        grant.setOnAction(e -> {
            var body = new JsonObject();
            body.addProperty("allowed",grant.isSelected());
            grant.setSelected(enabled);
            session.recordingRequest("RECORDING_CATCHUP",body).exceptionally(failure -> {
                Platform.runLater(() -> { if (!closed) manager.notices().warning("Không đổi được quyền nghe bù."); });
                return null;
            });
        });
        var autoRow = new Ui.SwitchRow("Tự động khi chuyển phòng", automatic);
        auto = autoRow.toggle;
        auto.setOnAction(e -> {
            automatic = auto.isSelected();
            prefs.putBoolean("catchUpAuto",automatic);
            update();
        });
        var preferRow = new Ui.SwitchRow("Ưu tiên phòng này khi quá tải", priority);
        prefer = preferRow.toggle;
        prefer.setOnAction(e -> {
            if (prefer.isSelected()) for (var other : rooms) other.priority = false;
            priority = prefer.isSelected();
            update();
        });
        record = Ui.button("", "primary", () -> {
            manual = !manual;
            if (manual && !capturing) missed = now();
            if (!manual && (listening || returning)) goLive();
            update();
        });
        var saved = Ui.button("Nghe 10 phút gần nhất", "secondary", () -> {
            settings.close();
            missed = -1;
            listen();
        });
        saved.disableProperty().bind(start.disableProperty());
        var privacy = Ui.label("Âm thanh của người khác và âm thanh chia sẻ chỉ lưu trong RAM trên máy này. "
                + "Phần quá 10 phút sẽ bị ghi đè. Rời phòng hoặc thu hồi quyền sẽ xóa dữ liệu.", "muted");
        privacy.setWrapText(true);
        privacy.setMinWidth(0);
        var permissions = Ui.column(8, grantRow, privacy);
        permissions.getStyleClass().add("settings-room-options");
        var clear = Ui.button("Xóa âm thanh tạm", "secondary", this::reset);
        var actions = new FlowPane(8, 8, record, saved, clear);
        var content = Ui.column(12, permissions, autoRow, preferRow, new Separator(), actions);
        Ui.meetingOptions(settings, "Nghe bù cuộc họp", "volume", content);
        settings.setOnHidden(e -> settings = null);
        update();
        settings.show();
    }

    public void focus(boolean active) {
        if (closed) return;
        if (!active) {
            if (!listening) missed = now();
            else if (replay != null) missed = replay.cursor;
            if (replay != null) replay.pause();
            listening = returning = false;
        } else if (enabled && missed >= 0 && replay != null && (manual || automatic || replay.buffer.end() > missed)) {
            returning = true;
        }
        foreground = active;
        update();
    }

    public void connection(boolean lost) {
        if (closed || disconnected == lost) return;
        disconnected = lost;
        long id = ++authorization;
        if (lost) {
            if (capturing) marker("Mất kết nối");
            if (listening) { missed = replay.cursor; returning = true; replay.pause(); listening = false; }
            syncing = true;
        } else {
            session.recordingRequest("RECORDING_SYNC",new JsonObject()).whenComplete((v,e) ->
                Platform.runLater(() -> {
                    if (id != authorization || closed) return;
                    syncing = false;
                    if (e != null) {
                        reset();
                        enabled = false;
                        manager.notices().warning("Không xác minh được quyền nghe bù.");
                    }
                    update();
                }));
        }
        update();
    }

    public void marker(String label) {
        if (capturing && replay != null && enabled) replay.buffer.mark(now(),label);
    }

    private interface Power extends com.sun.jna.win32.StdCallLibrary {
        int GetSystemPowerStatus(byte[] status);
    }
    private static Power power;
    private static boolean powerUnavailable;
    private static boolean savingBattery() {
        if (powerUnavailable || !com.sun.jna.Platform.isWindows()) return false;
        try {
            if (power == null) power = com.sun.jna.Native.load("kernel32", Power.class);
            byte[] status = new byte[12]; // SYSTEM_POWER_STATUS
            return power.GetSystemPowerStatus(status) != 0 && status[0] == 0
                    && (status[3] == 1 || Byte.toUnsignedInt(status[2]) <= 15);
        } catch (RuntimeException | LinkageError unavailable) {
            powerUnavailable = true;
            return false;
        }
    }
    private boolean overloaded(long time) {
        if (time >= checkLoad) {
            checkLoad = time + 2000;
            long cpu = ProcessHandle.current().info().totalCpuDuration().orElse(java.time.Duration.ZERO).toMillis();
            double load = previousTime == 0 ? 0 : (double)(cpu-previousCpu) /
                    ((time-previousTime)*Runtime.getRuntime().availableProcessors());
            previousCpu = cpu;
            previousTime = time;
            highSamples = load > .9 ? highSamples+1 : 0;
            if (highSamples >= 2 || savingBattery() || rooms.stream().anyMatch(r -> r.foreground &&
                    r.session.video().qualityProperty().get() == AdaptiveVideoPolicy.Profile.VOICE_PRIORITY))
                congestedUntil = time + 10000;
        }
        return !foreground && !priority && time < congestedUntil;
    }

    private long replayId;
    private void update() {
        if (closed) return;
        long time = now();
        if (replay != null) replay.buffer.expire(time);
        boolean allowed = enabled && !disconnected && !syncing && session.recordingConnected();
        boolean wanted = manual || listening || returning || (!foreground && automatic);
        boolean suspended = allowed && wanted && overloaded(time);
        if (suspended && !blocked) marker("Tạm dừng do quá tải");
        blocked = suspended;
        boolean next = allowed && wanted && !blocked;
        if (next && replay == null) {
            long id = ++replayId;
            var current = new OpusReplay(failure -> Platform.runLater(() -> {
                if (!closed && replay != null && replayId == id) {
                    reset();
                    automatic = false;
                    manager.notices().warning(failure);
                }
            }));
            replay = current;
            current.volume = volume.getValue();
        }
        if (next != capturing) {
            capturing = next;
            replay.capturing(next);
        }
        route();
        long first = replay == null ? -1 : replay.buffer.first();
        long end = replay == null ? -1 : replay.buffer.end();
        if (listening && replay.caughtUp) {
            if (end - replay.cursor > 1200 && replay.cursor > first) play(replay.cursor);
            else { goLive(); return; }
        }
        if (listening && first < 0) { goLive(); return; }
        long cursor = listening ? replay.cursor : missed < 0 ? first : missed;
        if (first >= 0 && cursor >= 0 && first > cursor + 1000) {
            if (listening) seek(first);
            missed = cursor = first;
            warned = true;
        }
        if (first >= 0 && cursor >= 0 && time-cursor >= 570000) warned = true;
        boolean available = allowed && first >= 0;
        start.setDisable(!available || waitingMic);
        if (settings != null) {
            grant.setDisable(!session.isHost() || disconnected || syncing);
            grant.setSelected(enabled);
            auto.setDisable(!allowed && !automatic);
            prefer.setDisable(!allowed);
            prefer.setSelected(priority);
            record.setDisable(!allowed);
            record.setText(manual ? "Dừng lưu tạm" : "Bắt đầu lưu tạm");
        }
        setVisible(foreground && allowed && (manual || returning || listening));
        if (!isVisible()) return;
        long delta = Math.max(0,end-Math.max(first,cursor));
        status.setText((warned ? "Chỉ giữ 10 phút · " : "") +
                (listening ? "Chậm " + duration(delta) : returning ? "Đã bỏ lỡ " + duration(delta)
                        : "Đang lưu tạm · " + duration(end-first)));
        show(start,!listening);
        show(live,returning || listening);
        show(position,listening);
        show(tools,listening);
        if (listening) {
            pause.setText(replay.playing() ? "Tạm dừng" : "Tiếp tục");
            if (!seek.isPressed() && !seek.isValueChanging()) {
                seek.setMax(end);
                seek.setMin(first);
                seek.setValue(Math.max(first,cursor));
            }
            marks.setText("Dấu mốc ("+replay.buffer.marks().size()+")");
        }
    }

    private void route() {
        var tap = capturing ? replay : null;
        session.video().audio().catchUp(tap,listening);
        session.video().screen().catchUp(tap,listening);
    }
    private static void show(javafx.scene.Node n, boolean value) {
        n.setVisible(value);
        n.setManaged(value);
    }
    private static String duration(long ms) {
        return "%02d:%02d".formatted(Math.max(0,ms)/60000,Math.max(0,ms)/1000%60);
    }
    private void refreshMarks() {
        marks.getItems().clear();
        if (replay == null) return;
        long first = replay.buffer.first();
        for (var m : replay.buffer.marks()) {
            var item = new MenuItem(duration(m.time()-first)+" · "+m.label());
            item.setOnAction(e -> { if (listening) seek(m.time()-10000); });
            marks.getItems().add(item);
        }
    }
    private boolean confirm(String text, String accept) {
        var yes = new ButtonType(accept);
        var alert = new Alert(Alert.AlertType.CONFIRMATION,text,yes,ButtonType.CANCEL);
        alert.initOwner(manager.stage());
        Ui.style(alert);
        return alert.showAndWait().orElse(null) == yes;
    }
    public boolean beforeMic() {
        if (!listening) return !waitingMic;
        if (!confirm("Bạn đang nghe bù. Chuyển sang trực tiếp và bật mic?", "Chuyển và bật mic")) return false;
        goLive();
        return !closed && foreground && !disconnected;
    }
    private void listen() {
        if (replay == null || listening || !enabled || waitingMic) return;
        var audio = session.video().audio();
        if (audio.pendingProperty().get()) return;
        if (audio.requestedProperty().get() && !confirm("Tắt mic để nghe bù?", "Tắt mic và nghe")) return;
        if (closed || !foreground || replay == null) return;
        var owner = replay;
        waitingMic = true;
        audio.muteForReplay().whenComplete((v,e) -> Platform.runLater(() -> {
            waitingMic = false;
            if (closed || owner != replay || !enabled || !foreground || disconnected || syncing ||
                    owner.buffer.first()<0 || audio.requestedProperty().get() || e != null) return;
            listening = true;
            returning = false;
            route();
            play(Math.max(owner.buffer.first(),missed));
            update();
        }));
    }
    private void play(long time) {
        replay.play(time,rate.getValue(),trim.isSelected(),session.video().audio().notificationSpeakerName());
    }
    private void restart() { if (listening && replay.playing()) play(replay.cursor); }
    private void togglePlayback() {
        if (!listening) return;
        if (replay.playing()) replay.pause(); else play(replay.cursor);
        update();
    }
    private void seek(long time) {
        if (!listening) return;
        if (time >= replay.buffer.end()) { goLive(); return; }
        replay.cursor = Math.max(replay.buffer.first(),time);
        restart();
    }
    private void goLive() {
        if (replay != null) replay.pause();
        listening = returning = warned = false;
        missed = -1;
        update();
    }
    private void reset() {
        manual = returning = listening = capturing = blocked = warned = false;
        missed = -1;
        if (replay != null) replay.close();
        replay = null;
        route();
        setVisible(false);
    }
    @Override public void close() {
        closed = true;
        clock.stop();
        session.recordingProperty().removeListener(policy);
        if (settings != null) settings.close();
        rooms.remove(this);
        reset();
    }
}
