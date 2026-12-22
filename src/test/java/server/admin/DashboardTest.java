package server.admin;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.google.gson.JsonObject;

import org.junit.jupiter.api.Test;

import java.sql.DriverManager;
import java.time.LocalDate;
import java.time.LocalDateTime;

public class DashboardTest {
    public static LocalDateTime utcNow() {
        return LocalDateTime.of(2026, 12, 16, 12, 0);
    }

    @Test
    void calendarUsesVietnamDatesAndDoesNotCountUnopenedRoomsAsCompleted() throws Exception {
        try (var db = DriverManager.getConnection("jdbc:h2:mem:dashboard;MODE=MySQL");
                var sql = db.createStatement()) {
            sql.execute("CREATE ALIAS UTC_TIMESTAMP FOR 'server.admin.DashboardTest.utcNow'");
            sql.execute("CREATE TABLE Phong_Hop(Ma_Phong BIGINT PRIMARY KEY, Trang_Thai VARCHAR)");
            sql.execute("CREATE TABLE MMR_Phong_Van_Hanh(Ma_Phong BIGINT PRIMARY KEY, Server_Epoch VARCHAR)");
            sql.execute("CREATE TABLE Lich_Hen(Ma_Phong BIGINT, Bat_Dau_Luc TIMESTAMP, Ngay_Xoa TIMESTAMP)");
            sql.execute("INSERT INTO Phong_Hop VALUES (1,'DA_DONG'), (2,'DA_DONG'), (3,'DANG_HOAT_DONG')");
            sql.execute("INSERT INTO MMR_Phong_Van_Hanh VALUES (1,'reserved'), (2,'started'), (3,'started')");
            sql.execute("""
                    INSERT INTO Lich_Hen VALUES
                    (1,'2026-12-14 12:00:00',NULL), (2,'2026-12-15 17:00:00',NULL),
                    (3,'2026-12-16 11:00:00',NULL), (4,'2026-12-16 17:00:00',NULL),
                    (5,'2027-01-01 10:00:00',NULL), (6,'2026-12-16 18:00:00','2026-12-16 09:00:00')
                    """);
            var out = new JsonObject();
            Dashboard.addSchedules(sql, LocalDate.of(2026, 12, 16), out);
            assertEquals(2, out.get("upcomingSchedules").getAsInt());
            assertEquals(1, out.get("completedSchedules").getAsInt());
            assertEquals("[0,0,0,0,0,1,0,2,1,0,0,0,0,0]", out.get("scheduleDays").toString());
        }
    }
}
