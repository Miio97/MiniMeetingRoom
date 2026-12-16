package server.meeting;

import static org.junit.jupiter.api.Assertions.*;

import java.sql.DriverManager;
import java.time.Clock;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import server.auth.*;
import server.web.WebRoomInteropTest;

class SchedulePinTest {
    @Test void noPinAndCustomPinKeepOpeningWindow() throws Exception {
        String url = "jdbc:h2:mem:calendar_" + UUID.randomUUID()
                + ";MODE=MySQL;DATABASE_TO_UPPER=false;DB_CLOSE_DELAY=-1";
        ConnectionProvider connections = () -> DriverManager.getConnection(url);
        WebRoomInteropTest.schema(connections);
        try (var connection = connections.getConnection(); var sql = connection.createStatement()) {
            sql.execute("CREATE TABLE Lich_Hen(Ma_Lich_Hen BIGINT AUTO_INCREMENT PRIMARY KEY,"
                    + "Ma_Nguoi_Tao BIGINT,Tieu_De VARCHAR(100),Bat_Dau_Luc TIMESTAMP,"
                    + "Lap_Lai VARCHAR(20),Ma_Phong BIGINT,Ngay_Xoa TIMESTAMP)");
            sql.execute("CREATE TABLE MMR_Lich_Dat_Phong(Ma_Lich_Hen BIGINT PRIMARY KEY,"
                    + "Ma_Nguoi_Tao BIGINT,Request_ID VARCHAR(64),Instance_ID VARCHAR(64),Gui_Luc TIMESTAMP,Da_Gui_Luc TIMESTAMP)");
            var repo = new RoomRepository(connections);
            var owner = new SessionValidator(connections, Clock.systemUTC()).validate("A".repeat(43)).orElseThrow();
            var service = new RoomService(repo, Clock.systemUTC(), "test", new byte[32], event -> {});
            assertTrue(service.matchesPin("123456", new PasswordHasher().hash("123456")));
            var now = Instant.parse("2026-12-16T00:00:00Z");
            for (int i = 1; i <= 2; i++) {
                String code = "MMR-AAAAAAAAAAAAAAA" + (i + 1);
                var start = now.plusSeconds(3600L * i);
                boolean protectedRoom = i == 2;
                var type = protectedRoom ? common.meeting.RoomType.PERSONAL : common.meeting.RoomType.SOCIAL;
                var requestId = UUID.randomUUID().toString();
                String pin = protectedRoom ? "4321" : "";
                var meeting = repo.reserve(owner, requestId, "test", "r_" + i,
                        code, "Room", service.schedulePinHash(pin), start, now,
                        hash -> hash == null ? pin.isEmpty() : service.matchesPin(pin, hash), type, "TEAM");
                assertEquals("REQUEST_ID_REUSE", assertThrows(RoomException.class,
                        () -> repo.reserve(owner, requestId, "test", "retry", code, "Room",
                                service.schedulePinHash("7331"), start, now,
                                hash -> hash != null && service.matchesPin("7331", hash))).code());
                assertEquals(protectedRoom, meeting.hasPin());
                assertEquals("TEAM", meeting.roomType());
                assertEquals(meeting, repo.reserve(owner, requestId, "test", "retry", code, "Room",
                        service.schedulePinHash(pin), start, now,
                        hash -> hash == null ? pin.isEmpty() : service.matchesPin(pin, hash), type, "TEAM"));
                assertEquals("REQUEST_ID_REUSE", assertThrows(RoomException.class,
                        () -> repo.reserve(owner, requestId, "test", "retry", code, "Room",
                                service.schedulePinHash(pin), start, now,
                                hash -> hash == null ? pin.isEmpty() : service.matchesPin(pin, hash), "EDUCATION")).code());
                assertEquals(protectedRoom, repo.schedules(1, "test", now).get(i-1).hasPin());
                assertEquals("TEAM", repo.schedules(1, "test", now).get(i-1).roomType());
                assertEquals("SCHEDULE_TOO_EARLY", assertThrows(RoomException.class,
                        () -> repo.activateSchedule(owner, "test", "live", code, hash -> true, true, now)).code());
                if (protectedRoom) assertEquals("WRONG_PIN", assertThrows(RoomException.class,
                        () -> repo.activateSchedule(owner, "test", "live", code,
                                hash -> service.matchesPin("1234", hash), true, start)).code());
                var opened = repo.activateSchedule(owner, "test", "live", code,
                        hash -> protectedRoom && service.matchesPin(pin, hash), true, start);
                assertEquals(code, opened.joinCode());
                assertEquals(type, opened.roomType());
                assertEquals(protectedRoom ? 2 : 20, opened.capacity());
                assertNotEquals("4321", opened.pinHash());
            }
            service.close();
            sql.execute("DROP ALL OBJECTS");
        }
    }
}
