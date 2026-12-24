package client.UI.components;

import client.UI.SceneManager;
import client.media.*;
import client.meeting.*;
import com.google.gson.JsonObject;
import javafx.animation.*;
import javafx.application.Platform;
import javafx.geometry.*;
import javafx.scene.*;
import javafx.scene.control.*;
import javafx.scene.input.KeyCode;
import javafx.scene.layout.*;
import javafx.scene.paint.Color;
import javafx.stage.*;
import javafx.util.Duration;
import java.util.*;
import java.util.function.Supplier;

/** An unowned drawing surface owns its controls, keeping tools above the surface during a stroke. */
public final class FloatingShareControls implements AutoCloseable {
    private final Stage overlay = new Stage(StageStyle.TRANSPARENT);
    private final Stage toolbar = new Stage(StageStyle.TRANSPARENT);
    private final ScreenAnnotationOverlay annotations;
    private final ScreenCallController controller;
    private final MeetingSession session;
    private final Supplier<ScreenVideoInput.Choice> source;
    private final Timeline follow;
    private final Label status = Ui.label("", "share-status"), badge = Ui.label("1", "share-source-number");
    private final ToggleButton audio = ShareUi.toggle("volume", "Âm thanh"), draw = ShareUi.toggle("pen", "Vẽ");
    private final VBox shell;
    private final Node tools;
    private final ShareSourceMenu sourceMenu;
    private final Button change;
    private final javafx.beans.value.ChangeListener<Boolean> audioListener, pauseListener;
    private long overlayHandle;
    private boolean closed, nativeUnavailable, applyingMode, suspended, sourceAvailable;
    private String audioError = "", sourceError = "";
    private boolean changingSource;

    public FloatingShareControls(MeetingSession session, Runnable stop, Runnable showMeeting) {
        this(session, session.video().screen(), stop, showMeeting);
    }
    public FloatingShareControls(ScreenCallController controller, Runnable stop, Runnable showMeeting) {
        this(null, controller, controller::selectedSource, stop, showMeeting);
    }
    public FloatingShareControls(MeetingSession session, ScreenCallController controller, Runnable stop, Runnable showMeeting) {
        this(session, controller, controller::selectedSource, stop, showMeeting);
    }
    public FloatingShareControls(MeetingSession session, ScreenCallController controller, Supplier<ScreenVideoInput.Choice> source,
            Runnable stop, Runnable showMeeting) {
        this.session = session; this.controller = controller; this.source = source;
        overlay.setTitle("MiniMeeting-annotation-" + UUID.randomUUID()); overlay.setAlwaysOnTop(true);
        // Owned controls stay above the drawing window. Their owner is independent of the meeting.
        if (session != null) toolbar.initOwner(overlay);
        toolbar.setTitle("Điều khiển chia sẻ MiniMeeting");
        toolbar.setAlwaysOnTop(true); toolbar.setResizable(false);
        annotations = session == null ? null : new ScreenAnnotationOverlay(session, null, true);
        if (annotations != null) annotations.detachControls();
        tools = annotations == null ? new Region() : annotations.drawingTools(() -> setDrawing(false));
        tools.setVisible(false); tools.setManaged(false);
        var grip = Ui.label("⠿", "share-grip"); grip.setTooltip(new Tooltip("Kéo để di chuyển thanh điều khiển"));
        ShareUi.draggable(grip, toolbar);
        sourceMenu = new ShareSourceMenu(controller::choices, source, this::changeSource);
        change = ShareUi.button("screen", "Đổi nguồn ▾", this::showSources);
        change.setContextMenu(sourceMenu);
        change.getStyleClass().add("share-source-button"); change.setGraphic(ShareUi.row(badge, ShareUi.icon("screen")));
        change.setId("share-change-source");
        audio.getStyleClass().add("share-audio"); audio.setId("share-toggle-audio");
        audio.setSelected(controller.systemAudioEnabledProperty().get()); audio.setDisable(!controller.systemAudioSupported());
        audioListener = (o, a, b) -> { audio.setSelected(b); audio.setText(b ? "Âm thanh ✓" : "Âm thanh"); };
        controller.systemAudioEnabledProperty().addListener(audioListener);
        audio.setOnAction(e -> controller.setSystemAudioEnabled(audio.isSelected()).whenComplete((r, failure) -> Platform.runLater(() -> {
            if (closed) return;
            audioError = failure == null ? "" : "Không bật được âm thanh của nguồn đã chọn."; updateStatus();
        })));
        draw.getStyleClass().add("share-draw"); draw.setId("share-toggle-drawing");
        draw.setOnAction(e -> setDrawing(draw.isSelected()));
        draw.setVisible(annotations != null); draw.setManaged(annotations != null);
        var operations = ShareUi.button("tune", "Thao tác", () -> {}); operations.setId("share-operations");
        operations.setOnAction(e -> {
            setDrawing(false);
            sourceMenu.hide();
            var menu = operationMenu(stop, showMeeting); operations.setContextMenu(menu);
            menu.show(operations, Side.BOTTOM, 0, 8);
        });
        var finish = ShareUi.button("stop", "Dừng chia sẻ", stop); finish.getStyleClass().add("share-stop"); finish.setId("share-stop");
        var main = annotations == null
                ? ShareUi.row(grip, change, ShareUi.divider(), audio, operations, ShareUi.divider(), finish)
                : ShareUi.row(grip, change, ShareUi.divider(), audio, draw, operations, ShareUi.divider(), finish);
        main.getStyleClass().add("share-bar"); main.setId("share-main-controls");
        status.visibleProperty().bind(status.textProperty().isNotEmpty()); status.managedProperty().bind(status.visibleProperty());
        shell = new VBox(8, main, tools, status); shell.getStyleClass().add("share-shell");
        var scene = new Scene(shell, Color.TRANSPARENT); ShareUi.style(scene); toolbar.setScene(scene);
        if (annotations != null) {
            var transparent = new Scene(annotations, 1, 1, Color.TRANSPARENT);
            transparent.getStylesheets().add(ShareUi.class.getResource("/styles/app.css").toExternalForm());
            annotations.setStyle("-fx-background-color: transparent;"); overlay.setScene(transparent);
            transparent.addEventFilter(javafx.scene.input.KeyEvent.KEY_PRESSED, e -> { if (e.getCode() == KeyCode.ESCAPE) setDrawing(false); });
            annotations.drawingProperty().addListener((o, a, b) -> {
                draw.setSelected(b); tools.setVisible(b); tools.setManaged(b);
                Platform.runLater(() -> { if (!closed && !applyingMode) applyInputMode(); fit(); });
            });
            annotations.errorProperty().addListener((o, a, b) -> updateStatus());
        }
        scene.addEventFilter(javafx.scene.input.KeyEvent.KEY_PRESSED, e -> {
            if (e.getCode() == KeyCode.ESCAPE) { sourceMenu.hide(); setDrawing(false); }
        });
        pauseListener = (o, a, b) -> { if (b) setDrawing(false); updateStatus(); };
        controller.sharingPausedProperty().addListener(pauseListener);
        status.textProperty().addListener((o, a, b) -> Platform.runLater(this::fit));
        toolbar.setOnCloseRequest(e -> { e.consume(); collapse(stop); });
        follow = new Timeline(new KeyFrame(Duration.millis(250), e -> followSource())); follow.setCycleCount(Animation.INDEFINITE);
    }

    private void showSources() {
        if (closed || changingSource) return;
        setDrawing(false); sourceMenu.toggle(change);
    }

    private void changeSource(ScreenVideoInput.Choice choice) {
        if (closed || changingSource) return;
        setDrawing(false);
        changingSource = true; change.setDisable(true); sourceError = ""; updateStatus();
        controller.changeSource(choice).whenComplete((r, failure) -> Platform.runLater(() -> {
            if (closed) return;
            changingSource = false; change.setDisable(false);
            sourceError = failure == null ? "" : ShareSourceMenu.sameSource(choice, source.get())
                    ? "Đã đổi nguồn nhưng chưa chuyển được âm thanh. Hãy thử bật lại Âm thanh."
                    : CameraErrors.screenMessage(failure);
            followSource(); updateStatus();
        }));
    }

    private java.util.function.Consumer<Window> scanAction;

    public void setScanAction(java.util.function.Consumer<Window> action) { scanAction = action; }

    private ContextMenu operationMenu(Runnable stop, Runnable showMeeting) {
        var menu = new ContextMenu(); menu.getStyleClass().add("share-menu");
        var pause = new MenuItem(controller.sharingPausedProperty().get() ? "Tiếp tục chia sẻ" : "Tạm dừng chia sẻ", ShareUi.icon("pause"));
        pause.setOnAction(e -> {
            setDrawing(false);
            controller.setSharingPaused(!controller.sharingPausedProperty().get()).whenComplete((r, failure) -> Platform.runLater(() -> {
                if (!closed && failure != null) status.setText(SceneManager.connectionError(failure));
            }));
        });
        var everyone = new CheckMenuItem("Cho phép mọi người vẽ");
        everyone.setSelected(session != null && session.interaction().wbOpen());
        everyone.setDisable(session == null || !session.isHost());
        everyone.setOnAction(e -> {
            var body = new JsonObject(); body.addProperty("open", everyone.isSelected());
            session.interact("WB_PERMISSION", body).whenComplete((r, failure) -> Platform.runLater(() -> {
                if (!closed && failure != null) status.setText(SceneManager.connectionError(failure));
            }));
        });
        var hide = new MenuItem("Ẩn thanh điều khiển", ShareUi.icon("eye")); hide.setOnAction(e -> collapse(stop));
        var settings = new MenuItem("Cài đặt âm thanh & nguồn", ShareUi.icon("tune")); settings.setOnAction(e -> Platform.runLater(this::showSources));
        var meeting = new MenuItem("Về cuộc họp", ShareUi.icon("meeting")); meeting.setOnAction(e -> showMeeting.run());
        var finish = new MenuItem("Dừng chia sẻ", ShareUi.icon("stop")); finish.getStyleClass().add("share-danger"); finish.setOnAction(e -> stop.run());
        menu.getItems().add(pause);
        if (scanAction != null) {
            var scan = new MenuItem("Quét nội dung", IconButton.icon("scan"));
            scan.setDisable(controller.sharingPausedProperty().get());
            scan.setOnAction(e -> scanAction.accept(toolbar));
            menu.getItems().add(scan);
        }
        if (session != null) menu.getItems().add(everyone);
        menu.getItems().addAll(hide, settings, meeting, new SeparatorMenuItem(), finish);
        return menu;
    }

    private void collapse(Runnable stop) {
        sourceMenu.hide(); setDrawing(false);
        var restore = ShareUi.button("screen", "Hiện điều khiển", () -> { toolbar.getScene().setRoot(shell); fit(); });
        restore.setId("share-restore");
        var finish = ShareUi.button("stop", "", stop); finish.getStyleClass().addAll("share-stop", "share-icon-only");
        var mini = ShareUi.row(restore, finish); mini.getStyleClass().addAll("share-root", "share-bar", "room-theme");
        client.UI.ThemeManager.attach(mini);
        toolbar.getScene().setRoot(mini); fit();
    }
    public void setDrawing(boolean value) {
        if (closed || annotations == null) return;
        if (value && (changingSource || controller.sharingPausedProperty().get() || nativeUnavailable || !sourceAvailable || !annotations.canAnnotate())) { draw.setSelected(false); return; }
        annotations.drawing(value); applyInputMode(); fit();
    }
    private void applyInputMode() {
        if (applyingMode || closed || overlayHandle == 0) return;
        applyingMode = true;
        try {
            if (!WindowsDesktop.clickThrough(overlayHandle, !annotations.drawing())) {
                annotations.drawing(false); nativeUnavailable = true;
                overlay.setWidth(1); overlay.setHeight(1);
                status.setText("Lớp vẽ ngoài cửa sổ chưa khả dụng. Có thể chú thích trong cuộc họp.");
            }
        } finally { applyingMode = false; }
    }
    private void fit() { if (!closed && toolbar.isShowing()) toolbar.sizeToScene(); }
    private void updateStatus() {
        if (closed) return;
        status.setText(changingSource ? "Đang chuyển nguồn chia sẻ…" : !sourceError.isEmpty() ? sourceError
                : !audioError.isEmpty() ? audioError : annotations != null && !annotations.errorProperty().get().isEmpty() ? annotations.errorProperty().get()
                : controller.sharingPausedProperty().get() ? "Đã tạm dừng · Người xem giữ khung hình cuối."
                : source.get() != null && !sourceAvailable ? "Nguồn đã thu nhỏ hoặc chưa sẵn sàng. Hãy mở nguồn để vẽ." : "");
    }
    public void show() {
        if (closed) return;
        suspended = false;
        if (annotations != null && !overlay.isShowing()) {
            overlay.setWidth(1); overlay.setHeight(1); overlay.show();
            overlayHandle = WindowsDesktop.ownWindow(overlay.getTitle());
            nativeUnavailable = !WindowsDesktop.excludeFromCapture(overlayHandle)
                    || !WindowsDesktop.clickThrough(overlayHandle, true);
        }
        boolean first = !toolbar.isShowing(); toolbar.show();
        WindowsDesktop.excludeFromCapture(WindowsDesktop.ownWindow(toolbar.getTitle()));
        if (first) {
            var screen = Screen.getPrimary().getVisualBounds();
            toolbar.setX(screen.getMinX()+(screen.getWidth()-toolbar.getWidth())/2); toolbar.setY(screen.getMinY()+18);
        }
        followSource(); follow.play();
    }
    private void followSource() {
        if (closed || suspended) return;
        var choice = source.get();
        if (choice != null) {
            badge.setText(choice.window() ? "▣" : choice.id() >= 0 && choice.id() < 16 ? Long.toString(choice.id()+1) : "•");
            change.setTooltip(new Tooltip("Đang chia sẻ: " + choice.title()));
            audio.setTooltip(new Tooltip(choice.window() ? "Âm thanh của ứng dụng đã chọn" : "Âm thanh các ứng dụng, trừ MiniMeeting"));
        }
        if (nativeUnavailable) { draw.setDisable(true); status.setText("Lớp vẽ desktop chưa khả dụng. Có thể dùng chú thích trong cuộc họp."); return; }
        var bounds = WindowsDesktop.sourceBounds(choice);
        boolean available = bounds.isPresent();
        boolean changed = sourceAvailable != available; sourceAvailable = available;
        if (changed) updateStatus();
        if (annotations == null) return;
        draw.setDisable(!available || !annotations.canAnnotate() || changingSource || controller.sharingPausedProperty().get());
        if (bounds.isEmpty()) {
            if (annotations.drawing()) setDrawing(false);
            // Hiding the owner would also hide its tools; leave a transparent, noninteractive peer alive.
            overlay.setWidth(1); overlay.setHeight(1); return;
        }
        var r = bounds.orElseThrow(); overlay.setX(r.getMinX()); overlay.setY(r.getMinY()); overlay.setWidth(r.getWidth()); overlay.setHeight(r.getHeight());
    }
    public void suspend() { suspended = true; follow.pause(); sourceMenu.hide(); setDrawing(false); toolbar.hide(); overlay.setWidth(1); overlay.setHeight(1); }
    @Override public void close() {
        if (closed) return;
        closed = true; follow.stop(); sourceMenu.close();
        if (annotations != null) annotations.close();
        controller.systemAudioEnabledProperty().removeListener(audioListener); controller.sharingPausedProperty().removeListener(pauseListener);
        toolbar.setOnCloseRequest(null); toolbar.close(); overlay.close();
    }
}
