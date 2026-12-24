package client.media;

import com.google.gson.JsonObject;

import common.meeting.RoomSnapshot;
import common.signaling.SignalException;

import dev.onvoid.webrtc.media.MediaDevices;
import dev.onvoid.webrtc.media.video.VideoDevice;

import javafx.application.Platform;
import javafx.beans.property.*;

import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import java.util.function.Supplier;

/**
 * Bounded media owner and coalesced poll; camera metadata/preferences never queue ahead of receive
 * work.
 */
public final class VideoCallController implements AutoCloseable {
    @FunctionalInterface
    public interface Signaling {
        CompletableFuture<JsonObject> request(String type, JsonObject body, String requestId);
    }

    private record Subscription(
            String publication, String transport, NativeVideoSession.Peer peer) {}

    private final DirectMedia signaling;

    private final ReadOnlyStringWrapper directNotice = new ReadOnlyStringWrapper("");

    public ReadOnlyStringProperty directNoticeProperty() {
        return directNotice.getReadOnlyProperty();
    }

    public void directEvent(String type, JsonObject body) {
        signaling.event(type, body);
        if (!"DIRECT_ANSWER".equals(type)) {
            String message = switch (type) {
                case "DIRECT_TURN" -> "Đang truyền qua TURN. Chất lượng camera sẽ giảm để tiết kiệm băng thông.";
                case "DIRECT_FAILED" -> "Không thể kết nối âm thanh hoặc hình ảnh. Hãy rời phòng rồi vào lại để thử lại.";
                default -> "";
            };
            Platform.runLater(() -> { if (!closed.get()) directNotice.set(message); });
        }
        roomChanged();
    }
    private final AudioCallController audio;
    private final ScreenCallController screen;

    public ScreenCallController screen() {
        return screen;
    }

    public AudioCallController audio() {
        return audio;
    }

    private final Supplier<RoomSnapshot> room;
    private final Supplier<String> self;
    private final ThreadPoolExecutor worker =
            new ThreadPoolExecutor(
                    1,
                    1,
                    0,
                    TimeUnit.SECONDS,
                    new ArrayBlockingQueue<>(16),
                    Thread.ofPlatform().daemon().name("video-client-owner").factory());
    private final ThreadPoolExecutor receiver =
            new ThreadPoolExecutor(
                    1,
                    1,
                    0,
                    TimeUnit.SECONDS,
                    new ArrayBlockingQueue<>(8),
                    Thread.ofPlatform().daemon().name("video-client-receive").factory());
    private final AtomicBoolean receiving = new AtomicBoolean(),
            receiveAgain = new AtomicBoolean(),
            receiveReset = new AtomicBoolean();
    private final AtomicLong receiveEpoch = new AtomicLong();
    private NativeVideoSession receiveSession;
    private final ScheduledExecutorService timer =
            Executors.newSingleThreadScheduledExecutor(
                    Thread.ofPlatform().daemon().name("video-poll").factory());
    private final AtomicBoolean closed = new AtomicBoolean(),
            polling = new AtomicBoolean(),
            statusScheduled = new AtomicBoolean();
    private volatile MediaSourceState pushedSources;
    private final AtomicBoolean sourcesQueued = new AtomicBoolean();

    /**
     * MeetingSession validates recipient generation/revision before dispatching a full snapshot.
     */
    public void mediaSources(JsonObject snapshot) {
        layerPolicy = snapshot.deepCopy();
        submit(() -> { applyLayerPolicy(); return null; });
        JsonObject active = snapshot.getAsJsonObject("sources"),
                paused = snapshot.getAsJsonObject("pausedSources");
        acceptSources(
                new MediaSourceState(
                        MediaSourceState.kind(active, "VIDEO"),
                        MediaSourceState.kind(paused, "VIDEO")));
        audio.mediaSources(
                MediaSourceState.kind(active, "AUDIO"), MediaSourceState.kind(paused, "AUDIO"));
        screen.mediaSources(
                MediaSourceState.kind(active, "SCREEN"), MediaSourceState.kind(paused, "SCREEN"));
    }

    private void acceptSources(MediaSourceState next) {
        if (closed.get() || next.equals(pushedSources)) return;
        pushedSources = next;
        receiveEpoch.incrementAndGet();
        refreshSources();
    }

    private void refreshSources() {
        if (!sourcesQueued.compareAndSet(false, true)) return;
        var observed = pushedSources;
        submit(
                        () -> {
                            synchronize();
                            return null;
                        })
                .whenComplete(
                        (v, e) -> {
                            sourcesQueued.set(false);
                            if (!closed.get() && observed != pushedSources) refreshSources();
                        });
    }

    public void roomChanged() {
        if (closed.get()) return;
        refreshSources();
        audio.roomChanged();
        screen.roomChanged();
    }

    private final ThreadPoolExecutor preferences =
            new ThreadPoolExecutor(
                    1,
                    1,
                    0,
                    TimeUnit.SECONDS,
                    new ArrayBlockingQueue<>(8),
                    Thread.ofPlatform().daemon().name("camera-preferences").factory());
    private final ThreadPoolExecutor discovery =
            new ThreadPoolExecutor(
                    1,
                    1,
                    0,
                    TimeUnit.SECONDS,
                    new ArrayBlockingQueue<>(2),
                    Thread.ofPlatform().daemon().name("camera-discovery").factory());
    private final Set<CompletableFuture<?>> jobs = ConcurrentHashMap.newKeySet();
    private final Map<String, VideoFrameMailbox> frames = new ConcurrentHashMap<>();
    private final Map<String, Subscription> subscriptions = new ConcurrentHashMap<>();
    private volatile java.util.Set<String> viewport;
    private volatile String focusedParticipant;
    private volatile String galleryLayer = "low";
    private final Map<String, String> receivedLayers = new ConcurrentHashMap<>();
    private volatile JsonObject layerPolicy = new JsonObject();
    private Set<String> sentLayers = Set.of();

    public void visibleParticipants(java.util.Collection<String> participants, String focus) {
        visibleParticipants(participants, focus, "low");
    }

    public void visibleParticipants(java.util.Collection<String> participants, String focus, String layer) {
        if (!Objects.equals(focusedParticipant, focus) || !galleryLayer.equals(layer)) {
            galleryLayer = layer;
            focusedParticipant = focus;
            receiverLayers.promote(System.nanoTime());
            receiveEpoch.incrementAndGet();
            scheduleReceive();
        }
        visibleParticipants(participants);
    }

    private void applyLayerPolicy() {
        var demands = layerPolicy.getAsJsonObject("demands");
        if (demands == null) return;
        if (publisher != null && demands.has("VIDEO")) {
            var wanted = layers(demands, "VIDEO");
            if (wanted.contains("high") && !sentLayers.contains("high")) {
                adaptivePolicy.reset();
                statsBuffer.clear();
                appliedQuality = AdaptiveVideoPolicy.Profile.HD;
                appliedLimitation = NetworkSample.Limitation.UNKNOWN;
                publisher.quality(appliedQuality, appliedLimitation, statsConfig);
                Platform.runLater(() -> { if (!closed.get()) quality.set(AdaptiveVideoPolicy.Profile.HD); });
            }
            publisher.layers(wanted);
            sentLayers = wanted;
        }
        screen.layers(layers(demands, "SCREEN"));
    }

    private static Set<String> layers(JsonObject demands, String kind) {
        var result = new HashSet<String>();
        if (demands.has(kind)) for (var item : demands.getAsJsonArray(kind)) result.add(item.getAsString());
        return result;
    }

    private final ReceiverLayerPolicy receiverLayers = new ReceiverLayerPolicy();
    private String receiveLayer(String target) {
        String ceiling = Objects.equals(target, focusedParticipant) ? "high" : galleryLayer;
        if (ceiling.equals("low")) return ceiling;
        String allowed = receiverLayers.observe(latestStats(), System.nanoTime());
        return ceiling.equals("mid") && allowed.equals("high") ? "mid" : allowed;
    }
    private final AtomicBoolean viewportQueued = new AtomicBoolean();

    public void visibleParticipants(java.util.Collection<String> participants) {
        var selected = new java.util.LinkedHashSet<String>();
        for (String id : participants) {
            if (selected.size() == 12) break;
            if (id != null) selected.add(id);
        }
        var next = java.util.Set.copyOf(selected);
        if (next.equals(viewport)) return;
        viewport = next;
        receiveEpoch.incrementAndGet();
        if (viewportQueued.compareAndSet(false, true))
            submit(
                            () -> {
                                synchronize();
                                return null;
                            })
                    .whenComplete((v, e) -> viewportQueued.set(false));
    }

    private final NetworkStatsConfig statsConfig = NetworkStatsConfig.load();
    private final NetworkStatsBuffer statsBuffer = new NetworkStatsBuffer(statsConfig.capacity());
    private final NetworkQualityAnalyzer analyzer = new NetworkQualityAnalyzer();
    private final NetworkStatsCollector statsCollector;
    private final AdaptiveVideoPolicy adaptivePolicy = new AdaptiveVideoPolicy(statsConfig);
    private final AdaptiveVideoPolicy screenAdaptivePolicy = new AdaptiveVideoPolicy(statsConfig);
    private final AtomicBoolean adapting = new AtomicBoolean(),
            statsUiScheduled = new AtomicBoolean();

    private record StatsUpdate(long generation, NetworkStatsCalculator.CalculatedSample sample) {}

    private final AtomicReference<StatsUpdate> pendingStatsUi = new AtomicReference<>();
    private final AtomicLong statsGeneration = new AtomicLong();
    private volatile StatsUpdate currentStats;
    private volatile long lastAnalysis = Long.MIN_VALUE,
            lastStatsUi = Long.MIN_VALUE,
            lastApplyFailure = Long.MIN_VALUE;
    private volatile AdaptiveVideoPolicy.Profile appliedQuality = AdaptiveVideoPolicy.Profile.HD;
    private NetworkSample.Limitation appliedLimitation = NetworkSample.Limitation.UNKNOWN;
    private final ReadOnlyObjectWrapper<AdaptiveVideoPolicy.Profile> quality =
            new ReadOnlyObjectWrapper<>(AdaptiveVideoPolicy.Profile.HD);

    public ReadOnlyObjectProperty<AdaptiveVideoPolicy.Profile> qualityProperty() {
        return quality.getReadOnlyProperty();
    }

    private final ReadOnlyObjectWrapper<NetworkStatsCalculator.CalculatedSample> latestStats =
            new ReadOnlyObjectWrapper<>();

    public ReadOnlyObjectProperty<NetworkStatsCalculator.CalculatedSample> statsProperty() {
        return latestStats.getReadOnlyProperty();
    }

    public NetworkStatsCalculator.CalculatedSample latestStats() {
        var update = currentStats;
        return update != null && update.generation() == statsGeneration.get()
                ? update.sample()
                : null;
    }

    public NetworkSample[] networkHistory() {
        return statsBuffer.snapshot();
    }

    private final ReadOnlyStringWrapper status = new ReadOnlyStringWrapper("Camera đang tắt.");
    private final ReadOnlyBooleanWrapper publishing = new ReadOnlyBooleanWrapper();
    private final ReadOnlyBooleanWrapper cameraRequested = new ReadOnlyBooleanWrapper(),
            cameraPending = new ReadOnlyBooleanWrapper();
    private final CameraSwitch cameraSwitch = new CameraSwitch(this::updateCameraUi);
    private final Map<String, List<dev.onvoid.webrtc.media.video.VideoCaptureCapability>>
            formatCache = new ConcurrentHashMap<>();
    private volatile List<VideoDevice> knownCameras = List.of();
    private volatile boolean inMeeting;
    private volatile boolean controlConnected = true;

    /**
     * Transport recovery preserves the controller borrowed by the view, but never reopens capture.
     */
    public void controlConnected(boolean connected) {
        controlConnected = connected;
        audio.controlConnected(connected);
        screen.controlConnected(connected);
        if (!connected) {
            resumeCamera = false;
            pushedSources = null;
            layerPolicy = new JsonObject();
            sentLayers = Set.of();
            receiveEpoch.incrementAndGet();
            statsBuffer.reset(statsGeneration.incrementAndGet());
            statsCollector.reset();
            currentStats = null;
            pendingStatsUi.set(null);
        }
        if (!connected)
            submit(
                    () -> {
                        cameraSwitch.resetOff();
                        stopLocalCamera();
                        receiveEpoch.incrementAndGet();
                        receiveReset.set(true);
                        scheduleReceive();
                        adaptivePolicy.reset();
                        screenAdaptivePolicy.reset();
                        receiverLayers.reset();
                        appliedQuality = AdaptiveVideoPolicy.Profile.HD;
                        lastAnalysis = lastStatsUi = lastApplyFailure = Long.MIN_VALUE;
                        Platform.runLater(
                                () -> {
                                    if (!closed.get()) quality.set(AdaptiveVideoPolicy.Profile.HD);
                                });
                        return null;
                    });
    }

    private final AtomicReference<String> latestStatus = new AtomicReference<>();
    private final CompletableFuture<Void> closeComplete = new CompletableFuture<>();

    public CompletableFuture<Void> closeComplete() {
        return closeComplete;
    }

    private volatile boolean activeCamera, gestureOnly;
    private final java.util.concurrent.atomic.AtomicLong gestureRequest = new java.util.concurrent.atomic.AtomicLong();

    public boolean gestureOnly() { return gestureOnly; }

    /** This capture never enters the preview/publish path, including on tab resume. */
    public CompletableFuture<Void> startGestures() {
        long request = gestureRequest.incrementAndGet();
        java.util.function.BooleanSupplier wanted = () -> request == gestureRequest.get()
                && !closed.get() && !background && controlConnected && inMeeting && !activeCamera
                && !cameraSwitch.pending() && !cameraSwitch.wanted() && effects.checkPalm;
        // One-shot permission from the local capture dialog must not grant future publishing access.
        return submitTo(discovery, () -> {
                    requireWanted(wanted);
                    var device = CameraSelection.choose(CameraSelection.physicalDevices(deviceProvider.get()),
                            cameraConsent.read().preferredDevice());
                    return java.util.Map.entry(device, CameraFormats.read(device));
                }).orTimeout(10, TimeUnit.SECONDS).thenCompose(choice -> submit(() -> {
                    requireWanted(wanted);
                    stopLocalCamera();
                    try {
                        if (nativeSession == null) nativeSession = new NativeVideoSession();
                        input = nativeSession.withEffects(new CameraVideoInput(choice.getKey(), choice.getValue()),
                                effects, () -> false);
                        input.start();
                        inputStarted = true;
                        gestureOnly = true;
                        requireWanted(wanted);
                    } catch (Exception | LinkageError e) {
                        stopLocalCamera();
                        throw e;
                    }
                    return null;
                }));
    }

    public void stopGestures() {
        gestureRequest.incrementAndGet();
        if (gestureOnly) submit(() -> { if (gestureOnly) stopLocalCamera(); return null; });
    }

    public CompletableFuture<Void> privacyStop() {
        gestureRequest.incrementAndGet();
        resumeCamera = false;
        return cameraSwitch.stop(activeCamera || gestureOnly, this::stopCamera);
    }
    private long publishedAt;
    private boolean cameraRequestConfirmed;
    private NativeVideoSession nativeSession;
    private volatile NativeVideoSession.Peer publisher;
    private NativeVideoSession.Peer retainedPublisher;
    private String publisherTransport, retainedTransport, retainedRoom, retainedSelf;
    private long retainUntil;
    private ScheduledFuture<?> retentionExpiry;
    private static final long RETAIN_NANOS = TimeUnit.SECONDS.toNanos(30);
    private NativeVideoSession.Preview preview;
    private volatile VideoInput input;
    private boolean inputStarted;
    private final CameraConsentStore cameraConsent;
    private final Supplier<List<VideoDevice>> deviceProvider;

    public VideoCallController(
            Signaling signaling, Supplier<RoomSnapshot> room, Supplier<String> self) {
        this(
                signaling,
                room,
                self,
                CameraConsentStore.local(),
                MediaDevices::getVideoCaptureDevices);
    }

    public VideoCallController(
            Signaling signaling,
            Supplier<RoomSnapshot> room,
            Supplier<String> self,
            CameraConsentStore cameraConsent,
            Supplier<List<VideoDevice>> deviceProvider) {
        this(
                signaling,
                room,
                self,
                cameraConsent,
                deviceProvider,
                false,
                MicrophoneConsentStore.local());
    }

    public VideoCallController(
            Signaling signaling,
            Supplier<RoomSnapshot> room,
            Supplier<String> self,
            CameraConsentStore cameraConsent,
            Supplier<List<VideoDevice>> deviceProvider,
            boolean headless,
            MicrophoneConsentStore microphoneConsent) {
        this.signaling = new DirectMedia(signaling, room);
        this.room = room;
        this.self = self;
        this.audio = new AudioCallController(this.signaling, room, self, headless, microphoneConsent);
        this.screen = new ScreenCallController(this.signaling, room, self, headless);
        this.screen.systemAudioSpeaker(audio::preferredSpeaker);
        this.audio.onSpeakerChanged(screen::systemAudioSpeakerChanged);
        this.cameraConsent = Objects.requireNonNull(cameraConsent);
        this.deviceProvider = Objects.requireNonNull(deviceProvider);
        timer.scheduleWithFixedDelay(
                () -> {
                    if (closed.get() || room.get() == null || !polling.compareAndSet(false, true))
                        return;
                    submit(
                                    () -> {
                                        synchronize();
                                        return null;
                                    })
                            .whenComplete((value, failure) -> polling.set(false));
                },
                1,
                2,
                TimeUnit.SECONDS);
        statsCollector =
                new NetworkStatsCollector(
                        statsConfig, this::statsSources, this::captureMode, this::networkSample);
    }

    public ReadOnlyStringProperty statusProperty() {
        return status.getReadOnlyProperty();
    }

    public ReadOnlyBooleanProperty publishingProperty() {
        return publishing.getReadOnlyProperty();
    }

    public ReadOnlyBooleanProperty cameraRequestedProperty() {
        return cameraRequested.getReadOnlyProperty();
    }

    public ReadOnlyBooleanProperty cameraPendingProperty() {
        return cameraPending.getReadOnlyProperty();
    }

    private void updateCameraUi() {
        Runnable update =
                () -> {
                    publishing.set(!closed.get() && activeCamera);
                    cameraRequested.set(
                            !closed.get()
                                    && (cameraSwitch.pending()
                                            ? cameraSwitch.wanted()
                                            : activeCamera));
                    cameraPending.set(!closed.get() && cameraSwitch.pending());
                };
        if (Platform.isFxApplicationThread()) update.run();
        else Platform.runLater(update);
    }

    public VideoFrameMailbox frames(String participant) {
        return frames.computeIfAbsent(participant, ignored -> new VideoFrameMailbox());
    }

    public CompletableFuture<CameraConsentStore.Choice> cameraChoice() {
        return submitTo(preferences, cameraConsent::read).orTimeout(3, TimeUnit.SECONDS);
    }

    public CompletableFuture<Void> cameraAccess(boolean allowed) {
        return this.<Void>submitTo(
                        preferences,
                        () -> {
                            cameraConsent.access(allowed);
                            return null;
                        })
                .orTimeout(3, TimeUnit.SECONDS);
    }

    public CompletableFuture<Void> preferredCamera(VideoDevice device) {
        return this.<Void>submitTo(
                        preferences,
                        () -> {
                            cameraConsent.device(device.getDescriptor());
                            return null;
                        })
                .orTimeout(3, TimeUnit.SECONDS);
    }

    public CompletableFuture<List<VideoDevice>> cameras() {
        return submitTo(
                        discovery,
                        () -> {
                            requireCameraAccess();
                            knownCameras = CameraSelection.physicalDevices(deviceProvider.get());
                            return knownCameras;
                        })
                .orTimeout(6, TimeUnit.SECONDS);
    }

    private void requireCameraAccess() throws java.io.IOException {
        if (cameraConsent.read().access() != CameraConsentStore.Access.ALLOWED)
            throw new SignalException("CAMERA_PERMISSION_REQUIRED");
    }

    private final client.effects.CameraEffects effects = new client.effects.CameraEffects();

    public client.effects.CameraEffects effects() {
        return effects;
    }

    public boolean canUseStickers() {
        RoomSnapshot current = room.get();
        return controlConnected && inMeeting && current != null && current.participants().stream()
                .anyMatch(p -> p.participantId().equals(self.get()) && p.canUseStickers());
    }

    private VideoInput cameraInput(
            VideoDevice device,
            java.util.List<dev.onvoid.webrtc.media.video.VideoCaptureCapability> capabilities) {
        try {
            requireCameraAccess();
            return nativeSession.withEffects(
                    new CameraVideoInput(Objects.requireNonNull(device), capabilities),
                    effects, this::canUseStickers);
        } catch (Exception failure) {
            throw new CompletionException(failure);
        }
    }

    private volatile boolean background;
    private volatile boolean resumeCamera;

    /** A moderator can revoke the saved intent even while this tab has no publication. */
    public void hostStopped(String kind) {
        if ("AUDIO".equals(kind)) audio.hostStopped();
        if ("VIDEO".equals(kind)) {
            resumeCamera = false;
            cameraSwitch.resetOff();
            submit(() -> {
                stopLocalCamera();
                return null;
            }).exceptionally(failure -> { mediaFailure("host_stop", failure); return null; });
        }
    }

    public CompletableFuture<Void> roomFocus(boolean focused) {
        // A previous release may have failed while the native queue was full.
        // Re-submit a stop on retry, preserving the user's original intent.
        if (focused && !background) return CompletableFuture.completedFuture(null);
        if (!focused) gestureRequest.incrementAndGet();
        if (!focused && !background) resumeCamera = cameraSwitch.suspendForTab() && controlConnected;
        background = !focused;
        var sound = audio.roomFocus(focused);
        screen.roomFocus(focused);
        // One direct publication has one answer. Keep it negotiated while presentation is paused.
        if (!DirectMedia.enabled(signaling)) receiveEpoch.incrementAndGet();
        if (!focused) subscriptions.values().forEach(s -> s.peer().pausePresentation(true));
        if (inMeeting || !subscriptions.isEmpty()) scheduleReceive();
        CompletableFuture<Void> camera = CompletableFuture.completedFuture(null);
        if (!focused) {
            camera = stopCamera();
        } else {
            boolean start = resumeCamera && controlConnected && !activeCamera;
            resumeCamera = false;
            if (start) camera = toggleSelectedCamera(!inMeeting);
        }
        return CompletableFuture.allOf(sound, camera);
    }

    public CompletableFuture<Void> toggleSelectedCamera() {
        return toggleSelectedCamera(false);
    }

    private CompletableFuture<Void> toggleSelectedCamera(boolean previewOnly) {
        if (background) return CompletableFuture.failedFuture(new CancellationException());
        return cameraSwitch.toggle(
                activeCamera,
                () ->
                        cameraChoice()
                                .thenCombine(
                                        knownCameras.isEmpty()
                                                ? cameras()
                                                : CompletableFuture.completedFuture(knownCameras),
                                        (choice, devices) ->
                                                CameraSelection.choose(
                                                        devices, choice.preferredDevice()))
                                .thenCompose(device -> startRequestedCamera(device, previewOnly)),
                this::stopCamera);
    }

    public CompletableFuture<Void> toggleCamera(VideoDevice device, boolean previewOnly) {
        if (background) return CompletableFuture.failedFuture(new CancellationException());
        return cameraSwitch.toggle(
                activeCamera, () -> startRequestedCamera(device, previewOnly), this::stopCamera);
    }

    CompletableFuture<Void> toggleInput(Supplier<VideoInput> source, boolean previewOnly) {
        if (background) return CompletableFuture.failedFuture(new CancellationException());
        return cameraSwitch.toggle(
                activeCamera,
                () ->
                        previewOnly && !inMeeting
                                ? previewInput(source, cameraSwitch::wanted)
                                : startInput(source, cameraSwitch::wanted),
                this::stopCamera);
    }

    private CompletableFuture<Void> startRequestedCamera(VideoDevice device, boolean previewOnly) {
        if (!cameraSwitch.wanted())
            return CompletableFuture.failedFuture(new CancellationException());
        if (device == null)
            return CompletableFuture.failedFuture(new IllegalStateException("CAMERA_NOT_FOUND"));
        return cameraFormats(device)
                .thenCompose(
                        formats -> {
                            if (!cameraSwitch.wanted())
                                return CompletableFuture.failedFuture(new CancellationException());
                            return previewOnly && !inMeeting
                                    ? previewInput(
                                            () -> cameraInput(device, formats),
                                            cameraSwitch::wanted)
                                    : startInput(
                                            () -> cameraInput(device, formats),
                                            cameraSwitch::wanted);
                        });
    }

    private CompletableFuture<java.util.List<dev.onvoid.webrtc.media.video.VideoCaptureCapability>>
            cameraFormats(VideoDevice device) {
        return submitTo(
                        discovery,
                        () -> {
                            requireCameraAccess();
                            var cached = formatCache.get(device.getDescriptor());
                            if (cached != null) return cached;
                            var formats = CameraFormats.read(device);
                            formatCache.put(device.getDescriptor(), formats);
                            return formats;
                        })
                .orTimeout(10, TimeUnit.SECONDS)
                .whenComplete(
                        (value, error) -> {
                            if (error != null) mediaFailure("camera_formats", error);
                        });
    }

    public CompletableFuture<Void> startCamera(VideoDevice device) {
        return cameraFormats(device)
                .thenCompose(formats -> startInput(() -> cameraInput(device, formats)));
    }

    public CompletableFuture<Void> previewCamera(VideoDevice device) {
        return cameraFormats(device)
                .thenCompose(formats -> previewInput(() -> cameraInput(device, formats)));
    }

    public CompletableFuture<Void> previewInput(Supplier<VideoInput> source) {
        return previewInput(source, () -> true);
    }

    private CompletableFuture<Void> previewInput(
            Supplier<VideoInput> source, java.util.function.BooleanSupplier wanted) {
        return submit(
                () -> {
                    requireWanted(wanted);
                    if (publisher != null) throw new SignalException("ALREADY_PUBLISHING");
                    stopLocalCamera();
                    try {
                        if (nativeSession == null) nativeSession = new NativeVideoSession();
                        input = source.get();
                        var mailbox = previewFrames();
                        preview = nativeSession.preview(input, mailbox);
                        requireWanted(wanted);
                        long before = mailbox.receivedFrames();
                        input.start();
                        inputStarted = true;
                        awaitCameraFrame(mailbox, before, wanted);
                        activeCamera = true;
                        show(
                                "Camera xem trước • Chỉ bạn nhìn thấy. Video được gửi khi bạn vào"
                                        + " phòng họp.");
                    } catch (Exception | LinkageError failure) {
                        stopLocalCamera();
                        if (!(failure instanceof CancellationException)) {
                            mediaFailure("preview", failure);
                            show(CameraErrors.message(failure));
                        }
                        throw failure;
                    }
                    return null;
                });
    }

    public CompletableFuture<Void> publishPreparedCamera() {
        inMeeting = true;
        audio.enter();
        screen.enter();
        return cameraSwitch.publishPrepared(
                () -> activeCamera && publisher == null,
                () ->
                        submit(
                                () -> {
                                    publishInput(cameraSwitch::wanted);
                                    return null;
                                }),
                this::stopCamera);
    }

    public CompletableFuture<Void> startInput(Supplier<VideoInput> source) {
        return startInput(source, () -> true);
    }

    private CompletableFuture<Void> startInput(
            Supplier<VideoInput> source, java.util.function.BooleanSupplier wanted) {
        return submit(
                () -> {
                    requireWanted(wanted);
                    if (room.get() == null || self.get() == null)
                        throw new SignalException("NOT_A_MEMBER");
                    if (publisher != null) return null;
                    show("Đang bật camera và thiết lập WebRTC…");
                    if (!canReusePublisher()) stopLocalCamera();
                    try {
                        if (nativeSession == null) nativeSession = new NativeVideoSession();
                        input = source.get();
                        publishInput(wanted);
                    } catch (Exception | LinkageError failure) {
                        stopLocalCamera();
                        if (!(failure instanceof CancellationException)) {
                            mediaFailure("capture", failure);
                            show(CameraErrors.message(failure));
                        }
                        throw failure;
                    }
                    return null;
                });
    }

    private void publishInput(java.util.function.BooleanSupplier wanted) throws Exception {
        if (room.get() == null || self.get() == null) throw new SignalException("NOT_A_MEMBER");
        sentLayers = Set.of();
        boolean publicationAttempted = false;
        boolean reused = false;
        try {
            requireWanted(wanted);
            if (preview != null) {
                preview.close();
                preview = null;
            }
            if (closed.get()) throw new SignalException("CONNECTION_CLOSED");
            if (canReusePublisher()) {
                publisher = retainedPublisher;
                publisherTransport = retainedTransport;
                retainedPublisher = null;
                retainedTransport = null;
                if (retentionExpiry != null) {
                    retentionExpiry.cancel(false);
                    retentionExpiry = null;
                }
                try {
                    publisher.resumeInput(input);
                    reused = true;
                } catch (RuntimeException failure) {
                    publisher.close();
                    publisher = null;
                    publisherTransport = null;
                }
            }
            if (publisher == null) publisher = nativeSession.ice(signaling).publisher(input, frames(self.get()), 2500000, Math.min(30, input.fps()), room.get().roomType() != common.meeting.RoomType.PERSONAL);
            if (!inputStarted) {
                requireWanted(wanted);
                long before = frames(self.get()).receivedFrames();
                input.start();
                inputStarted = true;
                awaitCameraFrame(frames(self.get()), before, wanted);
            }
            if (reused) {
                requireWanted(wanted);
                JsonObject body = new JsonObject();
                body.addProperty("transport", publisherTransport);
                try {
                    command("VIDEO_RESUME", body);
                } catch (SignalException expired) {
                    if (!"MEDIA_REUSE_EXPIRED".equals(expired.code())) throw expired;
                    publisher.close();
                    publisher = nativeSession.ice(signaling).publisher(input, frames(self.get()), 2500000, Math.min(30, input.fps()), room.get().roomType() != common.meeting.RoomType.PERSONAL);
                    publisherTransport = null;
                    reused = false;
                }
            }
            if (!reused) {
                requireWanted(wanted);
                String offer = publisher.offer();
                requireWanted(wanted);
                JsonObject body = new JsonObject();
                body.addProperty("sdp", offer);
                body.addProperty("simulcast", publisher.simulcast());
                publicationAttempted = true;
                JsonObject answer = command("VIDEO_PUBLISH", body);
                publisherTransport =
                        answer.has("transport") ? answer.get("transport").getAsString() : null;
                DirectMedia.published(signaling, "VIDEO", publisher, answer);
            }
            if (closed.get()) throw new SignalException("CONNECTION_CLOSED");
            requireWanted(wanted);
            publisher.quality(appliedQuality, appliedLimitation, statsConfig);
            applyLayerPolicy();
            activeCamera = true;
            publishedAt = System.nanoTime();
            var acknowledgedRoom = room.get();
            cameraRequestConfirmed =
                    acknowledgedRoom != null
                            && acknowledgedRoom.participants().stream()
                                    .anyMatch(
                                            p ->
                                                    p.participantId().equals(self.get())
                                                            && p.mediaState().cameraRequested());
            show("Camera đang bật.");
        } catch (Exception | LinkageError failure) {
            stopLocalCamera();
            if (publicationAttempted || reused)
                try {
                    command("VIDEO_STOP", new JsonObject());
                } catch (Exception ignored) {
                }
            if (!(failure instanceof CancellationException)) {
                mediaFailure("publish", failure);
                show(CameraErrors.message(failure));
            }
            throw failure;
        }
    }

    private void requireWanted(java.util.function.BooleanSupplier wanted) {
        if (background || !wanted.getAsBoolean()) throw new CancellationException();
    }

    public VideoFrameMailbox previewFrames() {
        String participant = self.get();
        return frames(participant == null ? "local-preview" : participant);
    }

    private void awaitCameraFrame(VideoFrameMailbox mailbox, long before, java.util.function.BooleanSupplier wanted)
            throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (mailbox.receivedFrames() <= before) {
            requireWanted(wanted);
            if (closed.get()) throw new SignalException("CONNECTION_CLOSED");
            if (System.nanoTime() >= deadline) throw new IllegalStateException("CAMERA_NO_FRAMES");
            Thread.sleep(30);
        }
        requireWanted(wanted);
    }

    private void mediaFailure(String phase, Throwable failure) {
        Throwable cause = CameraErrors.unwrap(failure);
        String original = cause instanceof SignalException signal ? signal.code() : "UNCLASSIFIED";
    }

    public CompletableFuture<Void> stopCamera() {
        return submit(
                () -> {
                    boolean published = publisher != null;
                    if (published
                            && inMeeting
                            && controlConnected
                            && publisherTransport != null
                            && room.get() != null
                            && !publisher.failed()) {
                        try {
                            publisher.pauseInput();
                            // The native track is detached before closing its device/source.
                            if (input != null) {
                                input.close();
                                input = null;
                            }
                            inputStarted = false;
                            activeCamera = false;
                            publishedAt = 0;
                            cameraRequestConfirmed = false;
                            JsonObject body = new JsonObject();
                            body.addProperty("transport", publisherTransport);
                            command("VIDEO_PAUSE", body);
                            releaseRetained();
                            retainedPublisher = publisher;
                            retainedTransport = publisherTransport;
                            retainedRoom = room.get() == null ? null : room.get().roomId();
                            retainedSelf = self.get();
                            publisher = null;
                            publisherTransport = null;
                            retainUntil = System.nanoTime() + RETAIN_NANOS;
                            var retained = retainedPublisher;
                            retentionExpiry =
                                    timer.schedule(
                                            () ->
                                                    submit(
                                                            () -> {
                                                                if (retainedPublisher == retained) {
                                                                    releaseRetained();
                                                                    if (controlConnected
                                                                            && room.get() != null)
                                                                        command(
                                                                                "VIDEO_STOP",
                                                                                new JsonObject());
                                                                }
                                                                return null;
                                                            }),
                                            30,
                                            TimeUnit.SECONDS);
                        } catch (Exception | LinkageError failure) {
                            stopLocalCamera();
                            try {
                                command("VIDEO_STOP", new JsonObject());
                            } catch (Exception cleanup) {
                                failure.addSuppressed(cleanup);
                            }
                            // Old servers can still stop normally; reuse is an optional negotiated
                            // optimization.
                            if (!(failure instanceof SignalException signal)
                                    || !Set.of(
                                                    "UNKNOWN_MESSAGE",
                                                    "UNKNOWN_TYPE",
                                                    "UNKNOWN_OPERATION",
                                                    "MEDIA_REUSE_EXPIRED")
                                            .contains(signal.code())) throw failure;
                        }
                    } else {
                        stopLocalCamera();
                        if (published) command("VIDEO_STOP", new JsonObject());
                    }
                    show("Camera đã tắt. Bạn vẫn có thể nhận video của người khác.");
                    return null;
                });
    }

    private void stopLocalCamera() {
        gestureOnly = false;
        activeCamera = false;
        publishedAt = 0;
        cameraRequestConfirmed = false;
        // Stop capture before dropping native tracks; borrowed view mailboxes stay reusable.
        VideoInput current = input;
        input = null;
        inputStarted = false;
        try {
            if (current != null) current.close();
        } finally {
            if (preview != null) {
                preview.close();
                preview = null;
            }
            if (publisher != null) {
                publisher.close();
                publisher = null;
            }
            publisherTransport = null;
            releaseRetained();
        }
        show("Camera đã tắt.");
    }

    private boolean canReusePublisher() {
        RoomSnapshot current = room.get();
        return retainedPublisher != null
                && !retainedPublisher.failed()
                && controlConnected
                && current != null
                && System.nanoTime() < retainUntil
                && Objects.equals(retainedRoom, current.roomId())
                && Objects.equals(retainedSelf, self.get());
    }

    private void releaseRetained() {
        if (retentionExpiry != null) {
            retentionExpiry.cancel(false);
            retentionExpiry = null;
        }
        if (retainedPublisher != null) {
            retainedPublisher.close();
            retainedPublisher = null;
        }
        retainedTransport = retainedRoom = retainedSelf = null;
        retainUntil = 0;
    }

    private void synchronize() throws Exception {
        if (!controlConnected || background && !DirectMedia.enabled(signaling)) return;
        RoomSnapshot current = room.get();
        if (current == null) {
            stopLocalCamera();
            return;
        }
        String own = self.get();
        boolean requested =
                current.participants().stream()
                        .anyMatch(
                                p ->
                                        p.participantId().equals(own)
                                                && p.mediaState().cameraRequested());
        if (publisher != null) {
            cameraRequestConfirmed |= requested;
            if (activeCamera && requested && DirectMedia.migrate(signaling, "VIDEO", publisher)) {
                publisher.close();
                publisher = nativeSession.ice(signaling).publisher(input, frames(own), 2500000, Math.min(30, input.fps()), false);
                var body = new JsonObject();
                body.addProperty("sdp", publisher.offer());
                body.addProperty("simulcast", publisher.simulcast());
                var result = command("VIDEO_PUBLISH", body);
                publisherTransport = result.get("transport").getAsString();
                DirectMedia.published(signaling, "VIDEO", publisher, result);
                applyLayerPolicy();
            }
            if (current.roomType() == common.meeting.RoomType.PERSONAL) {
                boolean sharing = current.participants().stream().anyMatch(p -> p.mediaState().sharePublishing());
                publisher.cameraCeiling(!sharing ? AdaptiveVideoPolicy.Profile.HD : DirectMedia.enabled(signaling)
                        ? AdaptiveVideoPolicy.Profile.LOW : AdaptiveVideoPolicy.Profile.SAVING);
            }
            if ((publisher.failed() && !DirectMedia.waiting(signaling, "VIDEO", publisher))
                    || shouldStopPublication(
                            requested, cameraRequestConfirmed, System.nanoTime() - publishedAt)) {
                cameraSwitch.resetOff();
                stopLocalCamera();
            }
        }
        scheduleReceive();
    }

    private void scheduleReceive() {
        receiveAgain.set(true);
        if (closed.get() || !receiving.compareAndSet(false, true)) return;
        submitTo(
                        receiver,
                        () -> {
                            do {
                                receiveAgain.set(false);
                                synchronizeReceived();
                            } while (receiveAgain.get() && !closed.get());
                            return null;
                        })
                .whenComplete(
                        (v, e) -> {
                            if (e != null)
                                receiveAgain.set(
                                        false); // A failed transport retries on the bounded
                            // periodic tick.
                            receiving.set(false);
                            if (!closed.get() && receiveAgain.get()) scheduleReceive();
                        });
    }

    private void disposeReceived() {
        subscriptions.values().forEach(s -> s.peer().close());
        subscriptions.clear();
        receivedLayers.clear();
        if (receiveSession != null) {
            receiveSession.close();
            receiveSession = null;
        }
    }

    private void synchronizeReceived() throws Exception {
        if (receiveReset.getAndSet(false)) disposeReceived();
        if (!controlConnected || closed.get()) return;
        RoomSnapshot current = room.get();
        if (current == null) {
            disposeReceived();
            return;
        }
        if (background && !DirectMedia.enabled(signaling)
                || appliedQuality == AdaptiveVideoPolicy.Profile.VOICE_PRIORITY) {
            var stopped = new ArrayList<>(subscriptions.values());
            try {
                unsubscribe(stopped);
            } finally {
                subscriptions.clear();
                disposeReceived();
            }
            return;
        }
        String own = self.get();
        long epoch = receiveEpoch.get();
        MediaSourceState sourceState = pushedSources;
        JsonObject sources;
        try {
            if (sourceState == null) {
                JsonObject state = command("VIDEO_STATE", new JsonObject());
                sourceState =
                        new MediaSourceState(
                                state.getAsJsonObject("sources"),
                                state.getAsJsonObject("pausedSources"));
            }
            sources = sourceState.sources();
        } catch (Exception failure) {
            disposeReceived();
            show("Kết nối nhận video gián đoạn; đang chờ đồng bộ lại.");
            throw failure;
        }
        var stopped = new ArrayList<Subscription>();
        for (String target : new ArrayList<>(subscriptions.keySet())) {
            Subscription subscription = subscriptions.get(target);
            boolean retained = sourceState.retained(target, subscription.publication());
            subscription.peer().pausePresentation(background || retained);
            if ((!sources.has(target) && !retained)
                    || viewport != null && !viewport.contains(target)
                    || sources.has(target)
                            && !sources.get(target).getAsString().equals(subscription.publication())
                    || subscription.peer().failed()) {
                subscription.peer().close();
                subscriptions.remove(target);
                stopped.add(subscription);
            }
        }
        unsubscribe(stopped);
        for (var item : subscriptions.entrySet()) {
            String layer = receiveLayer(item.getKey());
            if (!item.getValue().publication().startsWith("d_") && !layer.equals(receivedLayers.get(item.getKey()))) {
                var body = new JsonObject();
                body.addProperty("transport", item.getValue().transport());
                body.addProperty("layer", layer);
                command("VIDEO_LAYER", body);
                receivedLayers.put(item.getKey(), layer);
            }
        }
        receivedLayers.keySet().retainAll(subscriptions.keySet());
        if (subscriptions.isEmpty() && sources.isEmpty() && receiveSession != null) {
            receiveSession.close();
            receiveSession = null;
        }
        for (var source : sources.entrySet()) {
            if (closed.get() || epoch != receiveEpoch.get()) return;
            String target = source.getKey(), publication = source.getValue().getAsString();
            if (viewport != null && !viewport.contains(target)) continue;
            if (target.equals(own)
                    || subscriptions.containsKey(target)
                    || current.participants().stream()
                            .noneMatch(p -> p.participantId().equals(target))) continue;
            if (receiveSession == null) receiveSession = new NativeVideoSession();
            NativeVideoSession.Peer peer = receiveSession.ice(signaling).subscriber(frames(target));
            try {
                JsonObject body = new JsonObject();
                body.addProperty("source", target);
                body.addProperty("layer", receiveLayer(target));
                body.addProperty("publication", publication);
                body.addProperty("sdp", body.get("publication").getAsString().startsWith("d_") ? "direct" : peer.offer());
                JsonObject answer = command("VIDEO_SUBSCRIBE", body);
                peer.pausePresentation(background);
                DirectMedia.received(signaling, peer, body, answer);
                var ready =
                        new Subscription(publication, answer.get("transport").getAsString(), peer);
                if (closed.get()
                        || !controlConnected
                        || epoch != receiveEpoch.get()
                        || room.get() == null
                        || !Objects.equals(current.roomId(), room.get().roomId())) {
                    unsubscribe(List.of(ready));
                    continue;
                }
                subscriptions.put(target, ready);
                peer.pausePresentation(background);
                receivedLayers.put(target, receiveLayer(target));
            } catch (Exception failure) {
                peer.close();
                mediaFailure("subscribe", failure);
                show("Không nhận được một video: " + CameraErrors.message(failure));
            }
        }
        for (String participant : new ArrayList<>(frames.keySet()))
            if (current.participants().stream()
                    .noneMatch(p -> p.participantId().equals(participant))) {
                VideoFrameMailbox old = frames.remove(participant);
                if (old != null) old.close();
            }
        if (preview == null && (activeCamera || !subscriptions.isEmpty()))
            show((DirectMedia.enabled(signaling) ? "Video qua P2P • " : "Video qua WebRTC/SFU • ") + subscriptions.size() + " luồng camera nhận.");
    }

    private void unsubscribe(java.util.List<Subscription> subscriptions) throws Exception {
        if (subscriptions.isEmpty()) return;
        var ids = new com.google.gson.JsonArray();
        for (var subscription : subscriptions) {
            subscription.peer().close();
            ids.add(subscription.transport());
        }
        var body = new JsonObject();
        body.add("transports", ids);
        command("VIDEO_UNSUBSCRIBE", body);
    }

    // A room event may lag the VIDEO_PUBLISH reply. A confirmed host stop still applies
    // immediately.
    static boolean shouldStopPublication(boolean requested, boolean confirmed, long elapsedNanos) {
        return !requested && (confirmed || elapsedNanos >= TimeUnit.SECONDS.toNanos(5));
    }

    private JsonObject command(String type, JsonObject body) throws Exception {
        if (!controlConnected) throw new SignalException("CONNECTION_RESTORING");
        if (closed.get()) throw new SignalException("CONNECTION_CLOSED");
        try {
            return signaling
                    .request(type, body, UUID.randomUUID().toString())
                    .get(16, TimeUnit.SECONDS);
        } catch (ExecutionException failure) {
            if (failure.getCause() instanceof Exception cause) throw cause;
            throw failure;
        }
    }

    private <T> CompletableFuture<T> submit(Callable<T> operation) {
        return submitTo(worker, operation);
    }

    private <T> CompletableFuture<T> submitTo(ThreadPoolExecutor executor, Callable<T> operation) {
        CompletableFuture<T> result = new CompletableFuture<>();
        if (closed.get()) {
            result.completeExceptionally(new SignalException("CONNECTION_CLOSED"));
            return result;
        }
        jobs.add(result);
        try {
            executor.execute(
                    () -> {
                        try {
                            if (closed.get()) throw new SignalException("CONNECTION_CLOSED");
                            result.complete(operation.call());
                        } catch (Exception | LinkageError failure) {
                            result.completeExceptionally(failure);
                        } finally {
                            jobs.remove(result);
                        }
                    });
        } catch (RejectedExecutionException busy) {
            jobs.remove(result);
            result.completeExceptionally(new SignalException("VIDEO_BUSY"));
        }
        return result;
    }

    private void show(String text) {
        latestStatus.set(text);
        if (!statusScheduled.compareAndSet(false, true)) return;
        Platform.runLater(
                () -> {
                    String value = latestStatus.getAndSet(null);
                    if (value != null && !Objects.equals(status.get(), value)) status.set(value);
                    updateCameraUi();
                    statusScheduled.set(false);
                    if (latestStatus.get() != null) show(latestStatus.get());
                });
    }

    private List<MediaStatsSource> statsSources() {
        if (!inMeeting || !controlConnected || closed.get() || room.get() == null) return List.of();
        List<MediaStatsSource> sources = new ArrayList<>();
        var current = publisher;
        if (current != null)
            sources.add(
                    new MediaStatsSource(
                            current,
                            MediaStatsSource.Kind.CAMERA,
                            true,
                            appliedQuality == AdaptiveVideoPolicy.Profile.VOICE_PRIORITY,
                            current::statsAsync));
        for (var sub : subscriptions.values())
            sources.add(
                    new MediaStatsSource(
                            sub.peer(),
                            MediaStatsSource.Kind.CAMERA,
                            false,
                            sub.peer().presentationPaused(),
                            sub.peer()::statsAsync));
        audio.statsSources(sources);
        screen.statsSources(sources);
        return sources;
    }

    private int[] captureMode() {
        var source = input;
        return source == null
                ? new int[] {0, 0, 0}
                : new int[] {source.width(), source.height(), source.fps()};
    }

    /**
     * One collector owns writes. Tests inject the same compact samples, never a second quality
     * manager.
     */
    CompletableFuture<Void> networkSample(NetworkSample sample) {
        return networkSample(statsGeneration.get(), sample);
    }

    private CompletableFuture<Void> networkSample(long generation, NetworkSample sample) {
        if (sample == null) {
            if (generation == statsGeneration.get() && !closed.get()) {
                statsBuffer.clear();
                currentStats = null;
                pendingStatsUi.set(new StatsUpdate(generation, null));
                scheduleStatsUi();
            }
            return CompletableFuture.completedFuture(null);
        }
        if (!controlConnected
                || !inMeeting
                || closed.get()
                || room.get() == null
                || !statsBuffer.add(sample, generation))
            return CompletableFuture.completedFuture(null);
        audio.networkSample(sample);

        if (lastAnalysis != Long.MIN_VALUE
                && sample.atNanos() - lastAnalysis
                        < TimeUnit.MILLISECONDS.toNanos(statsConfig.analysisMs()))
            return CompletableFuture.completedFuture(null);
        var history = statsBuffer.snapshot();
        var analysis = analyzer.analyze(history, statsConfig);
        var screenSettings = ScreenVideoInput.Settings.configured();
        var screenHistory = java.util.Arrays.stream(history).map(s -> new NetworkSample(s.atNanos(),
                s.screenUp(), s.screenDown(), s.voiceUp(), s.voiceDown(), s.screenUp(), s.screenDown(),
                screenSettings.width(), screenSettings.height(), screenSettings.fps())).toArray(NetworkSample[]::new);
        var screenAnalysis = analyzer.analyze(screenHistory, statsConfig);
        currentStats =
                new StatsUpdate(generation, NetworkStatsCalculator.display(sample, analysis));
        screen.receiveQuality(receiverLayers.observe(currentStats.sample(), System.nanoTime()));
        if (lastStatsUi == Long.MIN_VALUE
                || sample.atNanos() - lastStatsUi
                        >= TimeUnit.MILLISECONDS.toNanos(statsConfig.uiMs())) {
            lastStatsUi = sample.atNanos();
            pendingStatsUi.set(currentStats);
            scheduleStatsUi();
        }
        lastAnalysis = sample.atNanos();
        if (!statsConfig.adaptiveEnabled()) return CompletableFuture.completedFuture(null);
        if (!adapting.compareAndSet(false, true)) return CompletableFuture.completedFuture(null);
        return this.<Void>submit(
                        () -> {
                            if (generation != statsGeneration.get()
                                    || !controlConnected
                                    || closed.get()
                                    || room.get() == null
                                    || System.nanoTime() - sample.atNanos()
                                            > TimeUnit.SECONDS.toNanos(3)) return null;
                            screen.quality(screenAdaptivePolicy.observe(screenAnalysis), screenAnalysis.limitation(), statsConfig);
                            var next = adaptivePolicy.observe(analysis);
                            var reason = analysis.limitation();
                            if (appliedLimitation == NetworkSample.Limitation.CPU_LIMITED
                                    && reason != NetworkSample.Limitation.CPU_LIMITED
                                    && !analysis.recover())
                                reason = NetworkSample.Limitation.CPU_LIMITED;
                            if (next == appliedQuality
                                    && (reason == NetworkSample.Limitation.CPU_LIMITED)
                                            == (appliedLimitation
                                                    == NetworkSample.Limitation.CPU_LIMITED))
                                return null;
                            if (lastApplyFailure != Long.MIN_VALUE
                                    && sample.atNanos() - lastApplyFailure
                                            < TimeUnit.SECONDS.toNanos(5)) return null;
                            try {
                                if (publisher != null) publisher.quality(next, reason, statsConfig);
                                screen.prioritizeVoice(
                                                next == AdaptiveVideoPolicy.Profile.VOICE_PRIORITY)
                                        .whenComplete(
                                                (ignored, failure) -> {
                                                    if (failure != null && !closed.get())
                                                        mediaFailure("adaptive_screen", failure);
                                                });
                                if ((next == AdaptiveVideoPolicy.Profile.VOICE_PRIORITY)
                                        != (appliedQuality
                                                == AdaptiveVideoPolicy.Profile.VOICE_PRIORITY))
                                    receiveEpoch.incrementAndGet();
                                appliedQuality = next;
                                appliedLimitation = reason;
                                lastApplyFailure = Long.MIN_VALUE;
                                scheduleReceive();
                                Platform.runLater(
                                        () -> {
                                            if (!closed.get()
                                                    && generation == statsGeneration.get())
                                                quality.set(next);
                                        });
                            } catch (RuntimeException failure) {
                                lastApplyFailure = sample.atNanos();
                                mediaFailure("adaptive_quality", failure);
                            }
                            return null;
                        })
                .whenComplete((ignored, failure) -> adapting.set(false));
    }

    private void scheduleStatsUi() {
        if (!statsUiScheduled.compareAndSet(false, true)) return;
        Platform.runLater(
                () -> {
                    var update = pendingStatsUi.getAndSet(null);
                    if (!closed.get()
                            && update != null
                            && update.generation() == statsGeneration.get())
                        latestStats.set(update.sample());
                    statsUiScheduled.set(false);
                });
    }

    @Override
    public void close() {
        if (!closed.compareAndSet(false, true)) return;
        statsBuffer.reset(statsGeneration.incrementAndGet());
        statsCollector.close();
        currentStats = null;
        pendingStatsUi.set(null);
        try {
            Platform.runLater(() -> latestStats.set(null));
        } catch (IllegalStateException ignored) {
            latestStats.set(null);
        }
        cameraSwitch.close();
        audio.close();
        screen.close();
        formatCache.clear();
        knownCameras = List.of();
        timer.shutdownNow();
        worker.shutdownNow();
        receiver.shutdownNow();
        preferences.shutdownNow();
        discovery.shutdownNow();
        frames.values().forEach(VideoFrameMailbox::close);
        jobs.forEach(
                future -> future.completeExceptionally(new SignalException("CONNECTION_CLOSED")));
        jobs.clear();
        Thread.ofVirtual()
                .name("video-client-close")
                .start(
                        () -> {
                            try {
                                try {
                                    while (!worker.awaitTermination(2, TimeUnit.SECONDS)) {
                                        /* Do not dispose a factory still used by a native call. */
                                    }
                                } catch (InterruptedException interrupted) {
                                    Thread.currentThread().interrupt();
                                    return;
                                }
                                while (!receiver.awaitTermination(2, TimeUnit.SECONDS)) {
                                    /* Native receiver owns its factory until stopped. */
                                }
                                stopLocalCamera();
                                disposeReceived();
                                if (nativeSession != null) nativeSession.close();
                                audio.closeComplete().get(20, TimeUnit.SECONDS);
                                screen.closeComplete().get(20, TimeUnit.SECONDS);
                                show("Video đã đóng.");

                                closeComplete.complete(null);
                            } catch (Exception | LinkageError failure) {
                                closeComplete.completeExceptionally(
                                        new IllegalStateException("VIDEO_CLEANUP_FAILED"));
                            }
                        });
    }
}
