package server.signalingapi;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import common.signaling.SignalException;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDateTime;
import java.time.ZoneOffset;

/** Read-only admin pages. Each query fetches one extra row to avoid counting the whole history. */
final class SfuAdminQueries {
    private static final int PAGE_SIZE = 50;
    private static final int TIMEOUT_SECONDS = 2;

    private SfuAdminQueries() {}

    static void requireAdmin(Connection db, long userId) throws SQLException, SignalException {
        try (var query = db.prepareStatement("SELECT 1 FROM Quan_Tri_Vien WHERE Ma_Nguoi_Dung = ?")) {
            query.setQueryTimeout(TIMEOUT_SECONDS);
            query.setLong(1, userId);
            try (var rows = query.executeQuery()) {
                if (!rows.next()) throw new SignalException("ADMIN_REQUIRED");
            }
        }
    }

    static JsonObject servers(Connection db, String after) throws SQLException {
        try (var query = db.prepareStatement("""
                SELECT s.Ma_SFU, s.Ten_SFU, s.Dia_Chi_Noi_Bo, s.Cong_Dieu_Khien,
                       s.Dia_Chi_Public, s.Trang_Thai, s.Bang_Thong_Toi_Da_Mbps, s.Lan_Kiem_Tra_Cuoi,
                       (SELECT COUNT(*) FROM Phan_Bo_Phong_SFU a
                        WHERE a.Ma_SFU = s.Ma_SFU AND a.Thoi_Gian_Ket_Thuc IS NULL) AS active_rooms
                FROM May_Chu_SFU s WHERE s.Ma_SFU > ? ORDER BY s.Ma_SFU LIMIT ?
                """)) {
            query.setString(1, after);
            query.setInt(2, PAGE_SIZE + 1);
            return page(query, true);
        }
    }

    static JsonObject allocations(Connection db, String sfuId, boolean activeOnly, long before)
            throws SQLException {
        // Without a hint MySQL can scan years of newer allocations from other SFUs.
        String hint = "";
        if (activeOnly) {
            hint = sfuId.isEmpty() ? "/*+ INDEX(a IX_PhanBo_KetThuc) */" : "/*+ INDEX(a IX_PhanBo_SFU) */";
        } else if (!sfuId.isEmpty()) {
            hint = "/*+ INDEX(a IX_PhanBo_SFU_LichSu) */";
        }
        String sql = """
                SELECT %s a.Ma_Phan_Bo, a.Ma_Phong, p.Ten_Phong, a.Ma_SFU,
                       a.Thoi_Gian_Bat_Dau, a.Thoi_Gian_Ket_Thuc
                FROM Phan_Bo_Phong_SFU a JOIN Phong_Hop p ON p.Ma_Phong = a.Ma_Phong
                WHERE a.Ma_Phan_Bo < ?
                """.formatted(hint)
                + (sfuId.isEmpty() ? "" : " AND a.Ma_SFU = ?")
                + (activeOnly ? " AND a.Thoi_Gian_Ket_Thuc IS NULL" : "")
                + " ORDER BY a.Ma_Phan_Bo DESC LIMIT ?";
        try (var query = db.prepareStatement(sql)) {
            query.setLong(1, before);
            int next = 2;
            if (!sfuId.isEmpty()) query.setString(next++, sfuId);
            query.setInt(next, PAGE_SIZE + 1);
            return page(query, false);
        }
    }

    private static JsonObject page(PreparedStatement query, boolean servers) throws SQLException {
        query.setQueryTimeout(TIMEOUT_SECONDS);
        var result = new JsonObject();
        var items = new JsonArray();
        try (var rows = query.executeQuery()) {
            while (items.size() < PAGE_SIZE && rows.next()) {
                var item = new JsonObject();
                item.addProperty("sfuId", rows.getString("Ma_SFU"));
                if (servers) {
                    item.addProperty("name", rows.getString("Ten_SFU"));
                    item.addProperty("internalAddress", rows.getString("Dia_Chi_Noi_Bo"));
                    item.addProperty("controlPort", rows.getInt("Cong_Dieu_Khien"));
                    item.addProperty("publicAddress", rows.getString("Dia_Chi_Public"));
                    item.addProperty("status", rows.getString("Trang_Thai"));
                    item.addProperty("maxMbps", rows.getObject("Bang_Thong_Toi_Da_Mbps", Long.class));
                    item.addProperty("lastCheckedAt", utc(rows, "Lan_Kiem_Tra_Cuoi"));
                    item.addProperty("activeRooms", rows.getLong("active_rooms"));
                } else {
                    item.addProperty("allocationId", rows.getLong("Ma_Phan_Bo"));
                    item.addProperty("roomId", rows.getLong("Ma_Phong"));
                    item.addProperty("roomName", rows.getString("Ten_Phong"));
                    item.addProperty("startedAt", utc(rows, "Thoi_Gian_Bat_Dau"));
                    item.addProperty("endedAt", utc(rows, "Thoi_Gian_Ket_Thuc"));
                }
                items.add(item);
            }
            result.add("items", items);
            result.addProperty("hasMore", items.size() == PAGE_SIZE && rows.next());
        }
        return result;
    }

    private static String utc(ResultSet rows, String column) throws SQLException {
        var value = rows.getObject(column, LocalDateTime.class);
        return value == null ? null : value.toInstant(ZoneOffset.UTC).toString();
    }
}
