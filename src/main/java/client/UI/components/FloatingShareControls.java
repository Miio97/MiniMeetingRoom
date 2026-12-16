package client.UI.components;

import client.UI.SceneManager;
import client.media.*;
import client.meeting.*;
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
import java.util.function.Supplier;

/** Compact sharing controls remain available when the meeting window is minimized. */
public final class FloatingShareControls implements AutoCloseable {
    private final Stage toolbar = new Stage(StageStyle.TRANSPARENT);
    private final ScreenCallController controller;
    private final Supplier<ScreenVideoInput.Choice> source;
    private final Timeline follow;
    private final Label status = Ui.label("", "share-status"), badge = Ui.label("1", "share-source-number");
    private final ToggleButton audio = ShareUi.toggle("volume", "Âm thanh");
    private final VBox shell;
    private final ShareSourceMenu sourceMenu;
    private final Button change;
    private final javafx.beans.value.ChangeListener<Boolean> audioListener, pauseListener;
    private boolean closed, suspended, sourceAvailable;
    private String audioError = "", sourceError = "";
    private boolean changingSource;

    public FloatingShareControls(MeetingSession session, Runnable stop, Runnable showMeeting) {
        this(session.video().screen(), stop, showMeeting);
    }

    public FloatingShareControls(ScreenCallController controller, Runnable stop, Runnable showMeeting) {
        this.controller = controller;
        this.source = controller::selectedSource;
        toolbar.setTitle("Điều khiển chia sẻ MiniMeeting");
        toolbar.setAlwaysOnTop(true);
        toolbar.setResizable(false);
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
        var operations = ShareUi.button("tune", "Thao tác", () -> {}); operations.setId("share-operations");
        operations.setOnAction(e -> {
            sourceMenu.hide();
            var menu = operationMenu(stop, showMeeting); operations.setContextMenu(menu);
            menu.show(operations, Side.BOTTOM, 0, 8);
        });
        var finish = ShareUi.button("stop", "Dừng chia sẻ", stop); finish.getStyleClass().add("share-stop"); finish.setId("share-stop");
        var main = ShareUi.row(grip, change, ShareUi.divider(), audio, operations, ShareUi.divider(), finish);
        main.getStyleClass().add("share-bar"); main.setId("share-main-controls");
        status.visibleProperty().bind(status.textProperty().isNotEmpty()); status.managedProperty().bind(status.visibleProperty());
        shell = new VBox(8, main, status); shell.getStyleClass().add("share-shell");
        var scene = new Scene(shell, Color.TRANSPARENT); ShareUi.style(scene); toolbar.setScene(scene);
        scene.addEventFilter(javafx.scene.input.KeyEvent.KEY_PRESSED, e -> {
            if (e.getCode() == KeyCode.ESCAPE) sourceMenu.hide();
        });
        pauseListener = (o, a, b) -> updateStatus();
        controller.sharingPausedProperty().addListener(pauseListener);
        status.textProperty().addListener((o, a, b) -> Platform.runLater(this::fit));
        toolbar.setOnCloseRequest(e -> { e.consume(); collapse(stop); });
        follow = new Timeline(new KeyFrame(Duration.millis(250), e -> followSource())); follow.setCycleCount(Animation.INDEFINITE);
    }

    private void showSources() {
        if (closed || changingSource) return;
        sourceMenu.toggle(change);
    }

    private void changeSource(ScreenVideoInput.Choice choice) {
        if (closed || changingSource) return;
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

    private ContextMenu operationMenu(Runnable stop, Runnable showMeeting) {
        var menu = new ContextMenu(); menu.getStyleClass().add("share-menu");
        var pause = new MenuItem(controller.sharingPausedProperty().get() ? "Tiếp tục chia sẻ" : "Tạm dừng chia sẻ", ShareUi.icon("pause"));
        pause.setOnAction(e -> {
            controller.setSharingPaused(!controller.sharingPausedProperty().get()).whenComplete((r, failure) -> Platform.runLater(() -> {
                if (!closed && failure != null) status.setText(SceneManager.connectionError(failure));
            }));
        });
        var hide = new MenuItem("Ẩn thanh điều khiển", ShareUi.icon("eye")); hide.setOnAction(e -> collapse(stop));
        var settings = new MenuItem("Cài đặt âm thanh & nguồn", ShareUi.icon("tune")); settings.setOnAction(e -> Platform.runLater(this::showSources));
        var meeting = new MenuItem("Về cuộc họp", ShareUi.icon("meeting")); meeting.setOnAction(e -> showMeeting.run());
        var finish = new MenuItem("Dừng chia sẻ", ShareUi.icon("stop")); finish.getStyleClass().add("share-danger"); finish.setOnAction(e -> stop.run());
        menu.getItems().addAll(pause, hide, settings, meeting, new SeparatorMenuItem(), finish);
        return menu;
    }

    private void collapse(Runnable stop) {
        sourceMenu.hide();
        var restore = ShareUi.button("screen", "Hiện điều khiển", () -> { toolbar.getScene().setRoot(shell); fit(); });
        restore.setId("share-restore");
        var finish = ShareUi.button("stop", "", stop); finish.getStyleClass().addAll("share-stop", "share-icon-only");
        var mini = ShareUi.row(restore, finish); mini.getStyleClass().addAll("share-root", "share-bar", "room-theme");
        client.UI.ThemeManager.attach(mini);
        toolbar.getScene().setRoot(mini); fit();
    }
    private void fit() { if (!closed && toolbar.isShowing()) toolbar.sizeToScene(); }
    private void updateStatus() {
        if (closed) return;
        status.setText(changingSource ? "Đang chuyển nguồn chia sẻ…" : !sourceError.isEmpty() ? sourceError
                : !audioError.isEmpty() ? audioError
                : controller.sharingPausedProperty().get() ? "Đã tạm dừng · Người xem giữ khung hình cuối."
                : source.get() != null && !sourceAvailable ? "Nguồn đã thu nhỏ hoặc chưa sẵn sàng. Hãy mở lại nguồn chia sẻ." : "");
    }
    public void show() {
        if (closed) return;
        suspended = false;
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
        boolean available = WindowsDesktop.sourceBounds(choice).isPresent();
        if (sourceAvailable != available) { sourceAvailable = available; updateStatus(); }
    }
    public void suspend() { suspended = true; follow.pause(); sourceMenu.hide(); toolbar.hide(); }
    @Override public void close() {
        if (closed) return;
        closed = true; follow.stop(); sourceMenu.close();
        controller.systemAudioEnabledProperty().removeListener(audioListener); controller.sharingPausedProperty().removeListener(pauseListener);
        toolbar.setOnCloseRequest(null); toolbar.close();
    }
}
