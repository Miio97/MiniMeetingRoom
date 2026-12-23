package server.admin;

import common.admin.Limit;
import common.signaling.SignalException;

import java.sql.*;
import java.util.*;

final class RoomTrash {
    private RoomTrash() {}

    // Only a never-opened reservation expires with its booking window. Once
    // activated, a scheduled room follows the same retention as any other room.
    private static final String ELIGIBLE =
            """
FROM Phong_Hop p JOIN MMR_Phong_Van_Hanh x ON x.Ma_Phong=p.Ma_Phong
LEFT JOIN Lich_Hen l ON l.Ma_Phong=p.Ma_Phong AND (l.Ngay_Xoa IS NULL OR x.Server_Epoch='reserved')
WHERE p.Trang_Thai='DA_DONG'
  AND NOT EXISTS (SELECT 1 FROM MMR_Admin_Trash t WHERE t.Room_Id=p.Ma_Phong)
  AND NOT EXISTS (SELECT 1 FROM Thanh_Vien_Phong v WHERE v.Ma_Phong=p.Ma_Phong AND v.Roi_Phong_Luc IS NULL)
  AND NOT EXISTS (SELECT 1 FROM Phan_Bo_Phong_SFU a WHERE a.Ma_Phong=p.Ma_Phong AND a.Dang_Phan_Bo=1)
  AND ((x.Server_Epoch<>'reserved' AND p.Ngay_Dong<=TIMESTAMPADD(DAY,?,UTC_TIMESTAMP()))
    OR (x.Server_Epoch='reserved' AND l.Ma_Lich_Hen IS NOT NULL
        AND (l.Ngay_Xoa IS NOT NULL OR l.Bat_Dau_Luc<=TIMESTAMPADD(MINUTE,?,UTC_TIMESTAMP()))))
  AND NOT EXISTS (SELECT 1 FROM Lich_Hen f WHERE f.Ma_Phong=p.Ma_Phong
                  AND (f.Ngay_Xoa IS NULL OR x.Server_Epoch='reserved')
                  AND f.Ma_Lich_Hen<>l.Ma_Lich_Hen)
""";

    static int collect(Connection db) throws SQLException {
        var ids = new ArrayList<Long>();
        try (var q = db.prepareStatement("SELECT p.Ma_Phong " + ELIGIBLE + " LIMIT 50")) {
            bind(q);
            try (var rows = q.executeQuery()) {
                while (rows.next()) ids.add(rows.getLong(1));
            }
        }
        if (ids.isEmpty()) return 0;
        db.setTransactionIsolation(Connection.TRANSACTION_READ_COMMITTED);
        db.setAutoCommit(false);
        int count = 0;
        try (var q =
                        db.prepareStatement(
                                "SELECT l.Ma_Lich_Hen "
                                        + ELIGIBLE
                                        + " AND p.Ma_Phong=? FOR UPDATE SKIP LOCKED");
                var add =
                        db.prepareStatement(
                                "INSERT INTO MMR_Admin_Trash(Room_Id,Schedule_Id) VALUES (?,?)");
                var hide =
                        db.prepareStatement(
                                "UPDATE Lich_Hen SET Ngay_Xoa=UTC_TIMESTAMP() WHERE"
                                    + " Ma_Lich_Hen=? AND Ngay_Xoa IS NULL")) {
            for (long id : ids) {
                bind(q);
                q.setLong(3, id);
                try (var rows = q.executeQuery()) {
                    if (rows.next()) {
                        Long schedule = rows.getObject(1, Long.class);
                        add.setLong(1, id);
                        add.setObject(2, schedule);
                        add.executeUpdate();
                        if (schedule != null) {
                            hide.setLong(1, schedule);
                            hide.executeUpdate();
                        }
                        count++;
                    }
                }
                db.commit();
            }
        } catch (SQLException e) {
            db.rollback();
            throw e;
        } finally {
            db.setAutoCommit(true);
        }
        return count;
    }

    private static void bind(PreparedStatement q) throws SQLException {
        q.setInt(1, -AdminPolicy.value(Limit.DAYS));
        q.setInt(2, -AdminPolicy.value(Limit.WINDOW));
    }

    // Caller owns the transaction, including the audit record and historical totals.
    static void purge(Connection db, SortedSet<Long> ids) throws SQLException, SignalException {
        if (ids.isEmpty() || ids.size() > 50) throw new SignalException("INVALID_REQUEST");
        try (var lock =
                        db.prepareStatement(
                                """
SELECT t.Room_Id,t.Schedule_Id FROM MMR_Admin_Trash t
JOIN Phong_Hop p ON t.Room_Id=p.Ma_Phong
WHERE t.Id=? AND p.Trang_Thai='DA_DONG'
AND NOT EXISTS (SELECT 1 FROM Lich_Hen l WHERE l.Ma_Phong=p.Ma_Phong AND l.Ngay_Xoa IS NULL)
AND NOT EXISTS (SELECT 1 FROM Thanh_Vien_Phong v WHERE v.Ma_Phong=p.Ma_Phong AND v.Roi_Phong_Luc IS NULL)
AND NOT EXISTS (SELECT 1 FROM Phan_Bo_Phong_SFU a WHERE a.Ma_Phong=p.Ma_Phong AND a.Dang_Phan_Bo=1)
AND NOT EXISTS (SELECT 1 FROM Tin_Nhan m WHERE m.Ma_Phong=p.Ma_Phong)
FOR UPDATE
""");
                var trash = db.prepareStatement("DELETE FROM MMR_Admin_Trash WHERE Id=?");
                var schedule =
                        db.prepareStatement(
                                "DELETE FROM Lich_Hen WHERE Ma_Lich_Hen=? AND Ngay_Xoa IS NOT"
                                    + " NULL");
                var room =
                        db.prepareStatement(
                                "DELETE FROM Phong_Hop WHERE Ma_Phong=? AND Trang_Thai='DA_DONG'");
                var totals =
                        db.prepareStatement(
                                """
INSERT INTO MMR_Admin_Daily(Day_VN,Deleted_Rooms,Deleted_Schedules)
VALUES (DATE(UTC_TIMESTAMP()+INTERVAL 7 HOUR),1,?)
ON DUPLICATE KEY UPDATE Deleted_Rooms=Deleted_Rooms+1, Deleted_Schedules=Deleted_Schedules+?
""")) {
            for (long id : ids) {
                lock.setLong(1, id);
                try (var row = lock.executeQuery()) {
                    if (!row.next()) throw new SignalException("TRASH_BUSY");
                    long roomId = row.getLong(1);
                    Long scheduleId = row.getObject(2, Long.class);
                    trash.setLong(1, id);
                    trash.executeUpdate();
                    if (scheduleId != null) {
                        schedule.setLong(1, scheduleId);
                        if (schedule.executeUpdate() != 1) throw new SignalException("TRASH_BUSY");
                    }
                    room.setLong(1, roomId);
                    if (room.executeUpdate() != 1) throw new SignalException("TRASH_BUSY");
                    totals.setInt(1, scheduleId == null ? 0 : 1);
                    totals.setInt(2, scheduleId == null ? 0 : 1);
                    totals.executeUpdate();
                }
            }
        }
    }
}
