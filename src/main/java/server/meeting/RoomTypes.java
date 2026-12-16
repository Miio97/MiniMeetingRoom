package server.meeting;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.Set;

/** Older installations can still serve meetings before migration 014 is applied. */
final class RoomTypes {
    private static final Set<String> TYPES = Set.of("MEETING", "EDUCATION", "TEAM", "DEVELOPMENT",
            "PRESENTATION", "IDEA", "INTERVIEW", "ENTERTAINMENT", "SCHEDULE", "PERSONAL", "SOCIAL", "CLASSROOM", "WEBINAR");
    private volatile Boolean installed;

    static String validate(String type) {
        if (type != null && !TYPES.contains(type)) throw new RoomException("INVALID_REQUEST");
        return type;
    }

    boolean available(Connection connection) throws SQLException {
        if (installed != null) return installed;
        try (var query = connection.prepareStatement("SELECT * FROM MMR_Phong_Van_Hanh WHERE 1=0");
             var rows = query.executeQuery()) {
            var meta = rows.getMetaData();
            for (int i = 1; i <= meta.getColumnCount(); i++) {
                if ("Loai_Phong".equalsIgnoreCase(meta.getColumnName(i))) return installed = true;
            }
            return installed = false;
        }
    }

    void store(Connection connection, long room, String type) throws SQLException {
        if (validate(type) == null || !available(connection)) return;
        try (var statement = connection.prepareStatement(
                "UPDATE MMR_Phong_Van_Hanh SET Loai_Phong=? WHERE Ma_Phong=?")) {
            statement.setString(1, type);
            statement.setLong(2, room);
            statement.executeUpdate();
        }
    }
}
