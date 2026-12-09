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
    private final server.media.VideoCoordinator video;
    private final ConnectionProvider connections;
    private final server.meeting.RoomCatalog catalog;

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
    private final Runnable removePeerFileRoomListener;
    private final Runnable removePeerFileConnectionListener;
    private static final java.util.Set<String> INTERACTIONS = java.util.Set.of(
            "HAND_SET", "HAND_LOWER", "REACTION_SEND",
            "WB_STROKE", "WB_UNDO", "WB_ERASE", "WB_CLEAR", "WB_PERMISSION", "WB_TEXT_UPDATE", "DOC_GET", "DOC_SAVE", "INTERACTION_SYNC");
    private final RoomInteractionStore interactions = new RoomInteractionStore();
    private final ConcurrentHashMap<String, Long> lastReaction = new ConcurrentHashMap<>();
    private final Runnable removeInteractionListener;
    private volatile SignalingServer signaling;

    @FunctionalInterface
    public interface ChatDispatcher {
        void sendChat(String connectionId, String roomId, JsonObject body);
    }

    private static final class ChatRateLimiter {
        private final double capacity = 10.0;
        private final double refillRate = 5.0; // 5 per second
        private double tokens = 10.0;
        private long lastNanos = System.nanoTime();

        synchronized boolean tryConsume() {
            long now = System.nanoTime();
            double elapsed = (now - lastNanos) / 1_000_000_000.0;
            lastNanos = now;
            tokens = Math.min(capacity, tokens + elapsed * refillRate);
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

    public MeetingHandler(RoomService rooms, server.media.VideoCoordinator video) {
        this(rooms, video, null, null);
    }

    public MeetingHandler(
            RoomService rooms,
            server.media.VideoCoordinator video,
            ConnectionProvider connections,
            ChatDispatcher dispatcher) {
        this.rooms = rooms;
        this.video = video;
        this.connections = connections != null ? connections : rooms.connectionProvider();
        this.dispatcher = dispatcher;
        this.catalog = new server.meeting.RoomCatalog(this.connections);
        this.removeChatListener = rooms.onLiveRoomClosed(chat::removeRoom);
        this.removeInteractionListener = rooms.onLiveRoomClosed(interactions::removeRoom);
        this.removePeerFileRoomListener = rooms.onLiveRoomClosed(peerFiles::removeRoom);
        this.removePeerFileConnectionListener = rooms.onLiveConnectionRemoved(this::removePeerFiles);
        interactions.startCache();
    }

    public void setDispatcher(ChatDispatcher dispatcher) {
        this.dispatcher = dispatcher;
    }

    public void bindSignaling(SignalingServer signaling) {
        this.signaling = signaling;
        catalog.bind(signaling);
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
                                    focus);
                    type = "ROOM_CATALOG_SNAPSHOT";
                }
                case "ROOM_CATALOG_UNWATCH" -> {
                    catalog.unsubscribe(connection.id());
                    response.addProperty("ok", true);
                    type = "ROOM_CATALOG_UNWATCHED";
                }
                case "VIDEO_PUBLISH",
                        "VIDEO_SUBSCRIBE",
                        "VIDEO_UNSUBSCRIBE",
                        "VIDEO_STOP",
                        "VIDEO_STATE",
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
                    rooms.assertMember(connection.id(), request.roomId());
                    if (video == null) throw new SignalException("MEDIA_NOT_READY");
                    response = video.handle(connection, request);
                    if ("SCREEN_PUBLISH".equals(request.type())) {
                        interactions.clear(request.roomId(), "screen");
                        var reset = new JsonObject(); reset.addProperty("layer", "screen");
                        push(request.roomId(), null, "WB_CLEARED", reset);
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
                case "P2P_FILE_SHARE", "P2P_FILE_LIST", "P2P_FILE_REQUEST", "P2P_FILE_UNSHARE" -> {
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
                                    integer(body, "capacity"),
                                    bool(body, "locked", false));
                    var room = rooms.create(connection.principal(), request.requestId(), params);
                    response.add("room", JSON.toJsonTree(room));
                    type = "ROOM_CREATED";
                }
                case "SCHEDULE_VIEW" -> {
                    response = JSON.toJsonTree(rooms.scheduleView(connection.principal(),
                            body.has("date") ? text(body, "date", 10) : null)).getAsJsonObject();
                    type = "SCHEDULE_VIEW";
                }
                case "SCHEDULE_BOOK" -> {
                    var meeting = rooms.book(connection.principal(), request.requestId(),
                            text(body, "title", 100), text(body, "startsAt", 40),
                            body.has("endsAt") ? text(body, "endsAt", 40) : null);
                    response.add("meeting", JSON.toJsonTree(meeting));
                    type = "SCHEDULE_BOOKED";
                }
                case "SCHEDULE_OPEN" -> {
                    var room = rooms.openSchedule(connection.principal(),
                            text(body, "joinCode", 20), text(body, "pin", 6));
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
                                    text(body, "pin", 6));
                    response.add("preview", JSON.toJsonTree(preview));
                    type = "ROOM_PREVIEW";
                }
                case "JOIN_ROOM" -> {
                    if (request.roomId() == null) throw new SignalException("INVALID_REQUEST");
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
                                    bool(body, "camera", false));
                    response.add("join", JSON.toJsonTree(joined));
                    type = "ROOM_JOINED";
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
                case "SET_LOCKED" -> {
                    rooms.assertMember(connection.id(), request.roomId());
                    response = JSON.toJsonTree(rooms.setLocked(connection.id(), bool(body, "locked", false), since)).getAsJsonObject();
                    type = "ROOM_SNAPSHOT";
                }
                case "TRANSFER_HOST" -> {
                    rooms.assertMember(connection.id(), request.roomId());
                    rooms.transferHost(connection.id(), text(body, "targetParticipantId", 96));
                    response.add("room", JSON.toJsonTree(rooms.getRoom(connection.id(), request.roomId())));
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
                                    if (content.isEmpty() || content.length() > 2000)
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
                case "P2P_FILE_SHARE" -> {
                    long storedRoom = rooms.currentStoredRoomIdForConnection(connection.id());
                    var publication = peerFiles.publish(roomId, storedRoom, connection.id(),
                            connection.remoteAddress(), principal, now, body);
                    if (publication.added()) push(roomId, null, "P2P_FILES_CHANGED", new JsonObject());
                    var result = new JsonObject();
                    result.add("file", JSON.toJsonTree(publication.file()));
                    yield result;
                }
                case "P2P_FILE_LIST" -> peerFiles.list(roomId, body);
                case "P2P_FILE_REQUEST" -> peerFiles.request(roomId, now, body,
                        id -> signaling != null && signaling.isConnected(id));
                case "P2P_FILE_UNSHARE" -> {
                    if (peerFiles.unpublish(roomId, connection.id(), body))
                        push(roomId, null, "P2P_FILES_CHANGED", new JsonObject());
                    var result = new JsonObject();
                    result.addProperty("ok", true);
                    yield result;
                }
                default -> throw new SignalException("UNKNOWN_OPERATION");
            };
            return connection.message("P2P_FILE_REPLY", request.requestId(), roomId, null, response);
        });
    }

    private void removePeerFiles(String roomId, String connectionId) {
        if (peerFiles.removePeer(roomId, connectionId))
            push(roomId, connectionId, "P2P_FILES_CHANGED", new JsonObject());
    }

    int chatRoomCount() {
        return chat.roomCount();
    }

    int chatReceiptCount() {
        return chat.receiptCount();
    }

    @Override
    public void disconnected(SignalingServer.Connection connection, String reason) {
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
        catalog.close();
        chat.close();
        interactions.close();
        removeChatListener.run();
        removeInteractionListener.run();
        removePeerFileConnectionListener.run();
        removePeerFileRoomListener.run();
        peerFiles.clear();
        chatLimits.clear();
    }

    private void push(String roomId, String exceptConnection, String type, JsonObject body) {
        if (java.util.Set.of("WB_STROKE", "WB_TEXT_UPDATED", "WB_UNDONE", "WB_CLEARED").contains(type)
                && !(body.has("layer") && "screen".equals(body.get("layer").getAsString())))
            interactions.stampBoardChange(roomId, body);
        var s = signaling;
        if (s == null) return;
        for (String target : rooms.roomConnections(roomId))
            if (!target.equals(exceptConnection)) s.event(target, type, roomId, null, body);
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
            case "INTERACTION_SYNC" -> bool(request.body(), "includeBoard", true);
            case "WB_STROKE", "WB_ERASE", "WB_CLEAR", "WB_UNDO" ->
                    "board".equals(RoomInteractionStore.layer(request.body()));
            case "WB_TEXT_UPDATE" -> true;
            default -> false;
        };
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
                    case "WB_STROKE" -> {
                        if (!interactions.canDraw(roomId, me, host)) throw new SignalException("WB_FORBIDDEN");
                        push(roomId, connection.id(), "WB_STROKE",
                                interactions.stroke(roomId, me, body));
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
                    }
                    case "WB_UNDO" -> {
                        if (!interactions.canDraw(roomId, me, host)) throw new SignalException("WB_FORBIDDEN");
                        String layer = RoomInteractionStore.layer(body);
                        String id = interactions.undo(roomId, me, layer);
                        out.addProperty("id", id == null ? "" : id);
                        out.addProperty("layer", layer);
                        if (id != null) {
                            var e = new JsonObject();
                            e.addProperty("id", id);
                            e.addProperty("layer", layer);
                            push(roomId, connection.id(), "WB_UNDONE", e);
                        }
                    }
                    case "WB_CLEAR" -> {
                        if (!host) throw new SignalException("HOST_REQUIRED");
                        String layer = RoomInteractionStore.layer(body);
                        interactions.clear(roomId, layer);
                        var e = new JsonObject();
                        e.addProperty("layer", layer);
                        push(roomId, connection.id(), "WB_CLEARED", e);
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
                        boolean boardOnly = bool(body, "boardOnly", false);
                        interactions.page(roomId, body.has("after") ? integer(body, "after") : 0, out,
                                bool(body, "includeBoard", true), !boardOnly);
                        if (!boardOnly) {
                            out.add("hands", handsBody(connection, roomId).get("raised"));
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

    private static String text(JsonObject body, String field, int maximum) throws SignalException {
        var value = body.get(field);
        if (value == null
                || !value.isJsonPrimitive()
                || !value.getAsJsonPrimitive().isString()
                || value.getAsString().length() > maximum)
            throw new SignalException("INVALID_REQUEST");
        return value.getAsString();
    }

    private static int integer(JsonObject body, String field) throws SignalException {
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
