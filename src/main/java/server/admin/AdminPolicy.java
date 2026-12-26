package server.admin;

import com.google.gson.*;

import common.admin.Limit;
import common.signaling.SignalException;

import java.sql.*;
import java.time.Instant;
import java.util.*;

/** Single backend process. Publish an immutable snapshot only after the settings commit. */
public final class AdminPolicy {
    private static volatile JsonObject current;
    private static final Map<String, Integer> FIELDS =
            Map.ofEntries(
                    Map.entry("name", 64),
                    Map.entry("logo", 40000),
                    Map.entry("theme", 8),
                    Map.entry("notice", 500),
                    Map.entry("mode", 10),
                    Map.entry("start", 40),
                    Map.entry("end", 40),
                    Map.entry("faq", 4000),
                    Map.entry("version", 32),
                    Map.entry("url", 500),
                    Map.entry("signature", 120),
                    Map.entry("notes", 500),
                    Map.entry("webVersion", 32));

    private AdminPolicy() {}

    public static boolean enabled() {
        return current != null;
    }

    public static int value(Limit key) {
        return value(key, key.initial);
    }

    public static int value(Limit key, int fallback) {
        var p = current;
        return p == null || !p.has(key.name()) ? fallback : p.get(key.name()).getAsInt();
    }

    public static JsonObject snapshot() {
        var p = current;
        return p == null ? new JsonObject() : p.deepCopy();
    }

    public static String text(JsonObject o, String k) {
        return o.has(k) ? o.get(k).getAsString().strip() : "";
    }

    static void publish(JsonObject data) {
        current = data.deepCopy();
    }

    static void stop() {
        current = null;
    }

    static JsonObject read(Connection db) throws SQLException {
        return read(db, false);
    }

    static JsonObject read(Connection db, boolean draft) throws SQLException {
        return read(db, draft, false);
    }

    static JsonObject read(Connection db, boolean draft, boolean lock) throws SQLException {
        try (var s = db.createStatement();
                var r =
                        s.executeQuery(
                                "SELECT Revision, Data_Json FROM MMR_Admin_Settings WHERE Id="
                                        + (draft ? "2" : "1") + (lock ? " FOR UPDATE" : ""))) {
            if (!r.next()) throw new SQLException(draft ? "MISSING_DRAFT" : "MISSING_ADMIN_SETTINGS", "42S02");
            var data = JsonParser.parseString(r.getString(2)).getAsJsonObject();
            data.remove("PEOPLE");
            data.remove("CAPACITY");
            data.addProperty("revision", r.getLong(1));
            return data;
        }
    }

    public static boolean fileBackup() {
        return value(Limit.FILE_BACKUP) == 1;
    }

    public static boolean maintenance() {
        var p = current;
        return p != null && "BLOCK".equals(text(p, "mode")) && active(p);
    }

    public static boolean active(JsonObject p) {
        var now = Instant.now();
        return !text(p, "mode").isEmpty()
                && !"OFF".equals(text(p, "mode"))
                && (text(p, "start").isEmpty() || !now.isBefore(Instant.parse(text(p, "start"))))
                && (text(p, "end").isEmpty() || now.isBefore(Instant.parse(text(p, "end"))));
    }

    static void validate(JsonObject p) throws SignalException {
        try {
            for (String key : p.keySet()) {
                if (key.equals("revision")) continue;
                if (FIELDS.containsKey(key)) {
                    if (!p.getAsJsonPrimitive(key).isString()
                            || p.get(key).getAsString().length() > FIELDS.get(key))
                        throw new IllegalArgumentException();
                } else {
                    var k = Limit.valueOf(key);
                    int n = p.get(key).getAsBigDecimal().intValueExact();
                    if (n < k.min || n > k.max) throw new IllegalArgumentException();
                    p.addProperty(key, n);
                }
            }
            if (!Set.of("", "OFF", "NOTICE", "BLOCK").contains(text(p, "mode"))
                    || !Set.of("", "SYSTEM", "LIGHT", "DARK").contains(text(p, "theme")))
                throw new IllegalArgumentException();
            for (String field : List.of("start", "end"))
                if (!text(p, field).isEmpty()) Instant.parse(text(p, field));
            if (!text(p, "end").isEmpty()
                    && !text(p, "start").isEmpty()
                    && !Instant.parse(text(p, "end")).isAfter(Instant.parse(text(p, "start"))))
                throw new IllegalArgumentException();
            if (Set.of("NOTICE", "BLOCK").contains(text(p, "mode")) && text(p, "notice").isEmpty())
                throw new IllegalArgumentException();
            if (!text(p, "logo").isEmpty()) checkImage(text(p, "logo"));
            for (var field : List.of("webVersion", "version"))
                if (!text(p, field).isEmpty()
                        && !text(p, field).matches("[0-9]{1,6}([.][0-9]{1,6}){2}"))
                    throw new IllegalArgumentException();
            if (!text(p, "version").isEmpty()
                    && (!text(p, "url").startsWith("https://")
                            || java.net.URI.create(text(p, "url")).getHost() == null
                            || Base64.getDecoder().decode(text(p, "signature")).length != 64))
                throw new IllegalArgumentException();
        } catch (RuntimeException invalid) {
            throw new SignalException("INVALID_REQUEST");
        }
    }

    static void checkImage(String encoded) throws SignalException {
        try {
            if (encoded.length() > 80000) throw new IllegalArgumentException();
            byte[] bytes = Base64.getDecoder().decode(encoded);
            try (var stream =
                    new javax.imageio.stream.MemoryCacheImageInputStream(
                            new java.io.ByteArrayInputStream(bytes))) {
                var reader = javax.imageio.ImageIO.getImageReaders(stream).next();
                try {
                    reader.setInput(stream, true, true);
                    if (!Set.of("jpeg", "png")
                                    .contains(reader.getFormatName().toLowerCase(Locale.ROOT))
                            || reader.getWidth(0) > 1600
                            || reader.getHeight(0) > 1600) throw new IllegalArgumentException();
                    reader.read(0);
                } finally {
                    reader.dispose();
                }
            }
        } catch (Exception bad) {
            throw new SignalException("INVALID_IMAGE");
        }
    }

    public static String excludeTrash(String alias) {
        return enabled()
                ? " AND NOT EXISTS (SELECT 1 FROM MMR_Admin_Trash z WHERE z.Room_Id="
                        + alias
                        + ".Ma_Phong) "
                : "";
    }
}
