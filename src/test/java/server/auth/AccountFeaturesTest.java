package server.auth;

import static org.junit.jupiter.api.Assertions.*;

import com.google.gson.JsonObject;
import java.awt.image.BufferedImage;
import java.io.*;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.DriverManager;
import java.time.Clock;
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
