package common.room;

import client.auth.AuthClient;
import javax.net.ssl.SSLContext;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class RoomInviteTest {
    @Test void copyAndPasteInvite() throws Exception {
        var client = new AuthClient("192.168.1.9", 8443, SSLContext.getDefault(), 500);
        String code = "MMR-ABCDEFGHJKLMNPQR";
        String link = client.roomLink(code);
        assertTrue(link.startsWith("https://192.168.1.9:"));
        assertTrue(link.endsWith("/?room=" + code));
        assertEquals(code, RoomValidation.invitationCode(link));
        assertEquals(code, RoomValidation.invitationCode(" " + code.toLowerCase(java.util.Locale.ROOT)));
        assertNotNull(RoomValidation.codeError(RoomValidation.invitationCode("https://example.org/?pin=1234")));
    }
}
