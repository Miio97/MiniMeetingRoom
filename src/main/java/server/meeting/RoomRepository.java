package server.meeting;

import common.meeting.RoomStatus;
import common.meeting.ScheduledMeeting;
import common.meeting.RoomType;

import server.auth.ConnectionProvider;
import server.auth.EmailOtpService;
import server.auth.SessionPrincipal;
import server.database.DatabaseConnection;

import java.security.MessageDigest;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.List;
import java.util.TimeZone;

/** Durable room/history operations. Every mutation uses an isolated JDBC transaction. */
public final class RoomRepository {
    /** Reuse the existing runtime table for legacy ownership; never convert it to an SFU room. */
    public static void markLegacyOwnership(
            Connection connection, long roomId, String instance, Instant now) throws SQLException {
        if (instance == null || !instance.matches("[A-Za-z0-9_-]{1,64}"))
            throw new SQLException("INSTANCE_ID_REQUIRED");
        try (var query =
                connection.prepareStatement(
                        "SELECT Instance_ID FROM MMR_Phong_Van_Hanh WHERE Ma_Phong=?")) {
            query.setLong(1, roomId);
            try (var rows = query.executeQuery()) {
                if (rows.next()) {
                    if (!instance.equals(rows.getString(1)))
                        throw new SQLException("ROOM_OWNER_MISMATCH");
                    return;
                }
            }
        }
        byte[] value = new byte[16];
        new java.security.SecureRandom().nextBytes(value);
        try (var insert =
                connection.prepareStatement(
                        "INSERT INTO"
                            + " MMR_Phong_Van_Hanh(Ma_Phong,Room_Opaque_ID,Instance_ID,Server_Epoch,Ngay_Tao)"
                            + " VALUES(?,?,?,'legacy',?)")) {
            insert.setLong(1, roomId);
            insert.setString(
                    2,
                    "l_" + java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(value));
            insert.setString(3, instance);
            timestamp(insert, 4, now);
            insert.executeUpdate();
        }
    }

    private static final String ROOM_SELECT =
            "SELECT r.Ma_Phong, x.Room_Opaque_ID, r.Ma_Phong_Tham_Gia, r.Ten_Phong, r.Ma_PIN_Bam,"
                    + " r.Ma_Chu_Phong, r.Trang_Thai, r.Da_Khoa, r.So_Nguoi_Toi_Da, x.Instance_ID,"
                    + " x.Server_Epoch, r.Ngay_Tao, r.Ma_Loai_Phong FROM Phong_Hop r JOIN MMR_Phong_Van_Hanh x ON"
                    + " x.Ma_Phong=r.Ma_Phong ";
    private final ConnectionProvider connections;
    private final boolean routines;
    private final RoomRoutineClient routineClient;
    private volatile RoomReopenGuard reopenGuard = RoomReopenGuard::requireEmpty;

    public void setReopenGuard(RoomReopenGuard guard) {
        reopenGuard = java.util.Objects.requireNonNull(guard);
    }

    private final RoomTypes roomTypes = new RoomTypes();

    public RoomRepository() {
        this(DatabaseConnection::getConnection, true);
    }

    /** SQL reference implementation for isolated H2 tests and legacy adapters. */
    public RoomRepository(ConnectionProvider connections) {
        this(connections, false);
    }

    public RoomRepository(ConnectionProvider connections, boolean routines) {
        this.connections = java.util.Objects.requireNonNull(connections);
        this.routines = routines;
        this.routineClient = new RoomRoutineClient(connections);
    }

    boolean usesRoutines() {
        return routines;
    }

    /** Recovery read only: proof of a previously committed, already-authorized exit. */
    StoredRoom resolvedExit(
            SessionPrincipal actor,
            String request,
            byte[] body,
            String instance,
            String epoch,
            String opaque)
            throws SQLException {
        try (var c = connections.getConnection();
                var q =
                        c.prepareStatement(
                                ROOM_SELECT
                                        + "JOIN MMR_Yeu_Cau_Phong q ON q.Ma_Phong=r.Ma_Phong WHERE"
                                        + " q.Ma_Phien=? AND q.Request_ID=? AND"
                                        + " q.Operation='EXIT_ROOM' AND q.Body_HMAC=? AND"
                                        + " q.Participant_Opaque_ID=x.Room_Opaque_ID AND"
                                        + " x.Instance_ID=? AND x.Server_Epoch=? AND"
                                        + " x.Room_Opaque_ID=?")) {
            q.setLong(1, actor.sessionId());
            q.setString(2, request);
            q.setBytes(3, body);
            q.setString(4, instance);
            q.setString(5, epoch);
            q.setString(6, opaque);
            try (var rows = q.executeQuery()) {
                return rows.next() ? room(rows) : null;
            }
        }
    }

    StoredRoom exit(
            SessionPrincipal actor,
            String requestId,
            byte[] body,
            String instance,
            String epoch,
            StoredRoom room,
            long membership,
            String mode,
            SessionPrincipal successor)
            throws SQLException {
        var reply =
                routineClient.invoke(
                        "mmr_exit_room_v1",
                        actor.sessionId(),
                        actor.userId(),
                        actor.tokenHash(),
                        requestId,
                        body,
                        instance,
                        epoch,
                        room.id(),
                        room.roomId(),
                        membership,
                        mode,
                        successor == null ? null : successor.sessionId(),
                        successor == null ? null : successor.userId(),
                        successor == null ? null : successor.tokenHash());
        return RoomRoutineClient.room(reply.result(), room.roomType());
    }

    server.auth.ConnectionProvider connections() {
        return connections;
    }

    void transferHost(long roomId, long nextHost) throws SQLException {
        transferHost(roomId, null, nextHost);
    }

    void transferHost(long roomId, String expectedOpaqueId, long nextHost) throws SQLException {
        transferHost(roomId, expectedOpaqueId, 0, nextHost, null, null, null);
    }

    void transferHost(
            long roomId,
            String opaque,
            long expectedHost,
            long nextHost,
            SessionPrincipal actor,
            SessionPrincipal target,
            Instant now)
            throws SQLException {
        transaction(
                connection -> {
                    if (actor != null) {
                        if (actor.sessionId() < target.sessionId()) {
                            lockSession(connection, actor, now);
                            lockSession(connection, target, now);
                        } else {
                            lockSession(connection, target, now);
                            lockSession(connection, actor, now);
                        }
                    }
                    StoredRoom room = loadRoomForUpdate(connection, roomId);
                    if (room == null || room.status() == RoomStatus.CLOSED)
                        throw new RoomException("ROOM_CLOSED");
                    if (opaque != null && !opaque.equals(room.roomId()))
                        throw new RoomException("STALE_ROOM");
                    if (expectedHost > 0 && expectedHost != room.hostId())
                        throw new RoomException("HOST_REQUIRED");
                    try (PreparedStatement query =
                            connection.prepareStatement(
                                    "SELECT Ma_Thanh_Vien_Phong FROM Thanh_Vien_Phong WHERE"
                                            + " Ma_Phong=? AND Ma_Nguoi_Dung=? AND Roi_Phong_Luc IS"
                                            + " NULL FOR UPDATE")) {
                        query.setLong(1, roomId);
                        query.setLong(2, nextHost);
                        try (ResultSet rows = query.executeQuery()) {
                            if (!rows.next()) throw new RoomException("PARTICIPANT_NOT_FOUND");
                        }
                    }
                    try (PreparedStatement query =
                            connection.prepareStatement(
                                    "UPDATE Phong_Hop SET Ma_Chu_Phong=? WHERE Ma_Phong=?")) {
                        query.setLong(1, nextHost);
                        query.setLong(2, roomId);
                        query.executeUpdate();
                    }
                    try (PreparedStatement query =
                            connection.prepareStatement(
                                    "UPDATE Thanh_Vien_Phong SET Vai_Tro=CASE WHEN Ma_Nguoi_Dung=?"
                                        + " THEN 'CHU_PHONG' ELSE 'THANH_VIEN' END WHERE Ma_Phong=?"
                                        + " AND Roi_Phong_Luc IS NULL")) {
                        query.setLong(1, nextHost);
                        query.setLong(2, roomId);
                        query.executeUpdate();
                    }
                    return null;
                });
    }

    public void checkSchema() throws SQLException {
        try (Connection connection = connections.getConnection();
                Statement statement = connection.createStatement()) {
            statement
                    .executeQuery(
                            "SELECT Ma_Phong, Room_Opaque_ID, Instance_ID, Server_Epoch, Ngay_Tao"
                                    + " FROM MMR_Phong_Van_Hanh WHERE 1=0")
                    .close();
            statement
                    .executeQuery(
                            "SELECT Ma_Phien, Request_ID, Operation, Body_HMAC, Result_Code,"
                                + " Ma_Phong, Ma_Thanh_Vien_Phong, Participant_Opaque_ID, Ngay_Tao,"
                                + " Het_Han_Luc FROM MMR_Yeu_Cau_Phong WHERE 1=0")
                    .close();
            if (routines) {
                statement.executeQuery("SELECT Loai_Phong FROM MMR_Phong_Van_Hanh WHERE 1=0").close();
                statement.executeQuery("SELECT Delivery_Id FROM Auth_Email_OTP WHERE 1=0").close();
                statement.executeQuery("SELECT Reminder_Version FROM MMR_Lich_Dat_Phong WHERE 1=0").close();
                try (var rows = statement.executeQuery("SELECT COUNT(*) FROM MMR_Server_Control WHERE Node_ID IN ('backend','sfu-01','sfu-02','stun')")) {
                    if (!rows.next() || rows.getInt(1) != 4) throw new SQLException("SERVER_CONTROL_NOT_READY");
                }
                try (ResultSet rows =
                        statement.executeQuery(
                                "SELECT COUNT(*) FROM information_schema.ROUTINES WHERE"
                                    + " ROUTINE_SCHEMA=DATABASE() AND ROUTINE_TYPE='PROCEDURE' AND"
                                    + " ROUTINE_NAME IN"
                                    + " ('mmr_create_room_v4','mmr_join_room_v2','mmr_exit_room_v1','mmr_internal_session_v1','mmr_internal_receipt_v1','mmr_internal_result_v1')")) {
                    if (!rows.next() || rows.getInt(1) != 6)
                        throw new SQLException("ROOM_ROUTINES_NOT_READY");
                }
            }
        }
    }

    /** Only marked rooms belonging to this instance are reconciled after a server restart. */
    public void reconcile(String instanceId, String epoch, Instant now) throws SQLException {
        transaction(
                connection -> {
                    List<Long> rooms = new ArrayList<>();
                    try (PreparedStatement statement =
                            connection.prepareStatement(
                                    "SELECT r.Ma_Phong FROM Phong_Hop r JOIN MMR_Phong_Van_Hanh x"
                                        + " ON x.Ma_Phong=r.Ma_Phong WHERE x.Instance_ID=? AND"
                                        + " x.Server_Epoch<>? AND r.Trang_Thai<>'DA_DONG' ORDER BY"
                                        + " r.Ma_Phong FOR UPDATE")) {
                        statement.setString(1, instanceId);
                        statement.setString(2, epoch);
                        try (ResultSet rows = statement.executeQuery()) {
                            while (rows.next()) rooms.add(rows.getLong(1));
                        }
                    }
                    for (long id : rooms) closeRoom(connection, id, now, "MAT_KET_NOI");
                    return null;
                });
    }

    String hostPinRecord(SessionPrincipal principal, String instanceId, String code, Instant now)
            throws SQLException {
        return transaction(connection -> {
            // Viewing room details does not acquire or transfer a meeting seat.
            lockSession(connection, principal, now);
            try (var query = connection.prepareStatement("""
                    SELECT r.Ma_PIN_Bam FROM Phong_Hop r
                    JOIN MMR_Phong_Van_Hanh x ON x.Ma_Phong=r.Ma_Phong
                    WHERE x.Instance_ID=? AND r.Ma_Phong_Tham_Gia=? AND r.Ma_Chu_Phong=?
                    """)) {
                query.setString(1, instanceId);
                query.setString(2, code);
                query.setLong(3, principal.userId());
                try (var rows = query.executeQuery()) {
                    if (!rows.next()) throw new RoomException("HOST_REQUIRED");
                    return rows.getString(1);
                }
            }
        });
    }

    private static void capacity(PreparedStatement statement, int index, RoomType type) throws SQLException {
        if (type == RoomType.PERSONAL) statement.setInt(index, 2);
        else statement.setNull(index, java.sql.Types.SMALLINT);
    }

    private void assign(Connection db, long id, String session, String sfu) throws SQLException {
        if (!routines || sfu == null) return;
        try (var q = db.prepareStatement("INSERT INTO Phan_Bo_Phong_SFU(Ma_Phong,Room_Opaque_ID,Ma_SFU) VALUES(?,?,?)")) {
            q.setLong(1,id);
            q.setString(2,session);
            q.setString(3,sfu);
            q.executeUpdate();
        }
    }

    void restoreRoute(StoredRoom room, server.admin.ServerFleet.Opening opening) throws SQLException {
        if (!routines || room == null || room.roomType() == RoomType.PERSONAL || room.status() == RoomStatus.CLOSED)
            return;
        try (var db = connections.getConnection();
                var q = db.prepareStatement("SELECT Ma_SFU FROM Phan_Bo_Phong_SFU WHERE Room_Opaque_ID=? AND Dang_Phan_Bo=1")) {
            q.setString(1,room.roomId());
            try (var row = q.executeQuery()) {
                if (!row.next()) throw new RoomException("REQUEST_ALREADY_ENDED");
                opening.restore(row.getString(1));
            }
        }
    }

    CreateResult create(
            SessionPrincipal principal,
            String requestId,
            byte[] bodyHash,
            String instance,
            String epoch,
            String roomId,
            String code,
            String name,
            String pinHash,
            String sfu,
            boolean locked,
            RoomType roomType,
            boolean admissionAllowed,
            Instant now, String displayType)
            throws SQLException {
        if (routines) {
            var reply =
                    routineClient.invoke(
                            "mmr_create_room_v4",
                            principal.sessionId(),
                            principal.userId(),
                            principal.tokenHash(),
                            requestId,
                            bodyHash,
                            instance,
                            epoch,
                            roomId,
                            code,
                            name,
                            pinHash,
                            locked, admissionAllowed, roomType.id, sfu, RoomTypes.validate(displayType));
            var stored = RoomRoutineClient.room(reply.result(), roomType);
            return new CreateResult(stored, reply.replay());
        }
        return transaction(
                connection -> {
                    lockSession(connection, principal, now);
                    requireCurrentJoinSession(connection, principal, now);
                    Receipt receipt =
                            receipt(connection, principal, requestId, "CREATE_ROOM", bodyHash, now);
                    if (receipt != null)
                        return new CreateResult(loadRoom(connection, receipt.roomId()), true);
                    if (!admissionAllowed) throw new RoomException("SERVER_CAPACITY");
                    long id;
                    try (PreparedStatement statement =
                            connection.prepareStatement(
                                    "INSERT INTO Phong_Hop (Ma_Phong_Tham_Gia, Ten_Phong,"
                                        + " Ma_PIN_Bam, Ma_Chu_Phong, Trang_Thai, Da_Khoa,"
                                        + " So_Nguoi_Toi_Da, Ngay_Tao, Ma_Loai_Phong) VALUES (?, ?, ?, ?, 'CHO',"
                                        + " ?, ?, ?, ?)",
                                    Statement.RETURN_GENERATED_KEYS)) {
                        statement.setString(1, code);
                        statement.setString(2, name);
                        statement.setString(3, pinHash);
                        statement.setLong(4, principal.userId());
                        statement.setBoolean(5, locked);
                        capacity(statement, 6, roomType);
                        timestamp(statement, 7, now);
                        statement.setInt(8, roomType.id);
                        statement.executeUpdate();
                        id = generated(statement);
                    }
                    try (PreparedStatement statement =
                            connection.prepareStatement(
                                    "INSERT INTO MMR_Phong_Van_Hanh (Ma_Phong, Room_Opaque_ID,"
                                        + " Instance_ID, Server_Epoch, Ngay_Tao) VALUES (?, ?, ?,"
                                        + " ?, ?)")) {
                        statement.setLong(1, id);
                        statement.setString(2, roomId);
                        statement.setString(3, instance);
                        statement.setString(4, epoch);
                        timestamp(statement, 5, now);
                        statement.executeUpdate();
                    }
                    roomTypes.store(connection, id, displayType);
                    completeReceipt(
                            connection,
                            principal,
                            requestId,
                            "CREATE_ROOM",
                            bodyHash,
                            id,
                            null,
                            null,
                            now);
                    // Return the persisted precision (MySQL/H2 timestamps may round sub-microsecond
                    // input).
                    return new CreateResult(loadRoom(connection, id), false);
                });
    }

    /**
     * A new opaque ID separates each meeting run while retaining the public room and its history.
     */
    CreateResult reopen(
            SessionPrincipal principal,
            String requestId,
            byte[] bodyHash,
            String instance,
            String epoch,
            String roomId,
            String identifier,
            server.admin.ServerFleet.Opening opening,
            boolean admissionAllowed,
            java.util.function.LongPredicate historyReady,
            Instant now)
            throws SQLException {
        return transaction(
                connection -> {
                    lockSession(connection, principal, now);
                    requireCurrentJoinSession(connection, principal, now);
                    Receipt receipt =
                            receipt(connection, principal, requestId, "REOPEN_ROOM", bodyHash, now);
                    if (receipt != null) {
                        StoredRoom previous = loadRoom(connection, receipt.roomId());
                        if (previous != null && !historyReady.test(previous.id()))
                            throw new RoomException("HISTORY_UNAVAILABLE");
                        if (previous == null
                                || !instance.equals(previous.instanceId())
                                || !epoch.equals(previous.epoch())
                                || previous.status() == RoomStatus.CLOSED
                                || !previous.roomId().equals(receipt.participantId()))
                            throw new RoomException("REQUEST_ALREADY_ENDED");
                        if (previous.hostId() != principal.userId())
                            throw new RoomException("HOST_REQUIRED");
                        return new CreateResult(previous, true);
                    }
                    StoredRoom previous;
                    String selector =
                            identifier.matches("[0-9]{1,19}")
                                    ? "r.Ma_Phong=?"
                                    : "r.Ma_Phong_Tham_Gia=?";
                    try (PreparedStatement statement =
                            connection.prepareStatement(
                                    ROOM_SELECT
                                            + "WHERE x.Instance_ID=? AND x.Server_Epoch NOT IN ('legacy','reserved')"
                                            + " AND "
                                            + selector
                                            + " FOR UPDATE")) {
                        statement.setString(1, instance);
                        if (identifier.matches("[0-9]{1,19}")) {
                            try {
                                statement.setLong(2, Long.parseLong(identifier));
                            } catch (NumberFormatException invalid) {
                                throw new RoomException("ROOM_NOT_FOUND");
                            }
                        } else statement.setString(2, identifier);
                        try (ResultSet rows = statement.executeQuery()) {
                            previous = rows.next() ? room(rows) : null;
                        }
                    }
                    if (previous == null) throw new RoomException("ROOM_NOT_FOUND");
                    if (previous.hostId() != principal.userId())
                        throw new RoomException("HOST_REQUIRED");
                    if (!historyReady.test(previous.id()))
                        throw new RoomException("HISTORY_UNAVAILABLE");
                    if (previous.status() != RoomStatus.CLOSED)
                        throw new RoomException("ROOM_ALREADY_ACTIVE");
                    reopenGuard.check(connection, previous.id());
                    if (!admissionAllowed) throw new RoomException("SERVER_CAPACITY");
                    String sfu = opening.choose(previous.roomType());
                    // End any stale history row defensively; a reopen never resurrects old
                    // membership.
                    try (PreparedStatement statement =
                            connection.prepareStatement(
                                    "UPDATE Thanh_Vien_Phong SET Roi_Phong_Luc=?,"
                                            + " Ly_Do_Roi='PHONG_DONG' WHERE Ma_Phong=? AND"
                                            + " Roi_Phong_Luc IS NULL")) {
                        timestamp(statement, 1, now);
                        statement.setLong(2, previous.id());
                        statement.executeUpdate();
                    }
                    try (PreparedStatement statement =
                            connection.prepareStatement(
                                    "UPDATE Phong_Hop SET Trang_Thai='CHO', Da_Khoa=FALSE,"
                                            + " Ngay_Dong=NULL WHERE Ma_Phong=?")) {
                        statement.setLong(1, previous.id());
                        statement.executeUpdate();
                    }
                    try (PreparedStatement statement =
                            connection.prepareStatement(
                                    "UPDATE MMR_Phong_Van_Hanh SET Room_Opaque_ID=?, Server_Epoch=?"
                                            + " WHERE Ma_Phong=?")) {
                        statement.setString(1, roomId);
                        statement.setString(2, epoch);
                        statement.setLong(3, previous.id());
                        statement.executeUpdate();
                    }
                    // This column is unused by reopen receipts and can retain the precise
                    // generation without a schema change.
                    completeReceipt(
                            connection,
                            principal,
                            requestId,
                            "REOPEN_ROOM",
                            bodyHash,
                            previous.id(),
                            null,
                            roomId,
                            now);
                    assign(connection, previous.id(), roomId, sfu);
                    return new CreateResult(
                            new StoredRoom(
                                    previous.id(),
                                    roomId,
                                    previous.joinCode(),
                                    previous.name(),
                                    previous.pinHash(),
                                    previous.hostId(),
                                    RoomStatus.READY,
                                    false,
                                    previous.capacity(),
                                    instance,
                                    epoch,
                                    previous.createdAt(), previous.roomType()),
                            false);
                });
    }

    JoinResult join(
            SessionPrincipal principal,
            String requestId,
            byte[] bodyHash,
            long roomId,
            String participantId,
            String instanceId,
            String epoch,
            Instant now)
            throws SQLException {
        return join(
                principal,
                requestId,
                bodyHash,
                roomId,
                null,
                participantId,
                instanceId,
                epoch,
                now, RoomType.MEETING);
    }

    JoinResult join(
            SessionPrincipal principal,
            String requestId,
            byte[] bodyHash,
            long roomId,
            String expectedOpaqueId,
            String participantId,
            String instanceId,
            String epoch,
            Instant now, RoomType type)
            throws SQLException {
        if (routines) {
            var reply =
                    routineClient.invoke(
                            "mmr_join_room_v2",
                            principal.sessionId(),
                            principal.userId(),
                            principal.tokenHash(),
                            requestId,
                            bodyHash,
                            instanceId,
                            epoch,
                            roomId,
                            expectedOpaqueId,
                            participantId,
                            true);
            var value = reply.result();
            return new JoinResult(
                    RoomRoutineClient.room(value, type),
                    value.get("membershipId").getAsLong(),
                    value.get("participantId").getAsString(),
                    reply.replay(),
                    value.get("membershipActive").getAsInt() != 0);
        }
        return transaction(
                connection -> {
                    lockSession(connection, principal, now);
                    requireCurrentJoinSession(connection, principal, now);
                    Receipt receipt =
                            receipt(connection, principal, requestId, "JOIN_ROOM", bodyHash, now);
                    if (receipt != null) {
                        StoredRoom existing = loadRoom(connection, receipt.roomId());
                        return new JoinResult(
                                existing,
                                receipt.membershipId(),
                                receipt.participantId(),
                                true,
                                membershipActive(connection, receipt.membershipId()));
                    }
                    StoredRoom room = loadRoomForUpdate(connection, roomId);
                    if (room == null
                            || !instanceId.equals(room.instanceId())
                            || !epoch.equals(room.epoch()))
                        throw new RoomException("ROOM_NOT_FOUND");
                    if (expectedOpaqueId != null && !expectedOpaqueId.equals(room.roomId()))
                        throw new RoomException("STALE_ROOM");
                    if (room.status() == RoomStatus.CLOSED) throw new RoomException("ROOM_CLOSED");
                    boolean host = room.hostId() == principal.userId();
                    if (!host && room.status() == RoomStatus.READY)
                        throw new RoomException("ROOM_NOT_STARTED");
                    if (!host && room.locked()) throw new RoomException("ROOM_LOCKED");
                    int count = 0;
                    try (PreparedStatement statement =
                            connection.prepareStatement(
                                    "SELECT Ma_Nguoi_Dung FROM Thanh_Vien_Phong WHERE Ma_Phong=?"
                                            + " AND Roi_Phong_Luc IS NULL")) {
                        statement.setLong(1, roomId);
                        try (ResultSet rows = statement.executeQuery()) {
                            while (rows.next()) {
                                count++;
                                if (rows.getLong(1) == principal.userId())
                                    throw new RoomException("ALREADY_JOINED");
                            }
                        }
                    }
                    if (room.roomType() == RoomType.PERSONAL && count >= 2)
                        throw new RoomException("ROOM_FULL");
                    long membership;
                    try (PreparedStatement statement =
                            connection.prepareStatement(
                                    "INSERT INTO Thanh_Vien_Phong (Ma_Phong, Ma_Nguoi_Dung,"
                                            + " Vai_Tro, Tham_Gia_Luc) VALUES (?, ?, ?, ?)",
                                    Statement.RETURN_GENERATED_KEYS)) {
                        statement.setLong(1, roomId);
                        statement.setLong(2, principal.userId());
                        statement.setString(3, host ? "CHU_PHONG" : "THANH_VIEN");
                        timestamp(statement, 4, now);
                        statement.executeUpdate();
                        membership = generated(statement);
                    }
                    try (PreparedStatement statement =
                            connection.prepareStatement(
                                    "UPDATE Phong_Hop SET Trang_Thai='DANG_HOAT_DONG' WHERE"
                                            + " Ma_Phong=?")) {
                        statement.setLong(1, roomId);
                        statement.executeUpdate();
                    }
                    completeReceipt(
                            connection,
                            principal,
                            requestId,
                            "JOIN_ROOM",
                            bodyHash,
                            roomId,
                            membership,
                            participantId,
                            now);
                    return new JoinResult(
                            room.withStatus(RoomStatus.ACTIVE),
                            membership,
                            participantId,
                            false,
                            true);
                });
    }

    void validateJoinSession(SessionPrincipal principal, Instant now) throws SQLException {
        transaction(
                connection -> {
                    lockSession(connection, principal, now);
                    requireCurrentJoinSession(connection, principal, now);
                    return null;
                });
    }

    /** Move an admitted account to its newer login without ending its durable room visit. */
    JoinResult replaceDevice(
            SessionPrincipal principal,
            String requestId,
            byte[] bodyHash,
            long roomId,
            String expectedOpaqueId,
            long membershipId,
            String participantId,
            String instanceId,
            String epoch,
            Instant now)
            throws SQLException {
        return transaction(
                connection -> {
                    lockSession(connection, principal, now);
                    requireCurrentJoinSession(connection, principal, now);
                    Receipt previous =
                            receipt(connection, principal, requestId, "JOIN_ROOM", bodyHash, now);
                    if (previous != null) {
                        if (previous.roomId() != roomId
                                || previous.membershipId() != membershipId
                                || !participantId.equals(previous.participantId()))
                            throw new RoomException("REQUEST_ALREADY_ENDED");
                        return new JoinResult(
                                loadRoom(connection, roomId),
                                membershipId,
                                participantId,
                                true,
                                membershipActive(connection, membershipId));
                    }
                    StoredRoom room = loadRoomForUpdate(connection, roomId);
                    if (room == null
                            || !instanceId.equals(room.instanceId())
                            || !epoch.equals(room.epoch()))
                        throw new RoomException("ROOM_NOT_FOUND");
                    if (!expectedOpaqueId.equals(room.roomId()))
                        throw new RoomException("STALE_ROOM");
                    if (room.status() == RoomStatus.CLOSED) throw new RoomException("ROOM_CLOSED");
                    try (PreparedStatement query =
                            connection.prepareStatement(
                                    "SELECT Ma_Nguoi_Dung, Ma_Phong, Roi_Phong_Luc FROM"
                                            + " Thanh_Vien_Phong WHERE Ma_Thanh_Vien_Phong=? FOR"
                                            + " UPDATE")) {
                        query.setLong(1, membershipId);
                        try (ResultSet rows = query.executeQuery()) {
                            if (!rows.next()
                                    || rows.getLong(1) != principal.userId()
                                    || rows.getLong(2) != roomId
                                    || rows.getTimestamp(3, utc()) != null)
                                throw new RoomException("REQUEST_ALREADY_ENDED");
                        }
                    }
                    completeReceipt(
                            connection,
                            principal,
                            requestId,
                            "JOIN_ROOM",
                            bodyHash,
                            roomId,
                            membershipId,
                            participantId,
                            now);
                    return new JoinResult(room, membershipId, participantId, false, true);
                });
    }

    /** Successful newer joins fence old room credentials, including after the new device leaves. */
    private static void requireCurrentJoinSession(
            Connection connection, SessionPrincipal principal, Instant now) throws SQLException {
        try (PreparedStatement query =
                connection.prepareStatement(
                        "SELECT r.Ma_Phien FROM MMR_Yeu_Cau_Phong r JOIN Phien_Dang_Nhap s ON"
                            + " s.Ma_Phien=r.Ma_Phien WHERE s.Ma_Nguoi_Dung=? AND r.Ma_Phien>? AND"
                            + " r.Operation='JOIN_ROOM' AND r.Result_Code='OK' AND"
                            + " r.Het_Han_Luc>?")) {
            query.setLong(1, principal.userId());
            query.setLong(2, principal.sessionId());
            timestamp(query, 3, now);
            try (ResultSet rows = query.executeQuery()) {
                if (rows.next()) throw new RoomException("DEVICE_REPLACED");
            }
        }
    }

    void leave(long membershipId, Instant now, String reason) throws SQLException {
        transaction(
                connection -> {
                    try (PreparedStatement statement =
                            connection.prepareStatement(
                                    "UPDATE Thanh_Vien_Phong SET Roi_Phong_Luc=?, Ly_Do_Roi=? WHERE"
                                            + " Ma_Thanh_Vien_Phong=? AND Roi_Phong_Luc IS NULL")) {
                        timestamp(statement, 1, now);
                        statement.setString(2, reason);
                        statement.setLong(3, membershipId);
                        statement.executeUpdate();
                    }
                    return null;
                });
    }

    void closeRoom(long roomId, String expectedOpaqueId, Instant now, String reason)
            throws SQLException {
        transaction(
                connection -> {
                    StoredRoom room = loadRoomForUpdate(connection, roomId);
                    if (room != null && room.roomId().equals(expectedOpaqueId))
                        closeRoom(connection, roomId, now, reason);
                    return null;
                });
    }

    void setLocked(long roomId, boolean locked) throws SQLException {
        setLocked(roomId, null, null, null, locked);
    }

    void setLocked(long roomId, String opaque, SessionPrincipal actor, Instant now, boolean locked)
            throws SQLException {
        transaction(
                connection -> {
                    if (actor != null) lockSession(connection, actor, now);
                    StoredRoom room = loadRoomForUpdate(connection, roomId);
                    if (room == null || room.status() == RoomStatus.CLOSED)
                        throw new RoomException("ROOM_CLOSED");
                    if (opaque != null && !opaque.equals(room.roomId()))
                        throw new RoomException("STALE_ROOM");
                    if (actor != null && actor.userId() != room.hostId())
                        throw new RoomException("HOST_REQUIRED");
                    try (PreparedStatement statement =
                            connection.prepareStatement(
                                    "UPDATE Phong_Hop SET Da_Khoa=? WHERE Ma_Phong=?")) {
                        statement.setBoolean(1, locked);
                        statement.setLong(2, roomId);
                        statement.executeUpdate();
                    }
                    return null;
                });
    }

    private static void closeRoom(Connection connection, long id, Instant now, String reason)
            throws SQLException {
        try (PreparedStatement statement =
                connection.prepareStatement(
                        "UPDATE Phong_Hop SET Trang_Thai='DA_DONG', Ngay_Dong=? WHERE Ma_Phong=?"
                                + " AND Trang_Thai<>'DA_DONG'")) {
            timestamp(statement, 1, now);
            statement.setLong(2, id);
            statement.executeUpdate();
        }
        try (PreparedStatement statement =
                connection.prepareStatement(
                        "UPDATE Thanh_Vien_Phong SET Roi_Phong_Luc=?, Ly_Do_Roi=? WHERE Ma_Phong=?"
                                + " AND Roi_Phong_Luc IS NULL")) {
            timestamp(statement, 1, now);
            statement.setString(2, reason);
            statement.setLong(3, id);
            statement.executeUpdate();
        }
    }

    private static void lockSession(Connection connection, SessionPrincipal principal, Instant now)
            throws SQLException {
        try (PreparedStatement statement =
                connection.prepareStatement(
                        "SELECT s.Ma_Nguoi_Dung, s.Token_Bam, s.Het_Han_Luc, s.Thu_Hoi_Luc,"
                            + " u.Trang_Thai FROM Phien_Dang_Nhap s JOIN Nguoi_Dung u ON"
                            + " u.Ma_Nguoi_Dung=s.Ma_Nguoi_Dung WHERE s.Ma_Phien=? FOR UPDATE")) {
            statement.setLong(1, principal.sessionId());
            try (ResultSet rows = statement.executeQuery()) {
                if (!rows.next()
                        || rows.getLong(1) != principal.userId()
                        || !principal.tokenHash().equals(rows.getString(2))
                        || !rows.getTimestamp(3, utc()).toInstant().isAfter(now)
                        || rows.getTimestamp(4, utc()) != null
                        || !"HOAT_DONG".equals(rows.getString(5)))
                    throw new RoomException("SESSION_INVALID");
            }
        }
    }

    private static Receipt receipt(
            Connection connection,
            SessionPrincipal principal,
            String requestId,
            String operation,
            byte[] bodyHash,
            Instant now)
            throws SQLException {
        try (PreparedStatement statement =
                connection.prepareStatement(
                        "SELECT Operation, Body_HMAC, Result_Code, Ma_Phong, Ma_Thanh_Vien_Phong,"
                                + " Participant_Opaque_ID, Het_Han_Luc FROM MMR_Yeu_Cau_Phong WHERE"
                                + " Ma_Phien=? AND Request_ID=? FOR UPDATE")) {
            statement.setLong(1, principal.sessionId());
            statement.setString(2, requestId);
            try (ResultSet rows = statement.executeQuery()) {
                if (rows.next()) {
                    if (!operation.equals(rows.getString(1))
                            || !MessageDigest.isEqual(bodyHash, rows.getBytes(2)))
                        throw new RoomException("REQUEST_ID_REUSED");
                    if (!rows.getTimestamp(7, utc()).toInstant().isAfter(now))
                        throw new RoomException("REQUEST_EXPIRED");
                    if (!"OK".equals(rows.getString(3)))
                        throw new RoomException("REQUEST_INCOMPLETE");
                    return new Receipt(rows.getLong(4), rows.getLong(5), rows.getString(6));
                }
            }
        }
        try (PreparedStatement statement =
                connection.prepareStatement(
                        "SELECT COUNT(*) FROM MMR_Yeu_Cau_Phong WHERE Ma_Phien=?")) {
            statement.setLong(1, principal.sessionId());
            try (ResultSet rows = statement.executeQuery()) {
                rows.next();
                if (rows.getInt(1) >= 1024) throw new RoomException("REQUEST_LIMIT");
            }
        }
        return null;
    }

    private static void completeReceipt(
            Connection connection,
            SessionPrincipal principal,
            String requestId,
            String operation,
            byte[] bodyHash,
            long roomId,
            Long membership,
            String participantId,
            Instant now)
            throws SQLException {
        try (PreparedStatement statement =
                connection.prepareStatement(
                        "INSERT INTO MMR_Yeu_Cau_Phong (Ma_Phien, Request_ID, Operation, Body_HMAC,"
                            + " Result_Code, Ma_Phong, Ma_Thanh_Vien_Phong, Participant_Opaque_ID,"
                            + " Ngay_Tao, Het_Han_Luc) VALUES (?, ?, ?, ?, 'OK', ?, ?, ?, ?, ?)")) {
            statement.setLong(1, principal.sessionId());
            statement.setString(2, requestId);
            statement.setString(3, operation);
            statement.setBytes(4, bodyHash);
            statement.setLong(5, roomId);
            if (membership == null) statement.setNull(6, java.sql.Types.BIGINT);
            else statement.setLong(6, membership);
            statement.setString(7, participantId);
            timestamp(statement, 8, now);
            timestamp(statement, 9, principal.expiresAt());
            statement.executeUpdate();
        }
    }

    private static boolean membershipActive(Connection connection, long membership)
            throws SQLException {
        try (PreparedStatement statement =
                connection.prepareStatement(
                        "SELECT Roi_Phong_Luc FROM Thanh_Vien_Phong WHERE Ma_Thanh_Vien_Phong=?")) {
            statement.setLong(1, membership);
            try (ResultSet rows = statement.executeQuery()) {
                return rows.next() && rows.getTimestamp(1, utc()) == null;
            }
        }
    }

    private static StoredRoom loadRoom(Connection connection, long id) throws SQLException {
        return loadRoom(connection, id, false);
    }

    private static StoredRoom loadRoomForUpdate(Connection connection, long id)
            throws SQLException {
        return loadRoom(connection, id, true);
    }

    private static StoredRoom loadRoom(Connection connection, long id, boolean lock)
            throws SQLException {
        try (PreparedStatement statement =
                connection.prepareStatement(
                        ROOM_SELECT + "WHERE r.Ma_Phong=?" + (lock ? " FOR UPDATE" : ""))) {
            statement.setLong(1, id);
            try (ResultSet rows = statement.executeQuery()) {
                return rows.next() ? room(rows) : null;
            }
        }
    }

    private static StoredRoom room(ResultSet rows) throws SQLException {
        RoomStatus status =
                switch (rows.getString(7)) {
                    case "CHO" -> RoomStatus.READY;
                    case "DANG_HOAT_DONG" -> RoomStatus.ACTIVE;
                    default -> RoomStatus.CLOSED;
                };
        return new StoredRoom(
                rows.getLong(1),
                rows.getString(2),
                rows.getString(3),
                rows.getString(4),
                rows.getString(5),
                rows.getLong(6),
                status,
                rows.getBoolean(8),
                rows.getInt(13) == RoomType.PERSONAL.id ? 2 : 0,
                rows.getString(10),
                rows.getString(11),
                rows.getTimestamp(12, utc()).toInstant().toString(), RoomType.byId(rows.getInt(13)));
    }


    boolean scheduleSchemaAvailable() throws SQLException {
        try (var connection = connections.getConnection();
                var statement = connection.createStatement()) {
            statement.executeQuery("SELECT Ma_Lich_Hen, Gui_Luc, Da_Gui_Luc FROM MMR_Lich_Dat_Phong WHERE 1=0").close();
            return true;
        } catch (SQLException failure) {
            if ("42S02".equals(failure.getSQLState())) return false;
            throw failure;
        }
    }

    List<ScheduledMeeting> schedules(long owner, String instance, Instant now)
            throws SQLException {
        try (var connection = connections.getConnection();
                var query = connection.prepareStatement("""
                        SELECT p.Ma_Phong_Tham_Gia, l.Tieu_De, l.Bat_Dau_Luc, x.Server_Epoch, p.Ma_PIN_Bam, p.Ma_Loai_Phong, %s
                        FROM Lich_Hen l JOIN MMR_Lich_Dat_Phong s USING (Ma_Lich_Hen)
                        JOIN Phong_Hop p ON p.Ma_Phong=l.Ma_Phong
                        JOIN MMR_Phong_Van_Hanh x ON x.Ma_Phong=p.Ma_Phong
                        WHERE l.Ma_Nguoi_Tao=? AND s.Instance_ID=? AND l.Ngay_Xoa IS NULL
                          AND l.Bat_Dau_Luc>? ORDER BY l.Bat_Dau_Luc
                        """.formatted(roomTypes.available(connection) ? "x.Loai_Phong" : "NULL"))) {
            query.setLong(1, owner);
            query.setString(2, instance);
            timestamp(query, 3, now.minus(ScheduleTimes.openWindow()));
            try (var rows = query.executeQuery()) {
                var meetings = new ArrayList<ScheduledMeeting>();
                while (rows.next()) {
                    Instant start = rows.getTimestamp(3, utc()).toInstant();
                    meetings.add(new ScheduledMeeting(
                            rows.getString(1), rows.getString(2), start.toString(),
                            "reserved".equals(rows.getString(4)), rows.getString(5) != null, java.util.Objects.requireNonNullElse(rows.getString(7), RoomType.byId(rows.getInt(6)).name())));
                }
                return meetings;
            }
        }
    }

    ScheduledMeeting reserve(
            SessionPrincipal principal, String requestId, String instance, String opaque,
            String code, String title, String pinHash, Instant start, Instant now,
            java.util.function.Predicate<String> samePin, String displayType) throws SQLException {
        return reserve(principal, requestId, instance, opaque, code, title, pinHash, start, now,
                samePin, RoomService.type(displayType), displayType);
    }

    ScheduledMeeting reserve(
            SessionPrincipal principal, String requestId, String instance, String opaque,
            String code, String title, String pinHash, Instant start, Instant now,
            java.util.function.Predicate<String> samePin) throws SQLException {
        return reserve(principal, requestId, instance, opaque, code, title, pinHash, start, now, samePin, RoomType.MEETING, null);
    }

    ScheduledMeeting reserve(
            SessionPrincipal principal, String requestId, String instance, String opaque,
            String code, String title, String pinHash, Instant start, Instant now,
            String roomType) throws SQLException {
        return reserve(principal, requestId, instance, opaque, code, title, pinHash, start, now,
                stored -> java.util.Objects.equals(pinHash, stored), RoomService.type(roomType), roomType);
    }

    ScheduledMeeting reserve(
            SessionPrincipal principal, String requestId, String instance, String opaque,
            String code, String title, String pinHash, Instant start, Instant now,
            java.util.function.Predicate<String> samePin, RoomType roomType, String displayType) throws SQLException {
        return transaction(connection -> {
            lockSession(connection, principal, now);
            try (var query = connection.prepareStatement("""
                    SELECT p.Ma_Phong_Tham_Gia, l.Tieu_De, l.Bat_Dau_Luc,
                           s.Instance_ID, x.Server_Epoch, p.Ma_PIN_Bam, p.Ma_Loai_Phong, %s
                    FROM MMR_Lich_Dat_Phong s JOIN Lich_Hen l USING (Ma_Lich_Hen)
                    JOIN Phong_Hop p ON p.Ma_Phong=l.Ma_Phong
                    JOIN MMR_Phong_Van_Hanh x ON x.Ma_Phong=p.Ma_Phong
                    WHERE s.Ma_Nguoi_Tao=? AND s.Request_ID=?
                    """.formatted(roomTypes.available(connection) ? "x.Loai_Phong" : "NULL"))) {
                query.setLong(1, principal.userId());
                query.setString(2, requestId);
                try (var rows = query.executeQuery()) {
                    if (rows.next()) {
                        if (!title.equals(rows.getString(2))
                                || !start.equals(rows.getTimestamp(3, utc()).toInstant())
                                || !instance.equals(rows.getString(4))
                                || !samePin.test(rows.getString(6))
                                || roomType.id != rows.getInt(7)
                                || (roomTypes.available(connection) && !java.util.Objects.equals(displayType, rows.getString(8))))
                            throw new RoomException("REQUEST_ID_REUSE");
                        return new ScheduledMeeting(rows.getString(1), title,
                                start.toString(),
                                "reserved".equals(rows.getString(5)), rows.getString(6) != null, java.util.Objects.requireNonNullElse(rows.getString(8), roomType.name()));
                    }
                }
            }
            if (!ScheduleTimes.canBook(start, now))
                throw new RoomException("SCHEDULE_SLOT_UNAVAILABLE");
            scheduleEmail(connection, principal.userId());
            try (var query = connection.prepareStatement("""
                    SELECT COUNT(*), COUNT(CASE WHEN Bat_Dau_Luc=? THEN 1 END)
                    FROM Lich_Hen WHERE Ma_Nguoi_Tao=? AND Ngay_Xoa IS NULL AND Bat_Dau_Luc>?
                    """)) {
                timestamp(query, 1, start);
                query.setLong(2, principal.userId());
                timestamp(query, 3, now.minus(ScheduleTimes.openWindow()));
                try (var rows = query.executeQuery()) {
                    rows.next();
                    if (rows.getInt(1) >= server.admin.AdminPolicy.value(common.admin.Limit.BOOKINGS)) throw new RoomException("SCHEDULE_LIMIT_EXCEEDED");
                    if (rows.getInt(2) != 0) throw new RoomException("SCHEDULE_TIME_CONFLICT");
                }
            }
            long room;
            try (var insert = connection.prepareStatement("""
                    INSERT INTO Phong_Hop (Ma_Phong_Tham_Gia, Ten_Phong, Ma_PIN_Bam, Ma_Chu_Phong,
                        Trang_Thai, Da_Khoa, So_Nguoi_Toi_Da, Ngay_Tao, Ma_Loai_Phong)
                    VALUES (?, ?, ?, ?, 'DA_DONG', FALSE, ?, ?, ?)
                    """, Statement.RETURN_GENERATED_KEYS)) {
                insert.setString(1, code);
                insert.setString(2, title);
                insert.setString(3, pinHash);
                insert.setLong(4, principal.userId());
                capacity(insert, 5, roomType);
                timestamp(insert, 6, now);
                insert.setInt(7, roomType.id);
                insert.executeUpdate();
                room = generated(insert);
            }
            try (var insert = connection.prepareStatement("""
                    INSERT INTO MMR_Phong_Van_Hanh (Ma_Phong, Room_Opaque_ID, Instance_ID, Server_Epoch, Ngay_Tao)
                    VALUES (?, ?, ?, 'reserved', ?)
                    """)) {
                insert.setLong(1, room);
                insert.setString(2, opaque);
                insert.setString(3, instance);
                timestamp(insert, 4, now);
                insert.executeUpdate();
            }
            long appointment;
            try (var insert = connection.prepareStatement("""
                    INSERT INTO Lich_Hen (Ma_Nguoi_Tao, Tieu_De, Bat_Dau_Luc, Lap_Lai, Ma_Phong)
                    VALUES (?, ?, ?, 'KHONG', ?)
                    """, Statement.RETURN_GENERATED_KEYS)) {
                insert.setLong(1, principal.userId());
                insert.setString(2, title);
                timestamp(insert, 3, start);
                insert.setLong(4, room);
                insert.executeUpdate();
                appointment = generated(insert);
            }
            try (var insert = connection.prepareStatement("""
                    INSERT INTO MMR_Lich_Dat_Phong (Ma_Lich_Hen, Ma_Nguoi_Tao, Request_ID, Instance_ID, Gui_Luc)
                    VALUES (?, ?, ?, ?, ?)
                    """)) {
                insert.setLong(1, appointment);
                insert.setLong(2, principal.userId());
                insert.setString(3, requestId);
                insert.setString(4, instance);
                timestamp(insert, 5, start.minus(ScheduleTimes.REMINDER_LEAD));
                insert.executeUpdate();
            }
            roomTypes.store(connection, room, displayType);
            return new ScheduledMeeting(code, title, start.toString(), true, pinHash != null, displayType == null ? roomType.name() : displayType);
        });
    }

    void replaceSchedulePin(SessionPrincipal principal, String instance, String code,
                            String previous, String replacement, Instant now) throws SQLException {
        transaction(connection -> {
            lockSession(connection, principal, now);
            try (var query = connection.prepareStatement("""
                    SELECT p.Ma_Phong, l.Bat_Dau_Luc, x.Server_Epoch
                    FROM Lich_Hen l JOIN MMR_Lich_Dat_Phong s USING (Ma_Lich_Hen)
                    JOIN Phong_Hop p ON p.Ma_Phong=l.Ma_Phong
                    JOIN MMR_Phong_Van_Hanh x ON x.Ma_Phong=p.Ma_Phong
                    WHERE p.Ma_Phong_Tham_Gia=? AND s.Instance_ID=? AND l.Ma_Nguoi_Tao=?
                      AND p.Ma_Chu_Phong=l.Ma_Nguoi_Tao AND l.Ngay_Xoa IS NULL FOR UPDATE
                    """)) {
                query.setString(1, code);
                query.setString(2, instance);
                query.setLong(3, principal.userId());
                try (var rows = query.executeQuery()) {
                    if (!rows.next()) throw new RoomException("SCHEDULE_NOT_FOUND");
                    if (!"reserved".equals(rows.getString(3))) throw new RoomException("SCHEDULE_ALREADY_OPENED");
                    if (!rows.getTimestamp(2, utc()).toInstant().isAfter(now)) throw new RoomException("SCHEDULE_EXPIRED");
                    try (var update = connection.prepareStatement(
                            "UPDATE Phong_Hop SET Ma_PIN_Bam=? WHERE Ma_Phong=? AND " +
                                    (previous == null ? "Ma_PIN_Bam IS NULL" : "Ma_PIN_Bam=?"))) {
                        update.setString(1, replacement);
                        update.setLong(2, rows.getLong(1));
                        if (previous != null) update.setString(3, previous);
                        if (update.executeUpdate() != 1) throw new RoomException("PIN_ALREADY_SET");
                    }
                }
            }
            return null;
        });
    }

    void changeSchedule(SessionPrincipal principal, String instance, String code, String title,
                        Instant start, Instant now, boolean cancel, String roomType) throws SQLException {
        transaction(connection -> {
            lockSession(connection, principal, now);
            scheduleEmail(connection, principal.userId());
            long appointment, room;
            try (var query = connection.prepareStatement("""
                    SELECT l.Ma_Lich_Hen, l.Ma_Phong, l.Bat_Dau_Luc, x.Server_Epoch
                    FROM Lich_Hen l JOIN MMR_Lich_Dat_Phong s USING (Ma_Lich_Hen)
                    JOIN Phong_Hop p ON p.Ma_Phong=l.Ma_Phong
                    JOIN MMR_Phong_Van_Hanh x ON x.Ma_Phong=l.Ma_Phong
                    WHERE p.Ma_Phong_Tham_Gia=? AND s.Instance_ID=? AND l.Ma_Nguoi_Tao=?
                    AND l.Ngay_Xoa IS NULL FOR UPDATE
                    """)) {
                query.setString(1, code);
                query.setString(2, instance);
                query.setLong(3, principal.userId());
                try (var rows = query.executeQuery()) {
                    if (!rows.next()) throw new RoomException("SCHEDULE_NOT_FOUND");
                    if (!"reserved".equals(rows.getString(4))) throw new RoomException("SCHEDULE_ALREADY_OPENED");
                    if (!rows.getTimestamp(3, utc()).toInstant().isAfter(now)) throw new RoomException("SCHEDULE_EXPIRED");
                    appointment = rows.getLong(1);
                    room = rows.getLong(2);
                }
            }
            if (cancel) {
                try (var query = connection.prepareStatement(
                        "UPDATE MMR_Lich_Dat_Phong SET Reminder_Version=Reminder_Version+1 WHERE Ma_Lich_Hen=?")) {
                    query.setLong(1, appointment);
                    query.executeUpdate();
                }
                try (var query = connection.prepareStatement("UPDATE Lich_Hen SET Ngay_Xoa=? WHERE Ma_Lich_Hen=?")) {
                    timestamp(query, 1, now);
                    query.setLong(2, appointment);
                    query.executeUpdate();
                }
                return null;
            }
            if (!ScheduleTimes.canBook(start, now)) throw new RoomException("SCHEDULE_SLOT_UNAVAILABLE");
            try (var query = connection.prepareStatement("""
                    SELECT Ma_Lich_Hen FROM Lich_Hen WHERE Ma_Nguoi_Tao=? AND Ngay_Xoa IS NULL
                    AND Ma_Lich_Hen<>? AND Bat_Dau_Luc=? FOR UPDATE
                    """)) {
                query.setLong(1, principal.userId());
                query.setLong(2, appointment);
                timestamp(query, 3, start);
                try (var rows = query.executeQuery()) {
                    if (rows.next()) throw new RoomException("SCHEDULE_TIME_CONFLICT");
                }
            }
            try (var query = connection.prepareStatement(
                    "UPDATE Lich_Hen SET Tieu_De=?, Bat_Dau_Luc=? WHERE Ma_Lich_Hen=?")) {
                query.setString(1, title);
                timestamp(query, 2, start);
                query.setLong(3, appointment);
                query.executeUpdate();
            }
            roomTypes.store(connection, room, roomType);
            if (roomType != null) try (var updateType=connection.prepareStatement("UPDATE Phong_Hop SET Ma_Loai_Phong=?,So_Nguoi_Toi_Da=? WHERE Ma_Phong=?")) {
                var type=RoomService.type(roomType);
                updateType.setInt(1,type.id); capacity(updateType, 2, type);
                updateType.setLong(3,room); updateType.executeUpdate();
            }
            try (var query = connection.prepareStatement("UPDATE Phong_Hop SET Ten_Phong=? WHERE Ma_Phong=?")) {
                query.setString(1, title);
                query.setLong(2, room);
                query.executeUpdate();
            }
            try (var query = connection.prepareStatement(
                    "UPDATE MMR_Lich_Dat_Phong SET Gui_Luc=?, Da_Gui_Luc=NULL, Reminder_Version=Reminder_Version+1 WHERE Ma_Lich_Hen=?")) {
                timestamp(query, 1, start.minus(ScheduleTimes.REMINDER_LEAD));
                query.setLong(2, appointment);
                query.executeUpdate();
            }
            return null;
        });
    }

    StoredRoom activateSchedule(
            SessionPrincipal principal, String instance, String epoch, String code,
            java.util.function.Predicate<String> pinMatches, boolean admissionAllowed, server.admin.ServerFleet.Opening opening, Instant now) throws SQLException {
        return transaction(connection -> {
            lockSession(connection, principal, now);
            requireCurrentJoinSession(connection, principal, now);
            long roomId;
            Instant start;
            try (var query = connection.prepareStatement("""
                    SELECT l.Ma_Phong, l.Bat_Dau_Luc
                    FROM Lich_Hen l JOIN MMR_Lich_Dat_Phong s USING (Ma_Lich_Hen)
                    JOIN Phong_Hop p ON p.Ma_Phong=l.Ma_Phong
                    WHERE p.Ma_Phong_Tham_Gia=? AND s.Instance_ID=? AND l.Ma_Nguoi_Tao=?
                      AND l.Ngay_Xoa IS NULL FOR UPDATE
                    """)) {
                query.setString(1, code);
                query.setString(2, instance);
                query.setLong(3, principal.userId());
                try (var rows = query.executeQuery()) {
                    if (!rows.next()) throw new RoomException("SCHEDULE_NOT_FOUND");
                    roomId = rows.getLong(1);
                    start = rows.getTimestamp(2, utc()).toInstant();
                }
            }
            StoredRoom room = loadRoomForUpdate(connection, roomId);
            if (room == null || room.hostId() != principal.userId())
                throw new RoomException("HOST_REQUIRED");
            if (room.pinHash() != null && !pinMatches.test(room.pinHash())) throw new RoomException("WRONG_PIN");
            if (epoch.equals(room.epoch()) && room.status() != RoomStatus.CLOSED) return room;
            if (!"reserved".equals(room.epoch())) throw new RoomException("SCHEDULE_ALREADY_OPENED");
            if (now.isBefore(start)) throw new RoomException("SCHEDULE_TOO_EARLY");
            if (!ScheduleTimes.canOpen(start, now)) throw new RoomException("SCHEDULE_EXPIRED");
            String sfu = opening.choose(room.roomType());
            if (!admissionAllowed) throw new RoomException("SERVER_CAPACITY");

            try (var update = connection.prepareStatement(
                    "UPDATE MMR_Phong_Van_Hanh SET Server_Epoch=? WHERE Ma_Phong=?")) {
                update.setString(1, epoch);
                update.setLong(2, room.id());
                update.executeUpdate();
            }
            try (var update = connection.prepareStatement(
                    "UPDATE Phong_Hop SET Trang_Thai='CHO', Ngay_Dong=NULL WHERE Ma_Phong=?")) {
                update.setLong(1, room.id());
                update.executeUpdate();
            }
            assign(connection, room.id(), room.roomId(), sfu);
            return loadRoom(connection, room.id());
        });
    }

    record Reminder(long appointment, long owner, String code, String title, Instant start,
                    String pinHash, long version) {
        String eventKey() {
            return "reminder-" + appointment + (version == 0 ? "" : "-" + version);
        }
    }

    Reminder claimReminder(String instance, Instant now) throws SQLException {
        return transaction(connection -> {
            Reminder reminder;
            try (var query = connection.prepareStatement("""
                    SELECT s.Ma_Lich_Hen, l.Ma_Nguoi_Tao, p.Ma_Phong_Tham_Gia, l.Tieu_De, l.Bat_Dau_Luc, p.Ma_PIN_Bam, s.Reminder_Version
                    FROM MMR_Lich_Dat_Phong s JOIN Lich_Hen l USING (Ma_Lich_Hen)
                    JOIN Phong_Hop p ON p.Ma_Phong=l.Ma_Phong
                    WHERE s.Instance_ID=? AND s.Da_Gui_Luc IS NULL AND s.Gui_Luc>? AND s.Gui_Luc<=?
                      AND l.Bat_Dau_Luc>? AND l.Ngay_Xoa IS NULL
                    ORDER BY s.Gui_Luc LIMIT 1 FOR UPDATE SKIP LOCKED
                    """)) {
                query.setString(1, instance);
                timestamp(query, 2, now.minus(ScheduleTimes.REMINDER_LEAD));
                timestamp(query, 3, now);
                timestamp(query, 4, now);
                try (var rows = query.executeQuery()) {
                    if (!rows.next()) return null;
                    reminder = new Reminder(rows.getLong(1), rows.getLong(2), rows.getString(3),
                            rows.getString(4), rows.getTimestamp(5, utc()).toInstant(), rows.getString(6), rows.getLong(7));
                }
            }
            try (var update = connection.prepareStatement(
                    "UPDATE MMR_Lich_Dat_Phong SET Gui_Luc=? WHERE Ma_Lich_Hen=?")) {
                timestamp(update, 1, now.plusSeconds(60));
                update.setLong(2, reminder.appointment());
                update.executeUpdate();
            }
            return reminder;
        });
    }

    String reminderEmail(long owner) throws SQLException {
        return transaction(connection -> scheduleEmail(connection, owner));
    }

    private static String scheduleEmail(Connection connection, long owner) throws SQLException {
        String email;
        try (var query = connection.prepareStatement(
                "SELECT Email FROM Nguoi_Dung WHERE Ma_Nguoi_Dung=? AND Trang_Thai='HOAT_DONG' FOR UPDATE")) {
            query.setLong(1, owner);
            try (var rows = query.executeQuery()) {
                email = rows.next() ? rows.getString(1) : null;
            }
        }
        if (!EmailOtpService.isEmailVerified(connection, owner, email))
            throw new RoomException("SCHEDULE_EMAIL_REQUIRED");
        return email;
    }

    boolean currentReminder(Reminder reminder) throws SQLException {
        try (var connection = connections.getConnection();
                var query = connection.prepareStatement("""
                        SELECT 1 FROM MMR_Lich_Dat_Phong s JOIN Lich_Hen l USING (Ma_Lich_Hen)
                        WHERE s.Ma_Lich_Hen=? AND s.Reminder_Version=? AND s.Da_Gui_Luc IS NULL
                          AND l.Ngay_Xoa IS NULL
                        """)) {
            query.setLong(1, reminder.appointment());
            query.setLong(2, reminder.version());
            try (var rows = query.executeQuery()) { return rows.next(); }
        }
    }

    void completeReminder(Reminder reminder, Instant now) throws SQLException {
        try (var connection = connections.getConnection();
                var update = connection.prepareStatement("""
                        UPDATE MMR_Lich_Dat_Phong SET Da_Gui_Luc=?
                        WHERE Ma_Lich_Hen=? AND Reminder_Version=? AND Da_Gui_Luc IS NULL
                        """)) {
            timestamp(update, 1, now);
            update.setLong(2, reminder.appointment());
            update.setLong(3, reminder.version());
            update.executeUpdate();
        }
    }

    private static long generated(PreparedStatement statement) throws SQLException {
        try (ResultSet keys = statement.getGeneratedKeys()) {
            if (!keys.next()) throw new SQLException("Generated key unavailable");
            return keys.getLong(1);
        }
    }

    private <T> T transaction(SqlTask<T> task) throws SQLException {
        try (Connection connection = connections.getConnection()) {
            connection.setAutoCommit(false);
            try {
                T value = task.execute(connection);
                connection.commit();
                return value;
            } catch (SQLException | RuntimeException failure) {
                try {
                    connection.rollback();
                } catch (SQLException cleanup) {
                    failure.addSuppressed(cleanup);
                }
                throw failure;
            }
        }
    }

    private static void timestamp(PreparedStatement statement, int index, Instant value)
            throws SQLException {
        statement.setTimestamp(index, Timestamp.from(value), utc());
    }

    private static Calendar utc() {
        return Calendar.getInstance(TimeZone.getTimeZone("UTC"));
    }

    private interface SqlTask<T> {
        T execute(Connection connection) throws SQLException;
    }

    record StoredRoom(
            long id,
            String roomId,
            String joinCode,
            String name,
            String pinHash,
            long hostId,
            RoomStatus status,
            boolean locked,
            int capacity,
            String instanceId,
            String epoch,
            String createdAt, RoomType roomType) {
        StoredRoom withHost(long value) {
            return new StoredRoom(
                    id,
                    roomId,
                    joinCode,
                    name,
                    pinHash,
                    value,
                    status,
                    locked,
                    capacity,
                    instanceId,
                    epoch,
                    createdAt, roomType);
        }

        StoredRoom withStatus(RoomStatus value) {
            return new StoredRoom(
                    id,
                    roomId,
                    joinCode,
                    name,
                    pinHash,
                    hostId,
                    value,
                    locked,
                    capacity,
                    instanceId,
                    epoch,
                    createdAt, roomType);
        }

        StoredRoom withLock(boolean value) {
            return new StoredRoom(
                    id,
                    roomId,
                    joinCode,
                    name,
                    pinHash,
                    hostId,
                    status,
                    value,
                    capacity,
                    instanceId,
                    epoch,
                    createdAt, roomType);
        }

        @Override
        public String toString() {
            return "StoredRoom[status=" + status + ", capacity=" + capacity + "]";
        }
    }

    record CreateResult(StoredRoom room, boolean replay) {}

    record JoinResult(
            StoredRoom room,
            long membershipId,
            String participantId,
            boolean replay,
            boolean active) {}

    private record Receipt(long roomId, long membershipId, String participantId) {}
}
