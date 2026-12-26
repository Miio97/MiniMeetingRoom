package server.signalingapi;

import com.google.gson.Gson;
import com.google.gson.JsonObject;

import common.meeting.CreateRoomParams;
import common.meeting.RoomRole;
import common.signaling.SignalException;
import common.signaling.SignalMessage;

import server.auth.ConnectionProvider;
import server.meeting.RoomService;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

/** Typed room control dispatch. Client identity and host role always come from server state. */
public final class MeetingHandler implements SignalingServer.Handler, AutoCloseable {
    @Override
    public boolean validatesTransactionally(String action) {
        return rooms.usesRoomRoutines()
                && java.util.Set.of("CREATE_ROOM", "JOIN_ROOM", "LEAVE_ROOM",
                        "SCHEDULE_BOOK", "SCHEDULE_OPEN").contains(action);
    }

    private static final Gson JSON = new Gson();
    private final RoomService rooms;
    private final server.media.MediaControl video;
    private final ConnectionProvider connections;
    private final server.meeting.RoomCatalog catalog;

    private final server.admin.AdminConsole admin;

    public void startAdmin(SignalingServer server) throws java.sql.SQLException {
        startAdmin(server, "");
    }

    public void startAdmin(SignalingServer server, String alertRecipient) throws java.sql.SQLException {
        admin.start(server, alertRecipient);
    }

    public void catalogChanged() {
        catalog.invalidate();
    }

    public void cleanupStatus(java.util.function.LongPredicate status) {
        catalog.cleanupStatus(status);
    }

    private volatile ChatDispatcher dispatcher;
    private final ConcurrentHashMap<String, ChatRateLimiter> chatLimits = new ConcurrentHashMap<>();
    private final RoomChatStore chat = new RoomChatStore();
    private final Runnable removeChatListener;
    private final PeerFileSignals peerFiles = new PeerFileSignals();
    private final PeerFileSignals rtcFiles = new PeerFileSignals();
    private final Runnable removePeerFileRoomListener;
    private final Runnable removeConnectionListener;
    private static final java.util.Set<String> INTERACTIONS = java.util.Set.of(
            "WB_CURSOR", "STAGE_WATCH", "SPEECH_STATE", "HAND_SET", "HAND_LOWER", "REACTION_SEND",
            "GAME_OPEN", "GAME_START", "GAME_CLOSE",
            "WB_STROKE", "WB_UNDO", "WB_ERASE", "WB_CLEAR", "WB_PERMISSION", "WB_TEXT_UPDATE", "DOC_GET", "DOC_SAVE", "INTERACTION_SYNC");
    private final MeetingStage stage = new MeetingStage();
    private final MiniGames games = new MiniGames();
    private final FileCatalog fileCatalog = new FileCatalog();
    private final java.util.Map<String, java.util.List<common.filetransfer.FileMetadata>> storedFileMetadata = new java.util.concurrent.ConcurrentHashMap<>();
    private final java.util.Map<String, Object> fileLoads = new java.util.concurrent.ConcurrentHashMap<>();
    private void loadStoredFiles(String room, boolean force) throws Exception {
        var gate = fileLoads.computeIfAbsent(room, ignored -> new Object());
        try {
            synchronized (gate) {
                if (!force && storedFileMetadata.containsKey(room)) return;
                var members = rooms.roomConnections(room);
                if (members.isEmpty()) return;
                var metadata = rooms.listFileMetadata(members.getFirst());
                rooms.withChatMember(members.getFirst(), room, () -> {
                    storedFileMetadata.put(room, metadata);
                    return null;
                });
            }
        } finally {
            if (!storedFileMetadata.containsKey(room)) fileLoads.remove(room, gate);
        }
    }

    private void refreshFileCatalog(String room) throws Exception {
        var members = rooms.roomConnections(room);
        if (members.isEmpty()) return;
        rooms.withChatMember(members.getFirst(), room, () -> {
            var stored = storedFileMetadata.getOrDefault(room, java.util.List.of());
            var delta = fileCatalog.update(room, stored, peerFiles.metadata(room), rtcFiles.visibleShares(room, stored));
            if (delta != null) push(room, null, "FILES_DELTA", delta);
            return null;
        });
    }
    private final java.util.concurrent.ScheduledExecutorService stageTimer = java.util.concurrent.Executors.newSingleThreadScheduledExecutor(Thread.ofPlatform().daemon().name("meeting-stage").factory());
    private final RoomInteractionStore interactions = new RoomInteractionStore();
    private final RecordingPermissions recordings = new RecordingPermissions();
    private static final java.util.Set<String> RECORDING_ACTIONS = java.util.Set.of(
            "RECORDING_SYNC", "RECORDING_CATCHUP", "RECORDING_REQUEST", "RECORDING_PERMISSION", "RECORDING_START",
            "RECORDING_PAUSE", "RECORDING_RESUME", "RECORDING_STOP");
    private record BoardView(long version, boolean watching) {}
    private final ConcurrentHashMap<String, BoardView> boardViews = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, Long> lastReaction = new ConcurrentHashMap<>();
    private final Runnable removeInteractionListener;
    private volatile SignalingServer signaling;

    @FunctionalInterface
    public interface ChatDispatcher {
        void sendChat(String connectionId, String roomId, JsonObject body);
    }

    private static final class ChatRateLimiter {
        private final double capacity = 10.0;
        private double tokens = 10.0;
        private long lastNanos = System.nanoTime();

        synchronized boolean tryConsume() {
            long now = System.nanoTime();
            double elapsed = (now - lastNanos) / 1_000_000_000.0;
            lastNanos = now;
            tokens = Math.min(capacity, tokens + elapsed * server.admin.AdminPolicy.value(common.admin.Limit.RATE));
            if (tokens >= 1.0) {
                tokens -= 1.0;
                return true;
            }
            return false;
        }
    }

    public MeetingHandler(RoomService rooms) {
        this(rooms, null, null, null);
    }

    public MeetingHandler(RoomService rooms, server.media.MediaControl video) {
        this(rooms, video, null, null);
    }

    public MeetingHandler(
            RoomService rooms,
            server.media.MediaControl video,
            ConnectionProvider connections,
            ChatDispatcher dispatcher) {
        this.rooms = rooms;
        this.video = video;
        this.connections = connections != null ? connections : rooms.connectionProvider();
        this.dispatcher = dispatcher;
        this.catalog = new server.meeting.RoomCatalog(this.connections);
        rooms.setPreviewAccess(catalog::avatarVisible);
        this.admin = new server.admin.AdminConsole(rooms, this::catalogChanged);
        this.removeChatListener = rooms.onLiveRoomClosed(chat::removeRoom);
        this.removeInteractionListener = rooms.onLiveRoomClosed(room -> {
            interactions.removeRoom(room);
            games.remove(room);
            recordings.removeRoom(room);
        });
        this.removePeerFileRoomListener = rooms.onLiveRoomClosed(room -> { peerFiles.removeRoom(room); rtcFiles.removeRoom(room); stage.remove(room); stageViews.remove(room); fileCatalog.remove(room); storedFileMetadata.remove(room); fileLoads.remove(room); });
        this.removeConnectionListener = rooms.onLiveConnectionRemoved(this::connectionRemoved);
        rooms.onFileMetadataChanged(room -> {
            try { loadStoredFiles(room, true); refreshFileCatalog(room); }
            catch (Exception failure) {
                storedFileMetadata.remove(room);
                try { push(room, null, "FILES_RESYNC", new JsonObject()); }
                catch (server.meeting.RoomException ended) { /* A closed room has no recipients. */ }
            }
        });
        interactions.startCache();
        stageTimer.scheduleWithFixedDelay(this::updateStages, 200, 200, java.util.concurrent.TimeUnit.MILLISECONDS);
    }

    public void setDispatcher(ChatDispatcher dispatcher) {
        this.dispatcher = dispatcher;
    }

    public void bindSignaling(SignalingServer signaling) {
        this.signaling = signaling;
        catalog.bind(signaling);
        rooms.inbox().onChange(signaling::inboxChanged);
        this.dispatcher =
                (connId, rId, body) -> signaling.event(connId, "CHAT_MESSAGE", rId, null, body);
    }

    @Override
    public void bindServer(SignalingServer server) {
        bindSignaling(server);
    }

    @Override
    public SignalMessage handle(SignalingServer.Connection connection, SignalMessage request)
            throws Exception {
        JsonObject body = request.body();
        JsonObject response = new JsonObject();
        Long since = null;
        if (body.has("sinceRevision")) {
            var value = body.get("sinceRevision");
            if (!value.isJsonPrimitive() || !value.getAsJsonPrimitive().isNumber()) throw new SignalException("INVALID_REQUEST");
            try { since = value.getAsBigDecimal().longValueExact(); }
            catch (ArithmeticException invalid) { throw new SignalException("INVALID_REQUEST"); }
            if (since < 0) throw new SignalException("INVALID_REQUEST");
        }
        String type;
        try {
            switch (request.type()) {
                case "ADMIN_EFFECT_LIST", "ADMIN_EFFECT_CHUNK", "ADMIN_EFFECT_CHANGE",
                        "ADMIN_EFFECT_IMAGE", "EFFECT_PAGE", "EFFECT_IMAGE" -> {
                    boolean privileged = request.type().startsWith("ADMIN_");
                    if (privileged && !connection.desktopTransport()) throw new SignalException("ADMIN_REQUIRED");
                    var actor = connection.principal();
                    try {
                        if (privileged) try (var db = connections.getConnection()) {
                            SfuAdminQueries.requireAdmin(db, actor.userId());
                        }
                        response = admin.effectRequest(request.type(), body, actor,
                                connection.id(), connection.maxFrameBytes());
                        type = "APP_RESULT";
                    } catch (java.sql.SQLException failure) {
                        System.err.println("ADMIN_EFFECT_FAILED " + failure.getSQLState());
                        throw new SignalException("DATABASE_UNAVAILABLE");
                    }
                }
                case "APP_PROFILE", "MY_FEEDBACK", "FEEDBACK_NEW", "ADMIN_LIVE", "ADMIN_OVERVIEW", "ADMIN_ADMISSION",
                        "ADMIN_TRASH", "ADMIN_PURGE", "ADMIN_SAVE", "ADMIN_LOG", "ADMIN_DRAFT",
                        "ADMIN_SYNC_PREVIEW", "ADMIN_SYNC",
                        "ADMIN_FEEDBACK", "ADMIN_REPLY", "ADMIN_IMAGE" -> {
                    boolean privileged = request.type().startsWith("ADMIN_");
                    if (privileged && !connection.desktopTransport()) throw new SignalException("ADMIN_REQUIRED");
                    long user = connection.principal().userId();
                    try (var db = connections.getConnection()) {
                        if (privileged) SfuAdminQueries.requireAdmin(db, user);
                        response = admin.request(db, user, request.type(), body);
                        if (!connection.desktopTransport()) response.remove("admin");
                        type = "APP_RESULT";
                    } catch (java.sql.SQLException unavailable) {
                        System.err.println("ADMIN_QUERY_FAILED " + unavailable.getSQLState());
                        throw new SignalException("DATABASE_UNAVAILABLE");
                    }
                }
                case "ADMIN_SFU_LIST", "ADMIN_SFU_ALLOCATIONS" -> {
                    if (!connection.desktopTransport()) throw new SignalException("ADMIN_REQUIRED");
                    long userId = connection.principal().userId();
                    try (var db = connections.getConnection()) {
                        SfuAdminQueries.requireAdmin(db, userId);
                        if (request.type().equals("ADMIN_SFU_LIST")) {
                            response = SfuAdminQueries.servers(db, body.has("after") ? text(body, "after", 64) : "");
                            type = "ADMIN_SFU_PAGE";
                        } else {
                            response = SfuAdminQueries.allocations(db,
                                    body.has("sfuId") ? text(body, "sfuId", 64) : "",
                                    bool(body, "activeOnly", true),
                                    body.has("before") ? positiveId(body, "before") : Long.MAX_VALUE);
                            type = "ADMIN_SFU_ALLOCATION_PAGE";
                        }
                    } catch (java.sql.SQLException unavailable) {
                        throw new SignalException("DATABASE_UNAVAILABLE");
                    }
                }
                case "INBOX_SYNC" -> {
                    response = rooms.inbox().page(connection.principal().userId(),
                            body.has("before") ? body.get("before").getAsLong() : 0);
                    type = "INBOX_PAGE";
                }
                case "INBOX_READ", "INBOX_DELETE" -> {
                    long id = bool(body, "all", false) ? 0 : positiveId(body, "id");
                    rooms.inbox().update(connection.principal().userId(), id, request.type().equals("INBOX_DELETE"));
                    type = "INBOX_UPDATED";
                }
                case "INVITE_MEMBERS" -> {
                    response = JSON.toJsonTree(rooms.invite(connection.id(), request.roomId(),
                            text(body, "emails", 8192))).getAsJsonObject();
                    type = "INVITATIONS_SENT";
                }
                case "ROOM_CATALOG_WATCH" -> {
                    var focus = new java.util.HashSet<Long>();
                    if (body.has("roomIds")) {
                        var ids = body.getAsJsonArray("roomIds");
                        if (ids.size() > 100) throw new SignalException("INVALID_REQUEST");
                        for (var id : ids) {
                            if (!id.isJsonPrimitive() || !id.getAsJsonPrimitive().isNumber())
                                throw new SignalException("INVALID_REQUEST");
                            try {
                                focus.add(id.getAsBigDecimal().longValueExact());
                            } catch (ArithmeticException invalid) {
                                throw new SignalException("INVALID_REQUEST");
                            }
                        }
                    }
                    response =
                            catalog.subscribe(
                                    connection,
                                    body.has("limit") ? integer(body, "limit") : 20,
                                    body.has("watchId")
                                            ? text(body, "watchId", 64)
                                            : request.requestId(),
                                    focus, bool(body, "recent", false));
                    type = "ROOM_CATALOG_SNAPSHOT";
                }
                case "ROOM_CATALOG_UNWATCH" -> {
                    catalog.unsubscribe(connection.id());
                    response.addProperty("ok", true);
                    type = "ROOM_CATALOG_UNWATCHED";
                }
                case "ICE_CONFIG" -> {
                    rooms.assertMember(connection.id(), request.roomId());
                    response = server.media.IceServers.forUser(connection.principal().userId(), rooms.fleet().iceAllowed());
                    type = "ICE_REPLY";
                }
                case "DIRECT_ANSWER", "DIRECT_FAILED", "DIRECT_TURN", "VIDEO_PUBLISH",
                        "VIDEO_SUBSCRIBE",
                        "VIDEO_UNSUBSCRIBE",
                        "VIDEO_STOP",
                        "VIDEO_LAYER", "SCREEN_LAYER", "VIDEO_STATE",
                        "AUDIO_PUBLISH",
                        "AUDIO_SUBSCRIBE",
                        "AUDIO_UNSUBSCRIBE",
                        "AUDIO_STOP",
                        "AUDIO_STATE",
                        "SCREEN_PUBLISH",
                        "SCREEN_SUBSCRIBE",
                        "SCREEN_UNSUBSCRIBE",
                        "SCREEN_AUDIO_PUBLISH",
                        "SCREEN_AUDIO_SUBSCRIBE",
                        "SCREEN_AUDIO_UNSUBSCRIBE",
                        "SCREEN_AUDIO_STATE",
                        "SCREEN_AUDIO_STOP",
                        "SCREEN_STOP",
                        "SCREEN_STATE",
                        "MEDIA_WATCH",
                        "VIDEO_PAUSE",
                        "VIDEO_RESUME",
                        "AUDIO_PAUSE",
                        "AUDIO_RESUME" -> {
                    var member = rooms.assertMember(connection.id(), request.roomId());
                    if (member.roomType() == common.meeting.RoomType.PERSONAL) {
                        response = rooms.personalMedia(connection.id(), request);
                    } else {
                        if (request.type().startsWith("DIRECT_")) throw new SignalException("INVALID_ROOM");
                        if (video == null) throw new SignalException("MEDIA_NOT_READY");
                        response = video.handle(connection, request);
                    }
                    if ("SCREEN_PUBLISH".equals(request.type())) {
                        rooms.withChatMember(connection.id(), request.roomId(), () -> {
                            interactions.clear(request.roomId(), "screen");
                            var reset = new JsonObject();
                            reset.addProperty("layer", "screen");
                            push(request.roomId(), null, "WB_CLEARED", reset);
                            return null;
                        });
                    }
                    type = request.type().substring(0, request.type().lastIndexOf('_')) + "_REPLY";
                }
                case "CHAT_SEND", "CHAT_HISTORY" -> {
                    return handleAsync(connection, request)
                            .toCompletableFuture()
                            .get(15, TimeUnit.SECONDS);
                }
                case "CHAT_STATUS" -> {
                    return handleAsync(connection, request).toCompletableFuture().getNow(null);
                }
                case "P2P_FILE_SHARE", "P2P_FILE_LIST", "P2P_FILE_REQUEST", "P2P_FILE_UNSHARE",
                        "P2P_RTC_BACKUP", "P2P_RTC_BACKUP_FAILED", "P2P_RTC_SHARE", "P2P_RTC_LIST", "P2P_RTC_OFFER", "P2P_RTC_ANSWER", "P2P_RTC_UNSHARE" -> {
                    return peerFileSignal(connection, request);
                }
                case "NETWORK_STATS" -> {
                    // Transitional ACK for older clients. No queue, sample parsing, persistence or
                    // retention task.
                    response.addProperty("ok", true);
                    response.addProperty("dropped", true);
                    response.addProperty("retired", true);
                    type = "NETWORK_STATS_ACK";
                }
                case "CREATE_ROOM" -> {
                    var params =
                            new CreateRoomParams(
                                    text(body, "name", 100),
                                    text(body, "pin", 6),
                                    body.has("capacity") ? integer(body, "capacity") : 0,
                                    bool(body, "locked", false),
                                    body.has("roomType") ? text(body, "roomType", 30) : null);
                    var room = rooms.create(connection.principal(), request.requestId(), params);
                    response.add("room", JSON.toJsonTree(room));
                    type = "ROOM_CREATED";
                }
                case "RESET_SCHEDULE_PIN" -> {
                    rooms.resetSchedulePin(connection.principal(), text(body, "joinCode", 20));
                    type = "SCHEDULE_PIN_RESET";
                }
                case "VIEW_ROOM_PIN" -> {
                    response.addProperty("pin", rooms.viewRoomPin(connection.principal(), text(body, "joinCode", 20)));
                    type = "ROOM_PIN";
                }
                case "SCHEDULE_VIEW" -> {
                    response = JSON.toJsonTree(rooms.scheduleView(connection.principal(),
                            body.has("date") ? text(body, "date", 10) : null)).getAsJsonObject();
                    type = "SCHEDULE_VIEW";
                }
                case "SCHEDULE_BOOK" -> {
                    var meeting = rooms.book(connection.principal(), request.requestId(),
                            text(body, "title", 100), text(body, "startsAt", 40),
                            bool(body, "requirePin", body.has("pin") && !text(body, "pin", 6).isEmpty()),
                            body.has("roomType") ? text(body, "roomType", 30) : null);
                    response.add("meeting", JSON.toJsonTree(meeting));
                    type = "SCHEDULE_BOOKED";
                }
                case "SCHEDULE_EDIT", "SCHEDULE_CANCEL" -> {
                    boolean cancel = "SCHEDULE_CANCEL".equals(request.type());
                    rooms.changeSchedule(connection.principal(), text(body, "joinCode", 20),
                            cancel ? null : text(body, "title", 100),
                            cancel ? null : text(body, "startsAt", 40), cancel,
                            body.has("roomType") ? text(body, "roomType", 16) : null);
                    type = cancel ? "SCHEDULE_CANCELLED" : "SCHEDULE_EDITED";
                }
                case "SCHEDULE_OPEN" -> {
                    var room = rooms.openSchedule(connection.principal(), text(body, "joinCode", 20),
                            body.has("pin") ? text(body, "pin", 6) : "");
                    response.add("room", JSON.toJsonTree(room));
                    type = "SCHEDULE_OPENED";
                }
                case "REOPEN_ROOM" -> {
                    var room =
                            rooms.reopen(
                                    connection.principal(),
                                    request.requestId(),
                                    text(body, "joinCode", 20));
                    response.add("room", JSON.toJsonTree(room));
                    type = "ROOM_REOPENED";
                }
                case "LOOKUP_ROOM" -> {
                    var preview =
                            rooms.lookup(
                                    connection.principal(),
                                    text(body, "joinCode", 64),
                                    text(body, "pin", 6),
                                    body.has("invitationId") ? text(body, "invitationId", 64) : null);
                    response.add("preview", JSON.toJsonTree(preview));
                    type = "ROOM_PREVIEW";
                }
                case "JOIN_ROOM" -> {
                    if (request.roomId() == null) throw new SignalException("INVALID_REQUEST");
                    boardView(connection, body);
                    var joined =
                            rooms.join(
                                    connection.principal(),
                                    connection.id(),
                                    connection.generation(),
                                    request.requestId(),
                                    request.roomId(),
                                    text(body, "joinCode", 64),
                                    text(body, "pin", 6),
                                    bool(body, "mic", false),
                                    bool(body, "camera", false),
                                    body.has("invitationId") ? text(body, "invitationId", 64) : null);
                    response.add("join", JSON.toJsonTree(joined));
                    type = "ROOM_JOINED";
                }
                case "FILES_WATCH" -> {
                    rooms.assertMember(connection.id(), request.roomId());
                    loadStoredFiles(request.roomId(), false);
                    refreshFileCatalog(request.roomId());
                    response = fileCatalog.page(request.roomId(), body);
                    type = "FILES_SNAPSHOT";
                }
                case "ADMISSION_ACK" -> {
                    rooms.acknowledgeAdmission(connection.principal(), request.roomId(), text(body, "decisionId", 96));
                    response.addProperty("ok", true);
                    type = "ADMISSION_ACK";
                }
                case "ADMISSION_STATUS" -> {
                    if (request.roomId() == null) throw new SignalException("INVALID_REQUEST");
                    var joined =
                            rooms.admissionStatus(
                                    connection.principal(),
                                    connection.id(),
                                    connection.generation(),
                                    request.roomId());
                    response.add("join", JSON.toJsonTree(joined));
                    type = "ROOM_JOINED";
                }
                case "GET_ROOM" -> {
                    response.add(
                            "room",
                            JSON.toJsonTree(rooms.getRoom(connection.id(), request.roomId())));
                    type = "ROOM_SNAPSHOT";
                }
                case "GET_ADMISSION_VIEW" -> {
                    response.add("admission", JSON.toJsonTree(rooms.admissionView(connection.id(), request.roomId())));
                    type = "ADMISSION_VIEW";
                }
                case "RESUME_ROOM" -> {
                    boardView(connection, body);
                    var resumed =
                            rooms.resume(
                                    connection.principal(),
                                    connection.id(),
                                    connection.generation(),
                                    request.roomId(),
                                    text(body, "participantId", 96));
                    if (video != null && !connection.id().equals(resumed.previousConnectionId()))
                        video.revoke(resumed.previousConnectionId());
                    response.add("join", JSON.toJsonTree(resumed.join()));
                    type = "ROOM_RESUMED";
                }
                case "LEAVE_ROOM" -> {
                    if (rooms.cancelAdmission(
                            connection.principal(),
                            connection.id(),
                            connection.generation(),
                            request.roomId())) {
                        response.addProperty("ok", true);
                        type = "ROOM_LEFT";
                        break;
                    }
                    rooms.assertMember(connection.id(), request.roomId());
                    rooms.leaveRequested(
                            connection.id(),
                            request.roomId(),
                            request.requestId(),
                            body.has("successorParticipantId")
                                    ? text(body, "successorParticipantId", 96)
                                    : null,
                            body.has("closeRoom") ? bool(body, "closeRoom", false) : null);
                    if (video != null) video.revoke(connection.id());
                    response.addProperty("ok", true);
                    type = "ROOM_LEFT";
                }
                case "SET_MEDIA_STATE" -> {
                    rooms.assertMember(connection.id(), request.roomId());
                    var updated = rooms.setMediaState(connection.id(), bool(body, "mic", false),
                            bool(body, "camera", false), bool(body, "share", false), since);
                    response = JSON.toJsonTree(updated).getAsJsonObject();
                    type = "ROOM_SNAPSHOT";
                }
                case "SET_STICKERS" -> {
                    if (!body.has("allowed")) throw new SignalException("INVALID_REQUEST");
                    var updated = rooms.allowStickers(connection.id(), request.roomId(),
                            text(body, "targetParticipantId", 96), bool(body, "allowed", false), since);
                    response = JSON.toJsonTree(updated).getAsJsonObject();
                    type = "ROOM_SNAPSHOT";
                }
                case "SET_LOCKED" -> {
                    rooms.assertMember(connection.id(), request.roomId());
                    response = JSON.toJsonTree(rooms.setLocked(connection.id(), bool(body, "locked", false), since)).getAsJsonObject();
                    type = "ROOM_SNAPSHOT";
                }
                case "TRANSFER_HOST" -> {
                    rooms.assertMember(connection.id(), request.roomId());
                    rooms.transferHost(connection.id(), text(body, "targetParticipantId", 96));
                    response = JSON.toJsonTree(rooms.updateSince(connection.id(), request.roomId(), since)).getAsJsonObject();
                    type = "ROOM_SNAPSHOT";
                }
                case "STOP_PUBLISH" -> {
                    rooms.assertMember(connection.id(), request.roomId());
                    response = JSON.toJsonTree(rooms.stopPublish(connection.id(),
                            text(body, "targetParticipantId", 96), text(body, "kind", 12), since)).getAsJsonObject();
                    if (video != null)
                        video.stopParticipant(
                                request.roomId(),
                                text(body, "targetParticipantId", 96),
                                text(body, "kind", 12));
                    type = "ROOM_SNAPSHOT";
                }
                case "KICK" -> {
                    rooms.assertMember(connection.id(), request.roomId());
                    rooms.kick(connection.id(), text(body, "targetParticipantId", 96));
                    response = JSON.toJsonTree(rooms.updateSince(connection.id(), request.roomId(), since)).getAsJsonObject();
                    response.addProperty("ok", true);
                    type = "PARTICIPANT_KICKED";
                }
                case "PUBLISH",
                        "UNPUBLISH",
                        "SUBSCRIBE",
                        "UNSUBSCRIBE",
                        "SDP_OFFER",
                        "SDP_ANSWER",
                        "ICE_CANDIDATE" -> {
                    rooms.assertMember(connection.id(), request.roomId());
                    throw new SignalException("MEDIA_NOT_READY");
                }
                default -> throw new SignalException("UNKNOWN_OPERATION");
            }
        } catch (IllegalArgumentException | IllegalStateException invalid) {
            throw new SignalException("INVALID_REQUEST");
        }
        if (java.util.Set.of(
                        "CREATE_ROOM",
                        "SCHEDULE_OPEN",
                        "REOPEN_ROOM",
                        "JOIN_ROOM",
                        "ADMISSION_STATUS",
                        "LEAVE_ROOM",
                        "SET_LOCKED",
                        "TRANSFER_HOST",
                        "KICK")
                .contains(request.type())) catalog.invalidate();
        return connection.message(type, request.requestId(), request.roomId(), null, response);
    }

    @Override
    public java.util.concurrent.CompletionStage<SignalMessage> handleAsync(
            SignalingServer.Connection connection, SignalMessage request) throws Exception {
        if (RECORDING_ACTIONS.contains(request.type())) {
            return CompletableFuture.completedFuture(rooms.withChatMember(connection.id(), request.roomId(), () -> {
                connection.principal();
                var member = rooms.assertMember(connection.id(), request.roomId());
                String target = null;
                if (request.type().equals("RECORDING_PERMISSION")) {
                    if (member.role() != RoomRole.HOST) throw new SignalException("HOST_REQUIRED");
                    target = text(request.body(), "targetParticipantId", 96);
                    // A host can grant immediately after join, before the guest's first sync.
                    String targetConnection = rooms.participantConnection(request.roomId(), target);
                    recordings.apply(request.roomId(), targetConnection, target, false, "RECORDING_SYNC", null, false);
                }
                var out = recordings.apply(request.roomId(), connection.id(), member.participantId(),
                        member.role() == RoomRole.HOST, request.type(), target,
                        bool(request.body(), "allowed", false));
                if (!request.type().equals("RECORDING_SYNC")) push(request.roomId(), null, "RECORDING_CHANGED", out);
                return connection.message("RECORDING_REPLY", request.requestId(), request.roomId(), null, out);
            }));
        }
        if (PeerFileSignals.ACTIONS.contains(request.type()))
            return CompletableFuture.completedFuture(peerFileSignal(connection, request));
        if (INTERACTIONS.contains(request.type()))
            return CompletableFuture.completedFuture(interact(connection, request));
        if (!java.util.Set.of("CHAT_SEND", "CHAT_HISTORY", "CHAT_STATUS").contains(request.type()))
            return SignalingServer.Handler.super.handleAsync(connection, request);
        // Disk reads run outside the membership lock. Recheck membership before returning the result.
        com.google.gson.JsonArray history = null;
        if ("CHAT_HISTORY".equals(request.type())) {
            rooms.assertMember(connection.id(), request.roomId());
            var input = request.body();
            Long before = null;
            if (input.has("beforeId") && !input.get("beforeId").isJsonNull()) {
                var value = input.get("beforeId");
                if (!value.isJsonPrimitive() || !value.getAsJsonPrimitive().isNumber())
                    throw new SignalException("INVALID_REQUEST");
                try { before = value.getAsBigDecimal().longValueExact(); }
                catch (ArithmeticException invalid) { throw new SignalException("INVALID_REQUEST"); }
            }
            int limit = input.has("limit") ? Math.clamp(integer(input, "limit"), 1, 100) : 50;
            history = chat.history(request.roomId(), before, limit);
        }
        var historyPage = history;
        var reply =
                rooms.withChatMember(
                        connection.id(),
                        request.roomId(),
                        () -> {
                            if (connection.isClosed()
                                    || connection.principal() == null
                                    || !connection
                                            .principal()
                                            .expiresAt()
                                            .isAfter(rooms.clock().instant()))
                                throw new SignalException("SESSION_INVALID");
                            var principal = connection.principal();
                            var body = new JsonObject();
                            String type;
                            switch (request.type()) {
                                case "CHAT_HISTORY" -> {
                                    body.add("messages", historyPage);
                                    type = "CHAT_HISTORY_RESULT";
                                }
                                case "CHAT_STATUS" -> {
                                    var value = request.body().get("clientMessageIds");
                                    if (value == null
                                            || !value.isJsonArray()
                                            || value.getAsJsonArray().size() > 8)
                                        throw new SignalException("INVALID_REQUEST");
                                    var ids = value.getAsJsonArray();
                                    for (var id : ids)
                                        if (!id.isJsonPrimitive()
                                                || !id.getAsJsonPrimitive().isString()
                                                || !id.getAsString().matches("[A-Za-z0-9_-]{1,64}"))
                                            throw new SignalException("INVALID_REQUEST");
                                    body.add(
                                            "messages",
                                            chat.status(
                                                    request.roomId(), principal.sessionId(), ids));
                                    type = "CHAT_STATUS_RESULT";
                                }
                                default -> {
                                    String content =
                                            text(request.body(), "content", 4000)
                                                    .replaceAll("[\\p{Cntrl}&&[^\\r\\n\\t]]", "")
                                                    .strip();
                                    if (content.isEmpty() || content.length() > server.admin.AdminPolicy.value(common.admin.Limit.CHAT))
                                        throw new SignalException("INVALID_REQUEST");
                                    String nonce =
                                            request.body().has("clientMessageId")
                                                    ? text(request.body(), "clientMessageId", 64)
                                                    : request.requestId();
                                    if (nonce == null || !nonce.matches("[A-Za-z0-9_-]{1,64}"))
                                        throw new SignalException("INVALID_REQUEST");
                                    body =
                                            chat.send(
                                                    request.roomId(),
                                                    principal.sessionId(),
                                                    nonce,
                                                    content,
                                                    principal.userId(),
                                                    principal.displayName(),
                                                    rooms.clock().instant(),
                                                    () ->
                                                            chatLimits
                                                                    .computeIfAbsent(
                                                                            connection.id(),
                                                                            id ->
                                                                                    new ChatRateLimiter())
                                                                    .tryConsume(),
                                                    message -> {
                                                        if (dispatcher != null)
                                                            for (String target :
                                                                    rooms.roomConnections(
                                                                            request.roomId()))
                                                                dispatcher.sendChat(
                                                                        target,
                                                                        request.roomId(),
                                                                        message);
                                                    });
                                    type = "CHAT_SENT";
                                }
                            }
                            return connection.message(
                                    type, request.requestId(), request.roomId(), null, body);
                        });
        return CompletableFuture.completedFuture(reply);
    }

    private SignalMessage peerFileSignal(SignalingServer.Connection connection, SignalMessage request)
            throws Exception {
        String roomId = request.roomId();
        return rooms.withChatMember(connection.id(), roomId, () -> {
            var principal = connection.principal();
            var now = rooms.clock().instant();
            if (!principal.expiresAt().isAfter(now)) throw new SignalException("SESSION_INVALID");
            var body = request.body();
            var response = switch (request.type()) {
                case "P2P_RTC_BACKUP", "P2P_RTC_BACKUP_FAILED" -> {
                    boolean failed = request.type().equals("P2P_RTC_BACKUP_FAILED");
                    var delivery = rtcFiles.backup(roomId, connection.id(), body, failed);
                    if (signaling == null || !signaling.isConnected(delivery.connection()))
                        throw new SignalException("P2P_FILE_UNAVAILABLE");
                    if (failed) push(roomId, connection.id(), request.type(), delivery.body());
                    else signaling.event(delivery.connection(), request.type(), roomId, null, delivery.body());
                    yield new JsonObject();
                }
                case "P2P_RTC_OFFER", "P2P_RTC_ANSWER" -> {
                    var member = rooms.assertMember(connection.id(), roomId);
                    var delivery = rtcFiles.negotiate(roomId, connection.id(), member.participantId(), body,
                            request.type().equals("P2P_RTC_OFFER"), now, rooms.fleet().iceAllowed());
                    if (signaling == null || !signaling.isConnected(delivery.connection()))
                        throw new SignalException("P2P_FILE_UNAVAILABLE");
                    signaling.event(delivery.connection(), request.type(), roomId, null, delivery.body());
                    yield new JsonObject();
                }
                case "P2P_FILE_SHARE", "P2P_RTC_SHARE" -> {
                    boolean rtc = request.type().equals("P2P_RTC_SHARE");
                    long storedRoom = rooms.currentStoredRoomIdForConnection(connection.id());
                    var publication = (rtc ? rtcFiles : peerFiles).publish(roomId, storedRoom, connection.id(),
                            rtc ? null : connection.remoteAddress(), principal, now, body);
                    if (publication.added()) refreshFileCatalog(roomId);
                    var result = new JsonObject();
                    result.add("file", JSON.toJsonTree(publication.file()));
                    yield result;
                }
                case "P2P_FILE_LIST" -> peerFiles.list(roomId, body);
                case "P2P_RTC_LIST" -> rtcFiles.list(roomId, body);
                case "P2P_FILE_REQUEST" -> peerFiles.request(roomId, now, body,
                        id -> signaling != null && signaling.isConnected(id));
                case "P2P_FILE_UNSHARE", "P2P_RTC_UNSHARE" -> {
                    if ((request.type().equals("P2P_RTC_UNSHARE") ? rtcFiles : peerFiles).unpublish(roomId, connection.id(), body))
                        refreshFileCatalog(roomId);
                    var result = new JsonObject();
                    result.addProperty("ok", true);
                    yield result;
                }
                default -> throw new SignalException("UNKNOWN_OPERATION");
            };
            return connection.message("P2P_FILE_REPLY", request.requestId(), roomId, null, response);
        });
    }

    private void connectionRemoved(String roomId, String connectionId, String retainedId) {
        if (recordings.connectionRemoved(roomId, connectionId, retainedId))
            push(roomId, null, "RECORDING_CHANGED", recordings.snapshot(roomId));
        if (peerFiles.removePeer(roomId, connectionId) | rtcFiles.removePeer(roomId, connectionId))
            try { refreshFileCatalog(roomId); }
            catch (Exception failure) { push(roomId, null, "FILES_RESYNC", new JsonObject()); }
    }

    int chatRoomCount() {
        return chat.roomCount();
    }

    int chatReceiptCount() {
        return chat.receiptCount();
    }

    @Override
    public void disconnected(SignalingServer.Connection connection, String reason) {
        admin.discardUpload(connection.id());
        boardViews.remove(connection.id());
        cursorTimes.remove(connection.id());
        catalog.unsubscribe(connection.id());
        catalog.invalidate();
        chatLimits.remove(connection.id());
        lastReaction.remove(connection.id());
        if (video != null) video.revoke(connection.id());
        if (java.util.Set.of("MAT_KET_NOI", "REQUEST_TIMEOUT").contains(reason))
            rooms.suspend(connection.id());
        else
            rooms.leave(
                    connection.id(),
                    "SERVER_SHUTDOWN".equals(reason) ? "PHONG_DONG" : "MAT_KET_NOI");
    }

    @Override
    public void validated(SignalingServer.Connection connection) {
        if (video != null) video.validated(connection);
    }

    @Override
    public void close() {
        stageTimer.shutdownNow();
        admin.close();
        catalog.close();
        chat.close();
        interactions.close();
        removeChatListener.run();
        removeInteractionListener.run();
        removeConnectionListener.run();
        removePeerFileRoomListener.run();
        rooms.onFileMetadataChanged(room -> {});
        storedFileMetadata.clear();
        fileLoads.clear();
        peerFiles.clear();
        rtcFiles.clear();
        boardViews.clear();
        chatLimits.clear();
    }

    private void updateStages() {
        for (var room : stage.rooms()) {
            try {
                var members = rooms.roomConnections(room);
                if (members.isEmpty()) { stage.remove(room); continue; }
                var snapshot = rooms.getRoom(members.getFirst(), room);
                var before = stage.update(snapshot, null, null, System.nanoTime() / 1_000_000);
                var body = JSON.toJsonTree(before).getAsJsonObject();
                // Deduplication is by content; this map is bounded by the live room set.
                var previous = stageViews.put(room, before);
                if (!before.equals(previous)) push(room, null, "MEETING_STAGE", body);
            } catch (Exception ended) { /* A concurrent leave is checked again at the next tick. */ }
        }
        stageViews.keySet().retainAll(stage.rooms());
    }
    private final java.util.concurrent.ConcurrentHashMap<String, MeetingStage.View> stageViews = new java.util.concurrent.ConcurrentHashMap<>();

    private final java.util.concurrent.ConcurrentMap<String, Long> cursorTimes = new java.util.concurrent.ConcurrentHashMap<>();

    private void boardView(SignalingServer.Connection connection, JsonObject body) throws SignalException {
        if (!body.has("watchBoard")) return;
        var view = new BoardView(integer(body, "boardViewVersion"), bool(body, "watchBoard", true));
        boardViews.compute(connection.id(), (id, previous) -> {
            if (connection.isClosed()) return null;
            return previous == null || previous.version() < view.version() ? view : previous;
        });
    }

    private void push(String roomId, String exceptConnection, String type, JsonObject body) {
        JsonObject notice = null;
        if (java.util.Set.of("WB_STROKE", "WB_UNDONE", "WB_CLEARED").contains(type)
                && body.has("layer") && "screen".equals(body.get("layer").getAsString())) {
            // Desktop shared-screen ink is independent of Flutter/desktop whiteboard subscriptions.
            interactions.stampScreenChange(roomId, body);
            type = "SCREEN_ANNOTATION_" + type.substring(3);
        } else if (java.util.Set.of("WB_STROKE", "WB_TEXT_UPDATED", "WB_UNDONE", "WB_CLEARED").contains(type)) {
            interactions.stampBoardChange(roomId, body);
            notice = new JsonObject();
            notice.add("boardRevision", body.get("boardRevision"));
        }
        var s = signaling;
        if (s == null) return;
        for (String target : rooms.roomConnections(roomId)) {
            if (target.equals(exceptConnection)) continue;
            var view = boardViews.get(target);
            if ("WB_CURSOR".equals(type) && view != null && !view.watching()) continue;
            if (notice != null && view != null && !view.watching())
                s.event(target, "WB_CHANGED", roomId, null, notice);
            else s.event(target, type, roomId, null, body);
        }
    }

    private JsonObject handsBody(SignalingServer.Connection c, String roomId) throws Exception {
        var live = rooms.getRoom(c.id(), roomId).participants().stream()
                .map(common.meeting.ParticipantView::participantId).toList();
        var b = new JsonObject();
        b.add("raised", interactions.hands(roomId, live));
        return b;
    }

    private SignalMessage interact(SignalingServer.Connection connection, SignalMessage request) throws Exception {
        String roomId = request.roomId();
        boolean board = switch (request.type()) {
            case "INTERACTION_SYNC" -> !bool(request.body(), "screenOnly", false)
                    && bool(request.body(), "includeBoard", true);
            case "WB_STROKE", "WB_ERASE", "WB_CLEAR", "WB_UNDO" ->
                    "board".equals(RoomInteractionStore.layer(request.body()));
            case "WB_TEXT_UPDATE" -> true;
            default -> false;
        };
        if (request.type().equals("DOC_SAVE") && request.body().has("text")
                && request.body().get("text").isJsonPrimitive()) {
            String notes = request.body().get("text").getAsString();
            if (notes.length() <= 16000 && notes.contains("](mm:")) {
                rooms.assertMember(connection.id(), roomId);
                var refs = java.util.regex.Pattern.compile("!\\[(25|50|75|100)\\]\\(mm:([0-9]{1,19})\\)").matcher(notes);
                var ids = new java.util.HashSet<String>();
                while (refs.find()) ids.add(refs.group(2));
                if (ids.size() > 16) throw new SignalException("INVALID_REQUEST");
                if (!ids.isEmpty()) {
                    for (boolean retry : new boolean[]{false, true}) {
                        loadStoredFiles(roomId, retry);
                        for (var file : storedFileMetadata.getOrDefault(roomId, java.util.List.of()))
                            if (file.sizeBytes() <= 512 * 1024 && ("image/jpeg".equals(file.mimeType())
                                    || "image/png".equals(file.mimeType()))) ids.remove(Long.toString(file.id()));
                        if (ids.isEmpty()) break;
                    }
                    if (!ids.isEmpty()) throw new SignalException("INVALID_REQUEST");
                }
            }
        }
        if (board) {
            rooms.assertMember(connection.id(), roomId);
            return interactions.withBoard(roomId, () -> interactAuthorized(connection, request));
        }
        return interactAuthorized(connection, request);
    }

    private SignalMessage interactAuthorized(SignalingServer.Connection connection, SignalMessage request) throws Exception {
        String roomId = request.roomId();
        return rooms.withChatMember(connection.id(), roomId, () -> {
            connection.principal(); // phiên còn hợp lệ
            var auth = rooms.assertMember(connection.id(), roomId);
            String me = auth.participantId();
            boolean host = auth.role() == RoomRole.HOST;
            JsonObject body = request.body(), out = new JsonObject();
            try {
                switch (request.type()) {
                    case "STAGE_WATCH", "SPEECH_STATE" -> {
                        Double level = null;
                        if (request.type().equals("SPEECH_STATE")) {
                            var value = body.get("level");
                            if (value == null || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isNumber())
                                throw new SignalException("INVALID_REQUEST");
                            level = value.getAsDouble();
                            if (!Double.isFinite(level) || level < 0 || level > 1) throw new SignalException("INVALID_REQUEST");
                            if (!auth.mediaState().micRequested()) level = 0.0;
                        }
                        var view = stage.update(rooms.getRoom(connection.id(), roomId), me, level,
                                System.nanoTime() / 1_000_000);
                        if (level == null) out = JSON.toJsonTree(view).getAsJsonObject();
                        else out.addProperty("ok", true);
                    }
                    case "GAME_OPEN", "GAME_START", "GAME_CLOSE" -> {
                        if (!host) throw new SignalException("HOST_REQUIRED");
                        games.change(rooms.getRoom(connection.id(), roomId), request.type(), body, System.currentTimeMillis());
                        out = games.snapshot(roomId);
                        push(roomId, connection.id(), "GAME_CHANGED", out);
                    }
                    case "HAND_SET" -> {
                        interactions.hand(roomId, me, bool(body, "raised", false));
                        push(roomId, null, "HAND_CHANGED", handsBody(connection, roomId));
                    }
                    case "HAND_LOWER" -> {
                        if (!host) throw new SignalException("HOST_REQUIRED");
                        interactions.hand(roomId, text(body, "targetParticipantId", 96), false);
                        push(roomId, null, "HAND_CHANGED", handsBody(connection, roomId));
                    }
                    case "REACTION_SEND" -> {
                        String kind = text(body, "kind", 16);
                        if (!RoomInteractionStore.REACTIONS.contains(kind)) throw new SignalException("INVALID_REQUEST");
                        long now = System.nanoTime();
                        Long last = lastReaction.put(connection.id(), now);
                        if (last != null && now - last < 500_000_000L) throw new SignalException("RATE_LIMIT");
                        var e = new JsonObject();
                        e.addProperty("participantId", me);
                        e.addProperty("kind", kind);
                        push(roomId, connection.id(), "REACTION", e);
                    }
                    case "WB_CURSOR" -> {
                        // Transient presence never enters board history or advances its revision.
                        if (!interactions.canDraw(roomId, me, host)) throw new SignalException("WB_FORBIDDEN");
                        long now = System.nanoTime();
                        Long previous = cursorTimes.get(connection.id());
                        if (previous != null && now - previous < 80_000_000L) break;
                        var cursor = new JsonObject();
                        for (String axis : java.util.List.of("x", "y")) {
                            var value = body.get(axis);
                            if (value == null || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isNumber())
                                throw new SignalException("INVALID_REQUEST");
                            double coordinate = value.getAsDouble();
                            if (!Double.isFinite(coordinate) || coordinate < 0 || coordinate > 1)
                                throw new SignalException("INVALID_REQUEST");
                            cursor.addProperty(axis, coordinate);
                        }
                        cursorTimes.put(connection.id(), now);
                        cursor.addProperty("participantId", me);
                        push(roomId, connection.id(), "WB_CURSOR", cursor);
                    }
                    case "WB_STROKE" -> {
                        if (!interactions.canDraw(roomId, me, host)) throw new SignalException("WB_FORBIDDEN");
                        boolean returnChange = bool(body, "returnChange", false);
                        var chunk = interactions.stroke(roomId, me, body);
                        push(roomId, connection.id(), "WB_STROKE", chunk);
                        if (returnChange) {
                            // The author already has the unchanged coordinates for this chunk.
                            for (var field : chunk.entrySet())
                                if (!field.getKey().equals("pts")) out.add(field.getKey(), field.getValue());
                        }
                    }
                    case "WB_TEXT_UPDATE" -> {
                        if (!interactions.canDraw(roomId, me, host)) throw new SignalException("WB_FORBIDDEN");
                        out = interactions.updateText(roomId, me, host, body);
                        push(roomId, connection.id(), "WB_TEXT_UPDATED", out);
                    }
                    case "DOC_GET" -> out = interactions.document(roomId);
                    case "DOC_SAVE" -> {
                        out = interactions.saveDocument(roomId, body);
                        if (out.get("accepted").getAsBoolean()) push(roomId, connection.id(), "DOC_CHANGED", out);
                    }
                    case "WB_ERASE" -> {
                        if (!interactions.canDraw(roomId, me, host)) throw new SignalException("WB_FORBIDDEN");
                        String id = text(body, "id", 36), layer = RoomInteractionStore.layer(body);
                        boolean removed = interactions.erase(roomId, me, host, id, layer);
                        out.addProperty("id", id); out.addProperty("layer", layer);
                        if (removed) push(roomId, connection.id(), "WB_UNDONE", out);
                        else out.addProperty("changed", false);
                    }
                    case "WB_UNDO" -> {
                        if (!interactions.canDraw(roomId, me, host)) throw new SignalException("WB_FORBIDDEN");
                        String layer = RoomInteractionStore.layer(body);
                        String id = interactions.undo(roomId, me, layer);
                        out.addProperty("id", id == null ? "" : id);
                        out.addProperty("layer", layer);
                        if (id != null) {
                            push(roomId, connection.id(), "WB_UNDONE", out);
                        }
                    }
                    case "WB_CLEAR" -> {
                        if (!host) throw new SignalException("HOST_REQUIRED");
                        String layer = RoomInteractionStore.layer(body);
                        interactions.clear(roomId, layer);
                        out.addProperty("layer", layer);
                        push(roomId, connection.id(), "WB_CLEARED", out);
                    }
                    case "WB_PERMISSION" -> {
                        if (!host) throw new SignalException("HOST_REQUIRED");
                        if (body.has("open")) interactions.setOpen(roomId, bool(body, "open", true));
                        if (body.has("targetParticipantId")) {
                            interactions.setEditor(
                                    roomId,
                                    text(body, "targetParticipantId", 96),
                                    bool(body, "allowed", false));
                        }
                        push(roomId, null, "WB_PERMISSION", interactions.permissions(roomId));
                    }
                    case "INTERACTION_SYNC" -> {
                        if (bool(body, "screenOnly", false)) {
                            interactions.screenPage(roomId, body.has("after") ? integer(body, "after") : 0, out);
                            break;
                        }
                        boardView(connection, body);
                        boolean boardOnly = bool(body, "boardOnly", false);
                        interactions.page(roomId, body.has("after") ? integer(body, "after") : 0, out,
                                bool(body, "includeBoard", true));
                        if (!boardOnly) {
                            out.add("recording", recordings.apply(roomId, connection.id(), me, host, "RECORDING_SYNC", null, false));
                            out.add("hands", handsBody(connection, roomId).get("raised"));
                            out.add("game", games.snapshot(roomId));
                            out.add("wb", interactions.permissions(roomId));
                        }
                    }
                    default -> throw new SignalException("UNKNOWN_OPERATION");
                }
            } catch (RuntimeException invalid) { // JSON sai kiểu
                throw new SignalException("INVALID_REQUEST");
            }
            return connection.message("INTERACTION_REPLY", request.requestId(), roomId, null, out);
        });
    }

    private static long positiveId(JsonObject body, String field) throws SignalException {
        try {
            long id = body.getAsJsonPrimitive(field).getAsBigDecimal().longValueExact();
            if (id > 0) return id;
        } catch (RuntimeException invalid) {
            throw new SignalException("INVALID_REQUEST");
        }
        throw new SignalException("INVALID_REQUEST");
    }

    static String text(JsonObject body, String field, int maximum) throws SignalException {
        var value = body.get(field);
        if (value == null
                || !value.isJsonPrimitive()
                || !value.getAsJsonPrimitive().isString()
                || value.getAsString().length() > maximum)
            throw new SignalException("INVALID_REQUEST");
        return value.getAsString();
    }

    static int integer(JsonObject body, String field) throws SignalException {
        var value = body.get(field);
        if (value == null || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isNumber())
            throw new SignalException("INVALID_REQUEST");
        try {
            return value.getAsBigDecimal().intValueExact();
        } catch (ArithmeticException bad) {
            throw new SignalException("INVALID_REQUEST");
        }
    }

    private static boolean bool(JsonObject body, String field, boolean fallback)
            throws SignalException {
        var value = body.get(field);
        if (value == null) return fallback;
        if (!value.isJsonPrimitive() || !value.getAsJsonPrimitive().isBoolean())
            throw new SignalException("INVALID_REQUEST");
        return value.getAsBoolean();
    }
}
