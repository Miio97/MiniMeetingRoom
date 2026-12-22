package client.UI.components;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import common.meeting.MiniGame;
import common.meeting.ParticipantView;
import javafx.animation.AnimationTimer;
import javafx.geometry.Insets;
import javafx.scene.control.*;
import javafx.scene.layout.*;

import java.util.*;
import java.util.function.BiConsumer;
import java.util.function.LongSupplier;

public final class MiniGamePane extends BorderPane implements AutoCloseable {
    private static final List<String> KINDS = List.of("WHEEL", "DUCKS", "ROULETTE");
    private static final List<String> TITLES = List.of("Vòng quay may mắn", "Đua vịt", "Roulette");
    private final LongSupplier clock;
    private final BiConsumer<String, JsonObject> command;
    private final MiniGameCanvas art = new MiniGameCanvas();
    private final ScrollPane preview = Ui.scroll(art);
    private final Label status = Ui.label("", "subtitle");
    private final Button again = Ui.button("Ván mới", "primary", this::setup);
    private final Map<String, String> aliases = new HashMap<>();
    private final Set<String> excluded = new HashSet<>();
    private Map<String, String> members = Map.of();
    private MiniGame round;
    private boolean host, editing;
    private final ComboBox<String> kind = Ui.devices(TITLES);
    private final TextField seconds = new TextField("5");
    private final Label count = Ui.label("", "strong");
    private final Label hint = Ui.label("", "caption");
    private final Button selectAll = Ui.button("", "small-button", this::toggleAll);
    private final Button start = Ui.button("Bắt đầu", "primary", this::start);
    private final AnimationTimer timer = new AnimationTimer() {
        private long last;
        @Override public void handle(long now) {
            if (now - last < 30_000_000) return;
            last = now;
            frame();
        }
    };

    public MiniGamePane(LongSupplier clock, BiConsumer<String, JsonObject> command) {
        this.clock = clock;
        this.command = command;
        setMinSize(0, 0);
        preview.setFitToHeight(true);
        preview.setMinSize(0, 0);
        seconds.setId("game-seconds");
        seconds.setAccessibleText("Thời gian chơi (giây)");
        seconds.setMinWidth(56);
        seconds.setPrefWidth(56);
        seconds.setTextFormatter(new TextFormatter<>(change ->
                change.getControlNewText().matches("[0-9]{0,2}") ? change : null));
        seconds.textProperty().addListener((o, a, b) -> validate());
        kind.setId("game-kind");
        kind.setMinWidth(0);
        kind.setPrefWidth(180);
        kind.setOnAction(e -> validate());
        start.setId("game-start");
        start.setMaxWidth(Double.MAX_VALUE);
        status.setId("game-status");
        again.setId("game-replay");
        again.managedProperty().bind(again.visibleProperty());
    }

    public void update(MiniGame game, List<ParticipantView> participants, boolean isHost) {
        var roster = new LinkedHashMap<String, String>();
        for (var p : participants) roster.put(p.participantId(), p.displayName());
        boolean same = game.equals(round) && host == isHost;
        if (same && (!editing || members.equals(roster))) {
            members = roster;
            return;
        }
        timer.stop();
        members = roster;
        host = isHost;
        round = game;
        if (!same && game.kind() != null) {
            editing = false;
            kind.getSelectionModel().select(KINDS.indexOf(game.kind()));
            seconds.setText(Integer.toString(game.seconds()));
            aliases.clear();
            excluded.clear();
            for (var player : game.players()) aliases.put(player.participantId(), player.name());
            excluded.addAll(members.keySet());
            excluded.removeAll(aliases.keySet());
        }
        if (host && (editing || game.kind() == null)) {
            setup();
            return;
        }
        editing = false;
        setBottom(null);
        if (game.kind() == null) {
            header("Mini game");
            setCenter(Ui.label("Chủ phòng đang chuẩn bị ván chơi…", "subtitle"));
            return;
        }
        header(TITLES.get(KINDS.indexOf(game.kind())));
        preview.visibleProperty().unbind();
        preview.setVisible(true);
        setCenter(preview);
        var footer = Ui.row(12, status, Ui.spacer(), again);
        footer.setPadding(new Insets(12, 0, 0, 0));
        setBottom(footer);
        art.show(game.kind(), game.players(), game.winner());
        frame();
        if (tabActive && game.running(clock.getAsLong())) timer.start();
    }

    private void header(String title) {
        var bar = Ui.row(12, Ui.label(title, "subtitle"), Ui.spacer());
        if (!editing && round.kind() != null) {
            var list = new MenuButton("Người chơi · " + round.players().size());
            for (int i = 0; i < round.players().size(); i++)
                list.getItems().add(new MenuItem("#" + (i + 1) + "  " + round.players().get(i).name()));
            bar.getChildren().add(list);
        }
        if (host) bar.getChildren().add(Ui.button("Đóng cho cả phòng", "secondary",
                () -> command.accept("GAME_CLOSE", new JsonObject())));
        bar.setPadding(new Insets(0, 0, 12, 0));
        setTop(bar);
    }

    private void setup() {
        editing = true;
        header("Thiết lập ván chơi");
        setBottom(null);
        setCenter(null);
        var rows = new VBox(8);
        members.forEach((id, name) -> {
            var choice = new CheckBox();
            choice.setAccessibleText(name);
            choice.setSelected(!excluded.contains(id));
            var field = new TextField(aliases.getOrDefault(id, name));
            field.setId("game-name-" + id);
            field.setPromptText(name);
            field.setMinWidth(0);
            field.setTextFormatter(new TextFormatter<>(change -> change.getControlNewText().length() <= 100 ? change : null));
            field.disableProperty().bind(choice.selectedProperty().not());
            field.textProperty().addListener((o, a, b) -> { aliases.put(id, b); validate(); });
            choice.setOnAction(e -> {
                if (choice.isSelected()) excluded.remove(id);
                else excluded.add(id);
                validate();
            });
            HBox.setHgrow(field, Priority.ALWAYS);
            rows.getChildren().add(Ui.row(10, choice, field));
        });
        var scroll = Ui.scroll(rows);
        scroll.setMinHeight(44);
        VBox.setVgrow(scroll, Priority.ALWAYS);
        HBox.setHgrow(kind, Priority.ALWAYS);
        var unit = Ui.label("giây", "caption");
        unit.setMinWidth(Region.USE_PREF_SIZE);
        var presets = Ui.row(6);
        for (int duration : List.of(5, 10, 20, 30)) {
            var preset = Ui.button(duration + "s", "small-button",
                    () -> seconds.setText(String.valueOf(duration)));
            preset.setAccessibleText(duration + " giây");
            preset.setMaxWidth(Double.MAX_VALUE);
            HBox.setHgrow(preset, Priority.ALWAYS);
            preset.disableProperty().bind(seconds.textProperty().isEqualTo(String.valueOf(duration)));
            presets.getChildren().add(preset);
        }
        var config = Ui.column(8, Ui.row(8, kind, seconds, unit), presets,
                Ui.row(8, count, Ui.spacer(), selectAll), scroll, hint, start);
        config.setPrefWidth(360);
        config.setMinWidth(0);
        config.setMaxWidth(430);
        HBox.setHgrow(config, Priority.SOMETIMES);
        hint.setWrapText(true);
        config.getStyleClass().add("prejoin-settings");
        HBox.setHgrow(preview, Priority.ALWAYS);
        var content = new HBox(16, preview, config);
        preview.visibleProperty().bind(widthProperty().greaterThanOrEqualTo(730));
        preview.managedProperty().bind(preview.visibleProperty());
        content.setAlignment(javafx.geometry.Pos.CENTER);
        var viewport = Ui.scroll(content);
        viewport.setFitToWidth(true);
        viewport.setFitToHeight(true);
        viewport.setMinSize(0, 0);
        setCenter(viewport);
        validate();
    }

    private List<MiniGame.Player> selected() {
        return members.entrySet().stream().filter(entry -> !excluded.contains(entry.getKey()))
                .map(e -> new MiniGame.Player(e.getKey(), aliases.getOrDefault(e.getKey(), e.getValue()).strip()))
                .toList();
    }

    private void toggleAll() {
        if (selected().size() == members.size()) excluded.addAll(members.keySet());
        else excluded.clear();
        setup();
    }

    private String selectedKind() { return KINDS.get(kind.getSelectionModel().getSelectedIndex()); }

    private void validate() {
        if (!editing) return;
        var players = selected();
        count.setText("Người chơi · " + players.size() + "/" + members.size());
        selectAll.setText(players.size() == members.size() ? "Bỏ chọn" : "Chọn tất cả");
        int time = seconds.getText().isEmpty() ? 0 : Integer.parseInt(seconds.getText());
        String error = players.size() < 2 ? "Cần ít nhất 2 người chơi."
                : time < 1 || time > 60 ? "Thời gian từ 1 đến 60 giây."
                : players.stream().anyMatch(p -> p.name().isBlank()) ? "Nhập tên cho từng người chơi." : null;
        start.setDisable(error != null);
        hint.setText(error == null ? "Tên chỉnh sửa chỉ dùng trong game." : error);
        art.show(selectedKind(), players, -1);
    }

    private void start() {
        var body = new JsonObject();
        body.addProperty("kind", selectedKind());
        body.addProperty("seconds", Integer.parseInt(seconds.getText()));
        body.add("players", new Gson().toJsonTree(selected()));
        command.accept("GAME_START", body);
    }

    private void frame() {
        long now = clock.getAsLong();
        art.draw(round.progress(now));
        again.setVisible(host && !round.running(now));
        if (!round.running(now)) {
            timer.stop();
            status.setText("Chiến thắng · #" + (round.winner() + 1) + "  " + round.players().get(round.winner()).name());
        } else {
            long left = (round.startsAt() + round.seconds() * 1000L - now + 999) / 1000;
            status.setText(round.players().size() + " người chơi  ·  " +
                    (now < round.startsAt() ? "Sẵn sàng" : "Còn " + left + " giây"));
        }
    }

    private boolean tabActive = true;
    public void tabActive(boolean active) {
        tabActive = active;
        timer.stop();
        if (active && round != null && !editing && round.kind() != null) {
            frame();
            if (round.running(clock.getAsLong())) timer.start();
        }
    }

    @Override public void close() { timer.stop(); }
}
