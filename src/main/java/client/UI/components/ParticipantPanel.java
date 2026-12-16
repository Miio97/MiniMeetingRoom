package client.UI.components;

import client.UI.dialogs.HostMenuPopup;

import common.meeting.Participant;

import javafx.beans.binding.Bindings;
import javafx.collections.*;
import javafx.geometry.Insets;
import javafx.scene.control.*;
import javafx.scene.layout.*;

import java.util.List;
import java.util.function.BiConsumer;

/** Duc: host-only controls for actual account identities. */
public final class ParticipantPanel extends BorderPane {
    private final VBox queue = new VBox(8);
    private final Label status = Ui.label("", "caption");
    private boolean host;
    private ProfilePictures pictures;

    public void pictures(ProfilePictures pictures) {
        this.pictures = pictures;
    }

    private StackPane portrait(Participant person, double size) {
        return pictures == null ? Ui.avatar(person.name(), size)
                : pictures.avatar(person.userId(), person.name(), size);
    }
    private final ObservableList<Participant> people;
    private final java.util.function.Predicate<Participant> sharing;
    private HostMenuPopup activeMenu;
    private java.util.function.LongPredicate stickersAllowed;

    public void stickerPermission(java.util.function.LongPredicate allowed) {
        stickersAllowed = allowed;
    }
    private long menuTarget;
    private javafx.stage.Popup volumePopup;
    private final javafx.beans.property.BooleanProperty pending =
            new javafx.beans.property.SimpleBooleanProperty();

    public void pending(boolean value) {
        pending.set(value);
    }

    public ParticipantPanel(
            ObservableList<Participant> people, long selfId, BiConsumer<String, Long> command) {
        this(people, selfId, command, person -> false, userId -> {});
    }

    public ParticipantPanel(
            ObservableList<Participant> people,
            long selfId,
            BiConsumer<String, Long> command,
            java.util.function.Predicate<Participant> sharing,
            java.util.function.LongConsumer stopShare) {
        this(people, selfId, command, sharing, stopShare, userId -> null, id -> 1.0, (id, v) -> {});
    }

    public ParticipantPanel(
            ObservableList<Participant> people,
            long selfId,
            BiConsumer<String, Long> command,
            java.util.function.Predicate<Participant> sharing,
            java.util.function.LongConsumer stopShare,
            java.util.function.LongFunction<String> participantOf,
            java.util.function.ToDoubleFunction<String> volumeOf,
            java.util.function.BiConsumer<String, Double> onVolume) {
        this.people = people;
        this.sharing = sharing;
        ListView<Participant> list = new ListView<>(people);
        list.setId("room-members");
        list.getStyleClass().add("participant-list");
        Runnable permissions =
                () -> {
                    boolean wasHost = host;
                    host =
                            people.stream()
                                    .anyMatch(person -> person.userId() == selfId && person.host());
                    if (wasHost != host) list.refresh();
                    refreshMenu();
                };
        pending.addListener((obs, before, after) -> permissions.run());
        people.addListener((ListChangeListener<Participant>) change -> permissions.run());
        permissions.run();
        sceneProperty()
                .addListener(
                        (obs, before, after) -> {
                            if (after == null) {
                                if (activeMenu != null) activeMenu.hide();
                                if (volumePopup != null) volumePopup.hide();
                            }
                        });
        list.setCellFactory(
                view ->
                        new ListCell<>() {
                            @Override
                            protected void updateItem(Participant person, boolean empty) {
                                super.updateItem(person, empty);
                                setText(null);
                                setGraphic(null);
                                if (empty || person == null) return;
                                Label name =
                                        Ui.label(
                                                person.name()
                                                        + (person.userId() == selfId
                                                                ? " (Bạn)"
                                                                : ""),
                                                "strong");
                                name.setMinWidth(0);
                                HBox.setHgrow(name, Priority.ALWAYS);
                                HBox row =
                                        Ui.row(
                                                8,
                                                portrait(person, 34),
                                                name,
                                                IconButton.icon(
                                                        person.microphone() ? "mic" : "mic-off"),
                                                IconButton.icon(
                                                        person.camera() ? "camera" : "camera-off"));
                                if (person.host())
                                    row.getChildren().add(Ui.label("Host", "host-badge"));
                                String pid = person.userId() != selfId ? participantOf.apply(person.userId()) : null;
                                if (pid != null) {
                                    IconButton volBtn = new IconButton("volume", "Âm lượng " + person.name());
                                    volBtn.setId("participant-volume-" + person.userId());
                                    volBtn.getStyleClass().add("participant-action");
                                    volBtn.setOnAction(ev -> showVolumePopup(volBtn, person.name(), pid, volumeOf, onVolume));
                                    row.getChildren().add(volBtn);
                                }
                                if (host && person.userId() != selfId) {
                                    IconButton menu =
                                            new IconButton("settings", "Quản lý " + person.name());
                                    menu.setId("participant-menu-" + person.userId());
                                    menu.getStyleClass().add("participant-action");
                                    menu.disableProperty().bind(pending);
                                    menu.setOnAction(
                                            event -> {
                                                if (activeMenu != null) {
                                                    boolean same =
                                                            activeMenu.isShowing()
                                                                    && menuTarget
                                                                            == person.userId();
                                                    activeMenu.hide();
                                                    if (same) return;
                                                }
                                                var bounds =
                                                        menu.localToScreen(menu.getBoundsInLocal());
                                                if (bounds == null) return;
                                                HostMenuPopup popup =
                                                        new HostMenuPopup(
                                                                person.microphone(),
                                                                person.camera(),
                                                                sharing.test(person),
                                                                () ->
                                                                        command.accept(
                                                                                "ROOM_MIC_OFF",
                                                                                person.userId()),
                                                                () ->
                                                                        command.accept(
                                                                                "ROOM_CAMERA_OFF",
                                                                                person.userId()),
                                                                () ->
                                                                        stopShare.accept(
                                                                                person.userId()),
                                                                () ->
                                                                        command.accept(
                                                                                "ROOM_KICK",
                                                                                person.userId()),
                                                                () ->
                                                                        command.accept(
                                                                                "ROOM_TRANSFER",
                                                                                person.userId()));
                                                if (stickersAllowed != null) {
                                                    boolean allowed = stickersAllowed.test(person.userId());
                                                    MenuItem item = new MenuItem(allowed
                                                            ? "Thu quyền sticker" : "Cho phép sticker");
                                                    item.disableProperty().bind(pending);
                                                    item.setOnAction(e -> command.accept(allowed
                                                            ? "REVOKE_STICKERS" : "ALLOW_STICKERS", person.userId()));
                                                    popup.getItems().add(3, item);
                                                }
                                                activeMenu = popup;
                                                menuTarget = person.userId();
                                                popup.bindPending(pending);
                                                popup.setOnHidden(
                                                        e -> {
                                                            if (activeMenu == popup)
                                                                activeMenu = null;
                                                        });
                                                // List cells are recycled by polling. Anchor to the
                                                // stable panel instead of the cell button.
                                                popup.show(
                                                        ParticipantPanel.this,
                                                        bounds.getMinX(),
                                                        bounds.getMaxY());
                                            });
                                    row.getChildren().add(menu);
                                }
                                row.getStyleClass().add("participant-row");
                                setGraphic(row);
                            }
                        });
        queue.setPadding(new Insets(10, 12, 10, 12));
        queue.visibleProperty().bind(Bindings.isNotEmpty(queue.getChildren()));
        queue.managedProperty().bind(queue.visibleProperty());
        setTop(queue);
        setCenter(list);
        setBottom(status);
    }

    public void refreshMenu() {
        if (activeMenu == null) return;
        Participant target =
                people.stream()
                        .filter(person -> person.userId() == menuTarget)
                        .findFirst()
                        .orElse(null);
        if (!host || target == null) {
            activeMenu.hide();
            return;
        }
        activeMenu.mediaState(target.microphone(), target.camera(), sharing.test(target));
    }

    public void status(String message) {
        status.setText(message);
    }

    public void waiting(List<Participant> waiting, BiConsumer<String, Long> command) {
        queue.getChildren().clear();
        if (!host || waiting.isEmpty()) return;
        queue.getChildren().add(Ui.label("Chờ duyệt (" + waiting.size() + ")", "strong"));
        for (Participant person : waiting) {
            Label name = Ui.label(person.name(), "caption");
            name.setMinWidth(0);
            HBox.setHgrow(name, Priority.ALWAYS);
            IconButton yes = new IconButton("check", "Chấp nhận " + person.name());
            yes.setOnAction(event -> command.accept("ROOM_PENDING_APPROVE", person.userId()));
            IconButton no = new IconButton("close", "Từ chối " + person.name());
            no.setOnAction(event -> command.accept("ROOM_PENDING_REJECT", person.userId()));
            queue.getChildren().add(Ui.row(6, name, yes, no));
        }
    }

    private void showVolumePopup(
            javafx.scene.Node anchor,
            String name,
            String participantId,
            java.util.function.ToDoubleFunction<String> volumeOf,
            java.util.function.BiConsumer<String, Double> onVolume) {
        var bounds = anchor.localToScreen(anchor.getBoundsInLocal());
        if (bounds == null) return;
        double initPct = Math.round(volumeOf.applyAsDouble(participantId) * 100.0);
        Slider slider = new Slider(0, 200, initPct);
        slider.setMajorTickUnit(100);
        slider.setShowTickMarks(true);
        slider.setPrefWidth(150);
        Label pctLabel = Ui.label(Math.round(initPct) + "%", "strong");
        slider.valueProperty().addListener((o, old, v) -> {
            int pct = (int) Math.round(v.doubleValue());
            pctLabel.setText(pct + "%");
            onVolume.accept(participantId, pct / 100.0);
        });
        slider.setId("participant-volume-slider");
        slider.setAccessibleText("Âm lượng của " + name + " trên máy của bạn");
        VBox box = Ui.column(6, Ui.label("Âm lượng: " + name, "caption"), Ui.row(8, slider, pctLabel),
                Ui.label("Chỉ thay đổi âm thanh bạn nghe từ người này.", "caption"));
        box.getStyleClass().add("volume-popover");
        javafx.stage.Popup popup = new javafx.stage.Popup();
        if (volumePopup != null) volumePopup.hide();
        volumePopup = popup;
        popup.setAutoHide(true);
        popup.getContent().add(box);
        popup.show(this, bounds.getMinX() - 120, bounds.getMaxY() + 6);
    }
}
