package server.auth;

import com.google.gson.JsonObject;
import java.awt.Color;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.*;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.SQLException;
import java.time.Clock;
import java.util.Base64;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Semaphore;
import java.util.function.BiPredicate;
import javax.imageio.ImageIO;
import javax.imageio.stream.MemoryCacheImageInputStream;

/** Separate bounded image requests. Neither room messages nor account records carry images. */
public final class Avatars {
    public static final int LIMIT = 5 * 1024 * 1024;
    private final ConnectionProvider connections;
    private final Clock clock;
    private final SessionValidator sessions;
    private final Inbox inbox;
    private final Path directory;
    private final Semaphore decoders = new Semaphore(2);
    private record Ticket(long owner, long expiry) {}
    private final ConcurrentHashMap<String, Ticket> tickets = new ConcurrentHashMap<>();

    public Avatars(ConnectionProvider connections, Clock clock, Inbox inbox) {
        this(connections, clock, inbox, Path.of("storage", "avatars"));
    }

    Avatars(ConnectionProvider connections, Clock clock, Inbox inbox, Path directory) {
        this.connections = connections;
        this.clock = clock;
        this.inbox = inbox;
        this.sessions = new SessionValidator(connections, clock);
        this.directory = directory;
    }

    String ticket(long owner) {
        tickets.values().removeIf(t -> t.expiry <= clock.millis());
        byte[] random = new byte[32];
        new java.security.SecureRandom().nextBytes(random);
        String key = Base64.getUrlEncoder().withoutPadding().encodeToString(random);
        tickets.put(key, new Ticket(owner, clock.millis() + 300_000));
        return key;
    }

    public JsonObject handle(String action, String credential, long target, String version,
            InputStream input, int length, BiPredicate<Long, Long> visible) throws SQLException {
        var result = new JsonObject();
        try {
            boolean upload = "AVATAR_UPLOAD".equals(action);
            Ticket ticket = upload && credential != null ? tickets.remove(credential) : null;
            long owner = ticket != null && ticket.expiry > clock.millis()
                    ? ticket.owner : sessions.validate(credential).map(SessionPrincipal::userId).orElse(0L);
            if (owner == 0) return error("SESSION_INVALID");
            if ("AVATAR_GET".equals(action)) {
                if (target == 0) target = owner;
                if (target != owner && !visible.test(owner, target)) return error("NOT_A_MEMBER");
                String path = current(target);
                result.addProperty("version", path);
                if (!path.isEmpty() && !path.equals(version))
                    result.addProperty("image", Base64.getEncoder().encodeToString(Files.readAllBytes(file(path))));
            } else if (upload || "AVATAR_DELETE".equals(action)) {
                byte[] image = null;
                if (upload) {
                    if (!decoders.tryAcquire()) return error("SERVER_BUSY");
                    try {
                        if (length > LIMIT) return error("AVATAR_TOO_LARGE");
                        byte[] data = input.readNBytes(length < 0 ? LIMIT + 1 : length);
                        if (length >= 0 && data.length != length) return error("INVALID_AVATAR");
                        if (data.length > LIMIT) return error("AVATAR_TOO_LARGE");
                        image = jpeg(data);
                    } finally {
                        decoders.release();
                    }
                }
                String path = replace(owner, image);
                result.addProperty("version", path);
                if (image != null) result.addProperty("image", Base64.getEncoder().encodeToString(image));
                if (ticket == null) inbox.notify(owner, "SECURITY",
                        upload ? "Ảnh đại diện vừa được cập nhật." : "Ảnh đại diện vừa được xóa.", null);
            } else return error("INVALID_REQUEST");
            result.addProperty("success", true);
            return result;
        } catch (IOException | IllegalArgumentException invalid) {
            return error("INVALID_AVATAR");
        }
    }

    private static JsonObject error(String code) {
        var result = new JsonObject();
        result.addProperty("success", false);
        result.addProperty("code", code);
        return result;
    }

    private Path file(String path) throws IOException {
        if (!path.matches("[a-f0-9-]{36}\\.jpg")) throw new IOException();
        return directory.resolve(path);
    }

    private String current(long owner) throws SQLException {
        try (var connection = connections.getConnection();
                var query = connection.prepareStatement("SELECT Image_Path FROM MMR_Avatar WHERE Owner_Id=?")) {
            query.setLong(1, owner);
            try (var rows = query.executeQuery()) {
                return rows.next() ? rows.getString(1) : "";
            }
        }
    }

    private synchronized String replace(long owner, byte[] image) throws SQLException, IOException {
        String previous = current(owner);
        String next = image == null ? "" : UUID.randomUUID() + ".jpg";
        if (image != null) {
            Files.createDirectories(directory);
            Files.write(file(next), image);
        }
        try (var connection = connections.getConnection();
                var statement = connection.prepareStatement(image == null
                        ? "DELETE FROM MMR_Avatar WHERE Owner_Id=?"
                        : "INSERT INTO MMR_Avatar(Owner_Id,Image_Path) VALUES (?,?) ON DUPLICATE KEY UPDATE Image_Path=?")) {
            statement.setLong(1, owner);
            if (image != null) {
                statement.setString(2, next);
                statement.setString(3, next);
            }
            statement.executeUpdate();
        } catch (SQLException failure) {
            if (image != null) Files.deleteIfExists(file(next));
            throw failure;
        }
        if (!previous.isEmpty()) {
            try { Files.deleteIfExists(file(previous)); }
            catch (IOException e) { System.err.println("AVATAR_CLEANUP_FAILED"); }
        }
        return next;
    }

    static byte[] jpeg(byte[] bytes) throws IOException {
        try (var stream = new MemoryCacheImageInputStream(new ByteArrayInputStream(bytes))) {
            var readers = ImageIO.getImageReaders(stream);
            if (!readers.hasNext()) throw new IOException();
            var reader = readers.next();
            try {
                String format = reader.getFormatName();
                if (!"JPEG".equalsIgnoreCase(format) && !"PNG".equalsIgnoreCase(format))
                    throw new IOException();
                reader.setInput(stream, true, true);
                int width = reader.getWidth(0), height = reader.getHeight(0);
                if (width < 1 || height < 1 || (long) width * height > 32_000_000L)
                    throw new IOException();
                int side = Math.min(width, height);
                var param = reader.getDefaultReadParam();
                param.setSourceRegion(new java.awt.Rectangle((width-side)/2, (height-side)/2, side, side));
                int step = Math.max(1, side / 512);
                param.setSourceSubsampling(step, step, 0, 0);
                var source = reader.read(0, param);
                var target = new BufferedImage(256, 256, BufferedImage.TYPE_INT_RGB);
                var graphics = target.createGraphics();
                try {
                    graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION,
                            RenderingHints.VALUE_INTERPOLATION_BICUBIC);
                    graphics.drawImage(source, 0, 0, 256, 256, Color.WHITE, null);
                } finally {
                    graphics.dispose();
                }
                var output = new ByteArrayOutputStream();
                ImageIO.write(target, "jpg", output);
                return output.toByteArray();
            } finally {
                reader.dispose();
            }
        }
    }
}
