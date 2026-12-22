package server.meeting;

import common.meeting.*;
import common.signaling.SignalMessage;
import com.google.gson.JsonObject;

import server.auth.PasswordHasher;
import server.auth.SessionPrincipal;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/** Single-server room authority. Listener must enqueue events without doing socket I/O. */
public final class RoomService implements AutoCloseable {
    public static final Duration RECONNECT_GRACE = Duration.ofMinutes(2);
    private static final int HISTORY_BACKLOG = 256;
    private final server.admin.ServerFleet fleet = new server.admin.ServerFleet();
    public server.admin.ServerFleet fleet() { return fleet; }
    private static final String CODE_ALPHABET = "23456789ABCDEFGHJKLMNPQRSTUVWXYZ";
    private final Object lock = new Object(), dispatchLock = new Object();
    private final java.util.concurrent.locks.ReentrantReadWriteLock openingLock =
            new java.util.concurrent.locks.ReentrantReadWriteLock(true);
    private int openingRooms;
    private final java.util.concurrent.locks.ReentrantLock historyFlush =
            new java.util.concurrent.locks.ReentrantLock();
    private final java.util.concurrent.atomic.AtomicBoolean historyQueued =
            new java.util.concurrent.atomic.AtomicBoolean();
    private final RoomRepository repository;
    private final Clock clock;
    private final String instanceId, epoch;
    private final byte[] receiptKey;
    private final int admissionRetrySeconds = Math.clamp(server.config.ServerConfig.getInt("signaling.admission.retrySeconds", 5), 5, 30);
    private final Consumer<RoomEvent> listener;
    private final PasswordHasher pins = new PasswordHasher();
    private final SecureRandom random = new SecureRandom();
    private final Map<String, LiveRoom> rooms = new LinkedHashMap<>();
    private LocalDate peakDate;
    private int peakRooms;
    private final Map<String, Member> connections = new LinkedHashMap<>();
    private static final int MAX_ROOM_TABS = 5;
    // Reserve a room slot while the database transaction runs outside the room lock.
    private record Joining(long userId, long sessionId, String roomId) {}
    private final Map<String, Joining> joining = new LinkedHashMap<>();
    private final Map<String, PendingHistory> pendingHistory =
            new java.util.concurrent.ConcurrentHashMap<>();
    private final ArrayDeque<List<RoomEvent>> outbound = new ArrayDeque<>();
    private LegacyRoomService legacy;

    private record PendingTransfer(String roomOpaqueId, long previousHost, long userId) {}

    private final Map<Long, PendingTransfer> pendingTransfers =
            new java.util.concurrent.ConcurrentHashMap<>();
    private volatile java.util.function.LongConsumer closedRoom = id -> {};

    public void onRoomClosed(java.util.function.LongConsumer listener) {
        closedRoom = Objects.requireNonNull(listener);
    }

    private final java.util.concurrent.CopyOnWriteArrayList<Consumer<String>> liveRoomClosed =
            new java.util.concurrent.CopyOnWriteArrayList<>();
    private final java.util.concurrent.CopyOnWriteArrayList<ConnectionListener>
            liveConnectionsRemoved = new java.util.concurrent.CopyOnWriteArrayList<>();

    /** RAM lifecycle, independent of eventual database cleanup. Listener must never do I/O. */
    public Runnable onLiveRoomClosed(Consumer<String> listener) {
        liveRoomClosed.add(Objects.requireNonNull(listener));
        return () -> liveRoomClosed.remove(listener);
    }

    private void chatRoomClosed(String roomId) {
        liveRoomClosed.forEach(listener -> listener.accept(roomId));
    }

    /** Retained ID is unchanged during suspension, new on authenticated resume, null on departure or device replacement. */
    public interface ConnectionListener {
        void removed(String roomId, String connectionId, String retainedId);
    }

    public Runnable onLiveConnectionRemoved(ConnectionListener listener) {
        liveConnectionsRemoved.add(Objects.requireNonNull(listener));
        return () -> liveConnectionsRemoved.remove(listener);
    }

    private void liveConnectionRemoved(String roomId, String connectionId, String retainedId) {
        liveConnectionsRemoved.forEach(listener -> listener.removed(roomId, connectionId, retainedId));
    }

    public void legacyOwner(String instance) {
        if (legacy == null) throw new IllegalStateException("NOT_LEGACY_AUTHORITY");
        legacy.legacyOwner(instance);
    }


    public RoomService() {
        this(server.database.DatabaseConnection::getConnection, Clock.systemUTC());
    }

    public RoomService(server.auth.ConnectionProvider connections, Clock clock) {
        this(
                new RoomRepository(connections),
                clock,
                "legacy",
                new byte[32],
                event -> {});
        legacy = new LegacyRoomService(connections, clock);
    }

    private ScheduledExecutorService cleanup;
    // Distinguish user-chosen schedule PINs from older PINs generated for delivery by email.
    private static final String CUSTOM_PIN = "custom:";
    private ScheduledRoomReminders scheduleReminders;
    private final server.auth.Inbox inbox;
    private final server.auth.Avatars avatars;

    public server.auth.Inbox inbox() { return inbox; }
    public server.auth.Avatars avatars() { return avatars; }
    private boolean started, closed;

    public RoomService(
            RoomRepository repository,
            Clock clock,
            String instanceId,
            byte[] receiptKey,
            Consumer<RoomEvent> listener) {
        this.repository = Objects.requireNonNull(repository);
        inbox = new server.auth.Inbox(repository.connections());
        avatars = new server.auth.Avatars(repository.connections(), clock, inbox);
        this.clock = Objects.requireNonNull(clock);
        if (instanceId == null || !instanceId.matches("[A-Za-z0-9_-]{1,64}"))
            throw new IllegalArgumentException("Invalid instance identifier");
        if (receiptKey == null || receiptKey.length < 32)
            throw new IllegalArgumentException("Receipt key must contain at least 32 bytes");
        this.instanceId = instanceId;
        this.receiptKey = receiptKey.clone();
        this.listener = Objects.requireNonNull(listener);
        this.epoch = opaque("e_");
    }

    /**
     * Preflight never creates tables; reconciliation only touches this instance's marked old rooms.
     */
    public void start() throws SQLException {
        synchronized (lock) {
            if (started || closed)
                throw new IllegalStateException("Room service cannot start twice");
            repository.checkSchema();
            repository.reconcile(instanceId, epoch, clock.instant());
            started = true;
            cleanup =
                    Executors.newSingleThreadScheduledExecutor(
                            Thread.ofPlatform().daemon().name("room-history-cleanup").factory());
            cleanup.scheduleWithFixedDelay(this::maintenanceTick, 5, 5, TimeUnit.SECONDS);
            if (repository.usesRoutines() && repository.scheduleSchemaAvailable()) {
                scheduleReminders =
                        new ScheduledRoomReminders(repository, instanceId, clock, inbox,
                                reminder -> reminderPin(reminder.code(), reminder.pinHash()));
            }
        }
    }

    public String serverEpoch() {
        return epoch;
    }

    public boolean usesRoomRoutines() {
        return repository.usesRoutines();
    }

    private boolean roomBudget() {
        int limit = server.admin.AdminPolicy.value(common.admin.Limit.ROOMS);
        return (limit == 0 || rooms.size() + openingRooms < limit) && pendingHistory.size() < HISTORY_BACKLOG;
    }

    public int roomCount() {
        synchronized (lock) {
            return rooms.size();
        }
    }

    public int onlineParticipants() {
        synchronized (lock) {
            return (int) connections.values().stream().filter(m -> m.reconnectUntil == null)
                    .map(m -> m.principal.userId()).distinct().count();
        }
    }

    public record RoomActivity(int open, int peak, long waiting) {}

    public RoomActivity roomActivity() {
        synchronized (lock) {
            recordRoomPeak();
            long waiting = rooms.values().stream().flatMap(room -> room.waiting.values().stream())
                    .filter(w -> !w.approved && !w.rejected).count();
            return new RoomActivity(rooms.size(), peakRooms, waiting);
        }
    }

    // Called under lock on opening and before removal, including rooms spanning midnight.
    private void recordRoomPeak() {
        var today = LocalDate.ofInstant(clock.instant(), java.time.ZoneId.of("Asia/Ho_Chi_Minh"));
        peakRooms = today.equals(peakDate) ? Math.max(peakRooms, rooms.size()) : rooms.size();
        peakDate = today;
    }

    private RoomSnapshot registerRoom(RoomRepository.StoredRoom stored) {
        var live = rooms.computeIfAbsent(stored.roomId(), ignored -> new LiveRoom(stored, clock.instant()));
        recordRoomPeak();
        return snapshot(live);
    }

    private static void requireAdmission() {
        if (server.admin.AdminPolicy.maintenance()) throw new RoomException("MAINTENANCE");
    }

    public int participantCount() {
        synchronized (lock) {
            return connections.size();
        }
    }

    static common.meeting.RoomType type(String name) {
        try {
            return common.meeting.RoomType.fromCode(name);
        } catch (IllegalArgumentException ex) {
            throw new RoomException("INVALID_ROOM");
        }
    }

    public RoomSnapshot create(
            SessionPrincipal principal, String requestId, CreateRoomParams params)
            throws SQLException {
        checkPrincipal(principal);
        requestId(requestId);
        requireAdmission();
        Objects.requireNonNull(params);
        var type = type(params.roomType());
        if (type == RoomType.PERSONAL && params.capacity() != 0 && params.capacity() != 2)
            throw new RoomException("INVALID_ROOM");
        String name = params.name() == null ? "" : params.name().strip();
        if (name.isEmpty() || name.length() > 100) throw new RoomException("INVALID_ROOM");
        validatePin(params.pin());
        repository.validateJoinSession(principal, clock.instant());
        byte[] hash =
                fingerprint("CREATE_ROOM", name, params.pin(), params.locked(), type.name());
        String pinHash = emptyPin(params.pin()) ? null : pins.hash(params.pin());
        openingLock.readLock().lock();
        boolean reserved = false;
        try (var opening = fleet.opening()) {
            final boolean roomBudget;
            synchronized (lock) {
                available();
                roomBudget = roomBudget();
                if (roomBudget) {
                    openingRooms++;
                    reserved = true;
                }
            }
            // A retry can return a committed receipt even when the fleet now refuses new rooms.
            RoomException denied = null;
            String sfu = null;
            try {
                sfu = opening.choose(type);
            } catch (RoomException unavailable) {
                denied = unavailable;
            }
            RoomRepository.CreateResult result = null;
            for (int attempt = 0; attempt < 8; attempt++) {
                try {
                    String joinCode = code();
                    result =
                            repository.create(
                                    principal,
                                    requestId,
                                    hash,
                                    instanceId,
                                    epoch,
                                    opaque("r_"),
                                    joinCode,
                                    name,
                                    protectPin(joinCode, params.pin(), pinHash),
                                    sfu,
                                    params.locked(), type,
                                    roomBudget && denied == null,
                                    clock.instant(), params.roomType());
                    break;
                } catch (RoomException failure) {
                    if (denied != null && failure.code().equals("SERVER_CAPACITY")) throw denied;
                    throw failure;
                } catch (SQLException failure) {
                    if (!("23505".equals(failure.getSQLState()) || failure.getErrorCode() == 1062)
                            || attempt == 7) throw failure;
                }
            }
            var stored = Objects.requireNonNull(result).room();
            if (result.replay()) repository.restoreRoute(stored, opening);
            synchronized (lock) {
                if (stored == null) throw new RoomException("REQUEST_ALREADY_ENDED");
                if (stored.status() == RoomStatus.CLOSED || !epoch.equals(stored.epoch()))
                    return snapshot(new LiveRoom(stored, clock.instant()));
                opening.commit(stored.roomId());
                return registerRoom(stored);
            }
        } finally {
            synchronized (lock) {
                if (reserved) openingRooms--;
            }
            openingLock.readLock().unlock();
        }
    }


    public ScheduledMeeting.Board scheduleView(SessionPrincipal principal, String date)
            throws SQLException {
        checkPrincipal(principal);
        requireScheduleSchema();
        Instant now = clock.instant();
        LocalDate earliest = ScheduleTimes.earliestDate(now);
        LocalDate selected = earliest;
        if (date != null) {
            try {
                LocalDate requested = LocalDate.parse(date);
                if (requested.isAfter(earliest)) selected = requested;
            } catch (DateTimeParseException invalid) {
                throw new RoomException("INVALID_REQUEST");
            }
        }
        return new ScheduledMeeting.Board(
                ScheduleTimes.slots(selected, now).stream().map(Instant::toString).toList(),
                repository.schedules(principal.userId(), instanceId, now),
                selected.toString(), earliest.toString(), (int) ScheduleTimes.openWindow().toMinutes());
    }

    public ScheduledMeeting book(
            SessionPrincipal principal, String requestId, String title, String startsAt, boolean requirePin, String roomType)
            throws SQLException {
        checkPrincipal(principal);
        requireScheduleSchema();
        requestId(requestId);
        var type = type(roomType);
        if (title == null || title.isBlank() || title.strip().length() > 100)
            throw new RoomException("INVALID_ROOM");
        if (startsAt == null) throw new RoomException("SCHEDULE_SLOT_UNAVAILABLE");
        Instant start;
        try {
            start = Instant.parse(startsAt);
        } catch (java.time.format.DateTimeParseException failure) {
            throw new RoomException("SCHEDULE_SLOT_UNAVAILABLE");
        }
        requireAdmission();
        for (int attempt = 0; ; attempt++) {
            String joinCode = code();
            try {
                var booked = repository.reserve(principal, requestId, instanceId, opaque("r_"), joinCode,
                        title.strip(), requirePin ? generatedPinHash(joinCode) : null, start, clock.instant(),
                        storedHash -> requirePin == (storedHash != null) && (storedHash == null || !storedHash.startsWith(CUSTOM_PIN)), type, roomType);
                inbox.notify(principal.userId(), "BOOKING", "Đã đặt lịch “" + booked.title()
                        + "” · " + booked.joinCode() + " · "
                        + java.time.format.DateTimeFormatter.ofPattern("HH:mm dd/MM/yyyy")
                                .withZone(java.time.ZoneId.of("Asia/Ho_Chi_Minh")).format(start),
                        "booking-" + booked.joinCode() + "-" + start.toEpochMilli());
                return booked;
            } catch (SQLException failure) {
                if (attempt == 7 || failure.getErrorCode() != 1062) throw failure;
            }
        }
    }

    public void changeSchedule(SessionPrincipal principal, String code, String title,
                               String startsAt, boolean cancel, String roomType) throws SQLException {
        checkPrincipal(principal);
        requireScheduleSchema();
        String normalized = roomIdentifier(code);
        if (cancel) {
            repository.changeSchedule(principal, instanceId, normalized, null, null, clock.instant(), true, null);
            return;
        }
        if (title == null || title.isBlank() || title.strip().length() > 100) throw new RoomException("INVALID_ROOM");
        try {
            Instant start = Instant.parse(startsAt);
            repository.changeSchedule(principal, instanceId, normalized, title.strip(), start,
                    clock.instant(), false, RoomTypes.validate(roomType));
        } catch (DateTimeParseException e) {
            throw new RoomException("SCHEDULE_SLOT_UNAVAILABLE");
        }
    }

    public RoomSnapshot openSchedule(SessionPrincipal principal, String joinCode, String suppliedPin)
            throws SQLException {
        checkPrincipal(principal);
        requireScheduleSchema();
        requireAdmission();
        String normalized = roomIdentifier(joinCode);
        openingLock.readLock().lock();
        boolean reserved = false;
        try (var opening = fleet.opening()) {
            synchronized (lock) {
                available();
                reserved = roomBudget();
                if (reserved) openingRooms++;
            }
            var room = repository.activateSchedule(
                    principal, instanceId, epoch, normalized,
                    hash -> matchesPin(suppliedPin, hash), reserved, opening, clock.instant());
            synchronized (lock) {
                opening.commit(room.roomId());
                return registerRoom(room);
            }
        } finally {
            synchronized (lock) {
                if (reserved) openingRooms--;
            }
            openingLock.readLock().unlock();
        }
    }

    private void requireScheduleSchema() {
        if (scheduleReminders == null) throw new RoomException("SCHEDULE_SCHEMA_REQUIRED");
    }

    String generatedPinHash(String code) {
        return pins.hash(scheduledPin(code));
    }

    String reminderPin(String code, String stored) {
        try {
            String pin = readRoomPin(code, stored);
            return pin.isEmpty() ? "" : "\nPIN phòng: " + pin;
        } catch (RoomException unavailable) {
            return "\nKhông thể đọc PIN. Hãy kiểm tra chi tiết lịch hẹn.";
        }
    }

    private String scheduledPin(String joinCode) {
        byte[] value = fingerprint("SCHEDULE_PIN", joinCode);
        int number = Math.floorMod(java.nio.ByteBuffer.wrap(value).getInt(), 1_000_000);
        return String.format(java.util.Locale.ROOT, "%06d", number);
    }

    public RoomPreview lookup(SessionPrincipal principal, String joinCode, String pin)
            throws SQLException {
        return lookup(principal, joinCode, pin, null);
    }

    public RoomPreview lookup(SessionPrincipal principal, String joinCode, String pin, String invitation)
            throws SQLException {
        checkPrincipal(principal);
        RoomRepository.StoredRoom stored = find(joinCode);
        if (invitation == null) verifyPin(principal, stored, pin);
        synchronized (lock) {
            available();
            LiveRoom room = requireRoom(stored.roomId());
            checkInvitation(room, principal, invitation);
            return new RoomPreview(
                    room.stored.roomId(),
                    room.stored.joinCode(),
                    room.stored.name(),
                    room.stored.status(),
                    room.stored.locked(),
                    room.stored.capacity(),
                    room.members.size(), room.stored.roomType());
        }
    }

    public RoomSnapshot reopen(SessionPrincipal principal, String requestId, String joinCode)
            throws SQLException {
        checkPrincipal(principal);
        requestId(requestId);
        requireAdmission();
        String identifier = roomIdentifier(joinCode);
        repository.validateJoinSession(principal, clock.instant());
        byte[] hash = fingerprint("REOPEN_ROOM", identifier);
        openingLock.readLock().lock();
        boolean reserved = false;
        try (var opening = fleet.opening()) {
            final boolean roomBudget;
            synchronized (lock) {
                available();
                roomBudget = roomBudget();
                if (roomBudget) {
                    openingRooms++;
                    reserved = true;
                }
            }
            RoomRepository.CreateResult result =
                    repository.reopen(
                            principal,
                            requestId,
                            hash,
                            instanceId,
                            epoch,
                            opaque("r_"),
                            identifier,
                            opening,
                            roomBudget,
                            id -> !pendingHistory.containsKey("room:" + id),
                            clock.instant());
            if (result.replay()) repository.restoreRoute(result.room(), opening);
            synchronized (lock) {
                RoomRepository.StoredRoom stored = result.room();
                opening.commit(stored.roomId());
                return registerRoom(stored);
            }
        } finally {
            synchronized (lock) {
                if (reserved) openingRooms--;
            }
            openingLock.readLock().unlock();
        }
    }

    public RoomJoinReply join(
            SessionPrincipal principal,
            String connectionId,
            long generation,
            String requestId,
            String joinCode,
            String pin,
            boolean mic,
            boolean camera)
            throws SQLException {
        return join(
                principal, connectionId, generation, requestId, null, joinCode, pin, mic, camera);
    }

    public RoomJoinReply join(
            SessionPrincipal principal,
            String connectionId,
            long generation,
            String requestId,
            String expectedRoomId,
            String joinCode,
            String pin,
            boolean mic,
            boolean camera)
            throws SQLException {
        return join(principal, connectionId, generation, requestId, expectedRoomId, joinCode, pin, mic, camera, null);
    }

    public RoomJoinReply join(SessionPrincipal principal, String connectionId, long generation,
            String requestId, String expectedRoomId, String joinCode, String pin, boolean mic,
            boolean camera, String invitation) throws SQLException {
        checkPrincipal(principal);
        requestId(requestId);
        connectionId(connectionId);
        if (generation < 1) throw new RoomException("INVALID_GENERATION");
        RoomRepository.StoredRoom stored = find(joinCode);
        if (invitation == null) verifyPin(principal, stored, pin);
        repository.validateJoinSession(principal, clock.instant());
        byte[] hash =
                invitation == null
                        ? fingerprint("JOIN_ROOM", stored.roomId(), stored.joinCode(), pin, mic, camera)
                        : fingerprint("JOIN_ROOM", stored.roomId(), stored.joinCode(), invitation, mic, camera);
        RoomJoinReply reply;
        try {
            synchronized (lock) {
                available();
                eventBudget();
                if (expectedRoomId != null && !expectedRoomId.equals(stored.roomId()))
                    throw new RoomException("STALE_ROOM");
                Member current = connections.get(connectionId);
                if (current != null
                        && (!current.roomId.equals(stored.roomId())
                                || current.generation != generation
                                || current.principal.sessionId() != principal.sessionId()))
                    throw new RoomException("ALREADY_IN_ROOM");
                LiveRoom room = requireRoom(stored.roomId());
                checkInvitation(room, principal, invitation);
                pruneWaiting(room);
                Member replaced =
                        current == null
                                ? replaceableMember(principal, connectionId, stored.roomId())
                                : null;
                if (current == null && replaced == null) fleet.requireJoin(room.stored.roomId());
                if (current == null
                        && replaced == null
                        && invitation == null && room.approval
                        && room.stored.hostId() != principal.userId()) {
                    if (room.stored.status() == RoomStatus.READY)
                        throw new RoomException("ROOM_NOT_STARTED");
                    if (room.stored.locked()) throw new RoomException("ROOM_LOCKED");
                    if (room.stored.roomType() == RoomType.PERSONAL && room.members.size() >= 2)
                        throw new RoomException("ROOM_FULL");
                    Waiting waiting = room.waiting.get(principal.userId());
                    if (waiting == null
                            || !waiting.principal.tokenHash().equals(principal.tokenHash())) {
                        if (waiting == null && room.waiting.size() >= 20)
                            throw new RoomException("QUEUE_FULL");
                        if (waiting != null)
                            enqueue(
                                    List.of(
                                            new RoomEvent(
                                                    waiting.connectionId,
                                                    "ROOM_LEFT",
                                                    room.stored.roomId(),
                                                    room.revision,
                                                    Map.of("reason", "DEVICE_REPLACED"))));
                        waiting =
                                new Waiting(
                                        principal,
                                        connectionId,
                                        generation,
                                        requestId,
                                        hash,
                                        mic,
                                        camera,
                                        clock.instant());
                        room.waiting.put(principal.userId(), waiting);
                        admissionChanged(room);
                    }
                    if (waiting.rejected) {
                        room.waiting.remove(principal.userId());
                        throw new RoomException("ADMISSION_REJECTED");
                    }
                    if (!waiting.approved) throw new RoomException("APPROVAL_PENDING");
                }
            }
            reply =
                    admit(
                            stored.roomId(),
                            principal,
                            connectionId,
                            generation,
                            requestId,
                            hash,
                            mic,
                            camera, invitation);
            return reply;
        } finally {
            drainEvents();
        }
    }

    private void pushAdmissionDecision(LiveRoom room, Waiting waiting) {
        waiting.decisionSent = clock.instant();
        enqueue(List.of(new RoomEvent(waiting.connectionId, "ADMISSION_DECISION", room.stored.roomId(),
                room.revision, Map.of("decisionId", waiting.decisionId,
                        "approved", waiting.approved))));
    }

    public void acknowledgeAdmission(SessionPrincipal principal, String roomId, String decisionId) {
        synchronized (lock) {
            checkPrincipal(principal);
            Waiting waiting = requireRoom(roomId).waiting.get(principal.userId());
            if (waiting != null && waiting.principal.tokenHash().equals(principal.tokenHash())
                    && Objects.equals(waiting.decisionId, decisionId)) waiting.decisionAcknowledged = true;
        }
    }

    /** Only the connection/session whose PIN was already validated may poll this admission. */
    public RoomJoinReply admissionStatus(
            SessionPrincipal principal, String connectionId, long generation, String roomId)
            throws SQLException {
        checkPrincipal(principal);
        RoomJoinReply reply;
        Waiting approved;
        synchronized (lock) {
            available();
            eventBudget();
            LiveRoom room = requireRoom(roomId);
            pruneWaiting(room);
            Member admitted = connections.get(connectionId);
            if (admitted != null
                    && admitted.roomId.equals(roomId)
                    && admitted.generation == generation
                    && admitted.principal.sessionId() == principal.sessionId()
                    && admitted.principal.tokenHash().equals(principal.tokenHash()))
                return new RoomJoinReply(admitted.participantId, snapshot(room));
            if (admitted != null) throw new RoomException("ALREADY_IN_ROOM");
            Waiting waiting = room.waiting.get(principal.userId());
            if (waiting == null) throw new RoomException("ADMISSION_EXPIRED");
            if (waiting.principal.sessionId() != principal.sessionId()
                    || !waiting.principal.tokenHash().equals(principal.tokenHash()))
                throw new RoomException("ADMISSION_FORBIDDEN");
            requireFreeTransport(principal, connectionId, roomId);
            if (waiting.connectionId.equals(connectionId)
                    ? waiting.generation != generation
                    : generation <= waiting.generation)
                throw new RoomException("STALE_CONNECTION");
            waiting.connectionId = connectionId;
            waiting.generation = generation;
            if (waiting.rejected) {
                room.waiting.remove(principal.userId());
                throw new RoomException("ADMISSION_REJECTED");
            }
            if (room.stored.locked() || room.approval && !waiting.approved)
                throw new RoomException("APPROVAL_PENDING");
            approved = waiting;
        }
        reply =
                admit(
                        roomId,
                        principal,
                        connectionId,
                        generation,
                        approved.requestId,
                        approved.hash,
                        approved.mic,
                        approved.camera, null);
        drainEvents();
        return reply;
    }

    private RoomJoinReply admit(
            String roomId,
            SessionPrincipal principal,
            String connectionId,
            long generation,
            String requestId,
            byte[] hash,
            boolean mic,
            boolean camera, String invitation)
            throws SQLException {
        final LiveRoom room;
        final RoomRepository.StoredRoom stored;
        final Member replaced;
        synchronized (lock) {
            available();
            room = requireRoom(roomId);
            checkInvitation(room, principal, invitation);
            stored = room.stored;
            if (room.exit != null) throw new RoomException("SERVER_BUSY");
            if (!connections.containsKey(connectionId)) requireAdmission();
            Member current = connections.get(connectionId);
            if (current != null && (!current.roomId.equals(roomId) || current.generation != generation
                    || current.principal.sessionId() != principal.sessionId()))
                throw new RoomException("ALREADY_IN_ROOM");
            if (pendingHistory.size() >= HISTORY_BACKLOG
                    && connections.get(connectionId) == null)
                throw new RoomException("HISTORY_UNAVAILABLE");
            replaced = replaceableMember(principal, connectionId, roomId);
            if (replaced == null && connections.get(connectionId) == null) fleet.requireJoin(roomId);
            joining.put(connectionId, new Joining(principal.userId(), principal.sessionId(), roomId));
        }
        RoomRepository.JoinResult result = null;
        boolean installed = false;
        try {
            result =
                    replaced == null
                            ? repository.join(
                                    principal,
                                    requestId,
                                    hash,
                                    stored.id(),
                                    stored.roomId(),
                                    opaque("p_"),
                                    instanceId,
                                    epoch,
                                    clock.instant(), stored.roomType())
                            : repository.replaceDevice(
                                    principal,
                                    requestId,
                                    hash,
                                    stored.id(),
                                    stored.roomId(),
                                    replaced.membershipId,
                                    replaced.participantId,
                                    instanceId,
                                    epoch,
                                    clock.instant());
            synchronized (lock) {
                if (closed || rooms.get(roomId) != room || room.exit != null)
                    throw new RoomException("REQUEST_ALREADY_ENDED");
                Member current = connections.get(connectionId);
                if (!result.active() || result.room().status() == RoomStatus.CLOSED)
                    throw new RoomException("REQUEST_ALREADY_ENDED");
                if (replaced != null) {
                    if (connections.get(replaced.connectionId) != replaced
                            || room.members.get(replaced.participantId) != replaced
                            || current != null) throw new RoomException("REQUEST_ALREADY_ENDED");
                    Member replacement =
                            new Member(
                                    connectionId,
                                    generation,
                                    principal,
                                    roomId,
                                    replaced.membershipId,
                                    replaced.participantId,
                                    replaced.role,
                                    new MediaState(mic, camera, false, false, false, false));
                    connections.remove(replaced.connectionId);
                    room.members.put(replacement.participantId, replacement);
                    disconnectPersonal(room, replaced);
                    connections.put(connectionId, replacement);
                    liveConnectionRemoved(roomId, replaced.connectionId, null);
                    if (room.waiting.remove(principal.userId()) != null) admissionChanged(room);
                    room.revision++;
                    installed = true;
                    enqueue(
                            List.of(
                                    event(
                                            replaced,
                                            "ROOM_LEFT",
                                            room,
                                            Map.of("reason", "DEVICE_REPLACED"))));
                    broadcast(
                            room,
                            "PARTICIPANT_STATE",
                            Map.of(
                                    "participantId",
                                    replacement.participantId,
                                    "mediaState",
                                    replacement.media));
                    return new RoomJoinReply(replacement.participantId, snapshot(room));
                }
                if (result.replay()) {
                    if (current == null || !current.participantId.equals(result.participantId()))
                        throw new RoomException("ALREADY_JOINED");
                    return new RoomJoinReply(current.participantId, snapshot(room));
                } else {
                    Member member =
                            new Member(
                                    connectionId,
                                    generation,
                                    principal,
                                    stored.roomId(),
                                    result.membershipId(),
                                    result.participantId(),
                                    result.room().hostId() == principal.userId()
                                            ? RoomRole.HOST
                                            : RoomRole.MEMBER,
                                    new MediaState(mic, camera, false, false, false, false));
                    List<RoomEvent> events = new ArrayList<>();
                    if (room.stored.status() == RoomStatus.READY)
                        room.stored = room.stored.withStatus(RoomStatus.ACTIVE);
                    room.revision++;
                    room.members.put(member.participantId, member);
                    connections.put(connectionId, member);
                    if (room.waiting.remove(principal.userId()) != null) admissionChanged(room);
                    installed = true;
                    for (Member other : room.members.values())
                        if (other != member)
                            events.add(
                                    event(
                                            other,
                                            "PARTICIPANT_JOINED",
                                            room,
                                            Map.of("participantId", member.participantId)));
                    enqueue(events);
                    return new RoomJoinReply(member.participantId, snapshot(room));
                }
            }
        } finally {
            synchronized (lock) {
                joining.remove(connectionId);
            }
            if (replaced == null && result != null && !result.replay() && !installed) {
                persist(
                        new PendingHistory(
                                false,
                                result.membershipId(),
                                null,
                                clock.instant(),
                                "MAT_KET_NOI"));
                flushHistory();
            }
        }
    }

    private Member replaceableMember(
            SessionPrincipal principal, String connectionId, String roomId) {
        // An approved request may be both waiting and joining during the same transaction.
        var otherRooms = new java.util.HashSet<String>();
        Member replacement = null;
        if (joining.containsKey(connectionId)) throw new RoomException("SERVER_BUSY");
        for (Joining reservation : joining.values()) {
            if (reservation.userId() != principal.userId()) continue;
            if (reservation.roomId().equals(roomId) || reservation.sessionId() != principal.sessionId())
                throw new RoomException("SERVER_BUSY");
            otherRooms.add(reservation.roomId());
        }
        for (LiveRoom other : rooms.values()) {
            if (!other.waiting.containsKey(principal.userId())) continue;
            pruneWaiting(other);
            Waiting pending = other.waiting.get(principal.userId());
            if (pending == null) continue;
            if (principal.sessionId() < pending.principal.sessionId())
                throw new RoomException("DEVICE_REPLACED");
            if (other.stored.roomId().equals(roomId)) {
                if (pending.principal.sessionId() == principal.sessionId()
                        && !pending.connectionId.equals(connectionId)) throw new RoomException("ALREADY_IN_ROOM");
                continue;
            }
            if (pending.connectionId.equals(connectionId)
                    || pending.principal.sessionId() != principal.sessionId())
                throw new RoomException("ALREADY_IN_ROOM");
            if (!pending.rejected) otherRooms.add(other.stored.roomId());
        }
        for (Member existing : connections.values()) {
            if (existing.principal.userId() != principal.userId()
                    || existing.connectionId.equals(connectionId)) continue;
            if (principal.sessionId() < existing.principal.sessionId())
                throw new RoomException("DEVICE_REPLACED");
            if (!existing.roomId.equals(roomId)) {
                if (principal.sessionId() != existing.principal.sessionId())
                    throw new RoomException("ALREADY_IN_ROOM");
                otherRooms.add(existing.roomId);
                continue;
            }
            if (principal.sessionId() == existing.principal.sessionId())
                throw new RoomException("ALREADY_JOINED");
            replacement = existing;
        }
        if (otherRooms.size() >= MAX_ROOM_TABS) throw new RoomException("ROOM_TAB_LIMIT");
        return replacement;
    }

    // Recovery may move a tab to a fresh transport, never onto a sibling's pending request.
    private void requireFreeTransport(SessionPrincipal principal, String connectionId, String roomId) {
        if (joining.containsKey(connectionId)) throw new RoomException("SERVER_BUSY");
        for (LiveRoom other : rooms.values()) {
            if (roomId.equals(other.stored.roomId())) continue;
            Waiting pending = other.waiting.get(principal.userId());
            if (pending != null && pending.connectionId.equals(connectionId))
                throw new RoomException("ALREADY_IN_ROOM");
        }
    }

    /** Cancel only the waiting request owned by this authenticated transport. */
    public boolean cancelAdmission(
            SessionPrincipal principal, String connectionId, long generation, String roomId) {
        checkPrincipal(principal);
        synchronized (lock) {
            LiveRoom room = rooms.get(roomId);
            if (room == null) return false;
            Waiting waiting = room.waiting.get(principal.userId());
            if (waiting == null
                    || !waiting.connectionId.equals(connectionId)
                    || waiting.generation != generation
                    || waiting.principal.sessionId() != principal.sessionId()
                    || !waiting.principal.tokenHash().equals(principal.tokenHash())) return false;
            room.waiting.remove(principal.userId());
            admissionChanged(room);
        }
        drainEvents();
        return true;
    }

    /** File requests must belong to the device which currently owns the admitted account. */
    public boolean isCurrentRoomSession(long roomDatabaseId, long userId, String tokenHash) {
        if (legacy != null) return legacy.isCurrentRoomSession(roomDatabaseId, userId, tokenHash);
        synchronized (lock) {
            if (!started || closed) return false;
            for (Member member : connections.values()) {
                LiveRoom room = rooms.get(member.roomId);
                if (room != null
                        && room.stored.id() == roomDatabaseId
                        && member.principal.userId() == userId
                        && member.principal.tokenHash().equals(tokenHash)
                        && member.reconnectUntil == null
                        && member.principal.expiresAt().isAfter(clock.instant())) return true;
            }
            return false;
        }
    }

    /** Shared server-file metadata changed; both JavaFX and WSS clients refresh their file list. */
    @FunctionalInterface public interface FileListing {
        java.util.List<common.filetransfer.FileMetadata> list(long userId, long roomId) throws Exception;
    }
    private volatile FileListing fileListing = (user, room) -> List.of();
    private volatile java.util.function.Consumer<String> fileChanges = room -> {};
    public void fileListing(FileListing listing) { fileListing = Objects.requireNonNull(listing); }
    public void onFileMetadataChanged(java.util.function.Consumer<String> listener) { fileChanges = listener; }
    public java.util.List<common.filetransfer.FileMetadata> listFileMetadata(String connectionId) throws Exception {
        Member member;
        long roomId;
        synchronized (lock) { member = member(connectionId); roomId = requireRoom(member.roomId).stored.id(); }
        return fileListing.list(member.principal.userId(), roomId);
    }
    public void filesChanged(long roomDatabaseId) {
        List<String> affected;
        synchronized (lock) {
            affected = rooms.values().stream().filter(room -> room.stored.id() == roomDatabaseId)
                    .map(room -> room.stored.roomId()).toList();
        }
        affected.forEach(fileChanges);
    }

    private void pruneWaiting(LiveRoom room) {
        Instant now = clock.instant();
        if (room.waiting
                .values()
                .removeIf(
                        waiting ->
                                !(waiting.decisionExpiresAt == null
                                                        ? waiting.expiresAt
                                                        : waiting.decisionExpiresAt)
                                                .isAfter(now)
                                        || !waiting.principal.expiresAt().isAfter(now))) admissionChanged(room);
    }

    public RoomSnapshot getRoom(String connectionId, String roomId) {
        synchronized (lock) {
            available();
            Member member = member(connectionId);
            sameRoom(member, roomId);
            return snapshot(requireRoom(roomId));
        }
    }

    public MemberAuthorization assertMember(String connectionId, String roomId) {
        synchronized (lock) {
            available();
            Member member = member(connectionId);
            sameRoom(member, roomId);
            return new MemberAuthorization(
                    member.roomId,
                    member.participantId,
                    member.generation,
                    member.role,
                    member.media, requireRoom(roomId).stored.roomType());
        }
    }

    /**
     * Short in-memory chat operation serialized with membership changes and room removal. No I/O.
     */
    public <T> T withChatMember(
            String connectionId, String roomId, java.util.concurrent.Callable<T> operation)
            throws Exception {
        synchronized (lock) {
            // Pending persistence/host transfers fence DB operations, not already admitted RAM
            // chat.
            if (!started || closed) throw new RoomException("SERVICE_UNAVAILABLE");
            Member participant = member(connectionId);
            sameRoom(participant, roomId);
            return operation.call();
        }
    }

    /** Includes a reserved seat so its permissions can be revoked during recovery. */
    public String participantConnection(String roomId, String participantId) {
        synchronized (lock) {
            var target = requireRoom(roomId).members.get(participantId);
            if (target == null) throw new RoomException("PARTICIPANT_NOT_FOUND");
            return target.connectionId;
        }
    }

    public List<String> roomConnections(String roomId) {
        synchronized (lock) {
            // Reading live recipients must not depend on pending database history/host writes.
            if (!started || closed) throw new RoomException("SERVICE_UNAVAILABLE");
            LiveRoom room = requireRoom(roomId);
            return room.members.values().stream().map(m -> m.connectionId).toList();
        }
    }

    public long storedRoomId(String roomId) {
        synchronized (lock) {
            available();
            return requireRoom(roomId).stored.id();
        }
    }

    public String participantId(String connectionId) {
        synchronized (lock) {
            Member member = connections.get(connectionId);
            return member != null ? member.participantId : null;
        }
    }

    public Long currentStoredRoomIdForConnection(String connectionId) {
        synchronized (lock) {
            Member member = connections.get(connectionId);
            if (member == null) return null;
            LiveRoom room = rooms.get(member.roomId);
            return room != null ? room.stored.id() : null;
        }
    }

    public String currentRoomIdForConnection(String connectionId) {
        synchronized (lock) {
            Member member = connections.get(connectionId);
            return member != null ? member.roomId : null;
        }
    }

    public Clock clock() {
        return clock;
    }

    private volatile java.util.function.BiPredicate<Long, Long> previewAccess = (viewer, target) -> false;

    public void setPreviewAccess(java.util.function.BiPredicate<Long, Long> access) {
        previewAccess = access;
    }

    public boolean avatarVisible(long viewer, long target) {
        if (previewAccess.test(viewer, target)) return true;
        synchronized (lock) {
            for (Member actor : connections.values()) {
                if (actor.principal.userId() != viewer) continue;
                LiveRoom room = rooms.get(actor.roomId);
                if (room == null) continue;
                if (actor.role == RoomRole.HOST && room.waiting.containsKey(target)) return true;
                for (Member other : room.members.values())
                    if (other.principal.userId() == target) return true;
            }
            return false;
        }
    }

    public server.auth.ConnectionProvider connectionProvider() {
        return repository.connections();
    }

    public RoomSnapshot setMediaState(
            String connectionId, boolean mic, boolean camera, boolean share) {
        return setMediaState(connectionId, mic, camera, share, null).room();
    }

    public RoomUpdate setMediaState(String connectionId, boolean mic, boolean camera, boolean share, Long since) {
        RoomUpdate reply;
        synchronized (lock) {
            available();
            eventBudget();
            Member member = member(connectionId);
            LiveRoom room = requireRoom(member.roomId);
            MediaState old = member.media;
            MediaState state =
                    new MediaState(
                            mic,
                            camera,
                            share,
                            mic && old.audioPublishing(),
                            camera && old.videoPublishing(),
                            share && old.sharePublishing());
            if (!state.equals(member.media)) {
                member.media = state;
                room.revision++;
                broadcast(
                        room,
                        "PARTICIPANT_STATE",
                        Map.of("participantId", member.participantId, "mediaState", state));
            }
            reply = updateSince(room, since);
        }
        drainEvents();
        return reply;
    }

    /** Only the trusted media adapter confirms RTP publication, never a client body. */
    public void confirmVideo(String connectionId, boolean publishing) {
        synchronized (lock) {
            Member member = member(connectionId);
            LiveRoom room = requireRoom(member.roomId);
            MediaState old = member.media;
            boolean active = publishing && old.cameraRequested();
            if (old.videoPublishing() == active) return;
            member.media =
                    new MediaState(
                            old.micRequested(),
                            old.cameraRequested(),
                            old.shareRequested(),
                            old.audioPublishing(),
                            active,
                            old.sharePublishing());
            room.revision++;
            broadcast(
                    room,
                    "PARTICIPANT_STATE",
                    Map.of("participantId", member.participantId, "mediaState", member.media));
        }
        drainEvents();
    }

    public void setMediaRequested(String connectionId, String kind, boolean requested) {
        synchronized (lock) {
            available();
            eventBudget();
            Member member = member(connectionId);
            LiveRoom room = requireRoom(member.roomId);
            MediaState o = member.media;
            member.media =
                    switch (kind) {
                        case "AUDIO" ->
                                new MediaState(
                                        requested,
                                        o.cameraRequested(),
                                        o.shareRequested(),
                                        requested && o.audioPublishing(),
                                        o.videoPublishing(),
                                        o.sharePublishing());
                        case "VIDEO" ->
                                new MediaState(
                                        o.micRequested(),
                                        requested,
                                        o.shareRequested(),
                                        o.audioPublishing(),
                                        requested && o.videoPublishing(),
                                        o.sharePublishing());
                        case "SCREEN" ->
                                new MediaState(
                                        o.micRequested(),
                                        o.cameraRequested(),
                                        requested,
                                        o.audioPublishing(),
                                        o.videoPublishing(),
                                        requested && o.sharePublishing());
                        default -> throw new RoomException("INVALID_MEDIA_KIND");
                    };
            if (!o.equals(member.media)) {
                room.revision++;
                broadcast(
                        room,
                        "PARTICIPANT_STATE",
                        Map.of("participantId", member.participantId, "mediaState", member.media));
            }
        }
        drainEvents();
    }

    public void confirmAudio(String connectionId, boolean publishing) {
        confirmKind(connectionId, "AUDIO", publishing);
    }

    public void confirmShare(String connectionId, boolean publishing) {
        confirmKind(connectionId, "SCREEN", publishing);
    }

    private void confirmKind(String connectionId, String kind, boolean publishing) {
        synchronized (lock) {
            available();
            Member member = member(connectionId);
            LiveRoom room = requireRoom(member.roomId);
            MediaState o = member.media;
            MediaState state =
                    kind.equals("AUDIO")
                            ? new MediaState(
                                    o.micRequested(),
                                    o.cameraRequested(),
                                    o.shareRequested(),
                                    publishing && o.micRequested(),
                                    o.videoPublishing(),
                                    o.sharePublishing())
                            : new MediaState(
                                    o.micRequested(),
                                    o.cameraRequested(),
                                    o.shareRequested(),
                                    o.audioPublishing(),
                                    o.videoPublishing(),
                                    publishing && o.shareRequested());
            if (state.equals(o)) return;
            member.media = state;
            room.revision++;
            broadcast(
                    room,
                    "PARTICIPANT_STATE",
                    Map.of("participantId", member.participantId, "mediaState", state));
        }
        drainEvents();
    }

    public RoomSnapshot setLocked(String connectionId, boolean locked) throws SQLException {
        return setLocked(connectionId, locked, null).room();
    }

    public RoomUpdate setLocked(String connectionId, boolean locked, Long since) throws SQLException {
        final LiveRoom room;
        final Member host;
        final long version;
        synchronized (lock) {
            available();
            eventBudget();
            host = host(connectionId);
            room = requireRoom(host.roomId);
            version = ++room.controlVersion;
        }
        repository.setLocked(
                room.stored.id(), room.stored.roomId(), host.principal, clock.instant(), locked);
        RoomUpdate reply;
        synchronized (lock) {
            if (rooms.get(host.roomId) != room) throw new RoomException("ROOM_CLOSED");
            if (room.controlVersion == version && room.stored.locked() != locked) {
                room.stored = room.stored.withLock(locked);
                room.revision++;
                broadcast(
                        room,
                        "ROOM_STATE",
                        Map.of("locked", locked, "status", room.stored.status()));
            }
            reply = updateSince(room, since);
        }
        drainEvents();
        return reply;
    }

    public RoomUpdate allowStickers(String connectionId, String roomId, String targetId,
                                    boolean allowed, Long since) {
        RoomUpdate reply;
        synchronized (lock) {
            available();
            Member actor = host(connectionId);
            if (!actor.roomId.equals(roomId)) throw new RoomException("NOT_A_MEMBER");
            LiveRoom room = requireRoom(roomId);
            Member target = room.members.get(targetId);
            if (target == null) throw new RoomException("PARTICIPANT_NOT_FOUND");
            if (target == actor) throw new RoomException("INVALID_REQUEST");
            if (target.stickersAllowed != allowed) {
                eventBudget();
                target.stickersAllowed = allowed;
                room.revision++;
                broadcast(room, "PARTICIPANT_STATE", Map.of("participantId", targetId));
            }
            reply = updateSince(room, since);
        }
        drainEvents();
        return reply;
    }

    public RoomSnapshot stopPublish(String connectionId, String targetParticipantId, String kind) {
        return stopPublish(connectionId, targetParticipantId, kind, null).room();
    }

    public RoomUpdate stopPublish(String connectionId, String targetParticipantId, String kind, Long since) {
        RoomUpdate reply;
        synchronized (lock) {
            available();
            eventBudget();
            Member actor = host(connectionId);
            LiveRoom room = requireRoom(actor.roomId);
            Member target = room.members.get(targetParticipantId);
            if (target == null) throw new RoomException("PARTICIPANT_NOT_FOUND");
            MediaState old = target.media;
            target.media =
                    switch (kind == null ? "" : kind) {
                        case "AUDIO" ->
                                new MediaState(
                                        false,
                                        old.cameraRequested(),
                                        old.shareRequested(),
                                        false,
                                        old.videoPublishing(),
                                        old.sharePublishing());
                        case "VIDEO" ->
                                new MediaState(
                                        old.micRequested(),
                                        false,
                                        old.shareRequested(),
                                        old.audioPublishing(),
                                        false,
                                        old.sharePublishing());
                        case "SCREEN" ->
                                new MediaState(
                                        old.micRequested(),
                                        old.cameraRequested(),
                                        false,
                                        old.audioPublishing(),
                                        old.videoPublishing(),
                                        false);
                        default -> throw new RoomException("INVALID_MEDIA_KIND");
                    };
            room.revision++;
            broadcast(
                    room,
                    "PUBLISH_STOPPED",
                    Map.of(
                            "participantId",
                            target.participantId,
                            "kind",
                            kind,
                            "reason",
                            "HOST_STOP"));
            broadcast(
                    room,
                    "PARTICIPANT_STATE",
                    Map.of("participantId", target.participantId, "mediaState", target.media));
            reply = updateSince(room, since);
        }
        drainEvents();
        return reply;
    }

    public void kick(String connectionId, String targetParticipantId) {
        synchronized (lock) {
            available();
            eventBudget();
            Member actor = host(connectionId);
            LiveRoom room = requireRoom(actor.roomId);
            Member target = room.members.get(targetParticipantId);
            if (target == null) throw new RoomException("PARTICIPANT_NOT_FOUND");
            remove(target, "BI_MOI_RA");
        }
        drainEvents();
    }

    public void leave(String connectionId, String reason) {
        synchronized (lock) {
            for (LiveRoom room : rooms.values())
                if (room.waiting
                        .values()
                        .removeIf(waiting -> waiting.connectionId.equals(connectionId))) admissionChanged(room);
            Member member = connections.get(connectionId);
            if (member != null) remove(member, normalizeReason(reason));
        }
        drainEvents();
    }

    /**
     * Transport loss reserves the same durable membership and host role, without recording a leave.
     */
    public void suspend(String connectionId) {
        synchronized (lock) {
            Member member = connections.get(connectionId);
            if (member != null && member.reconnectUntil == null) {
                member.reconnectUntil = clock.instant().plusSeconds(server.admin.AdminPolicy.value(common.admin.Limit.GRACE));
                liveConnectionRemoved(member.roomId, connectionId, connectionId);
                member.media = new MediaState(false, false, false, false, false, false);
                LiveRoom room = requireRoom(member.roomId);
                disconnectPersonal(room, member);
                room.revision++;
                broadcast(
                        room,
                        "PARTICIPANT_STATE",
                        Map.of("participantId", member.participantId, "mediaState", member.media));
            }
        }
        drainEvents();
    }

    public record ResumeReply(RoomJoinReply join, String previousConnectionId) {}

    /** A freshly authenticated connection may reclaim only its own session's opaque participant. */
    public ResumeReply resume(
            SessionPrincipal principal,
            String connectionId,
            long generation,
            String roomId,
            String participantId) {
        checkPrincipal(principal);
        connectionId(connectionId);
        if (generation < 1) throw new RoomException("INVALID_GENERATION");
        ResumeReply reply;
        try {
            synchronized (lock) {
                available();
                eventBudget();
                LiveRoom room = requireRoom(roomId);
                Member member = room.members.get(participantId);
                if (member == null
                        || member.principal.sessionId() != principal.sessionId()
                        || !member.principal.tokenHash().equals(principal.tokenHash()))
                    throw new RoomException("NOT_A_MEMBER");
                if (member.reconnectUntil != null
                        && !member.reconnectUntil.isAfter(clock.instant())) {
                    remove(member, "MAT_KET_NOI");
                    throw new RoomException("RECONNECT_EXPIRED");
                }
                Member existing = connections.get(connectionId);
                if (existing != null && existing != member)
                    throw new RoomException("ALREADY_IN_ROOM");
                requireFreeTransport(principal, connectionId, roomId);
                String previous = member.connectionId;
                if (previous.equals(connectionId)
                        ? member.generation != generation
                        : generation <= member.generation)
                    throw new RoomException("STALE_CONNECTION");
                // Idempotent retry must not clear media started on this same connection.
                if (!previous.equals(connectionId) || member.generation != generation) {
                    connections.remove(previous);
                    member.connectionId = connectionId;
                    member.generation = generation;
                    member.media = new MediaState(false, false, false, false, false, false);
                    connections.put(connectionId, member);
                    liveConnectionRemoved(roomId, previous, connectionId);
                    room.revision++;
                    broadcast(
                            room,
                            "PARTICIPANT_STATE",
                            Map.of(
                                    "participantId",
                                    member.participantId,
                                    "mediaState",
                                    member.media));
                }
                member.reconnectUntil = null;
                reply =
                        new ResumeReply(
                                new RoomJoinReply(member.participantId, snapshot(room)), previous);
            }
            return reply;
        } finally {
            drainEvents();
        }
    }

    private static final class ExitWork {
        final LiveRoom room;
        final Member actor, target;
        final String request, mode;
        final byte[] hash;
        final Instant deadline;
        final java.util.concurrent.atomic.AtomicBoolean running =
                new java.util.concurrent.atomic.AtomicBoolean();
        final java.util.concurrent.atomic.AtomicBoolean retryQueued =
                new java.util.concurrent.atomic.AtomicBoolean();
        boolean uncertain;
        int attempts;

        ExitWork(
                LiveRoom room,
                Member actor,
                Member target,
                String request,
                String mode,
                byte[] hash,
                Instant now) {
            this.room = room;
            this.actor = actor;
            this.target = target;
            this.request = request;
            this.mode = mode;
            this.hash = hash;
            deadline = now.plusSeconds(server.admin.AdminPolicy.value(common.admin.Limit.GRACE));
        }
    }

    /** Intentional departures only; disconnect/revoke still use bounded history reconciliation. */
    public void leaveRequested(
            String connectionId,
            String roomId,
            String requestId,
            String successorId,
            Boolean closeChoice)
            throws SQLException {
        if (!repository.usesRoutines()) {
            if (closeChoice == null) leave(connectionId, "TU_ROI");
            else leaveByChoice(connectionId, roomId, successorId, closeChoice);
            return;
        }
        requestId(requestId);
        final ExitWork work;
        synchronized (lock) {
            available();
            eventBudget();
            Member actor = member(connectionId);
            sameRoom(actor, roomId);
            LiveRoom room = requireRoom(roomId);
            if (room.exit != null) {
                if (room.exit.actor != actor || !room.exit.request.equals(requestId))
                    throw new RoomException("SERVER_BUSY");
                work = room.exit;
                byte[] intended =
                        fingerprint(
                                "EXIT_ROOM", roomId, actor.membershipId, closeChoice, successorId);
                if (!java.security.MessageDigest.isEqual(work.hash, intended))
                    throw new RoomException("REQUEST_ID_REUSED");
            } else {
                boolean host = actor.role == RoomRole.HOST;
                String mode =
                        host
                                ? (Boolean.TRUE.equals(closeChoice)
                                                || closeChoice == null && room.members.size() == 1
                                        ? "CLOSE"
                                        : "TRANSFER")
                                : "LEAVE";
                if (!host && (Boolean.TRUE.equals(closeChoice) || successorId != null))
                    throw new RoomException("HOST_REQUIRED");
                Member target = null;
                if (mode.equals("TRANSFER")) {
                    if (successorId == null) throw new RoomException("HOST_DECISION_REQUIRED");
                    target = room.members.get(successorId);
                    if (target == null || target == actor || target.reconnectUntil != null)
                        throw new RoomException("PARTICIPANT_NOT_FOUND");
                    checkPrincipal(target.principal);
                }
                work =
                        new ExitWork(
                                room,
                                actor,
                                target,
                                requestId,
                                mode,
                                fingerprint(
                                        "EXIT_ROOM",
                                        roomId,
                                        actor.membershipId,
                                        closeChoice,
                                        successorId),
                                clock.instant());
                room.exit = work;
            }
        }
        finishExit(work);
    }

    private void finishExit(ExitWork work) throws SQLException {
        if (!work.running.compareAndSet(false, true)) throw new RoomException("SERVER_BUSY");
        try {
            synchronized (lock) {
                if (work.room.exit != work || rooms.get(work.actor.roomId) != work.room) return;
            }
            var persisted =
                    work.uncertain
                            ? repository.resolvedExit(
                                    work.actor.principal,
                                    work.request,
                                    work.hash,
                                    instanceId,
                                    epoch,
                                    work.actor.roomId)
                            : null;
            if (persisted == null)
                persisted =
                        repository.exit(
                                work.actor.principal,
                                work.request,
                                work.hash,
                                instanceId,
                                epoch,
                                work.room.stored,
                                work.actor.membershipId,
                                work.mode,
                                work.target == null ? null : work.target.principal);
            boolean roomClosed = false;
            synchronized (lock) {
                LiveRoom room = work.room;
                if (rooms.get(work.actor.roomId) != room) return;
                room.exit = null;
                if (work.mode.equals("TRANSFER")) {
                    room.stored = room.stored.withHost(persisted.hostId());
                    work.actor.role = RoomRole.MEMBER;
                    work.target.role = RoomRole.HOST;
                    room.revision++;
                    broadcast(room, "ROOM_STATE", Map.of());
                }
                remove(work.actor, work.mode.equals("CLOSE") ? "PHONG_DONG" : "TU_ROI", true);
                roomClosed = work.mode.equals("CLOSE");
                releaseDeferred(room);
            }
            if (roomClosed) closedRoom.accept(persisted.id());
            drainEvents();
        } catch (SQLException failure) {
            String state = failure.getSQLState();
            if (!work.uncertain
                    && state != null
                    && !(state.startsWith("08")
                            || state.startsWith("40")
                            || state.startsWith("HYT")
                            || state.equals("S1T00"))) {
                synchronized (lock) {
                    if (work.room.exit == work) {
                        work.room.exit = null;
                        releaseDeferred(work.room);
                    }
                }
                throw failure;
            }
            work.uncertain = true;
            if (!clock.instant().isBefore(work.deadline)) abandonExit(work);
            else if (work.retryQueued.compareAndSet(false, true))
                try {
                    cleanup.schedule(
                            () -> {
                                work.retryQueued.set(false);
                                try {
                                    finishExit(work);
                                } catch (SQLException | RoomException ignored) {
                                }
                            },
                            Math.min(16, 1L << Math.min(4, work.attempts++)),
                            TimeUnit.SECONDS);
                } catch (java.util.concurrent.RejectedExecutionException stopped) {
                    work.retryQueued.set(false);
                }
            throw failure;
        } catch (RoomException failure) {
            synchronized (lock) {
                if (work.room.exit == work) {
                    work.room.exit = null;
                    releaseDeferred(work.room);
                }
            }
            throw failure;
        } finally {
            work.running.set(false);
        }
    }

    /**
     * An uncertain commit never produces a success ACK; after bounded recovery close/fence the
     * generation.
     */
    private void abandonExit(ExitWork work) {
        synchronized (lock) {
            if (work.room.exit != work) return;
            work.room.exit = null;
            if (rooms.get(work.actor.roomId) == work.room)
                remove(work.actor, work.mode.equals("CLOSE") ? "PHONG_DONG" : "MAT_KET_NOI");
            releaseDeferred(work.room);
        }
        drainEvents();
    }

    private void releaseDeferred(LiveRoom room) {
        var removals = new LinkedHashMap<>(room.deferredRemovals);
        room.deferredRemovals.clear();
        for (var entry : removals.entrySet()) {
            Member pending = connections.get(entry.getKey());
            if (pending != null) remove(pending, entry.getValue());
        }
    }

    /** Intentional host departure: commit the chosen successor before removing the old host. */
    public void leaveByChoice(
            String connectionId, String roomId, String successorId, boolean closeRoom)
            throws SQLException {
        if (repository.usesRoutines()) {
            leaveRequested(
                    connectionId,
                    roomId,
                    java.util.UUID.randomUUID().toString(),
                    successorId,
                    closeRoom);
            return;
        }
        boolean transfer;
        synchronized (lock) {
            available();
            Member self = member(connectionId);
            sameRoom(self, roomId);
            transfer = self.role == RoomRole.HOST && !closeRoom;
            if (transfer && successorId == null) throw new RoomException("HOST_DECISION_REQUIRED");
        }
        if (transfer) {
            transferHost(connectionId, successorId);
            synchronized (lock) {
                var self = connections.get(connectionId);
                if (self != null && self.roomId.equals(roomId)) remove(self, "TU_ROI");
            }
            drainEvents();
            return;
        }
        synchronized (lock) {
            available();
            eventBudget();
            Member self = member(connectionId);
            sameRoom(self, roomId);
            LiveRoom room = requireRoom(roomId);
            if (self.role != RoomRole.HOST) {
                if (closeRoom || successorId != null) throw new RoomException("HOST_REQUIRED");
                remove(self, "TU_ROI");
            } else if (closeRoom) remove(self, "PHONG_DONG");
            else throw new RoomException("HOST_DECISION_REQUIRED");
        }
        drainEvents();
    }

    /** Transfer within the actor's room after authoritative host and target-session checks. */
    public void transferHost(String connectionId, String successorId) throws SQLException {
        final Member self, target;
        final LiveRoom room;
        synchronized (lock) {
            available();
            eventBudget();
            self = host(connectionId);
            room = requireRoom(self.roomId);
            target = room.members.get(successorId);
            if (target == null || target == self) throw new RoomException("PARTICIPANT_NOT_FOUND");
            checkPrincipal(target.principal);
        }
        repository.transferHost(
                room.stored.id(),
                self.roomId,
                self.principal.userId(),
                target.principal.userId(),
                self.principal,
                target.principal,
                clock.instant());
        synchronized (lock) {
            if (rooms.get(self.roomId) != room) throw new RoomException("ROOM_CLOSED");
            // A device handoff replaces Member objects while preserving the logical visit.
            Member currentSelf = room.members.get(self.participantId),
                    currentTarget = room.members.get(target.participantId);
            if (currentSelf == null
                    || currentSelf.membershipId != self.membershipId
                    || currentSelf.role != RoomRole.HOST
                    || currentTarget == null
                    || currentTarget.membershipId != target.membershipId) {
                pendingTransfers.put(
                        room.stored.id(),
                        new PendingTransfer(
                                self.roomId, target.principal.userId(), room.stored.hostId()));
                throw new RoomException("PARTICIPANT_NOT_FOUND");
            }
            for (Member member : room.members.values())
                member.role = member == currentTarget ? RoomRole.HOST : RoomRole.MEMBER;
            room.stored = room.stored.withHost(currentTarget.principal.userId());
            room.revision++;
            broadcast(room, "ROOM_STATE", Map.of());
        }
        drainEvents();
    }

    public void revokeSession(String tokenHash) {
        synchronized (lock) {
            for (LiveRoom room : rooms.values())
                if (room.waiting
                        .values()
                        .removeIf(waiting -> waiting.principal.tokenHash().equals(tokenHash))) admissionChanged(room);
            List<Member> affected =
                    connections.values().stream()
                            .filter(member -> member.principal.tokenHash().equals(tokenHash))
                            .toList();
            for (Member member : affected)
                if (connections.containsKey(member.connectionId)) remove(member, "MAT_KET_NOI");
        }
        drainEvents();
    }

    private void remove(Member member, String reason) {
        remove(member, reason, false);
    }

    private void remove(Member member, String reason, boolean alreadyPersisted) {
        LiveRoom room = rooms.get(member.roomId);
        if (room == null) {
            connections.remove(member.connectionId);
            return;
        }
        if (room.exit != null) {
            room.deferredRemovals.put(member.connectionId, reason);
            return;
        }
        Instant now = clock.instant();
        room.revision++;
        if ("BI_MOI_RA".equals(reason)) room.invitations.remove(member.principal.userId());
        boolean closeRoom = room.members.size() == 1 || "PHONG_DONG".equals(reason);
        if (closeRoom) {
            broadcast(room, "ROOM_CLOSED", Map.of("reason", reason));
            for (Member other : room.members.values()) connections.remove(other.connectionId);
            room.members.clear();
            room.waiting.clear();
            recordRoomPeak();
            rooms.remove(member.roomId);
            fleet.release(member.roomId);
            chatRoomClosed(member.roomId);
            pendingTransfers.remove(room.stored.id());
            if (!alreadyPersisted)
                persist(
                        new PendingHistory(
                                true, room.stored.id(), room.stored.roomId(), now, "PHONG_DONG"));
        } else {
            room.members.remove(member.participantId);
            disconnectPersonal(room, member);
            connections.remove(member.connectionId);
            liveConnectionRemoved(member.roomId, member.connectionId, null);
            if (!alreadyPersisted)
                persist(new PendingHistory(false, member.membershipId, null, now, reason));
            if (member.role == RoomRole.HOST) {
                Member next = room.members.values().iterator().next();
                pendingTransfers.put(
                        room.stored.id(),
                        new PendingTransfer(
                                room.stored.roomId(),
                                member.principal.userId(),
                                next.principal.userId()));
                room.stored = room.stored.withHost(next.principal.userId());
                next.role = RoomRole.HOST;
            }
            List<RoomEvent> events = new ArrayList<>();
            events.add(event(member, "ROOM_LEFT", room, Map.of("reason", reason)));
            for (Member other : room.members.values())
                events.add(
                        event(
                                other,
                                "PARTICIPANT_LEFT",
                                room,
                                Map.of("participantId", member.participantId, "reason", reason)));
            enqueue(events);
        }
    }

    private void persist(PendingHistory task) {
        String key = (task.room ? "room:" : "member:") + task.id;
        pendingHistory.putIfAbsent(key, task);
    }

    /** JDBC work never runs while holding the room authority monitor. Failed work stays fenced. */
    private void flushHistory() {
        if (!historyFlush.tryLock()) return;
        try {
            for (var entry : pendingHistory.entrySet()) {
                var task = entry.getValue();
                try {
                    task.run(repository);
                    if (task.room) closedRoom.accept(task.id);
                    pendingHistory.remove(entry.getKey(), task);
                } catch (SQLException failure) {
                    /* Retained for the next bounded maintenance pass. */
                }
            }
            for (var entry : pendingTransfers.entrySet()) {
                var task = entry.getValue();
                try {
                    repository.transferHost(
                            entry.getKey(),
                            task.roomOpaqueId(),
                            task.previousHost(),
                            task.userId(),
                            null,
                            null,
                            null);
                    pendingTransfers.remove(entry.getKey(), task);
                } catch (RoomException ended) {
                    pendingTransfers.remove(entry.getKey(), task);
                } catch (SQLException failure) {
                }
            }
        } finally {
            historyFlush.unlock();
        }
    }

    /** Also exposed for deterministic lifecycle tests without sleeping. */
    public void maintenanceTick() {
        synchronized (lock) {
            if (closed) return;
            Instant now = clock.instant();
            for (LiveRoom room : rooms.values()) {
                pruneWaiting(room);
                for (Waiting waiting : room.waiting.values())
                    if (waiting.decisionId != null && !waiting.decisionAcknowledged
                            && (waiting.decisionSent == null || !waiting.decisionSent.plusSeconds(admissionRetrySeconds).isAfter(now)))
                        pushAdmissionDecision(room, waiting);
            }
            for (Member member : new ArrayList<>(connections.values())) {
                if ((!member.principal.expiresAt().isAfter(now)
                                || member.reconnectUntil != null
                                        && !member.reconnectUntil.isAfter(now))
                        && connections.containsKey(member.connectionId))
                    remove(member, "MAT_KET_NOI");
            }
            for (LiveRoom room : new ArrayList<>(rooms.values())) {
                if (room.stored.status() == RoomStatus.READY && !room.readyDeadline.isAfter(now)) {
                    recordRoomPeak();
                    rooms.remove(room.stored.roomId());
                    fleet.release(room.stored.roomId());
                    persist(
                            new PendingHistory(
                                    true,
                                    room.stored.id(),
                                    room.stored.roomId(),
                                    now,
                                    "PHONG_DONG"));
                    chatRoomClosed(room.stored.roomId());
                }
            }
        }
        drainEvents();
    }

    @Override
    public void close() {
        ScheduledExecutorService worker;
        openingLock.writeLock().lock();
        try {
            synchronized (lock) {
                if (closed) return;
                closed = true;
                worker = cleanup;
                if (scheduleReminders != null) scheduleReminders.close();
                if (legacy != null) {
                    try {
                        legacy.close();
                    } catch (SQLException failure) {
                        throw new IllegalStateException("Legacy room cleanup failed", failure);
                    }
                }
                for (LiveRoom room : new ArrayList<>(rooms.values())) {
                    room.revision++;
                    broadcast(room, "ROOM_CLOSED", Map.of("reason", "SERVER_SHUTDOWN"));
                    chatRoomClosed(room.stored.roomId());
                    persist(
                            new PendingHistory(
                                    true,
                                    room.stored.id(),
                                    room.stored.roomId(),
                                    clock.instant(),
                                    "PHONG_DONG"));
                }
                connections.clear();
                rooms.keySet().forEach(fleet::release);
                rooms.clear();
            }
        } finally {
            openingLock.writeLock().unlock();
        }
        if (worker != null) {
            worker.shutdownNow();
            try {
                worker.awaitTermination(1, TimeUnit.SECONDS);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
        }
        drainEvents();
        java.util.Arrays.fill(receiptKey, (byte) 0);
    }

    private RoomRepository.StoredRoom find(String joinCode) throws SQLException {
        if (joinCode == null) throw new RoomException("ROOM_NOT_FOUND");
        String identifier = joinCode.strip().toUpperCase(java.util.Locale.ROOT);
        if (!identifier.matches("MMR-[A-HJ-NP-Z2-9]{16}"))
            throw new RoomException("ROOM_NOT_FOUND");
        // This process owns live rooms; historical rows never authorize a live join.
        // The committing repository still checks membership/capacity/current DB state.
        synchronized (lock) {
            for (LiveRoom room : rooms.values()) {
                RoomRepository.StoredRoom stored = room.stored;
                if (identifier.equals(stored.joinCode())
                        && stored.status() != RoomStatus.CLOSED
                        && epoch.equals(stored.epoch())) return stored;
            }
        }
        throw new RoomException("ROOM_NOT_FOUND");
    }

    private static String roomIdentifier(String joinCode) {
        if (joinCode == null) throw new RoomException("ROOM_NOT_FOUND");
        String identifier = joinCode.strip().toUpperCase(java.util.Locale.ROOT);
        if (!identifier.matches("MMR-[A-Z2-9]{16}|[0-9]{1,19}"))
            throw new RoomException("ROOM_NOT_FOUND");
        return identifier;
    }

    private static void checkInvitation(LiveRoom room, SessionPrincipal principal, String invitation) {
        if (invitation == null) return;
        if (!invitation.equals(room.invitations.get(principal.userId())))
            throw new RoomException("INVITATION_EXPIRED");
        if (room.stored.locked()) throw new RoomException("ROOM_LOCKED");
    }

    public Map<String, Integer> invite(String connectionId, String roomId, String emails)
            throws SQLException {
        Member actor;
        LiveRoom room;
        synchronized (lock) {
            actor = host(connectionId);
            sameRoom(actor, roomId);
            room = requireRoom(roomId);
        }
        var recipients = inbox.resolve(emails, actor.principal.userId());
        var grants = new LinkedHashMap<Long, String>();
        String code, detail;
        synchronized (lock) {
            if (host(connectionId) != actor || room != requireRoom(roomId))
                throw new RoomException("STALE_ROOM");
            for (long user : recipients.accounts())
                grants.put(user, room.invitations.computeIfAbsent(user, ignored -> opaque("i_")));
            code = room.stored.joinCode();
            detail = actor.principal.displayName() + " mời bạn tham gia “" + room.stored.name()
                    + "” · " + code;
        }
        inbox.invite(grants, code, detail);
        return Map.of("sent", grants.size(), "skipped", recipients.requested() - grants.size());
    }

    String schedulePinHash(String code, String pin) {
        return emptyPin(pin) ? null : protectPin(code, pin, CUSTOM_PIN + pins.hash(pin));
    }

    // Keep the verifier independent of the server key so rotation never blocks guests.
    private static final String PIN_BOX = ":gcm1:";

    private javax.crypto.Cipher pinCipher(int mode, String code, byte[] nonce)
            throws GeneralSecurityException {
        var cipher = javax.crypto.Cipher.getInstance("AES/GCM/NoPadding");
        var key = new SecretKeySpec(fingerprint("ROOM_PIN_VIEW_V1", instanceId, code), "AES");
        cipher.init(mode, key, new javax.crypto.spec.GCMParameterSpec(128, nonce));
        return cipher;
    }

    private String protectPin(String code, String pin, String verifier) {
        if (verifier == null) return null;
        byte[] nonce = new byte[12];
        random.nextBytes(nonce);
        try {
            byte[] encrypted = pinCipher(javax.crypto.Cipher.ENCRYPT_MODE, code, nonce)
                    .doFinal(pin.getBytes(StandardCharsets.UTF_8));
            byte[] box = java.nio.ByteBuffer.allocate(nonce.length + encrypted.length)
                    .put(nonce).put(encrypted).array();
            return verifier + PIN_BOX + Base64.getUrlEncoder().withoutPadding().encodeToString(box);
        } catch (GeneralSecurityException failure) {
            throw new IllegalStateException("PIN encryption unavailable", failure);
        }
    }

    public void resetSchedulePin(SessionPrincipal principal, String code) throws SQLException {
        checkPrincipal(principal);
        String normalized = roomIdentifier(code);
        String previous = repository.hostPinRecord(principal, instanceId, normalized, clock.instant());
        if (previous != null && (!previous.startsWith(CUSTOM_PIN) || previous.contains(PIN_BOX))) throw new RoomException("PIN_ALREADY_SET");
        String replacement = generatedPinHash(normalized);
        repository.replaceSchedulePin(principal, instanceId, normalized, previous, replacement, clock.instant());
    }

    public String viewRoomPin(SessionPrincipal principal, String code) throws SQLException {
        checkPrincipal(principal);
        String normalized = roomIdentifier(code);
        String stored = repository.hostPinRecord(principal, instanceId, normalized, clock.instant());
        return readRoomPin(normalized, stored);
    }

    private String readRoomPin(String normalized, String stored) {
        if (stored == null) return "";
        if (!stored.startsWith(CUSTOM_PIN) && !stored.contains(PIN_BOX)) {
            String generated = scheduledPin(normalized);
            if (pins.verify(generated, stored)) return generated;
            throw new RoomException("PIN_KEY_UNAVAILABLE");
        }
        int marker = stored.indexOf(PIN_BOX);
        if (marker < 0) throw new RoomException("PIN_UNAVAILABLE");
        try {
            byte[] box = Base64.getUrlDecoder().decode(stored.substring(marker + PIN_BOX.length()));
            if (box.length < 32) throw new RoomException("PIN_KEY_UNAVAILABLE");
            var cipher = pinCipher(javax.crypto.Cipher.DECRYPT_MODE, normalized,
                    java.util.Arrays.copyOf(box, 12));
            return new String(cipher.doFinal(box, 12, box.length - 12), StandardCharsets.UTF_8);
        } catch (GeneralSecurityException | IllegalArgumentException failure) {
            throw new RoomException("PIN_KEY_UNAVAILABLE");
        }
    }

    boolean matchesPin(String pin, String hash) {
        int marker = hash.indexOf(PIN_BOX);
        String verifier = marker < 0 ? hash : hash.substring(0, marker);
        return !emptyPin(pin) && pins.verify(pin, verifier.startsWith(CUSTOM_PIN)
                ? verifier.substring(CUSTOM_PIN.length()) : verifier);
    }

    private void verifyPin(SessionPrincipal principal, RoomRepository.StoredRoom room, String pin) {
        if (room.hostId() != principal.userId()
                && room.pinHash() != null
                && !matchesPin(pin, room.pinHash())) throw new RoomException("WRONG_PIN");
    }

    private void checkPrincipal(SessionPrincipal principal) {
        if (principal == null || !principal.expiresAt().isAfter(clock.instant()))
            throw new RoomException("SESSION_INVALID");
    }

    private void available() {
        if (!started || closed) throw new RoomException("SERVICE_UNAVAILABLE");
        if (!pendingTransfers.isEmpty()) throw new RoomException("HISTORY_UNAVAILABLE");
        if (pendingHistory.size() >= HISTORY_BACKLOG) throw new RoomException("HISTORY_UNAVAILABLE");
    }

    private void eventBudget() {
        if (outbound.size() >= 383) throw new RoomException("BACKPRESSURE");
    }

    private Member member(String connectionId) {
        Member member = connections.get(connectionId);
        if (member == null) throw new RoomException("NOT_A_MEMBER");
        if (member.reconnectUntil != null) throw new RoomException("CONNECTION_RESTORING");
        checkPrincipal(member.principal);
        return member;
    }

    private Member host(String connectionId) {
        Member candidate = connections.get(connectionId);
        if (candidate != null && requireRoom(candidate.roomId).exit != null)
            throw new RoomException("SERVER_BUSY");
        Member member = member(connectionId);
        if (member.role != RoomRole.HOST) throw new RoomException("HOST_REQUIRED");
        return member;
    }

    private static void sameRoom(Member member, String roomId) {
        if (!member.roomId.equals(roomId)) throw new RoomException("CROSS_ROOM_FORBIDDEN");
    }

    private LiveRoom requireRoom(String roomId) {
        LiveRoom room = rooms.get(roomId);
        if (room == null) throw new RoomException("ROOM_NOT_ACTIVE");
        return room;
    }

    private RoomSnapshot snapshot(LiveRoom room) {
        String host =
                room.members.values().stream()
                        .filter(member -> member.role == RoomRole.HOST)
                        .map(member -> member.participantId)
                        .findFirst()
                        .orElse(null);
        RoomRepository.StoredRoom stored = room.stored;
        var collaboration =
                new common.room.RoomInfo(
                        stored.id(),
                        stored.name(),
                        stored.joinCode(),
                        stored.hostId(),
                        stored.createdAt(),
                        switch (stored.status()) {
                            case READY -> "CHO";
                            case ACTIVE -> "DANG_HOAT_DONG";
                            case CLOSED -> "DA_DONG";
                        },
                        stored.locked(),
                        stored.capacity(),
                        room.members.size(),
                        room.members.values().stream()
                                .map(
                                        member ->
                                                new common.room.RoomParticipant(
                                                        member.principal.userId(),
                                                        member.principal.displayName(),
                                                        member.role == RoomRole.HOST
                                                                ? "CHU_PHONG"
                                                                : "THANH_VIEN"))
                                .toList());
        return new RoomSnapshot(
                stored.roomId(),
                stored.joinCode(),
                stored.name(),
                stored.status(),
                stored.locked(),
                stored.capacity(),
                host,
                room.revision,
                room.members.values().stream().map(Member::view).toList(),
                collaboration, stored.roomType());
    }

    /** Offer lifetime is tied to the authenticated membership. No SFU lease for a pair. */
    private record Offer(String id, String sdp, boolean paused) {}

    public JsonObject personalMedia(String connectionId, SignalMessage request) {
        JsonObject result;
        synchronized (lock) {
            available();
            eventBudget();
            Member self = member(connectionId);
            sameRoom(self, request.roomId());
            LiveRoom room = requireRoom(self.roomId);
            if (room.stored.roomType() != RoomType.PERSONAL) throw new RoomException("INVALID_ROOM");
            result = exchange(room, self, request);
        }
        drainEvents();
        return result;
    }

    private static String field(JsonObject body, String key, int max) {
        var value = body.get(key);
        if (value == null || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isString()
                || value.getAsString().isBlank() || value.getAsString().length() > max)
            throw new RoomException("INVALID_REQUEST");
        return value.getAsString();
    }

    private JsonObject exchange(LiveRoom room, Member self, SignalMessage request) {
        String type = request.type();
        JsonObject body = request.body(), reply = new JsonObject();
        Member other = room.members.values().stream()
                .filter(m -> m != self && m.reconnectUntil == null).findFirst().orElse(null);
        if (type.equals("MEDIA_WATCH")) return personalSources(room, self);
        if (type.equals("DIRECT_ANSWER")) {
            String id = field(body, "publication", 96);
            if (other == null || other.offers.values().stream().noneMatch(o -> o.id.equals(id)))
                throw new RoomException("SOURCE_UNAVAILABLE");
            enqueue(List.of(new RoomEvent(other.connectionId, type, self.roomId, room.revision,
                    Map.of("publication", id, "sdp", field(body, "sdp", 110000)))));
            return reply;
        }
        if (type.equals("DIRECT_TURN") || type.equals("DIRECT_FAILED")) {
            if (other != null && room.directNotices.add(type))
                enqueue(room.members.values().stream().map(m -> new RoomEvent(m.connectionId,
                        type, self.roomId, room.revision, Map.of())).toList());
            return reply;
        }
        int split = type.lastIndexOf('_');
        String kind = type.substring(0, split), action = type.substring(split + 1);
        Offer mine = self.offers.get(kind);
        Offer source = other == null ? null : other.offers.get(kind);
        switch (action) {
            case "PUBLISH" -> {
                if (!body.has("direct") || !body.get("direct").getAsBoolean())
                    throw new RoomException("DIRECT_REQUIRED");
                if (kind.equals("SCREEN") && source != null) throw new RoomException("SHARE_IN_USE");
                if (kind.equals("SCREEN_AUDIO") && (!self.offers.containsKey("SCREEN")
                        || !self.offers.get("SCREEN").id.equals(field(body, "publication", 96))))
                    throw new RoomException("SOURCE_UNAVAILABLE");
                String sdp = field(body, "sdp", 110000);
                if (!sdp.startsWith("v=0") || !sdp.contains("m=")) throw new RoomException("OFFER_REJECTED");
                if (kind.equals("SCREEN")) self.offers.remove("SCREEN_AUDIO");
                String id = "d_" + java.util.UUID.randomUUID();
                self.offers.put(kind, new Offer(id, sdp, false));
                room.directNotices.remove("DIRECT_FAILED");
                reply.addProperty("direct", true);
                reply.addProperty("transport", id);
            }
            case "SUBSCRIBE" -> {
                if (source == null || source.paused || !other.participantId.equals(field(body, "source", 96))
                        || !source.id.equals(field(body, "publication", 96)))
                    throw new RoomException("SOURCE_UNAVAILABLE");
                reply.addProperty("direct", true);
                reply.addProperty("transport", request.requestId());
                reply.addProperty("sdp", source.sdp);
                return reply;
            }
            case "STATE" -> {
                var sources = new JsonObject();
                var paused = new JsonObject();
                if (source != null) (source.paused ? paused : sources).addProperty(other.participantId, source.id);
                reply.add("sources", sources);
                reply.add("pausedSources", paused);
                if (kind.equals("SCREEN") && mine != null) reply.addProperty("publication", mine.id);
                return reply;
            }
            case "PAUSE", "RESUME" -> {
                if (mine == null || !mine.id.equals(field(body, "transport", 96)))
                    throw new RoomException("MEDIA_REUSE_EXPIRED");
                self.offers.put(kind, new Offer(mine.id, mine.sdp, action.equals("PAUSE")));
            }
            case "STOP" -> discardOffer(self, kind);
            case "UNSUBSCRIBE", "LAYER" -> { return reply; }
            default -> throw new RoomException("INVALID_REQUEST");
        }
        if (!kind.equals("SCREEN_AUDIO")) {
            boolean on = !action.equals("STOP") && !action.equals("PAUSE");
            MediaState m = self.media;
            self.media = switch (kind) {
                case "VIDEO" -> new MediaState(m.micRequested(), on, m.shareRequested(), m.audioPublishing(), on, m.sharePublishing());
                case "AUDIO" -> new MediaState(on, m.cameraRequested(), m.shareRequested(), on, m.videoPublishing(), m.sharePublishing());
                default -> new MediaState(m.micRequested(), m.cameraRequested(), on, m.audioPublishing(), m.videoPublishing(), on);
            };
            if (!m.equals(self.media)) {
                room.revision++;
                broadcast(room, "PARTICIPANT_STATE", Map.of("participantId", self.participantId, "mediaState", self.media));
            }
        }
        pushPersonal(room);
        reply.addProperty("ok", true);
        return reply;
    }

    private static void discardOffer(Member member, String kind) {
        member.offers.remove(kind);
        if (kind.equals("SCREEN")) member.offers.remove("SCREEN_AUDIO");
    }

    private JsonObject personalSources(LiveRoom room, Member self) {
        JsonObject result = new JsonObject(), active = new JsonObject(), paused = new JsonObject();
        result.addProperty("generation", self.generation);
        result.addProperty("revision", room.mediaRevision);
        result.addProperty("snapshot", true);
        result.add("sources", active);
        result.add("pausedSources", paused);
        for (String kind : List.of("VIDEO", "AUDIO", "SCREEN", "SCREEN_AUDIO")) {
            active.add(kind, new JsonObject());
            paused.add(kind, new JsonObject());
        }
        for (Member member : room.members.values())
            if (member != self && member.reconnectUntil == null)
                member.offers.forEach((kind, offer) -> (offer.paused ? paused : active)
                        .getAsJsonObject(kind).addProperty(member.participantId, offer.id));
        return result;
    }

    private void pushPersonal(LiveRoom room) {
        if (room.stored.roomType() != RoomType.PERSONAL) return;
        room.mediaRevision++;
        enqueue(room.members.values().stream().filter(m -> m.reconnectUntil == null)
                .map(m -> new RoomEvent(m.connectionId, "MEDIA_SOURCES", m.roomId,
                        room.mediaRevision, personalSources(room, m))).toList());
    }

    private void disconnectPersonal(LiveRoom room, Member old) {
        if (room.stored.roomType() != RoomType.PERSONAL) return;
        old.offers.clear();
        room.directNotices.clear();
        for (Member peer : room.members.values()) {
            if (peer == old || peer.reconnectUntil != null || peer.offers.isEmpty()) continue;
            peer.offers.clear();
            enqueue(List.of(new RoomEvent(peer.connectionId, "DIRECT_RESET", peer.roomId, room.revision, Map.of())));
        }
        pushPersonal(room);
    }

    private void broadcast(LiveRoom room, String type, Map<String, ?> body) {
        if ("PUBLISH_STOPPED".equals(type) && room.stored.roomType() == RoomType.PERSONAL) {
            var target = room.members.get(body.get("participantId"));
            if (target != null) discardOffer(target, (String) body.get("kind"));
            pushPersonal(room);
        }
        enqueue(
                room.members.values().stream()
                        .map(member -> event(member, type, room, body))
                        .toList());
        if (type.equals("ROOM_STATE")) admissionChanged(room);
    }

    private RoomEvent event(Member recipient, String type, LiveRoom room, Map<String, ?> body) {
        if (type.equals("ROOM_LEFT") || type.equals("ROOM_CLOSED"))
            return new RoomEvent(recipient.connectionId, type, recipient.roomId, room.revision, body);
        if (room.lastDelta == null || room.lastDelta.revision() != room.revision) {
            String id = (String) body.get("participantId");
            Member changed = id == null ? null : room.members.get(id);
            boolean left = type.equals("PARTICIPANT_LEFT");
            boolean settings = type.equals("ROOM_STATE");
            String host = left || settings ? room.members.values().stream()
                    .filter(m -> m.role == RoomRole.HOST).map(m -> m.participantId).findFirst().orElse(null) : null;
            room.lastDelta = new RoomDelta(room.revision, changed == null ? null : changed.view(),
                    changed == null ? null : changed.principal.userId(), left ? id : null, host,
                    settings ? room.stored.locked() : null);
        }
        // The media coordinator also consumes kind, target and reason for a forced stop.
        Map<String, Object> fields = new java.util.LinkedHashMap<>();
        if (type.equals("PUBLISH_STOPPED")) fields.putAll(body);
        fields.put("delta", room.lastDelta);
        return new RoomEvent(
                recipient.connectionId, type, recipient.roomId, room.revision, Map.copyOf(fields));
    }

    public record RoomUpdate(Long revision, RoomDelta delta, RoomSnapshot room) {}

    private RoomUpdate updateSince(LiveRoom room, Long since) {
        if (since != null && since == room.revision) return new RoomUpdate(since, null, null);
        if (since != null && since == room.revision - 1 && room.lastDelta != null
                && room.lastDelta.revision() == room.revision) return new RoomUpdate(null, room.lastDelta, null);
        return new RoomUpdate(null, null, snapshot(room));
    }

    public RoomUpdate updateSince(String connectionId, String roomId, Long since) {
        synchronized (lock) {
            sameRoom(member(connectionId), roomId);
            return updateSince(requireRoom(roomId), since);
        }
    }

    private void enqueue(List<RoomEvent> events) {
        if (!events.isEmpty()) {
            // Normal mutations reserve 128 batches for terminal events from all admitted
            // connections.
            if (outbound.size() >= 512)
                throw new IllegalStateException("Terminal event budget exceeded");
            outbound.addLast(List.copyOf(events));
        }
    }

    private void drainEvents() {
        if (!repository.usesRoutines() || closed) flushHistory();
        else if ((!pendingHistory.isEmpty() || !pendingTransfers.isEmpty())
                && historyQueued.compareAndSet(false, true)) {
            try {
                cleanup.execute(
                        () -> {
                            try {
                                flushHistory();
                            } finally {
                                historyQueued.set(false);
                            }
                        });
            } catch (java.util.concurrent.RejectedExecutionException stopped) {
                historyQueued.set(false);
            }
        }
        synchronized (dispatchLock) {
            while (true) {
                List<RoomEvent> events;
                synchronized (lock) {
                    events = outbound.pollFirst();
                }
                if (events == null) return;
                for (RoomEvent event : events) {
                    try {
                        listener.accept(event);
                    } catch (RuntimeException deliveryFailure) {
                        /* Listener owns connection backpressure/closure. */
                    }
                }
            }
        }
    }

    private byte[] fingerprint(Object... fields) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(receiptKey, "HmacSHA256"));
            for (Object field : fields) {
                byte[] value = String.valueOf(field).getBytes(StandardCharsets.UTF_8);
                mac.update(java.nio.ByteBuffer.allocate(4).putInt(value.length).array());
                mac.update(value);
            }
            return mac.doFinal();
        } catch (GeneralSecurityException failure) {
            throw new IllegalStateException("Receipt hashing unavailable");
        }
    }

    private String opaque(String prefix) {
        byte[] bytes = new byte[16];
        random.nextBytes(bytes);
        return prefix + Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private String code() {
        StringBuilder code = new StringBuilder("MMR-");
        for (int i = 0; i < 16; i++)
            code.append(CODE_ALPHABET.charAt(random.nextInt(CODE_ALPHABET.length())));
        return code.toString();
    }

    private static void requestId(String value) {
        if (value == null || !value.matches("[A-Za-z0-9_-]{16,64}"))
            throw new RoomException("INVALID_REQUEST_ID");
    }

    private static void connectionId(String value) {
        if (value == null || !value.matches("[A-Za-z0-9_-]{1,64}"))
            throw new RoomException("INVALID_CONNECTION_ID");
    }

    private static boolean emptyPin(String pin) {
        return pin == null || pin.isBlank();
    }

    private static void validatePin(String pin) {
        if (!emptyPin(pin) && !pin.matches("[0-9]{4,6}")) throw new RoomException("INVALID_PIN");
    }

    private static String normalizeReason(String reason) {
        return switch (reason == null ? "" : reason) {
            case "TU_ROI", "SELF", "USER_LEFT" -> "TU_ROI";
            case "BI_MOI_RA" -> "BI_MOI_RA";
            case "PHONG_DONG" -> "PHONG_DONG";
            default -> "MAT_KET_NOI";
        };
    }

    private static final class LiveRoom {
        long mediaRevision = 1;
        final java.util.Set<String> directNotices = new java.util.HashSet<>();
        ExitWork exit;
        final Map<String, String> deferredRemovals = new LinkedHashMap<>();
        RoomRepository.StoredRoom stored;
        final Map<String, Member> members = new LinkedHashMap<>();
        final Map<Long, Waiting> waiting = new LinkedHashMap<>();
        final Map<Long, String> invitations = new LinkedHashMap<>();
        boolean approval;
        final Instant readyDeadline;
        long revision, controlVersion;
        RoomDelta lastDelta;
        long admissionVersion;

        LiveRoom(RoomRepository.StoredRoom stored, Instant now) {
            this.stored = stored;
            readyDeadline = now.plus(Duration.ofMinutes(10));
        }
    }

    private static final class Member {
        final Map<String, Offer> offers = new LinkedHashMap<>();
        boolean stickersAllowed;
        String connectionId;
        final String roomId, participantId;
        long generation;
        final long membershipId;
        Instant reconnectUntil;
        final SessionPrincipal principal;
        RoomRole role;
        MediaState media;

        Member(
                String connectionId,
                long generation,
                SessionPrincipal principal,
                String roomId,
                long membershipId,
                String participantId,
                RoomRole role,
                MediaState media) {
            this.connectionId = connectionId;
            this.generation = generation;
            this.principal = principal;
            this.roomId = roomId;
            this.membershipId = membershipId;
            this.participantId = participantId;
            this.role = role;
            this.media = media;
        }

        ParticipantView view() {
            return new ParticipantView(participantId, principal.displayName(), role, media, stickersAllowed);
        }
    }

    private static final class Waiting {
        final SessionPrincipal principal;
        String connectionId;
        final String requestId;
        long generation;
        final byte[] hash;
        final boolean mic, camera;
        final Instant expiresAt;
        Instant decisionExpiresAt;
        boolean approved, rejected, decisionAcknowledged;
        String decisionId;
        Instant decisionSent;

        Waiting(
                SessionPrincipal principal,
                String connectionId,
                long generation,
                String requestId,
                byte[] hash,
                boolean mic,
                boolean camera,
                Instant now) {
            this.principal = principal;
            this.connectionId = connectionId;
            this.generation = generation;
            this.requestId = requestId;
            this.hash = hash.clone();
            this.mic = mic;
            this.camera = camera;
            expiresAt = now.plus(Duration.ofMinutes(5));
        }
    }

    @FunctionalInterface
    public interface ChatAction<T> {
        T handle(java.sql.Connection connection, Participant participant) throws SQLException;
    }

    public <T> T chat(String token, long roomId, String ticket, ChatAction<T> action)
            throws SQLException, common.chat.ChatException {
        if (legacy != null) return legacy.chat(token, roomId, ticket, action::handle);
        SessionPrincipal principal =
                new server.auth.SessionValidator(repository.connections(), clock)
                        .validate(token)
                        .orElseThrow(
                                () ->
                                        new common.chat.ChatException(
                                                "SESSION_INVALID",
                                                "Phiên đăng nhập không hợp lệ."));
        final Member member;
        final Participant sender;
        final String opaque;
        synchronized (lock) {
            member = authorized(principal, roomId, ticket);
            if (member == null)
                throw new common.chat.ChatException(
                        "NOT_IN_ROOM", "Bạn không còn trong phòng hoặc chưa được duyệt.");
            sender = participant(member);
            opaque = member.roomId;
        }
        try (var connection = repository.connections().getConnection()) {
            connection.setTransactionIsolation(java.sql.Connection.TRANSACTION_READ_COMMITTED);
            connection.setAutoCommit(false);
            try {
                try (var query =
                        connection.prepareStatement(
                                "SELECT Token_Bam FROM Phien_Dang_Nhap WHERE Ma_Phien=? AND"
                                        + " Thu_Hoi_Luc IS NULL AND Het_Han_Luc>? FOR UPDATE")) {
                    query.setLong(1, principal.sessionId());
                    query.setTimestamp(2, java.sql.Timestamp.from(clock.instant()));
                    try (var rows = query.executeQuery()) {
                        if (!rows.next() || !principal.tokenHash().equals(rows.getString(1)))
                            throw new common.chat.ChatException(
                                    "SESSION_INVALID", "Phiên đăng nhập không hợp lệ.");
                    }
                }
                try (var query =
                        connection.prepareStatement(
                                "SELECT p.Trang_Thai,x.Room_Opaque_ID FROM Phong_Hop p JOIN"
                                        + " MMR_Phong_Van_Hanh x ON x.Ma_Phong=p.Ma_Phong WHERE"
                                        + " p.Ma_Phong=? FOR UPDATE")) {
                    query.setLong(1, roomId);
                    try (var rows = query.executeQuery()) {
                        if (!rows.next()
                                || "DA_DONG".equals(rows.getString(1))
                                || !opaque.equals(rows.getString(2)))
                            throw new common.chat.ChatException(
                                    "NOT_IN_ROOM", "Phiên phòng đã kết thúc.");
                    }
                }
                try (var query =
                        connection.prepareStatement(
                                "SELECT Ma_Thanh_Vien_Phong FROM Thanh_Vien_Phong WHERE"
                                        + " Ma_Thanh_Vien_Phong=? AND Roi_Phong_Luc IS NULL FOR"
                                        + " UPDATE")) {
                    query.setLong(1, member.membershipId);
                    try (var rows = query.executeQuery()) {
                        if (!rows.next())
                            throw new common.chat.ChatException(
                                    "NOT_IN_ROOM", "Bạn không còn trong phòng.");
                    }
                }
                T result = action.handle(connection, sender);
                connection.commit();
                return result;
            } catch (SQLException | RuntimeException | common.chat.ChatException failure) {
                connection.rollback();
                throw failure;
            }
        }
    }

    private Member authorized(SessionPrincipal principal, long roomId, String ticket) {
        if (ticket == null) return null;
        for (Member member : connections.values()) {
            LiveRoom room = rooms.get(member.roomId);
            if (room != null
                    && member.reconnectUntil == null
                    && room.stored.id() == roomId
                    && member.participantId.equals(ticket)
                    && member.principal.sessionId() == principal.sessionId()
                    && member.principal.tokenHash().equals(principal.tokenHash())
                    && member.principal.expiresAt().isAfter(clock.instant())) return member;
        }
        return null;
    }

    private Participant participant(Member member) {
        return new Participant(
                member.principal.userId(),
                member.principal.displayName(),
                member.role == RoomRole.HOST,
                member.media.micRequested(),
                member.media.cameraRequested());
    }

    public AdmissionState admissionView(String connectionId, String roomId) {
        synchronized (lock) {
            Member self = host(connectionId);
            sameRoom(self, roomId);
            return admissionState(requireRoom(roomId), self);
        }
    }

    private AdmissionState admissionState(LiveRoom room, Member host) {
        return new AdmissionState(host.roomId, room.admissionVersion, managedView(host, false));
    }

    private void admissionChanged(LiveRoom room) {
        room.admissionVersion++;
        for (Member member : room.members.values()) {
            if (member.role != RoomRole.HOST) continue;
            enqueue(List.of(new RoomEvent(member.connectionId, "ADMISSION_CHANGED", member.roomId,
                    room.revision, Map.of("admission", admissionState(room, member)))));
            break;
        }
    }

    private RoomResponse managedView(Member self, boolean includeMembers) {
        LiveRoom room = requireRoom(self.roomId);
        var stored = room.stored;
        return new RoomResponse(
                true,
                "OK",
                "",
                new RoomView(
                        stored.id(),
                        stored.name(),
                        stored.joinCode(),
                        stored.capacity(),
                        stored.locked(),
                        room.approval,
                        false),
                self.participantId,
                includeMembers ? room.members.values().stream().map(this::participant).toList() : List.of(),
                self.role == RoomRole.HOST
                        ? room.waiting.values().stream()
                                .filter(waiting -> !waiting.rejected && !waiting.approved)
                                .map(
                                        waiting ->
                                                new Participant(
                                                        waiting.principal.userId(),
                                                        waiting.principal.displayName(),
                                                        false,
                                                        false,
                                                        false))
                                .toList()
                        : List.of(),
                false);
    }

    public RoomResponse handle(RoomRequest request) throws SQLException {
        if (legacy != null) return legacy.handle(request);
        if (request == null || request.action() == null)
            return RoomResponse.error("INVALID_REQUEST", "Yêu cầu không hợp lệ.");
        SessionPrincipal principal =
                new server.auth.SessionValidator(repository.connections(), clock)
                        .validate(request.token())
                        .orElse(null);
        if (principal == null)
            return RoomResponse.error("SESSION_INVALID", "Phiên đăng nhập không hợp lệ.");
        RoomResponse response;
        try {
            String actorConnection = null, targetParticipant = null;
            Waiting approvalCandidate = null;
            synchronized (lock) {
                available();
                Member actor = authorized(principal, request.roomId(), request.ticket());
                if (actor == null)
                    return RoomResponse.error(
                            "NOT_IN_ROOM", "Bạn không còn trong phòng hoặc chưa được duyệt.");
                actorConnection = actor.connectionId;
                if (request.action().equals("ROOM_TRANSFER")) {
                    if (actor.role != RoomRole.HOST) throw new RoomException("HOST_REQUIRED");
                    for (var candidate : requireRoom(actor.roomId).members.values())
                        if (candidate.principal.userId() == request.target())
                            targetParticipant = candidate.participantId;
                    if (targetParticipant == null) throw new RoomException("PARTICIPANT_NOT_FOUND");
                }
                if (request.action().equals("ROOM_PENDING_APPROVE")) {
                    if (actor.role != RoomRole.HOST) throw new RoomException("HOST_REQUIRED");
                    approvalCandidate = requireRoom(actor.roomId).waiting.get(request.target());
                }
            }
            if (request.action().equals("ROOM_SETTINGS") && request.locked() != null)
                setLocked(actorConnection, request.locked());
            if (approvalCandidate != null
                    && new server.auth.SessionValidator(repository.connections(), clock)
                            .validateHash(approvalCandidate.principal.tokenHash())
                            .isEmpty()) throw new RoomException("SESSION_INVALID");
            if (request.action().equals("ROOM_TRANSFER")) {
                transferHost(actorConnection, targetParticipant);
                synchronized (lock) {
                    return managedView(member(actorConnection), !request.omitMembers());
                }
            }
            synchronized (lock) {
                available();
                eventBudget();
                Member self = authorized(principal, request.roomId(), request.ticket());
                if (self == null)
                    return RoomResponse.error(
                            "NOT_IN_ROOM", "Bạn không còn trong phòng hoặc chưa được duyệt.");
                LiveRoom room = requireRoom(self.roomId);
                pruneWaiting(room);
                Member target =
                        room.members.values().stream()
                                .filter(member -> member.principal.userId() == request.target())
                                .findFirst()
                                .orElse(null);
                switch (request.action()) {
                    case "ROOM_POLL" -> {}
                    case "ROOM_MEDIA" -> {
                        MediaState old = self.media;
                        self.media =
                                new MediaState(
                                        request.microphone() == null
                                                ? old.micRequested()
                                                : request.microphone(),
                                        request.camera() == null
                                                ? old.cameraRequested()
                                                : request.camera(),
                                        old.shareRequested(),
                                        old.audioPublishing(),
                                        old.videoPublishing(),
                                        old.sharePublishing());
                        room.revision++;
                        broadcast(room, "PARTICIPANT_STATE", Map.of("participantId", self.participantId));
                    }
                    default -> {
                        if (self.role != RoomRole.HOST) throw new RoomException("HOST_REQUIRED");
                        switch (request.action()) {
                            case "ROOM_SETTINGS" -> {
                                if (request.approval() != null) room.approval = request.approval();
                                if (!room.approval && !room.stored.locked()) {
                                    for (Waiting waiting : room.waiting.values()) {
                                        if (waiting.rejected) continue;
                                        waiting.approved = true;
                                        waiting.decisionId = java.util.UUID.randomUUID().toString();
                                        waiting.decisionAcknowledged = false;
                                        waiting.decisionExpiresAt = clock.instant().plusSeconds(30);
                                        pushAdmissionDecision(room, waiting);
                                    }
                                }
                                room.revision++;
                                broadcast(room, "ROOM_STATE", Map.of());
                            }
                            case "ROOM_PENDING_APPROVE", "ROOM_PENDING_REJECT" -> {
                                Waiting waiting = room.waiting.get(request.target());
                                if (waiting == null)
                                    throw new RoomException("PARTICIPANT_NOT_FOUND");
                                if (room.stored.locked()
                                        && request.action().equals("ROOM_PENDING_APPROVE"))
                                    throw new RoomException("ROOM_LOCKED");
                                if (room.stored.roomType() == RoomType.PERSONAL && room.members.size() >= 2
                                        && request.action().equals("ROOM_PENDING_APPROVE"))
                                    throw new RoomException("ROOM_FULL");
                                if (request.action().equals("ROOM_PENDING_APPROVE")
                                        && waiting != approvalCandidate)
                                    throw new RoomException("PARTICIPANT_NOT_FOUND");
                                waiting.approved = request.action().equals("ROOM_PENDING_APPROVE");
                                waiting.rejected = !waiting.approved;
                                if (waiting.decisionExpiresAt == null)
                                    waiting.decisionExpiresAt = clock.instant().plusSeconds(30);
                                waiting.decisionId = java.util.UUID.randomUUID().toString();
                                waiting.decisionAcknowledged = false;
                                pushAdmissionDecision(room, waiting);
                                admissionChanged(room);
                            }
                            case "ROOM_CLOSE" -> {
                                remove(self, "PHONG_DONG");
                                response =
                                        new RoomResponse(
                                                true,
                                                "OK",
                                                "",
                                                new RoomView(
                                                        request.roomId(),
                                                        room.stored.name(),
                                                        room.stored.joinCode(),
                                                        room.stored.capacity(),
                                                        room.stored.locked(),
                                                        room.approval,
                                                        true),
                                                self.participantId,
                                                List.of(),
                                                List.of(),
                                                false);
                                return response;
                            }
                            case "ROOM_KICK", "ROOM_MIC_OFF", "ROOM_CAMERA_OFF" -> {
                                if (target == null || target == self)
                                    throw new RoomException("PARTICIPANT_NOT_FOUND");
                                if (request.action().equals("ROOM_KICK"))
                                    remove(target, "BI_MOI_RA");
                                else {
                                    String kind =
                                            request.action().equals("ROOM_MIC_OFF")
                                                    ? "AUDIO"
                                                    : "VIDEO";
                                    MediaState old = target.media;
                                    target.media =
                                            kind.equals("AUDIO")
                                                    ? new MediaState(
                                                            false,
                                                            old.cameraRequested(),
                                                            old.shareRequested(),
                                                            false,
                                                            old.videoPublishing(),
                                                            old.sharePublishing())
                                                    : new MediaState(
                                                            old.micRequested(),
                                                            false,
                                                            old.shareRequested(),
                                                            old.audioPublishing(),
                                                            false,
                                                            old.sharePublishing());
                                    room.revision++;
                                    broadcast(
                                            room,
                                            "PUBLISH_STOPPED",
                                            Map.of(
                                                    "participantId",
                                                    target.participantId,
                                                    "kind",
                                                    kind,
                                                    "reason",
                                                    "HOST_STOP"));
                                }
                            }
                            default -> throw new RoomException("INVALID_REQUEST");
                        }
                    }
                }
                response = managedView(self, !request.omitMembers());
            }
            return response;
        } catch (RoomException error) {
            return RoomResponse.error(error.code(), controlError(error.code()));
        } finally {
            drainEvents();
        }
    }

    private static String controlError(String code) {
        return switch (code) {
            case "HOST_REQUIRED" -> "Chỉ chủ phòng được thực hiện thao tác này.";
            case "ROOM_LOCKED" -> "Mở khóa phòng trước khi duyệt.";
            case "ROOM_FULL" -> "Phòng đã đủ người.";
            case "PARTICIPANT_NOT_FOUND" -> "Thành viên hoặc yêu cầu chờ không còn tồn tại.";
            case "SESSION_INVALID" -> "Phiên đăng nhập không còn hợp lệ.";
            case "HISTORY_UNAVAILABLE" -> "Đang đồng bộ trạng thái phòng. Vui lòng thử lại.";
            default -> "Thao tác chưa hoàn tất. Vui lòng thử lại.";
        };
    }

    private record PendingHistory(
            boolean room, long id, String roomOpaqueId, Instant at, String reason) {
        void run(RoomRepository repository) throws SQLException {
            if (room) repository.closeRoom(id, roomOpaqueId, at, reason);
            else repository.leave(id, at, reason);
        }
    }
}
