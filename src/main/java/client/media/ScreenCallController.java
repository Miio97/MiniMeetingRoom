package client.media;

import com.google.gson.JsonObject;

import common.meeting.RoomSnapshot;
import common.signaling.SignalException;

import javafx.application.Platform;
import javafx.beans.property.*;

import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import java.util.function.*;

/**
 * SCREEN has its own publication, capture and receive queues; camera is never stopped by screen
 * work.
 */
public final class ScreenCallController implements AutoCloseable {
    private record Subscription(
            String publication, String transport, NativeVideoSession.Peer peer) {}

    private final VideoCallController.Signaling signaling;
    private final Supplier<RoomSnapshot> room;
    private final Supplier<String> self;
    private final Supplier<List<ScreenVideoInput.Choice>> catalog;
    private final Function<ScreenVideoInput.Choice, VideoInput> inputFactory;
    private final SystemAudioController systemAudio;
    private final ScheduledThreadPoolExecutor worker =
            new ScheduledThreadPoolExecutor(
                    1, Thread.ofPlatform().daemon().name("screen-client-owner").factory());
    private final AtomicBoolean closed = new AtomicBoolean(),
            uiScheduled = new AtomicBoolean(),
            statusScheduled = new AtomicBoolean();
    private volatile MediaSourceState pushedSources;
    private volatile AdaptiveVideoPolicy.Profile quality = AdaptiveVideoPolicy.Profile.HD;
    private volatile NetworkSample.Limitation qualityReason = NetworkSample.Limitation.UNKNOWN;
    void quality(AdaptiveVideoPolicy.Profile profile, NetworkSample.Limitation reason, NetworkStatsConfig config) {
        if (profile == quality && reason == qualityReason) return;
        quality = profile;
        qualityReason = reason;
        submit(() -> {
            if (publisher != null) {
                publisher.quality(profile, reason, config);
                applyNetworkPause();
            }
            return null;
        }).exceptionally(failure -> { quality = null; failedReceive(failure); return null; });
    }
    private volatile String receiveLayer = "high";
    private final Map<String, String> receivedLayers = new ConcurrentHashMap<>();
    void receiveQuality(String layer) { receiveLayer = layer; }

    private volatile Set<String> demandedLayers = Set.of("low");

    void layers(Set<String> layers) {
        demandedLayers = Set.copyOf(layers);
        submit(() -> { if (publisher != null) publisher.layers(demandedLayers); return null; });
    }
    private final AtomicBoolean sourcesQueued = new AtomicBoolean();
    private volatile boolean background;

    public void catchUp(client.catchup.OpusReplay replay, boolean listening) {
        systemAudio.catchUp(replay, listening);
    }

    public boolean receivingAudio() { return systemAudio.receivingAudio(); }

    void roomFocus(boolean focused) {
        background = !focused;
        if (background) subscriptions.values().forEach(s -> s.peer().pausePresentation(true));
        systemAudio.roomFocus(focused);
        // A source refresh already in flight may have read the previous focus state.
        if (entered) submit(() -> {
            synchronize();
            return null;
        }).exceptionally(failure -> { failedReceive(failure); return null; });
    }

    void mediaSources(JsonObject activeSources, JsonObject pausedSources) {
        var next = new MediaSourceState(activeSources, pausedSources);
        if (closed.get() || next.equals(pushedSources)) return;
        pushedSources = next;
        refreshSources();
    }

    private void refreshSources() {
        if (!entered || !sourcesQueued.compareAndSet(false, true)) return;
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

    void roomChanged() {
        if (!closed.get()) refreshSources();
    }

    private final AtomicReference<String> latestStatus = new AtomicReference<>();
    private final Semaphore admission = new Semaphore(16);
    private final Set<CompletableFuture<?>> jobs = ConcurrentHashMap.newKeySet();
    private final Map<String, VideoFrameMailbox> frames = new ConcurrentHashMap<>();
    private final Map<String, Subscription> subscriptions = new ConcurrentHashMap<>();
    private final ReadOnlyBooleanWrapper requested = new ReadOnlyBooleanWrapper();
    private final ReadOnlyStringWrapper status = new ReadOnlyStringWrapper("");
    private final CameraSwitch sharing = new CameraSwitch(this::changed);
    private final CompletableFuture<Void> closeComplete = new CompletableFuture<>();
    private volatile boolean active, entered;
    private long publishedAt;
    private boolean shareRequestConfirmed, publicationConfirmed;
    private String ownPublication;
    private final Set<String> retiringTransports = new LinkedHashSet<>();
    private final AtomicLong previewEpoch = new AtomicLong();
    private NativeVideoSession nativeSession;
    private volatile NativeVideoSession.Peer publisher;
    private volatile boolean networkPaused;
    private boolean appliedNetworkPause;
    private volatile boolean userPaused;
    private final ReadOnlyBooleanWrapper sharingPaused = new ReadOnlyBooleanWrapper();
    public ReadOnlyBooleanProperty sharingPausedProperty() { return sharingPaused.getReadOnlyProperty(); }
    public CompletableFuture<Void> setSharingPaused(boolean value) {
        return submit(() -> {
            if (!active) throw new SignalException("NOT_SHARING");
            userPaused = value;
            applyNetworkPause();
            systemAudio.prioritizeVoice(networkPaused || userPaused);
            Platform.runLater(() -> sharingPaused.set(value));
            return null;
        });
    }

    CompletableFuture<Void> prioritizeVoice(boolean value) {
        networkPaused = value;
        var audioPause = systemAudio.prioritizeVoice(value || userPaused);
        return submit(
                        () -> {
                            applyNetworkPause();
                            return null;
                        })
                .thenCombine(audioPause, (a, b) -> null);
    }

    private void applyNetworkPause() throws Exception {
        // A new publisher must deliver RTP before entering voice priority.
        boolean pause = (networkPaused || userPaused) && publicationConfirmed;
        if (publisher != null && appliedNetworkPause != pause) publisher.pauseTransmission(pause);
        appliedNetworkPause = pause;
        if (networkPaused) {
            subscriptions.values().forEach(this::retire);
            subscriptions.clear();
        }
        flushUnsubscribes();
    }

    private void retire(Subscription subscription) {
        retiringTransports.add(subscription.transport());
        subscription.peer().close();
    }

    private void flushUnsubscribes() throws Exception {
        while (!retiringTransports.isEmpty()) {
            var batch = retiringTransports.stream().limit(6).toList();
            var ids = new com.google.gson.JsonArray();
            batch.forEach(ids::add);
            var body = new JsonObject();
            body.add("transports", ids);
            command("SCREEN_UNSUBSCRIBE", body);
            retiringTransports.removeAll(batch);
        }
    }

    void statsSources(List<MediaStatsSource> target) {
        if (!entered || !controlConnected || closed.get()) return;
        var current = publisher;
        if (current != null)
            target.add(
                    new MediaStatsSource(
                            current,
                            MediaStatsSource.Kind.SCREEN,
                            true,
                            networkPaused || userPaused,
                            current::statsAsync));
        for (var sub : subscriptions.values())
            target.add(
                    new MediaStatsSource(
                            sub.peer(),
                            MediaStatsSource.Kind.SCREEN,
                            false,
                            networkPaused,
                            sub.peer()::statsAsync));
    }

    private NativeVideoSession.Preview preview;
    private VideoInput input;
    private long lastSourceCheck;
    private volatile boolean prepared;
    private volatile ScreenVideoInput.Choice selectedSource;
    public ScreenVideoInput.Choice selectedSource() { return selectedSource; }

    public ScreenCallController(
            VideoCallController.Signaling signaling,
            Supplier<RoomSnapshot> room,
            Supplier<String> self,
            boolean headless) {
        this(
                signaling,
                room,
                self,
                headless ? List::of : ScreenVideoInput::choices,
                ScreenVideoInput::new,
                headless,
                WindowsSystemAudioInput::new);
    }

    public ScreenCallController(
            VideoCallController.Signaling signaling,
            Supplier<RoomSnapshot> room,
            Supplier<String> self,
            Supplier<List<ScreenVideoInput.Choice>> catalog) {
        this(signaling, room, self, catalog, ScreenVideoInput::new);
    }

    public ScreenCallController(
            VideoCallController.Signaling signaling,
            Supplier<RoomSnapshot> room,
            Supplier<String> self,
            Supplier<List<ScreenVideoInput.Choice>> catalog,
            Function<ScreenVideoInput.Choice, VideoInput> inputFactory) {
        this(signaling, room, self, catalog, inputFactory, false, WindowsSystemAudioInput::new);
    }

    ScreenCallController(
            VideoCallController.Signaling signaling,
            Supplier<RoomSnapshot> room,
            Supplier<String> self,
            Supplier<List<ScreenVideoInput.Choice>> catalog,
            Function<ScreenVideoInput.Choice, VideoInput> inputFactory,
            boolean headless,
            Supplier<SystemAudioInput> audioInputs) {
        systemAudio = new SystemAudioController(signaling, room, self, headless, audioInputs);
        this.signaling = signaling;
        this.room = room;
        this.self = self;
        this.catalog = catalog;
        this.inputFactory = inputFactory;
        worker.setRemoveOnCancelPolicy(true);
        worker.scheduleWithFixedDelay(
                () -> {
                    if (!entered || closed.get()) return;
                    try {
                        synchronize();
                    } catch (Exception | LinkageError failure) {
                        failedReceive(failure);
                    }
                },
                1,
                1,
                TimeUnit.SECONDS);
    }

    public void enter() {
        entered = true;
        systemAudio.enter();
        if (pushedSources != null) refreshSources();
    }

    private volatile boolean controlConnected = true;

    public void controlConnected(boolean connected) {
        systemAudio.controlConnected(connected);
        controlConnected = connected;
        if (!connected) pushedSources = null;
        if (!connected)
            submit(
                    () -> {
                        disconnect();
                        networkPaused = false;
                        appliedNetworkPause = false;
                        return null;
                    });
    }

    public boolean sharingNow() { return active && !closed.get(); }

    public ReadOnlyBooleanProperty requestedProperty() {
        return requested.getReadOnlyProperty();
    }

    public ReadOnlyStringProperty statusProperty() {
        return status.getReadOnlyProperty();
    }

    public ReadOnlyBooleanProperty systemAudioEnabledProperty() {
        return systemAudio.enabledProperty();
    }

    public ReadOnlyBooleanProperty systemAudioPendingProperty() {
        return systemAudio.pendingProperty();
    }

    public ReadOnlyStringProperty systemAudioStatusProperty() {
        return systemAudio.statusProperty();
    }

    public CompletableFuture<Void> setSystemAudioEnabled(boolean value) {
        return systemAudio.setEnabled(value);
    }

    public boolean systemAudioSupported() {
        return WindowsSystemAudioInput.supported();
    }

    public long receivedSystemAudioSamples(String participant) {
        return systemAudio.receivedSamples(participant);
    }

    void systemAudioSpeaker(Supplier<dev.onvoid.webrtc.media.audio.AudioDevice> speaker) {
        systemAudio.speaker(speaker);
    }

    void systemAudioSpeakerChanged() {
        systemAudio.speakerChanged();
    }

    public CompletableFuture<Void> closeComplete() {
        return closeComplete;
    }

    /** Identity changes when the sender switches source or a new subscription replaces it. */
    public Object scanSource(String participant) {
        if (closed.get() || !entered || !controlConnected || background) return null;
        if (participant.equals(self.get())) return publishedFrame() == null ? null : selectedSource;
        var sub = subscriptions.get(participant);
        return sub == null || sub.peer().presentationPaused() ? null : sub;
    }

    public VideoFrameMailbox frames(String participant) {
        return frames.computeIfAbsent(participant, ignored -> new VideoFrameMailbox());
    }

    /** FX thread only. The source picker also uses the local mailbox before publication. */
    public javafx.scene.image.Image publishedFrame() {
        if (!active || !requested.get() || userPaused || networkPaused || closed.get()) return null;
        String id = self.get();
        var mailbox = id == null ? null : frames.get(id);
        return mailbox == null ? null : mailbox.imageProperty().get();
    }

    public CompletableFuture<List<ScreenVideoInput.Choice>> choices() {
        return submit(catalog::get);
    }

    /** Keep the current publication alive while a replacement capture is checked locally. */
    public CompletableFuture<Void> changeSource(ScreenVideoInput.Choice choice) {
        Objects.requireNonNull(choice);
        long process = choice.window() ? WindowsDesktop.processId(choice.id()) : 0;
        if (choice.window() && process == 0)
            return CompletableFuture.failedFuture(new SignalException("SCREEN_CAPTURE_FAILED"));
        return submit(() -> {
            if (!active || publisher == null || !sharing.wanted()) throw new SignalException("NOT_SHARING");
            if (selectedSource != null && selectedSource.id() == choice.id() && selectedSource.window() == choice.window()) return null;
            var peer = publisher;
            VideoInput next = inputFactory.apply(choice);
            boolean installed = false;
            try {
                try (var probe = new VideoFrameMailbox(); var local = nativeSession.preview(next, probe)) {
                    next.start();
                    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
                    while (probe.receivedFrames() == 0) {
                        if (closed.get() || !sharing.wanted()) throw new CancellationException();
                        if (!next.available()) throw new SignalException("SCREEN_CAPTURE_FAILED");
                        if (System.nanoTime() >= deadline) throw new SignalException("SCREEN_NO_FRAMES");
                        Thread.sleep(30);
                    }
                }
                if (closed.get() || !sharing.wanted()) throw new CancellationException();
                var previous = input;
                peer.pauseInput();
                try {
                    peer.resumeInput(next);
                } catch (Exception | LinkageError failure) {
                    // The old input remains open until the new track is attached successfully.
                    try { peer.resumeInput(previous); }
                    catch (Exception | LinkageError rollback) {
                        failure.addSuppressed(rollback);
                        sharing.resetOff();
                        try { stop(true); } catch (Exception cleanup) { failure.addSuppressed(cleanup); }
                    }
                    throw failure;
                }
                input = next; installed = true; selectedSource = choice; lastSourceCheck = 0;
                peer.pauseTransmission((networkPaused || userPaused) && publicationConfirmed);
                previous.close();
                show("");
                return null;
            } finally {
                if (!installed) next.close();
            }
        }).thenCompose(ignored -> systemAudio.selectProcess(process));
    }

    public CompletableFuture<Void> preview(ScreenVideoInput.Choice choice) {
        long pid = choice.window() ? WindowsDesktop.processId(choice.id()) : 0;
        return systemAudio.selectProcess(pid).thenCompose(ignored -> previewInput(() -> inputFactory.apply(choice)))
                .thenRun(() -> selectedSource = choice);
    }

    public CompletableFuture<Void> previewInput(Supplier<VideoInput> factory) {
        long epoch = previewEpoch.incrementAndGet();
        return submit(
                () -> {
                    if (epoch != previewEpoch.get() || active) return null;
                    stopLocal();
                    try {
                        ensureNative();
                        input = factory.get();
                        preview = nativeSession.preview(input, frames(self.get()));
                        long before = frames(self.get()).receivedFrames();
                        input.start();
                        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
                        while (frames(self.get()).receivedFrames() <= before) {
                            if (epoch != previewEpoch.get() || closed.get())
                                throw new CancellationException();
                            if (System.nanoTime() > deadline)
                                throw new SignalException("SCREEN_NO_FRAMES");
                            Thread.sleep(30);
                        }
                        prepared = true;
                    } catch (Exception | LinkageError failure) {
                        stopLocal();
                        throw failure;
                    }
                    return null;
                });
    }

    public CompletableFuture<Void> endPreview() {
        previewEpoch.incrementAndGet();
        return submit(
                () -> {
                    if (!active) stopLocal();
                    return null;
                });
    }

    public CompletableFuture<Void> toggle(ScreenVideoInput.Choice choice) {
        long pid = choice.window() ? WindowsDesktop.processId(choice.id()) : 0;
        return systemAudio.selectProcess(pid).thenCompose(ignored -> toggleInput(() -> inputFactory.apply(choice)))
                .thenRun(() -> selectedSource = choice);
    }

    public CompletableFuture<Void> toggleInput(Supplier<VideoInput> factory) {
        return sharing.toggle(
                active,
                () ->
                        submit(
                                () -> {
                                    start(factory);
                                    return null;
                                }),
                () ->
                        submit(
                                () -> {
                                    stop(true);
                                    return null;
                                }));
    }

    public CompletableFuture<Void> stopShare() {
        return sharing.stop(
                active,
                () ->
                        submit(
                                () -> {
                                    stop(true);
                                    return null;
                                }));
    }

    public CompletableFuture<Void> publishPreparedScreen() {
        return sharing.publishPrepared(
                () -> prepared && !active,
                () ->
                        submit(
                                () -> {
                                    start(null);
                                    return null;
                                }),
                () ->
                        submit(
                                () -> {
                                    stop(true);
                                    return null;
                                }));
    }

    private void changed() {
        Runnable update =
                () ->
                        requested.set(
                                !closed.get() && (sharing.pending() ? sharing.wanted() : active));
        if (Platform.isFxApplicationThread()) update.run();
        else if (uiScheduled.compareAndSet(false, true))
            Platform.runLater(
                    () -> {
                        uiScheduled.set(false);
                        update.run();
                    });
    }

    private void ensureNative() {
        if (nativeSession == null) nativeSession = new NativeVideoSession();
    }

    private void wanted() {
        if (!sharing.wanted() || closed.get()) throw new CancellationException();
    }

    private void start(Supplier<VideoInput> factory) throws Exception {
        wanted();
        if (!entered || room.get() == null) throw new SignalException("NOT_A_MEMBER");
        boolean attempted = false;
        boolean reuse = factory == null && prepared && input != null;
        if (!reuse) stopLocal();
        try {
            ensureNative();
            wanted();
            if (reuse) {
                preview.close();
                preview = null;
                prepared = false;
            } else {
                input = Objects.requireNonNull(factory).get();
            }
            wanted();
            var settings = ScreenVideoInput.Settings.configured();
            publisher =
                    nativeSession.ice(signaling).publisher(
                            input, frames(self.get()), settings.bitrate(), settings.fps(), room.get().roomType() != common.meeting.RoomType.PERSONAL);
            long before = frames(self.get()).receivedFrames();
            wanted();
            if (!reuse) input.start();
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            while (!reuse && frames(self.get()).receivedFrames() <= before) {
                wanted();
                if (System.nanoTime() > deadline) throw new SignalException("SCREEN_NO_FRAMES");
                Thread.sleep(30);
            }
            JsonObject body = new JsonObject();
            body.addProperty("sdp", publisher.offer());
            body.addProperty("simulcast", publisher.simulcast());
            wanted();
            attempted = true;
            var reply = command("SCREEN_PUBLISH", body);
            ownPublication = reply.get("transport").getAsString();
            DirectMedia.published(signaling, "SCREEN", publisher, reply);
            quality = AdaptiveVideoPolicy.Profile.HD;
            qualityReason = NetworkSample.Limitation.UNKNOWN;
            publisher.layers(demandedLayers);
            wanted();
            publishedAt = System.nanoTime();
            shareRequestConfirmed = false;
            appliedNetworkPause = false;
            publicationConfirmed = false;
            active = true;
            systemAudio.publication(ownPublication);
            lastSourceCheck = 0;
            changed();
            show("");
        } catch (Exception | LinkageError failure) {
            try {
                stop(attempted);
            } catch (Exception cleanup) {
                failure.addSuppressed(cleanup);
            }
            if (!(failure instanceof CancellationException)) failed(failure);
            throw failure;
        }
    }

    private void stop(boolean notify) throws Exception {
        stopLocal();
        systemAudio.setEnabled(false);
        if (notify && room.get() != null) command("SCREEN_STOP", new JsonObject());
    }

    private void stopLocal() {
        userPaused = false;
        Platform.runLater(() -> sharingPaused.set(false));
        systemAudio.prioritizeVoice(networkPaused);
        systemAudio.publication(null);
        active = false;
        prepared = false;
        publishedAt = 0;
        shareRequestConfirmed = false;
        publicationConfirmed = false;
        ownPublication = null;
        appliedNetworkPause = false;
        VideoInput current = input;
        input = null;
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
            changed();
        }
    }

    private void synchronize() throws Exception {
        if (!controlConnected) return;
        RoomSnapshot snapshot = room.get();
        if (snapshot == null) {
            disconnect();
            return;
        }
        // Local capture failures retire only the publisher. Room receiving keeps running.
        try {
            var own =
                    snapshot.participants().stream()
                            .filter(p -> p.participantId().equals(self.get()))
                            .findFirst();
            boolean shareRequested = own.map(p -> p.mediaState().shareRequested()).orElse(false);
            if (publisher != null) {
                shareRequestConfirmed |= shareRequested;
                if (active && shareRequested && DirectMedia.migrate(signaling, "SCREEN", publisher)) {
                    publisher.close();
                    var settings = ScreenVideoInput.Settings.configured();
                    publisher = nativeSession.ice(signaling).publisher(input, frames(self.get()), settings.bitrate(), settings.fps(), false);
                    var body = new JsonObject();
                    body.addProperty("sdp", publisher.offer());
                    body.addProperty("simulcast", publisher.simulcast());
                    var result = command("SCREEN_PUBLISH", body);
                    ownPublication = result.get("transport").getAsString();
                    DirectMedia.published(signaling, "SCREEN", publisher, result);
                    systemAudio.publication(ownPublication);
                    publisher.layers(demandedLayers);
                    publisher.pauseTransmission(userPaused || networkPaused);
                }
                if ((publisher.failed() && !DirectMedia.waiting(signaling, "SCREEN", publisher))
                        || VideoCallController.shouldStopPublication(
                                shareRequested,
                                shareRequestConfirmed,
                                System.nanoTime() - publishedAt)) {
                    sharing.resetOff();
                    stop(true);
                }
            }
            if (active
                    && input != null
                    && System.nanoTime() - lastSourceCheck > TimeUnit.SECONDS.toNanos(3)) {
                lastSourceCheck = System.nanoTime();
                if (!input.available()) throw new SignalException("SCREEN_CAPTURE_FAILED");
            }
        } catch (Exception | LinkageError failure) {
            sharing.resetOff();
            try {
                stop(true);
            } catch (Exception cleanup) {
                failure.addSuppressed(cleanup);
            }
            failed(failure);
        }
        if (background && !DirectMedia.enabled(signaling)) {
            subscriptions.values().forEach(this::retire);
            subscriptions.clear();
            receivedLayers.clear();
            flushUnsubscribes();
            if (!active && !prepared && nativeSession != null) {
                nativeSession.close();
                nativeSession = null;
            }
            if (!active) return;
        }
        MediaSourceState sourceState = pushedSources;
        // The first outgoing RTP must be confirmed before voice priority can pause this
        // publication.
        if (sourceState == null || active && !publicationConfirmed) {
            JsonObject state = command("SCREEN_STATE", new JsonObject());
            publicationConfirmed |=
                    ownPublication != null
                            && state.has("publication")
                            && ownPublication.equals(state.get("publication").getAsString());
            if (sourceState == null)
                sourceState =
                        new MediaSourceState(
                                state.getAsJsonObject("sources"),
                                state.getAsJsonObject("pausedSources"));
        }
        applyNetworkPause();
        if (networkPaused || background && !DirectMedia.enabled(signaling)) return;
        JsonObject sources = sourceState.sources();
        for (String target : new ArrayList<>(subscriptions.keySet())) {
            var subscription = subscriptions.get(target);
            subscription.peer().pausePresentation(background);
            if (!sources.has(target)
                    || !subscription.publication().equals(sources.get(target).getAsString())
                    || subscription.peer().failed()) {
                retire(subscription);
                subscriptions.remove(target);
            }
        }
        flushUnsubscribes();
        for (var item : subscriptions.entrySet()) {
            if (!item.getValue().publication().startsWith("d_") && !receiveLayer.equals(receivedLayers.get(item.getKey()))) {
                var body = new JsonObject();
                body.addProperty("transport", item.getValue().transport());
                body.addProperty("layer", receiveLayer);
                command("SCREEN_LAYER", body);
                receivedLayers.put(item.getKey(), receiveLayer);
            }
        }
        receivedLayers.keySet().retainAll(subscriptions.keySet());
        for (var source : sources.entrySet()) {
            if (closed.get() || background && !DirectMedia.enabled(signaling)) return;
            String target = source.getKey();
            if (target.equals(self.get()) || subscriptions.containsKey(target)) continue;
            ensureNative();
            NativeVideoSession.Peer peer = nativeSession.ice(signaling).subscriber(frames(target));
            String transport = UUID.randomUUID().toString();
            try {
                JsonObject body = new JsonObject();
                body.addProperty("source", target);
                body.addProperty("layer", receiveLayer);
                body.addProperty("publication", source.getValue().getAsString());
                body.addProperty("sdp", body.get("publication").getAsString().startsWith("d_") ? "direct" : peer.offer());
                var reply = command("SCREEN_SUBSCRIBE", body, transport);
                transport = reply.get("transport").getAsString();
                peer.pausePresentation(background);
                DirectMedia.received(signaling, peer, body, reply);
                subscriptions.put(
                        target, new Subscription(source.getValue().getAsString(), transport, peer));
                peer.pausePresentation(background);
                receivedLayers.put(target, receiveLayer);
                show("");
            } catch (Exception | LinkageError failure) {
                retiringTransports.add(transport);
                peer.close();
                try {
                    flushUnsubscribes();
                } catch (Exception cleanup) {
                    failure.addSuppressed(cleanup);
                }
                failedReceive(failure);
            }
        }
        for (String participant : new ArrayList<>(frames.keySet()))
            if (snapshot.participants().stream()
                    .noneMatch(p -> p.participantId().equals(participant))) {
                VideoFrameMailbox old = frames.remove(participant);
                if (old != null) old.close();
            }
    }

    private JsonObject command(String type, JsonObject body) throws Exception {
        return command(type, body, UUID.randomUUID().toString());
    }

    private JsonObject command(String type, JsonObject body, String requestId) throws Exception {
        if (!controlConnected) throw new SignalException("CONNECTION_RESTORING");
        if (closed.get()) throw new SignalException("CONNECTION_CLOSED");
        try {
            return signaling.request(type, body, requestId).get(16, TimeUnit.SECONDS);
        } catch (ExecutionException failure) {
            if (failure.getCause() instanceof Exception cause) throw cause;
            throw failure;
        }
    }

    private void disconnect() {
        systemAudio.setEnabled(false);
        sharing.resetOff();
        boolean published = publisher != null;
        stopLocal();
        subscriptions.values().forEach(this::retire);
        subscriptions.clear();
        if (controlConnected && room.get() != null) {
            try {
                if (published)
                    signaling
                            .request("SCREEN_STOP", new JsonObject(), UUID.randomUUID().toString())
                            .get(3, TimeUnit.SECONDS);
                while (!retiringTransports.isEmpty()) {
                    var batch = retiringTransports.stream().limit(6).toList();
                    var ids = new com.google.gson.JsonArray();
                    batch.forEach(ids::add);
                    var body = new JsonObject();
                    body.add("transports", ids);
                    signaling
                            .request("SCREEN_UNSUBSCRIBE", body, UUID.randomUUID().toString())
                            .get(3, TimeUnit.SECONDS);
                    retiringTransports.removeAll(batch);
                }
            } catch (Exception failure) {
                failedReceive(failure);
            }
        }
    }

    private void show(String message) {
        latestStatus.set(message);
        if (!statusScheduled.compareAndSet(false, true)) return;
        Platform.runLater(
                () -> {
                    String value = latestStatus.getAndSet(null);
                    statusScheduled.set(false);
                    if (!closed.get() && value != null && !Objects.equals(status.get(), value))
                        status.set(value);
                    if (latestStatus.get() != null) show(latestStatus.get());
                });
    }

    private void failedReceive(Throwable failure) {
        String code = CameraErrors.screenReceiveCode(failure);

        show(CameraErrors.message(new SignalException(code)));
    }

    private void failed(Throwable failure) {
        show(CameraErrors.screenMessage(failure));
    }

    private <T> CompletableFuture<T> submit(Callable<T> action) {
        if (closed.get())
            return CompletableFuture.failedFuture(new SignalException("CONNECTION_CLOSED"));
        if (!admission.tryAcquire())
            return CompletableFuture.failedFuture(new SignalException("MEDIA_BUSY"));
        CompletableFuture<T> result = new CompletableFuture<>();
        jobs.add(result);
        try {
            worker.execute(
                    () -> {
                        try {
                            if (closed.get()) throw new SignalException("CONNECTION_CLOSED");
                            result.complete(action.call());
                        } catch (Exception | LinkageError failure) {
                            result.completeExceptionally(failure);
                        } finally {
                            jobs.remove(result);
                            admission.release();
                        }
                    });
        } catch (RejectedExecutionException failure) {
            jobs.remove(result);
            admission.release();
            result.completeExceptionally(new SignalException("CONNECTION_CLOSED"));
        }
        return result;
    }

    @Override
    public void close() {
        if (!closed.compareAndSet(false, true)) return;
        sharing.close();
        worker.shutdownNow();
        jobs.forEach(job -> job.completeExceptionally(new SignalException("CONNECTION_CLOSED")));
        jobs.clear();
        systemAudio.close();
        Thread.ofVirtual()
                .name("screen-client-close")
                .start(
                        () -> {
                            try {
                                while (!worker.awaitTermination(2, TimeUnit.SECONDS)) {}
                                disconnect();
                                if (nativeSession != null) nativeSession.close();
                                frames.values().forEach(VideoFrameMailbox::close);
                                systemAudio.closeComplete().get(24, TimeUnit.SECONDS);
                                closeComplete.complete(null);
                            } catch (Exception | LinkageError failure) {
                                closeComplete.completeExceptionally(
                                        new IllegalStateException("SCREEN_CLEANUP_FAILED"));
                            }
                        });
    }
}
