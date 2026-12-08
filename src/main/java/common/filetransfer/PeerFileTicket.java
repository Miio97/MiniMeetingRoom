package common.filetransfer;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.Arrays;
import java.util.Base64;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/** Short-lived authorization for a single file offer on the sender's TLS connection. */
public final class PeerFileTicket {
    private static final int BODY_BYTES = Long.BYTES + 12;
    private static final int MAC_BYTES = 32;
    private static final int LIFETIME_SECONDS = 60;
    private static final int CLOCK_SKEW_SECONDS = 10;
    private static final SecureRandom RANDOM = new SecureRandom();

    private PeerFileTicket() {}

    public static String issue(byte[] secret, String shareId, Instant now) {
        byte[] body = new byte[BODY_BYTES];
        RANDOM.nextBytes(body);
        ByteBuffer.wrap(body).putLong(now.getEpochSecond() + LIFETIME_SECONDS);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(
                ByteBuffer.allocate(BODY_BYTES + MAC_BYTES)
                        .put(body)
                        .put(sign(secret, shareId, body))
                        .array());
    }

    public static boolean verify(byte[] secret, String shareId, String ticket, Instant now) {
        if (ticket == null || ticket.length() != 70) return false;
        byte[] bytes;
        try {
            bytes = Base64.getUrlDecoder().decode(ticket);
        } catch (IllegalArgumentException invalid) {
            return false;
        }
        if (bytes.length != BODY_BYTES + MAC_BYTES) return false;
        long expiry = ByteBuffer.wrap(bytes).getLong();
        long current = now.getEpochSecond();
        if (expiry < current - CLOCK_SKEW_SECONDS
                || expiry > current + LIFETIME_SECONDS + CLOCK_SKEW_SECONDS) return false;
        return MessageDigest.isEqual(
                sign(secret, shareId, Arrays.copyOf(bytes, BODY_BYTES)),
                Arrays.copyOfRange(bytes, BODY_BYTES, bytes.length));
    }

    private static byte[] sign(byte[] secret, String shareId, byte[] body) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret, "HmacSHA256"));
            mac.update(shareId.getBytes(StandardCharsets.US_ASCII));
            return mac.doFinal(body);
        } catch (GeneralSecurityException unavailable) {
            throw new IllegalStateException("Peer file ticket unavailable", unavailable);
        }
    }
}
