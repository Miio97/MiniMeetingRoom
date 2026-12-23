package server.admin;

import static org.junit.jupiter.api.Assertions.*;

import com.google.gson.*;

import common.signaling.SignalException;

import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;

import server.auth.ConnectionProvider;
import server.auth.SessionPrincipal;
import server.auth.SessionValidator;
import server.web.WebRoomInteropTest;

import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.nio.file.*;
import java.sql.*;
import java.time.Clock;
import java.util.*;
import java.util.concurrent.*;

import javax.imageio.ImageIO;

public class AdminEffectsTest {
    @TempDir Path directory;
    private ConnectionProvider connections;
    private AdminEffects effects;
    private SessionPrincipal actor;

    public static void schema(Connection db) throws SQLException {
        try (var s = db.createStatement()) {
            s.execute("CREATE TABLE MMR_Nhom_Hieu_Ung(Loai VARCHAR PRIMARY KEY,Phien_Ban BIGINT)");
            s.execute(
                    "INSERT INTO MMR_Nhom_Hieu_Ung VALUES"
                        + " ('STICKER',1),('FILTER',1),('BACKGROUND',1)");
            s.execute(
                    "CREATE TABLE MMR_Tai_Nguyen_Hieu_Ung(Ten_Tep VARCHAR PRIMARY KEY,Sha256"
                        + " VARCHAR,So_Byte INT,Rong INT,Cao INT,Ngay_Tao TIMESTAMP DEFAULT"
                        + " CURRENT_TIMESTAMP)");
            s.execute(
                    """
CREATE TABLE MMR_Hieu_Ung(Ma_Hieu_Ung VARCHAR PRIMARY KEY,Loai VARCHAR, Ten VARCHAR,
Ten_Tep VARCHAR REFERENCES MMR_Tai_Nguyen_Hieu_Ung(Ten_Tep), Hien_Thi BOOLEAN,
Thu_Tu BIGINT,Cau_Hinh VARCHAR,Nguoi_Tao BIGINT,Nguoi_Sua BIGINT, UNIQUE(Loai,Ten))
""");
            s.execute("CREATE TABLE MMR_Effect_Release(Loai VARCHAR PRIMARY KEY,Revision BIGINT DEFAULT 0)");
            s.execute("INSERT INTO MMR_Effect_Release(Loai) SELECT Loai FROM MMR_Nhom_Hieu_Ung");
            s.execute("""
                    CREATE TABLE MMR_Effect_Public(Ma_Hieu_Ung VARCHAR PRIMARY KEY,Loai VARCHAR,
                    Ten VARCHAR, Ten_Tep VARCHAR REFERENCES MMR_Tai_Nguyen_Hieu_Ung(Ten_Tep),
                    Thu_Tu BIGINT,Cau_Hinh VARCHAR)
                    """);
        }
    }

    @BeforeEach
    void init() throws Exception {
        String url =
                "jdbc:h2:mem:effects_"
                        + UUID.randomUUID()
                        + ";MODE=MySQL;DATABASE_TO_UPPER=false;DB_CLOSE_DELAY=-1";
        connections = () -> DriverManager.getConnection(url);
        WebRoomInteropTest.schema(connections);
        try (var db = connections.getConnection();
                var s = db.createStatement()) {
            schema(db);
            s.execute("CREATE TABLE Quan_Tri_Vien(Ma_Nguoi_Dung BIGINT PRIMARY KEY)");
            s.execute("INSERT INTO Quan_Tri_Vien VALUES (1)");
            s.execute(
                    "CREATE TABLE MMR_Admin_Log(Actor BIGINT, Action_Name VARCHAR, Detail"
                        + " VARCHAR)");
        }
        actor =
                new SessionValidator(connections, Clock.systemUTC())
                        .validate("A".repeat(43))
                        .orElseThrow();
        effects = new AdminEffects(connections, directory);
    }

    @AfterEach
    void stop() throws Exception {
        try (var db = connections.getConnection();
                var s = db.createStatement()) {
            s.execute("SHUTDOWN");
        }
    }

    private JsonObject change(JsonObject b) throws Exception {
        return effects.request("ADMIN_EFFECT_CHANGE", b, actor, "one", 131072);
    }

    private JsonObject page(String kind, String search) throws Exception {
        var b = new JsonObject();
        b.addProperty("kind", kind);
        b.addProperty("search", search);
        b.addProperty("offset", 0);
        return effects.request("ADMIN_EFFECT_LIST", b, actor, "one", 131072);
    }

    private static JsonObject save(String name, long rev) {
        var b =
                JsonParser.parseString(
                                """
{"op":"SAVE","kind":"FILTER","options":{"brightness":40},"visible":true}
""")
                        .getAsJsonObject();
        b.addProperty("name", name);
        b.addProperty("revision", rev);
        return b;
    }

    @Test
    void revisionsGuardMoveEditVisibilityAndAudit() throws Exception {
        var first = change(save("Nắng", 1));
        assertEquals(
                "STALE_EFFECT",
                assertThrows(SignalException.class, () -> change(save("Cũ", 1))).code());
        assertEquals(
                "EFFECT_DUPLICATE",
                assertThrows(SignalException.class, () -> change(save("Nắng", 2))).code());
        var id = change(save("Mây", 2)).get("id");
        var b = save("Mưa", 3);
        b.add("id", id);
        change(b);
        b.addProperty("op", "UP");
        b.addProperty("revision", 4);
        change(b);
        b.addProperty("op", "VISIBLE");
        b.addProperty("visible", false);
        b.addProperty("revision", 5);
        change(b);
        var rows = page("FILTER", "").getAsJsonArray("items");
        assertEquals(id, rows.get(0).getAsJsonObject().get("id"));
        assertFalse(rows.get(0).getAsJsonObject().get("visible").getAsBoolean());
        assertEquals(first.get("id"), rows.get(1).getAsJsonObject().get("id"));
        assertEquals(1, page("FILTER", "mưa").getAsJsonArray("items").size());
        try (var db = connections.getConnection();
                var s = db.createStatement()) {
            try (var rs = s.executeQuery("SELECT COUNT(*) FROM MMR_Admin_Log")) {
                rs.next();
                assertEquals(5, rs.getInt(1));
            }
            s.execute("DELETE FROM Quan_Tri_Vien");
        }
        assertEquals(
                "ADMIN_REQUIRED",
                assertThrows(SignalException.class, () -> change(save("Gió", 6))).code());
    }

    private byte[] png() throws Exception {
        var image = new BufferedImage(1200, 600, BufferedImage.TYPE_INT_ARGB);
        image.setRGB(0, 0, 0x80FFFFFF);
        var out = new ByteArrayOutputStream();
        ImageIO.write(image, "png", out);
        return out.toByteArray();
    }

    @Test
    void uploadIsScopedAndDeletionOnlyRemovesManagedFile() throws Exception {
        var bytes = png();
        var token =
                effects.images.append(
                        "one",
                        "",
                        0,
                        Base64.getEncoder().encodeToString(Arrays.copyOf(bytes, 400)));
        assertThrows(SignalException.class, () -> effects.images.append("two", token, 400, "YQ=="));
        assertThrows(SignalException.class, () -> effects.images.append("one", token, 401, "YQ=="));
        effects.images.append(
                "one",
                token,
                400,
                Base64.getEncoder().encodeToString(Arrays.copyOfRange(bytes, 400, bytes.length)));
        var b =
                JsonParser.parseString(
                                """
{"kind":"STICKER","op":"SAVE","revision":1,"name":"Thử","visible":true,
"options":{"anchor":"eyes","scale":1,"trigger":"Victory"}}
""")
                        .getAsJsonObject();
        b.addProperty("upload", token);
        b.addProperty("length", bytes.length);
        var id = change(b).get("id");
        var result = page("STICKER", "").getAsJsonArray("items").get(0).getAsJsonObject();
        assertEquals(512, result.get("width").getAsInt());
        assertEquals(256, result.get("height").getAsInt());
        var request = new JsonObject();
        request.addProperty("kind", "STICKER");
        request.add("id", id);
        request.add("hash", result.get("hash"));
        request.addProperty("offset", 0);
        assertEquals("STALE_EFFECT", assertThrows(SignalException.class,
                () -> effects.request("EFFECT_IMAGE", request, actor, "two", 16384)).code());
        var preview = effects.request("ADMIN_EFFECT_IMAGE", request, actor, "one", 16384);
        assertEquals("image/png", preview.get("mime").getAsString());
        assertEquals(result.get("bytes"), preview.get("next"));
        Path file;
        try (var files = Files.list(directory)) {
            file = files.findFirst().orElseThrow();
        }
        assertTrue(ImageIO.read(file.toFile()).getColorModel().hasAlpha());
        Path keep = Files.writeString(directory.resolve("different.png"), "keep");
        b.remove("upload");
        b.addProperty("op", "DELETE");
        b.add("id", id);
        b.addProperty("revision", 2);
        assertFalse(change(b).get("cleanupPending").getAsBoolean());
        assertFalse(Files.exists(file));
        assertTrue(Files.exists(keep));
        assertEquals(0, page("STICKER", "").getAsJsonArray("items").size());
    }

    @Test
    void publishedStickerRemainsReadableWhileItsDeletionIsADraft() throws Exception {
        var bytes = png();
        var add = JsonParser.parseString("""
                {"kind":"STICKER","op":"SAVE","revision":1,"name":"Hoa","visible":true,
                "options":{"anchor":"eyes","scale":1,"trigger":"Victory"}}
                """).getAsJsonObject();
        add.addProperty("upload", effects.images.append("one", "", 0,
                Base64.getEncoder().encodeToString(bytes)));
        add.addProperty("length", bytes.length);
        var id = change(add).get("id");
        try (var db = connections.getConnection(); var s = db.createStatement()) {
            s.execute("""
                    INSERT INTO MMR_Effect_Public
                    SELECT Ma_Hieu_Ung,Loai,Ten,Ten_Tep,Thu_Tu,Cau_Hinh FROM MMR_Hieu_Ung
                    """);
            var request = new JsonObject();
            request.addProperty("kind", "STICKER");
            request.addProperty("offset", 0);
            var published = effects.request("EFFECT_PAGE", request, actor, "two", 16384)
                    .getAsJsonArray("items").get(0).getAsJsonObject();
            request.add("id", id);
            request.add("hash", published.get("hash"));
            var delete = request.deepCopy();
            delete.addProperty("revision", 2);
            delete.addProperty("op", "DELETE");
            change(delete);
            assertTrue(page("STICKER", "").getAsJsonArray("items").isEmpty());
            s.execute("UPDATE MMR_Tai_Nguyen_Hieu_Ung SET Ngay_Tao=TIMESTAMPADD(HOUR,-2,CURRENT_TIMESTAMP)");
            effects.images.retryCleanup(db);
            var image = effects.request("EFFECT_IMAGE", request, actor, "two", 16384);
            assertEquals(published.get("bytes"), image.get("next"));
            s.execute("DELETE FROM MMR_Effect_Public");
            effects.images.retryCleanup(db);
            try (var files = Files.list(directory)) {
                assertEquals(0, files.count());
            }
            assertThrows(SignalException.class, () -> effects.request("EFFECT_IMAGE", request, actor, "two", 16384));
        }
    }

    @Test
    void concurrentAdminReplacementPublishesExactlyOneImage() throws Exception {
        try (var db = connections.getConnection();
                var s = db.createStatement()) {
            s.execute("INSERT INTO Quan_Tri_Vien VALUES (2)");
        }
        var other =
                new SessionValidator(connections, Clock.systemUTC())
                        .validate("B".repeat(43))
                        .orElseThrow();
        var initial =
                JsonParser.parseString(
                                """
{"op":"SAVE","kind":"BACKGROUND","name":"Mẫu","visible":true,"revision":1,
 "options":{"color":"#123456","ink":"#ffffff","zoom":1}}
""")
                        .getAsJsonObject();
        initial.add("id", change(initial).get("id"));
        initial.addProperty("revision", 2);
        var data = png();
        var gate = new CyclicBarrier(2);
        try (var pool = Executors.newFixedThreadPool(2)) {
            var results = new ArrayList<Future<String>>();
            for (var user : List.of(actor, other)) {
                var channel = "admin-" + user.userId();
                var b = initial.deepCopy();
                b.addProperty("name", channel);
                b.addProperty(
                        "upload",
                        effects.images.append(
                                channel, "", 0, Base64.getEncoder().encodeToString(data)));
                b.addProperty("length", data.length);
                results.add(
                        pool.submit(
                                () -> {
                                    gate.await(5, TimeUnit.SECONDS);
                                    try {
                                        effects.request(
                                                "ADMIN_EFFECT_CHANGE", b, user, channel, 131072);
                                        return channel;
                                    } catch (SignalException failure) {
                                        return failure.code();
                                    }
                                }));
            }
            var a = results.get(0).get(10, TimeUnit.SECONDS);
            var b = results.get(1).get(10, TimeUnit.SECONDS);
            var result = page("BACKGROUND", "");
            var winner =
                    result.getAsJsonArray("items")
                            .get(0)
                            .getAsJsonObject()
                            .get("name")
                            .getAsString();
            assertEquals(Set.of("STALE_EFFECT", winner), Set.of(a, b));
            assertEquals(3, result.get("revision").getAsInt());
            try (var files = Files.list(directory)) {
                assertEquals(1, files.count());
            }
            try (var db = connections.getConnection();
                    var s = db.createStatement();
                    var rows = s.executeQuery("SELECT Ten_Tep FROM MMR_Tai_Nguyen_Hieu_Ung")) {
                assertTrue(rows.next());
                assertTrue(Files.exists(directory.resolve(rows.getString(1))));
                assertFalse(rows.next());
            }
        }
    }

    @Test
    void jpegBackgroundAndReplacementRollback() throws Exception {
        var out = new ByteArrayOutputStream();
        ImageIO.write(new BufferedImage(2400, 1500, BufferedImage.TYPE_INT_RGB), "jpeg", out);
        var b =
                JsonParser.parseString(
                                """
{"op":"SAVE","kind":"BACKGROUND","name":"Ảnh thử","visible":true,"revision":1,
 "options":{"text":"Họp","color":"#123456","ink":"#ffffff","zoom":1}}
""")
                        .getAsJsonObject();
        b.addProperty(
                "upload",
                effects.images.append(
                        "one", "", 0, Base64.getEncoder().encodeToString(out.toByteArray())));
        b.addProperty("length", out.size());
        var id = change(b).get("id");
        var row = page("BACKGROUND", "").getAsJsonArray("items").get(0).getAsJsonObject();
        assertEquals(1600, row.get("width").getAsInt());
        assertTrue(row.get("bytes").getAsInt() < out.size());
        Path original;
        try (var files = Files.list(directory)) {
            original = files.findFirst().orElseThrow();
        }
        assertTrue(original.toString().endsWith(".jpg"));
        var bytes = png();
        b.add("id", id);
        b.addProperty(
                "upload",
                effects.images.append("one", "", 0, Base64.getEncoder().encodeToString(bytes)));
        b.addProperty("length", bytes.length);
        assertEquals("STALE_EFFECT", assertThrows(SignalException.class, () -> change(b)).code());
        try (var files = Files.list(directory)) {
            assertEquals(List.of(original), files.toList());
        }
        b.addProperty("revision", 2);
        b.addProperty(
                "upload",
                effects.images.append("one", "", 0, Base64.getEncoder().encodeToString(bytes)));
        change(b);
        assertFalse(Files.exists(original));
        try (var files = Files.list(directory)) {
            assertEquals(1, files.count());
        }
    }

    @Test
    void invalidImageFilterAndAuditFailureCannotPublish() throws Exception {
        var token = effects.images.append("one", "", 0, "YmFk");
        assertEquals(
                "INVALID_IMAGE",
                assertThrows(
                                SignalException.class,
                                () -> effects.images.compress("one", token, 3, true))
                        .code());
        var invalid = save("Bad", 1);
        invalid.getAsJsonObject("options").addProperty("eyes", 101);
        assertEquals(
                "INVALID_REQUEST",
                assertThrows(SignalException.class, () -> change(invalid)).code());
        try (var db = connections.getConnection();
                var s = db.createStatement()) {
            s.execute("DROP TABLE MMR_Admin_Log");
        }
        assertThrows(SignalException.class, () -> change(save("A", 1)));
        assertEquals(1, page("FILTER", "").get("revision").getAsInt());
        assertEquals(0, page("FILTER", "").getAsJsonArray("items").size());
    }
}
