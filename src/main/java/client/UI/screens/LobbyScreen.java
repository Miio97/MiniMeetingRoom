package client.UI.screens;

import client.UI.SceneManager;
import client.UI.VietnamTime;
import client.UI.components.*;
import client.UI.dialogs.CreateRoomDialog;

import common.auth.AuthResponse;
import common.room.RoomInfo;
import common.room.RoomValidation;

import javafx.scene.control.*;
import javafx.scene.layout.*;
import javafx.util.Duration;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

public final class LobbyScreen extends Workspace {
    private client.meeting.MeetingSession.CatalogWatch catalogWatch;
    private boolean viewportQueued;

    private void scheduleCatalogViewport() {
        if (viewportQueued || disposed) return;
        viewportQueued = true;
        javafx.application.Platform.runLater(
                () -> {
                    viewportQueued = false;
                    updateCatalogViewport();
                });
    }

    private final java.util.Map<Long, RoomInfo> catalogRooms = new java.util.LinkedHashMap<>();
    private java.util.Set<Long> cleaningRooms = java.util.Set.of();
    private long catalogUpdates;

    private void catalogUpdate(client.meeting.MeetingSession.CatalogUpdate update) {
        if (disposed) return;
        if (update.snapshot()) {
            // A full watch only covers its first 200 rooms. Preserve older pages while expanded.
            if (catalogRooms.size() > 200 && update.rooms().size() >= 200) {
                var firstPage = catalogRooms.values().stream().sorted(NEWEST_FIRST).limit(200).toList();
                firstPage.forEach(room -> catalogRooms.remove(room.id()));
            } else catalogRooms.clear();
        }
        for (long id : update.evicted()) catalogRooms.remove(id);
        for (long id : update.removed()) catalogRooms.remove(id);
        for (var room : update.rooms()) catalogRooms.put(room.id(), room);
        visits.keySet().retainAll(catalogRooms.keySet());
        visits.putAll(update.visits());
        cleaningRooms = update.cleaning();
        catalogUpdates++;
        connection.setText("●  Đã kết nối");
        moreOnServer = catalogRooms.size() >= 200;
        presentRooms(true);
    }

    private boolean loaded, moreOnServer;
    private RecentDialog dialog;
    private Runnable closeRooms;
    private final Button page = Ui.button("Xem thêm", "secondary", () -> loadRooms(true));

    private final java.util.Map<Long, client.meeting.MeetingSession.Visit> visits = new java.util.HashMap<>();
    private final java.util.Comparator<RoomInfo> NEWEST_FIRST =
            java.util.Comparator.comparing((RoomInfo r) -> visits.containsKey(r.id())
                    ? visits.get(r.id()).at() : java.time.Instant.parse(r.createdAt()))
                    .thenComparing(RoomInfo::createdAt).thenComparingLong(RoomInfo::id).reversed();

    private void presentRooms(boolean cache) {
        var ordered = catalogRooms.values().stream().sorted(NEWEST_FIRST).toList();
        int visible = Math.min(ordered.size(), previewSize());
        renderRooms(ordered.subList(0, visible));
        loaded = true;
        openCount(ordered);
        if (cache) manager.cacheRecentRooms(ordered, moreOnServer);
        if (dialog != null) dialog.render(ordered);
        page.setVisible(moreOnServer);
        page.setManaged(moreOnServer);
    }

    private void showRooms() {
        if (joining || reopening || dialog != null) return;
        dialog = new RecentDialog();
        rooms.setId("room-previews");
        closeRooms = overlay(dialog, moreRooms, false, () -> {
            dialog = null;
            closeRooms = null;
            rooms.setId("recent-rooms");
            scheduleCatalogViewport();
        });
        dialog.render(catalogRooms.values().stream().sorted(NEWEST_FIRST).toList());
        dialog.search.requestFocus();
    }

    private final class RecentDialog extends VBox {
        private final TextField search = new TextField();
        private final Label total = Ui.label("", "muted");
        private final VBox rows = new VBox(9);
        private final ScrollPane view = Ui.scroll(rows);
        private List<RoomInfo> list = List.of();

        RecentDialog() {
            super(12);
            getStyleClass().addAll("sheet", "recent-dialog");
            setMaxSize(680, 560);
            setPrefSize(680, 560);
            var close = new IconButton("close", "Đóng danh sách phòng");
            close.setOnAction(e -> closeRooms.run());
            rows.setId("recent-rooms");
            search.setPromptText("Tìm tên hoặc mã phòng");
            search.setAccessibleText(search.getPromptText());
            HBox.setHgrow(search, Priority.ALWAYS);
            search.textProperty().addListener(o -> { view.setVvalue(0); filter(); });
            view.vvalueProperty().addListener(o -> scheduleCatalogViewport());
            VBox.setVgrow(view, Priority.ALWAYS);
            var status = Ui.label("", "muted");
            status.textProperty().bind(roomStatus.textProperty());
            status.managedProperty().bind(status.textProperty().isNotEmpty());
            getChildren().addAll(Ui.row(12, Ui.label("Phòng gần đây", "subtitle"), total, Ui.spacer(), close),
                    Ui.row(10, search, refresh), status, view, page);
        }

        void render(List<RoomInfo> ordered) {
            list = ordered;
            filter();
        }

        private String fold(String value) {
            return java.text.Normalizer.normalize(value.toLowerCase(java.util.Locale.ROOT),
                    java.text.Normalizer.Form.NFD).replaceAll("\\p{M}+", "").replace('đ', 'd');
        }

        void filter() {
            String query = fold(search.getText().strip());
            rows.getChildren().clear();
            for (var room : list) {
                if (fold(room.name() + " " + room.code()).contains(query))
                    rows.getChildren().add(roomRow(room, true));
            }
            total.setText(rows.getChildren().size() + " phòng");
            if (rows.getChildren().isEmpty() && !query.isEmpty())
                rows.getChildren().add(Ui.label("Không tìm thấy phòng phù hợp", "muted"));
            scheduleCatalogViewport();
        }
    }

    private final Label connection = Ui.label("Đang kết nối…", "connection");
    private final LobbyArt art;
    private final Label count = Ui.label("Đang tải phòng…", "hero-count");
    private final Button create, schedule;
    private final WeekCard week;
    private static final javafx.scene.text.Font ITALIC = javafx.scene.text.Font.loadFont(
            LobbyScreen.class.getResource("/Lora-Italic.ttf").toExternalForm(), 35);
    private boolean checking;

    private int previewSize() { return getWidth() >= 1180 ? 5 : 3; }

    private void checkConnection() {
        if (checking || disposed || joining || reopening) return;
        checking = true;
        manager.sfuSession().ensureConnected().whenComplete((ok, failure) ->
                javafx.application.Platform.runLater(() -> {
                    checking = false;
                    if (!disposed) connection.setText(failure == null ? "●  Đã kết nối" : "○  Mất kết nối");
                }));
    }

    private void openCount(List<RoomInfo> list) {
        long number = list.stream().filter(r -> "DANG_HOAT_DONG".equals(r.status()) || "CHO".equals(r.status())).count();
        art.setRoomsOpen(number > 0);
        count.setText(number + " phòng đang mở" + (moreOnServer ? " trong danh sách đã tải" : ""));
    }

    private final javafx.animation.Timeline roomUpdates;
    private final Button moreRooms = Ui.button("Xem tất cả   →", "all-rooms", this::showRooms);

    private final TextField code = new TextField();
    private final PasswordField pin = new PasswordField();
    private final VBox rooms = new CardGrid(5, 207, 148);
    private final Label roomStatus = Ui.label("", "caption");
    private final Button refresh;
    private boolean disposed, loading, joining, reopening;
    private Runnable stopWaiting = () -> {};

    public LobbyScreen(SceneManager manager) {
        this(manager, "");
    }

    public LobbyScreen(SceneManager manager, String initialCode) {
        super(manager, "home");
        LocalDate today = VietnamTime.today();
        week = new WeekCard(manager);
        count.setGraphic(new javafx.scene.shape.Circle(3.5, javafx.scene.paint.Color.web("#d6ed96")));
        count.setGraphicTextGap(9);
        String[] parts = manager.user().strip().split("\\s+");
        Label greeting = Ui.label("Xin chào, " + parts[parts.length - 1], "title");
        greeting.setWrapText(false);
        greeting.setMinWidth(0);
        greeting.setMaxWidth(640);
        connection.setMinWidth(USE_PREF_SIZE);
        main.getChildren().add(Ui.row(10, Ui.column(2, greeting,
                Ui.label(VietnamTime.formatLobbyDate(today).replace(" thg ", " tháng ") + " năm " + today.getYear(), "muted")), Ui.spacer(), connection));

        Runnable createRoom =
                () -> {
                    if (joining) return;
                    new CreateRoomDialog(manager)
                            .showAndWait()
                            .ifPresent(
                                    result -> {
                                        if (!disposed) manager.preJoin(result);
                                    });
                };
        create = Ui.button("＋  Tạo phòng mới", "lime", createRoom);
        schedule = Ui.button("Đặt lịch", "outline", week::book);
        schedule.setGraphic(Icons.icon("calendar", 17));
        var line = Ui.label("một không gian.", "hero-subtitle");
        line.setFont(ITALIC);
        var intro = Ui.column(13, count, Ui.column(0, Ui.label("Mọi người,", "hero-title"), line),
                Ui.row(12, create, schedule));
        intro.setMinWidth(USE_PREF_SIZE);
        art = new LobbyArt(manager, scroll);
        HBox.setHgrow(art, Priority.ALWAYS);
        var hero = Ui.column(12, Ui.row(6, intro, Ui.spacer(), art));
        hero.getStyleClass().add("hero");
        hero.setMinWidth(0);
        VBox join = new VBox(6);
        join.getStyleClass().add("join-strip");
        code.setText(initialCode);
        code.setPromptText("Mã phòng hoặc liên kết");
        code.setAccessibleText("Mã phòng hoặc liên kết");
        code.setId("join-room-identifier");
        pin.setPromptText("PIN (nếu có)");
        pin.setAccessibleText("PIN (nếu có)");
        pin.setId("join-room-pin");
        code.setMinWidth(0);
        pin.setMinWidth(0);
        pin.setPrefWidth(148);
        HBox.setHgrow(code, Priority.ALWAYS);
        var divider = new Region();
        divider.getStyleClass().add("join-divider");
        HBox inputs = Ui.row(8, LobbyArt.symbol(false), code, divider, LobbyArt.symbol(true), pin);
        inputs.getStyleClass().add("glass-fields");
        inputs.setMinWidth(0);
        HBox.setHgrow(inputs, Priority.ALWAYS);
        Label codeError = fieldError(code);
        Label pinError = fieldError(pin);
        Label error = Ui.label("", "error-text");
        error.setWrapText(true);
        error.setId("join-room-error");
        error.visibleProperty().bind(error.textProperty().isNotEmpty());
        error.managedProperty().bind(error.visibleProperty());
        Button cancelAdmission = Ui.button("Hủy yêu cầu", "secondary", () -> stopWaiting.run());
        cancelAdmission.setId("cancel-room-admission");
        cancelAdmission.setVisible(false);
        cancelAdmission.setManaged(false);
        Button enter =
                Ui.button(
                        "Tham gia",
                        "primary",
                        () -> {
                            if (joining || reopening || disposed) return;
                            String identifier = RoomValidation.invitationCode(code.getText());
                            codeError.setText(RoomValidation.codeError(identifier));
                            pinError.setText(pin.getText().isEmpty() && manager.usesSignalingRooms() ? null : RoomValidation.pinError(pin.getText()));
                            if (codeError.isVisible() || pinError.isVisible()) return;
                            String roomPin = pin.getText();
                            if (!manager.usesSignalingRooms()) {
                                joining = true;
                                error.setText("Đang kiểm tra phòng…");
                                setDisable(true);
                                manager.requestJoinRoom(
                                        identifier,
                                        roomPin,
                                        room -> {
                                            if (disposed || !joining) return;
                                            joining = false;
                                            setDisable(false);
                                            pin.clear();
                                            manager.preJoin(room);
                                        },
                                        cause -> {
                                            if (!disposed) {
                                                joining = false;
                                                setDisable(false);
                                                error.setText("");
                                                ToastLayer.on(this).error(SceneManager.connectionError(cause));
                                            }
                                        });
                                return;
                            }
                            if (manager.focusExistingRoom(identifier)) return;
                            error.setText("Đang kiểm tra phòng…");
                            joining = true;
                            if (!manager.usesSignalingRooms()) setDisable(true);
                            code.setDisable(true);
                            pin.setDisable(true);
                            actionsPending(true);
                            cancelAdmission.setVisible(true);
                            cancelAdmission.setManaged(true);
                            var session = manager.sfuSession();
                            javafx.beans.value.ChangeListener<String> notice =
                                    (observable, before, after) -> {
                                        if (joining && !disposed) error.setText(after);
                                    };
                            session.noticeProperty().addListener(notice);
                            stopWaiting =
                                    () -> {
                                        joining = false;
                                        setDisable(false);
                                        manager.cancelAdmission();
                                        session.noticeProperty().removeListener(notice);
                                        code.setDisable(false);
                                        pin.setDisable(false);
                                        actionsPending(false);
                                        cancelAdmission.setVisible(false);
                                        cancelAdmission.setManaged(false);
                                        error.setText("");
                                    };
                            manager.requestJoinRoom(
                                    identifier,
                                    roomPin,
                                    room -> {
                                        if (disposed || !joining) return;
                                        joining = false;
                                        setDisable(false);
                                        session.noticeProperty().removeListener(notice);
                                        pin.clear();
                                        manager.preJoin(room);
                                    },
                                    cause -> {
                                        if (!disposed && joining) {
                                            stopWaiting.run();
                                            error.setText("");
                                            ToastLayer.on(this).error(SceneManager.connectionError(cause));
                                        }
                                    });
                        });
        enter.setId("join-room-submit");
        enter.setMinWidth(USE_PREF_SIZE);
        enter.getStyleClass().add("lime");
        enter.setGraphic(IconButton.icon("arrow"));
        enter.setContentDisplay(ContentDisplay.RIGHT);
        code.setOnAction(e -> enter.fire());
        pin.setOnAction(e -> enter.fire());
        join.getChildren().addAll(Ui.row(12, inputs, enter), codeError, pinError, error, cancelAdmission);
        hero.getChildren().add(join);
        var actions = columns(hero, week, 66);

        refresh = Ui.button("Làm mới", "secondary", this::loadRooms);
        refresh.setId("refresh-rooms");
        roomStatus.setWrapText(true);
        roomStatus.setId("rooms-status");
        rooms.setId("recent-rooms");

        roomStatus.managedProperty().bind(roomStatus.textProperty().isNotEmpty());
        main.getChildren().addAll(actions, Ui.row(12, Ui.label("Phòng gần đây", "subtitle"),
                Ui.spacer(), moreRooms), roomStatus, rooms);
        widthProperty().addListener((o, old, width) -> {
            if (loaded && (old.doubleValue() >= 1180) != (width.doubleValue() >= 1180)) {
                String message = roomStatus.getText();
                presentRooms(false);
                roomStatus.setText(message);
            }
        });
        rooms.layoutBoundsProperty()
                .addListener((observable, before, after) -> scheduleCatalogViewport());
        scroll.viewportBoundsProperty()
                .addListener((observable, before, after) -> updateCatalogViewport());
        scroll.vvalueProperty().addListener(o -> updateCatalogViewport());
        moreRooms.setId("more-recent-rooms");
        roomStatus.setText("Đang tải danh sách phòng…");
        roomUpdates = new javafx.animation.Timeline(new javafx.animation.KeyFrame(
                Duration.seconds(2), event -> {
                    if (catalogUpdates == 0 && !loaded) loadRooms(false);
                }));
        manager.readCachedRooms(cached -> {
            if (disposed) return;
            if (cached != null && !loading && !loaded) {
                for (var room : cached.rooms()) catalogRooms.put(room.id(), room);
                moreOnServer = cached.hasMore();
                presentRooms(false);
                roomStatus.setText("Đang hiển thị dữ liệu đã lưu.");
            }
            if (!Boolean.getBoolean("mmr.test.disableCatalog")) {
                connectivity.setCycleCount(javafx.animation.Animation.INDEFINITE);
                connectivity.play();
                checkConnection();
                var focus = catalogRooms.keySet().stream().limit(previewSize()).toList();
                catalogWatch = manager.sfuSession().watchCatalog(
                        update -> javafx.application.Platform.runLater(() -> catalogUpdate(update)), focus, true);
                scheduleCatalogViewport();
            }
            if (!loaded && !loading) {
                // The live catalog normally supplies the first page in the subscription reply.
                if (catalogWatch != null) roomUpdates.playFromStart();
                else loadRooms(false);
            }
        });
    }

    private final javafx.animation.Timeline connectivity = new javafx.animation.Timeline(
            new javafx.animation.KeyFrame(Duration.seconds(20), event -> checkConnection()));

    private void actionsPending(boolean value) {
        create.setDisable(value);
        schedule.setDisable(value);
        rooms.setDisable(value);
        week.setDisable(value);
        moreRooms.setDisable(value);
        body.getTop().setDisable(value);
        javafx.scene.Node submit = lookup("#join-room-submit");
        if (submit != null) submit.setDisable(value);
    }

    private void loadRooms() {
        if (disposed || loading || reopening || joining) return;
        if (catalogWatch == null) {
            loadRooms(false);
            return;
        }
        page.setDisable(true);
        refresh.setDisable(true);
        manager.sfuSession().refreshCatalog().whenComplete((ignored, failure) ->
                javafx.application.Platform.runLater(() -> {
                    if (disposed) return;
                    refresh.setDisable(loading);
                    page.setDisable(loading);
                    if (failure != null) loadRooms(false);
                }));
    }

    private void loadRooms(boolean append) {
        if (disposed || loading || reopening || joining) return;
        loading = true;
        refresh.setDisable(true);
        page.setDisable(true);
        roomStatus.setText("Đang tải danh sách phòng…");
        String token = manager.sessionToken();
        long updatesAtStart = catalogUpdates;
        int offset = append ? catalogRooms.size() : 0;
        int desired = append ? 10 : previewSize();
        manager.runBackgroundRoomRequest(
                () -> {
                    List<RoomInfo> fetched = new ArrayList<>();
                    boolean hasMore = true;
                    while (fetched.size() < desired && hasMore) {
                        int size = Math.min(10, desired - fetched.size());
                        AuthResponse page =
                                manager.authClient()
                                        .listRooms(token, offset + fetched.size(), size);
                        if (!page.success()) return page;
                        fetched.addAll(page.rooms());
                        hasMore = page.hasMoreRooms() && !page.rooms().isEmpty();
                    }
                    return AuthResponse.roomsPage(fetched, hasMore);
                },
                response -> {
                    if (disposed) return;
                    loading = false;
                    refresh.setDisable(false);
                    page.setDisable(false);
                    if (manager.sessionExpired(response)) return;
                    if (catalogUpdates != updatesAtStart) return;
                    if (!response.success()) {
                        roomStatus.setText("Không tải được danh sách phòng.");
                        count.setText("Chưa cập nhật được số phòng");
                        ToastLayer.on(this).error(response.message());
                        return;
                    }
                    if (!append) {
                        catalogRooms.clear();
                        visits.clear();
                    }
                    for (var room : response.rooms()) catalogRooms.put(room.id(), room);
                    moreOnServer = response.hasMoreRooms();
                    presentRooms(true);
                },
                cause -> {
                    if (!disposed) {
                        loading = false;
                        refresh.setDisable(false);
                        page.setDisable(false);
                        if (catalogUpdates != updatesAtStart) return;
                        roomStatus.setText("Mất kết nối khi tải phòng.");
                        connection.setText("○  Mất kết nối");
                        count.setText("Chưa cập nhật được số phòng");
                        ToastLayer.on(this).error(SceneManager.connectionError(cause));
                    }
                });
    }


    private void renderRooms(List<RoomInfo> recent) {
        rooms.getChildren().setAll(recent.stream().map(room -> roomRow(room, false)).toList());
        if (!reopening) roomStatus.setText(recent.isEmpty() ? "Bạn chưa tạo hoặc tham gia phòng nào." : "");
        scheduleCatalogViewport();
    }

    private void updateCatalogViewport() {
        if (disposed || catalogWatch == null) return;
        var viewport = (dialog == null ? scroll : dialog.view).lookup(".viewport");
        var visible = new java.util.LinkedHashSet<Long>();
        if (viewport != null) {
            var bounds = viewport.localToScene(viewport.getBoundsInLocal());
            for (var row : (dialog == null ? rooms : dialog.rows).getChildren())
                if (row.getUserData() instanceof RoomInfo room
                        && row.localToScene(row.getBoundsInLocal()).intersects(bounds)) {
                    visible.add(room.id());
                    if (visible.size() == 100) break;
                }
        }
        if (visible.isEmpty()) catalogRooms.keySet().stream().limit(20).forEach(visible::add);
        catalogWatch.rooms(visible);
    }

    private javafx.scene.Node roomRow(RoomInfo room, boolean full) {
        boolean live = "DANG_HOAT_DONG".equals(room.status()) || "CHO".equals(room.status());
        boolean canReopen =
                "DA_DONG".equals(room.status())
                        && !cleaningRooms.contains(room.id())
                        && manager.authenticatedUser() != null
                        && room.hostId() == manager.authenticatedUser().id();
        var visit = visits.get(room.id());
        Integer total = visit == null ? null : visit.participants();
        if (live || (total == null && room.people() > 0)) total = room.people();
        String status = live ? room.locked() ? "Đang khóa" : "Đang diễn ra" : "Đã kết thúc";
        var meta = Ui.label("●  " + status + (total == null ? "" : "  •  " + total + " người"), "room-state");
        meta.setWrapText(false);
        meta.setMinWidth(0);
        var title = Ui.label(room.name(), "room-title");
        title.setMinWidth(0);
        title.setMaxHeight(43);
        title.setTooltip(new Tooltip(room.name()));
        title.setTextOverrun(OverrunStyle.ELLIPSIS);
        var icon = MeetingKind.of(room.roomType()).badge();
        var action = new IconButton("arrow", cleaningRooms.contains(room.id()) ? "Đang dọn dữ liệu…"
                : canReopen ? "Mở lại phòng" : live ? "Tham gia" : "Đã đóng");
        action.getStyleClass().add("room-arrow");
        action.setId((full ? "dialog-room-action-" : "room-action-") + room.id());
        action.setDisable(!live && !canReopen);
        action.setOnAction(e -> {
            if (joining || reopening || disposed) return;
            if (dialog != null) closeRooms.run();
            if (canReopen) reopen(room);
            else {
                code.setText(room.code());
                pin.clear();
                scroll.setVvalue(0);
                pin.requestFocus();
            }
        });
        Region item;
        if (full) {
            meta.setMinWidth(USE_PREF_SIZE);
            var info = Ui.column(5, title, Ui.label(room.code(), "caption"));
            info.setMinWidth(0);
            HBox.setHgrow(info, Priority.ALWAYS);
            item = Ui.row(12, icon, info, meta, action);
        } else {
            var avatars = Ui.row(-6);
            for (var person : room.participants().stream().limit(4).toList()) {
                if (person.displayName() == null || person.displayName().isBlank()) continue;
                var face = manager.pictures().avatar(person.userId(), person.displayName(), 29);
                Tooltip.install(face, new Tooltip(person.displayName()));
                avatars.getChildren().add(face);
            }
            if (avatars.getChildren().isEmpty()) avatars.getChildren().add(manager.pictures().self(29));
            if (total != null && total > avatars.getChildren().size())
                avatars.getChildren().add(Ui.label("+" + (total - avatars.getChildren().size()), "extra-people"));
            var heading = Ui.row(9, icon, title);
            heading.setMinHeight(43);
            item = Ui.column(8, heading, meta, Ui.spacer(), Ui.row(4, avatars, Ui.spacer(), action));
        }
        item.getStyleClass().addAll("sheet", "room-card");
        if (live) item.getStyleClass().add("live-card");
        item.setMinWidth(0);
        item.setUserData(room);
        return item;
    }

    private void reopen(RoomInfo room) {
        if (disposed || joining || reopening || manager.focusExistingRoom(room.code())) return;
        reopening = true;
        setDisable(true);
        roomStatus.setText("Đang mở lại phòng…");
        manager.requestReopenRoom(
                room.id(),
                reopened -> {
                    if (disposed) return;
                    reopening = false;
                    setDisable(false);
                    pin.clear();
                    manager.preJoin(reopened);
                },
                cause -> {
                    if (disposed) return;
                    reopening = false;
                    setDisable(false);
                    roomStatus.setText("");
                    ToastLayer.on(this).error(SceneManager.connectionError(cause));
                });
    }

    public void tabAction(String label) {
        if (label.equals("Tạo phòng mới")) { create.fire(); return; }
        if (label.equals("Dán liên kết mời")) {
            var link = javafx.scene.input.Clipboard.getSystemClipboard().getString();
            if (link != null && RoomValidation.codeError(RoomValidation.invitationCode(link)) == null)
                code.setText(link);
        }
        code.requestFocus();
        code.selectAll();
    }

    public void dispose() {
        if (catalogWatch != null)
            try {
                catalogWatch.close();
            } catch (Exception ignored) {
            }
        disposed = true;
        if (joining) stopWaiting.run();
        pin.clear();
        art.dispose();
        week.dispose();
        connectivity.stop();
        roomUpdates.stop();
    }
    private static Label fieldError(TextField input) {
        Label detail = Ui.label("", "error-text");
        detail.setId(input.getId() + "-error");
        detail.setWrapText(true);
        detail.setMinWidth(0);
        detail.visibleProperty().bind(detail.textProperty().isNotEmpty());
        detail.managedProperty().bind(detail.visibleProperty());
        input.textProperty().addListener(o -> detail.setText(""));
        return detail;
    }
}
