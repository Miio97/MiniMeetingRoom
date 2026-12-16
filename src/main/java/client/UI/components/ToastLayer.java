package client.UI.components;

import common.meeting.Participant;
import javafx.animation.FadeTransition;
import javafx.animation.Interpolator;
import javafx.animation.ParallelTransition;
import javafx.animation.PauseTransition;
import javafx.animation.TranslateTransition;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.*;
import javafx.scene.layout.*;
import javafx.util.Duration;

import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.function.BiConsumer;

/** One waiting-room request stays pinned while short-lived notices come and go. */
public final class ToastLayer extends VBox {
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HH:mm");
    private final Set<Long> dismissed = new HashSet<>();
    private final Map<Node, PauseTransition> timers = new HashMap<>();
    private final Map<Node, ParallelTransition> animations = new HashMap<>();
    private List<Participant> waiting = List.of();
    private BiConsumer<String, Long> command;
    private boolean locked, busy;
    private Long current;
    private VBox request, error;
    private Button approve, reject;

    public ToastLayer() {
        super(8);
        setAlignment(Pos.TOP_RIGHT);
        setPickOnBounds(false);
        setMinSize(0, 0);
        setPrefWidth(360);
        setMaxSize(360, USE_PREF_SIZE);
        getStyleClass().add("toast-layer");
    }

    public static ToastLayer forView(Pane view) {
        if (view.getScene() != null && view.getScene().getRoot() instanceof Pane root)
            return on(root);
        return on(view);
    }

    /** Keep the original scene root and its size, even in a modal dialog. */
    public static ToastLayer on(Pane root) {
        if (root.getProperties().get(ToastLayer.class) instanceof ToastLayer existing)
            return existing;
        var layer = new ToastLayer();
        var overlay = new StackPane(layer);
        overlay.setManaged(false);
        overlay.setPickOnBounds(false);
        StackPane.setAlignment(layer, Pos.TOP_RIGHT);
        StackPane.setMargin(layer, new javafx.geometry.Insets(16));
        Runnable resize = () -> overlay.resize(root.getWidth(), root.getHeight());
        root.widthProperty().addListener(o -> resize.run());
        root.heightProperty().addListener(o -> resize.run());
        root.sceneProperty().addListener((o, old, scene) -> {
            if (scene == null) layer.dispose();
        });
        root.getProperties().put(ToastLayer.class, layer);
        root.getChildren().add(overlay);
        resize.run();
        return layer;
    }

    public void admissions(List<Participant> people, boolean locked, BiConsumer<String, Long> command) {
        this.waiting = List.copyOf(people);
        this.locked = locked;
        this.command = command;
        dismissed.removeIf(id -> people.stream().noneMatch(p -> p.userId() == id));
        showNext();
    }

    public void pending(boolean busy) {
        this.busy = busy;
        if (request != null) {
            approve.setDisable(locked || busy);
            reject.setDisable(busy);
        }
    }

    public void dismissRequest(long id) {
        dismissed.add(id);
        showNext();
    }

    private void showNext() {
        var person = waiting.stream().filter(p -> !dismissed.contains(p.userId())).findFirst().orElse(null);
        Long id = person == null ? null : person.userId();
        if (Objects.equals(id, current)) { pending(busy); return; }
        if (request != null) getChildren().remove(request);
        request = null;
        current = id;
        if (person == null) return;
        String name = person.name().isBlank() ? "Thành viên" : person.name();
        String[] parts = name.strip().split("\\s+");
        var initials = new StringBuilder();
        for (int i = Math.max(0, parts.length - 2); i < parts.length; i++)
            initials.appendCodePoint(Character.toUpperCase(parts[i].codePointAt(0)));
        request = card("join", Ui.label(initials.toString(), "toast-avatar"),
                name + " muốn tham gia", "Đang chờ duyệt vào phòng · Vừa xong", null);
        request.setId("toast-request-" + id);
        approve = Ui.button("Chấp nhận", "primary", () -> command.accept("ROOM_PENDING_APPROVE", id));
        reject = Ui.button("Từ chối", "secondary", () -> command.accept("ROOM_PENDING_REJECT", id));
        approve.setId("toast-approve-" + id);
        reject.setId("toast-reject-" + id);
        var actions = new HBox(8, reject, approve);
        actions.setAlignment(Pos.CENTER_RIGHT);
        actions.getStyleClass().add("toast-actions");
        request.getChildren().add(actions);
        pending(busy);
        getChildren().addFirst(request);
        animateIn(request);
        trim();
    }

    public void copied(String code) {
        if (getChildren().stream().anyMatch(node -> node.getStyleClass().contains("toast-copied")
                && Objects.equals(node.getUserData(), code))) return;
        getChildren().stream().filter(node -> node.getStyleClass().contains("toast-copied"))
                .findFirst().ifPresent(this::remove);
        transientCard("copied", "check-circle", "Đã sao chép mã phòng", code, null).setUserData(code);
    }

    public void hand(String name) {
        transientCard("hand", "hand", name + " đã giơ tay", "Muốn phát biểu · " + TIME.format(LocalTime.now()), null);
    }

    public void show(String title, String body, Runnable onClick) {
        transientCard("info", onClick == null ? "info-circle" : "chat", title, body, onClick);
    }

    public void success(String title, String body) {
        transientCard("success", "check-circle", title, body, null);
    }

    public void warning(String message) {
        transientCard("warning", "alert-circle", "Cảnh báo", message, null);
    }

    public void error(String message) {
        if (error != null && Objects.equals(error.getUserData(), message)) return;
        if (error != null) remove(error);
        if (message == null || message.isBlank()) return;
        error = transientCard("error", "alert-circle", "Đã xảy ra lỗi", message, null);
        error.setUserData(message);
    }

    public void clearError(String message) {
        if (error != null && Objects.equals(error.getUserData(), message)) remove(error);
    }

    private VBox transientCard(String kind, String icon, String title, String body, Runnable onClick) {
        String key = kind + "\n" + title + "\n" + body;
        for (Node item : timers.keySet()) {
            if (key.equals(item.getProperties().get("notice-key"))) return (VBox) item;
        }
        VBox card = card(kind, IconButton.icon(icon), title, body, onClick);
        card.getProperties().put("notice-key", key);
        getChildren().add(card);
        animateIn(card);
        trim();
        var timer = new PauseTransition(Duration.seconds(switch (kind) {
            case "copied", "success" -> 3;
            case "info" -> 4;
            case "error" -> 7;
            default -> 5;
        }));
        timers.put(card, timer);
        timer.setOnFinished(e -> remove(card));
        Runnable pause = () -> {
            if (card.isHover() || card.isFocusWithin()) timer.pause();
            else if (timers.containsKey(card)) timer.play();
        };
        card.hoverProperty().addListener((o, before, after) -> pause.run());
        card.focusWithinProperty().addListener((o, before, after) -> pause.run());
        timer.play();
        return card;
    }

    private VBox card(String kind, Node symbol, String title, String body, Runnable action) {
        var badge = new StackPane(symbol);
        badge.getStyleClass().add("toast-badge");
        Label heading = Ui.label(title, "toast-title");
        heading.setWrapText(kind.equals("join"));
        heading.setMaxHeight(44);
        heading.setTooltip(new Tooltip(title));
        Label detail = Ui.label(body, "toast-body");
        detail.setWrapText(kind.equals("warning") || kind.equals("error") || kind.equals("info") || kind.equals("success"));
        detail.setMaxHeight(78);
        detail.setTooltip(new Tooltip(body));
        var text = new VBox(4, heading, detail);
        text.setMinWidth(0);
        HBox.setHgrow(text, Priority.ALWAYS);
        var close = new IconButton("close", "Đóng thông báo");
        close.getStyleClass().add("toast-close");
        var row = new HBox(8, badge, text, close);
        row.setAlignment(Pos.CENTER_LEFT);
        var card = new VBox(8, row);
        card.getStyleClass().addAll("toast", "toast-" + kind);
        card.setAccessibleText(title + ". " + body);
        close.setOnAction(e -> {
            if (card == request) dismissRequest(current);
            else remove(card);
        });
        if (action != null) {
            card.getStyleClass().add("toast-clickable");
            Runnable open = () -> { remove(card); action.run(); };
            text.setFocusTraversable(true);
            text.setOnMouseClicked(e -> open.run());
            badge.setOnMouseClicked(e -> open.run());
            text.setOnKeyPressed(e -> {
                if (e.getCode() == javafx.scene.input.KeyCode.ENTER) open.run();
            });
        }
        return card;
    }

    private void animateIn(Node card) {
        card.setOpacity(0);
        card.setTranslateX(24);
        var fade = new FadeTransition(Duration.millis(200), card);
        fade.setFromValue(0);
        fade.setToValue(1);
        fade.setInterpolator(Interpolator.EASE_OUT);
        var slide = new TranslateTransition(Duration.millis(220), card);
        slide.setFromX(24);
        slide.setToX(0);
        slide.setInterpolator(Interpolator.EASE_OUT);
        var enter = new ParallelTransition(fade, slide);
        animations.put(card, enter);
        enter.setOnFinished(e -> {
            animations.remove(card);
            card.setOpacity(1);
            card.setTranslateX(0);
        });
        enter.play();
    }

    private void trim() {
        while (getChildren().size() > 3) remove(getChildren().get(request == null ? 0 : 1));
    }

    private void remove(Node card) {
        var timer = timers.remove(card);
        if (timer != null) timer.stop();
        var anim = animations.remove(card);
        if (anim != null) anim.stop();
        if (card == error) error = null;
        getChildren().remove(card);
    }

    public void dispose() {
        timers.values().forEach(PauseTransition::stop);
        timers.clear();
        animations.values().forEach(ParallelTransition::stop);
        animations.clear();
        error = request = null;
        current = null;
        getChildren().clear();
    }
}
