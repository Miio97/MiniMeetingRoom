package server.admin;

import com.google.gson.*;

import java.sql.*;
import java.time.*;
import java.time.temporal.*;
import java.util.*;

final class Dashboard {
    private static final ZoneId VN = ZoneId.of("Asia/Ho_Chi_Minh");
    private volatile JsonObject cached;
    private long lastRefresh;

    synchronized void invalidate() {
        cached = null;
    }

    synchronized JsonObject read(Connection db, String unit) throws SQLException {
        boolean first = lastRefresh == 0;
        if (cached == null || System.currentTimeMillis() - lastRefresh >= 300000) {
            try (var s = db.createStatement()) {
                s.setQueryTimeout(5);
                s.executeUpdate(
                        """
INSERT INTO MMR_Admin_Daily(Day_VN,Signups)
SELECT d,n FROM (SELECT DATE(Ngay_Tao+INTERVAL 7 HOUR) d, COUNT(*) n FROM Nguoi_Dung
"""
                                + (first
                                        ? ""
                                        : " WHERE Ngay_Tao >= DATE(UTC_TIMESTAMP() + INTERVAL 7"
                                              + " HOUR) - INTERVAL 1 DAY - INTERVAL 7 HOUR ")
                                + " GROUP BY d) AS totals ON DUPLICATE KEY UPDATE"
                                + " Signups=totals.n");
                var out = new JsonObject();
                try (var row =
                        s.executeQuery(
                                """
SELECT (SELECT COUNT(*) FROM Nguoi_Dung),
  (SELECT COUNT(*) FROM Phong_Hop)+COALESCE(SUM(Deleted_Rooms),0),
  (SELECT COUNT(*) FROM Lich_Hen)+COALESCE(SUM(Deleted_Schedules),0),
  (SELECT COUNT(*) FROM Nguoi_Dung u LEFT JOIN MMR_Last_Seen a ON a.User_Id=u.Ma_Nguoi_Dung
   WHERE GREATEST(COALESCE(a.Seen_At,u.Ngay_Tao),COALESCE(u.Lan_Dang_Nhap_Cuoi,u.Ngay_Tao))
     < UTC_TIMESTAMP()-INTERVAL 30 DAY),
  (SELECT COUNT(*) FROM Phong_Hop WHERE Trang_Thai='DA_DONG' AND Ngay_Dong<UTC_TIMESTAMP()-INTERVAL 30 DAY),
  (SELECT COUNT(*) FROM MMR_Admin_Trash),
  (SELECT COUNT(*) FROM MMR_Feedback WHERE State<>'DONE'),
  (SELECT COUNT(*) FROM Phong_Hop)
FROM MMR_Admin_Daily
""")) {
                    row.next();
                    int i = 1;
                    for (String key :
                            List.of(
                                    "users",
                                    "rooms",
                                    "schedules",
                                    "idleUsers",
                                    "idleRooms",
                                    "trash",
                                    "feedback",
                                    "storedRooms")) out.addProperty(key, row.getLong(i++));
                }
                var daily = new TreeMap<LocalDate, Long>();
                try (var rows = s.executeQuery("SELECT Day_VN,Signups FROM MMR_Admin_Daily")) {
                    while (rows.next())
                        daily.put(rows.getObject(1, LocalDate.class), rows.getLong(2));
                }
                var today = LocalDate.now(VN);
                addSchedules(s, today, out);
                for (String period : List.of("DAY", "WEEK", "MONTH", "YEAR"))
                    out.add(period, series(daily, today, period));
                out.add("signupDays", out.get("DAY"));
                cached = out;
                lastRefresh = System.currentTimeMillis();
            }
        }
        var result = cached.deepCopy();
        for (String period : List.of("DAY", "WEEK", "MONTH", "YEAR")) {
            var points = result.remove(period);
            if (period.equals(unit)) result.add("growth", points);
        }
        return result;
    }

    static void addSchedules(Statement sql, LocalDate today, JsonObject out) throws SQLException {
        // A reservation is stored as a closed room even before it has ever opened.
        var days = new int[14];
        long upcoming = 0, completed = 0;
        try (var rows = sql.executeQuery("""
                SELECT CAST(TIMESTAMPADD(HOUR,7,l.Bat_Dau_Luc) AS DATE) AS day_vn, COUNT(*),
                  SUM(CASE WHEN l.Bat_Dau_Luc > UTC_TIMESTAMP() THEN 1 ELSE 0 END),
                  SUM(CASE WHEN l.Bat_Dau_Luc <= UTC_TIMESTAMP() AND p.Trang_Thai='DA_DONG'
                           AND x.Server_Epoch <> 'reserved' THEN 1 ELSE 0 END)
                FROM Lich_Hen l LEFT JOIN Phong_Hop p ON p.Ma_Phong=l.Ma_Phong
                LEFT JOIN MMR_Phong_Van_Hanh x ON x.Ma_Phong=l.Ma_Phong
                WHERE l.Ngay_Xoa IS NULL
                GROUP BY day_vn
                """)) {
            while (rows.next()) {
                long index = ChronoUnit.DAYS.between(today.minusDays(7), rows.getObject(1, LocalDate.class));
                if (index >= 0 && index < days.length) days[(int) index] = rows.getInt(2);
                upcoming += rows.getLong(3);
                completed += rows.getLong(4);
            }
        }
        var bars = new JsonArray();
        for (int count : days) bars.add(count);
        out.add("scheduleDays", bars);
        out.addProperty("upcomingSchedules", upcoming);
        out.addProperty("completedSchedules", completed);
    }

    static JsonArray series(NavigableMap<LocalDate, Long> daily, LocalDate today, String unit) {
        var start =
                switch (unit) {
                    case "YEAR" -> today.withDayOfYear(1);
                    case "MONTH" -> today.withDayOfMonth(1);
                    case "WEEK" -> today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY));
                    default -> today;
                };
        var step = ChronoUnit.valueOf(unit + "S");
        var array = new JsonArray();
        for (int i = 7; i >= 0; i--) {
            var from = start.minus(i, step);
            var point = new JsonObject();
            point.addProperty("date", from.toString());
            point.addProperty(
                    "count",
                    daily.subMap(from, true, from.plus(1, step), false).values().stream()
                            .mapToLong(Long::longValue)
                            .sum());
            array.add(point);
        }
        return array;
    }
}
