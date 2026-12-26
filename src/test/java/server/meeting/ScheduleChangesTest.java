package server.meeting;

import org.junit.jupiter.api.Test;
import server.auth.SessionPrincipal;
import java.sql.DriverManager;
import java.time.Instant;
import java.util.UUID;
import static org.junit.jupiter.api.Assertions.*;

class ScheduleChangesTest {
    private static void createUsers(java.sql.Statement db, SessionPrincipal... users) throws java.sql.SQLException {
        db.execute("CREATE TABLE Nguoi_Dung(Ma_Nguoi_Dung BIGINT PRIMARY KEY, Email VARCHAR, Trang_Thai VARCHAR)");
        db.execute("CREATE TABLE Phien_Dang_Nhap(Ma_Phien BIGINT, Ma_Nguoi_Dung BIGINT, Token_Bam VARCHAR, Het_Han_Luc TIMESTAMP, Thu_Hoi_Luc TIMESTAMP)");
        db.execute("CREATE TABLE Auth_Email_OTP(Email VARCHAR, Account_Id BIGINT, Consumed BOOLEAN, Purpose VARCHAR)");
        for (var user : users) {
            String email = user.userId() + "@example.org";
            db.execute("INSERT INTO Nguoi_Dung VALUES (" + user.userId() + ",'" + email + "','HOAT_DONG')");
            db.execute("INSERT INTO Phien_Dang_Nhap VALUES (" + user.sessionId() + "," + user.userId()
                    + ",'" + user.tokenHash() + "',TIMESTAMP '2099-01-01 00:00:00',NULL)");
            db.execute("INSERT INTO Auth_Email_OTP VALUES ('" + email + "'," + user.userId() + ",TRUE,'VERIFIED')");
        }
    }

    @Test void bookingAndReplayUseTheOriginalRoomType() throws Exception {
        String url = "jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=MySQL;DATABASE_TO_UPPER=false";
        var repo = new RoomRepository(() -> DriverManager.getConnection(url));
        var now = Instant.parse("2026-12-01T00:00:00Z");
        var start = now.plusSeconds(7200);
        var owner = new SessionPrincipal(1, 1, "Owner", now.plusSeconds(3600), "A".repeat(43));
        try (var conn = DriverManager.getConnection(url); var db = conn.createStatement()) {
            createUsers(db, owner);
            db.execute("CREATE TABLE Lich_Hen(Ma_Lich_Hen BIGINT AUTO_INCREMENT PRIMARY KEY, Ma_Nguoi_Tao BIGINT, Ma_Phong BIGINT, Tieu_De VARCHAR, Bat_Dau_Luc TIMESTAMP, Ngay_Xoa TIMESTAMP, Lap_Lai VARCHAR)");
            db.execute("CREATE TABLE Phong_Hop(Ma_Phong BIGINT AUTO_INCREMENT PRIMARY KEY, Ma_Phong_Tham_Gia VARCHAR, Ten_Phong VARCHAR, Ma_PIN_Bam VARCHAR, Ma_Chu_Phong BIGINT, Trang_Thai VARCHAR, Da_Khoa BOOLEAN, So_Nguoi_Toi_Da INT, Ngay_Tao TIMESTAMP, Ma_Loai_Phong INT DEFAULT 1)");
            db.execute("CREATE TABLE MMR_Lich_Dat_Phong(Ma_Lich_Hen BIGINT PRIMARY KEY, Ma_Nguoi_Tao BIGINT, Request_ID VARCHAR, Instance_ID VARCHAR, Gui_Luc TIMESTAMP, Da_Gui_Luc TIMESTAMP, Reminder_Version BIGINT DEFAULT 0)");
            db.execute("CREATE TABLE MMR_Phong_Van_Hanh(Ma_Phong BIGINT PRIMARY KEY, Room_Opaque_ID VARCHAR, Instance_ID VARCHAR, Server_Epoch VARCHAR, Ngay_Tao TIMESTAMP, Loai_Phong VARCHAR)");
            var saved = repo.reserve(owner, "req", "test", "room", "abc", "Lesson", "hash", start, now, "EDUCATION");
            assertEquals(saved, repo.schedules(1, "test", now).getFirst());
            assertEquals("SCHEDULE_TIME_CONFLICT", assertThrows(RoomException.class, () ->
                    repo.reserve(owner, "dup", "test", "room2", "def", "Other", "hash",
                            start, now, "TEAM")).code());
            var nextSlot = start.plusSeconds(900);
            var next = repo.reserve(owner, "next", "test", "room2", "def", "Next", "hash",
                    nextSlot, now, "TEAM");
            assertEquals(next, repo.schedules(1, "test", now).getLast());
            assertEquals(saved, repo.reserve(owner, "req", "test", "room", "abc", "Lesson", "hash", start, now, "EDUCATION"));
            assertEquals("REQUEST_ID_REUSE", assertThrows(RoomException.class, () ->
                    repo.reserve(owner, "req", "test", "room", "abc", "Lesson", "hash", start, now, "TEAM")).code());
        }
    }

    @Test void onlyOwnerChangesFutureReservationsAndReminders() throws Exception {
        String url = "jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=MySQL;DATABASE_TO_UPPER=false";
        var repo = new RoomRepository(() -> DriverManager.getConnection(url));
        var now = Instant.parse("2026-12-01T00:00:00Z");
        var owner = new SessionPrincipal(1, 1, "Owner", now.plusSeconds(3600), "A".repeat(43));
        var guest = new SessionPrincipal(2, 2, "Guest", now.plusSeconds(3600), "B".repeat(43));
        try (var conn = DriverManager.getConnection(url); var db = conn.createStatement()) {
            createUsers(db, owner, guest);
            db.execute("CREATE TABLE Lich_Hen(Ma_Lich_Hen BIGINT PRIMARY KEY, Ma_Nguoi_Tao BIGINT, Ma_Phong BIGINT, Tieu_De VARCHAR, Bat_Dau_Luc TIMESTAMP, Ngay_Xoa TIMESTAMP)");
            db.execute("CREATE TABLE Phong_Hop(Ma_Phong BIGINT PRIMARY KEY, Ma_Phong_Tham_Gia VARCHAR, Ten_Phong VARCHAR, Ma_PIN_Bam VARCHAR, Ma_Loai_Phong INT DEFAULT 1, So_Nguoi_Toi_Da INT DEFAULT 20)");
            db.execute("CREATE TABLE MMR_Lich_Dat_Phong(Ma_Lich_Hen BIGINT PRIMARY KEY, Instance_ID VARCHAR, Gui_Luc TIMESTAMP, Da_Gui_Luc TIMESTAMP, Reminder_Version BIGINT DEFAULT 0)");
            db.execute("CREATE TABLE MMR_Phong_Van_Hanh(Ma_Phong BIGINT PRIMARY KEY, Server_Epoch VARCHAR, Loai_Phong VARCHAR)");
            db.execute("INSERT INTO Lich_Hen VALUES (1,1,1,'A','2026-12-02 00:00:00',NULL), (2,1,2,'B','2026-12-02 01:00:00',NULL)");
            db.execute("INSERT INTO Phong_Hop VALUES (1,'one','A',NULL,1,20),(2,'two','B',NULL,1,20)");
            db.execute("INSERT INTO MMR_Lich_Dat_Phong(Ma_Lich_Hen,Instance_ID,Gui_Luc,Da_Gui_Luc) VALUES (1,'test',NULL,NULL),(2,'test',NULL,NULL)");
            db.execute("INSERT INTO MMR_Phong_Van_Hanh VALUES (1,'reserved','MEETING'),(2,'reserved',NULL)");
            assertEquals("SCHEDULE_NOT_FOUND", assertThrows(RoomException.class,
                    () -> repo.changeSchedule(guest,"test","one",null,null,now,true,null)).code());
            var clash = now.plusSeconds(90000);
            assertEquals("SCHEDULE_TIME_CONFLICT", assertThrows(RoomException.class,
                    () -> repo.changeSchedule(owner,"test","one","C",clash,now,false,"TEAM")).code());
            var start = now.plusSeconds(7200);
            repo.changeSchedule(owner,"test","one","C",start,now,false,"TEAM");
            assertEquals("TEAM", repo.schedules(1,"test",now).getFirst().roomType());
            assertThrows(RoomException.class, () -> RoomTypes.validate("CUSTOM"));
            assertEquals("C", repo.schedules(1,"test",now).getFirst().title());
            try (var row = db.executeQuery("SELECT Gui_Luc FROM MMR_Lich_Dat_Phong WHERE Ma_Lich_Hen=1")) {
                assertTrue(row.next());
                assertEquals(start.minusSeconds(600), row.getTimestamp(1, java.util.Calendar.getInstance(java.util.TimeZone.getTimeZone("UTC"))).toInstant());
            }
            var due = start.minusSeconds(600);
            var beforeEdit = repo.claimReminder("test", due);
            assertNotNull(beforeEdit);
            var moved = start.plusSeconds(3600);
            repo.changeSchedule(owner, "test", "one", "Moved", moved, due, false, "TEAM");
            assertFalse(repo.currentReminder(beforeEdit));
            repo.completeReminder(beforeEdit, due.plusSeconds(2));
            var updated = repo.claimReminder("test", moved.minusSeconds(600));
            assertNotNull(updated, "An old delivery must not complete the edited appointment");
            assertEquals("Moved", updated.title());
            assertNotEquals(beforeEdit.eventKey(), updated.eventKey());
            repo.completeReminder(updated, moved.minusSeconds(590));
            assertFalse(repo.currentReminder(updated));
            repo.changeSchedule(owner, "test", "one", "Again", moved.plusSeconds(3600), moved.minusSeconds(580), false, "TEAM");
            var again = repo.claimReminder("test", moved.plusSeconds(3000));
            assertNotNull(again);
            assertNotEquals(updated.eventKey(), again.eventKey());
            repo.changeSchedule(owner,"test","one",null,null,now,true,null);
            assertFalse(repo.currentReminder(again));
            assertEquals(1,repo.schedules(1,"test",now).size());
            db.execute("UPDATE MMR_Phong_Van_Hanh SET Server_Epoch='live' WHERE Ma_Phong=2");
            assertEquals("SCHEDULE_ALREADY_OPENED", assertThrows(RoomException.class,
                    () -> repo.changeSchedule(owner,"test","two",null,null,now,true,null)).code());
        }
    }
}
