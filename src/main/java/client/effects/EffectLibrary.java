package client.effects;

import java.io.IOException;
import java.nio.file.*;
import java.sql.*;

/** A library is local to the signed-in account on this machine. Frames and grants never enter it. */
public record EffectLibrary(Path path, String account) {
    public static EffectLibrary local(String account) {
        String local = System.getenv("LOCALAPPDATA");
        Path folder = local == null || local.isBlank()
                ? Path.of(System.getProperty("user.home"), ".minimeetingroom")
                : Path.of(local, "MiniMeetingRoom");
        return new EffectLibrary(folder.resolve("effects.db"), account);
    }

    private Connection open() throws SQLException, IOException {
        Files.createDirectories(path.getParent());
        Connection db = DriverManager.getConnection("jdbc:sqlite:" + path);
        try (Statement schema = db.createStatement()) {
            schema.execute("CREATE TABLE IF NOT EXISTS libraries(account TEXT PRIMARY KEY, library TEXT NOT NULL)");
            return db;
        } catch (SQLException failure) {
            db.close();
            throw failure;
        }
    }

    public String load() throws IOException, SQLException {
        try (Connection db = open();
                var query = db.prepareStatement("SELECT library FROM libraries WHERE account = ?")) {
            query.setString(1, account);
            try (var rows = query.executeQuery()) {
                return rows.next() ? rows.getString(1) : "";
            }
        }
    }

    public void save(String json) throws IOException, SQLException {
        try (Connection db = open();
                var query = db.prepareStatement("INSERT OR REPLACE INTO libraries VALUES (?, ?)")) {
            query.setString(1, account);
            query.setString(2, json);
            query.executeUpdate();
        }
    }
}
