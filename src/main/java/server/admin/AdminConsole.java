package server.admin;

import static server.admin.AdminPolicy.text;

import com.google.gson.*;

import common.signaling.SignalException;

import server.auth.JakartaOtpMailSender;
import server.meeting.RoomService;
import server.signalingapi.SignalingServer;

import java.sql.*;
import java.util.*;
import java.util.concurrent.*;

public final class AdminConsole implements AutoCloseable {
    private final RoomService rooms;
    private final Runnable changed;
    private final HostMonitor probe = new HostMonitor();
    private final Dashboard dashboard = new Dashboard();
    private final AdminEffects effects;
    private final ScheduledExecutorService worker =
            Executors.newSingleThreadScheduledExecutor(
                    Thread.ofPlatform().daemon().name("admin-housekeeping").factory());
    private final ExecutorService mailWorker = Executors.newSingleThreadExecutor(
            Thread.ofPlatform().daemon().name("resource-alert-mail").factory());
    private SignalingServer server;
    private boolean started;
    private volatile boolean noticeActive;

    public AdminConsole(RoomService rooms, Runnable changed) {
        this.rooms = rooms;
        this.changed = changed;
        effects = new AdminEffects(rooms.connectionProvider(), java.nio.file.Path.of("storage", "effects"));
    }

    public JsonObject effectRequest(String action, JsonObject body, server.auth.SessionPrincipal actor,
            String connection, int maxFrame) throws SQLException, SignalException {
        if (!started) throw new SignalException("ADMIN_UNAVAILABLE");
        return effects.request(action, body, actor, connection, maxFrame);
    }

    public void discardUpload(String connection) {
        effects.images.discard(connection);
    }

    public void start(SignalingServer signaling, String alertRecipient) throws SQLException {
        server = signaling;
        try (var db = rooms.connectionProvider().getConnection()) {
            AdminPolicy.publish(AdminPolicy.read(db));
            if (rooms.usesRoomRoutines()) {
                try (var q = db.createStatement();
                        var rows = q.executeQuery("SELECT Node_ID,Paused,Revision FROM MMR_Server_Control")) {
                    while (rows.next()) {
                        String id = rows.getString(1);
                        if (ServerFleet.IDS.contains(id))
                            rooms.fleet().manual(id, rows.getBoolean(2), rows.getLong(3));
                    }
                }
            }
        } catch (SQLException e) {
            if (rooms.usesRoomRoutines() || !"42S02".equals(e.getSQLState())) throw e;
            System.err.println("ADMIN_DISABLED: apply scripts/015-desktop-admin.sql");
            return;
        }
        var alerts = new ResourceMailAlerts(alertRecipient, mailWorker,
                new JakartaOtpMailSender()::deliver, ResourceMailAlerts::configuredMbps);
        // Evaluate the first sample before the public listeners can accept a room.
        rooms.fleet().record("backend", probe.sample());
        if (alerts.enabled()) alerts.review(HostMonitor.hosts());
        started = true;
        worker.scheduleWithFixedDelay(
                () -> {
                    try {
                        rooms.fleet().record("backend", probe.sample());
                        if (alerts.enabled()) alerts.review(HostMonitor.hosts());
                    } catch (RuntimeException failure) {
                        System.err.println("MONITOR_FAILED " + failure.getClass().getSimpleName());
                    }
                    boolean active = AdminPolicy.active(AdminPolicy.snapshot());
                    if (active != noticeActive) {
                        noticeActive = active;
                        server.appChanged();
                    }
                },
                5,
                5,
                TimeUnit.SECONDS);
        worker.scheduleWithFixedDelay(this::housekeeping, 5, 60, TimeUnit.SECONDS);
    }

    private void housekeeping() {
        effects.images.expire();
        try (var db = rooms.connectionProvider().getConnection()) {
            var online = server.onlineUsers();
            if (!online.isEmpty()) {
                try (var q =
                        db.prepareStatement(
                                """
INSERT INTO MMR_Last_Seen(User_Id,Seen_At) VALUES (?,UTC_TIMESTAMP())
ON DUPLICATE KEY UPDATE Seen_At=UTC_TIMESTAMP()
""")) {
                    for (long id : online) {
                        q.setLong(1, id);
                        q.addBatch();
                    }
                    q.executeBatch();
                }
            }
            if (RoomTrash.collect(db) > 0) {
                dashboard.invalidate();
                changed.run();
            }
            try {
                effects.images.retryCleanup(db);
            } catch (SQLException failure) {
                if (!"42S02".equals(failure.getSQLState())) throw failure;
            }
        } catch (SQLException e) {
            System.err.println("ADMIN_CLEANUP_FAILED " + e.getSQLState());
        }
    }

    private synchronized void admission(Connection db, long user, JsonObject body)
            throws SQLException, SignalException {
        String id = text(body, "id");
        if (!ServerFleet.IDS.contains(id) || !body.has("paused") || !body.get("paused").isJsonPrimitive()
                || !body.getAsJsonPrimitive("paused").isBoolean() || !body.has("revision")
                || !body.get("revision").isJsonPrimitive() || !body.getAsJsonPrimitive("revision").isNumber())
            throw new SignalException("INVALID_REQUEST");
        boolean paused = body.get("paused").getAsBoolean();
        long revision = body.get("revision").getAsLong();
        db.setAutoCommit(false);
        try (var q = db.prepareStatement(
                "UPDATE MMR_Server_Control SET Paused=?,Revision=Revision+1 WHERE Node_ID=? AND Revision=?")) {
            q.setBoolean(1, paused);
            q.setString(2, id);
            q.setLong(3, revision);
            if (q.executeUpdate() != 1) throw new SignalException("STALE_SETTINGS");
            log(db, user, paused ? "Ngừng nhận mới" : "Mở nhận lại", id);
            db.commit();
            rooms.fleet().manual(id, paused, revision + 1);
        } catch (Exception failure) {
            db.rollback();
            throw failure;
        } finally {
            db.setAutoCommit(true);
        }
    }

    public JsonObject request(Connection db, long user, String action, JsonObject b)
            throws SQLException, SignalException {
        if (!started) throw new SignalException("ADMIN_UNAVAILABLE");
        var out = new JsonObject();
        switch (action) {
            case "APP_PROFILE" -> {
                out = AdminPolicy.snapshot();
                out.addProperty("maintenance", AdminPolicy.active(out));
                try (var q =
                        db.prepareStatement("SELECT 1 FROM Quan_Tri_Vien WHERE Ma_Nguoi_Dung=?")) {
                    q.setLong(1, user);
                    try (var rows = q.executeQuery()) {
                        out.addProperty("admin", rows.next());
                    }
                }
            }
            case "ADMIN_LIVE", "ADMIN_OVERVIEW" -> {
                if (action.equals("ADMIN_OVERVIEW")) {
                    var unit = text(b, "unit");
                    if (!Set.of("DAY", "WEEK", "MONTH", "YEAR").contains(unit))
                        throw new SignalException("INVALID_REQUEST");
                    out = dashboard.read(db, unit);
                }
                out.addProperty("online", server.onlineUsers().size());
                out.addProperty("meeting", rooms.onlineParticipants());
                var activity = rooms.roomActivity();
                out.addProperty("activeRooms", activity.open());
                out.addProperty("peakRooms", activity.peak());
                out.addProperty("waiting", activity.waiting());
                out.add("hosts", rooms.fleet().status());
            }
            case "ADMIN_ADMISSION" -> {
                admission(db, user, b);
                out.add("hosts", rooms.fleet().status());
            }
            case "ADMIN_DRAFT", "ADMIN_SAVE", "ADMIN_SYNC_PREVIEW", "ADMIN_SYNC" -> {
                try {
                    switch (action) {
                        case "ADMIN_DRAFT" -> out = AdminPolicy.read(db, true);
                        case "ADMIN_SAVE" -> save(db, user, b);
                        case "ADMIN_SYNC_PREVIEW" -> out = publication(db, false);
                        case "ADMIN_SYNC" -> out = publish(db, user, b);
                    }
                } catch (SQLException failure) {
                    if ("42S02".equals(failure.getSQLState()))
                        throw new SignalException("PUBLISH_SCHEMA_REQUIRED");
                    throw failure;
                }
            }
            case "ADMIN_PURGE" -> {
                var ids = new TreeSet<Long>();
                if (!b.has("ids") || !b.get("ids").isJsonArray())
                    throw new SignalException("INVALID_REQUEST");
                for (var id : b.getAsJsonArray("ids"))
                    ids.add(id.getAsBigDecimal().longValueExact());
                db.setAutoCommit(false);
                try {
                    RoomTrash.purge(db, ids);
                    log(db, user, "Xóa vĩnh viễn", "Mã trong thùng rác " + ids);
                    db.commit();
                } catch (Exception e) {
                    db.rollback();
                    throw e;
                } finally {
                    db.setAutoCommit(true);
                }
                dashboard.invalidate();
                changed.run();
            }
            case "FEEDBACK_NEW" -> {
                String detail = required(b, "detail", 1500),
                        kind = required(b, "kind", 20),
                        image = text(b, "image");
                if (!Set.of("BUG", "IDEA", "HELP").contains(kind))
                    throw new SignalException("INVALID_REQUEST");
                if (!image.isEmpty()) AdminPolicy.checkImage(image);
                try (var q =
                        db.prepareStatement(
                                "INSERT INTO MMR_Feedback(Owner_Id,Kind,Detail,Image_Data) VALUES"
                                    + " (?,?,?,?)")) {
                    q.setLong(1, user);
                    q.setString(2, kind);
                    q.setString(3, detail);
                    q.setString(4, image.isEmpty() ? null : image);
                    q.executeUpdate();
                }
                dashboard.invalidate();
            }
            case "ADMIN_REPLY" -> reply(db, user, b);
            case "ADMIN_IMAGE" -> {
                try (var q =
                        db.prepareStatement("SELECT Image_Data FROM MMR_Feedback WHERE Id=?")) {
                    q.setLong(1, b.get("id").getAsLong());
                    try (var row = q.executeQuery()) {
                        if (row.next()) out.addProperty("image", row.getString(1));
                    }
                }
            }
            case "ADMIN_TRASH", "ADMIN_LOG", "ADMIN_FEEDBACK", "MY_FEEDBACK" ->
                    out = list(db, user, action, b);
            default -> throw new SignalException("UNKNOWN_OPERATION");
        }
        return out;
    }

    private synchronized void save(Connection db, long user, JsonObject patch)
            throws SQLException, SignalException {
        if (!patch.has("revision")) throw new SignalException("INVALID_REQUEST");
        var data = AdminPolicy.read(db, true);
        long revision = patch.get("revision").getAsLong();
        if (revision != data.get("revision").getAsLong())
            throw new SignalException("STALE_SETTINGS");
        patch.entrySet().forEach(e -> data.add(e.getKey(), e.getValue()));
        AdminPolicy.validate(data);
        data.remove("revision");
        db.setAutoCommit(false);
        try (var q =
                db.prepareStatement(
                        "UPDATE MMR_Admin_Settings SET Data_Json=?,Revision=Revision+1 WHERE Id=2"
                            + " AND Revision=?")) {
            q.setString(1, data.toString());
            q.setLong(2, revision);
            if (q.executeUpdate() != 1) throw new SignalException("STALE_SETTINGS");
            var keys = new TreeSet<>(patch.keySet());
            keys.remove("revision");
            log(
                    db,
                    user,
                    "Lưu bản nháp cấu hình",
                    String.join(", ", keys)
                            + (patch.has("version") ? " · " + text(data, "version") : ""));
            db.commit();
        } catch (Exception e) {
            db.rollback();
            throw e;
        } finally {
            db.setAutoCommit(true);
        }
    }

    // A confirmation covers the exact shared draft the administrator reviewed, including other editors.
    private static JsonObject publication(Connection db, boolean lock) throws SQLException {
        var result = new JsonObject();
        var ticket = new JsonObject();
        var changes = new JsonArray();
        var active = AdminPolicy.read(db, false, lock);
        var draft = AdminPolicy.read(db, true, lock);
        ticket.add("draft", draft.get("revision"));
        ticket.add("active", active.get("revision"));
        for (String key : new TreeSet<>(draft.keySet()))
            if (!key.equals("revision") && !draft.get(key).equals(active.get(key))) changes.add(key);
        try (var s = db.createStatement();
                var rows = s.executeQuery("""
                        SELECT g.Loai,g.Phien_Ban,p.Revision FROM MMR_Nhom_Hieu_Ung g
                        JOIN MMR_Effect_Release p ON p.Loai=g.Loai ORDER BY g.Loai
                        """ + (lock ? " FOR UPDATE" : ""))) {
            while (rows.next()) {
                String kind = rows.getString(1);
                ticket.addProperty(kind, rows.getLong(2));
                ticket.addProperty("published" + kind, rows.getLong(3));
                if (rows.getLong(2) != rows.getLong(3)) changes.add(kind);
            }
        }
        for (String kind : common.admin.EffectOptions.KINDS)
            if (!ticket.has(kind)) throw new SQLException("MISSING_RELEASE", "42S02");
        result.add("ticket", ticket);
        result.add("changes", changes);
        result.addProperty("theme", text(draft, "theme"));
        for (var limit : common.admin.Limit.values())
            if (draft.has(limit.name())) result.add(limit.name(), draft.get(limit.name()));
        result.addProperty("mode", text(draft, "mode"));
        result.addProperty("name", text(draft, "name"));
        result.addProperty("version", text(draft, "version"));
        result.addProperty("webVersion", text(draft, "webVersion"));
        return result;
    }

    private synchronized JsonObject publish(Connection db, long user, JsonObject request)
            throws SQLException, SignalException {
        db.setAutoCommit(false);
        JsonObject draft;
        JsonObject preview;
        boolean catalog = false;
        try {
            preview = publication(db, true);
            if (!preview.get("ticket").equals(request.get("ticket")))
                throw new SignalException("STALE_SETTINGS");
            var changes = preview.getAsJsonArray("changes");
            if (changes.isEmpty()) throw new SignalException("NOTHING_TO_SYNC");
            draft = AdminPolicy.read(db, true);
            AdminPolicy.validate(draft);
            for (String kind : common.admin.EffectOptions.KINDS) {
                if (!changes.contains(new JsonPrimitive(kind))) continue;
                catalog = true;
                try (var remove = db.prepareStatement("DELETE FROM MMR_Effect_Public WHERE Loai=?");
                        var copy = db.prepareStatement("""
                                INSERT INTO MMR_Effect_Public (Ma_Hieu_Ung,Loai,Ten,Cau_Hinh,Ten_Tep,Thu_Tu)
                                SELECT Ma_Hieu_Ung,Loai,Ten,Cau_Hinh,Ten_Tep,Thu_Tu FROM MMR_Hieu_Ung
                                WHERE Loai=? AND Hien_Thi=TRUE
                                """);
                        var version = db.prepareStatement("UPDATE MMR_Effect_Release SET Revision=? WHERE Loai=?")) {
                    remove.setString(1, kind);
                    remove.executeUpdate();
                    copy.setString(1, kind);
                    copy.executeUpdate();
                    version.setLong(1, preview.getAsJsonObject("ticket").get(kind).getAsLong());
                    version.setString(2, kind);
                    version.executeUpdate();
                }
            }
            try (var s = db.prepareStatement("UPDATE MMR_Admin_Settings SET Revision=?,Data_Json=? WHERE Id=1")) {
                var data = draft.deepCopy();
                s.setLong(1, data.remove("revision").getAsLong());
                s.setString(2, data.toString());
                s.executeUpdate();
            }
            log(db, user, "Đồng bộ hệ thống", changes.toString());
            db.commit();
        } catch (Exception failure) {
            db.rollback();
            throw failure;
        } finally {
            db.setAutoCommit(true);
        }
        AdminPolicy.publish(draft);
        noticeActive = AdminPolicy.active(draft);
        server.appChanged();
        if (catalog) server.effectsChanged();
        return preview;
    }

    private static String required(JsonObject b, String key, int max) throws SignalException {
        String s = text(b, key);
        if (s.isEmpty() || s.length() > max) throw new SignalException("INVALID_REQUEST");
        return s;
    }

    private void reply(Connection db, long user, JsonObject b)
            throws SQLException, SignalException {
        long id = b.get("id").getAsLong();
        String status = required(b, "state", 16), reply = text(b, "reply");
        if (!Set.of("OPEN", "WORKING", "DONE").contains(status) || reply.length() > 600)
            throw new SignalException("INVALID_REQUEST");
        Runnable afterCommit = null;
        db.setAutoCommit(false);
        try (var query =
                        db.prepareStatement(
                                "SELECT Owner_Id, Reply FROM MMR_Feedback WHERE Id=? FOR UPDATE");
                var q = db.prepareStatement("UPDATE MMR_Feedback SET State=?,Reply=? WHERE Id=?")) {
            query.setLong(1, id);
            try (var row = query.executeQuery()) {
                if (!row.next()) throw new SignalException("INVALID_REQUEST");
                if (!reply.isEmpty() && !reply.equals(row.getString(2))) {
                    afterCommit = rooms.inbox().enqueue(db, row.getLong(1), "SUPPORT",
                            "Phản hồi #" + id + " · " + reply, null);
                }
            }
            q.setString(1, status);
            q.setString(2, reply);
            q.setLong(3, id);
            q.executeUpdate();
            log(db, user, "Phản hồi #" + id, status);
            db.commit();
        } catch (Exception e) {
            db.rollback();
            throw e;
        } finally {
            db.setAutoCommit(true);
        }
        dashboard.invalidate();
        if (afterCommit != null) afterCommit.run();
    }

    static void log(Connection db, long user, String name, String detail)
            throws SQLException {
        try (var q =
                db.prepareStatement(
                        "INSERT INTO MMR_Admin_Log(Actor,Action_Name,Detail) VALUES (?,?,?)")) {
            q.setLong(1, user);
            q.setString(2, name);
            q.setString(3, detail);
            q.executeUpdate();
        }
    }

    private static JsonObject list(Connection db, long user, String action, JsonObject b)
            throws SQLException, SignalException {
        boolean feedback = action.endsWith("FEEDBACK");
        int size = feedback ? 8 : 50;
        var params = new ArrayList<Object>();
        params.add(b.has("before") ? b.get("before").getAsLong() : Long.MAX_VALUE);
        String sql =
                switch (action) {
                    case "ADMIN_LOG" ->
                            "SELECT t.Id,t.Action_Name,t.Detail,t.Created_At,u.Ten_Hien_Thi FROM"
                                + " MMR_Admin_Log t JOIN Nguoi_Dung u ON u.Ma_Nguoi_Dung=t.Actor"
                                + " WHERE t.Id<?";
                    case "ADMIN_TRASH" ->
                            "SELECT t.Id,p.Ten_Phong,t.Schedule_Id,t.Trashed_At,u.Ten_Hien_Thi FROM"
                                + " MMR_Admin_Trash t JOIN Phong_Hop p ON p.Ma_Phong=t.Room_Id JOIN"
                                + " Nguoi_Dung u ON u.Ma_Nguoi_Dung=p.Ma_Chu_Phong WHERE t.Id<?";
                    default ->
                            "SELECT"
                                + " t.Id,t.Kind,t.Detail,t.Created_At,u.Ten_Hien_Thi,t.State,t.Reply,t.Image_Data"
                                + " IS NOT NULL FROM MMR_Feedback t JOIN Nguoi_Dung u ON"
                                + " u.Ma_Nguoi_Dung=t.Owner_Id WHERE t.Id<?";
                };
        if (action.equals("MY_FEEDBACK")) {
            sql += " AND t.Owner_Id=?";
            params.add(user);
        } else if (feedback) {
            for (String key : List.of("state", "kind"))
                if (!text(b, key).isEmpty()) {
                    sql += key.equals("state") ? " AND t.State=?" : " AND t.Kind=?";
                    params.add(text(b, key));
                }
            if (!text(b, "search").isEmpty()) {
                sql += " AND (t.Detail LIKE ? OR u.Ten_Hien_Thi LIKE ?)";
                String search = "%" + required(b, "search", 100) + "%";
                params.add(search);
                params.add(search);
            }
        }
        var result = new JsonObject();
        var items = new JsonArray();
        try (var q = db.prepareStatement(sql + " ORDER BY t.Id DESC LIMIT ?")) {
            int index = 1;
            for (Object p : params) q.setObject(index++, p);
            q.setInt(index, size + 1);
            q.setQueryTimeout(3);
            try (var rows = q.executeQuery()) {
                while (rows.next()) {
                    if (items.size() == size) {
                        result.addProperty("more", true);
                        break;
                    }
                    var item = new JsonObject();
                    item.addProperty("id", rows.getLong(1));
                    item.addProperty("title", rows.getString(2));
                    item.addProperty("detail", Objects.toString(rows.getString(3), ""));
                    item.addProperty(
                            "date",
                            rows.getObject(4, java.time.LocalDateTime.class)
                                    .plusHours(7)
                                    .toString()
                                    .substring(0, 16)
                                    .replace('T', ' '));
                    item.addProperty("owner", rows.getString(5));
                    if (feedback) {
                        item.addProperty("state", rows.getString(6));
                        item.addProperty("reply", Objects.toString(rows.getString(7), ""));
                        item.addProperty("image", rows.getBoolean(8));
                    }
                    items.add(item);
                }
            }
        }
        result.add("items", items);
        return result;
    }

    public void close() {
        worker.shutdownNow();
        mailWorker.shutdownNow();
        probe.close();
        if (started) AdminPolicy.stop();
    }
}
