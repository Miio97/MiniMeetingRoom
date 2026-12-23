package server.admin;

import static common.admin.EffectOptions.*;

import com.google.gson.*;

import common.admin.EffectOptions;
import common.signaling.SignalException;

import server.auth.ConnectionProvider;
import server.auth.SessionPrincipal;

import java.nio.file.Path;
import java.sql.*;
import java.time.Instant;
import java.util.*;

/** Drafts are private. Only a committed snapshot is readable by meeting clients. */
final class AdminEffects {
    final EffectImages images;
    private final ConnectionProvider connections;

    AdminEffects(ConnectionProvider connections, Path directory) {
        this.connections = connections;
        images = new EffectImages(directory);
    }

    JsonObject request(
            String action, JsonObject body, SessionPrincipal actor, String connection, int maxFrame)
            throws SQLException, SignalException {
        try {
            if (action.equals("ADMIN_EFFECT_CHUNK")) {
                var response = new JsonObject();
                response.addProperty(
                        "upload",
                        images.append(
                                connection,
                                string(body, "upload", 36),
                                (int) integer(body, "offset", 0, MAX_IMAGE),
                                string(body, "data", 98304)));
                return response;
            }
            String kind = string(body, "kind", 16);
            require(KINDS.contains(kind));
            if (action.equals("EFFECT_IMAGE") || action.equals("ADMIN_EFFECT_IMAGE")) {
                try (var db = connections.getConnection()) {
                    return image(db, kind, body, action.equals("ADMIN_EFFECT_IMAGE"), maxFrame);
                }
            }
            if (action.equals("ADMIN_EFFECT_LIST") || action.equals("EFFECT_PAGE")) {
                try (var db = connections.getConnection()) {
                    var page =
                            list(
                                    db,
                                    kind,
                                    action.equals("EFFECT_PAGE"),
                                    string(body, "search", 45),
                                    (int) integer(body, "offset", 0, Integer.MAX_VALUE));
                    page.addProperty("chunkBytes", Math.min(73728, (maxFrame - 2048) / 4 * 3));
                    return page;
                }
            }
            require(action.equals("ADMIN_EFFECT_CHANGE"));
            return change(kind, body, actor, connection);
        } catch (ArithmeticException | NumberFormatException invalid) {
            throw new SignalException("INVALID_REQUEST");
        } catch (SQLException e) {
            if (e.getErrorCode() == 1062 || "23505".equals(e.getSQLState()))
                throw new SignalException("EFFECT_DUPLICATE");
            if ("42S02".equals(e.getSQLState()))
                throw new SignalException("EFFECT_SCHEMA_REQUIRED");
            throw e;
        }
    }

    private JsonObject image(Connection db, String kind, JsonObject b, boolean draft, int maxFrame)
            throws SQLException, SignalException {
        String source = draft ? "MMR_Hieu_Ung" : "MMR_Effect_Public";
        String sql = "SELECT t.Ten_Tep,t.So_Byte FROM " + source
                + " h JOIN MMR_Tai_Nguyen_Hieu_Ung t ON t.Ten_Tep=h.Ten_Tep"
                + " WHERE h.Ma_Hieu_Ung=? AND h.Loai=? AND t.Sha256=?";
        try (var q = db.prepareStatement(sql)) {
            q.setString(1, string(b, "id", 40));
            q.setString(2, kind);
            q.setString(3, string(b, "hash", 64));
            try (var r = q.executeQuery()) {
                if (!r.next()) throw new SignalException("STALE_EFFECT");
                int total = r.getInt(2);
                int offset = (int) integer(b, "offset", 0, total - 1);
                int length = Math.min(total - offset, Math.min(73728, (maxFrame - 2048) / 4 * 3));
                String file = r.getString(1);
                var result = new JsonObject();
                result.addProperty("data", Base64.getEncoder().encodeToString(images.read(file, offset, length)));
                result.addProperty("mime", file.endsWith(".png") ? "image/png" : "image/jpeg");
                result.addProperty("next", offset + length);
                return result;
            }
        }
    }

    private static JsonObject list(Connection db, String kind, boolean published, String search, int offset)
            throws SQLException, SignalException {
        var page = new JsonObject();
        var rows = new JsonArray();
        page.add("items", rows);
        try (var q =
                db.prepareStatement(
                        published ? """
SELECT g.Revision,h.Ma_Hieu_Ung,h.Ten,TRUE,h.Cau_Hinh,t.Rong,t.Cao,t.So_Byte,t.Sha256
FROM MMR_Effect_Release g LEFT JOIN MMR_Effect_Public h
  ON h.Loai=g.Loai AND LOCATE(LOWER(?), LOWER(h.Ten))>0
LEFT JOIN MMR_Tai_Nguyen_Hieu_Ung t ON t.Ten_Tep=h.Ten_Tep
WHERE g.Loai=? ORDER BY h.Thu_Tu,h.Ma_Hieu_Ung LIMIT ? OFFSET ?
""" : """
SELECT g.Phien_Ban,h.Ma_Hieu_Ung,h.Ten,h.Hien_Thi,h.Cau_Hinh,t.Rong,t.Cao,t.So_Byte,t.Sha256
FROM MMR_Nhom_Hieu_Ung g LEFT JOIN MMR_Hieu_Ung h
  ON h.Loai=g.Loai AND LOCATE(LOWER(?), LOWER(h.Ten))>0
LEFT JOIN MMR_Tai_Nguyen_Hieu_Ung t ON t.Ten_Tep=h.Ten_Tep
WHERE g.Loai=? ORDER BY h.Thu_Tu,h.Ma_Hieu_Ung LIMIT ? OFFSET ?
""")) {
            q.setString(1, search);
            q.setString(2, kind);
            q.setInt(3, PAGE_SIZE + 1);
            q.setInt(4, offset);
            try (var rs = q.executeQuery()) {
                while (rs.next()) {
                    page.addProperty("revision", rs.getLong(1));
                    if (rs.getString(2) == null) break;
                    if (rows.size() == PAGE_SIZE) {
                        page.addProperty("more", true);
                        break;
                    }
                    var item = new JsonObject();
                    item.addProperty("id", rs.getString(2));
                    item.addProperty("name", rs.getString(3));
                    item.addProperty("visible", rs.getBoolean(4));
                    item.add("options", JsonParser.parseString(rs.getString(5)));
                    item.addProperty("width", rs.getInt(6));
                    item.addProperty("height", rs.getInt(7));
                    item.addProperty("bytes", rs.getInt(8));
                    if (rs.getString(9) != null) item.addProperty("hash", rs.getString(9));
                    rows.add(item);
                }
            }
        }
        if (offset == 0 && !page.has("revision"))
            throw new SignalException("EFFECT_SCHEMA_REQUIRED");
        return page;
    }

    private record Item(String name, String file, long position, JsonObject options) {}

    private static Item current(Connection db, String kind, String id)
            throws SQLException, SignalException {
        try (var q =
                db.prepareStatement(
                        """
SELECT Ten,Ten_Tep,Thu_Tu,Cau_Hinh FROM MMR_Hieu_Ung WHERE Loai=? AND Ma_Hieu_Ung=? FOR UPDATE
""")) {
            q.setString(1, kind);
            q.setString(2, id);
            try (var rs = q.executeQuery()) {
                if (!rs.next()) throw new SignalException("STALE_EFFECT");
                return new Item(
                        rs.getString(1),
                        rs.getString(2),
                        rs.getLong(3),
                        JsonParser.parseString(rs.getString(4)).getAsJsonObject());
            }
        }
    }

    private static void lock(Connection db, SessionPrincipal actor, String kind, long revision)
            throws SQLException, SignalException {
        try (var q =
                db.prepareStatement(
                        """
SELECT s.Token_Bam,s.Het_Han_Luc FROM Quan_Tri_Vien a
JOIN Nguoi_Dung u ON u.Ma_Nguoi_Dung=a.Ma_Nguoi_Dung
JOIN Phien_Dang_Nhap s ON s.Ma_Nguoi_Dung=a.Ma_Nguoi_Dung
WHERE a.Ma_Nguoi_Dung=? AND s.Ma_Phien=? AND s.Thu_Hoi_Luc IS NULL AND u.Trang_Thai='HOAT_DONG'
FOR UPDATE
""")) {
            q.setLong(1, actor.userId());
            q.setLong(2, actor.sessionId());
            try (var rs = q.executeQuery()) {
                if (!rs.next()
                        || !actor.tokenHash().equals(rs.getString(1))
                        || !rs.getTimestamp(2, Calendar.getInstance(TimeZone.getTimeZone("UTC")))
                                .toInstant()
                                .isAfter(Instant.now()))
                    throw new SignalException("ADMIN_REQUIRED");
            }
        }
        // One compare-and-set serializes a category, including both sides of a move.
        try (var q =
                db.prepareStatement(
                        "UPDATE MMR_Nhom_Hieu_Ung SET Phien_Ban=Phien_Ban+1 WHERE Loai=? AND"
                            + " Phien_Ban=?")) {
            q.setString(1, kind);
            q.setLong(2, revision);
            if (q.executeUpdate() != 1) throw new SignalException("STALE_EFFECT");
        }
    }

    private JsonObject change(String kind, JsonObject b, SessionPrincipal actor, String connection)
            throws SQLException, SignalException {
        String op = string(b, "op", 8), id = string(b, "id", 40);
        require(Set.of("SAVE", "VISIBLE", "DELETE", "UP", "DOWN").contains(op));
        boolean save = op.equals("SAVE");
        require(id.isEmpty() ? save : id.matches("[a-z0-9-]{1,40}"));
        long revision = integer(b, "revision", 1, Long.MAX_VALUE - 1);
        long user = actor.userId();
        String name = save ? string(b, "name", 45) : "";
        if (save) require(!name.isBlank() && b.has("options") && b.get("options").isJsonObject());
        JsonObject options = save ? validate(kind, b.getAsJsonObject("options")) : null;
        String token = string(b, "upload", 36);
        EffectImages.ImageData image = null;
        if (!token.isEmpty()) {
            require(save && !kind.equals("FILTER"));
            image =
                    images.compress(
                            connection,
                            token,
                            (int) integer(b, "length", 1, MAX_IMAGE),
                            kind.equals("STICKER"));
        }
        try (var db = connections.getConnection()) {
            String retired = null;
            if (image != null) images.store(db, image);
            db.setAutoCommit(false);
            try {
                lock(db, actor, kind, revision);
                Item old = id.isEmpty() ? null : current(db, kind, id);
                if (old != null && !save) name = old.name;
                String verb;
                if (save) {
                    boolean clear = kind.equals("BACKGROUND") && b.has("clearPhoto")
                            && b.get("clearPhoto").getAsBoolean();
                    String file = image != null ? image.file() : old == null || clear ? null : old.file;
                    if (kind.equals("STICKER") && file == null) {
                        if (old == null || !old.options.has("art"))
                            throw new SignalException("EFFECT_IMAGE_REQUIRED");
                        options.add("art", old.options.get("art"));
                    }
                    if ((image != null || clear) && old != null) retired = old.file;
                    if (old == null) id = UUID.randomUUID().toString();
                    verb = old == null ? "Thêm" : "Sửa";
                    save(db, kind, id, name, options, file, flag(b), user, old == null);
                } else if (op.equals("DELETE")) {
                    verb = "Xóa";
                    retired = old.file;
                    try (var q =
                            db.prepareStatement("DELETE FROM MMR_Hieu_Ung WHERE Ma_Hieu_Ung=?")) {
                        q.setString(1, id);
                        q.executeUpdate();
                    }
                } else if (op.equals("VISIBLE")) {
                    boolean visible = flag(b);
                    verb = visible ? "Hiện" : "Ẩn";
                    try (var q =
                            db.prepareStatement(
                                    "UPDATE MMR_Hieu_Ung SET Hien_Thi=?,Nguoi_Sua=? WHERE"
                                        + " Ma_Hieu_Ung=?")) {
                        q.setBoolean(1, visible);
                        q.setLong(2, user);
                        q.setString(3, id);
                        q.executeUpdate();
                    }
                } else {
                    verb = op.equals("UP") ? "Đưa lên" : "Đưa xuống";
                    move(db, kind, id, old.position, user, op.equals("UP"));
                }
                AdminConsole.log(db, user, verb + " hiệu ứng", kind + " · " + name + " · " + id);
                db.commit();
            } catch (Exception failure) {
                db.rollback();
                db.setAutoCommit(true);
                if (image != null) images.removeUnused(db, image.file());
                throw failure;
            }
            db.setAutoCommit(true);
            var out = new JsonObject();
            out.addProperty("id", id);
            out.addProperty("revision", revision + 1);
            out.addProperty("cleanupPending", !images.removeUnused(db, retired));
            return out;
        }
    }

    private static void save(
            Connection db,
            String kind,
            String id,
            String name,
            JsonObject options,
            String file,
            boolean visible,
            long user,
            boolean create)
            throws SQLException {
        String sql =
                create
                        ? """
INSERT INTO MMR_Hieu_Ung (Ten,Cau_Hinh,Ten_Tep,Hien_Thi,Nguoi_Sua,Ma_Hieu_Ung,Loai,Nguoi_Tao,Thu_Tu)
SELECT ?,?,?,?,?,?,?,?,COALESCE(MAX(Thu_Tu),0)+1 FROM MMR_Hieu_Ung WHERE Loai=?
"""
                        : "UPDATE MMR_Hieu_Ung SET"
                              + " Ten=?,Cau_Hinh=?,Ten_Tep=?,Hien_Thi=?,Nguoi_Sua=? WHERE"
                              + " Ma_Hieu_Ung=?";
        try (var q = db.prepareStatement(sql)) {
            q.setString(1, name);
            q.setString(2, options.toString());
            q.setString(3, file);
            q.setBoolean(4, visible);
            q.setLong(5, user);
            q.setString(6, id);
            if (create) {
                q.setString(7, kind);
                q.setLong(8, user);
                q.setString(9, kind);
            }
            q.executeUpdate();
        }
    }

    private static void move(
            Connection db, String kind, String id, long position, long user, boolean up)
            throws SQLException, SignalException {
        String adjacent = up ? "Thu_Tu<? ORDER BY Thu_Tu DESC" : "Thu_Tu>? ORDER BY Thu_Tu";
        try (var next =
                        db.prepareStatement(
                                "SELECT Ma_Hieu_Ung,Thu_Tu FROM MMR_Hieu_Ung WHERE Loai=? AND "
                                        + adjacent
                                        + " LIMIT 1");
                var swap =
                        db.prepareStatement(
                                """
UPDATE MMR_Hieu_Ung SET Thu_Tu=CASE WHEN Ma_Hieu_Ung=? THEN ? ELSE ? END,
Nguoi_Sua=? WHERE Ma_Hieu_Ung IN (?,?)
""")) {
            next.setString(1, kind);
            next.setLong(2, position);
            try (var row = next.executeQuery()) {
                if (!row.next()) throw new SignalException("STALE_EFFECT");
                swap.setString(1, id);
                swap.setLong(2, row.getLong(2));
                swap.setLong(3, position);
                swap.setLong(4, user);
                swap.setString(5, id);
                swap.setString(6, row.getString(1));
                swap.executeUpdate();
            }
        }
    }

    private static JsonObject validate(String kind, JsonObject input) throws SignalException {
        var o = new JsonObject();
        List<EffectOptions.Control> fields = List.of();
        switch (kind) {
            case "STICKER" -> {
                String anchor = string(input, "anchor", 8), trigger = string(input, "trigger", 32);
                require(ANCHORS.contains(anchor) && TRIGGERS.contains(trigger));
                o.addProperty("anchor", anchor);
                o.addProperty("trigger", trigger);
                o.addProperty("scale", decimal(input, "scale", .4, 2));
            }
            case "FILTER" -> {
                String accessory = string(input, "accessory", 6);
                require(ACCESSORIES.contains(accessory));
                o.addProperty("accessory", accessory);
                fields = FILTER;
            }
            case "BACKGROUND" -> {
                for (String key : List.of("color", "ink")) {
                    String color = string(input, key, 7);
                    require(color.matches("#[0-9a-fA-F]{6}"));
                    o.addProperty(key, color);
                }
                o.addProperty("text", string(input, "text", 70));
                o.addProperty("zoom", decimal(input, "zoom", .25, 3));
                fields = BACKGROUND;
            }
        }
        for (var field : fields)
            o.addProperty(
                    field.key(),
                    input.has(field.key())
                            ? integer(input, field.key(), field.min(), field.max())
                            : field.initial());
        require(o.keySet().containsAll(input.keySet()));
        return o;
    }

    private static String string(JsonObject b, String key, int limit) throws SignalException {
        if (!b.has(key)) return "";
        require(b.get(key).isJsonPrimitive() && b.getAsJsonPrimitive(key).isString());
        String value = b.get(key).getAsString();
        require(value.length() <= limit && value.chars().noneMatch(Character::isISOControl));
        return value.strip();
    }

    private static boolean flag(JsonObject b) throws SignalException {
        require(
                b.has("visible")
                        && b.get("visible").isJsonPrimitive()
                        && b.getAsJsonPrimitive("visible").isBoolean());
        return b.get("visible").getAsBoolean();
    }

    private static double decimal(JsonObject b, String key, double min, double max)
            throws SignalException {
        require(b.has(key) && b.get(key).isJsonPrimitive() && b.getAsJsonPrimitive(key).isNumber());
        double n = b.get(key).getAsDouble();
        require(n >= min && n <= max);
        return n;
    }

    private static long integer(JsonObject b, String key, long min, long max)
            throws SignalException {
        decimal(b, key, min, max);
        return b.get(key).getAsBigDecimal().longValueExact();
    }

    private static void require(boolean valid) throws SignalException {
        if (!valid) throw new SignalException("INVALID_REQUEST");
    }
}
