package client.UI;

import client.UI.components.Ui;
import client.UI.screens.LobbyScreen;
import client.UI.screens.MeetingScreen;
import client.UI.components.AutoHideMeetingHeader;
import javafx.application.Platform;
import javafx.geometry.Pos;
import client.UI.components.IconButton;
import javafx.scene.control.*;
import javafx.scene.layout.*;
import java.util.ArrayList;
import java.util.List;

/** One window, independent signaling connections. Only the selected view is in the scene. */
final class RoomTabs extends BorderPane {
    private final SceneManager home;
    private SceneManager active;
    private final List<SceneManager> rooms = new ArrayList<>();
    private final HBox strip = new HBox(6);
    private final ScrollPane scroll = new ScrollPane(strip);
    private final Button start = Ui.button("⌂  Home", "primary", this::showHome);
    private final Button add = Ui.button("+", "secondary", this::menu);
    private final StackPane stageArea = new StackPane();
    private final HBox info = new HBox();
    private final AutoHideMeetingHeader header;
    private final javafx.beans.value.ChangeListener<Boolean> fullscreen = (o,a,b) -> layoutBar();
    private boolean overlay, busy, closed;
    private final java.util.prefs.Preferences preferences = java.util.prefs.Preferences.userNodeForPackage(RoomTabs.class);
    private boolean pinned = preferences.getBoolean("pinRoomBar", false);
    boolean empty() { return rooms.isEmpty(); }
    private int generation;

    RoomTabs(SceneManager owner) {
        home = active = owner;
        setId("room-tabs");
        strip.setAlignment(Pos.CENTER_LEFT);
        start.setId("room-home");
        start.setMinWidth(Region.USE_PREF_SIZE);
        strip.setMinWidth(Region.USE_PREF_SIZE);
        add.setMinWidth(Region.USE_PREF_SIZE);
        scroll.setFitToHeight(true);
        scroll.setHbarPolicy(ScrollPane.ScrollBarPolicy.AS_NEEDED);
        scroll.setVbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
        scroll.setMinWidth(0);
        scroll.setPrefHeight(40);
        scroll.setMaxWidth(Region.USE_PREF_SIZE);
        scroll.setPannable(true);
        scroll.setStyle("-fx-background-color: transparent; -fx-padding: 0;");
        scroll.setPrefWidth(Region.USE_COMPUTED_SIZE);
        HBox.setHgrow(scroll, Priority.ALWAYS);
        add.setAccessibleText("Thêm phòng");
        add.setTooltip(new Tooltip("Thêm phòng"));
        var bar = Ui.row(6, start, scroll, add, Ui.spacer(), info);
        bar.setMinHeight(44);
        bar.setPrefHeight(44);
        bar.setMaxHeight(44);
        bar.getStyleClass().add("room-tab-bar");
        bar.setPadding(new javafx.geometry.Insets(2, 10, 2, 10));
        if (WindowChrome.custom(home.stage())) {
            WindowChrome.decorate(home.stage(), bar);
            var mark = Ui.brandIcon(IconButton.icon("camera"));
            if (mark instanceof javafx.scene.image.ImageView image) {
                image.setFitWidth(26);
                image.setFitHeight(26);
            }
            start.setGraphic(mark);
            start.setTooltip(new Tooltip("Về sảnh chính"));
            start.setAccessibleText("MiniMeeting – Về sảnh chính");
            add.setId("room-add");
            add.setVisible(false);
            add.setManaged(false);
            bar.setSpacing(4);
            scroll.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
            scroll.addEventFilter(javafx.scene.input.ScrollEvent.SCROLL, e -> {
                double range = strip.getWidth() - scroll.getViewportBounds().getWidth();
                if (range > 0 && e.getDeltaY() != 0) {
                    scroll.setHvalue(Math.clamp(scroll.getHvalue() - e.getDeltaY() / range, 0, 1));
                    e.consume();
                }
            });
        }
        header = new AutoHideMeetingHeader(bar);
        header.menuOpen(true);
        StackPane.setAlignment(header, Pos.TOP_CENTER);
        StackPane.setAlignment(header.revealControl(), Pos.TOP_CENTER);
        setCenter(stageArea);
        home.stage().fullScreenProperty().addListener(fullscreen);
        addEventFilter(javafx.scene.input.MouseEvent.MOUSE_MOVED, e -> {
            if (overlay && e.getY() < 12) header.showHeader();
        });
        render();
    }

    private void showHome() {
        select(home, () -> { if (!(home.tabView instanceof LobbyScreen)) home.lobby(); });
    }

    boolean selected(SceneManager item) { return active == item; }
    boolean full() { return rooms.size() >= 5; }

    boolean existing(String code) {
        for (var item : rooms) if (item.tabCode.equalsIgnoreCase(code)) {
            select(item, () -> {});
            return true;
        }
        return false;
    }

    void layoutBar() {
        var meeting = active.tabView instanceof MeetingScreen view ? view : null;
        boolean floating = meeting != null && meeting.canOverlayTabs(home.stage().isFullScreen());
        if (overlay != floating) {
            overlay = floating;
            if (floating) {
                setTop(null);
                stageArea.getChildren().addAll(header, header.revealControl());
            } else {
                stageArea.getChildren().removeAll(header, header.revealControl());
            }
            header.showHeader();
            header.menuOpen(!floating || pinned);
        }
        if (!floating) {
            var desired = empty() && !WindowChrome.custom(home.stage()) ? null : header;
            if (getTop() != desired) setTop(desired);
        }
    }

    private void menu() { menu(add); }
    void menu(javafx.scene.Node anchor) {
        var popup = new ContextMenu();
        for (String label : List.of("Tạo phòng mới", "Tham gia phòng", "Dán liên kết mời")) {
            var option = new MenuItem(label);
            option.setOnAction(event -> select(home, () -> {
                if (!(home.tabView instanceof LobbyScreen)) home.lobby();
                if (home.tabView instanceof LobbyScreen lobby) lobby.tabAction(label);
            }));
            popup.getItems().add(option);
        }
        popup.setOnShowing(e -> header.menuOpen(true));
        popup.setOnHidden(e -> header.menuOpen(!overlay || pinned));
        popup.show(anchor, javafx.geometry.Side.BOTTOM, 0, 4);
    }

    void open(SceneManager item) {
        rooms.add(item);
        strip.getChildren().add(new Header(item));
        if (active != home) {
            item.tabFocus(false);
            render();
        } else select(item, () -> {});
    }

    void render() {
        if (closed) return;
        if (active.tabView != null && !stageArea.getChildren().contains(active.tabView)) {
            ThemeManager.attach(active.tabView);
            stageArea.getChildren().removeIf(n -> n != header && n != header.revealControl());
            stageArea.getChildren().add(0, active.tabView);
            info.getChildren().clear();
            if (active.tabView instanceof MeetingScreen meeting && meeting.tabInfo() != null)
                info.getChildren().add(meeting.tabInfo());
            active.tabView.requestFocus();
        }
        if (WindowChrome.custom(home.stage())) {
            start.setText("");
            scroll.setManaged(!empty());
            scroll.setVisible(!empty());
        }
        if (active == home && home.tabView != null) {
            var plus = home.tabView.lookup("#workspace-add-room");
            if (plus != null) plus.setVisible(empty() && !WindowChrome.custom(home.stage()));
        }
        layoutBar();
        start.getStyleClass().setAll("button", active == home ? "primary" : "secondary");
        for (var item : rooms) refresh(item);
        add.setDisable(full());
        add.getTooltip().setText(full() ? "Tối đa 5 phòng" : "Thêm phòng");
    }

    void refresh(SceneManager item) {
        int index = rooms.indexOf(item);
        if (!closed && index >= 0) ((Header) strip.getChildren().get(index)).refresh();
    }

    // Keep each header alive so incoming messages do not reset scrolling,
    // keyboard focus, tooltips or an in-progress drag on another tab.
    private final class Header extends HBox {
        private final SceneManager item;
        private final Button tab;
        private final javafx.scene.image.ImageView thumbnail = new javafx.scene.image.ImageView();
        private String caption;

        void capture() {
            if (!(item.tabView instanceof MeetingScreen meeting)) return;
            javafx.scene.image.Image image;
            try {
                image = meeting.previewImage();
            } catch (RuntimeException unavailable) {
                // A transient rendering failure must never block switching rooms.
                return;
            }
            if (image == null) return;
            thumbnail.setImage(image);
            caption = "Ảnh lúc " + java.time.LocalTime.now().format(
                    java.time.format.DateTimeFormatter.ofPattern("HH:mm:ss"));
        }

        private Tooltip preview() {
            var title = new Label(item.tabTitle);
            title.setMaxWidth(264);
            title.setStyle("-fx-font-size: 15px; -fx-font-weight: bold;");
            var details = new Label();
            details.setMaxWidth(264);
            var heading = new VBox(4, title, details);
            heading.setPadding(new javafx.geometry.Insets(10, 12, 10, 12));
            thumbnail.setId("room-preview-image");
            thumbnail.setPreserveRatio(true);
            thumbnail.setFitWidth(288);
            thumbnail.setFitHeight(162);
            var image = new StackPane(thumbnail);
            image.setPrefSize(288, 162);
            image.setStyle("-fx-background-color: #102922;");
            image.visibleProperty().bind(thumbnail.imageProperty().isNotNull());
            image.managedProperty().bind(image.visibleProperty());
            var card = new VBox(heading, image);
            var clip = new javafx.scene.shape.Rectangle();
            clip.widthProperty().bind(card.widthProperty());
            clip.heightProperty().bind(card.heightProperty());
            clip.setArcWidth(22);
            clip.setArcHeight(22);
            card.setClip(clip);
            var tip = new Tooltip();
            tip.setGraphic(card);
            tip.setShowDelay(javafx.util.Duration.millis(350));
            tip.setShowDuration(javafx.util.Duration.INDEFINITE);
            tip.setHideDelay(javafx.util.Duration.millis(60));
            tip.setOnShown(e -> {
                var bounds = localToScreen(getBoundsInLocal());
                if (bounds == null) return;
                var screens = javafx.stage.Screen.getScreensForRectangle(bounds.getMinX(), bounds.getMinY(), 1, 1);
                if (screens.isEmpty()) return;
                var area = screens.getFirst().getVisualBounds();
                tip.setX(Math.max(area.getMinX(), Math.min(bounds.getMinX(), area.getMaxX() - tip.getWidth())));
                tip.setY(Math.min(bounds.getMaxY() + 6, area.getMaxY() - tip.getHeight()));
            });
            tip.setOnShowing(e -> {
                if (item == active) capture();
                String time = thumbnail.getImage() == null ? "Chưa có ảnh xem trước" : caption;
                details.setText(item.tabKind().label + " · " + time);
                boolean light = ThemeManager.isLight();
                title.setTextFill(javafx.scene.paint.Color.web(light ? "#182e29" : "#f0faf6"));
                details.setTextFill(javafx.scene.paint.Color.web(light ? "#526b61" : "#bad0c7"));
                tip.setStyle("-fx-padding: 0; -fx-background-radius: 11; -fx-background-color: "
                        + (light ? "#ffffff" : "#1b342d") + ";");
            });
            return tip;
        }

        Header(SceneManager item) {
            super(0);
            getStyleClass().add("room-chip");
            this.item = item;
            setAlignment(Pos.CENTER_LEFT);
            setMaxWidth(268);
            tab = Ui.button(item.tabTitle, "secondary", () -> select(item, () -> {}));
            tab.setMaxWidth(220);
            tab.setMinWidth(0);
            tab.setId("room-tab-" + item.tabCode);
            tab.setTooltip(preview());
            var copy = new MenuItem("Sao chép mã phòng");
            copy.setOnAction(e -> {
                var data = new javafx.scene.input.ClipboardContent();
                data.putString(item.tabCode);
                if (javafx.scene.input.Clipboard.getSystemClipboard().setContent(data))
                    active.notices().copied(item.tabCode);
            });
            var pin = new CheckMenuItem("Ghim thanh tab");
            pin.setOnAction(e -> {
                pinned = pin.isSelected();
                preferences.putBoolean("pinRoomBar", pinned);
                header.menuOpen(!overlay || pinned);
            });
            var menu = new ContextMenu(copy, pin);
            menu.setOnShown(e -> pin.setSelected(pinned));
            menu.setOnShowing(e -> header.menuOpen(true));
            menu.setOnHidden(e -> header.menuOpen(!overlay || pinned));
            tab.setContextMenu(menu);
            var close = Ui.button("×", "secondary", item::closeTab);
            close.getStyleClass().add("chip-close");
            close.setAccessibleText("Rời " + item.tabTitle);
            close.setId("room-close-" + item.tabCode);
            getChildren().addAll(tab, close);
            setOnDragDetected(e -> {
                var drag = startDragAndDrop(javafx.scene.input.TransferMode.MOVE);
                var data = new javafx.scene.input.ClipboardContent();
                data.putString(item.tabCode);
                drag.setContent(data);
                e.consume();
            });
            setOnDragOver(e -> {
                if (strip.getChildren().contains(e.getGestureSource()))
                    e.acceptTransferModes(javafx.scene.input.TransferMode.MOVE);
                e.consume();
            });
            setOnDragDropped(e -> {
                int from = strip.getChildren().indexOf(e.getGestureSource());
                int to = rooms.indexOf(item);
                if (from >= 0 && to >= 0) {
                    rooms.add(to, rooms.remove(from));
                    var moved = strip.getChildren().remove(from);
                    strip.getChildren().add(to, moved);
                    e.setDropCompleted(true);
                    reveal(active);
                }
                e.consume();
            });
        }

        private javafx.scene.Node smallIcon(String name) {
            var svg = IconButton.icon(name).getChildren().remove(0);
            svg.getTransforms().add(new javafx.scene.transform.Scale(13.0 / 24, 13.0 / 24));
            return new javafx.scene.Group(svg);
        }

        void refresh() {
            pseudoClassStateChanged(javafx.css.PseudoClass.getPseudoClass("selected"), active == item);
            var style = active == item ? "primary" : "secondary";
            if (!tab.getStyleClass().contains(style)) tab.getStyleClass().setAll("button", style);
            boolean mic = item.tabMic();
            boolean sharing = item.tabSharing();
            String badge = item.unread == 0 ? "" : "(" + item.unread + ") ";
            tab.setText(badge + item.tabTitle);
            boolean listening = item.tabListening();
            var kind = item.tabKind();
            String status = (item.mentioned ? "Được gọi tên · " : "") + kind.label + " · " + item.tabTitle
                    + (listening ? " · Loa bật" : " · Loa tắt") + (mic ? " · Mic bật" : " · Tắt mic")
                    + (sharing ? " · Đang chia sẻ màn hình" : "");
            if (status.equals(tab.getAccessibleText())) return;
            tab.setAccessibleText(status);

            var type = new StackPane(new client.UI.screens.MeetingKind(kind).icon(16));
            type.getStyleClass().add("room-kind");
            type.setMinSize(20, 20);
            type.setMaxSize(20, 20);
            var icons = Ui.row(4, type);
            if (item.mentioned) icons.getChildren().add(new javafx.scene.shape.Circle(4, javafx.scene.paint.Color.RED));
            if (listening) icons.getChildren().add(smallIcon("volume"));
            if (mic) icons.getChildren().add(smallIcon("mic"));
            getStyleClass().remove("tab-sharing");
            if (sharing) {
                icons.getChildren().add(smallIcon("share"));
                getStyleClass().add("tab-sharing");
            }
            tab.setGraphic(icons);
        }
    }

    private void reveal(SceneManager item) {
        Platform.runLater(() -> {
            int index = rooms.indexOf(item);
            if (closed || active != item || index < 0) return;
            applyCss();
            layout();
            double width = scroll.getViewportBounds().getWidth();
            double range = strip.getWidth() - width;
            if (range <= 0) return;
            var bounds = strip.getChildren().get(index).getBoundsInParent();
            double left = scroll.getHvalue() * range;
            if (bounds.getMinX() < left) scroll.setHvalue(bounds.getMinX() / range);
            else if (bounds.getMaxX() > left + width)
                scroll.setHvalue((bounds.getMaxX() - width) / range);
        });
    }

    void assistantNotice(SceneManager item, String title, String body, boolean mention, Runnable action) {
        if (closed || !rooms.contains(item)) return;
        if (mention && (active != item || item.stage().isIconified())) {
            item.mentioned = true;
            refresh(item);
        }
        Runnable visit = () -> {
            if (!closed && rooms.contains(item)) select(item, action);
        };
        active.notices().show(title, body, visit);
        client.UI.components.InboxView.systemNotice(item, title + " · " + body, visit);
    }

    private void select(SceneManager target, Runnable then) {
        if (busy || closed) return;
        if (target == active) { then.run(); return; }
        // Keep one small frame per room before its media is suspended.
        int previous = rooms.indexOf(active);
        if (previous >= 0) ((Header) strip.getChildren().get(previous)).capture();
        int operation = ++generation;
        busy = true;
        setDisable(true);
        active.tabFocus(false).whenComplete((ignored, error) -> Platform.runLater(() -> {
            if (closed || operation != generation) return;
            setDisable(false);
            busy = false;
            if (error != null) {
                // Never start another microphone before the old device has stopped.
                active.tabWarning("Chưa dừng được thiết bị. Hãy thử chuyển phòng lại.");
                return;
            }
            var previousView = active.tabView;
            active = target == home || rooms.contains(target) ? target : home;
            active.mentioned = false;
            active.unread = 0;
            render();
            if (active != home) reveal(active);
            active.tabFocus(true).exceptionally(failure -> {
                Platform.runLater(() -> target.tabWarning("Hãy bật lại mic hoặc camera."));
                return null;
            });
            if (previousView instanceof MeetingScreen meeting) meeting.remindSharing();
            if (active == target) then.run();
        }));
    }

    void remove(SceneManager item) {
        int index = rooms.indexOf(item);
        if (index < 0) return;
        rooms.remove(index);
        strip.getChildren().remove(index);
        if (active == item) {
            generation++;
            busy = false;
            setDisable(false);
            active = home;
        }
        item.releaseTab();
        render();
    }

    java.util.concurrent.CompletableFuture<Void> leaveAll() {
        setDisable(true);
        return java.util.concurrent.CompletableFuture.allOf(rooms.stream()
                .map(SceneManager::departTab)
                .toArray(java.util.concurrent.CompletableFuture[]::new));
    }

    void shutdown() {
        closed = true;
        for (var item : List.copyOf(rooms)) item.releaseTab();
        rooms.clear();
        strip.getChildren().clear();
        home.stage().fullScreenProperty().removeListener(fullscreen);
        header.close();
        stageArea.getChildren().clear();
    }
}
