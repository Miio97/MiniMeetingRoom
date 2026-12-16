package server.auth;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.sql.SQLException;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Set;
import java.util.function.BiConsumer;

public final class Inbox {
    private final ConnectionProvider connections;
    private volatile BiConsumer<Long, JsonObject> push = (owner, change) -> {};

    public Inbox(ConnectionProvider connections) {
        this.connections = connections;
    }

    public void onChange(BiConsumer<Long, JsonObject> push) {
        this.push = push;
    }

    public void notify(long owner, String kind, String detail, String key) {
        try {
            insert(owner, kind, detail, key);
        } catch (SQLException failure) {
            // Never report a committed password change or booking as failed.
            System.err.println("INBOX_WRITE_FAILED " + failure.getSQLState());
        }
    }

    public void invite(java.util.Map<Long, String> grants, String code, String detail) throws SQLException {
        if (grants.isEmpty()) return;
        try (var connection = connections.getConnection();
                var query = connection.prepareStatement("""
                        INSERT INTO MMR_Thong_Bao
                        (Owner_Id, Kind, Detail, Created_Ms, Join_Code, Invitation_Id)
                        VALUES (?, 'INVITATION', ?, ?, ?, ?)
                        """)) {
            connection.setAutoCommit(false);
            try {
                for (var grant : grants.entrySet()) {
                    query.setLong(1, grant.getKey());
                    query.setString(2, detail);
                    query.setLong(3, System.currentTimeMillis());
                    query.setString(4, code);
                    query.setString(5, grant.getValue());
                    query.addBatch();
                }
                query.executeBatch();
                connection.commit();
            } catch (SQLException failure) {
                connection.rollback();
                throw failure;
            }
        }
        for (long owner : grants.keySet()) announce(owner, "INVITATION", detail);
    }

    private void insert(long owner, String kind, String detail, String key)
            throws SQLException {
        Runnable afterCommit;
        try (var connection = connections.getConnection()) {
            afterCommit = enqueue(connection, owner, kind, detail, key);
        } catch (SQLException e) {
            if (key != null && (e.getErrorCode() == 1062 || "23505".equals(e.getSQLState()))) return;
            throw e;
        }
        afterCommit.run();
    }

    /** Save in the caller's transaction. Only push the notification after a successful commit. */
    public Runnable enqueue(java.sql.Connection connection, long owner, String kind, String detail, String key)
            throws SQLException {
        try (var query = connection.prepareStatement("""
                        INSERT INTO MMR_Thong_Bao
                        (Owner_Id, Kind, Detail, Created_Ms, Event_Key)
                        VALUES (?, ?, ?, ?, ?)
                        """)) {
            query.setLong(1, owner);
            query.setString(2, kind);
            query.setString(3, detail);
            query.setLong(4, System.currentTimeMillis());
            query.setString(5, key);
            query.executeUpdate();
        }
        return () -> announce(owner, kind, detail);
    }

    private void announce(long owner, String kind, String detail) {
        var change = new JsonObject();
        change.addProperty("kind", kind);
        change.addProperty("detail", detail);
        push.accept(owner, change);
    }

    public JsonObject page(long owner, long before) throws SQLException {
        var result = new JsonObject();
        var items = new JsonArray();
        result.add("items", items);
        try (var connection = connections.getConnection();
                var list = connection.prepareStatement("""
                        SELECT Id, Kind, Detail, Created_Ms, Is_Read, Join_Code, Invitation_Id
                        FROM MMR_Thong_Bao WHERE Owner_Id=? AND Removed=FALSE AND Id<?
                        ORDER BY Id DESC LIMIT 21
                        """);
                var count = connection.prepareStatement("""
                        SELECT COUNT(*), (SELECT Image_Path FROM MMR_Avatar WHERE Owner_Id=?) FROM MMR_Thong_Bao
                        WHERE Owner_Id=? AND Removed=FALSE AND Is_Read=FALSE
                        """)) {
            list.setLong(1, owner);
            list.setLong(2, before > 0 ? before : Long.MAX_VALUE);
            try (var rows = list.executeQuery()) {
                while (rows.next()) {
                    if (items.size() == 20) {
                        result.addProperty("more", true);
                        break;
                    }
                    var item = new JsonObject();
                    item.addProperty("id", rows.getLong(1));
                    item.addProperty("kind", rows.getString(2));
                    item.addProperty("detail", rows.getString(3));
                    item.addProperty("created", rows.getLong(4));
                    item.addProperty("read", rows.getBoolean(5));
                    if (rows.getString(7) != null) {
                        item.addProperty("joinCode", rows.getString(6));
                        item.addProperty("invitationId", rows.getString(7));
                    }
                    items.add(item);
                }
            }
            count.setLong(1, owner);
            count.setLong(2, owner);
            try (var rows = count.executeQuery()) {
                rows.next();
                result.addProperty("unread", rows.getInt(1));
                result.addProperty("avatarVersion", java.util.Objects.toString(rows.getString(2), ""));
            }
        }
        return result;
    }

    public void update(long owner, long id, boolean delete) throws SQLException {
        if (id < 0) throw new IllegalArgumentException();
        // Preserve reminder deduplication even if the user clears history during an SMTP retry.
        String change = delete ? "Removed=TRUE, Detail='', Invitation_Id=NULL, Join_Code=NULL" : "Is_Read=TRUE";
        try (var connection = connections.getConnection();
                var query = connection.prepareStatement("UPDATE MMR_Thong_Bao SET " + change
                        + " WHERE Owner_Id=? AND Removed=FALSE" + (id == 0 ? "" : " AND Id=?"))) {
            query.setLong(1, owner);
            if (id != 0) query.setLong(2, id);
            if (query.executeUpdate() == 0) return;
        }
        push.accept(owner, new JsonObject());
    }

    public record Recipients(Set<Long> accounts, int requested) {}

    public Recipients resolve(String input, long sender) throws SQLException {
        var emails = new LinkedHashSet<String>();
        for (String email : input.toLowerCase(Locale.ROOT).split("[,;\\s]+")) {
            if (!email.isBlank()) emails.add(email);
        }
        if (emails.isEmpty() || emails.size() > 100) throw new IllegalArgumentException();
        var ids = new LinkedHashSet<Long>();
        String placeholders = String.join(",", java.util.Collections.nCopies(emails.size(), "?"));
        try (var connection = connections.getConnection();
                var query = connection.prepareStatement("SELECT n.Ma_Nguoi_Dung, n.Email, v.Account_Id, v.Consumed, v.Email"
                        + " FROM Nguoi_Dung n LEFT JOIN Auth_Email_OTP v ON v.Email=n.Email AND v.Purpose='VERIFIED'"
                        + " WHERE n.Trang_Thai='HOAT_DONG' AND LOWER(n.Email) IN (" + placeholders + ")")) {
            int i = 0;
            for (String address : emails) query.setString(++i, address);
            try (var rows = query.executeQuery()) {
                while (rows.next()) {
                    long id = rows.getLong(1);
                    String email = rows.getString(2);
                    if (id == sender || !emails.contains(email.toLowerCase(Locale.ROOT))) continue;
                    // Only older accounts may need the OTP service to recover a missing proof.
                    boolean verified = rows.getString(5) == null
                            ? EmailOtpService.isEmailVerified(connection, id, email)
                            : rows.getBoolean(4) && rows.getLong(3) == id && email.equalsIgnoreCase(rows.getString(5));
                    if (verified) ids.add(id);
                }
            }
        }
        return new Recipients(ids, emails.size());
    }
}
