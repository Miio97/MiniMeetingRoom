package client.UI;

import client.UI.components.Ui;
import client.UI.model.MeetingUiModels;
import client.UI.screens.*;
import client.auth.AuthClient;
import client.auth.DeviceSessionStore;
import client.auth.LobbyCache;
import client.filetransfer.FileTransferClient;
import client.recording.RecordingLibrary;

import common.auth.AuthResponse;
import common.auth.AuthUser;
import common.chat.*;
import common.meeting.*;
import common.room.RoomInfo;

import javafx.animation.FadeTransition;
import javafx.animation.ParallelTransition;
import javafx.animation.PauseTransition;
import javafx.application.Platform;
import javafx.beans.property.ReadOnlyBooleanProperty;
import javafx.beans.property.ReadOnlyBooleanWrapper;
import javafx.scene.Parent;
import javafx.scene.Scene;
import client.UI.components.ToastLayer;
import javafx.stage.Stage;
import javafx.util.Duration;

import java.io.EOFException;
import java.io.IOException;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

/** Điều hướng và dừng animation của màn hình cũ, tránh Timeline chạy ngầm. */
public final class SceneManager {
    RoomTabs tabs;
    Parent tabView;
    String tabTitle, tabCode;
    int unread;
    boolean mentioned;
    public void clearMention() {
        if (mentioned) { mentioned = false; refreshTabs(); }
    }
    public void assistantNotice(String title, String detail, boolean mention, Runnable action) {
        if (closing) return;
        if (roomTab) tabs.assistantNotice(this, title, detail, mention, action);
        else notices().show(title, detail, action);
    }
    private boolean roomTab;

    public Parent currentView() {
        return tabView != null ? tabView : WindowChrome.content(stage.getScene().getRoot());
    }

    public boolean hasRoomTabs() { return roomTab; }
    public boolean hasOpenRooms() { return tabs != null && !tabs.empty(); }
    public void addRoomMenu(javafx.scene.Node anchor) { if (tabs != null) tabs.menu(anchor); }
    public void updateRoomBar() { if (roomTab && !closing && tabs.selected(this)) tabs.layoutBar(); }

    public boolean focusExistingRoom(String code) {
        return tabs != null && tabs.existing(code);
    }

    private SceneManager detachRoom(String title, String code) {
        // Move the admitted connection, including its room ticket, without a second JOIN.
        var child = new SceneManager(stage, authClient, new FileTransferClient(), meetingFactory,
                applicationExit, sessionStore, false);
        child.roomTab = true;
        child.tabs = tabs;
        child.tabTitle = title;
        child.tabCode = code;
        child.authenticatedUser = authenticatedUser;
        child.sessionToken = sessionToken;
        child.sessionExpiresAt = sessionExpiresAt;
        child.emailVerified.set(emailVerified.get());
        child.lobbyCache = lobbyCache;
        child.pictures = pictures;
        child.preferences.putAll(preferences);
        child.appProfile.set(appProfile.get());
        child.sfuSession = sfuSession;
        child.sfuSession.roomProperty().removeListener(meetingListener);
        child.sfuSession.roomProperty().addListener(child.meetingListener);
        child.usingSfuRoom = usingSfuRoom;
        child.roomJoined = roomJoined;
        if (roomInfo != null) child.updateRoom(roomInfo);
        child.mic = child.camera = false;
        sfuSession = null;
        roomJoined = usingSfuRoom = false;
        roomInfo = null;
        pendingRoomId = -1;
        lobby();
        var video = child.sfuSession.video();
        video.audio().requestedProperty().addListener(o -> child.refreshTabs());
        video.screen().requestedProperty().addListener(o -> child.refreshTabs());
        return child;
    }

    public void refreshTabs() { if (!closing && tabs != null) tabs.refresh(this); }

    RoomType tabType = RoomType.MEETING;

    RoomType tabKind() {
        var snapshot = sfuSession == null ? null : sfuSession.snapshot();
        return snapshot != null && snapshot.roomType() != null ? snapshot.roomType() : tabType;
    }

    boolean tabListening() {
        if (closing || !tabs.selected(this) || !hasVideoRoom() || !(tabView instanceof MeetingScreen)) return false;
        var video = sfuSession.video();
        return video.audio().receivingAudio() || video.screen().receivingAudio();
    }

    boolean tabMic() {
        return !closing && sfuSession != null && sfuSession.video().audio().requestedProperty().get()
                && tabs.selected(this);
    }

    boolean tabSharing() {
        return !closing && sfuSession != null && sfuSession.video().screen().requestedProperty().get();
    }

    public boolean tabSelected() { return tabs == null || tabs.selected(this); }

    public boolean backgroundMessage() {
        if (!roomTab || tabs.selected(this)) return false;
        unread++;
        refreshTabs();
        return true;
    }

    java.util.concurrent.CompletableFuture<Void> tabFocus(boolean focused) {
        if (!roomTab || sfuSession == null) return java.util.concurrent.CompletableFuture.completedFuture(null);
        if (tabView instanceof MeetingScreen meeting) meeting.tabActive(focused);
        return sfuSession.video().roomFocus(focused);
    }

    void tabWarning(String message) {
        if (!closing && tabs.selected(this)) notices().warning(message);
    }

    void closeTab() {
        if (leavingSfuRoom || closing) return;
        if (roomJoined && sfuSession != null && !sfuSession.isHost()) {
            var dialog = new javafx.scene.control.Alert(javafx.scene.control.Alert.AlertType.CONFIRMATION);
            dialog.initOwner(stage);
            dialog.setHeaderText("Rời phòng “" + tabTitle + "”?");
            if (dialog.showAndWait().orElse(null) != javafx.scene.control.ButtonType.OK) return;
        }
        leaveRoom(() -> tabs.remove(this), message -> { if (!message.isBlank()) tabWarning(message); });
    }

    java.util.concurrent.CompletableFuture<Void> departTab() {
        if (sfuSession == null) return java.util.concurrent.CompletableFuture.completedFuture(null);
        return sfuSession.leaveForApplicationClose();
    }

    void releaseTab() {
        closing = true;
        dispose();
        tabView = null;
        var session = sfuSession;
        if (session != null) {
            session.roomProperty().removeListener(meetingListener);
            session.leaveForApplicationClose().whenComplete((unused, error) -> session.close());
        }
        authWorker.shutdownNow();
        roomReadWorker.shutdownNow();
        cacheWorker.shutdown();
        fileTransferClient.close();
    }

    private boolean legacyMeetingUi;
    private boolean sidebarCollapsed;

    public boolean sidebarCollapsed() {
        return sidebarCollapsed;
    }

    public void sidebarCollapsed(boolean collapsed) {
        sidebarCollapsed = collapsed;
    }

    private final Stage stage;
    private boolean roomWindowExpanded;
    private Runnable placeWindow = () -> {};
    private Runnable cleanup = () -> {};
    private ParallelTransition transition;
    private final AuthClient authClient;
    private final DeviceSessionStore sessionStore;
    private boolean initialSessionChecked;
    private final java.util.Set<String> restoringTokens =
            java.util.concurrent.ConcurrentHashMap.newKeySet();
    private final FileTransferClient fileTransferClient;
    private final Runnable applicationExit;
    private final ExecutorService authWorker =
            Executors.newSingleThreadExecutor(
                    runnable -> {
                        Thread worker = new Thread(runnable, "mini-meeting-auth");
                        worker.setDaemon(true);
                        return worker;
                    });
    private final java.util.concurrent.ThreadPoolExecutor roomReadWorker =
            new java.util.concurrent.ThreadPoolExecutor(
                    1,
                    1,
                    0,
                    java.util.concurrent.TimeUnit.SECONDS,
                    new java.util.concurrent.ArrayBlockingQueue<>(2),
                    Thread.ofPlatform().daemon().name("mini-meeting-room-read").factory());
    private final ExecutorService cacheWorker = Executors.newSingleThreadExecutor(
            Thread.ofPlatform().daemon().name("mini-meeting-cache").factory());
    private volatile LobbyCache lobbyCache;
    private client.UI.components.ProfilePictures pictures;

    public client.UI.components.ProfilePictures pictures() {
        if (pictures == null) pictures = new client.UI.components.ProfilePictures(this, lobbyCache);
        return pictures;
    }

    public void readCachedRooms(Consumer<LobbyCache.Rooms> show) {
        LobbyCache owner = lobbyCache;
        CompletableFuture.supplyAsync(owner::rooms, cacheWorker).thenAcceptAsync(page -> {
            if (!closing && owner == lobbyCache) show.accept(page);
        }, Platform::runLater);
    }

    public void cacheRecentRooms(java.util.List<RoomInfo> rooms, boolean hasMore) {
        LobbyCache owner = lobbyCache;
        cacheWorker.execute(() -> owner.saveRooms(rooms, hasMore));
    }

    public CompletableFuture<ScheduledMeeting.Board> scheduleView(java.time.LocalDate date, boolean refresh) {
        var session = sfuSession();
        LobbyCache owner = lobbyCache;
        return CompletableFuture.supplyAsync(() -> refresh ? null : owner.schedule(date), cacheWorker)
                .thenCompose(cached -> cached != null ? CompletableFuture.completedFuture(cached)
                        : session.scheduleView(date).thenApplyAsync(board -> {
                            if (owner == lobbyCache) owner.saveSchedule(board);
                            return board;
                        }, cacheWorker));
    }

    public void invalidateSchedule() {
        LobbyCache owner = lobbyCache;
        cacheWorker.execute(owner::invalidateSchedule);
    }

    private final ReadOnlyBooleanWrapper logoutPending = new ReadOnlyBooleanWrapper();
    private client.UI.dialogs.AccountPasswordResetDialog passwordRecovery;
    private AuthUser authenticatedUser;
    private String sessionToken;
    private java.time.Instant sessionExpiresAt;
    private client.meeting.MeetingSession sfuSession;
    private final java.util.function.BiFunction<
                    String, java.time.Instant, client.meeting.MeetingSession>
            meetingFactory;
    private boolean usingSfuRoom, leavingSfuRoom;
    private final javafx.beans.value.ChangeListener<common.meeting.RoomSnapshot> meetingListener =
            (observable, before, after) -> meetingChanged(after);

    private void meetingChanged(common.meeting.RoomSnapshot after) {
        if (!usingSfuRoom || closing) return;
        if (after != null && after.collaborationRoom() != null)
            updateRoom(after.collaborationRoom());
        else if (after == null && !leavingSfuRoom && roomJoined) {
            if (sfuSession != null) endReason = sfuSession.noticeProperty().get();
            int count = roomInfo == null ? 0 : roomInfo.people();
            long seconds = sfuSession == null ? 0 : sfuSession.elapsedSeconds();
            roomJoined = false;
            pendingRoomId = -1;
            usingSfuRoom = false;
            ended(seconds, count);
        }
    }

    private volatile String pendingToken;
    private volatile long pendingRoomId = -1;
    private volatile boolean closing;
    private volatile boolean closed;
    private PauseTransition closeDeadline;
    private MeetingUiModels.Room room = MeetingUiModels.emptyRoom();
    private RoomInfo roomInfo;
    private boolean roomJoined;
    private volatile RoomResponse meetingState;
    private volatile RoomResponse pendingMeetingState;
    private String endReason = "";

    public String endReason() {
        return endReason;
    }

    public RoomResponse meetingState() {
        return meetingState;
    }

    public void enterRoom(RoomResponse response, String pin) {
        if (!hasSession() || response.pending() || response.room() == null) return;
        updateMeeting(response);
        roomInfo =
                new RoomInfo(
                        response.room().id(),
                        response.room().name(),
                        response.room().code(),
                        response.members().stream()
                                .filter(Participant::host)
                                .mapToLong(Participant::userId)
                                .findFirst()
                                .orElse(authenticatedUser.id()),
                        java.time.Instant.now().toString(),
                        "DANG_HOAT_DONG",
                        response.room().locked(),
                        response.room().capacity(),
                        response.members().size(),
                        response.members().stream()
                                .map(
                                        person ->
                                                new common.room.RoomParticipant(
                                                        person.userId(),
                                                        person.name(),
                                                        person.host() ? "CHU_PHONG" : "THANH_VIEN"))
                                .toList());
        room =
                new MeetingUiModels.Room(
                        response.room().name(),
                        response.room().code(),
                        Math.max(1, response.members().size()),
                        "",
                        pin);
        meeting();
    }

    public void updateMeeting(RoomResponse response) {
        meetingState = response;
        pendingMeetingState = null;
        locked = response.room().locked();
        response.members().stream()
                .filter(person -> person.userId() == authenticatedUser.id())
                .findFirst()
                .ifPresent(
                        person -> {
                            mic = person.microphone();
                            camera = person.camera();
                        });
    }

    public RoomRequest roomCommand(String action, long target) {
        if (hasVideoRoom())
            return RoomRequest.command(
                    action, sessionToken, roomInfo.id(), sfuSession.selfParticipantId(), target);
        RoomResponse state = meetingState;
        return RoomRequest.command(action, sessionToken, state.room().id(), state.ticket(), target);
    }

    public void runMeetingRequest(
            RoomRequest request, Consumer<RoomResponse> success, Consumer<Throwable> failure) {
        if (closing) return;
        boolean signalingRequest = usingSfuRoom;
        authWorker.execute(
                () -> {
                    try {
                        RoomResponse response = authClient.meeting(signalingRequest ? request.withoutMembers() : request);
                        if (!signalingRequest && response.success() && response.ticket() != null)
                            pendingMeetingState = response;
                        if (closing) {
                            if (!signalingRequest) releaseMeetingQuietly(response, request.token());
                            return;
                        }
                        Platform.runLater(
                                () -> {
                                    if (!closing) success.accept(response);
                                    else if (!signalingRequest)
                                        releaseRoom(response, request.token());
                                });
                    } catch (Exception error) {
                        Platform.runLater(
                                () -> {
                                    if (!closing) failure.accept(error);
                                });
                    }
                });
    }

    public void leaveRoomQuietly() {
        RoomResponse state = meetingState;
        String token = sessionToken;
        meetingState = null;
        releaseRoom(state, token);
    }

    public void runChatRequest(
            ChatRequest request, Consumer<ChatResponse> success, Consumer<Throwable> failure) {
        if (closing) return;
        authWorker.execute(
                () -> {
                    try {
                        ChatResponse response = authClient.chat(request);
                        Platform.runLater(
                                () -> {
                                    if (!closing) success.accept(response);
                                });
                    } catch (Exception error) {
                        Platform.runLater(
                                () -> {
                                    if (!closing) failure.accept(error);
                                });
                    }
                });
    }

    public void releaseRoom(RoomResponse state, String token) {
        if (state != null
                && state.room() != null
                && !state.room().closed()
                && state.ticket() != null
                && !authWorker.isShutdown())
            authWorker.execute(
                    () -> {
                        try {
                            authClient.meeting(
                                    RoomRequest.command(
                                            "ROOM_LEAVE",
                                            token,
                                            state.room().id(),
                                            state.ticket(),
                                            0));
                        } catch (IOException ignored) {
                        }
                    });
    }

    private boolean mic = true, camera = true, locked;
    private final java.util.Map<String, String> preferences = new java.util.HashMap<>();

    public String preference(String key, String fallback) {
        return preferences.getOrDefault(key, fallback);
    }

    public void preferenceSet(String key, String value) {
        preferences.put(key, value);
    }

    public SceneManager(Stage stage) {
        this(
                stage,
                new AuthClient(),
                new FileTransferClient(),
                client.meeting.MeetingSession::new,
                Platform::exit,
                DeviceSessionStore.local());
    }

    SceneManager(Stage stage, AuthClient authClient) {
        this(stage, authClient, new FileTransferClient());
    }

    SceneManager(Stage stage, AuthClient authClient, boolean legacy) {
        this(stage, authClient);
        legacyMeetingUi = legacy;
    }

    SceneManager(Stage stage, AuthClient authClient, FileTransferClient fileTransferClient) {
        // Explicitly injected legacy transport retained for compatibility tests and old rooms.
        this(stage, authClient, fileTransferClient, null);
    }

    public SceneManager(
            Stage stage,
            AuthClient authClient,
            FileTransferClient fileTransferClient,
            java.util.function.BiFunction<String, java.time.Instant, client.meeting.MeetingSession>
                    meetingFactory) {
        this(stage, authClient, fileTransferClient, meetingFactory, Platform::exit);
    }

    SceneManager(
            Stage stage,
            AuthClient authClient,
            FileTransferClient fileTransferClient,
            java.util.function.BiFunction<String, java.time.Instant, client.meeting.MeetingSession>
                    meetingFactory,
            Runnable applicationExit) {
        this(
                stage,
                authClient,
                fileTransferClient,
                meetingFactory,
                applicationExit,
                DeviceSessionStore.noop());
    }

    public SceneManager(
            Stage stage,
            AuthClient authClient,
            FileTransferClient fileTransferClient,
            java.util.function.BiFunction<String, java.time.Instant, client.meeting.MeetingSession>
                    meetingFactory,
            DeviceSessionStore sessionStore) {
        this(stage, authClient, fileTransferClient, meetingFactory, Platform::exit, sessionStore);
    }

    SceneManager(
            Stage stage,
            AuthClient authClient,
            FileTransferClient fileTransferClient,
            java.util.function.BiFunction<String, java.time.Instant, client.meeting.MeetingSession>
                    meetingFactory,
            Runnable applicationExit,
            DeviceSessionStore sessionStore) {
        this(stage, authClient, fileTransferClient, meetingFactory, applicationExit, sessionStore, true);
    }

    private SceneManager(Stage stage, AuthClient authClient, FileTransferClient fileTransferClient,
            java.util.function.BiFunction<String, java.time.Instant, client.meeting.MeetingSession> meetingFactory,
            Runnable applicationExit, DeviceSessionStore sessionStore, boolean windowOwner) {
        this.stage = java.util.Objects.requireNonNull(stage);
        this.authClient = java.util.Objects.requireNonNull(authClient);
        this.fileTransferClient = java.util.Objects.requireNonNull(fileTransferClient);
        this.meetingFactory = meetingFactory;
        this.applicationExit = java.util.Objects.requireNonNull(applicationExit);
        this.sessionStore = java.util.Objects.requireNonNull(sessionStore);
        if (windowOwner) stage.addEventHandler(
                javafx.stage.WindowEvent.WINDOW_SHOWN,
                event -> Platform.runLater(() -> placeWindow.run()));
    }

    public Stage stage() {
        return stage;
    }

    public AuthClient authClient() {
        return authClient;
    }

    public String clientInfo() throws IOException {
        return sessionStore.clientInfo();
    }

    public java.util.List<DeviceSessionStore.SavedSession> savedSessions() {
        try {
            return sessionStore.listSessions();
        } catch (IOException failure) {
            storageFailure();
            return java.util.List.of();
        }
    }

    public void removeSavedToken(String token) {
        storeChange(() -> sessionStore.removeToken(token));
    }

    @FunctionalInterface
    private interface StoreChange {
        void run() throws IOException;
    }

    private void storeChange(StoreChange change) {
        try {
            change.run();
        } catch (IOException failure) {
            storageFailure();
        }
    }

    private void storageFailure() {
        Platform.runLater(
                () -> {
                    if (closing) return;
                    notices().error("Không thể cập nhật phiên đã lưu. Kiểm tra quyền đọc/ghi tệp phiên trên thiết bị rồi thử lại.");
                });
    }

    public void resumeSavedSession(
            DeviceSessionStore.SavedSession saved,
            Consumer<AuthResponse> success,
            Consumer<Throwable> failure) {
        restoringTokens.add(saved.token());
        runAuthRequest(
                () -> authClient.resumeSession(saved.token(), sessionStore.clientInfo()),
                response -> {
                    restoringTokens.remove(saved.token());
                    success.accept(response);
                },
                error -> {
                    restoringTokens.remove(saved.token());
                    failure.accept(error);
                });
    }

    public FileTransferClient fileTransferClient() {
        return fileTransferClient;
    }

    public String sessionToken() {
        return sessionToken;
    }

    public RoomInfo roomInfo() {
        return roomInfo;
    }

    /** File sharing uses the same authoritative room snapshot as the room controls. */
    public RoomInfo serverRoom() {
        return roomJoined || meetingState != null ? roomInfo : null;
    }

    public boolean isRoomJoined() {
        return roomJoined;
    }

    public boolean sessionExpired(AuthResponse response) {
        if (!"SESSION_EXPIRED".equals(response.code())) return false;
        for (javafx.stage.Window owned : java.util.List.copyOf(javafx.stage.Window.getWindows())) {
            if ((owned instanceof Stage dialog && dialog.getOwner() == stage)
                    || (owned instanceof javafx.stage.PopupWindow popup
                            && popup.getOwnerWindow() == stage)) owned.hide();
        }
        removeSavedToken(sessionToken);
        clearSession();
        auth();
        return true;
    }

    /** Cập nhật phần trình bày từ snapshot của server; không giữ PIN trên client. */
    public void updateRoom(RoomInfo next) {
        LobbyCache owner = lobbyCache;
        // The signaling lobby reconciles its cached preview when the user returns from a meeting.
        if (!usesSignalingRooms() && owner != null && !next.equals(roomInfo))
            cacheWorker.execute(owner::invalidateRooms);
        roomInfo = java.util.Objects.requireNonNull(next);
        room =
                new MeetingUiModels.Room(
                        next.name(),
                        next.code(),
                        Math.max(1, next.people()),
                        next.createdAt(),
                        "");
        locked = next.locked();
    }

    public void leaveRoom(Runnable success, Consumer<String> failure) {
        if (!roomJoined || roomInfo == null) {
            success.run();
            return;
        }
        if (usingSfuRoom && sfuSession != null) {
            var session = sfuSession;
            client.UI.dialogs.HostLeaveDialog.Choice choice = null;
            if (session.isHost()) {
                var dialog =
                        new client.UI.dialogs.HostLeaveDialog(
                                stage, session.snapshot(), session.selfParticipantId());
                javafx.beans.value.ChangeListener<common.meeting.RoomSnapshot> changed =
                        (observable, before, after) -> {
                            if (after == null || !session.isHost()) dialog.close();
                        };
                session.roomProperty().addListener(changed);
                java.util.Optional<client.UI.dialogs.HostLeaveDialog.Choice> selected;
                try {
                    selected = dialog.showAndWait();
                } finally {
                    session.roomProperty().removeListener(changed);
                }
                if (selected.isEmpty()) {
                    failure.accept("");
                    return;
                }
                choice = selected.get();
            }
            if (closing || sfuSession != session || session.snapshot() == null) {
                failure.accept("Phòng đã thay đổi. Vui lòng thử lại.");
                return;
            }
            leavingSfuRoom = true;
            Parent leavingView = currentView();
            if (leavingView instanceof MeetingScreen meeting) meeting.pauseFileTransfers();
            var leaving =
                    choice == null
                            ? session.leave(null, false)
                            : session.leave(choice.successorParticipantId(), choice.closeRoom());
            leaving.whenComplete(
                    (value, error) ->
                            Platform.runLater(
                                    () -> {
                                        if (closing) return;
                                        if (error != null && session.snapshot() != null) {
                                            session.refresh();
                                            leavingSfuRoom = false;
                                            restoreRoomFiles(leavingView);
                                            failure.accept(connectionError(error));
                                            return;
                                        }
                                        leavingSfuRoom = false;
                                        roomJoined = false;
                                        pendingRoomId = -1;
                                        closeSfuSession();
                                        success.run();
                                    }));
            return;
        }
        String token = sessionToken;
        long id = roomInfo.id();
        Parent leavingView = currentView();
        if (leavingView instanceof MeetingScreen meeting) meeting.pauseFileTransfers();
        runAuthRequest(
                () -> authClient.leaveRoom(token, id),
                response -> {
                    if (response.success()) {
                        roomJoined = false;
                        pendingRoomId = -1;
                        if (response.room() != null) updateRoom(response.room());
                        success.run();
                    } else if (!sessionExpired(response)) {
                        restoreRoomFiles(leavingView);
                        failure.accept(response.message());
                    }
                },
                error -> {
                    restoreRoomFiles(leavingView);
                    failure.accept(connectionError(error));
                });
    }

    private void restoreRoomFiles(Parent view) {
        if (currentView() == view
                && view instanceof MeetingScreen meeting
                && roomJoined) meeting.restoreFileTransfers();
    }

    public AuthUser authenticatedUser() {
        return authenticatedUser;
    }

    public String user() {
        return authenticatedUser == null ? "" : authenticatedUser.displayName();
    }

    public String username() {
        return authenticatedUser == null ? "" : authenticatedUser.username();
    }

    public String email() {
        return authenticatedUser == null || authenticatedUser.email() == null
                ? ""
                : authenticatedUser.email();
    }

    private final ReadOnlyBooleanWrapper emailVerified = new ReadOnlyBooleanWrapper(false);

    public boolean emailVerified() {
        return emailVerified.get();
    }

    public ReadOnlyBooleanProperty emailVerifiedProperty() {
        return emailVerified.getReadOnlyProperty();
    }

    public void updateAccount(AuthUser user) {
        if (authenticatedUser == null || user == null || user.id() != authenticatedUser.id())
            throw new IllegalArgumentException("Thông tin tài khoản không khớp phiên đăng nhập.");
        authenticatedUser = user;
        emailVerified.set(user.emailVerified());
        storeChange(() -> sessionStore.updateUser(user));
    }

    public ReadOnlyBooleanProperty logoutPendingProperty() {
        return logoutPending.getReadOnlyProperty();
    }

    public void acceptSession(AuthResponse response) {
        if (!response.success()
                || response.user() == null
                || response.token() == null
                || response.token().isBlank()) {
            throw new IllegalArgumentException("Phiên đăng nhập không hợp lệ.");
        }
        if (sessionToken != null && !java.util.Objects.equals(sessionToken, response.token()))
            closeSfuSession();
        String server = null;
        try {
            if (sessionStore.isPersistent()) server = authClient.cacheServer();
        } catch (IOException unavailable) {
            // Display data can still be cached in memory.
        }
        pictures = null;
        lobbyCache = sessionStore.lobbyCache(server, response.user().id());
        cacheWorker.execute(lobbyCache::load);
        authenticatedUser = response.user();
        recordingLibrary = RecordingLibrary.local(authenticatedUser.id());
        localVideos.clear();
        sessionToken = response.token();
        pendingToken = null;
        emailVerified.set(authenticatedUser.emailVerified());
        sessionExpiresAt =
                response.expiresAt() == null
                        ? java.time.Instant.EPOCH
                        : java.time.Instant.parse(response.expiresAt());
        storeChange(
                () ->
                        sessionStore.saveSession(
                                authenticatedUser, sessionToken, sessionExpiresAt, true));
    }

    /** Gửi mạng ngoài luồng JavaFX; chỉ cập nhật màn hình khi ứng dụng còn hoạt động. */
    public void runAuthRequest(
            Callable<AuthResponse> request,
            Consumer<AuthResponse> success,
            Consumer<Throwable> failure) {
        if (closing) return;
        // Capture FX-owned session state before the worker starts; window close can clear it
        // concurrently.
        long requestUserId = authenticatedUser == null ? -1 : authenticatedUser.id();
        String requestToken = sessionToken;
        authWorker.execute(
                () -> {
                    try {
                        AuthResponse response = request.call();
                        boolean restoringSavedToken =
                                response.token() != null
                                        && restoringTokens.contains(response.token());
                        if (response.token() != null
                                && !response.token().isBlank()
                                && !restoringSavedToken) pendingToken = response.token();
                        if (response.success()
                                && response.room() != null
                                && requestUserId > 0
                                && response.room().participants().stream()
                                        .anyMatch(p -> p.userId() == requestUserId)) {
                            pendingRoomId = response.room().id();
                        }
                        if (closing) {
                            if (response.success() && response.room() != null)
                                leaveQuietly(requestToken, response.room().id());
                            if (!restoringSavedToken) revokeQuietly(response.token());
                            pendingToken = null;
                            return;
                        }
                        Platform.runLater(
                                () -> {
                                    if (!closing) success.accept(response);
                                });
                    } catch (Exception error) {
                        if (!closing)
                            Platform.runLater(
                                    () -> {
                                        if (!closing) failure.accept(error);
                                    });
                    }
                });
    }

    /** Read-only polling does not queue ahead of login/join/leave/logout actions. */
    public void runBackgroundRoomRequest(
            Callable<AuthResponse> request,
            Consumer<AuthResponse> success,
            Consumer<Throwable> failure) {
        if (closing) return;
        String ownerToken = sessionToken;
        try {
            roomReadWorker.execute(
                    () -> {
                        if (closing) return;
                        try {
                            AuthResponse response = request.call();
                            Platform.runLater(
                                    () -> {
                                        if (!closing
                                                && java.util.Objects.equals(
                                                        ownerToken, sessionToken))
                                            success.accept(response);
                                    });
                        } catch (Exception error) {
                            Platform.runLater(
                                    () -> {
                                        if (!closing
                                                && java.util.Objects.equals(
                                                        ownerToken, sessionToken))
                                            failure.accept(error);
                                    });
                        }
                    });
        } catch (java.util.concurrent.RejectedExecutionException busy) {
            failure.accept(new IOException("Đang cập nhật phòng. Vui lòng thử lại."));
        }
    }

    public static String connectionError(Throwable error) {
        error = unwrap(error);
        if (error instanceof client.auth.RoomException room
                && "DEVICE_REPLACED".equals(room.code()))
            return "Tài khoản đã vào phòng trên thiết bị khác. Hãy đăng nhập lại để chuyển phòng về"
                    + " thiết bị này.";
        if (error instanceof common.signaling.SignalException signal)
            return switch (signal.code()) {
                case "DEVICE_REPLACED" ->
                        "Tài khoản đã vào phòng trên thiết bị khác. Hãy đăng nhập lại để chuyển"
                                + " phòng về thiết bị này.";
                case "APPROVAL_PENDING" -> "Đang chờ chủ phòng duyệt.";
                case "ADMISSION_EXPIRED" ->
                        "Yêu cầu chờ đã hết hạn sau 5 phút. Bạn có thể gửi lại.";
                case "ADMISSION_FORBIDDEN" ->
                        "Yêu cầu chờ không thuộc kết nối hiện tại. Hãy tham gia lại.";
                case "SERVER_UPDATE_REQUIRED" ->
                        "Máy chủ đang chạy bản cũ. Hãy cập nhật và khởi động lại server rồi tham"
                                + " gia lại.";
                case "HOST_DECISION_REQUIRED" ->
                        "Bạn đang là chủ phòng. Hãy chọn người kế nhiệm hoặc đóng phòng khi rời.";
                case "PARTICIPANT_NOT_FOUND" ->
                        "Thành viên hoặc yêu cầu chờ không còn tồn tại. Vui lòng chọn lại.";
                case "PIN_RATE_LIMIT" ->
                        "Bạn đã thử PIN quá nhiều lần. Vui lòng chờ một phút rồi thử lại.";
                case "ROOM_NOT_ACTIVE" -> "Phòng đã đóng hoặc không còn hoạt động.";
                case "ADMISSION_REJECTED" -> "Chủ phòng đã từ chối yêu cầu tham gia.";
                case "QUEUE_FULL" -> "Danh sách chờ đã đầy.";
                case "INVITATION_EXPIRED" -> "Lời mời đã hết hạn. Hãy nhờ chủ phòng mời lại.";
                case "PIN_ALREADY_SET" -> "PIN đã được cập nhật. Hãy bấm Xem PIN.";
                case "PIN_KEY_UNAVAILABLE" -> "Máy chủ không đọc được PIN đã mã hóa.";
                case "PIN_UNAVAILABLE" -> "Không thể xem lại PIN của phòng này.";
                case "WRONG_PIN" -> "PIN phòng không đúng.";
                case "P2P_FILE_UNAVAILABLE" ->
                        "Tệp không còn được chia sẻ. Hãy liên hệ người gửi.";
                case "P2P_FILE_LIMIT" -> "Phòng đã đạt giới hạn chia sẻ tệp trực tiếp.";
                case "SCHEDULE_SCHEMA_REQUIRED" -> "Máy chủ chưa cập nhật cơ sở dữ liệu lịch hẹn.";
                case "SCHEDULE_SLOT_UNAVAILABLE" -> "Khung giờ này đã hết hạn. Hãy làm mới danh sách giờ.";
                case "SCHEDULE_NOT_FOUND" -> "Không tìm thấy lịch hẹn của bạn.";
                case "SCHEDULE_EMAIL_REQUIRED" -> "Hãy xác thực email tài khoản trước khi đặt lịch.";
                case "SCHEDULE_TIME_CONFLICT" -> "Bạn đã có lịch hẹn vào giờ bắt đầu này.";
                case "SCHEDULE_LIMIT_EXCEEDED" -> "Bạn đã đạt giới hạn lịch hẹn.";
                case "SCHEDULE_TOO_EARLY" -> "Phòng sẽ mở từ giờ bắt đầu đã đặt.";
                case "SCHEDULE_EXPIRED" -> "Đã hết thời hạn mở lịch hẹn. Hãy đặt lịch mới.";
                case "SCHEDULE_ALREADY_OPENED" -> "Phòng này đã được mở. Hãy xem trong lịch sử phòng.";
                case "ROOM_TAB_LIMIT" -> "Bạn có thể mở tối đa 5 phòng.";
                case "ROOM_FULL" -> "Phòng đã đủ số người tham gia.";
                case "ROOM_LOCKED" -> "Phòng đang khóa.";
                case "ROOM_NOT_FOUND" -> "Không tìm thấy phòng đang hoạt động.";
                case "ROOM_CLOSED" -> "Phòng đã kết thúc. Chủ phòng có thể mở lại phòng.";
                case "ROOM_ALREADY_ACTIVE" ->
                        "Phòng đã được mở. Hãy làm mới danh sách và tham gia phòng.";
                case "ROOM_NOT_STARTED" -> "Chủ phòng chưa vào phòng. Vui lòng thử lại sau.";
                case "HOST_REQUIRED" -> "Chỉ chủ phòng mới được thực hiện thao tác này.";
                case "WB_FORBIDDEN" -> "Bạn không có quyền chỉnh sửa bảng trắng.";
                case "HISTORY_UNAVAILABLE" ->
                        "Máy chủ đang lưu trạng thái phòng. Vui lòng thử lại sau.";
                case "MAINTENANCE" -> "Hệ thống đang bảo trì. Vui lòng thử lại sau.";
                case "SERVER_CAPACITY" -> "Đã đạt giới hạn số phòng đang mở.";
                case "SFU_UNAVAILABLE" -> "Hiện không có SFU nhận phòng mới. Bạn có thể tạo phòng Cá nhân.";
                case "SFU_DRAINING" -> "Máy chủ của phòng đang tạm ngừng nhận thêm người.";
                case "BACKEND_DRAINING" -> "Máy chủ đang tạm ngừng mở phòng và nhận người mới.";
                case "ROOM_CLEANING" -> "Đang dọn dữ liệu phòng. Có thể mở lại ngay khi hoàn tất.";
                case "ROOM_CLEANUP_OWNER_REQUIRED" ->
                        "Phòng legacy cũ chưa xác định server quản lý. Cần xác nhận quyền quản lý"
                                + " trước khi dọn và mở lại.";
                case "DATABASE_UNAVAILABLE" ->
                        "Database tạm gián đoạn. Thao tác chưa được xác nhận; vui lòng thử lại"
                                + " sau.";
                case "CHAT_OUTCOME_UNKNOWN" ->
                        "Chưa xác định được kết quả gửi. Không gửi lại thành tin mới để tránh"
                                + " trùng.";
                case "REQUEST_ALREADY_ENDED" ->
                        "Lượt mở hoặc tham gia phòng này đã kết thúc. Hãy làm mới danh sách và thử"
                                + " lại.";
                case "REQUEST_EXPIRED" -> "Yêu cầu mở phòng đã hết hạn. Vui lòng thử lại.";
                case "STALE_ROOM" -> "Phòng đã được mở lại. Hãy tham gia lại từ sảnh.";
                case "SESSION_INVALID" -> "Phiên đăng nhập không còn hợp lệ. Hãy đăng nhập lại.";
                case "ALREADY_JOINED", "ALREADY_IN_ROOM" ->
                        "Tài khoản đã tham gia phòng trên kết nối khác.";
                case "INVALID_ROOM" -> "Tên hoặc loại phòng không hợp lệ.";
                default -> "Kết nối phòng chưa hoàn tất. Kiểm tra máy chủ và thử lại.";
            };
        if (error instanceof SocketTimeoutException)
            return "Máy chủ phản hồi quá lâu. Vui lòng thử lại.";
        if (error instanceof UnknownHostException)
            return "Không tìm thấy máy chủ. Kiểm tra địa chỉ trong config/auth-client.properties.";
        if (error instanceof SocketException || error instanceof EOFException)
            return "Kết nối máy chủ bị gián đoạn. Vui lòng thử lại.";
        if (error instanceof IOException
                && error.getMessage() != null
                && !error.getMessage().isBlank()) return error.getMessage();
        return "Không thể kết nối máy chủ. Kiểm tra kết nối và khởi động server rồi thử lại.";
    }

    public void logout() {
        performLogout();
    }

    public void switchAccount() {
        if (closing || logoutPending.get()) return;
        logoutPending.set(true);
        if (roomJoined) {
            leaveRoom(
                    this::completeAccountSwitch,
                    message -> {
                        logoutPending.set(false);
                        if (message != null && !message.isBlank()) logoutError(message);
                    });
        } else completeAccountSwitch();
    }

    private void completeAccountSwitch() {
        if (closing) return;
        storeChange(sessionStore::clearActiveAccount);
        // Legacy room channels also need a leave; the login itself remains valid.
        leaveRoomQuietly();
        clearSession();
        logoutPending.set(false);
        auth();
    }

    /** Settings recovery proves the saved email by OTP and keeps the current server session. */
    public void forgotPassword() {
        if (closing || logoutPending.get()) return;
        if (sessionToken == null) {
            auth();
            openPasswordReset();
            return;
        }
        if (passwordRecovery != null && passwordRecovery.isShowing()) return;
        passwordRecovery = new client.UI.dialogs.AccountPasswordResetDialog(this);
        passwordRecovery.show();
    }

    private void openPasswordReset() {
        if (!closing
                && stage.getScene() != null
                && currentView() instanceof AuthScreen screen)
            screen.showPasswordReset();
    }

    private void performLogout() {
        if (closing || logoutPending.get()) return;
        if (sessionToken == null) {
            clearSession();
            auth();
            return;
        }
        boolean videoWasOpen = hasVideoRoom();
        closeSfuSession();
        logoutPending.set(true);
        currentView().setDisable(true);
        String token = sessionToken;
        long joinedId = roomJoined && roomInfo != null ? roomInfo.id() : -1;
        java.util.concurrent.atomic.AtomicBoolean leftRoom =
                new java.util.concurrent.atomic.AtomicBoolean();
        leftRoom.set(videoWasOpen);
        // Stop file sockets and polling before the membership/session is revoked.
        dispose();
        runAuthRequest(
                () -> {
                    if (joinedId > 0) {
                        AuthResponse leave = authClient.leaveRoom(token, joinedId);
                        if (!leave.success()) return leave;
                        leftRoom.set(true);
                    }
                    return authClient.logout(token);
                },
                response -> {
                    logoutPending.set(false);
                    currentView().setDisable(false);
                    if (leftRoom.get()) {
                        roomJoined = false;
                        pendingRoomId = -1;
                    }
                    if (sessionExpired(response)) return;
                    if (response.success()) {
                        removeSavedToken(token);
                        clearSession();
                        auth();
                    } else {
                        restoreAfterLogoutFailure(leftRoom.get());
                        logoutError(response.message());
                    }
                },
                error -> {
                    logoutPending.set(false);
                    currentView().setDisable(false);
                    if (leftRoom.get()) {
                        roomJoined = false;
                        pendingRoomId = -1;
                    }
                    restoreAfterLogoutFailure(leftRoom.get());
                    logoutError(connectionError(error));
                });
    }

    private void restoreAfterLogoutFailure(boolean roomLeft) {
        if (roomLeft) {
            lobby();
            return;
        }
        Parent current = currentView();
        if (current instanceof client.UI.admin.AdminScreen) {
            var session = sfuSession();
            var admin = new client.UI.admin.AdminScreen(session, appProfile.get(), user(), this::logout);
            show(admin, 1380, 860, true, admin::dispose);
        } else if (current instanceof MeetingScreen && roomJoined) meeting();
        else if (current instanceof PreJoinScreen && roomJoined) preJoin(roomInfo);
        else if (current instanceof LobbyScreen) lobby();
        else if (current instanceof ExploreWorkspace) explore();
        else if (current instanceof SettingsScreen) settingsAccount();
    }

    private void logoutError(String message) {
        notices().error((message == null ? "Không thể thu hồi phiên trên máy chủ." : message)
                + " Phiên đăng nhập vẫn được giữ lại. Vui lòng thử đăng xuất lại.");
    }

    private void clearSession() {
        if (tabs != null && !roomTab) {
            tabs.shutdown();
            tabs = null;
            tabView = null;
        }
        appProfile.set(new com.google.gson.JsonObject());
        client.UI.admin.ApplicationProfile.clear();
        stage.setTitle("Mini Meeting Room");
        logoutPending.set(false);
        lobbyCache = null;
        pictures = null;
        closeSfuSession();
        sessionExpiresAt = null;
        authenticatedUser = null;
        recordingLibrary = null;
        localVideos.clear();
        sessionToken = null;
        preferences.clear();
        meetingState = null;
        pendingMeetingState = null;
        emailVerified.set(false);
        roomInfo = null;
        roomJoined = false;
        pendingRoomId = -1;
        mic = true;
        camera = true;
        locked = false;
        room = MeetingUiModels.emptyRoom();
    }

    /** Rời phòng có xác nhận trước khi đóng transport và thu hồi phiên đăng nhập. */
    public void closeApplication() {
        if (closing) return;
        closing = true;
        String token = sessionToken;
        long joinedId = roomJoined && roomInfo != null ? roomInfo.id() : -1;
        RoomResponse legacyState = meetingState;
        boolean signalingRoom = usingSfuRoom || sfuSession != null && sfuSession.snapshot() != null;
        var homeDeparture =
                sfuSession == null
                        ? java.util.concurrent.CompletableFuture.<Void>completedFuture(null)
                        : sfuSession.leaveForApplicationClose();
        var departure = tabs == null ? homeDeparture
                : java.util.concurrent.CompletableFuture.allOf(homeDeparture, tabs.leaveAll());
        dispose();
        if (stage.getScene() != null) {
            currentView().setDisable(true);
            if (currentView() instanceof AuthScreen auth) auth.clearSecrets();
        }
        // Leave the room and flush local MP4s concurrently. Keep FX alive for a pending start.
        var saves = recordingLibrary == null ? CompletableFuture.completedFuture(null)
                : recordingLibrary.pendingSaves();
        closeDeadline = new PauseTransition(Duration.seconds(saves.isDone() ? 15 : 20));
        closeDeadline.setOnFinished(event -> finishClose());
        closeDeadline.play();
        authWorker.execute(
                () -> {
                    try {
                        departure.get(10, java.util.concurrent.TimeUnit.SECONDS);
                    } catch (InterruptedException interrupted) {
                        Thread.currentThread().interrupt();
                    } catch (java.util.concurrent.ExecutionException
                            | java.util.concurrent.TimeoutException unavailable) {
                        /* Bounded offline fallback. */
                    }
                    if (!signalingRoom) {
                        releaseMeetingQuietly(
                                pendingMeetingState != null ? pendingMeetingState : legacyState,
                                token);
                        leaveQuietly(token, pendingRoomId > 0 ? pendingRoomId : joinedId);
                    }
                    if (!sessionStore.isPersistent()) revokeQuietly(token);
                    revokeQuietly(pendingToken);
                    pendingToken = null;
                    saves.thenRun(() -> {
                        if (closed) return;
                        Platform.runLater(
                                () -> {
                                    if (!closed) finishClose();
                                });
                    });
                });
    }

    private void releaseMeetingQuietly(RoomResponse state, String token) {
        if (state == null
                || state.room() == null
                || state.room().closed()
                || state.ticket() == null) return;
        try {
            authClient.meeting(
                    RoomRequest.command("ROOM_LEAVE", token, state.room().id(), state.ticket(), 0));
        } catch (IOException ignored) {
        }
    }

    private void revokeQuietly(String token) {
        if (token == null || token.isBlank()) return;
        try {
            authClient.logout(token);
        } catch (IOException ignored) {
            /* Kết nối có timeout; phiên cũng có hạn dùng phía server. */
        }
    }

    private void leaveQuietly(String token, long id) {
        if (token == null || token.isBlank() || id <= 0) return;
        try {
            authClient.leaveRoom(token, id);
        } catch (IOException ignored) {
        }
    }

    private void finishClose() {
        if (closed) return;
        closed = true;
        if (closeDeadline != null) closeDeadline.stop();
        clearSession();
        pendingToken = null;
        authWorker.shutdownNow();
        roomReadWorker.shutdownNow();
        cacheWorker.shutdown();
        fileTransferClient.close();
        stage.hide();
        applicationExit.run();
    }

    public void shutdown() {
        closing = true;
        closed = true;
        dispose();
        if (closeDeadline != null) closeDeadline.stop();
        clearSession();
        pendingToken = null;
        authWorker.shutdownNow();
        roomReadWorker.shutdownNow();
        cacheWorker.shutdown();
        fileTransferClient.close();
    }

    public MeetingUiModels.Room room() {
        return room;
    }

    public boolean mic() {
        return mic;
    }

    public boolean camera() {
        return camera;
    }

    public void mic(boolean value) {
        mic = value;
    }

    public void camera(boolean value) {
        camera = value;
    }

    public boolean locked() {
        return locked;
    }

    public void locked(boolean value) {
        locked = value;
    }

    public void auth() {
        if (closing) return;
        if (authenticatedUser != null) {
            logout();
            return;
        }
        AuthScreen view = new AuthScreen(this);
        show(view, 1280, 790, true, view::dispose);
        if (!initialSessionChecked) {
            initialSessionChecked = true;
            try {
                sessionStore
                        .activeSession()
                        .ifPresent(
                                saved ->
                                        Platform.runLater(
                                                () -> {
                                                    if (!closing
                                                            && currentView() == view)
                                                        view.resumeSavedSession(saved);
                                                }));
            } catch (IOException failure) {
                storageFailure();
            }
        }
    }

    private boolean hasSession() {
        if (closing) return false;
        if (authenticatedUser == null) {
            auth();
            return false;
        }
        return true;
    }

    private final javafx.beans.property.ReadOnlyObjectWrapper<com.google.gson.JsonObject> appProfile =
            new javafx.beans.property.ReadOnlyObjectWrapper<>(new com.google.gson.JsonObject());

    public javafx.beans.property.ReadOnlyObjectProperty<com.google.gson.JsonObject> appProfile() {
        return appProfile.getReadOnlyProperty();
    }

    public void afterAuthentication() {
        if (legacyMeetingUi && !"admin".equals(System.getProperty("mmr.desktop"))) { lobby(); return; }
        var session = sfuSession();
        currentView().setDisable(true);
        fetchProfile(session);
    }

    private void fetchProfile(client.meeting.MeetingSession session) {
        session.applicationRequest("APP_PROFILE", new com.google.gson.JsonObject())
                .orTimeout(6, java.util.concurrent.TimeUnit.SECONDS)
                .whenComplete((p, failure) -> javafx.application.Platform.runLater(() -> {
                    if (closing || session != sfuSession || !hasSession()) return;
                    currentView().setDisable(false);
                    boolean adminOnly = "admin".equals(System.getProperty("mmr.desktop"));
                    boolean isAdmin = failure == null && p.has("admin") && p.get("admin").getAsBoolean();
                    if (adminOnly && !isAdmin) {
                        logout();
                        new javafx.scene.control.Alert(javafx.scene.control.Alert.AlertType.WARNING,
                                failure == null ? "Tài khoản này không có quyền quản trị." : "Không thể xác minh quyền quản trị.").show();
                        return;
                    }
                    if (failure != null) {
                        lobby();
                        return;
                    }
                    appProfile.set(p);
                    client.UI.admin.ApplicationProfile.apply(p, stage, session.snapshot() != null);
                    if (isAdmin && !"client".equals(System.getProperty("mmr.desktop"))) {
                        var admin = new client.UI.admin.AdminScreen(session, p, user(), this::logout);
                        show(admin, 1380, 860, true, admin::dispose);
                    } else lobby();
                }));
    }

    public void lobby() {
        if (roomTab) { tabs.remove(this); return; }
        if (!hasSession()) return;
        if (legacyMeetingUi) {
            LegacyLobbyScreen view = new LegacyLobbyScreen(this);
            show(view, 1280, 800, true, view::dispose);
            return;
        }
        lobby("");
    }

    public client.meeting.MeetingSession sfuSession() {
        if (sessionToken == null || sessionExpiresAt == null)
            throw new IllegalStateException("SESSION_REQUIRED");
        if (sfuSession == null) {
            sfuSession =
                    meetingFactory == null
                            ? new client.meeting.MeetingSession(sessionToken, sessionExpiresAt)
                            : meetingFactory.apply(sessionToken, sessionExpiresAt);
            sfuSession.roomProperty().addListener(meetingListener);
            var owner = sfuSession;
            owner.onApplicationChange(update -> {
                if (owner != sfuSession || closing || authenticatedUser == null) return;
                appProfile.set(update);
                client.UI.admin.ApplicationProfile.apply(update, stage, owner.snapshot() != null);
                if (currentView() instanceof client.UI.admin.AdminScreen admin)
                    admin.settingsChanged(update);
            });
            owner.roomProperty().addListener((ignored, before, after) -> {
                if (before != null && after == null && owner == sfuSession && !closing
                        && authenticatedUser != null && !appProfile.get().entrySet().isEmpty()) {
                    client.UI.admin.ApplicationProfile.apply(appProfile.get(), stage, false);
                }
            });
            if (!appProfile.get().entrySet().isEmpty()) owner.refreshApplication();
            sfuSession.inboxProperty().addListener((o, old, data) -> {
                if (owner != sfuSession) return;
                if (data.has("avatarVersion") && authenticatedUser != null)
                    pictures().syncSelf(data.get("avatarVersion").getAsString());
            });
            sfuSession.incomingProperty().addListener((o, old, detail) -> {
                if (owner == sfuSession) client.UI.components.InboxView.incoming(this, detail);
            });
        }
        return sfuSession;
    }

    public boolean hasVideoRoom() {
        return usingSfuRoom && sfuSession != null && sfuSession.snapshot() != null;
    }

    public boolean usesSignalingRooms() {
        return meetingFactory != null;
    }

    public void cancelAdmission() {
        closeSfuSession();
    }

    private void closeSfuSession() {
        if (sfuSession != null) {
            sfuSession.roomProperty().removeListener(meetingListener);
            sfuSession.close();
            sfuSession = null;
        }
        if (usingSfuRoom) {
            roomJoined = false;
            pendingRoomId = -1;
        }
        usingSfuRoom = false;
        leavingSfuRoom = false;
    }

    private boolean atRoomLimit(Consumer<Throwable> failure) {
        if (roomTab || tabs == null || !tabs.full()) return false;
        failure.accept(new common.signaling.SignalException("ROOM_TAB_LIMIT"));
        return true;
    }

    public void requestCreateRoom(
            String name,
            String pin,
            boolean locked,
            Consumer<RoomInfo> success,
            Consumer<Throwable> failure) {
        requestCreateRoom(name, pin, locked, "MEETING", success, failure);
    }

    public void requestCreateRoom(String name, String pin, boolean locked,
            String roomType, Consumer<RoomInfo> success, Consumer<Throwable> failure) {
        if (atRoomLimit(failure)) return;
        String token = sessionToken;
        if (meetingFactory == null) {
            legacyRoomRequest(
                    () -> authClient.createRoom(token, name, pin, 0), success, failure);
            return;
        }
        var session = sfuSession();
        deliverMeetingRoom(
                session.create(new common.meeting.CreateRoomParams(name, pin, 0, locked, roomType))
                        .thenCompose(preview -> session.join(false, false)),
                success,
                failure);
    }

    public void requestOpenSchedule(
            String code, String pin, Consumer<RoomInfo> success, Consumer<Throwable> failure) {
        if (atRoomLimit(failure)) return;
        var session = sfuSession();
        invalidateSchedule();
        deliverMeetingRoom(
                session.openSchedule(code, pin).thenCompose(preview -> session.join(false, false)),
                success, failure);
    }

    public void requestJoinRoom(
            String identifier,
            String pin,
            Consumer<RoomInfo> success,
            Consumer<Throwable> failure) {
        if (atRoomLimit(failure)) return;
        String token = sessionToken;
        if (meetingFactory == null) {
            legacyRoomRequest(() -> authClient.joinRoom(token, identifier, pin), success, failure);
            return;
        }
        var session = sfuSession();
        deliverMeetingRoom(
                session.lookup(identifier, pin).thenCompose(preview -> session.join(false, false)),
                success,
                error -> {
                    Throwable cause = unwrap(error);
                    if (cause instanceof common.signaling.SignalException signal
                            && "ROOM_NOT_FOUND".equals(signal.code())) {
                        closeSfuSession();
                        legacyRoomRequest(
                                () -> authClient.joinRoom(token, identifier, pin),
                                success,
                                failure);
                    } else failure.accept(error);
                });
    }

    public void requestReopenRoom(
            long roomId, Consumer<RoomInfo> success, Consumer<Throwable> failure) {
        if (closing || sessionToken == null || atRoomLimit(failure)) return;
        if (roomJoined) {
            failure.accept(new IOException("Hãy rời phòng hiện tại trước khi mở lại phòng."));
            return;
        }
        String token = sessionToken;
        Consumer<Throwable> rejected =
                error -> {
                    if (closing || !java.util.Objects.equals(token, sessionToken)) return;
                    Throwable cause = unwrap(error);
                    if (cause instanceof common.signaling.SignalException signal
                            && "SESSION_INVALID".equals(signal.code())) {
                        sessionExpired(
                                AuthResponse.error(
                                        "SESSION_EXPIRED", "Phiên đăng nhập đã hết hạn."));
                        return;
                    }
                    failure.accept(cause);
                };
        Consumer<RoomInfo> reopened =
                room -> {
                    if (!closing && java.util.Objects.equals(token, sessionToken))
                        success.accept(room);
                };
        if (meetingFactory == null) {
            legacyRoomRequest(() -> authClient.reopenRoom(token, roomId), reopened, rejected);
            return;
        }
        var session = sfuSession();
        deliverMeetingRoom(
                session.reopen(Long.toString(roomId))
                        .thenCompose(preview -> session.join(false, false)),
                reopened,
                error -> {
                    Throwable cause = unwrap(error);
                    if (cause instanceof common.signaling.SignalException signal
                            && "ROOM_NOT_FOUND".equals(signal.code())) {
                        closeSfuSession();
                        legacyRoomRequest(
                                () -> authClient.reopenRoom(token, roomId), reopened, rejected);
                    } else rejected.accept(cause);
                });
    }

    private void legacyRoomRequest(
            Callable<AuthResponse> request,
            Consumer<RoomInfo> success,
            Consumer<Throwable> failure) {
        String ownerToken = sessionToken;
        runAuthRequest(
                request,
                response -> {
                    if (closing || !java.util.Objects.equals(ownerToken, sessionToken)) return;
                    if (sessionExpired(response)) return;
                    if (response.success() && response.room() != null)
                        success.accept(response.room());
                    else
                        failure.accept(
                                new IOException(
                                        response.message() == null
                                                ? "Yêu cầu phòng chưa hoàn tất."
                                                : response.message()));
                },
                error -> {
                    if (!closing && java.util.Objects.equals(ownerToken, sessionToken))
                        failure.accept(error);
                });
    }

    private void deliverMeetingRoom(
            java.util.concurrent.CompletableFuture<common.meeting.RoomSnapshot> request,
            Consumer<RoomInfo> success,
            Consumer<Throwable> failure) {
        String ownerToken = sessionToken;
        request.whenComplete(
                (snapshot, error) ->
                        Platform.runLater(
                                () -> {
                                    if (closing
                                            || !java.util.Objects.equals(ownerToken, sessionToken))
                                        return;
                                    if (error != null) {
                                        failure.accept(unwrap(error));
                                        return;
                                    }
                                    if (snapshot.collaborationRoom() == null) {
                                        failure.accept(
                                                new IOException(
                                                        "Máy chủ chưa hỗ trợ phòng video trên giao"
                                                                + " diện chính."));
                                        return;
                                    }
                                    usingSfuRoom = true;
                                    roomJoined = true;
                                    mic = false;
                                    camera = false;
                                    updateRoom(snapshot.collaborationRoom());
                                    success.accept(snapshot.collaborationRoom());
                                }));
    }

    private static Throwable unwrap(Throwable error) {
        while ((error instanceof java.util.concurrent.CompletionException
                        || error instanceof java.util.concurrent.ExecutionException)
                && error.getCause() != null) error = error.getCause();
        return error;
    }

    public void lobby(String code) {
        if (!hasSession()) return;
        workspace(new LobbyScreen(this, code));
    }

    private final java.util.Map<java.nio.file.Path, RecordingsScreen.Video> localVideos = new java.util.LinkedHashMap<>();
    private RecordingLibrary recordingLibrary;

    public RecordingLibrary recordingLibrary() { return recordingLibrary; }

    public void recordings() {
        if (hasSession()) workspace(new RecordingsScreen(this, localVideos));
    }

    public void calendar() {
        calendar(VietnamTime.today(), null);
    }

    public void calendar(java.time.LocalDate date, String code) {
        if (hasSession() && usesSignalingRooms()) workspace(new ScheduleScreen(this, date, code));
    }

    private void workspace(Workspace view) {
        show(view, 1280, 790, true, view::dispose);
    }

    public void history() {
        if (hasSession()) show(new HistoryScreen(this), 1100, 700, true, () -> {});
    }

    public String effectsAccount() {
        try {
            return authClient.cacheServer() + "/" + authenticatedUser.id();
        } catch (IOException unavailable) {
            return authenticatedUser.username() + "/" + authenticatedUser.id();
        }
    }

    public void explore() {
        if (hasSession()) workspace(new ExploreWorkspace(this));
    }

    public void settings() {
        if (hasSession()) {
            workspace(new SettingsScreen(this, false));
        }
    }

    public void docs() {
        if (hasSession()) {
            DocsScreen view = new DocsScreen(this);
            show(view, 1100, 700, true, view::dispose);
        }
    }

    public void settingsAccount() {
        if (hasSession()) {
            workspace(new SettingsScreen(this, true));
        }
    }

    public void preJoin(MeetingUiModels.Room next) {
        // Lối vào cũ từ màn hình kết thúc: luôn yêu cầu nhập lại PIN và được server xác nhận.
        lobby(next.code());
    }

    public void previewInvitation(String code, String invitation) {
        if (!hasSession() || roomJoined || currentView() instanceof PreJoinScreen) {
            notices().warning("Hãy rời phòng hiện tại trước khi tham gia phòng khác.");
            return;
        }
        if (focusExistingRoom(code)) return;
        if (tabs != null && tabs.full()) { notices().warning("Tối đa 5 phòng."); return; }
        var original = currentView();
        original.setDisable(true);
        var session = sfuSession();
        session.lookup(code, "", invitation).whenComplete((preview, failure) -> Platform.runLater(() -> {
            original.setDisable(false);
            if (session != sfuSession || original != currentView()) return;
            if (failure != null) {
                notices().error(connectionError(unwrap(failure)));
                return;
            }
            var owner = tabs == null ? this : detachRoom(preview.name(), preview.joinCode());
            if (preview.roomType() != null) owner.tabType = preview.roomType();
            var view = new PreJoinScreen(owner, preview);
            owner.show(view, 1100, 700, true, view::dispose);
            if (owner != this) tabs.open(owner);
        }));
    }

    public void joinInvitation(Consumer<String> error) {
        deliverMeetingRoom(sfuSession().join(false, false), room -> meeting(),
                cause -> error.accept(connectionError(cause)));
    }

    public void preJoin(RoomInfo next) {
        if (!hasSession()) return;
        updateRoom(next);
        roomJoined = true;
        if (!roomTab && tabs != null && hasVideoRoom()) {
            var child = detachRoom(next.name(), next.code());
            child.preJoin(next);
            tabs.open(child);
            return;
        }
        PreJoinScreen view = new PreJoinScreen(this);
        show(view, 1100, 700, true, view::dispose);
    }

    public void meeting() {
        if (legacyMeetingUi && meetingState != null) {
            LegacyMeetingScreen view = new LegacyMeetingScreen(this);
            show(view, 1280, 800, true, view::dispose);
            return;
        }
        if (!hasSession()) return;
        if (!roomJoined || roomInfo == null) {
            lobby();
            return;
        }
        if (hasVideoRoom()) {
            if (!(currentView() instanceof PreJoinScreen waiting)) return;
            if (!waiting.cameraPermissionGranted()) {
                waiting.requireCameraPermission();
                return;
            }
        }
        MeetingScreen view = new MeetingScreen(this);
        show(view, 1280, 800, true, view::dispose);
        if (hasVideoRoom()) view.publishPreparedCamera();
    }

    public void ended(long seconds, int count, String reason) {
        endReason = reason;
        ended(seconds, count);
    }

    public void ended(long seconds, int count) {
        if (roomTab && !roomJoined) { tabs.remove(this); return; }
        if (!hasSession()) return;
        if (roomJoined) {
            leaveRoom(() -> ended(seconds, count), this::roomError);
            return;
        }
        MeetingEndedScreen view = new MeetingEndedScreen(this, seconds, count);
        show(view, 1100, 700, true, view::dispose);
    }

    /** Existing entry points use the same room authority as the visible forms. */
    public void createRoom(String name, String pin, boolean locked) {
        if (!hasSession()) return;
        Parent original = currentView();
        original.setDisable(true);
        requestCreateRoom(
                name,
                pin,
                locked,
                room -> {
                    original.setDisable(false);
                    preJoin(room);
                },
                error -> {
                    original.setDisable(false);
                    roomError(connectionError(error));
                });
    }

    public void joinRoom(String code, String pin) {
        if (!hasSession()) return;
        Parent original = currentView();
        original.setDisable(true);
        requestJoinRoom(
                code,
                pin,
                room -> {
                    original.setDisable(false);
                    preJoin(room);
                },
                error -> {
                    original.setDisable(false);
                    roomError(connectionError(error));
                });
    }

    public ToastLayer notices() {
        return ToastLayer.on((javafx.scene.layout.Pane) currentView());
    }

    private void roomError(String message) {
        notices().error(message);
    }

    private void show(Parent root, int width, int height, boolean resize, Runnable onDispose) {
        dispose();
        cleanup = onDispose;
        if (roomTab || root instanceof Workspace && usesSignalingRooms() && !legacyMeetingUi) {
            tabView = root;
            ThemeManager.attach(root);
            if (tabs == null) tabs = new RoomTabs(this);
            if (roomTab || stage.getScene() != null && stage.getScene().getRoot() == tabs) {
                tabs.render();
                return;
            }
            tabs.render();
            showWindow(tabs, width, height, resize);
            return;
        }
        tabView = null;
        showWindow(root, width, height, resize);
    }

    private void showWindow(Parent root, int width, int height, boolean resize) {
        boolean keepWindow = stage.isShowing() && !roomWindowExpanded
                && (root instanceof Workspace || root instanceof RoomTabs || root instanceof AuthScreen);
        var area = WindowPlacement.visualArea(stage);
        var bounds = WindowPlacement.centered(area, width, height);
        boolean roomView =
                root instanceof PreJoinScreen
                        || root instanceof MeetingScreen
                        || root instanceof LegacyMeetingScreen;
        boolean restoreWindow = roomWindowExpanded && !roomView;
        roomWindowExpanded = roomView;
        // Apply a change in window mode while hidden so pending Windows bounds
        // updates cannot undo the native maximize/restore request.
        boolean showAgain =
                stage.isShowing()
                        && (restoreWindow
                                || (roomView && !stage.isMaximized() && !stage.isFullScreen()));
        if (showAgain) stage.hide();
        if (restoreWindow) {
            stage.setFullScreen(false);
            stage.setMaximized(false);
        }
        stage.setResizable(resize || roomView);
        Scene scene = stage.getScene();
        // Screen roots follow the preference even before they belong to a Scene.
        root.getStyleClass().remove("theme-dark");
        ThemeManager.attach(root);
        Parent window = WindowChrome.custom(stage) && !(root instanceof RoomTabs)
                ? new WindowChrome.Frame(stage, root) : root;
        if (window != root) ThemeManager.attach(window);
        if (scene == null) {
            scene = new Scene(window, width, height, ThemeManager.backgroundColor());
            if (WindowChrome.custom(stage)) WindowChrome.installResize(stage, scene);
            if (stage.getStyle() == javafx.stage.StageStyle.TRANSPARENT)
                scene.setFill(javafx.scene.paint.Color.TRANSPARENT);
            else ThemeManager.attachScene(scene);
            scene.getStylesheets()
                    .add(SceneManager.class.getResource("/styles/app.css").toExternalForm());
            scene.addEventFilter(javafx.scene.input.KeyEvent.KEY_PRESSED, event -> {
                if (event.getCode() == javafx.scene.input.KeyCode.F11) {
                    stage.setFullScreen(!stage.isFullScreen());
                    event.consume();
                }
            });
            stage.setScene(scene);
        } else {
            if (stage.getStyle() == javafx.stage.StageStyle.TRANSPARENT)
                scene.setFill(javafx.scene.paint.Color.TRANSPARENT);
            else ThemeManager.attachScene(scene);
            scene.setRoot(window);
        }
        double minWidth = roomView && root instanceof PreJoinScreen ? 560 : resize ? 1000 : 0;
        double minHeight = roomView && root instanceof PreJoinScreen ? 480 : resize ? 650 : 0;
        stage.setMinWidth(Math.min(minWidth, bounds.getWidth()));
        stage.setMinHeight(Math.min(minHeight, bounds.getHeight()));
        // Changing tabs must not resize, recenter or fade the whole window.
        if (keepWindow) {
            placeWindow = () -> {};
            return;
        }
        placeWindow =
                () -> {
                    if (closing || stage.getScene().getRoot() != window) return;
                    if (roomView && !stage.isFullScreen()) {
                        stage.setMaximized(true);
                        return;
                    }
                    if (stage.isMaximized() || stage.isFullScreen()) return;
                    // Set outer bounds directly: never accumulate decoration/scene-size
                    // differences.
                    stage.setWidth(bounds.getWidth());
                    stage.setHeight(bounds.getHeight());
                    stage.setX(bounds.getMinX());
                    stage.setY(bounds.getMinY());
                };
        placeWindow.run();
        if (showAgain) stage.show();
        Runnable placement = placeWindow;
        Platform.runLater(placement);
        // Không translate root Scene: có thể làm vùng nội dung hụt chiều cao khi resize.
        root.setOpacity(0);
        root.setTranslateY(0);
        FadeTransition fade = new FadeTransition(Duration.millis(200), root);
        fade.setToValue(1);
        transition = new ParallelTransition(fade);
        transition.play();
    }

    public void dispose() {
        if (passwordRecovery != null) {
            passwordRecovery.close();
            passwordRecovery = null;
        }
        cleanup.run();
        cleanup = () -> {};
        if (transition != null) transition.stop();
    }
}
