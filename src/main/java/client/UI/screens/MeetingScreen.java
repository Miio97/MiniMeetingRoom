package client.UI.screens;

import client.UI.SceneManager;
import client.UI.components.*;
import client.UI.dialogs.*;
import client.UI.model.MeetingUiModels;
import client.UI.util.DisplayFormat;
import client.meeting.RoomInteraction;
import client.recording.MeetingFrameCapture;

import common.room.RoomInfo;
import common.room.RoomParticipant;

import javafx.animation.*;
import javafx.application.Platform;
import javafx.beans.binding.Bindings;
import javafx.collections.*;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.geometry.Side;
import javafx.scene.control.*;
import javafx.scene.input.Clipboard;
import javafx.scene.input.ClipboardContent;
import javafx.scene.layout.*;
import javafx.util.Duration;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Main meeting layout; video rooms borrow the session media owner and keep the file panel. */
public final class MeetingScreen extends BorderPane {
    private record VideoLayoutKey(
            boolean videoRoom,
            List<String> participantIds,
            String screenOwner,
            int pinnedIndex,
            int page,
            int overflow, boolean legacySharing,
            boolean whiteboard) {}

    private final client.network.NetworkMonitor network;
    private final ChatPanel chatPanel;
    private MeetingAssistant assistant;
    private CatchUpBar catchUp;
    public void remindSharing() { if (assistant != null) assistant.remindSharing(); }
    private final ObservableList<common.meeting.Participant> managedPeople =
            FXCollections.observableArrayList();
    private ParticipantPanel participantPanel;
    private final AdmissionPanel admissions = new AdmissionPanel();
    private common.meeting.RoomResponse managedState;
    private final javafx.beans.value.ChangeListener<common.meeting.AdmissionState> admissionListener =
            (observable, before, after) -> showAdmission(after);

    public client.network.NetworkMonitor networkMonitor() {
        return network;
    }

    public void refreshNetwork() {
        if (disposed) return;
        client.media.NetworkStatsCalculator.CalculatedSample sample =
                (videoRoom && mediaController != null) ? mediaController.latestStats() : null;
        networkSignal.update(sample, network != null ? network.snapshot() : null);
    }

    private final SceneManager manager;
    private final ObservableList<MeetingUiModels.Participant> people;
    private final List<VideoTile> tiles = new ArrayList<>();
    private final Map<String, VideoTile> activeVideoTiles = new LinkedHashMap<>();
    private VideoLayoutKey activeLayoutKey;
    private List<common.meeting.ParticipantView> stageOrder = List.of();
    private final StackPane canvas = new StackPane();
    private final StackPane videoArea = new StackPane(canvas);
    private final StackPane gameLayer = new StackPane();
    private final IconButton gameButton = new IconButton("gamepad", "Mini game");
    private MiniGamePane gamePane;
    private int watchingGame;
    private boolean gamePending;
    private RecordingControls recordingControls;
    private final StackPane videoContent = new StackPane();
    private static final int PAGE_SIZE = 6;
    private int page;
    private final javafx.beans.value.ChangeListener<com.google.gson.JsonObject> stageListener =
            (o, before, after) -> renderVideos();

    private common.meeting.RoomType type() {
        return displayedRoom == null ? common.meeting.RoomType.MEETING : displayedRoom.roomType();
    }

    private int sideCount() {
        return switch (type()) {
            case PERSONAL -> 2;
            case SOCIAL, WEBINAR -> 5;
            case CLASSROOM, MEETING -> 3;
        };
    }

    private javafx.scene.Node focusedLayout(javafx.scene.Node main, List<VideoTile> small) {
        Region content;
        if (small.isEmpty()) content = new StackPane(main);
        else if (sideCount() == 5) {
            var strip = new ParticipantStrip(small, true);
            VBox.setVgrow(main, Priority.ALWAYS);
            content = new VBox(10, strip, main);
        } else {
            var strip = new ParticipantStrip(small, false);
            HBox.setHgrow(main, Priority.ALWAYS);
            content = new HBox(10, main, strip);
        }
        content.setMinSize(0, 0);
        VBox.setVgrow(content, Priority.ALWAYS);
        var result = new VBox(content);
        result.setMinSize(0, 0);
        return result;
    }
    private final TabPane tabs = new TabPane();
    private final MeetingSidePanel panel = new MeetingSidePanel(tabs);
    private final Tab admissionTab = new Tab("Chờ duyệt", admissions);
    private final Timeline clock;
    private final Timeline roomPoll;
    private final ControlBar controls;
    private final MeetingToolbar bottom;
    private FilePanel filePanel;
    private final Label participantCount = Ui.label("", "caption");
    private final Label adaptiveStatus = Ui.label("", "caption");
    private final Label connectionStatus = Ui.label("", "caption");
    private boolean reconnecting;
    private final ReactionLayer reactions = new ReactionLayer();
    private final ToastLayer toasts = new ToastLayer();
    private final javafx.beans.value.ChangeListener<String> directNotice = (observable, previous, value) -> {
        if (value != null && !value.isBlank()) toasts.warning(value);
    };
    private AutoHideMeetingHeader autoHeader;
    private HBox tabInfo;
    private boolean sharingScreen;
    public HBox tabInfo() { return tabInfo; }
    public boolean canOverlayTabs(boolean fullscreen) { return !whiteboardOpen && (sharingScreen || fullscreen); }
    private WhiteboardPane whiteboard;
    private boolean whiteboardOpen;
    private IconButton handButton, reactionButton, boardButton;
    private Set<String> shownHands = Set.of();
    private final client.meeting.MeetingSession.ChatListener chatNotifier =
            new client.meeting.MeetingSession.ChatListener() {
                @Override
                public void onChatMessage(common.chat.ChatMessage m) {}
                @Override public void onChatCleared() {
                    Platform.runLater(() -> { if (!disposed && assistant != null) assistant.clearQuestions(); });
                }

                @Override
                public void onChatMessage(common.chat.ChatMessage m, String nonce) {
                    Platform.runLater(() -> chatArrived(m));
                }
            };
    private final RoomInteraction.Listener interactionListener = new RoomInteraction.Listener() {
        @Override public void gameChanged() { Platform.runLater(MeetingScreen.this::updateGame); }
        @Override public void hands(Set<String> ids) { Platform.runLater(() -> applyHands(ids)); }
        @Override public void reaction(String participantId, String kind) {
            Platform.runLater(() -> {
                if (disposed || !manager.tabSelected()) return;
                reactions.show(nameOf(participantId), kind);
                Sounds.play(Sounds.Kind.REACTION);
            });
        }
    };
    private final javafx.beans.value.ChangeListener<client.meeting.MeetingSession.State>
            connectionListener = (observable, before, after) -> connectionState(after);

    private void connectionState(client.meeting.MeetingSession.State state) {
        if (disposed) return;
        boolean waiting = state == client.meeting.MeetingSession.State.RECONNECTING;
        if (waiting) dismissScan();
        if (catchUp != null) catchUp.connection(waiting);
        controls.mic.setDisable(waiting);
        controls.share.setDisable(waiting);
        controls.devicePicker(true).setDisable(waiting);
        controls.devicePicker(false).setDisable(waiting);
        if (handButton != null) { handButton.setDisable(waiting); reactionButton.setDisable(waiting); }
        tabs.setDisable(waiting);
        toasts.pending(waiting || managementPending);
        if (waiting && !reconnecting) {
            toasts.warning("Mất kết nối. Đang thử kết nối lại trong tối đa 2 phút.");
            if (deviceMenus != null) deviceMenus.hide();
            if (cameraSettings != null) cameraSettings.close();
            if (screenPicker != null) screenPicker.close();
            pauseFileTransfers();
        } else if (!waiting
                && reconnecting
                && state == client.meeting.MeetingSession.State.CONNECTED) {
            restoreFileTransfers();
            requestAdmission();
            if (whiteboardOpen && whiteboard != null) whiteboard.reload();
            toasts.success("Đã kết nối lại", "Bạn có thể bật lại camera và mic.");
        }
        reconnecting = waiting;
        if (videoRoom) updateGame();
    }

    private List<RoomParticipant> participantSnapshot = List.of();
    private boolean disposed, polling, leaving, managementPending;
    private boolean sharing;
    private long startNanos = System.nanoTime();
    private int peakPeople;
    private int pinnedIndex = -1;
    private final boolean videoRoom;
    private final client.meeting.MeetingSession mediaSession;
    private final client.media.VideoCallController mediaController;
    private final String mediaSelf;
    // One FX-owned room snapshot for all participant counts, tiles and sharing UI.
    private common.meeting.RoomSnapshot displayedRoom;
    private final NetworkSignalWidget networkSignal;

    public NetworkSignalWidget networkSignal() {
        return networkSignal;
    }

    private CameraSettingsDialog cameraSettings;
    private AudioControls audioControls;
    private MeetingDeviceMenus deviceMenus;
    private ScreenSourceDialog screenPicker;
    private FloatingShareControls floatingShare;
    private javafx.scene.image.ImageView screenImage;
    private ScreenAnnotationOverlay screenOverlay;
    private client.scan.ScreenReader screenReader;
    private ScreenScanDialog scanDialog;

    private void dismissScan() {
        if (scanDialog != null) scanDialog.close();
        scanDialog = null;
    }

    private void openScan(String owner, javafx.stage.Window parent) {
        if (disposed || reconnecting || (scanDialog != null && scanDialog.showing())) return;
        var controller = mediaController.screen();
        Object source = controller.scanSource(owner);
        if (source != null) {
            if (screenReader == null) screenReader = new client.scan.ScreenReader();
            scanDialog = new ScreenScanDialog(parent, screenReader,
                    () -> owner.equals(mediaSelf) ? controller.publishedFrame() : controller.frames(owner).imageProperty().get(),
                    () -> !disposed && !reconnecting && activeLayoutKey != null &&
                            owner.equals(activeLayoutKey.screenOwner()) && controller.scanSource(owner) == source,
                    () -> scanDialog = null);
            if (scanDialog.show()) return;
            scanDialog = null;
        }
        toasts.warning("Chưa có hình ảnh chia sẻ. Vui lòng thử lại.");
    }
    private CheckBox systemAudioToggle;
    private final javafx.beans.value.ChangeListener<Boolean> systemAudioListener =
            (o, b, a) -> {
                if (systemAudioToggle != null) systemAudioToggle.setSelected(a);
            };
    private final javafx.beans.value.ChangeListener<Boolean> shareListener =
            (o, b, a) -> updateShareButton(a);
    private final javafx.beans.value.ChangeListener<String> audioErrorListener =
            (o, b, a) -> showMediaError(a);

    private void showMediaError(String message) {
        if (message != null && !message.isBlank()) toasts.error(message);
    }

    private void updateShareButton(boolean active) {
        controls.share.active(active);
        if (active && !disposed) {
            if (floatingShare == null) {
                floatingShare = new FloatingShareControls(mediaSession,
                        () -> screenAction(mediaController.screen().stopShare()),
                        () -> { manager.stage().setIconified(false); manager.stage().show(); manager.stage().toFront(); });
                floatingShare.setScanAction(window -> openScan(mediaSelf, window));
            }
            floatingShare.show();
        } else if (floatingShare != null) {
            floatingShare.close();
            floatingShare = null;
        }
        renderVideos();
    }

    private final javafx.beans.value.ChangeListener<Boolean> micListener =
            (o, b, a) -> updateMicButton(a);
    private java.util.concurrent.CompletableFuture<Void> cameraOperation;
    private String cameraError = "";
    private final javafx.beans.value.ChangeListener<Boolean> cameraPendingListener =
            (obs, before, pending) -> cameraPending(pending);

    private void cameraPending(boolean pending) {
        if (!disposed && (pending || mediaController.cameraRequestedProperty().get()))
            clearCameraError();
    }

    private void clearCameraError() {
        toasts.clearError(cameraError);
        cameraError = "";
    }

    private final javafx.beans.value.ChangeListener<common.meeting.RoomSnapshot> videoRoomListener =
            (observable, before, after) -> {
                if (disposed || after == null) return;
                displayedRoom = after;
                updateGame();
                applyParticipants(after.collaborationRoom());
                renderNativeParticipants();
                if (!java.util.Objects.equals(before == null ? null : before.hostParticipantId(), after.hostParticipantId())) {
                    managedState = null;
                    updateManagement();
                    requestAdmission();
                }
                renderVideos();
            };
    private final javafx.beans.value.ChangeListener<Boolean> cameraListener =
            (observable, before, after) -> updateCameraButton(after);

    private void updateMicButton(boolean active) {
        controls.mic(active);
    }

    private void updateCameraButton(boolean active) {
        controls.camera(active);
    }

    public MeetingScreen(SceneManager manager) {
        this.manager = manager;
        getStyleClass().addAll("meeting-screen", "room-theme");
        getStylesheets().add(getClass().getResource("/styles/meeting.css").toExternalForm());
        videoRoom = manager.hasVideoRoom();
        people = FXCollections.observableArrayList();
        mediaSession = videoRoom ? manager.sfuSession() : null;
        mediaController = videoRoom ? mediaSession.video() : null;
        mediaSelf = videoRoom ? mediaSession.selfParticipantId() : null;
        displayedRoom = videoRoom ? mediaSession.snapshot() : null;
        applyParticipants(
                displayedRoom == null ? manager.roomInfo() : displayedRoom.collaborationRoom());
        peakPeople = people.size();
        Label duration = Ui.label("00:00:00", "meeting-time");
        duration.setWrapText(false);
        Button title = new Button(manager.room().name());
        title.getStyleClass().add("meeting-title");
        title.setId("copy-room-code");
        title.setMaxWidth(460);
        title.setMinWidth(0);
        title.setTooltip(new Tooltip(manager.room().name() + " · Sao chép mã phòng"));
        title.setAccessibleHelp("Sao chép mã phòng");
        title.setOnAction(
                e -> {
                    ClipboardContent content = new ClipboardContent();
                    content.putString(manager.room().code());
                    if (!Clipboard.getSystemClipboard().setContent(content)) {
                        toasts.error("Không thể sao chép mã phòng.");
                        return;
                    }
                    toasts.copied(manager.room().code());
                });
        network = manager.authClient().startNetworkMonitoring();
        if (videoRoom) mediaSession.networkMonitor(network);
        networkSignal = new NetworkSignalWidget();
        networkSignal.update(null, network.snapshot());
        HBox statusLine = Ui.row(8, networkSignal);
        statusLine.setAlignment(Pos.CENTER_LEFT);
        if (videoRoom) {
            connectionStatus.setId("meeting-connection-status");
            connectionStatus.textProperty().bind(mediaSession.noticeProperty());
            mediaController.directNoticeProperty().addListener(directNotice);
            connectionStatus
                    .visibleProperty()
                    .bind(
                            mediaSession
                                    .stateProperty()
                                    .isEqualTo(client.meeting.MeetingSession.State.RECONNECTING));
            connectionStatus.managedProperty().bind(connectionStatus.visibleProperty());
            statusLine.getChildren().add(0, connectionStatus);
            adaptiveStatus.setId("adaptive-video-status");
            adaptiveStatus
                    .textProperty()
                    .bind(
                            Bindings.createStringBinding(
                                    () -> mediaController.qualityProperty().get().label,
                                    mediaController.qualityProperty()));
            adaptiveStatus
                    .visibleProperty()
                    .bind(
                            mediaController
                                    .qualityProperty()
                                    .isNotEqualTo(client.media.AdaptiveVideoPolicy.Profile.LOW));
            adaptiveStatus.managedProperty().bind(adaptiveStatus.visibleProperty());
            statusLine.getChildren().add(0, adaptiveStatus);
        }
        var brand = new StackPane(Ui.brandIcon(IconButton.icon("camera")));
        brand.getStyleClass().add("meeting-brand");
        var workspace = new StackPane();
        var info = new IconButton("alert-circle", "Thông tin phòng");
        info.setId("meeting-room-info");
        info.setOnAction(e -> showRoomDetails(info));
        HBox top =
                Ui.row(
                        12,
                        brand,
                        title,
                        Ui.spacer(),
                        participantCount,
                        duration,
                        statusLine, info);
        top.getStyleClass().add("meeting-top");
        if (manager.hasRoomTabs()) {
            top.getChildren().clear();
            statusLine.getChildren().remove(networkSignal);
            tabInfo = Ui.row(8, participantCount, duration, networkSignal, info);
            tabInfo.setMinWidth(Region.USE_PREF_SIZE);
            var notice = Ui.row(6, connectionStatus);
            notice.setMouseTransparent(true);
            notice.setMaxSize(Region.USE_PREF_SIZE, Region.USE_PREF_SIZE);
            workspace.getChildren().add(notice);
            StackPane.setAlignment(notice, Pos.BOTTOM_LEFT);
        } else autoHeader = new AutoHideMeetingHeader(top);
        if (videoRoom) {
            gameButton.setId("meeting-game");
            gameButton.setOnAction(e -> toggleGame());
        }
        participantPanel =
                new ParticipantPanel(
                        managedPeople,
                        manager.authenticatedUser().id(),
                        this::hostCommand,
                        person -> sharingScreen(person.userId()),
                        this::stopScreen,
                        userId -> {
                            var p = screenParticipant(userId);
                            return p == null ? null : p.participantId();
                        },
                        pid -> videoRoom ? manager.sfuSession().video().audio().personVolume(pid) : 1.0,
                        (pid, v) -> {
                            if (videoRoom) manager.sfuSession().video().audio().personVolume(pid, v);
                        });
        if (videoRoom) {
            participantPanel.stickerPermission(id -> {
                var participant = screenParticipant(id);
                return participant != null && participant.stickersAllowed();
            });
            participantPanel.pictures(manager.pictures());
            admissions.pictures(manager.pictures());
            var isHost = javafx.beans.binding.Bindings.createBooleanBinding(
                    mediaSession::isHost, mediaSession.roomProperty());
            var invite = Ui.button("Mời qua email", "secondary", () -> InboxView.compose(manager));
            invite.setMaxWidth(Double.MAX_VALUE);
            HBox.setHgrow(invite, Priority.ALWAYS);
            var actions = Ui.row(8, invite);
            actions.getStyleClass().add("meeting-host-actions");
            actions.visibleProperty().bind(isHost);
            actions.managedProperty().bind(isHost);
            var queue = participantPanel.getTop();
            participantPanel.setTop(null);
            participantPanel.setTop(Ui.column(8, actions, queue));
        }
        Tab participants = new Tab("Thành viên", participantPanel);
        filePanel = new FilePanel(manager, this::fileArrived);
        chatPanel = new ChatPanel(manager);
        Tab chat = new Tab("Chat", chatPanel);
        Tab files = new Tab("Tệp", filePanel);
        admissionTab.setId("waiting-room-tab");
        admissionTab.setDisable(true);
        tabs.setId("meeting-tabs");
        tabs.getTabs().addAll(participants, chat, files, admissionTab);
        tabs.setTabClosingPolicy(TabPane.TabClosingPolicy.UNAVAILABLE);
        VBox.setVgrow(tabs, Priority.ALWAYS);
        videoContent.setMinSize(0, 0);
        canvas.setId("meeting-video-area");
        canvas.setMinSize(0, 0);
        canvas.setFocusTraversable(true);
        HBox.setHgrow(canvas, Priority.ALWAYS);
        canvas.setPadding(new Insets(16));

        if (videoRoom) {
            gameLayer.setPadding(new Insets(16));
            gameLayer.setMinSize(0, 0);
            gameLayer.managedProperty().bind(gameLayer.visibleProperty());
            videoArea.getChildren().add(gameLayer);
        }
        videoArea.setMinSize(0, 0);
        HBox.setHgrow(videoArea, Priority.ALWAYS);
        HBox body = new HBox(videoArea, panel);
        body.setMinSize(0, 0);
        workspace.getChildren().add(0, body);
        setCenter(workspace);
        if (autoHeader != null) {
        setTop(autoHeader);
        autoHeader.revealControl().setMouseTransparent(true);
        workspace.getChildren().add(autoHeader.revealControl());
        StackPane.setAlignment(autoHeader.revealControl(), Pos.TOP_CENTER);
        }
        Platform.runLater(() -> { if (!disposed) canvas.requestFocus(); });
        controls =
                new ControlBar(
                        videoRoom ? false : manager.mic(),
                        videoRoom
                                ? manager.sfuSession().video().cameraRequestedProperty().get()
                                : manager.camera(),
                        this::toggleMic,
                        this::toggleCamera,
                        this::toggleShare,
                        this::toggleMeetingPanel,
                        () -> togglePanel(0),
                        this::deviceSettings,
                        this::leave);
        controls.compact();
        var effects = new IconButton("effects", "Hiệu ứng camera");
        effects.setId("meeting-effects");
        effects.setOnAction(e -> ExploreScreen.open(manager, mediaController));
        if (videoRoom) {
            reactionButton = controls.addExtra("smile", "Cảm xúc", this::showReactions);
            reactionButton.setId("meeting-reaction");
            handButton = controls.addExtra("hand", "Giơ tay", this::toggleHand);
            handButton.setId("meeting-hand");
            boardButton = new IconButton("pen", "Bảng trắng");
            boardButton.setOnAction(e -> toggleBoard());
            boardButton.setId("meeting-whiteboard");
        }
        updatePanelButtons();
        panel.expandedProperty().addListener((o, a, b) -> updatePanelButtons());
        if (videoRoom) {
            recordingControls = new RecordingControls(mediaSession, canvas, manager.recordingLibrary(),
                    toasts::error, toasts::success);
            var recordingStatus = new Label(); recordingStatus.setId("meeting-recording-status");
            recordingStatus.setMaxWidth(380);
            var recordingTip = new Tooltip(); recordingTip.textProperty().bind(recordingControls.statusProperty());
            recordingStatus.setTooltip(recordingTip);
            recordingStatus.getStyleClass().add("meeting-recording-status");
            recordingStatus.textProperty().bind(recordingControls.statusProperty());
            recordingStatus.visibleProperty().bind(recordingStatus.textProperty().isNotEmpty());
            recordingStatus.managedProperty().bind(recordingStatus.visibleProperty());
            statusLine.getChildren().add(recordingStatus);
            var persistentRecording = new Label();
            persistentRecording.setId("meeting-recording-overlay");
            persistentRecording.getStyleClass().add("meeting-recording-status");
            persistentRecording.setMaxWidth(380);
            persistentRecording.textProperty().bind(recordingControls.statusProperty());
            persistentRecording.visibleProperty().bind(recordingControls.statusProperty().isNotEmpty()
                    .and(autoHeader == null ? new javafx.beans.property.SimpleBooleanProperty(true) : autoHeader.expandedProperty().not()));
            persistentRecording.managedProperty().bind(persistentRecording.visibleProperty());
            var persistentTip = new Tooltip();
            persistentTip.textProperty().bind(recordingControls.statusProperty());
            persistentRecording.setTooltip(persistentTip);
            workspace.getChildren().add(persistentRecording);
            StackPane.setAlignment(persistentRecording, Pos.TOP_LEFT);
            StackPane.setMargin(persistentRecording, new Insets(8, 12, 0, 12));
        }
        var assistantButton = new IconButton("assistant", "Trợ lý thông minh");
        assistantButton.setId("meeting-assistant");
        assistantButton.setOnAction(e -> MeetingAssistant.settings(manager, assistant));
        bottom = videoRoom ? new MeetingToolbar(controls, null, boardButton, gameButton, recordingControls, effects, assistantButton)
                : new MeetingToolbar(controls, null);
        if (videoRoom) {
            catchUp = new CatchUpBar(manager);
            setBottom(new VBox(catchUp, bottom));
        } else setBottom(bottom);
        addEventFilter(javafx.scene.input.MouseEvent.MOUSE_MOVED, event -> {
            if (autoHeader != null && event.getSceneY() <= 32) autoHeader.showHeader();
            // A clicked toolbar button must not keep its bar open after the pointer leaves.
            var focus = getScene().getFocusOwner();
            if (focus instanceof Button && !focus.isFocusVisible()
                    && ((autoHeader != null && autoHeader.isFocusWithin() && !autoHeader.isHover())
                    || (bottom.isFocusWithin() && !bottom.isHover()))) canvas.requestFocus();
        });

        bottom.autoHide(this);
        if (videoRoom) videoArea.getChildren().add(reactions);
        getProperties().put(ToastLayer.class, toasts);
        workspace.getChildren().add(toasts);
        StackPane.setAlignment(toasts, Pos.TOP_RIGHT);
        StackPane.setMargin(toasts, new Insets(12, 24, 8, 12));
        Sounds.enabled(Boolean.parseBoolean(manager.preference("notifySound", "true")));
        if (videoRoom) {
            assistant = new MeetingAssistant(manager, this::toggleShare, id -> {
                if (disposed) return;
                if (!panel.isExpanded() || tabs.getSelectionModel().getSelectedIndex() != 1) togglePanel(1);
                Platform.runLater(() -> {
                    if (!disposed && !chatPanel.showMessage(id)) toasts.warning("Tin nhắn không còn trong phần chat đã tải.");
                });
            });
            assistant.onMarker(catchUp::marker);
            videoArea.getChildren().add(assistant);
            StackPane.setAlignment(assistant, Pos.TOP_RIGHT);
            StackPane.setMargin(assistant, new Insets(10));
            var video = manager.sfuSession().video();
            deviceMenus = new MeetingDeviceMenus(controls, video, mediaSelf, this::deviceSettings);
            bottom.visibleProperty().addListener((o, before, visible) -> { if (!visible) deviceMenus.hide(); });
            Sounds.output(video.audio()::notificationSpeakerName);
            audioControls = new AudioControls(video.audio(), null, false);
            video.audio().requestedProperty().addListener(micListener);
            controls.mic(video.audio().requestedProperty().get());
            audioControls.setManaged(false);
            audioControls.setVisible(false);
            bottom.content().getChildren().add(audioControls);
            audioControls.errorProperty().addListener(audioErrorListener);
            video.screen().statusProperty().addListener(audioErrorListener);
            video.screen().requestedProperty().addListener(shareListener);
            controls.share.active(video.screen().requestedProperty().get());
            Platform.runLater(() -> {
                if (!disposed && video.screen().requestedProperty().get()) updateShareButton(true);
            });
            video.screen().systemAudioEnabledProperty().addListener(systemAudioListener);
            video.screen().systemAudioStatusProperty().addListener(audioErrorListener);
            video.cameraRequestedProperty().addListener(cameraListener);
            video.cameraPendingProperty().addListener(cameraPendingListener);
            controls.camera
                    .disableProperty()
                    .bind(
                            mediaSession
                                    .stateProperty()
                                    .isEqualTo(client.meeting.MeetingSession.State.RECONNECTING));
            if (video.latestStats() != null) {
                networkSignal.update(
                        video.latestStats(), network != null ? network.snapshot() : null);
            }
            manager.sfuSession().roomProperty().addListener(videoRoomListener);
            mediaSession.stageProperty().addListener(stageListener);
            mediaSession.admissionProperty().addListener(admissionListener);
            showAdmission(mediaSession.admissionProperty().get());
            shownHands = mediaSession.interaction().hands();
            handButton.active(shownHands.contains(mediaSelf));
            mediaSession.interaction().addListener(interactionListener);
            manager.sfuSession().addChatListener(chatNotifier);
            renderNativeParticipants();
            mediaSession.stateProperty().addListener(connectionListener);
            connectionState(mediaSession.stateProperty().get());
        }
        people.addListener(
                (ListChangeListener<MeetingUiModels.Participant>)
                        change -> {
                            peakPeople = Math.max(peakPeople, people.size());
                            if (!videoRoom) renderVideos();
                        });
        tabs.getSelectionModel()
                .selectedIndexProperty()
                .addListener((obs, old, value) -> updatePanelButtons());
        renderVideos();
        clock =
                new Timeline(
                        new KeyFrame(
                                Duration.seconds(1),
                                e -> {
                                    duration.setText(DisplayFormat.duration(elapsed()));
                                    manager.refreshTabs();
                                    refreshNetwork();
                                }));
        clock.setCycleCount(Animation.INDEFINITE);
        clock.play();
        roomPoll = new Timeline(new KeyFrame(Duration.seconds(1), event -> refreshRoom()));
        roomPoll.setCycleCount(Animation.INDEFINITE);
        if (videoRoom) requestAdmission();
        else roomPoll.play();
    }

    private void applyParticipants(RoomInfo room) {
        if (room == null) return;
        long selfId = manager.authenticatedUser().id();
        List<RoomParticipant> next =
                room.participants().stream()
                        .sorted(
                                java.util.Comparator.comparingInt(
                                        p -> p.userId() == selfId ? 0 : 1))
                        .toList();
        if (next.equals(participantSnapshot)) return;
        pinnedIndex = -1;
        participantSnapshot = next;
        people.setAll(
                next.stream()
                        .map(
                                p ->
                                        new MeetingUiModels.Participant(
                                                p.displayName(),
                                                p.userId() == room.hostId(),
                                                p.userId() != selfId || !manager.mic(),
                                                p.userId() == selfId && manager.camera(),
                                                DisplayFormat.avatarColor(p.displayName())))
                        .toList());
    }

    private void refreshRoom() {
        if (disposed || polling || leaving || reconnecting) return;
        polling = true;
        String token = manager.sessionToken();
        long id = manager.roomInfo().id();
        manager.runBackgroundRoomRequest(
                () -> manager.authClient().getRoom(token, id),
                response -> {
                    if (disposed) return;
                    polling = false;
                    if (leaving) return;
                    if (manager.sessionExpired(response)) return;
                    if (response.success() && response.room() != null) {
                        manager.updateRoom(response.room());
                        applyParticipants(response.room());
                        participantCount.setText(response.room().people() + " người");
                        toasts.error("");
                    } else toasts.error(response.message());
                },
                cause -> {
                    if (!disposed) {
                        polling = false;
                        if (!leaving) toasts.error(SceneManager.connectionError(cause));
                    }
                });
    }

    private long elapsed() {
        return (System.nanoTime() - startNanos) / 1_000_000_000;
    }

    private void toggleMic() {
        if (videoRoom) {
            if (reconnecting || disposed) return;
            if (catchUp == null || catchUp.beforeMic()) audioControls.toggle();
            return;
        }
        manager.mic(!manager.mic());
        controls.mic(manager.mic());
        updateSelf();
    }

    private void toggleCamera() {
        if (videoRoom) {
            if (reconnecting || disposed) return;
            watchCameraOperation(mediaController.toggleSelectedCamera(), true);
            return;
        }
        manager.camera(!manager.camera());
        controls.camera(manager.camera());
        updateSelf();
    }

    public void publishPreparedCamera() {
        watchCameraOperation(mediaController.publishPreparedCamera(), false);
    }

    private void watchCameraOperation(
            java.util.concurrent.CompletableFuture<Void> operation, boolean openSettings) {
        if (operation == cameraOperation) return;
        clearCameraError();
        cameraOperation = operation;
        operation.whenComplete(
                (value, failure) ->
                        javafx.application.Platform.runLater(
                                () -> {
                                    if (disposed || cameraOperation != operation) return;
                                    if (failure == null) {
                                        clearCameraError();
                                        return;
                                    }
                                    if (client.media.CameraErrors.unwrap(failure)
                                            instanceof java.util.concurrent.CancellationException)
                                        return;
                                    cameraError = client.media.CameraErrors.message(failure);
                                    toasts.error(cameraError);
                                    if (openSettings) deviceSettings();
                                }));
    }

    private void deviceSettings() {
        if (reconnecting) return;
        if (disposed) return;
        if (deviceMenus != null) deviceMenus.hide();
        if (videoRoom) {
            if (cameraSettings != null && cameraSettings.isShowing()) return;
            cameraSettings =
                    new CameraSettingsDialog(
                            manager.stage(),
                            mediaController,
                            managedState,
                            mediaSession.isHost(),
                            this::managedSettings, catchUp == null ? null :
                                    Ui.column(8, Ui.button("Nghe bù cuộc họp", "secondary", catchUp::settings)));
            cameraSettings.showingProperty().addListener((o, before, showing) -> controls.settingsActive(showing));
            cameraSettings.show();
        } else new DeviceSettingsDialog(manager.stage()).show();
    }

    private void showRoomDetails(Button anchor) {
        if (disposed) return;
        var code = manager.room().code();
        String link;
        try {
            link = manager.authClient().roomLink(code);
        } catch (java.io.IOException | IllegalArgumentException ex) {
            link = null;
        }
        new RoomDetails(code, link).showBelow(anchor);
    }

    public javafx.scene.image.Image previewImage() {
        if (disposed || videoArea.getScene() == null || videoArea.getWidth() < 1 || videoArea.getHeight() < 1) return null;
        double scale = Math.min(288 / videoArea.getWidth(), 162 / videoArea.getHeight());
        var params = new javafx.scene.SnapshotParameters();
        params.setViewport(new javafx.geometry.Rectangle2D(0, 0, videoArea.getWidth() * scale, videoArea.getHeight() * scale));
        params.setTransform(javafx.scene.transform.Transform.scale(scale, scale));
        params.setFill(javafx.scene.paint.Color.web("#102922"));
        return videoArea.snapshot(params, null);
    }

    private void updateSelf() {
        if (!people.isEmpty()
                && !participantSnapshot.isEmpty()
                && participantSnapshot.getFirst().userId() == manager.authenticatedUser().id()) {
            MeetingUiModels.Participant p = people.getFirst();
            people.set(
                    0,
                    new MeetingUiModels.Participant(
                            p.name(), p.host(), !manager.mic(), manager.camera(), p.color()));
        }
    }

    private void toggleShare() {
        if (videoRoom) {
            if (mediaController.screen().requestedProperty().get()) {
                screenAction(mediaController.screen().stopShare());
                return;
            }
            if (screenPicker != null && screenPicker.isShowing()) return;
            screenPicker =
                    new ScreenSourceDialog(
                            manager.stage(),
                            mediaController.screen(),
                            mediaSession.selfParticipantId());
            screenPicker
                    .showAndWait()
                    .ifPresent(
                            choice -> screenAction(mediaController.screen().publishPreparedScreen()));
            return;
        }
        sharing = !sharing;
        controls.share.active(sharing);
        renderVideos();
    }

    private void pin(int index) {
        pinnedIndex = pinnedIndex == index ? -1 : index;
        renderVideos();
    }

    private void renderVideos() {
        bottom.activity(watchingGame != 0 ? "Mini game" : whiteboardOpen ? "Bảng trắng" : "Trong cuộc họp");
        participantCount.setText(people.size() + " người");
        if (pinnedIndex >= people.size()) pinnedIndex = -1;
        String screenOwner =
                displayedRoom != null
                        ? displayedRoom.participants().stream()
                                .filter(
                                        p ->
                                                p.mediaState().sharePublishing()
                                                        || (p.participantId().equals(mediaSelf)
                                                                && mediaController
                                                                        .screen()
                                                                        .requestedProperty()
                                                                        .get()))
                                .map(common.meeting.ParticipantView::participantId)
                                .findFirst()
                                .orElse(null)
                        : null;
        List<common.meeting.ParticipantView> ordered = videoRoom ? mediaSession.stageParticipants() : List.of();
        sharingScreen = screenOwner != null;
        manager.updateRoomBar();
        boolean galleryMode = videoRoom && screenOwner == null && !whiteboardOpen
                && (type() == common.meeting.RoomType.PERSONAL || type() == common.meeting.RoomType.SOCIAL);
        int overflow = galleryMode && ordered.size() > 12 ? ordered.size() - 11 : 0;
        if (galleryMode && displayedRoom != null) {
            // Keep the same seats when the active speaker changes within the visible set.
            var selected = ordered.stream().limit(overflow == 0 ? 12 : 11)
                    .map(common.meeting.ParticipantView::participantId).collect(java.util.stream.Collectors.toSet());
            ordered = displayedRoom.participants().stream().filter(p -> selected.contains(p.participantId())).toList();
        }
        stageOrder = ordered;
        if (videoRoom) {
            pinnedIndex = -1;
            for (int i = 0; i < ordered.size(); i++)
                if (ordered.get(i).participantId().equals(mediaSession.mainParticipant())) pinnedIndex = i;
            if (pinnedIndex < 0 && !ordered.isEmpty()) pinnedIndex = 0;
        }
        if (galleryMode) pinnedIndex = -1;
        int pageSize = videoRoom ? sideCount() : 12;
        int total = videoRoom ? ordered.size() - (screenOwner==null && !ordered.isEmpty()?1:0) : people.size();
        int pages = Math.max(1, (total + pageSize - 1) / pageSize);
        page = Math.max(0, Math.min(page, pages - 1));
        int start = page * pageSize, end = Math.min(start + pageSize, total);
        int focusIndex = pinnedIndex >= 0 ? pinnedIndex : videoRoom ? 0 : start;
        var visibleIndices = videoRoom
                ? java.util.stream.IntStream.range(0, ordered.size())
                    .filter(i -> galleryMode || screenOwner != null || i != focusIndex).limit(galleryMode ? 12 : sideCount()).boxed().toList()
                : java.util.stream.IntStream.range(start, end).boxed().toList();
        if (videoRoom && displayedRoom != null) {
            var visible = new java.util.LinkedHashSet<String>();
            if (screenOwner == null && focusIndex >= 0 && focusIndex < ordered.size())
                visible.add(ordered.get(focusIndex).participantId());
            for (int i : visibleIndices)
                if (i < ordered.size()) visible.add(ordered.get(i).participantId());
            String layer = !galleryMode ? "low" : ordered.size() <= 2 ? "high" : ordered.size() <= 6 ? "mid" : "low";
            mediaController.visibleParticipants(visible, !galleryMode && screenOwner == null
                    ? mediaSession.mainParticipant() : null, layer);
        }
        List<String> orderedIds =
                videoRoom
                        ? ordered.stream()
                                .map(common.meeting.ParticipantView::participantId)
                                .toList()
                        : List.of();
        VideoLayoutKey nextKey =
                new VideoLayoutKey(videoRoom, orderedIds, screenOwner, pinnedIndex, page, overflow, sharing, whiteboardOpen);
        if (videoRoom && nextKey.equals(activeLayoutKey)
                && (!tiles.isEmpty() || (whiteboardOpen && ordered.size() <= 1))) {
            for (int idx = 0; idx < ordered.size(); idx++) {
                var p = ordered.get(idx);
                VideoTile existing = activeVideoTiles.get(p.participantId());
                if (existing != null) {
                    existing.updateParticipant(p, p.participantId().equals(mediaSelf));

                }
            }
            return;
        }
        if (activeLayoutKey != null && !java.util.Objects.equals(activeLayoutKey.screenOwner(), screenOwner))
            dismissScan();
        activeLayoutKey = nextKey;
        if (recordingControls != null) recordingControls.setRecordingShare(null);
        activeVideoTiles.clear();
        if (screenOverlay != null) {
            screenOverlay.close();
            screenOverlay = null;
        }
        if (screenImage != null) {
            screenImage.imageProperty().unbind();
            screenImage = null;
        }
        systemAudioToggle = null;
        tiles.forEach(VideoTile::dispose);
        tiles.clear();
        videoContent.getChildren().clear();
        BorderPane frame = new BorderPane(videoContent);
        frame.setMinSize(0, 0);
        if (pages > 1) {
            Button previous =
                    Ui.button(
                            "← Trước",
                            "small-button",
                            () -> {
                                page--;
                                renderVideos();
                            });
            previous.setDisable(page == 0);
            Button next =
                    Ui.button(
                            "Sau →",
                            "small-button",
                            () -> {
                                page++;
                                renderVideos();
                            });
            next.setDisable(page == pages - 1);
            HBox pager =
                    Ui.row(
                            12,
                            previous,
                            Ui.label(
                                    "Trang "
                                            + (page + 1)
                                            + "/"
                                            + pages
                                            + " · Người "
                                            + (start + 1)
                                            + "–"
                                            + end,
                                    "caption"),
                            next);
            pager.setAlignment(Pos.CENTER);
            pager.setPadding(new Insets(12, 0, 0, 0));
            frame.setBottom(pager);
        }
        canvas.getChildren().setAll(frame);
        if (videoRoom && whiteboardOpen && whiteboard != null) {
            VBox thumbnails = new VBox(10);
            thumbnails.setPrefWidth(164);
            thumbnails.setMinWidth(130);
            boolean soloBoard = whiteboardOpen && ordered.size() <= 1;
            for (int i : visibleIndices.stream().limit(soloBoard ? 0 : 5).toList()) {
                VideoTile tile = tile(i);
                tile.setPrefHeight(108);
                tile.setMinHeight(108);
                tile.setMaxHeight(108);
                thumbnails.getChildren().add(tile);
            }
            ScrollPane strip = Ui.scroll(thumbnails);
            strip.setPrefWidth(180);
            strip.setMinWidth(145);
            Region workspace = whiteboard;
            HBox.setHgrow(workspace, Priority.ALWAYS);
            HBox workspaceRow = new HBox(14, workspace);
            if (!thumbnails.getChildren().isEmpty()) workspaceRow.getChildren().add(strip);
            workspaceRow.setMinSize(0, 0);
            videoContent.getChildren().add(workspaceRow);
        } else if (videoRoom && screenOwner != null) {
            var small = visibleIndices.stream().map(this::tile).toList();
            boolean own = screenOwner.equals(mediaSelf);
            String ownerName =
                    displayedRoom.participants().stream()
                            .filter(p -> p.participantId().equals(screenOwner))
                            .map(common.meeting.ParticipantView::displayName)
                            .findFirst()
                            .orElse("");
            StackPane shared = new StackPane();
            shared.setMinSize(0, 0);
            shared.getStyleClass().add("preview");
            if (own && type() != common.meeting.RoomType.PERSONAL) shared.getChildren().add(Ui.label("Bạn đang chia sẻ màn hình", "subtitle"));
            else {
                screenImage = new javafx.scene.image.ImageView();
                screenImage.setId("meeting-screen-image");
                screenImage.setPreserveRatio(true);
                screenImage
                        .fitWidthProperty()
                        .bind(Bindings.max(1, shared.widthProperty().subtract(16)));
                screenImage
                        .fitHeightProperty()
                        .bind(Bindings.max(1, shared.heightProperty().subtract(16)));
                screenImage
                        .imageProperty()
                        .bind(mediaController.screen().frames(screenOwner).imageProperty());
                shared.getChildren().add(screenImage);
                screenOverlay = new ScreenAnnotationOverlay(mediaSession, screenImage);
                shared.getChildren().add(screenOverlay);
            }
            var scan = new IconButton("scan", "Quét nội dung");
            scan.setId("scan-shared-screen");
            scan.setMaxSize(42,42);
            scan.setOnAction(e -> openScan(screenOwner, manager.stage()));
            StackPane.setAlignment(scan,Pos.TOP_RIGHT);
            StackPane.setMargin(scan,new Insets(6));
            shared.getChildren().add(scan);
            HBox badge =
                    Ui.row(
                            8,
                            IconButton.icon("share"),
                            Ui.label(ownerName + " • Đang chia sẻ", "accent-text"),
                            Ui.spacer());
            badge.setAlignment(Pos.CENTER_LEFT);
            badge.setMinHeight(36);
            if (own) {
                var selected = mediaController.screen().selectedSource();
                systemAudioToggle = new CheckBox(selected != null && selected.window() ? "Âm thanh ứng dụng" : "Âm thanh máy tính");
                systemAudioToggle.setId("meeting-system-audio");
                systemAudioToggle.setSelected(
                        mediaController.screen().systemAudioEnabledProperty().get());
                systemAudioToggle.setDisable(!mediaController.screen().systemAudioSupported());
                systemAudioToggle.setTooltip(
                        new Tooltip(
                                "Nguồn cửa sổ lấy âm thanh ứng dụng đó; nguồn màn hình lấy âm thanh các ứng dụng, trừ MiniMeeting. Không thay đổi mic."));
                CheckBox toggle = systemAudioToggle;
                toggle.setOnAction(
                        event ->
                                mediaController
                                        .screen()
                                        .setSystemAudioEnabled(toggle.isSelected())
                                        .whenComplete(
                                                (v, failure) -> {
                                                    if (failure != null)
                                                        Platform.runLater(
                                                                () ->
                                                                        showMediaError(
                                                                                mediaController
                                                                                        .screen()
                                                                                        .systemAudioStatusProperty()
                                                                                        .get()));
                                                }));
                badge.getChildren().add(toggle);
            }
            VBox large = Ui.column(12, badge, shared);
            VBox.setVgrow(shared, Priority.ALWAYS);
            HBox.setHgrow(large, Priority.ALWAYS);
            large.setMinSize(0, 0);
            if (type() == common.meeting.RoomType.PERSONAL) {
                var preview = new javafx.scene.image.ImageView();
                preview.imageProperty().bind(screenImage.imageProperty());
                preview.setPreserveRatio(true);
                var previewBox = new StackPane(preview);
                previewBox.setMinSize(0, 0);
                preview.fitWidthProperty().bind(previewBox.widthProperty());
                preview.fitHeightProperty().bind(previewBox.heightProperty());
                var strip = new ArrayList<Region>();
                strip.add(previewBox);
                strip.addAll(small);
                VBox.setVgrow(large, Priority.ALWAYS);
                videoContent.getChildren().add(new VBox(8, large, new ParticipantStrip(strip, true)));
            } else videoContent.getChildren().add(focusedLayout(large, small));
            if (recordingControls != null) {
                recordingControls.setRecordingShare(new MeetingFrameCapture.Share(
                        own ? mediaController.screen()::publishedFrame : screenImage::getImage,
                        own ? "Bạn" : ownerName, small));
            }
        } else if (sharing && !videoRoom) {
            VBox thumbnails = new VBox(10);
            thumbnails.setPrefWidth(164);
            thumbnails.setMinWidth(130);
            for (int i = start; i < end; i++) {
                VideoTile tile = tile(i);
                tile.setPrefHeight(108);
                tile.setMinHeight(108);
                tile.setMaxHeight(108);
                thumbnails.getChildren().add(tile);
            }
            ScrollPane strip = Ui.scroll(thumbnails);
            strip.setPrefWidth(180);
            strip.setMinWidth(145);
            VBox slide =
                    Ui.column(
                            20,
                            Ui.label("MINI MEETING ROOM", "eyebrow"),
                            Ui.label("Cùng xây dựng\nnhững ý tưởng tốt hơn.", "share-title"),
                            Ui.label("01  /  Tổng quan sản phẩm", "brand-subtitle"),
                            Ui.row(
                                    12,
                                    shareCard("Kết nối", "Nhóm nhỏ, tập trung"),
                                    shareCard("Cộng tác", "Chia sẻ tức thì")));
            slide.setAlignment(Pos.CENTER_LEFT);
            slide.getStyleClass().add("shared-slide");
            HBox badge =
                    Ui.row(
                            8,
                            IconButton.icon("share"),
                            Ui.label("Bạn đang chia sẻ màn hình • mô phỏng", "accent-text"));
            badge.setAlignment(Pos.CENTER_LEFT);
            badge.setMinHeight(36);
            VBox large = Ui.column(14, badge, slide);
            VBox.setVgrow(slide, Priority.ALWAYS);
            HBox.setHgrow(large, Priority.ALWAYS);
            large.setMinSize(0, 0);
            HBox layout = new HBox(14, large, strip);
            videoContent.getChildren().add(layout);
        } else if (galleryMode) {
            var cells = new ArrayList<javafx.scene.Node>();
            for (int i : visibleIndices) cells.add(tile(i));
            if (overflow > 0) {
                var more = new Button("+" + overflow);
                more.setMaxSize(Double.MAX_VALUE, Double.MAX_VALUE);
                more.setStyle("-fx-background-color: rgba(105,120,145,.36); -fx-text-fill: white; -fx-font-size: 25;");
                more.setOnAction(e -> { if (!panel.isExpanded() || tabs.getSelectionModel().getSelectedIndex() != 0) togglePanel(0); });
                cells.add(more);
            }
            videoContent.getChildren().add(new BalancedVideoGrid(cells));
        } else if (pinnedIndex >= 0 || videoRoom && !people.isEmpty()) {
            VideoTile focused = tile(focusIndex);
            var focus = new BalancedVideoGrid(List.of(focused));
            var small = visibleIndices.stream().filter(i -> i != focusIndex).map(this::tile).toList();
            videoContent.getChildren().add(focusedLayout(focus, small));
        } else {
            List<VideoTile> gallery = new ArrayList<>();
            for (int i = start; i < end; i++) gallery.add(tile(i));
            videoContent.getChildren().add(new BalancedVideoGrid(gallery));
        }
    }

    private VBox shareCard(String title, String text) {
        VBox card = Ui.column(8, Ui.label(title, "subtitle"), Ui.label(text, "muted"));
        card.getStyleClass().add("share-card");
        HBox.setHgrow(card, Priority.ALWAYS);
        return card;
    }

    private VideoTile tile(int i) {
        if (videoRoom) {
            var participant = stageOrder.get(i);
            VideoTile tile =
                    new VideoTile(
                            participant,
                            participant.participantId().equals(mediaSelf),
                            mediaController.frames(participant.participantId()).imageProperty());

            int index = displayedRoom.participants().indexOf(participant);
            if (index >= 0) tile.portrait(manager.pictures(),
                    displayedRoom.collaborationRoom().participants().get(index).userId());
            tiles.add(tile);
            activeVideoTiles.put(participant.participantId(), tile);
            tile.handRaised(shownHands.contains(participant.participantId()));
            return tile;
        }
        MeetingUiModels.Participant p = people.get(i);
        boolean self = participantSnapshot.get(i).userId() == manager.authenticatedUser().id();
        if (self)
            p =
                    new MeetingUiModels.Participant(
                            p.name(), p.host(), !manager.mic(), manager.camera(), p.color());
        VideoTile tile = new VideoTile(p, self);
        tile.pinAction(p.name(), pinnedIndex == i, () -> pin(i));
        tiles.add(tile);
        return tile;
    }

    private void toggleMeetingPanel() {
        panel.toggle();
        updatePanelButtons();
    }

    private void togglePanel(int tab) {
        panel.toggle(tab);
        updatePanelButtons();
    }

    private void updatePanelButtons() {
        controls.chat.active(panel.isExpanded());
        controls.users.active(panel.isExpanded() && tabs.getSelectionModel().getSelectedIndex() == 0);
    }

    private void leave() {
        if (disposed || leaving) return;
        leaving = true;
        setDisable(true);
        manager.leaveRoom(
                () -> {
                    if (!disposed) manager.ended(elapsed(), peakPeople);
                },
                message -> {
                    if (!disposed) {
                        leaving = false;
                        setDisable(false);
                        toasts.error(message);
                    }
                });
    }

    public void tabActive(boolean active) {
        if (!active) dismissScan();
        if (catchUp != null) catchUp.focus(active);
        if (!active && assistant != null) assistant.stopLocal();
        if (active) clock.play(); else clock.pause();
        if (whiteboard != null) whiteboard.foreground(active && whiteboardOpen);
        if (gamePane != null) gamePane.tabActive(active);
    }

    public void pauseFileTransfers() {
        filePanel.close();
    }

    public void restoreFileTransfers() {
        if (disposed) return;
        filePanel = new FilePanel(manager, this::fileArrived);
        tabs.getTabs().get(2).setContent(filePanel);
    }

    private void renderNativeParticipants() {
        var room = displayedRoom;
        if (room == null) return;
        var ids = room.collaborationRoom().participants();
        java.util.List<common.meeting.Participant> next = new ArrayList<>();
        for (int i = 0; i < room.participants().size(); i++) {
            var person = room.participants().get(i);
            next.add(
                    new common.meeting.Participant(
                            ids.get(i).userId(),
                            person.displayName(),
                            person.role() == common.meeting.RoomRole.HOST,
                            person.mediaState().micRequested(),
                            person.mediaState().cameraRequested()));
        }
        updateManagedPeople(next);
    }

    private void updateManagedPeople(List<common.meeting.Participant> next) {
        client.meeting.MeetingSession.reconcileParticipants(managedPeople, next, common.meeting.Participant::userId);
        participantPanel.refreshMenu();
    }

    private common.meeting.ParticipantView screenParticipant(long userId) {
        if (!videoRoom || displayedRoom == null) return null;
        var room = displayedRoom;
        var ids = room.collaborationRoom().participants();
        for (int i = 0; i < ids.size(); i++)
            if (ids.get(i).userId() == userId) return room.participants().get(i);
        return null;
    }

    private boolean sharingScreen(long userId) {
        var participant = screenParticipant(userId);
        return participant != null && participant.mediaState().shareRequested();
    }

    private void stopScreen(long userId) {
        var participant = screenParticipant(userId);
        if (participant == null || !beginManagement()) return;
        mediaSession
                .stopPublish(participant.participantId(), "SCREEN")
                .whenComplete(
                        (value, failure) ->
                                javafx.application.Platform.runLater(
                                        () -> {
                                            setManagementPending(false);
                                            if (!disposed)
                                                toasts.error(
                                                        failure == null
                                                                ? ""
                                                                : SceneManager.connectionError(
                                                                        failure));
                                        }));
    }

    private void hostCommand(String action, Long target) {
        if ("ALLOW_STICKERS".equals(action) || "REVOKE_STICKERS".equals(action)) {
            var person = screenParticipant(target);
            if (person != null && !reconnecting && mediaSession.isHost())
                roomAction(mediaSession.allowStickers(person.participantId(), "ALLOW_STICKERS".equals(action)));
            return;
        }
        if (!beginManagement()) return;
        manager.runMeetingRequest(
                manager.roomCommand(action, target),
                response -> {
                    setManagementPending(false);
                    if (!disposed && response.success() && target != null &&
                            (action.equals("ROOM_PENDING_APPROVE") || action.equals("ROOM_PENDING_REJECT"))) {
                        toasts.dismissRequest(target);
                        requestAdmission();
                    }
                    managedReply(response);
                },
                error -> {
                    setManagementPending(false);
                    if (!disposed) {
                        admissions.retry();
                        toasts.error(SceneManager.connectionError(error));
                    }
                });
    }

    private boolean beginManagement() {
        if (disposed || reconnecting || managementPending || !videoRoom || !mediaSession.isHost())
            return false;
        setManagementPending(true);
        return true;
    }

    private void setManagementPending(boolean pending) {
        managementPending = pending;
        participantPanel.pending(pending);
        admissions.setDisable(pending);
        toasts.pending(pending || reconnecting);
    }

    private void managedReply(common.meeting.RoomResponse response) {
        if (disposed) return;
        if (!response.success()) {
            admissions.retry();
            toasts.error(response.message());
            return;
        }
        if (response.room().closed()) manager.ended(elapsed(), peakPeople);
    }

    private void requestAdmission() {
        if (mediaSession.isHost())
            mediaSession.refreshAdmission().exceptionally(error -> {
                Platform.runLater(() -> { if (!disposed && mediaSession.isHost()) participantPanel.status(SceneManager.connectionError(error)); });
                return null;
            });
    }

    private void showAdmission(common.meeting.AdmissionState value) {
        if (disposed || displayedRoom == null || value == null || !value.roomId().equals(displayedRoom.roomId())
                || !mediaSession.isHost()) return;
        managedState = value.state();
        participantPanel.status("");
        updateManagement();
    }

    private void updateManagement() {
        boolean host = mediaSession.isHost() && managedState != null;
        var waiting = host ? managedState.waiting() : List.<common.meeting.Participant>of();
        admissionTab.setDisable(!host || !managedState.room().approval());
        admissionTab.setText(
                "Chờ duyệt"
                        + (!waiting.isEmpty()
                                ? " (" + waiting.size() + ")"
                                : ""));
        if (admissionTab.isDisable() && tabs.getSelectionModel().getSelectedItem() == admissionTab)
            tabs.getSelectionModel().select(0);
        admissions.update(waiting, host, host && managedState.room().locked(), this::hostCommand);
        toasts.admissions(waiting, host && managedState.room().locked(), this::hostCommand);
        if (cameraSettings != null) cameraSettings.roomState(managedState, host);
    }

    private java.util.concurrent.CompletableFuture<common.meeting.RoomResponse> managedSettings(
            Boolean locked, Boolean approval) {
        var completion = new java.util.concurrent.CompletableFuture<common.meeting.RoomResponse>();
        if (disposed) {
            completion.completeExceptionally(new IllegalStateException("CONNECTION_CLOSED"));
            return completion;
        }
        manager.runMeetingRequest(
                common.meeting.RoomRequest.settings(
                        manager.sessionToken(),
                        manager.roomInfo().id(),
                        manager.sfuSession().selfParticipantId(),
                        locked,
                        approval),
                response -> {
                    managedReply(response);
                    completion.complete(response);
                },
                error -> {
                    if (!disposed) toasts.error(SceneManager.connectionError(error));
                    completion.completeExceptionally(error);
                });
        return completion;
    }

    private void screenAction(java.util.concurrent.CompletableFuture<Void> action) {
        action.whenComplete((value, error) -> Platform.runLater(() -> {
            if (disposed || (error != null && client.media.CameraErrors.unwrap(error)
                    instanceof java.util.concurrent.CancellationException)) return;
            toasts.error(error == null ? "" : client.media.CameraErrors.screenMessage(error));
        }));
    }

    private void roomAction(java.util.concurrent.CompletableFuture<?> action) {
        action.whenComplete(
                (value, error) ->
                        javafx.application.Platform.runLater(
                                () -> {
                                    if (!disposed)
                                        toasts.error(
                                                error == null
                                                        ? ""
                                                        : SceneManager.connectionError(error));
                                }));
    }

    private void toggleHand() {
        if (reconnecting || disposed) return;
        if (assistant != null) assistant.manual();
        boolean up = !mediaSession.interaction().hands().contains(mediaSelf);
        roomAction(mediaSession.setHand(up));
    }

    private void showReactions() {
        if (reconnecting || disposed) return;
        ContextMenu menu = new ContextMenu();
        for (String kind : List.of("LIKE", "CLAP", "HEART", "LAUGH", "WOW", "PARTY")) {
            MenuItem item = new MenuItem(ReactionLayer.emoji(kind));
            item.getStyleClass().add("reaction-menu-item");
            item.setOnAction(e -> {
                roomAction(mediaSession.react(kind).thenRun(() -> Platform.runLater(() -> {
                    if (disposed) return;
                    reactions.show("Bạn", kind);
                    Sounds.play(Sounds.Kind.REACTION);
                })));
            });
            menu.getItems().add(item);
        }
        menu.show(reactionButton, Side.TOP, 0, -8);
    }

    private void toggleGame() {
        if (disposed || !videoRoom) return;
        var game = mediaSession.interaction().game();
        if (!game.open()) {
            gameCommand("GAME_OPEN", new com.google.gson.JsonObject());
            return;
        }
        watchingGame = watchingGame == 0 ? game.session() : 0;
        if (watchingGame != 0 && whiteboardOpen) {
            whiteboardOpen = false;
            whiteboard.foreground(false);
            boardButton.active(false);
            renderVideos();
        }
        updateGame();
    }

    private void gameCommand(String action, com.google.gson.JsonObject body) {
        if (disposed || gamePending || reconnecting) return;
        gamePending = true;
        updateGame();
        mediaSession.gameCommand(action, body).whenComplete((v, failure) -> Platform.runLater(() -> {
            if (disposed) return;
            gamePending = false;
            if (failure != null) {
                var cause = client.media.CameraErrors.unwrap(failure);
                toasts.error(cause instanceof common.signaling.SignalException error
                        ? switch (error.code()) {
                            case "GAME_PLAYERS" -> "Kiểm tra tên và chọn ít nhất hai người còn trong phòng.";
                            case "GAME_RUNNING" -> "Ván hiện tại vẫn đang diễn ra.";
                            case "GAME_CHANGED" -> "Ván chơi đã thay đổi. Vui lòng kiểm tra lại.";
                            default -> SceneManager.connectionError(cause);
                        } : SceneManager.connectionError(cause));
            } else if ("GAME_OPEN".equals(action) && mediaSession.interaction().game().open()) {
                toggleGame();
            }
            updateGame();
        }));
    }

    private void updateGame() {
        if (disposed || !videoRoom || displayedRoom == null) return;
        var game = mediaSession.interaction().game();
        if (watchingGame != game.session()) watchingGame = 0;
        boolean watching = watchingGame != 0;
        gameButton.setVisible(mediaSession.isHost() || game.open());
        gameButton.setManaged(gameButton.isVisible());
        gameButton.setDisable(!game.open() && (gamePending || reconnecting));
        String gameAction = watching ? "Về cuộc họp" : "Mini game";
        gameButton.getTooltip().setText(gameAction);
        gameButton.setAccessibleText(gameAction);
        gameButton.setIcon(watching ? "camera" : "gamepad");
        gameButton.active(game.open());
        gameLayer.setVisible(watching);
        canvas.setVisible(!watching);
        if (!watching && gamePane != null) {
            gamePane.close();
            gamePane = null;
            gameLayer.getChildren().clear();
        }
        if (watching) {
            if (gamePane == null) {
                gamePane = new MiniGamePane(mediaSession.interaction()::gameNow, this::gameCommand);
                gameLayer.getChildren().add(gamePane);
            }
            gamePane.update(game, displayedRoom.participants(), mediaSession.isHost());
            gamePane.setDisable(gamePending || reconnecting);
        }
        bottom.activity(watching ? "Mini game" : whiteboardOpen ? "Bảng trắng" : "Trong cuộc họp");
    }

    private void toggleBoard() {
        if (disposed || !videoRoom) return;
        if (watchingGame != 0) toggleGame();
        whiteboardOpen = !whiteboardOpen;
        if (whiteboardOpen && whiteboard == null) whiteboard = new WhiteboardPane(mediaSession, this::toggleBoard, new BoardImages(manager));
        whiteboard.foreground(whiteboardOpen);
        if (whiteboardOpen) whiteboard.reload();
        boardButton.active(whiteboardOpen);
        renderVideos();
    }

    private void chatArrived(common.chat.ChatMessage m) {
        if (disposed || m.userId() == manager.authenticatedUser().id()) return;
        boolean mentioned = assistant != null && assistant.chat(m);
        if (manager.backgroundMessage() || mentioned) return;
        boolean watching = panel.isExpanded() && tabs.getSelectionModel().getSelectedIndex() == 1;
        if (watching) return;
        toasts.show(m.name(), m.text(), () -> togglePanel(1));
        Sounds.play(Sounds.Kind.CHAT);
    }

    private void fileArrived(common.filetransfer.FileMetadata f) {
        if (disposed) return;
        if (manager.backgroundMessage()) return;
        boolean watching = panel.isExpanded() && tabs.getSelectionModel().getSelectedIndex() == 2;
        if (!watching) {
            String sender =
                    (f.senderName() == null || f.senderName().isBlank())
                            ? "Thành viên"
                            : f.senderName();
            toasts.show(sender, "Đang chia sẻ tệp: " + f.originalName(), () -> togglePanel(2));
        }
        Sounds.play(Sounds.Kind.FILE);
    }

    private void applyHands(Set<String> ids) {
        if (disposed) return;
        for (String id : ids) {
            if (!shownHands.contains(id)) {
                Sounds.play(Sounds.Kind.HAND);
                if (id.equals(mediaSelf)) continue;
                String who = nameOf(id);
                toasts.hand(who.isBlank() ? "Thành viên" : who);
            }
        }
        shownHands = ids;
        activeVideoTiles.forEach((id, tile) -> tile.handRaised(ids.contains(id)));
        if (handButton != null) handButton.active(ids.contains(mediaSelf));
    }

    private String nameOf(String participantId) {
        return displayedRoom == null ? "" : displayedRoom.participants().stream()
                .filter(p -> p.participantId().equals(participantId))
                .map(common.meeting.ParticipantView::displayName).findFirst().orElse("");
    }

    public void dispose() {
        bottom.stopIdle(); if (autoHeader != null) autoHeader.close();
        if (mediaController != null) mediaController.directNoticeProperty().removeListener(directNotice);
        dismissScan();
        if (screenReader != null) screenReader.close();
        if (catchUp != null) catchUp.close();
        if (assistant != null) assistant.close();
        toasts.dispose();
        if (recordingControls != null) recordingControls.close();
        if (deviceMenus != null) deviceMenus.close();
        chatPanel.dispose();
        manager.authClient().stopNetworkMonitoring(network);
        if (videoRoom) mediaSession.networkMonitor(null);
        if (screenPicker != null) screenPicker.close();
        if (screenOverlay != null) { screenOverlay.close(); screenOverlay = null; }
        if (screenImage != null) screenImage.imageProperty().unbind();
        if (cameraSettings != null) {
            cameraSettings.close();
            cameraSettings = null;
        }
        disposed = true;
        if (floatingShare != null) { floatingShare.close(); floatingShare = null; }
        filePanel.close();
        clock.stop();
        roomPoll.stop();
        panel.close();
        tiles.forEach(VideoTile::dispose);
        activeVideoTiles.clear();
        networkSignal.dispose();
        if (videoRoom) {
            manager.sfuSession().removeChatListener(chatNotifier);
            mediaSession.interaction().removeListener(interactionListener);
            if (whiteboard != null) whiteboard.close();
            if (gamePane != null) gamePane.close();
            Sounds.output(() -> null);
            // Navigation removes bindings only; SceneManager/MeetingSession own the active media.
            mediaSession.stateProperty().removeListener(connectionListener);
            connectionStatus.textProperty().unbind();
            connectionStatus.visibleProperty().unbind();
            connectionStatus.managedProperty().unbind();
            adaptiveStatus.textProperty().unbind();
            adaptiveStatus.visibleProperty().unbind();
            adaptiveStatus.managedProperty().unbind();
            mediaSession.roomProperty().removeListener(videoRoomListener);
            mediaSession.stageProperty().removeListener(stageListener);
            mediaSession.admissionProperty().removeListener(admissionListener);
            mediaController.cameraRequestedProperty().removeListener(cameraListener);
            mediaController.cameraPendingProperty().removeListener(cameraPendingListener);
            controls.camera.disableProperty().unbind();
            mediaController.audio().requestedProperty().removeListener(micListener);
            audioControls.errorProperty().removeListener(audioErrorListener);
            audioControls.dispose();
            mediaController.screen().requestedProperty().removeListener(shareListener);
            mediaController.screen().statusProperty().removeListener(audioErrorListener);
            mediaController
                    .screen()
                    .systemAudioEnabledProperty()
                    .removeListener(systemAudioListener);
            mediaController.screen().systemAudioStatusProperty().removeListener(audioErrorListener);
            systemAudioToggle = null;
        }
    }
}
