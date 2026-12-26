package server.auth;

import static org.junit.jupiter.api.Assertions.*;

import com.google.gson.JsonObject;
import common.auth.AuthRequest;
import java.awt.image.BufferedImage;
import java.io.*;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.DriverManager;
import java.time.Clock;
import java.time.Duration;
import java.util.Base64;
import java.util.UUID;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import server.web.WebRoomInteropTest;

class AccountFeaturesTest {
    @TempDir Path folder;
    private final String url = "jdbc:h2:mem:account_" + UUID.randomUUID()
            + ";MODE=MySQL;DATABASE_TO_UPPER=false;DB_CLOSE_DELAY=-1";
    private final ConnectionProvider database = () -> DriverManager.getConnection(url);
    private final Inbox inbox = new Inbox(database);
    private Avatars avatars;

    @BeforeEach void setUp() throws Exception {
        WebRoomInteropTest.schema(database);
        avatars = new Avatars(database, Clock.systemUTC(), inbox, folder);
    }

    @AfterEach void close() throws Exception {
        try (var connection = database.getConnection(); var sql = connection.createStatement()) {
            sql.execute("DROP ALL OBJECTS");
        }
    }

    private JsonObject image(String action, String token, long id, String version, byte[] data)
            throws Exception {
        return avatars.handle(action, token, id, version, new ByteArrayInputStream(data), -1, (a, b) -> false);
    }

    @Test void loginDoesNotWaitBehindAnotherLoginOrAcceptAChangedPassword() throws Exception {
        var hasher = new PasswordHasher();
        var login = AuthRequest.login("Member", "Example-987", "Web");
        try (var db = database.getConnection(); var sql = db.createStatement()) {
            sql.execute("ALTER TABLE Nguoi_Dung ADD Ten_Dang_Nhap VARCHAR_IGNORECASE(50)");
            sql.execute("ALTER TABLE Nguoi_Dung ADD Mat_Khau_Bam VARCHAR(255)");
            sql.execute("ALTER TABLE Nguoi_Dung ADD Lan_Dang_Nhap_Cuoi TIMESTAMP");
            sql.execute("ALTER TABLE Phien_Dang_Nhap ADD Ngay_Tao TIMESTAMP");
            sql.execute("ALTER TABLE Phien_Dang_Nhap ADD Thong_Tin_Client VARCHAR(255)");
            sql.execute("CREATE SEQUENCE logins START WITH 100");
            sql.execute("ALTER TABLE Phien_Dang_Nhap ALTER COLUMN Ma_Phien SET DEFAULT NEXT VALUE FOR logins");
            sql.execute("UPDATE Nguoi_Dung SET Ten_Dang_Nhap='Member', Mat_Khau_Bam='"
                    + hasher.hash(login.password()) + "' WHERE Ma_Nguoi_Dung=1");
            var service = new AuthService(database, hasher, Clock.systemUTC(), Duration.ofHours(1));
            db.setAutoCommit(false);
            sql.execute("SELECT * FROM Nguoi_Dung WHERE Ma_Nguoi_Dung=1 FOR UPDATE");
            assertEquals("LOGIN_BUSY", service.handle(login).code());
            db.rollback();
            db.setAutoCommit(true);
            assertEquals("INVALID_CREDENTIALS",
                    service.handle(AuthRequest.login("member", login.password(), "Web")).code());
            var first = service.handle(login);
            assertTrue(first.success());
            var second = service.handle(login);
            assertTrue(second.success());
            assertFalse(service.handle(AuthRequest.resumeSession(first.token(), "Web")).success());
            assertTrue(service.handle(AuthRequest.resumeSession(second.token(), "Web")).success());

            var reads = new java.util.concurrent.atomic.AtomicInteger();
            var concurrentChange = new AuthService(() -> {
                if (reads.incrementAndGet() == 2) {
                    sql.execute("UPDATE Nguoi_Dung SET Mat_Khau_Bam='changed' WHERE Ma_Nguoi_Dung=1");
                }
                return database.getConnection();
            }, hasher, Clock.systemUTC(), Duration.ofHours(1));
            assertEquals("INVALID_CREDENTIALS", concurrentChange.handle(login).code());
            assertTrue(service.handle(AuthRequest.resumeSession(second.token(), "Web")).success());
        }
    }

    @Test void oneShotTicketCropCacheAndDeletion() throws Exception {
        var output = new ByteArrayOutputStream();
        ImageIO.write(new BufferedImage(480, 270, BufferedImage.TYPE_INT_ARGB), "png", output);
        var png = output.toByteArray();
        var ticket = avatars.ticket(1);
        String token = "A".repeat(43);
        var saved = image("AVATAR_UPLOAD", ticket, 0, "", png);
        assertTrue(saved.get("success").getAsBoolean());
        String version = saved.get("version").getAsString();
        assertTrue(Files.isRegularFile(folder.resolve(version)));
        assertFalse(image("AVATAR_UPLOAD", ticket, 0, "", png).get("success").getAsBoolean());
        var bytes = Base64.getDecoder().decode(saved.get("image").getAsString());
        assertEquals(0xff, bytes[0] & 255);
        assertEquals(0xd8, bytes[1] & 255);
        var picture = ImageIO.read(new ByteArrayInputStream(bytes));
        assertEquals(256, picture.getWidth());
        assertEquals(256, picture.getHeight());
        assertEquals(version, inbox.page(1, 0).get("avatarVersion").getAsString());
        assertFalse(image("AVATAR_GET", token, 1, version, png).has("image"));
        assertTrue(image("AVATAR_GET", token, 1, "", png).has("image"));
        assertFalse(image("AVATAR_GET", "B".repeat(43), 1, "", png).get("success").getAsBoolean());
        assertFalse(image("AVATAR_UPLOAD", token, 0, "", new byte[9]).get("success").getAsBoolean());
        assertFalse(image("AVATAR_UPLOAD", token, 0, "", new byte[Avatars.LIMIT + 1]).get("success").getAsBoolean());
        assertTrue(image("AVATAR_UPLOAD", token, 0, "", bytes).get("success").getAsBoolean());
        assertFalse(Files.exists(folder.resolve(version)));
        assertTrue(image("AVATAR_DELETE", token, 0, "", png).get("success").getAsBoolean());
        assertFalse(image("AVATAR_GET", token, 1, "", png).has("image"));
        assertEquals(2, inbox.page(1, 0).get("unread").getAsInt());
    }

    @Test void historyIsPrivateAndAnEmailRetryCannotRestoreDeletedReminder() throws Exception {
        for (int i = 0; i < 24; i++) inbox.notify(1, "SECURITY", "Đã đổi mật khẩu", null);
        inbox.notify(2, "REMINDER", "Lịch họp", "reminder-1");
        inbox.notify(2, "REMINDER", "Lịch họp", "reminder-1");
        assertEquals(1, inbox.page(2, 0).get("unread").getAsInt());
        var first = inbox.page(1, 0);
        assertEquals(24, first.get("unread").getAsInt());
        long cursor = first.getAsJsonArray("items").get(19).getAsJsonObject().get("id").getAsLong();
        assertEquals(4, inbox.page(1, cursor).getAsJsonArray("items").size());
        inbox.update(1, 0, false);
        assertEquals(0, inbox.page(1, 0).get("unread").getAsInt());
        inbox.update(2, 0, true);
        inbox.notify(2, "REMINDER", "Lịch họp", "reminder-1");
        assertEquals(0, inbox.page(2, 0).getAsJsonArray("items").size());
        assertEquals(20, inbox.page(1, 0).getAsJsonArray("items").size());
    }
}
