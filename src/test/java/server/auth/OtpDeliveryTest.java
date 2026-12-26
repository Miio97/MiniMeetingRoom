package server.auth;

import org.junit.jupiter.api.Test;
import java.sql.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicReference;
import static org.junit.jupiter.api.Assertions.*;

class OtpDeliveryTest {
    @Test void deliveryReleasesConnectionAndFailurePreservesPreviousCode() throws Exception {
        var url = "jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=MySQL";
        var borrowed = new AtomicReference<Connection>();
        ConnectionProvider provider = () -> {
            var connection = DriverManager.getConnection(url);
            borrowed.set(connection);
            return connection;
        };
        try (var db = provider.getConnection(); var sql = db.createStatement()) {
            sql.execute("CREATE TABLE Auth_Email_OTP(Email VARCHAR, Purpose VARCHAR, Account_Id BIGINT, "
                    + "Consumed BOOLEAN DEFAULT FALSE, Code_Hash VARCHAR, Last_Sent_At TIMESTAMP, "
                    + "Expires_At TIMESTAMP, Attempts INT DEFAULT 0, Pending_Username VARCHAR, "
                    + "Pending_Display_Name VARCHAR, Pending_Password_Hash VARCHAR, Registration_Challenge_Hash VARCHAR, "
                    + "Delivery_Id VARCHAR, PRIMARY KEY(Email,Purpose))");
            sql.execute("CREATE TABLE Auth_Email_OTP_Send(Email VARCHAR,Purpose VARCHAR,Sent_At TIMESTAMP)");
            sql.execute("CREATE TABLE Nguoi_Dung(Ma_Nguoi_Dung BIGINT,Email VARCHAR,Trang_Thai VARCHAR)");
            sql.execute("INSERT INTO Nguoi_Dung VALUES(1,'otp@example.org','HOAT_DONG')");
            var hasher = new PasswordHasher();
            var delivered = new ArrayList<String>();
            var service = new EmailOtpService(provider, hasher, Clock.systemUTC(), (to, purpose, code) -> {
                try {
                    assertTrue(borrowed.get().isClosed(), "SMTP must not occupy a database connection");
                } catch (SQLException failure) { throw new AssertionError(failure); }
                delivered.add(code);
                if (delivered.size() == 2) throw new OtpMailSender.MailDeliveryException();
                if (delivered.size() == 3) {
                    try {
                        sql.execute("UPDATE Auth_Email_OTP SET Delivery_Id=NULL, Consumed=TRUE, Code_Hash=NULL");
                    } catch (SQLException failure) { throw new AssertionError(failure); }
                }
            }, SessionRevocationListener.NONE);
            assertTrue(service.requestReset("otp@example.org").success());
            sql.execute("UPDATE Auth_Email_OTP SET Last_Sent_At=NULL");
            assertTrue(service.requestReset("otp@example.org").success());
            assertTrue(service.requestReset("otp@example.org").success());
            assertEquals(2, delivered.size());
            try (var rows = sql.executeQuery("SELECT Code_Hash FROM Auth_Email_OTP")) {
                assertTrue(rows.next());
                assertTrue(hasher.verify(delivered.getFirst(), rows.getString(1)));
            }
            sql.execute("UPDATE Auth_Email_OTP SET Last_Sent_At=NULL");
            assertTrue(service.requestReset("otp@example.org").success());
            try (var rows = sql.executeQuery("SELECT Consumed,Code_Hash FROM Auth_Email_OTP")) {
                assertTrue(rows.next());
                assertTrue(rows.getBoolean(1));
                assertNull(rows.getString(2), "Late SMTP completion cannot reactivate a consumed challenge");
            }
            assertTrue(service.requestAccountCode(1, "otp@example.org", false).success());
            assertEquals(4, delivered.size());
            assertEquals("OTP_COOLDOWN", service.requestAccountCode(1, "otp@example.org", false).code());
        }
    }
}
