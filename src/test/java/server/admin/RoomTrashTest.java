package server.admin;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.google.gson.JsonObject;
import java.sql.DriverManager;
import java.time.LocalDateTime;
import java.util.UUID;
import org.junit.jupiter.api.Test;

public class RoomTrashTest {
    public static LocalDateTime utcNow() {
        return LocalDateTime.of(2026, 12, 16, 12, 0);
    }

    @Test
    void unopenedBookingsExpireButOpenedRoomsKeepTheirFullRetention() throws Exception {
        var policy = new JsonObject();
        policy.addProperty("DAYS", 3);
        policy.addProperty("WINDOW", 15);
        try (var db = DriverManager.getConnection("jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=MySQL");
                var sql = db.createStatement()) {
            AdminPolicy.publish(policy);
            sql.execute("CREATE ALIAS UTC_TIMESTAMP FOR 'server.admin.RoomTrashTest.utcNow'");
            sql.execute("CREATE TABLE Phong_Hop(Ma_Phong BIGINT PRIMARY KEY,Trang_Thai VARCHAR,Ngay_Dong TIMESTAMP)");
            sql.execute("CREATE TABLE MMR_Phong_Van_Hanh(Ma_Phong BIGINT PRIMARY KEY,Server_Epoch VARCHAR)");
            sql.execute("CREATE TABLE Lich_Hen(Ma_Lich_Hen BIGINT PRIMARY KEY,Ma_Phong BIGINT,Bat_Dau_Luc TIMESTAMP,Ngay_Xoa TIMESTAMP)");
            sql.execute("CREATE TABLE MMR_Admin_Trash(Room_Id BIGINT PRIMARY KEY,Schedule_Id BIGINT)");
            sql.execute("CREATE TABLE Thanh_Vien_Phong(Ma_Phong BIGINT,Roi_Phong_Luc TIMESTAMP)");
            sql.execute("CREATE TABLE Phan_Bo_Phong_SFU(Ma_Phong BIGINT,Dang_Phan_Bo INT)");
            sql.execute("""
                    INSERT INTO Phong_Hop VALUES
                    (1,'DA_DONG',NULL), (2,'DA_DONG',NULL), (9,'DA_DONG',NULL),
                    (3,'DA_DONG','2026-12-13 12:00:01'), (4,'DA_DONG','2026-12-13 12:00:00'),
                    (5,'DA_DONG','2026-12-12 12:00:00'), (6,'DANG_HOP',NULL),
                    (7,'DA_DONG','2026-12-12 12:00:00'), (8,'DA_DONG','2026-12-12 12:00:00')
                    """);
            sql.execute("""
                    INSERT INTO MMR_Phong_Van_Hanh
                    SELECT Ma_Phong, CASE WHEN Ma_Phong IN (1,2,9) THEN 'reserved' ELSE 'started' END
                    FROM Phong_Hop
                    """);
            sql.execute("""
                    INSERT INTO Lich_Hen VALUES
                    (11,1,'2026-12-16 11:45:00',NULL), (12,2,'2026-12-16 11:45:01',NULL),
                    (13,3,'2026-12-01 10:00:00',NULL), (14,4,'2026-12-01 10:00:00',NULL),
                    (16,6,'2026-12-01 10:00:00',NULL),
                    (19,9,'2026-12-19 10:00:00','2026-12-15 09:00:00')
                    """);
            sql.execute("INSERT INTO Thanh_Vien_Phong VALUES (7,NULL)");
            sql.execute("INSERT INTO Phan_Bo_Phong_SFU VALUES (8,1)");
            assertEquals(4, RoomTrash.collect(db));
            try (var row = sql.executeQuery("SELECT Schedule_Id,Ngay_Xoa FROM MMR_Admin_Trash JOIN Lich_Hen ON Schedule_Id=Ma_Lich_Hen WHERE Room_Id=9")) {
                row.next();
                assertEquals(19, row.getLong(1));
                assertEquals(LocalDateTime.parse("2026-12-15T09:00"), row.getObject(2, LocalDateTime.class));
            }
            assertEquals(0, RoomTrash.collect(db));
            try (var rows = sql.executeQuery("SELECT GROUP_CONCAT(Room_Id ORDER BY Room_Id) FROM MMR_Admin_Trash")) {
                rows.next();
                assertEquals("1,4,5,9", rows.getString(1));
            }
            try (var rows = sql.executeQuery("SELECT GROUP_CONCAT(Ma_Phong ORDER BY Ma_Phong) FROM Lich_Hen WHERE Ngay_Xoa IS NOT NULL")) {
                rows.next();
                assertEquals("1,4,9", rows.getString(1));
            }
        } finally {
            AdminPolicy.stop();
        }
    }
}
