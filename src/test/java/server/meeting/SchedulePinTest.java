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
                    + "Ma_Nguoi_Tao BIGINT,Request_ID VARCHAR(64),Instance_ID VARCHAR(64),Gui_Luc TIMESTAMP,Da_Gui_Luc TIMESTAMP,Reminder_Version BIGINT DEFAULT 0)");
            var repo = new RoomRepository(connections);
            var owner = new SessionValidator(connections, Clock.systemUTC()).validate("A".repeat(43)).orElseThrow();
            var guest = new SessionValidator(connections, Clock.systemUTC()).validate("B".repeat(43)).orElseThrow();
            var now = Instant.parse("2026-12-16T00:00:00Z");
            var service = new RoomService(repo, Clock.fixed(now, java.time.ZoneOffset.UTC), "test", new byte[32], event -> {});
            assertTrue(service.matchesPin("123456", new PasswordHasher().hash("123456")));
            for (int i = 1; i <= 2; i++) {
                String code = "MMR-AAAAAAAAAAAAAAA" + (i + 1);
                var start = now.plusSeconds(3600L * i);
                boolean protectedRoom = i == 2;
                var type = protectedRoom ? common.meeting.RoomType.PERSONAL : common.meeting.RoomType.SOCIAL;
                var requestId = UUID.randomUUID().toString();
                String pin = protectedRoom ? "0321" : "";
                var meeting = repo.reserve(owner, requestId, "test", "r_" + i,
                        code, "Room", service.schedulePinHash(code, pin), start, now,
                        hash -> hash == null ? pin.isEmpty() : service.matchesPin(pin, hash), type, "TEAM");
                assertEquals("REQUEST_ID_REUSE", assertThrows(RoomException.class,
                        () -> repo.reserve(owner, requestId, "test", "retry", code, "Room",
                                service.schedulePinHash(code, "7331"), start, now,
                                hash -> hash != null && service.matchesPin("7331", hash))).code());
                assertEquals(protectedRoom, meeting.hasPin());
                assertEquals("TEAM", meeting.roomType());
                assertEquals(meeting, repo.reserve(owner, requestId, "test", "retry", code, "Room",
                        service.schedulePinHash(code, pin), start, now,
                        hash -> hash == null ? pin.isEmpty() : service.matchesPin(pin, hash), type, "TEAM"));
                assertEquals("REQUEST_ID_REUSE", assertThrows(RoomException.class,
                        () -> repo.reserve(owner, requestId, "test", "retry", code, "Room",
                                service.schedulePinHash(code, pin), start, now,
                                hash -> hash == null ? pin.isEmpty() : service.matchesPin(pin, hash), "EDUCATION")).code());
                assertEquals(pin, service.viewRoomPin(owner, code));
                assertEquals(protectedRoom ? "\nPIN phòng: " + pin : "",
                        service.reminderPin(code, repo.hostPinRecord(owner, "test", code, now)));
                assertEquals("HOST_REQUIRED", assertThrows(RoomException.class,
                        () -> service.viewRoomPin(guest, code)).code());
                assertEquals(protectedRoom, repo.schedules(1, "test", now).get(i-1).hasPin());
                assertEquals("TEAM", repo.schedules(1, "test", now).get(i-1).roomType());
                assertEquals("SCHEDULE_TOO_EARLY", assertThrows(RoomException.class,
                        () -> repo.activateSchedule(owner, "test", "live", code,
                                hash -> service.matchesPin(pin, hash), true, service.fleet().opening(), now)).code());
                assertEquals("SCHEDULE_NOT_FOUND", assertThrows(RoomException.class,
                        () -> repo.activateSchedule(guest, "test", "live", code,
                                hash -> true, true, service.fleet().opening(), start)).code());
                String openPin;
                if (!protectedRoom) {
                    assertEquals("HOST_REQUIRED", assertThrows(RoomException.class,
                            () -> service.resetSchedulePin(guest, code)).code());
                    service.resetSchedulePin(owner, code);
                    String added = service.viewRoomPin(owner, code);
                    openPin = added;
                    assertTrue(added.matches("[0-9]{6}"));
                    assertTrue(repo.schedules(1, "test", now).get(0).hasPin());
                    assertEquals("\nPIN phòng: " + added,
                            service.reminderPin(code, repo.hostPinRecord(owner, "test", code, now)));
                } else {
                    String legacy = "custom:" + new PasswordHasher().hash("5078");
                    try (var update = connection.prepareStatement(
                            "UPDATE Phong_Hop SET Ma_PIN_Bam=? WHERE Ma_Phong_Tham_Gia=?")) {
                        update.setString(1, legacy);
                        update.setString(2, code);
                        assertEquals(1, update.executeUpdate());
                    }
                    assertEquals("PIN_UNAVAILABLE", assertThrows(RoomException.class,
                            () -> service.viewRoomPin(owner, code)).code());
                    assertEquals("HOST_REQUIRED", assertThrows(RoomException.class,
                            () -> service.resetSchedulePin(guest, code)).code());
                    service.resetSchedulePin(owner, code);
                    String generated = service.viewRoomPin(owner, code);
                    openPin = generated;
                    assertTrue(generated.matches("[0-9]{6}"));
                    assertEquals("\nPIN phòng: " + generated,
                            service.reminderPin(code, repo.hostPinRecord(owner, "test", code, now)));
                    assertEquals("PIN_ALREADY_SET", assertThrows(RoomException.class,
                            () -> service.resetSchedulePin(owner, code)).code());
                    assertEquals(meeting, repo.schedules(1, "test", now).get(i-1));
                }
                var openingSession = owner;
                if (protectedRoom) {
                    // Another device joined a different room after the owner signed in.
                    String token = "Z".repeat(43);
                    sql.execute("INSERT INTO Phien_Dang_Nhap VALUES(99,1,'" + AuthService.tokenHash(token)
                            + "',TIMESTAMP '2099-01-01 00:00:00',NULL)");
                    sql.execute("""
                            INSERT INTO MMR_Yeu_Cau_Phong (Ma_Phien,Request_ID,Operation,Result_Code,Het_Han_Luc)
                            VALUES (99,'other-room','JOIN_ROOM','OK',TIMESTAMP '2099-01-01 00:00:00')
                            """);
                    assertEquals(openPin, service.viewRoomPin(owner, code));
                    assertEquals("DEVICE_REPLACED", assertThrows(RoomException.class,
                            () -> repo.activateSchedule(owner, "test", "live", code,
                                hash -> true, true, service.fleet().opening(), start)).code());
                    openingSession = new SessionValidator(connections, Clock.systemUTC()).validate(token).orElseThrow();
                    sql.execute("UPDATE Phien_Dang_Nhap SET Thu_Hoi_Luc=CURRENT_TIMESTAMP WHERE Ma_Phien=1");
                    assertEquals("SESSION_INVALID", assertThrows(RoomException.class,
                            () -> service.viewRoomPin(owner, code)).code());
                }
                var current = openingSession;
                assertEquals("WRONG_PIN", assertThrows(RoomException.class,
                        () -> repo.activateSchedule(current, "test", "live", code,
                                hash -> service.matchesPin("", hash), true, service.fleet().opening(), start)).code());
                assertEquals("WRONG_PIN", assertThrows(RoomException.class,
                        () -> repo.activateSchedule(current, "test", "live", code,
                                hash -> service.matchesPin("1234", hash), true, service.fleet().opening(), start)).code());
                var opened = repo.activateSchedule(current, "test", "live", code,
                        hash -> service.matchesPin(openPin, hash), true, service.fleet().opening(), start);
                if (protectedRoom) {
                    assertTrue(service.matchesPin(service.viewRoomPin(openingSession, code), opened.pinHash()));
                    assertFalse(service.matchesPin("", opened.pinHash()));
                }
                assertEquals(code, opened.joinCode());
                assertEquals(type, opened.roomType());
                assertEquals(protectedRoom ? 2 : 0, opened.capacity());
                assertNotEquals(pin, opened.pinHash());
            }
            service.close();
            sql.execute("DROP ALL OBJECTS");
        }
    }
}
