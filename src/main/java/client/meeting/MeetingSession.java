package client.meeting;

import client.filetransfer.PeerFileClient;
import client.signalingapi.SignalingClient;

import com.google.gson.Gson;
import com.google.gson.JsonObject;

import common.meeting.*;
import common.signaling.SignalException;
import common.signaling.SignalMessage;

import javafx.application.Platform;
import javafx.beans.property.*;
import javafx.collections.FXCollections;
import javafx.collections.ObservableList;

import java.io.IOException;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/**
 * One owner across lobby/prejoin/meeting. Views borrow properties; only this owner closes
 * transport.
 */
public final class MeetingSession implements AutoCloseable {
    public enum State {
        READY,
        CONNECTING,
        CONNECTED,
        RECONNECTING,
        DISCONNECTED,
        CLOSED
    }

    private static final Gson JSON = new Gson();
    private final String token;
    private final Instant expiresAt;

    @FunctionalInterface
    public interface TransportFactory {
        SignalingClient create(java.util.function.Consumer<SignalMessage> listener)
                throws java.io.IOException;
    }

    private final TransportFactory transports;
    private final java.util.function.Function<MeetingSession, client.media.VideoCallController>
            mediaFactory;
    private final Object transportLock = new Object();
    private final java.util.Set<CompletableFuture<?>> jobs = ConcurrentHashMap.newKeySet();
    private final AtomicBoolean refreshAgain = new AtomicBoolean();
    private final ArrayBlockingQueue<SignalMessage> incomingRoom = new ArrayBlockingQueue<>(64);
    private final AtomicBoolean applyingRoom = new AtomicBoolean();
    private final ThreadPoolExecutor worker =
            new ThreadPoolExecutor(
                    1,
                    1,
                    0,
                    TimeUnit.SECONDS,
                    new ArrayBlockingQueue<>(32),
                    Thread.ofPlatform().daemon().name("meeting-client-owner").factory());
    private final AtomicBoolean closed = new AtomicBoolean(),
            refreshing = new AtomicBoolean(),
            fxScheduled = new AtomicBoolean();
    private final AtomicBoolean applicationLeaving = new AtomicBoolean(),
            roomTerminated = new AtomicBoolean();
    private CompletableFuture<Void> applicationLeave;
    private volatile boolean admissionPending;
    private final ScheduledExecutorService recoveryTimer =
            Executors.newSingleThreadScheduledExecutor(
                    Thread.ofPlatform().daemon().name("meeting-recovery").factory());
    private final Object recoveryLock = new Object();
    private final java.time.Duration recoveryGrace;
    private volatile Recovery recovery;

    private record Recovery(String roomId, String participantId, long deadline) {}

    private final AtomicReference<Update> latest = new AtomicReference<>();
    private final ReadOnlyObjectWrapper<State> state = new ReadOnlyObjectWrapper<>(State.READY);
    private final ReadOnlyObjectWrapper<RoomSnapshot> room = new ReadOnlyObjectWrapper<>();
    private final ReadOnlyObjectWrapper<AdmissionState> admission = new ReadOnlyObjectWrapper<>();
    private final ObservableList<ParticipantView> participants =
            FXCollections.observableArrayList();
    private final ReadOnlyStringWrapper notice =
            new ReadOnlyStringWrapper("Phòng và thành viên kết nối máy chủ; media chưa sẵn sàng.");
    private volatile SignalingClient client;
    private client.network.NetworkMonitor networkMonitor;

    public void networkMonitor(client.network.NetworkMonitor monitor) {
        synchronized (transportLock) {
            networkMonitor = monitor;
            if (client != null) client.networkMonitor(monitor);
        }
    }
    private volatile RoomSnapshot snapshot;
    private volatile String self;
    private volatile JsonObject stageView;
    private final ReadOnlyObjectWrapper<JsonObject> stage = new ReadOnlyObjectWrapper<>();
    public ReadOnlyObjectProperty<JsonObject> stageProperty() { return stage.getReadOnlyProperty(); }
    public String mainParticipant() {
        var view = stageView;
        if (view != null && view.has("primary")) return view.get("primary").getAsString();
        return snapshot == null ? null : snapshot.hostParticipantId();
    }
    public List<ParticipantView> stageParticipants() {
        var current = snapshot;
        if (current == null) return List.of();
        var order = new ArrayList<String>();
        var view = stageView;
        if (view != null && view.has("order")) for (var id : view.getAsJsonArray("order")) order.add(id.getAsString());
        return current.participants().stream().sorted(java.util.Comparator.comparingInt(p -> {
            int index = order.indexOf(p.participantId());
            return index < 0 ? Integer.MAX_VALUE : index;
        })).toList();
    }
    private synchronized void applyStage(SignalingClient transport, String roomId, JsonObject body) {
        if (client != transport || snapshot == null || !snapshot.roomId().equals(roomId) || recovery != null || closed.get()) return;
        if (stageView != null && body.get("revision").getAsLong() < stageView.get("revision").getAsLong()) return;
        stageView = body.deepCopy();
        var value = stageView;
        Platform.runLater(() -> { if (stageView == value) stage.set(value); });
    }
    private void watchStage() {
        if (snapshot == null) return;
        var transport = client;
        String roomId = snapshot.roomId();
        interact("STAGE_WATCH", new JsonObject()).whenComplete((body, failure) -> {
            if (failure == null) applyStage(transport, roomId, body);
        });
    }

    private volatile client.media.VideoCallController video;
    private final Object peerFilesLock = new Object();
    private final List<PeerFilesWatch> peerFilesWatches = new CopyOnWriteArrayList<>();
    private PeerFileClient peerFiles;
    private String peerFilesRoom;
    private SignalingClient peerFilesTransport;
    // Media requests never wait on the room owner thread. Each media kind retains wire order.
    private final Object mediaAdmission = new Object();
    private final java.util.Map<String, CompletableFuture<Void>> mediaTails =
            new java.util.HashMap<>();
    private int mediaPending;
    private volatile boolean leavingRoom;
    private volatile long mediaRevision = -1;
    private volatile String mediaRevisionRoom;
    private final RoomInteraction interaction = new RoomInteraction();

    public RoomInteraction interaction() {
        return interaction;
    }

    private final javafx.beans.property.ReadOnlyObjectWrapper<JsonObject> recording =
            new javafx.beans.property.ReadOnlyObjectWrapper<>(new JsonObject());
    public ReadOnlyObjectProperty<JsonObject> recordingProperty() { return recording.getReadOnlyProperty(); }
    public boolean recordingConnected() {
        var transport = client;
        return snapshot != null && recovery == null && transport != null
                && transport.state() == SignalingClient.State.CONNECTED;
    }
    public CompletableFuture<Void> recordingRequest(String action, JsonObject body) {
        var expected = snapshot;
        var transport = client;
        return interact(action, body).thenAccept(value -> {
            if (client == transport && expected != null) acceptRecording(expected.roomId(), value);
        });
    }
    private void acceptRecording(String roomId, JsonObject value) {
        Platform.runLater(() -> {
            if (snapshot == null || !snapshot.roomId().equals(roomId)) return;
            var old = recording.get();
            if (!old.has("revision") || value.get("revision").getAsLong() >= old.get("revision").getAsLong())
                recording.set(value.deepCopy());
        });
    }

    public CompletableFuture<JsonObject> videoRequest(
            String type, JsonObject body, String requestId) {
        if (!java.util.Set.of(
                        "VIDEO_PUBLISH",
                        "VIDEO_SUBSCRIBE",
                        "VIDEO_UNSUBSCRIBE",
                        "VIDEO_LAYER", "SCREEN_LAYER", "SPEECH_STATE", "VIDEO_STATE",
                        "VIDEO_STOP",
                        "AUDIO_PUBLISH",
                        "AUDIO_SUBSCRIBE",
                        "AUDIO_UNSUBSCRIBE",
                        "AUDIO_STATE",
                        "AUDIO_STOP",
                        "SCREEN_PUBLISH",
                        "SCREEN_SUBSCRIBE",
                        "SCREEN_UNSUBSCRIBE",
                        "SCREEN_AUDIO_PUBLISH",
                        "SCREEN_AUDIO_SUBSCRIBE",
                        "SCREEN_AUDIO_UNSUBSCRIBE",
                        "SCREEN_AUDIO_STATE",
                        "SCREEN_AUDIO_STOP",
                        "SCREEN_STATE",
                        "SCREEN_STOP",
                        "VIDEO_PAUSE",
                        "VIDEO_RESUME",
                        "AUDIO_PAUSE",
                        "AUDIO_RESUME",
                        "ICE_CONFIG", "DIRECT_ANSWER", "DIRECT_FAILED", "DIRECT_TURN", "MEDIA_WATCH")
                .contains(type))
            return CompletableFuture.failedFuture(new SignalException("INVALID_REQUEST"));
        final RoomSnapshot expected = snapshot;
        final SignalingClient transport = client;
        final String participant = self;

        CompletableFuture<JsonObject> result = new CompletableFuture<>();
        final CompletableFuture<Void> before;
        final JsonObject payload = body.deepCopy();
        synchronized (mediaAdmission) {
            if (!mediaContext(expected, transport, participant))
                return CompletableFuture.failedFuture(new SignalException("CONNECTION_RESTORING"));
            if (mediaPending >= 16)
                return CompletableFuture.failedFuture(new SignalException("CLIENT_BUSY"));
            mediaPending++;
            jobs.add(result);
            String kind = type.substring(0, type.indexOf('_'));
            if (type.endsWith("_SUBSCRIBE")
                    || type.endsWith("_UNSUBSCRIBE")
                    || type.endsWith("_STATE")) kind += "_RECEIVE";
            before = mediaTails.getOrDefault(kind, CompletableFuture.completedFuture(null));
            CompletableFuture<Void> finished = new CompletableFuture<>();
            mediaTails.put(kind, finished);
            result.whenComplete(
                    (v, e) -> {
                        synchronized (mediaAdmission) {
                            mediaPending--;
                            jobs.remove(result);
                        }
                        finished.complete(null);
                    });
        }
        // Transport admission may complete callbacks while holding its lock. Do not nest our
        // admission lock.
        before.whenComplete(
                (ignored, previousFailure) -> {
                    if (result.isDone()) return;
                    if (!mediaContext(expected, transport, participant)) {
                        result.completeExceptionally(new SignalException("STALE_ROOM"));
                        return;
                    }

                    transport
                            .request(type, expected.roomId(), payload, requestId)
                            .whenComplete(
                                    (reply, failure) -> {
                                        if (!mediaContext(expected, transport, participant))
                                            result.completeExceptionally(
                                                    new SignalException("STALE_ROOM"));
                                        else if (failure != null)
                                            result.completeExceptionally(failure);
                                        else result.complete(reply.body());
                                    });
                });
        return result;
    }

    private boolean mediaContext(
            RoomSnapshot expected, SignalingClient transport, String participant) {
        RoomSnapshot current = snapshot;
        return !closed.get()
                && !applicationLeaving.get()
                && !leavingRoom
                && !roomTerminated.get()
                && recovery == null
                && expected != null
                && current != null
                && expected.roomId().equals(current.roomId())
                && participant != null
                && participant.equals(self)
                && transport != null
                && client == transport
                && transport.state() == SignalingClient.State.CONNECTED;
    }

    private void watchMediaSources() {
        if (video == null || snapshot == null) return;
        SignalingClient transport = client;
        String roomId = snapshot.roomId();
        videoRequest("MEDIA_WATCH", new JsonObject(), UUID.randomUUID().toString())
                .whenComplete(
                        (body, failure) -> {
                            if (failure == null) applyMediaSources(transport, roomId, body);
                            // Old servers retain the controller's bounded reconciliation fallback.
                        });
    }

    private synchronized void applyMediaSources(
            SignalingClient transport, String roomId, JsonObject body) {
        if (transport == null
                || client != transport
                || snapshot == null
                || !snapshot.roomId().equals(roomId)
                || recovery != null
                || leavingRoom
                || roomTerminated.get()
                || closed.get()
                || video == null) return;
        try {
            if (!body.get("snapshot").getAsBoolean()
                    || body.get("generation").getAsLong() != transport.generation()) return;
            long revision = body.get("revision").getAsLong();
            if (!roomId.equals(mediaRevisionRoom)) {
                mediaRevisionRoom = roomId;
                mediaRevision = -1;
            }
            if (revision <= mediaRevision) return;
            // Full snapshots supersede earlier snapshots; global revisions may skip other rooms.
            video.mediaSources(body.deepCopy());
            mediaRevision = revision;
        } catch (RuntimeException invalid) {
        }
    }

    public synchronized client.media.VideoCallController video() {
        if (video == null) {
            video = mediaFactory.apply(this);
            watchMediaSources();
        }
        return video;
    }

    private synchronized void closeVideo() {
        if (video != null) {
            video.close();
            video = null;
        }
    }

    private volatile RoomPreview preview;
    private volatile String pin = "";
    private volatile String invitationId;
    private final ReadOnlyObjectWrapper<JsonObject> inbox = new ReadOnlyObjectWrapper<>(new JsonObject());
    private final ReadOnlyStringWrapper incoming = new ReadOnlyStringWrapper();
    private volatile boolean watchingInbox;
    private final java.util.concurrent.atomic.AtomicLong inboxRevision = new java.util.concurrent.atomic.AtomicLong();

    public ReadOnlyObjectProperty<JsonObject> inboxProperty() { return inbox.getReadOnlyProperty(); }
    public ReadOnlyStringProperty incomingProperty() { return incoming.getReadOnlyProperty(); }

    public void syncInbox(long before) {
        var connection = client;
        if (closed.get()) return;
        if (connection == null || connection.state() != SignalingClient.State.CONNECTED) {
            if (recovery == null && snapshot == null) ensureConnected().whenComplete((v, failure) -> {
                if (failure != null) retryCatalog();
            });
            return;
        }
        watchingInbox = true;
        long revision = inboxRevision.incrementAndGet();
        var body = new JsonObject();
        body.addProperty("before", before);
        connection.request("INBOX_SYNC", null, body).orTimeout(16, TimeUnit.SECONDS)
                .whenComplete((message, error) -> Platform.runLater(() -> {
                    if (closed.get() || connection != client || inboxRevision.get() != revision) return;
                    if (error != null || !message.body().has("items")) {
                        var failed = inbox.get().deepCopy();
                        failed.addProperty("failed", true);
                        inbox.set(failed);
                        return;
                    }
                    var result = message.body().deepCopy();
                    if (before > 0 && inbox.get().has("items")) {
                        var items = inbox.get().getAsJsonArray("items").deepCopy();
                        items.addAll(result.getAsJsonArray("items"));
                        result.add("items", items);
                    }
                    inbox.set(result);
                }));
    }

    private volatile java.util.function.Consumer<JsonObject> applicationChange = body -> {};
    private boolean connectedBefore;

    public void onApplicationChange(java.util.function.Consumer<JsonObject> listener) { applicationChange = listener; }

    public void refreshApplication() {
        applicationRequest("APP_PROFILE", new JsonObject()).thenAccept(body ->
                Platform.runLater(() -> {
                    if (!closed.get()) applicationChange.accept(body);
                }));
    }

    private void refreshAfterReconnect() {
        refreshApplication();
        Platform.runLater(() -> {
            if (!closed.get()) effectRevision.set(effectRevision.get() + 1);
        });
    }

    private final javafx.beans.property.ReadOnlyLongWrapper effectRevision =
            new javafx.beans.property.ReadOnlyLongWrapper();

    public javafx.beans.property.ReadOnlyLongProperty effectRevisionProperty() {
        return effectRevision.getReadOnlyProperty();
    }

    public CompletableFuture<JsonObject> applicationRequest(String type, JsonObject body) {
        return submit(() -> command(type, null, body, UUID.randomUUID().toString()).body());
    }

    // Only the Admin window uses this path. Keep connection setup and writes on
    // the owner queue, but allow up to three independent reads to await replies
    // outside it. Extra reads use the existing serial path.
    private final Semaphore adminReads = new Semaphore(3);

    public CompletableFuture<JsonObject> adminRequest(String type, JsonObject body) {
        switch (type) {
            case "ADMIN_OVERVIEW", "ADMIN_SFU_LIST", "ADMIN_LIVE", "ADMIN_DRAFT",
                    "ADMIN_FEEDBACK", "ADMIN_LOG", "ADMIN_TRASH", "ADMIN_EFFECT_LIST",
                    "ADMIN_EFFECT_IMAGE" -> {
                if (adminReads.tryAcquire()) {
                    return submit(() -> {
                        connect();
                        return client.request(type, null, body);
                    }).thenCompose(reply -> reply).thenApply(SignalMessage::body)
                            .whenComplete((data, error) -> adminReads.release());
                }
            }
        }
        return applicationRequest(type, body);
    }

    /** Pass the last sfuId from the previous page, or null for the first page. */
    public CompletableFuture<JsonObject> adminSfuList(String after) {
        var body = new JsonObject();
        if (after != null) body.addProperty("after", after);
        return submit(() -> command("ADMIN_SFU_LIST", null, body, UUID.randomUUID().toString()).body());
    }

    /** A null sfuId includes all servers. Use the last allocationId as the next cursor. */
    public CompletableFuture<JsonObject> adminSfuAllocations(String sfuId, boolean activeOnly, Long before) {
        var body = new JsonObject();
        if (sfuId != null) body.addProperty("sfuId", sfuId);
        body.addProperty("activeOnly", activeOnly);
        if (before != null) body.addProperty("before", before);
        return submit(() -> command("ADMIN_SFU_ALLOCATIONS", null, body, UUID.randomUUID().toString()).body());
    }

    public CompletableFuture<Void> updateInbox(long id, boolean delete) {
        return submit(() -> {
            var body = new JsonObject();
            if (id == 0) body.addProperty("all", true);
            else body.addProperty("id", id);
            command(delete ? "INBOX_DELETE" : "INBOX_READ", null, body, UUID.randomUUID().toString());
            return null;
        });
    }

    public CompletableFuture<String> invite(String emails) {
        return submit(() -> {
            var body = new JsonObject();
            body.addProperty("emails", emails);
            var result = command("INVITE_MEMBERS", requireRoom().roomId(), body, UUID.randomUUID().toString()).body();
            return "Đã mời " + result.get("sent").getAsInt() + " người. Bỏ qua "
                    + result.get("skipped").getAsInt() + " địa chỉ.";
        });
    }

    private volatile long joinedAt;
    private State currentState = State.READY;
    private Intent createIntent, reopenIntent, joinIntent, exitIntent, scheduleIntent;

    public MeetingSession(String token, Instant expiresAt) {
        this(token, expiresAt, SignalingClient::new);
    }

    public MeetingSession(String token, Instant expiresAt, TransportFactory transports) {
        this(
                token,
                expiresAt,
                transports,
                session ->
                        new client.media.VideoCallController(
                                session::videoRequest,
                                session::snapshot,
                                session::selfParticipantId));
    }

    public interface ChatListener {
        void onChatMessage(common.chat.ChatMessage message);

        default void onChatMessage(common.chat.ChatMessage message, String clientMessageId) {
            onChatMessage(message);
        }

        default void onChatCleared() {}

        default void onChatResync() {}
    }

    private final List<ChatListener> chatListeners = new CopyOnWriteArrayList<>();

    public record Visit(java.time.Instant at, Integer participants) {}

    public record CatalogUpdate(
            boolean snapshot,
            long revision,
            java.util.List<common.room.RoomInfo> rooms,
            java.util.Set<Long> removed,
            java.util.Set<Long> cleaning,
            java.util.Set<Long> evicted, java.util.Map<Long, Visit> visits) {}

    public final class CatalogWatch implements AutoCloseable {
        private final java.util.function.Consumer<CatalogUpdate> listener;
        private volatile java.util.Set<Long> focus;
        private final boolean recent;

        private CatalogWatch(
                java.util.function.Consumer<CatalogUpdate> listener,
                java.util.Collection<Long> ids, boolean recent) {
            this.recent = recent;
            this.listener = listener;
            focus = boundedFocus(ids);
        }

        public void rooms(java.util.Collection<Long> ids) {
            var next = boundedFocus(ids);
            if (!next.equals(focus)) {
                focus = next;
                refreshCatalogFocus();
            }
        }

        @Override
        public void close() {
            catalogListeners.remove(this);
            if (catalogListeners.isEmpty()) {
                var transport = client;
                if (transport != null)
                    transport.request("ROOM_CATALOG_UNWATCH", null, new JsonObject());
            } else refreshCatalogFocus();
        }
    }

    private static java.util.Set<Long> boundedFocus(java.util.Collection<Long> ids) {
        return ids.stream()
                .filter(id -> id != null && id > 0)
                .limit(100)
                .collect(java.util.stream.Collectors.toUnmodifiableSet());
    }

    private final List<CatalogWatch> catalogListeners = new CopyOnWriteArrayList<>();
    private final AtomicBoolean catalogFocusQueued = new AtomicBoolean();

    private java.util.Set<Long> catalogFocus() {
        return catalogListeners.stream()
                .flatMap(watch -> watch.focus.stream())
                .distinct()
                .limit(100)
                .collect(java.util.stream.Collectors.toUnmodifiableSet());
    }

    private void refreshCatalogFocus() {
        if (closed.get()
                || catalogListeners.isEmpty()
                || !catalogFocusQueued.compareAndSet(false, true)) return;
        var before = catalogFocus();
        refreshCatalog()
                .whenComplete(
                        (v, e) -> {
                            catalogFocusQueued.set(false);
                            if (!before.equals(catalogFocus())) refreshCatalogFocus();
                        });
    }

    private volatile long catalogRevision;
    private volatile String catalogWatchId = "";
    private final AtomicBoolean catalogRetry = new AtomicBoolean();

    public CatalogWatch watchCatalog(java.util.function.Consumer<CatalogUpdate> listener) {
        return watchCatalog(listener, List.of());
    }

    public CatalogWatch watchCatalog(
            java.util.function.Consumer<CatalogUpdate> listener, java.util.Collection<Long> focus) {
        return watchCatalog(listener, focus, false);
    }

    public CatalogWatch watchCatalog(
            java.util.function.Consumer<CatalogUpdate> listener, java.util.Collection<Long> focus, boolean recent) {
        var watch = new CatalogWatch(listener, focus, recent);
        catalogListeners.add(watch);
        submit(
                        () -> {
                            if (client != null && client.state() == SignalingClient.State.CONNECTED)
                                subscribeCatalog();
                            else connect();
                            return null;
                        })
                .whenComplete(
                        (v, e) -> {
                            if (e != null) retryCatalog();
                        });
        return watch;
    }

    private void subscribeCatalog() throws Exception {
        if (catalogListeners.isEmpty()) return;
        catalogWatchId = UUID.randomUUID().toString();
        catalogRevision = 0;
        var body = new JsonObject();
        body.addProperty("limit", 200);
        body.addProperty("watchId", catalogWatchId);
        if (catalogListeners.stream().anyMatch(w -> w.recent)) body.addProperty("recent", true);
        body.add("roomIds", JSON.toJsonTree(catalogFocus()));
        applyCatalog(
                client.request("ROOM_CATALOG_WATCH", null, body).get(16, TimeUnit.SECONDS).body());
    }

    private synchronized void applyCatalog(JsonObject body) {
        if (!body.has("watchId") || !catalogWatchId.equals(body.get("watchId").getAsString()))
            return;
        long revision = body.get("revision").getAsLong();
        if (revision <= catalogRevision) return;
        boolean snapshot = body.get("snapshot").getAsBoolean();
        if (!snapshot && revision != catalogRevision + 1) {
            retryCatalog();
            return;
        }
        catalogRevision = revision;
        var removed = new java.util.HashSet<Long>();
        for (var id : body.getAsJsonArray("removed")) removed.add(id.getAsLong());
        var cleaning = new java.util.HashSet<Long>();
        for (var id : body.getAsJsonArray("cleaning")) cleaning.add(id.getAsLong());
        var evicted = new java.util.HashSet<Long>();
        if (body.has("evicted"))
            for (var id : body.getAsJsonArray("evicted")) evicted.add(id.getAsLong());
        var visits = new java.util.HashMap<Long, Visit>();
        for (var item : body.getAsJsonArray("rooms")) {
            var room = item.getAsJsonObject();
            if (room.has("recentAt")) visits.put(room.get("id").getAsLong(),
                    new Visit(java.time.Instant.parse(room.get("recentAt").getAsString()),
                            room.has("participantCount") ? room.get("participantCount").getAsInt() : null));
        }
        var update =
                new CatalogUpdate(
                        snapshot,
                        revision,
                        List.of(JSON.fromJson(body.get("rooms"), common.room.RoomInfo[].class)),
                        java.util.Set.copyOf(removed),
                        java.util.Set.copyOf(cleaning),
                        java.util.Set.copyOf(evicted), java.util.Map.copyOf(visits));
        for (var watch : catalogListeners) watch.listener.accept(update);
    }

    private void retryCatalog() {
        if (closed.get()
                || applicationLeaving.get()
                || !expiresAt.isAfter(Instant.now())
                || (catalogListeners.isEmpty() && !watchingInbox)
                || !catalogRetry.compareAndSet(false, true)) return;
        try {
            recoveryTimer.schedule(
                    () -> {
                        catalogRetry.set(false);
                        if (!closed.get() && recovery == null && (watchingInbox || !catalogListeners.isEmpty()))
                            refreshCatalog();
                    },
                    2,
                    TimeUnit.SECONDS);
        } catch (RejectedExecutionException stopped) {
            catalogRetry.set(false);
        }
    }

    public CompletableFuture<Void> refreshCatalog() {
        return this.<Void>submit(
                        () -> {
                            if (client != null && client.state() == SignalingClient.State.CONNECTED)
                                subscribeCatalog();
                            else connect();
                            return null;
                        })
                .whenComplete(
                        (v, e) -> {
                            if (e != null) retryCatalog();
                        });
    }

    public void addChatListener(ChatListener listener) {
        chatListeners.add(listener);
    }

    public void removeChatListener(ChatListener listener) {
        chatListeners.remove(listener);
    }

    private void clearChat() {
        Platform.runLater(() -> recording.set(new JsonObject()));
        chatDraft = "";
        interaction.reset();
        for (ChatListener listener : chatListeners) {
            listener.onChatCleared();
        }
    }

    public CompletableFuture<JsonObject> interact(String type, JsonObject body) {
        var transport = client;
        var expected = snapshot;
        if (closed.get() || recovery != null || transport == null || expected == null)
            return CompletableFuture.failedFuture(new SignalException("CONNECTION_STATE"));
        return transport.request(type, expected.roomId(), body).thenApply(SignalMessage::body);
    }

    public ReadOnlyObjectProperty<AdmissionState> admissionProperty() {
        return admission.getReadOnlyProperty();
    }

    public CompletableFuture<Void> refreshAdmission() {
        var transport = client;
        return interact("GET_ADMISSION_VIEW", new JsonObject()).thenAccept(body -> acceptAdmission(transport, body));
    }

    private void acceptAdmission(SignalingClient transport, JsonObject body) {
        var value = JSON.fromJson(body.get("admission"), AdmissionState.class);
        Platform.runLater(() -> {
            var active = snapshot;
            if (client != transport || active == null || !value.roomId().equals(active.roomId()) || !isHost()) return;
            var old = admission.get();
            if (old == null || !old.roomId().equals(value.roomId()) || old.version() <= value.version())
                admission.set(value);
        });
    }

    public CompletableFuture<Void> setHand(boolean raised) {
        var body = new JsonObject();
        body.addProperty("raised", raised);
        return interact("HAND_SET", body).thenApply(r -> (Void) null);
    }

    public CompletableFuture<Void> react(String kind) {
        var body = new JsonObject();
        body.addProperty("kind", kind);
        return interact("REACTION_SEND", body).thenApply(r -> (Void) null);
    }

    public CompletableFuture<Void> gameCommand(String action, JsonObject body) {
        var transport = client;
        var participant = self;
        body.addProperty("revision", interaction.game().revision());
        return interact(action, body).thenAccept(reply -> {
            if (client == transport && Objects.equals(participant, self)) interaction.updateGame(reply, null);
        });
    }

    private void syncInteraction() {
        var expected = snapshot;
        if (expected != null) screenPage(client, expected.roomId(), 0, -1, new com.google.gson.JsonArray(), 2)
                .exceptionally(e -> null);
        var transport = client;
        var participant = self;
        long sent = System.currentTimeMillis();
        var body = new JsonObject();
        body.addProperty("includeBoard", false);
        interact("INTERACTION_SYNC", body).thenAccept(reply -> {
            if (client != transport || !Objects.equals(participant, self)) return;
            if (reply.has("game")) interaction.updateGame(reply.getAsJsonObject("game"), sent);
            if (reply.has("recording")) acceptRecording(expected == null ? null : expected.roomId(), reply.getAsJsonObject("recording"));
            reply.add("strokes", new com.google.gson.JsonArray());
            interaction.applySnapshot(reply);
        }).thenCompose(ignored -> interact("DOC_GET", new JsonObject()))
                .thenAccept(interaction::updateDocument).exceptionally(e -> null);
    }

    private CompletableFuture<Void> screenPage(SignalingClient transport, String roomId, int after,
            long revision, com.google.gson.JsonArray strokes, int retries) {
        if (transport == null || client != transport || snapshot == null || !roomId.equals(snapshot.roomId()))
            return CompletableFuture.failedFuture(new SignalException("STALE_ROOM"));
        var body = new JsonObject();
        body.addProperty("after", after);
        body.addProperty("includeBoard", false);
        body.addProperty("screenOnly", true);
        return transport.request("INTERACTION_SYNC", roomId, body).thenCompose(reply -> {
            var r = reply.body();
            if (client != transport || snapshot == null || !roomId.equals(snapshot.roomId()))
                return CompletableFuture.failedFuture(new SignalException("STALE_ROOM"));
            if (!r.has("screenRevision")) return CompletableFuture.completedFuture(null); // older server
            long current = r.get("screenRevision").getAsLong();
            if (after == 0 || revision == current) {
                strokes.addAll(r.getAsJsonArray("strokes"));
                if (!r.get("done").getAsBoolean())
                    return screenPage(transport, roomId, r.get("next").getAsInt(), current, strokes, retries);
                if (interaction.replaceScreen(strokes, current)) return CompletableFuture.completedFuture(null);
            }
            return retries == 0 ? CompletableFuture.failedFuture(new SignalException("SCREEN_DRAWING_CHANGED"))
                    : screenPage(transport, roomId, 0, -1, new com.google.gson.JsonArray(), retries - 1);
        });
    }

    public CompletableFuture<Void> reloadWhiteboard() {
        var expected = snapshot;
        if (expected == null) return CompletableFuture.failedFuture(new SignalException("CONNECTION_STATE"));
        return boardPage(client, expected.roomId(), 0, -1, new com.google.gson.JsonArray(), 2);
    }

    private CompletableFuture<Void> boardPage(SignalingClient transport, String roomId, int after,
            long revision, com.google.gson.JsonArray strokes, int retries) {
        if (transport == null || client != transport || snapshot == null || !roomId.equals(snapshot.roomId()))
            return CompletableFuture.failedFuture(new SignalException("STALE_ROOM"));
        var body = new JsonObject();
        body.addProperty("after", after);
        body.addProperty("boardOnly", true);
        return transport.request("INTERACTION_SYNC", roomId, body).thenCompose(reply -> {
            var r = reply.body();
            if (client != transport || snapshot == null || !roomId.equals(snapshot.roomId()))
                return CompletableFuture.failedFuture(new SignalException("STALE_ROOM"));
            long current = r.has("boardRevision") ? r.get("boardRevision").getAsLong() : -1;
            if (after == 0 || revision == current) {
                strokes.addAll(r.getAsJsonArray("strokes"));
                if (!r.get("done").getAsBoolean())
                    return boardPage(transport, roomId, r.get("next").getAsInt(), current, strokes, retries);
                if (interaction.replaceBoard(strokes, current)) return CompletableFuture.completedFuture(null);
            }
            if (retries == 0) return CompletableFuture.failedFuture(new SignalException("BOARD_CHANGED"));
            return boardPage(transport, roomId, 0, -1, new com.google.gson.JsonArray(), retries - 1);
        });
    }

    public MeetingSession(
            String token,
            Instant expiresAt,
            TransportFactory transports,
            java.util.function.Function<MeetingSession, client.media.VideoCallController>
                    mediaFactory) {
        this(token, expiresAt, transports, mediaFactory, java.time.Duration.ofMinutes(2));
    }

    MeetingSession(
            String token,
            Instant expiresAt,
            TransportFactory transports,
            java.util.function.Function<MeetingSession, client.media.VideoCallController>
                    mediaFactory,
            java.time.Duration recoveryGrace) {
        this.token = Objects.requireNonNull(token);
        this.expiresAt = Objects.requireNonNull(expiresAt);
        this.transports = Objects.requireNonNull(transports);
        this.mediaFactory = Objects.requireNonNull(mediaFactory);
        this.recoveryGrace = Objects.requireNonNull(recoveryGrace);
    }

    public ReadOnlyObjectProperty<State> stateProperty() {
        return state.getReadOnlyProperty();
    }

    public ReadOnlyObjectProperty<RoomSnapshot> roomProperty() {
        return room.getReadOnlyProperty();
    }

    public ReadOnlyStringProperty noticeProperty() {
        return notice.getReadOnlyProperty();
    }

    public ObservableList<ParticipantView> participants() {
        return FXCollections.unmodifiableObservableList(participants);
    }

    public String selfParticipantId() {
        return self;
    }

    public RoomPreview preview() {
        return preview;
    }

    public RoomSnapshot snapshot() {
        return snapshot;
    }

    private record PeerFilesWatch(String roomId, Runnable changed) {}

    public boolean rtcFiles() { return client != null && client.rtcFiles(); }

    public boolean fileBackup() { return client != null && client.fileBackup(); }

    public boolean serverFiles() { return client != null && client.serverFiles(); }

    public String effectCatalog() {
        var transport = client;
        String catalog = transport == null ? null : transport.effectCatalog();
        return catalog == null ? common.meeting.EffectCatalog.defaults().toString() : catalog;
    }

    public Runnable watchPeerFiles(String roomId, Runnable changed) {
        var watch = new PeerFilesWatch(roomId, changed);
        peerFilesWatches.add(watch);
        return () -> peerFilesWatches.remove(watch);
    }

    private void notifyPeerFilesChanged(String roomId) {
        for (var watch : peerFilesWatches) {
            if (watch.roomId().equals(roomId)) watch.changed().run();
        }
    }

    public PeerFileClient peerFiles(String roomId) throws IOException {
        synchronized (peerFilesLock) {
            SignalingClient transport = client;
            requirePeerFileRoom(transport, roomId);
            if (peerFiles != null
                    && peerFilesTransport == transport
                    && roomId.equals(peerFilesRoom)) return peerFiles;
            if (peerFiles != null) peerFiles.close();
            peerFiles = new PeerFileClient(
                    () -> {
                        try {
                            requirePeerFileRoom(transport, roomId);
                            return transport.localAddress();
                        } catch (SignalException inactive) {
                            return null;
                        }
                    },
                    (type, body) -> peerFileCommand(transport, roomId, type, body));
            if (transport.serverFiles() && snapshot.collaborationRoom() != null)
                peerFiles.useServerFiles(token, snapshot.collaborationRoom().id());
            peerFilesTransport = transport;
            peerFilesRoom = roomId;
            return peerFiles;
        }
    }

    private void requirePeerFileRoom(SignalingClient transport, String roomId)
            throws SignalException {
        RoomSnapshot current = snapshot;
        if (closed.get() || recovery != null || leavingRoom || applicationLeaving.get()
                || roomTerminated.get() || transport == null || transport != client
                || transport.state() != SignalingClient.State.CONNECTED
                || current == null || !roomId.equals(current.roomId()))
            throw new SignalException("CONNECTION_STATE");
    }

    private JsonObject peerFileCommand(
            SignalingClient transport, String roomId, String type, JsonObject body)
            throws IOException {
        requirePeerFileRoom(transport, roomId);
        try {
            SignalMessage reply = transport.request(type, roomId, body).get(16, TimeUnit.SECONDS);
            requirePeerFileRoom(transport, roomId);
            return reply.body();
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new SignalException("CONNECTION_STATE");
        } catch (TimeoutException timeout) {
            throw new SignalException("REQUEST_TIMEOUT");
        } catch (ExecutionException failed) {
            if (failed.getCause() instanceof SignalException signal
                    && "UNKNOWN_OPERATION".equals(signal.code()))
                throw new SignalException("SERVER_UPDATE_REQUIRED");
            if (failed.getCause() instanceof IOException failure) throw failure;
            throw new SignalException("CONNECTION_FAILED");
        }
    }

    private void retainFilePeers() {
        synchronized (peerFilesLock) {
            if (peerFiles != null && snapshot != null) peerFiles.rtc.retainParticipants(snapshot.participants().stream()
                    .map(common.meeting.ParticipantView::participantId).collect(java.util.stream.Collectors.toSet()));
        }
    }

    private void closePeerFiles() {
        synchronized (peerFilesLock) {
            if (peerFiles != null) peerFiles.close();
            peerFiles = null;
            peerFilesRoom = null;
            peerFilesTransport = null;
        }
    }

    public long elapsedSeconds() {
        return joinedAt == 0 ? 0 : (System.nanoTime() - joinedAt) / 1_000_000_000;
    }

    public boolean isHost() {
        RoomSnapshot value = snapshot;
        return value != null && Objects.equals(self, value.hostParticipantId());
    }

    public void prepare(RoomPreview value, String pin) {
        this.preview = Objects.requireNonNull(value);
        this.pin = pin == null ? "" : pin;
        invitationId = null;
    }

    public CompletableFuture<Void> ensureConnected() {
        return submit(
                () -> {
                    connect();
                    return null;
                });
    }

    public CompletableFuture<RoomPreview> create(CreateRoomParams params) {
        return submit(
                () -> {
                    JsonObject body = JSON.toJsonTree(params).getAsJsonObject();
                    if (createIntent == null || !createIntent.body().equals(body))
                        createIntent = new Intent(UUID.randomUUID().toString(), body.deepCopy());
                    RoomSnapshot created =
                            decode(
                                    command("CREATE_ROOM", null, body, createIntent.id()),
                                    "room",
                                    RoomSnapshot.class);
                    createIntent = null;
                    preview =
                            new RoomPreview(
                                    created.roomId(),
                                    created.joinCode(),
                                    created.name(),
                                    created.status(),
                                    created.locked(),
                                    created.capacity(),
                                    created.participants().size());
                    pin = "";
                    invitationId = null;
                    return preview;
                });
    }

    public CompletableFuture<common.meeting.ScheduledMeeting.Board> scheduleView(LocalDate date) {
        return submit(() -> {
            JsonObject body = new JsonObject();
            if (date != null) body.addProperty("date", date.toString());
            return JSON.fromJson(
                    command("SCHEDULE_VIEW", null, body, UUID.randomUUID().toString()).body(),
                    common.meeting.ScheduledMeeting.Board.class);
        });
    }

    public CompletableFuture<common.meeting.ScheduledMeeting> bookSchedule(
            String title, String start, boolean requirePin) {
        return bookSchedule(title, start, requirePin, null);
    }

    public CompletableFuture<common.meeting.ScheduledMeeting> bookSchedule(
            String title, String start, boolean requirePin, String roomType) {
        return submit(() -> {
            JsonObject body = new JsonObject();
            body.addProperty("title", title);
            body.addProperty("startsAt", start);
            body.addProperty("requirePin", requirePin);
            if (roomType != null) body.addProperty("roomType", roomType);
            if (scheduleIntent == null || !scheduleIntent.body().equals(body))
                scheduleIntent = new Intent(UUID.randomUUID().toString(), body.deepCopy());
            var meeting = decode(command("SCHEDULE_BOOK", null, body, scheduleIntent.id()),
                    "meeting", common.meeting.ScheduledMeeting.class);
            scheduleIntent = null;
            return meeting;
        });
    }

    public CompletableFuture<Void> changeSchedule(
            String code, String title, String start, String roomType, boolean cancel) {
        return submit(() -> {
            var body = new JsonObject();
            body.addProperty("joinCode", code);
            if (!cancel) {
                body.addProperty("title", title);
                body.addProperty("startsAt", start);
                body.addProperty("roomType", roomType);
            }
            command(cancel ? "SCHEDULE_CANCEL" : "SCHEDULE_EDIT", null, body, UUID.randomUUID().toString());
            return null;
        });
    }

    public CompletableFuture<Void> resetSchedulePin(String code) {
        return submit(() -> {
            var body = new JsonObject();
            body.addProperty("joinCode", code);
            command("RESET_SCHEDULE_PIN", null, body, UUID.randomUUID().toString());
            return null;
        });
    }

    public CompletableFuture<String> viewRoomPin(String code) {
        return submit(() -> {
            var body = new JsonObject();
            body.addProperty("joinCode", code);
            return decode(command("VIEW_ROOM_PIN", null, body, UUID.randomUUID().toString()), "pin", String.class);
        });
    }

    public CompletableFuture<RoomPreview> openSchedule(String code, String suppliedPin) {
        return submit(() -> {
            JsonObject body = new JsonObject();
            body.addProperty("joinCode", code);
            body.addProperty("pin", suppliedPin);
            RoomSnapshot opened = decode(command(
                    "SCHEDULE_OPEN", null, body, UUID.randomUUID().toString()), "room", RoomSnapshot.class);
            RoomPreview found = new RoomPreview(
                    opened.roomId(), opened.joinCode(), opened.name(), opened.status(),
                    opened.locked(), opened.capacity(), opened.participants().size());
            prepare(found, suppliedPin);
            return found;
        });
    }

    public CompletableFuture<RoomPreview> lookup(String code, String suppliedPin) {
        return lookup(code, suppliedPin, null);
    }

    public CompletableFuture<RoomPreview> lookup(String code, String suppliedPin, String invitation) {
        return submit(
                () -> {
                    JsonObject body = new JsonObject();
                    body.addProperty("joinCode", code);
                    body.addProperty("pin", suppliedPin);
                    if (invitation != null) body.addProperty("invitationId", invitation);
                    RoomPreview found =
                            decode(
                                    command(
                                            "LOOKUP_ROOM",
                                            null,
                                            body,
                                            UUID.randomUUID().toString()),
                                    "preview",
                                    RoomPreview.class);
                    prepare(found, suppliedPin);
                    invitationId = invitation;
                    return found;
                });
    }

    public CompletableFuture<RoomPreview> reopen(String identifier) {
        return submit(
                () -> {
                    JsonObject body = new JsonObject();
                    body.addProperty("joinCode", identifier);
                    if (reopenIntent == null || !reopenIntent.body().equals(body))
                        reopenIntent = new Intent(UUID.randomUUID().toString(), body.deepCopy());
                    RoomSnapshot reopened;
                    try {
                        reopened =
                                decode(
                                        command("REOPEN_ROOM", null, body, reopenIntent.id()),
                                        "room",
                                        RoomSnapshot.class);
                    } catch (Exception failure) {
                        if (failure instanceof SignalException signal
                                && java.util.Set.of("REQUEST_ALREADY_ENDED", "REQUEST_EXPIRED")
                                        .contains(signal.code())) {
                            reopenIntent = null;
                            joinIntent = null;
                        }
                        throw failure;
                    }
                    if (preview == null || !Objects.equals(preview.roomId(), reopened.roomId()))
                        joinIntent = null;
                    preview =
                            new RoomPreview(
                                    reopened.roomId(),
                                    reopened.joinCode(),
                                    reopened.name(),
                                    reopened.status(),
                                    reopened.locked(),
                                    reopened.capacity(),
                                    reopened.participants().size());
                    // Keep the request ID until JOIN succeeds, so a failed connection can retry the
                    // same reopening.
                    pin = "";
                    invitationId = null;
                    return preview;
                });
    }

    public CompletableFuture<RoomSnapshot> join(boolean mic, boolean camera) {
        CompletableFuture<RoomSnapshot> attempt =
                submit(
                        () -> {
                            RoomPreview target = Objects.requireNonNull(preview, "ROOM_REQUIRED");
                            JsonObject body = new JsonObject();
                            body.addProperty("joinCode", target.joinCode());
                            body.addProperty("pin", pin);
                            if (invitationId != null) body.addProperty("invitationId", invitationId);
                            body.addProperty("mic", mic);
                            body.addProperty("camera", camera);
                            if (joinIntent == null || !joinIntent.body().equals(body))
                                joinIntent =
                                        new Intent(UUID.randomUUID().toString(), body.deepCopy());
                            RoomJoinReply joined;
                            try {
                                joined =
                                        decode(
                                                command(
                                                        "JOIN_ROOM",
                                                        target.roomId(),
                                                        body,
                                                        joinIntent.id()),
                                                "join",
                                                RoomJoinReply.class);
                            } catch (Exception failure) {
                                if (failure instanceof SignalException signal
                                        && "REQUEST_ALREADY_ENDED".equals(signal.code()))
                                    joinIntent = null;
                                throw failure;
                            }
                            return acceptJoin(joined);
                        });
        return awaitAdmission(attempt);
    }

    private RoomSnapshot acceptJoin(RoomJoinReply joined) {
        self = joined.selfParticipantId();
        snapshot = joined.room();
        joinedAt = System.nanoTime();
        joinIntent = null;
        reopenIntent = null;
        pin = "";
        invitationId = null;
        admissionPending = false;
        roomTerminated.set(false);
        stageView = null;
        watchStage();
        watchMediaSources();
        syncInteraction();
        publish(State.CONNECTED, "Thành viên đã đồng bộ; âm thanh và hình ảnh chưa kết nối.");
        return snapshot;
    }

    private volatile CompletableFuture<RoomSnapshot> admissionResult;
    private final AtomicBoolean checkingAdmission = new AtomicBoolean(), admissionAgain = new AtomicBoolean();
    private CompletableFuture<RoomSnapshot> awaitAdmission(CompletableFuture<RoomSnapshot> attempt) {
        return attempt.handle((value, failure) -> {
            if (failure == null) return CompletableFuture.completedFuture(value);
            Throwable cause = failure;
            while ((cause instanceof CompletionException || cause instanceof ExecutionException) && cause.getCause() != null)
                cause = cause.getCause();
            if (!(cause instanceof SignalException signal) || !"APPROVAL_PENDING".equals(signal.code()))
                return CompletableFuture.<RoomSnapshot>failedFuture(cause);
            admissionPending = true;
            publish(State.CONNECTED, "Đang chờ chủ phòng duyệt. Bạn có thể hủy yêu cầu.");
            var result = new CompletableFuture<RoomSnapshot>();
            admissionResult = result;
            result.orTimeout(5, TimeUnit.MINUTES);
            result.whenComplete((v, e) -> { if (admissionResult == result) admissionPending = false; });
            checkAdmission(); // One snapshot closes the race with a decision during JOIN_ROOM.
            return result;
        }).thenCompose(value -> value);
    }

    private void cancelPendingAdmission() {
        admissionPending = false;
        var result = admissionResult;
        if (result != null && !result.isDone()) result.completeExceptionally(new SignalException("ADMISSION_CANCELLED"));
    }

    private void checkAdmission() {
        admissionAgain.set(true);
        var result = admissionResult;
        if (!admissionPending || result == null || result.isDone() || !checkingAdmission.compareAndSet(false, true)) return;
        admissionAgain.set(false);
        submit(() -> {
            try {
                if (result != admissionResult || result.isDone() || !admissionPending || leavingRoom || applicationLeaving.get()) return null;
                if (client == null || client.state() != SignalingClient.State.CONNECTED) {
                    closeTransport();
                    connectTransport(false);
                }
                var joined = decode(command("ADMISSION_STATUS", preview.roomId(), new JsonObject(),
                        UUID.randomUUID().toString()), "join", RoomJoinReply.class);
                if (result == admissionResult && admissionPending && !leavingRoom && !applicationLeaving.get())
                    result.complete(acceptJoin(joined));
            } catch (SignalException failure) {
                if (!"APPROVAL_PENDING".equals(failure.code())) {
                    if (java.util.Set.of("CONNECTION_CLOSED", "REQUEST_TIMEOUT", "SERVER_BUSY", "DATABASE_UNAVAILABLE").contains(failure.code()))
                        recoveryTimer.schedule(this::checkAdmission, 3, TimeUnit.SECONDS);
                    else result.completeExceptionally(failure);
                }
            } catch (Exception failure) {
                recoveryTimer.schedule(this::checkAdmission, 3, TimeUnit.SECONDS);
            } finally {
                checkingAdmission.set(false);
                if (admissionAgain.get() && admissionPending) recoveryTimer.execute(this::checkAdmission);
            }
            return null;
        });
    }

    public CompletableFuture<RoomSnapshot> refresh() {
        return submit(this::refreshNow);
    }

    private RoomSnapshot refreshNow() throws Exception {
        RoomSnapshot before = snapshot;
        if (before == null) return null;
        RoomSnapshot value =
                decode(
                        command(
                                "GET_ROOM",
                                before.roomId(),
                                new JsonObject(),
                                UUID.randomUUID().toString()),
                        "room",
                        RoomSnapshot.class);
        if (recovery == null
                && snapshot != null
                && value.roomId().equals(snapshot.roomId())
                && value.revision() >= snapshot.revision()) {
            snapshot = value;
            publish(State.CONNECTED, "Thành viên đã đồng bộ; âm thanh và hình ảnh chưa kết nối.");
        }
        return snapshot;
    }

    public CompletableFuture<RoomSnapshot> mediaState(boolean mic, boolean camera) {
        JsonObject body = new JsonObject();
        body.addProperty("mic", mic);
        body.addProperty("camera", camera);
        body.addProperty("share", false);
        return mutate("SET_MEDIA_STATE", body);
    }

    public CompletableFuture<RoomSnapshot> lock(boolean value) {
        JsonObject body = new JsonObject();
        body.addProperty("locked", value);
        return mutate("SET_LOCKED", body);
    }

    public CompletableFuture<RoomSnapshot> allowStickers(String participant, boolean allowed) {
        JsonObject body = new JsonObject();
        body.addProperty("targetParticipantId", participant);
        body.addProperty("allowed", allowed);
        return mutate("SET_STICKERS", body);
    }

    public CompletableFuture<RoomSnapshot> stopPublish(String participant, String kind) {
        JsonObject body = new JsonObject();
        body.addProperty("targetParticipantId", participant);
        body.addProperty("kind", kind);
        return mutate("STOP_PUBLISH", body);
    }

    public CompletableFuture<Void> kick(String participant) {
        return submit(
                () -> {
                    JsonObject body = new JsonObject();
                    body.addProperty("targetParticipantId", participant);
                    body.addProperty("sinceRevision", requireRoom().revision());
                    SignalMessage reply =
                            command(
                                    "KICK",
                                    requireRoom().roomId(),
                                    body,
                                    UUID.randomUUID().toString());
                    applyRoomUpdate(reply);
                    return null;
                });
    }

    private CompletableFuture<RoomSnapshot> mutate(String type, JsonObject body) {
        return submit(
                () -> {
                    body.addProperty("sinceRevision", requireRoom().revision());
                    applyRoomUpdate(command(type, requireRoom().roomId(), body, UUID.randomUUID().toString()));
                    return snapshot;
                });
    }

    public CompletableFuture<Void> sendChat(String content) {
        return sendChat(content, UUID.randomUUID().toString()).thenApply(ack -> null);
    }

    public record ChatAcknowledgement(long id, String clientMessageId, String sentAt) {}

    private final java.util.concurrent.atomic.AtomicInteger pendingChats =
            new java.util.concurrent.atomic.AtomicInteger();

    private record ChatAttempt(String context, long started) {}

    private final java.util.Map<String, ChatAttempt> chatAttempts =
            new java.util.concurrent.ConcurrentHashMap<>();
    private volatile String chatDraft = "";

    public String chatDraft() {
        return chatDraft;
    }

    public void chatDraft(String value) {
        chatDraft = value == null ? "" : value.substring(0, Math.min(2000, value.length()));
    }

    public CompletableFuture<ChatAcknowledgement> sendChat(String content, String nonce) {
        var transport = client;
        var expected = snapshot;
        if (closed.get() || recovery != null || transport == null || expected == null)
            return CompletableFuture.failedFuture(new SignalException("CONNECTION_STATE"));
        String context = transport.serverEpoch() + ":" + expected.roomId();
        long now = System.nanoTime();
        var prior = chatAttempts.get(nonce);
        if (prior != null
                && (!context.equals(prior.context())
                        || now - prior.started() > TimeUnit.MINUTES.toNanos(9)))
            return CompletableFuture.failedFuture(new SignalException("CHAT_RETRY_UNSAFE"));
        if (prior == null) {
            if (chatAttempts.size() >= 1024)
                return CompletableFuture.failedFuture(new SignalException("CHAT_BUSY"));
            chatAttempts.put(nonce, new ChatAttempt(context, now));
        }
        if (pendingChats.incrementAndGet() > 8) {
            pendingChats.decrementAndGet();
            return CompletableFuture.failedFuture(new SignalException("CHAT_BUSY"));
        }
        var body = new JsonObject();
        body.addProperty("content", content);
        body.addProperty("clientMessageId", nonce);
        return transport
                .request("CHAT_SEND", expected.roomId(), body, nonce)
                .thenApply(
                        reply -> {
                            if (snapshot == null || !expected.roomId().equals(snapshot.roomId()))
                                throw new CompletionException(new SignalException("STALE_ROOM"));
                            return new ChatAcknowledgement(
                                    reply.body().get("id").getAsLong(),
                                    nonce,
                                    reply.body().get("sentAt").getAsString());
                        })
                .whenComplete(
                        (value, failure) -> {
                            pendingChats.decrementAndGet();
                            if (failure == null) chatAttempts.remove(nonce);
                        });
    }

    public CompletableFuture<java.util.List<common.chat.ChatMessage>> chatHistory(
            Long beforeId, Integer limit) {
        JsonObject body = new JsonObject();
        if (beforeId != null) body.addProperty("beforeId", beforeId);
        if (limit != null) body.addProperty("limit", limit);
        var expected = snapshot;
        var transport = client;
        if (expected == null || transport == null || recovery != null)
            return CompletableFuture.failedFuture(new SignalException("CONNECTION_STATE"));
        return transport
                .request("CHAT_HISTORY", expected.roomId(), body)
                .thenApply(
                        reply -> {
                            if (snapshot == null || !snapshot.roomId().equals(expected.roomId()))
                                throw new CompletionException(new SignalException("STALE_ROOM"));
                            java.util.List<common.chat.ChatMessage> list =
                                    new java.util.ArrayList<>();
                            if (reply.body().has("messages")
                                    && reply.body().get("messages").isJsonArray()) {
                                var array = reply.body().getAsJsonArray("messages");
                                for (var elem : array) {
                                    JsonObject obj = elem.getAsJsonObject();
                                    long id = obj.get("id").getAsLong();
                                    long uId =
                                            obj.has("userId") && !obj.get("userId").isJsonNull()
                                                    ? obj.get("userId").getAsLong()
                                                    : 0;
                                    String name =
                                            obj.has("displayName")
                                                    ? obj.get("displayName").getAsString()
                                                    : "";
                                    String text =
                                            obj.has("content")
                                                    ? obj.get("content").getAsString()
                                                    : "";
                                    String sentAt =
                                            obj.has("sentAt")
                                                    ? obj.get("sentAt").getAsString()
                                                    : Instant.now().toString();
                                    list.add(
                                            new common.chat.ChatMessage(
                                                    id, 0, uId, name, text, sentAt));
                                }
                            }
                            return list;
                        });
    }

    public CompletableFuture<List<ChatAcknowledgement>> acknowledgedChats(
            java.util.Collection<String> ids) {
        var expected = snapshot;
        var transport = client;
        if (expected == null || transport == null || ids.size() > 8)
            return CompletableFuture.failedFuture(new SignalException("CONNECTION_STATE"));
        var body = new JsonObject();
        body.add("clientMessageIds", JSON.toJsonTree(ids));
        return transport
                .request("CHAT_STATUS", expected.roomId(), body)
                .thenApply(
                        reply -> {
                            if (snapshot == null || !snapshot.roomId().equals(expected.roomId()))
                                throw new CompletionException(new SignalException("STALE_ROOM"));
                            var result = new ArrayList<ChatAcknowledgement>();
                            for (var item : reply.body().getAsJsonArray("messages")) {
                                var saved = item.getAsJsonObject();
                                result.add(
                                        new ChatAcknowledgement(
                                                saved.get("id").getAsLong(),
                                                saved.get("clientMessageId").getAsString(),
                                                saved.get("sentAt").getAsString()));
                            }
                            return List.copyOf(result);
                        });
    }

    public CompletableFuture<Void> leave() {
        return leaveBody(new JsonObject());
    }

    public CompletableFuture<Void> leave(String successorParticipantId, boolean closeRoom) {
        JsonObject body = new JsonObject();
        body.addProperty("closeRoom", closeRoom);
        if (successorParticipantId != null)
            body.addProperty("successorParticipantId", successorParticipantId);
        return leaveBody(body);
    }

    private CompletableFuture<Void> leaveBody(JsonObject body) {
        leavingRoom = true;
        boolean cancelWaiting = admissionPending;
        cancelPendingAdmission();
        return this.<Void>submit(
                        () -> {
                            if (snapshot == null) {
                                if (cancelWaiting && preview != null) {
                                    command("LEAVE_ROOM", preview.roomId(), new JsonObject(), UUID.randomUUID().toString());
                                    closeTransport();
                                    joinIntent = null;
                                    pin = "";
                                    invitationId = null;
                                    publish(State.READY, "Đã hủy yêu cầu vào phòng.");
                                }
                                return null;
                            }
                            String roomId = requireRoom().roomId();
                            JsonObject intent = body.deepCopy();
                            intent.addProperty("roomId", roomId);
                            if (exitIntent == null || !exitIntent.body().equals(intent))
                                exitIntent = new Intent(UUID.randomUUID().toString(), intent);
                            command("LEAVE_ROOM", roomId, body, exitIntent.id());
                            exitIntent = null;
                            closeVideo();
                            recovery = null;
                            snapshot = null;
                            self = null;
                            pin = "";
                            invitationId = null;
                            joinIntent = null;
                            reopenIntent = null;
                            joinedAt = 0;
                            closeTransport();
                            publish(State.READY, "Đã rời phòng.");
                            clearChat();
                            return null;
                        })
                .whenComplete((v, e) -> leavingRoom = false);
    }

    /**
     * Wait for an intentional leave before releasing signaling; the server chooses a host
     * atomically.
     */
    public synchronized CompletableFuture<Void> leaveForApplicationClose() {
        if (applicationLeave != null) return applicationLeave;
        if (closed.get()) return CompletableFuture.completedFuture(null);
        applicationLeaving.set(true);
        boolean cancelWaiting = admissionPending;
        cancelPendingAdmission();
        final Recovery interruptedRecovery;
        synchronized (recoveryLock) {
            interruptedRecovery = recovery;
            recovery = null;
        }
        applicationLeave =
                this.<Void>submit(
                                () -> {
                                    try {
                                        RoomSnapshot active = snapshot;
                                        if (active != null) {
                                            SignalingClient transport = client;
                                            if (interruptedRecovery != null
                                                    || transport == null
                                                    || transport.state()
                                                            != SignalingClient.State.CONNECTED) {
                                                closeTransport();
                                                connectTransport(false);
                                                JsonObject resume = new JsonObject();
                                                resume.addProperty("participantId", self);
                                                client.request(
                                                                "RESUME_ROOM",
                                                                active.roomId(),
                                                                resume)
                                                        .get(10, TimeUnit.SECONDS);
                                            }
                                            // Empty body requests the authority's automatic
                                            // succession, including when only the host remains.
                                            client.request(
                                                            "LEAVE_ROOM",
                                                            active.roomId(),
                                                            new JsonObject())
                                                    .get(10, TimeUnit.SECONDS);
                                        } else if (cancelWaiting
                                                && preview != null
                                                && client != null
                                                && client.state()
                                                        == SignalingClient.State.CONNECTED) {
                                            client.request(
                                                            "LEAVE_ROOM",
                                                            preview.roomId(),
                                                            new JsonObject())
                                                    .get(10, TimeUnit.SECONDS);
                                        }
                                        return null;
                                    } finally {
                                        recovery = null;
                                        snapshot = null;
                                        self = null;
                                        pin = "";
                                        invitationId = null;
                                        createIntent = null;
                                        joinIntent = null;
                                        reopenIntent = null;
                                        joinedAt = 0;
                                        admissionPending = false;
                                        closeVideo();
                                        closeTransport();
                                        publish(State.READY, "Đã rời phòng.");
                                        clearChat();
                                    }
                                },
                                true)
                        .orTimeout(10, TimeUnit.SECONDS);
        applicationLeave.whenComplete(
                (ignored, failure) -> {
                    if (failure != null) closeTransport();
                });
        return applicationLeave;
    }

    private RoomSnapshot requireRoom() throws SignalException {
        if (snapshot == null) throw new SignalException("ROOM_REQUIRED");
        return snapshot;
    }

    private void connect() throws Exception {
        if (recovery != null) throw new SignalException("CONNECTION_RESTORING");
        if (snapshot != null
                && (client == null || client.state() != SignalingClient.State.CONNECTED)) {
            beginRecovery();
            throw new SignalException("CONNECTION_RESTORING");
        }
        connectTransport(false);
    }

    private void connectTransport(boolean restoring) throws Exception {
        Recovery expectedRecovery = recovery;
        if (closed.get()) throw new SignalException("CONNECTION_CLOSED");
        if (!expiresAt.isAfter(Instant.now())) throw new SignalException("SESSION_INVALID");
        if (client != null && client.state() == SignalingClient.State.CONNECTED) return;
        if (!restoring) publish(State.CONNECTING, "Đang kết nối phòng họp…");
        SignalingClient connection = transports.create(this::event);
        synchronized (recoveryLock) {
            if (restoring && (expectedRecovery == null || recovery != expectedRecovery)) {
                connection.close();
                throw new SignalException("RECONNECT_EXPIRED");
            }
            synchronized (transportLock) {
                if (closed.get()) {
                    connection.close();
                    throw new SignalException("CONNECTION_CLOSED");
                }
                client = connection;
                connection.networkMonitor(networkMonitor);
            }
        }
        try {
            connection.connect(token);
            subscribeCatalog();
            syncInbox(0);
            if (connectedBefore && !restoring && !applicationLeaving.get()) refreshAfterReconnect();
            connectedBefore = true;
            if (!restoring) publish(State.CONNECTED, "Đã kết nối máy chủ phòng họp.");
        } catch (Exception failure) {
            connection.close();
            if (!restoring)
                publish(State.DISCONNECTED, "Không thể kết nối máy chủ phòng họp. Có thể thử lại.");
            throw failure;
        }
    }

    private void beginRecovery() {
        Recovery pending;
        synchronized (recoveryLock) {
            if (closed.get()
                    || applicationLeaving.get()
                    || roomTerminated.get()
                    || recovery != null
                    || snapshot == null
                    || self == null) return;
            pending =
                    new Recovery(
                            snapshot.roomId(), self, System.nanoTime() + recoveryGrace.toNanos());
            recovery = pending;
            closePeerFiles();
            if (video != null) video.controlConnected(false);
            publish(State.RECONNECTING, "Mất kết nối. Đang kết nối lại (tối đa 2 phút)…");
            recoveryTimer.schedule(
                    () ->
                            expireRecovery(
                                    pending,
                                    "Không thể kết nối lại trong 2 phút. Bạn đã rời phòng."),
                    recoveryGrace.toNanos(),
                    TimeUnit.NANOSECONDS);
            recoveryTimer.schedule(() -> retryRecovery(pending), 1, TimeUnit.SECONDS);
        }
    }

    private void retryRecovery(Recovery pending) {
        if (recovery != pending || closed.get() || applicationLeaving.get() || roomTerminated.get())
            return;
        submit(
                        () -> {
                            if (recovery != pending) return null;
                            if (System.nanoTime() - pending.deadline() >= 0) {
                                expireRecovery(
                                        pending,
                                        "Không thể kết nối lại trong 2 phút. Bạn đã rời phòng.");
                                return null;
                            }
                            try {
                                connectTransport(true);
                                JsonObject body = new JsonObject();
                                body.addProperty("participantId", pending.participantId());
                                RoomJoinReply resumed =
                                        decode(
                                                client.request(
                                                                "RESUME_ROOM",
                                                                pending.roomId(),
                                                                body)
                                                        .get(16, TimeUnit.SECONDS),
                                                "join",
                                                RoomJoinReply.class);
                                synchronized (recoveryLock) {
                                    if (recovery != pending || closed.get()) return null;
                                    if (System.nanoTime() - pending.deadline() >= 0) {
                                        expireRecovery(
                                                pending,
                                                "Không thể kết nối lại trong 2 phút. Bạn đã rời"
                                                        + " phòng.");
                                        return null;
                                    }
                                    if (!pending.participantId().equals(resumed.selfParticipantId())
                                            || !pending.roomId().equals(resumed.room().roomId()))
                                        throw new SignalException("INVALID_RESPONSE");
                                    snapshot = resumed.room();
                                    recovery = null;
                                    refreshAfterReconnect();
                                    if (video != null) video.controlConnected(true);
                                    watchStage();
                                    watchMediaSources();
                                    syncInteraction();
                                    publish(
                                            State.CONNECTED,
                                            "Đã kết nối lại. Bạn có thể bật lại camera và mic.");
                                    for (var listener : chatListeners) listener.onChatResync();
                                    notifyPeerFilesChanged(pending.roomId());
                                }
                            } catch (Exception failure) {
                                Throwable cause = failure;
                                while ((cause instanceof ExecutionException
                                                || cause instanceof CompletionException)
                                        && cause.getCause() != null) cause = cause.getCause();
                                if (cause instanceof SignalException signal
                                        && java.util.Set.of(
                                                        "SESSION_INVALID",
                                                        "ROOM_NOT_ACTIVE",
                                                        "ROOM_NOT_FOUND",
                                                        "NOT_A_MEMBER",
                                                        "RECONNECT_EXPIRED",
                                                        "STALE_CONNECTION",
                                                        "UNKNOWN_OPERATION")
                                                .contains(signal.code())) {
                                    expireRecovery(
                                            pending,
                                            "Không thể khôi phục phiên phòng. Bạn đã rời phòng.");
                                } else {
                                    closeTransport();
                                }
                            }
                            return null;
                        })
                .whenComplete(
                        (ignored, failure) -> {
                            synchronized (recoveryLock) {
                                if (recovery == pending
                                        && !closed.get()
                                        && !applicationLeaving.get()
                                        && !roomTerminated.get())
                                    recoveryTimer.schedule(
                                            () -> retryRecovery(pending), 2, TimeUnit.SECONDS);
                            }
                        });
    }

    private void expireRecovery(Recovery pending, String reason) {
        synchronized (recoveryLock) {
            if (recovery != pending || closed.get()) return;
            recovery = null;
            snapshot = null;
            self = null;
            pin = "";
            invitationId = null;
            joinIntent = null;
            reopenIntent = null;
            closeTransport();
            closeVideo();
            publish(State.DISCONNECTED, reason);
            clearChat();
        }
    }

    private SignalMessage command(String type, String roomId, JsonObject body, String requestId)
            throws Exception {
        connect();
        try {
            return client.request(type, roomId, body, requestId).get(16, TimeUnit.SECONDS);
        } catch (ExecutionException failure) {
            if (failure.getCause() instanceof SignalException signal
                    && "UNKNOWN_OPERATION".equals(signal.code())
                    && "ADMISSION_STATUS".equals(type))
                throw new SignalException("SERVER_UPDATE_REQUIRED");
            if (failure.getCause() instanceof Exception cause) throw cause;
            throw failure;
        }
    }

    private static <T> T decode(SignalMessage response, String field, Class<T> type)
            throws SignalException {
        if (!response.body().has(field)) throw new SignalException("INVALID_RESPONSE");
        try {
            return Objects.requireNonNull(JSON.fromJson(response.body().get(field), type));
        } catch (RuntimeException failure) {
            throw new SignalException("INVALID_RESPONSE");
        }
    }

    private void event(SignalMessage message) {
        SignalingClient connection = client;
        if (closed.get()
                || connection == null
                || !Objects.equals(message.connectionId(), connection.connectionId())
                || message.generation() != connection.generation()) return;
        if ("EFFECTS_CHANGED".equals(message.type())) {
            Platform.runLater(() -> {
                if (!closed.get() && client == connection) effectRevision.set(effectRevision.get() + 1);
            });
            return;
        }
        if ("APP_CHANGED".equals(message.type())) {
            Platform.runLater(() -> { if (!closed.get() && client == connection) applicationChange.accept(message.body()); });
            return;
        }
        if ("INBOX_CHANGED".equals(message.type())) {
            if (message.body().has("detail")) Platform.runLater(() -> {
                if (!closed.get() && client == connection) {
                    incoming.set(null);
                    incoming.set(message.body().get("detail").getAsString());
                }
            });
            syncInbox(0);
            return;
        }
        if ("ROOM_CATALOG_CHANGED".equals(message.type())) {
            applyCatalog(message.body());
            return;
        }
        if ("MEETING_STAGE".equals(message.type())) {
            applyStage(connection, message.roomId(), message.body());
            return;
        }
        if (java.util.Set.of("DIRECT_ANSWER", "DIRECT_FAILED", "DIRECT_TURN", "DIRECT_RESET").contains(message.type())) {
            var current = snapshot;
            var controller = video;
            if (current != null && controller != null && connection == client && current.roomId().equals(message.roomId())) {
                controller.directEvent(message.type(), message.body());
            }
            return;
        }
        if ("MEDIA_SOURCES".equals(message.type())) {
            applyMediaSources(connection, message.roomId(), message.body());
            return;
        }
        if ("SERVER_DATABASE_STATUS".equals(message.type())) {
            boolean available = message.body().get("available").getAsBoolean();
            publish(
                    State.CONNECTED,
                    available
                            ? "Kết nối dữ liệu đã phục hồi."
                            : "Database tạm gián đoạn. Dữ liệu đang hiển thị có thể chưa được cập"
                                    + " nhật.");
            return;
        }
        if ("ADMISSION_DECISION".equals(message.type()) && preview != null
                && Objects.equals(preview.roomId(), message.roomId())) {
            var ack = new JsonObject();
            ack.add("decisionId", message.body().get("decisionId"));
            connection.request("ADMISSION_ACK", message.roomId(), ack, UUID.randomUUID().toString());
            checkAdmission();
            return;
        }
        if ("CONNECTION_CLOSED".equals(message.type()) && admissionPending) {
            recoveryTimer.schedule(this::checkAdmission, 1, TimeUnit.SECONDS);
            return;
        }
        if ("CONNECTION_CLOSED".equals(message.type()) && snapshot != null) {
            beginRecovery();
            return;
        }
        if ("CONNECTION_CLOSED".equals(message.type()) || "SESSION_ENDED".equals(message.type())) {
            if ("CONNECTION_CLOSED".equals(message.type())) retryCatalog();
            submit(
                    () -> {
                        if (currentConnection(message)) {
                            recovery = null;
                            closeVideo();
                            snapshot = null;
                            self = null;
                            closePeerFiles();
                            publish(
                                    State.DISCONNECTED,
                                    "Kết nối phòng họp đã kết thúc. Không tự bật lại media.");
                            clearChat();
                        }
                        return null;
                    });
            return;
        }
        RoomSnapshot active = snapshot;
        String expectedRoom =
                active != null ? active.roomId() : preview == null ? null : preview.roomId();
        if (!Objects.equals(expectedRoom, message.roomId())) return;
        if (active != null && "PUBLISH_STOPPED".equals(message.type())) {
            var body = message.body();
            var controller = video;
            if (controller != null && body.has("participantId") && body.has("kind")
                    && body.has("reason") && "HOST_STOP".equals(body.get("reason").getAsString())
                    && body.get("participantId").getAsString().equals(self)) {
                String kind = body.get("kind").getAsString();
                if ("AUDIO".equals(kind) || "VIDEO".equals(kind)) {
                    javafx.application.Platform.runLater(() -> {
                        if (video == controller) controller.hostStopped(kind);
                    });
                }
            }
        }
        if ("ADMISSION_CHANGED".equals(message.type())) {
            acceptAdmission(connection, message.body());
            return;
        }
        if ("P2P_RTC_BACKUP".equals(message.type()) || "P2P_RTC_BACKUP_FAILED".equals(message.type())) {
            synchronized (peerFilesLock) {
                if (peerFiles != null && active != null && recovery == null && peerFilesTransport == connection)
                    peerFiles.backupEvent(message.type(), message.body());
            }
            return;
        }
        if ("P2P_RTC_OFFER".equals(message.type()) || "P2P_RTC_ANSWER".equals(message.type())) {
            synchronized (peerFilesLock) {
                if (peerFiles != null && active != null && recovery == null && peerFilesTransport == connection)
                    peerFiles.rtc.event(message.type(), message.body());
            }
            return;
        }
        if ("FILES_DELTA".equals(message.type()) || "FILES_RESYNC".equals(message.type())) {
            synchronized (peerFilesLock) {
                if (peerFiles != null && active != null && peerFilesTransport == connection) {
                    if ("FILES_DELTA".equals(message.type())) peerFiles.fileDelta(message.body());
                    else peerFiles.invalidateFiles();
                }
            }
            if (active != null && recovery == null) notifyPeerFilesChanged(active.roomId());
            return;
        }
        if ("P2P_FILES_CHANGED".equals(message.type())) {
            if (active != null && recovery == null) notifyPeerFilesChanged(active.roomId());
            return;
        }
        if ("ROOM_LEFT".equals(message.type())
                && message.body().has("reason")
                && "DEVICE_REPLACED".equals(message.body().get("reason").getAsString())) {
            roomTerminated.set(true);
            synchronized (recoveryLock) {
                recovery = null;
            }
            closeTransport();
            submit(
                    () -> {
                        closeVideo();
                        snapshot = null;
                        self = null;
                        pin = "";
                        invitationId = null;
                        joinIntent = null;
                        reopenIntent = null;
                        admissionPending = false;
                        publish(
                                State.READY,
                                "Tài khoản đã vào phòng trên thiết bị khác. Thiết bị này đã rời"
                                        + " phòng.");
                        clearChat();
                        return null;
                    });
            return;
        }
        if ("ROOM_CLOSED".equals(message.type()) || "ROOM_LEFT".equals(message.type())) {
            roomTerminated.set(true);
            closePeerFiles();
            submit(
                    () -> {
                        RoomSnapshot current = snapshot;
                        String currentRoom =
                                current != null
                                        ? current.roomId()
                                        : preview == null ? null : preview.roomId();
                        if (currentConnection(message)
                                && Objects.equals(currentRoom, message.roomId())) {
                            roomTerminated.set(true);
                            recovery = null;
                            closeVideo();
                            snapshot = null;
                            self = null;
                            if (admissionResult != null) admissionResult.completeExceptionally(new SignalException("ROOM_CLOSED"));
                            publish(State.CONNECTED, "Bạn đã rời phòng hoặc phòng đã đóng.");
                            clearChat();
                        }
                        return null;
                    });
            return;
        }
        if ("CHAT_MESSAGE".equals(message.type())) {
            JsonObject b = message.body();
            long id = b.get("id").getAsLong();
            long uId =
                    b.has("userId") && !b.get("userId").isJsonNull()
                            ? b.get("userId").getAsLong()
                            : 0;
            String name = b.has("displayName") ? b.get("displayName").getAsString() : "";
            String text = b.has("content") ? b.get("content").getAsString() : "";
            String sentAt =
                    b.has("sentAt") ? b.get("sentAt").getAsString() : Instant.now().toString();
            common.chat.ChatMessage chatMsg =
                    new common.chat.ChatMessage(id, 0, uId, name, text, sentAt);
            for (ChatListener listener : chatListeners) {
                listener.onChatMessage(
                        chatMsg,
                        b.has("clientMessageId") ? b.get("clientMessageId").getAsString() : null);
            }
            return;
        }
        if (message.type().equals("RECORDING_CHANGED")) {
            acceptRecording(message.roomId(), message.body());
            return;
        }
        if (message.type().startsWith("HAND_")
                || message.type().equals("GAME_CHANGED")
                || message.type().startsWith("REACTION")
                || message.type().startsWith("WB_")
                || message.type().startsWith("SCREEN_ANNOTATION_")
                || message.type().startsWith("DOC_")) {
            interaction.onEvent(message.type(), message.body());
            return;
        }
        if (active != null && message.revision() != null && message.revision() <= active.revision())
            return;
        if (message.body().has("room") || message.body().has("delta")) {
            if (!incomingRoom.offer(message)) {
                // The next revision check recovers the dropped backlog with one full snapshot.
                incomingRoom.clear();
                incomingRoom.offer(message);
            }
            applyIncomingRoom();
            return;
        }
        if (recovery != null) return;
        refreshAgain.set(true);
        refreshEvents();
    }

    private boolean currentConnection(SignalMessage message) {
        SignalingClient current = client;
        return current != null
                && Objects.equals(current.connectionId(), message.connectionId())
                && current.generation() == message.generation();
    }

    private void applyIncomingRoom() {
        if (!applyingRoom.compareAndSet(false, true)) return;
        var transport = client;
        submit(
                        () -> {
                            for (int i = 0; i < 64; i++) {
                                SignalMessage message = incomingRoom.poll();
                                if (message == null) break;
                                if (currentConnection(message)) applyRoomUpdate(message);
                            }
                            return null;
                        })
                .whenComplete(
                        (value, failure) -> {
                            if (failure instanceof SignalException e && "CLIENT_BUSY".equals(e.code())) {
                                CompletableFuture.delayedExecutor(250, TimeUnit.MILLISECONDS).execute(() -> {
                                    applyingRoom.set(false);
                                    if (!closed.get() && !incomingRoom.isEmpty()) applyIncomingRoom();
                                });
                                return;
                            }
                            applyingRoom.set(false);
                            if (!incomingRoom.isEmpty() && !closed.get() && failure == null)
                                applyIncomingRoom();
                            else if (failure != null && !closed.get() && transport == client) {
                                refreshAgain.set(true);
                                refreshEvents();
                            }
                        });
    }

    private void applyRoomUpdate(SignalMessage message) throws Exception {
        RoomSnapshot active = snapshot;
        if (recovery != null || active == null || !active.roomId().equals(message.roomId())) return;
        if (message.body().has("delta")) {
            var delta = decode(message, "delta", RoomDelta.class);
            if (delta.revision() <= active.revision()) return;
            if (delta.revision() != active.revision() + 1
                    || message.revision() != null && message.revision() != delta.revision()) {
                refreshNow();
                return;
            }
            snapshot = delta.apply(active);
            if (delta.removed() != null) retainFilePeers();
        } else if (message.body().has("room")) {
            var full = decode(message, "room", RoomSnapshot.class);
            if (!active.roomId().equals(full.roomId()) || full.revision() <= active.revision()) return;
            snapshot = full;
            retainFilePeers();
        } else {
            if (!message.body().has("revision") || message.body().get("revision").getAsLong() > active.revision())
                refreshNow();
            return;
        }
        publish(State.CONNECTED, "Thành viên và trạng thái đã đồng bộ.");
    }

    private void refreshEvents() {
        if (!refreshing.compareAndSet(false, true)) return;
        var transport = client;
        submit(
                        () -> {
                            for (int attempt = 0; attempt < 4; attempt++) {
                                refreshAgain.set(false);
                                refreshNow();
                                if (!refreshAgain.get()) break;
                            }
                            return null;
                        })
                .whenComplete(
                        (value, failure) -> {
                            if (failure instanceof SignalException e && java.util.Set.of(
                                    "CLIENT_BUSY", "SERVER_BUSY", "RATE_LIMIT", "HISTORY_UNAVAILABLE").contains(e.code())) {
                                CompletableFuture.delayedExecutor(1, TimeUnit.SECONDS).execute(() -> {
                                    refreshing.set(false);
                                    if (!closed.get() && client == transport && snapshot != null && recovery == null)
                                        refreshEvents();
                                });
                                return;
                            }
                            refreshing.set(false);
                            if (failure == null && refreshAgain.get() && !closed.get())
                                refreshEvents();
                        });
    }

    private <T> CompletableFuture<T> submit(Callable<T> task) {
        return submit(task, false);
    }

    private <T> CompletableFuture<T> submit(Callable<T> task, boolean departure) {
        CompletableFuture<T> future = new CompletableFuture<>();
        if (closed.get() || applicationLeaving.get() && !departure) {
            future.completeExceptionally(new SignalException("CONNECTION_CLOSED"));
            return future;
        }
        jobs.add(future);
        try {
            worker.execute(
                    () -> {
                        try {
                            if (closed.get() || applicationLeaving.get() && !departure)
                                throw new SignalException("CONNECTION_CLOSED");
                            T value = task.call();
                            if (closed.get()) throw new SignalException("CONNECTION_CLOSED");
                            future.complete(value);
                        } catch (Exception failure) {
                            future.completeExceptionally(failure);
                        } finally {
                            jobs.remove(future);
                        }
                    });
        } catch (RejectedExecutionException failure) {
            jobs.remove(future);
            future.completeExceptionally(new SignalException("CLIENT_BUSY"));
        }
        return future;
    }

    private synchronized void publish(State value, String text) {
        currentState =
                closed.get()
                        ? State.CLOSED
                        : recovery != null && value == State.CONNECTED ? State.RECONNECTING : value;
        if (value == State.CONNECTED && snapshot != null && video != null && recovery == null)
            video.roomChanged();
        latest.set(new Update(currentState, snapshot, text));
        scheduleFx();
    }

    private void scheduleFx() {
        if (!fxScheduled.compareAndSet(false, true)) return;
        Platform.runLater(
                () -> {
                    Update value = latest.getAndSet(null);
                    if (value != null) {
                        notice.set(value.notice());
                        state.set(value.state());
                        if (admission.get() != null && (value.room() == null
                                || !value.room().roomId().equals(admission.get().roomId())
                                || !Objects.equals(self, value.room().hostParticipantId()))) admission.set(null);
                        room.set(value.room());
                        reconcileParticipants(participants, value.room() == null ? List.of() : value.room().participants(),
                                ParticipantView::participantId);
                    }
                    fxScheduled.set(false);
                    if (latest.get() != null) scheduleFx();
                });
    }

    /** Stable room order lets existing rows survive joins, departures and single-person edits. */
    public static <T, K> void reconcileParticipants(ObservableList<T> rows, List<T> next,
            java.util.function.Function<T, K> key) {
        if (rows.equals(next)) return;
        var keys = new java.util.HashSet<K>();
        next.forEach(person -> keys.add(key.apply(person)));
        rows.removeIf(person -> !keys.contains(key.apply(person)));
        for (int i = 0; i < next.size(); i++) {
            T person = next.get(i);
            if (i >= rows.size() || !key.apply(rows.get(i)).equals(key.apply(person))) {
                // A fresh snapshot may reorder an existing member.
                for (int j = i + 1; j < rows.size(); j++) {
                    if (key.apply(rows.get(j)).equals(key.apply(person))) {
                        rows.remove(j);
                        break;
                    }
                }
                rows.add(i, person);
            } else if (!person.equals(rows.get(i))) rows.set(i, person);
        }
    }

    private void closeTransport() {
        incomingRoom.clear();
        mediaRevisionRoom = null;
        mediaRevision = -1;
        synchronized (transportLock) {
            SignalingClient current = client;
            client = null;
            if (current != null) current.close();
        }
        closePeerFiles();
    }

    @Override
    public void close() {
        synchronized (recoveryLock) {
            if (!closed.compareAndSet(false, true)) return;
            recovery = null;
            recoveryTimer.shutdownNow();
        }
        cancelPendingAdmission();
        closeVideo();
        closeTransport();
        worker.shutdownNow();
        snapshot = null;
        self = null;
        pin = "";
        invitationId = null;
        createIntent = null;
        reopenIntent = null;
        joinIntent = null;
        jobs.forEach(
                future -> future.completeExceptionally(new SignalException("CONNECTION_CLOSED")));
        jobs.clear();
        catalogListeners.clear();
        chatListeners.clear();
        peerFilesWatches.clear();
        chatDraft = "";
        publish(State.CLOSED, "Session đã đóng.");
    }

    private record Intent(String id, JsonObject body) {
        @Override
        public String toString() {
            return "Intent[redacted]";
        }
    }

    private record Update(State state, RoomSnapshot room, String notice) {}
}
