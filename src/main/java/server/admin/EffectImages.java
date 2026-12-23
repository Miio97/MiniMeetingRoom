package server.admin;

import common.admin.EffectOptions;
import common.signaling.SignalException;

import java.awt.*;
import java.awt.image.BufferedImage;
import java.io.*;
import java.nio.file.*;
import java.security.*;
import java.sql.*;
import java.util.*;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;

import javax.imageio.*;
import javax.imageio.stream.MemoryCacheImageInputStream;
import javax.imageio.stream.MemoryCacheImageOutputStream;

/** Incomplete uploads stay in RAM, scoped to one authenticated transport. */
final class EffectImages {
    private final Path directory;
    private final Map<String, Upload> uploads = new HashMap<>();
    private final Semaphore encoders = new Semaphore(2);

    EffectImages(Path directory) {
        this.directory = directory.toAbsolutePath().normalize();
    }

    private static final class Upload {
        final String token = UUID.randomUUID().toString();
        final ByteArrayOutputStream data = new ByteArrayOutputStream();
        long updated;
    }

    synchronized String append(String connection, String token, int offset, String encoded)
            throws SignalException {
        expire();
        if (encoded.isEmpty() || encoded.length() > 98304)
            throw new SignalException("INVALID_IMAGE");
        byte[] chunk;
        try {
            chunk = Base64.getDecoder().decode(encoded);
        } catch (IllegalArgumentException invalid) {
            throw new SignalException("INVALID_IMAGE");
        }
        var upload = uploads.get(connection);
        if (offset == 0 && token.isEmpty()) {
            if (upload == null && uploads.size() >= 4) throw new SignalException("SERVER_BUSY");
            upload = new Upload();
            uploads.put(connection, upload);
        } else if (upload == null || !upload.token.equals(token) || offset != upload.data.size()) {
            throw new SignalException("EFFECT_UPLOAD_EXPIRED");
        }
        if (offset + chunk.length > EffectOptions.MAX_IMAGE) {
            discard(connection);
            throw new SignalException("INVALID_IMAGE");
        }
        upload.data.writeBytes(chunk);
        upload.updated = System.nanoTime();
        return upload.token;
    }

    synchronized void discard(String connection) {
        uploads.remove(connection);
    }

    synchronized void expire() {
        long now = System.nanoTime();
        uploads.values().removeIf(u -> now - u.updated > TimeUnit.MINUTES.toNanos(2));
    }

    private synchronized byte[] take(String connection, String token, int length)
            throws SignalException {
        expire();
        var u = uploads.get(connection);
        if (u == null || !u.token.equals(token) || length != u.data.size())
            throw new SignalException("EFFECT_UPLOAD_EXPIRED");
        uploads.remove(connection);
        return u.data.toByteArray();
    }

    record ImageData(String file, byte[] bytes, int width, int height) {}

    ImageData compress(String connection, String token, int length, boolean sticker)
            throws SignalException {
        if (!encoders.tryAcquire()) throw new SignalException("SERVER_BUSY");
        try (var input =
                new MemoryCacheImageInputStream(
                        new ByteArrayInputStream(take(connection, token, length)))) {
            var readers = ImageIO.getImageReaders(input);
            if (!readers.hasNext()) throw new SignalException("INVALID_IMAGE");
            var reader = readers.next();
            try {
                if (!Set.of("PNG", "JPEG")
                        .contains(reader.getFormatName().toUpperCase(Locale.ROOT)))
                    throw new SignalException("INVALID_IMAGE");
                reader.setInput(input, true, true);
                int w = reader.getWidth(0), h = reader.getHeight(0);
                if (w < 1 || h < 1 || w > 8192 || h > 8192 || (long) w * h > 16_000_000)
                    throw new SignalException("INVALID_IMAGE");
                double scale = Math.min(1, (sticker ? 512.0 : 1600.0) / Math.max(w, h));
                int width = Math.max(1, (int) Math.round(w * scale));
                int height = Math.max(1, (int) Math.round(h * scale));
                var param = reader.getDefaultReadParam();
                int step = (int) (1 / scale);
                param.setSourceSubsampling(step, step, 0, 0);
                var source = reader.read(0, param);
                boolean alpha = source.getColorModel().hasAlpha();
                var result =
                        new BufferedImage(
                                width,
                                height,
                                alpha ? BufferedImage.TYPE_INT_ARGB : BufferedImage.TYPE_INT_RGB);
                var g = result.createGraphics();
                try {
                    g.setRenderingHint(
                            RenderingHints.KEY_INTERPOLATION,
                            RenderingHints.VALUE_INTERPOLATION_BICUBIC);
                    g.drawImage(source, 0, 0, width, height, null);
                } finally {
                    g.dispose();
                }
                String format = alpha || sticker ? "png" : "jpg";
                var out = new ByteArrayOutputStream();
                var writer = ImageIO.getImageWritersByFormatName(format).next();
                try (var output = new MemoryCacheImageOutputStream(out)) {
                    writer.setOutput(output);
                    var config = writer.getDefaultWriteParam();
                    config.setCompressionMode(ImageWriteParam.MODE_EXPLICIT);
                    config.setCompressionQuality(format.equals("png") ? .25f : .84f);
                    writer.write(null, new IIOImage(result, null, null), config);
                } finally {
                    writer.dispose();
                }
                if (out.size() > EffectOptions.MAX_IMAGE)
                    throw new SignalException("INVALID_IMAGE");
                return new ImageData(
                        UUID.randomUUID() + "." + format, out.toByteArray(), width, height);
            } finally {
                reader.dispose();
            }
        } catch (SignalException failure) {
            throw failure;
        } catch (IOException | RuntimeException badImage) {
            throw new SignalException("INVALID_IMAGE");
        } finally {
            encoders.release();
        }
    }

    private Path path(String name) throws IOException {
        if (!name.matches("[a-f0-9]{8}(-[a-f0-9]{4}){3}-[a-f0-9]{12}\\.(jpg|png)")
                || Files.isSymbolicLink(directory)
                || Files.isSymbolicLink(directory.getParent()))
            throw new IOException("EFFECT_STORAGE");
        return directory.resolve(name);
    }

    // Register first in autocommit. A crash before linking the image leaves a recoverable orphan.
    void store(Connection db, ImageData image) throws SQLException, SignalException {
        try (var q =
                db.prepareStatement(
                        """
                        INSERT INTO MMR_Tai_Nguyen_Hieu_Ung (Ten_Tep,Sha256,So_Byte,Rong,Cao)
                        VALUES (?,?,?,?,?)
                        """)) {
            q.setString(1, image.file());
            q.setString(
                    2,
                    HexFormat.of()
                            .formatHex(MessageDigest.getInstance("SHA-256").digest(image.bytes())));
            q.setInt(3, image.bytes().length);
            q.setInt(4, image.width());
            q.setInt(5, image.height());
            q.executeUpdate();
        } catch (NoSuchAlgorithmException impossible) {
            throw new AssertionError(impossible);
        }
        try {
            Path file = path(image.file());
            Files.createDirectories(directory);
            Files.write(file, image.bytes(), StandardOpenOption.CREATE_NEW);
        } catch (IOException e) {
            throw new SignalException("EFFECT_STORAGE");
        }
    }

    byte[] read(String name, int offset, int length) throws SignalException {
        try (var in = Files.newInputStream(path(name), LinkOption.NOFOLLOW_LINKS)) {
            in.skipNBytes(offset);
            var data = in.readNBytes(length);
            if (data.length != length) throw new EOFException();
            return data;
        } catch (IOException e) {
            throw new SignalException("EFFECT_STORAGE");
        }
    }

    // File names are server-generated, never reused or assignable by clients.
    boolean removeUnused(Connection db, String name) {
        if (name == null) return true;
        try (var check =
                db.prepareStatement(
                        """
                        SELECT 1 FROM MMR_Tai_Nguyen_Hieu_Ung t WHERE t.Ten_Tep=?
                        AND NOT EXISTS (SELECT 1 FROM MMR_Hieu_Ung h WHERE h.Ten_Tep=t.Ten_Tep)
                        AND NOT EXISTS (SELECT 1 FROM MMR_Effect_Public p WHERE p.Ten_Tep=t.Ten_Tep)
                        """)) {
            check.setString(1, name);
            try (var rows = check.executeQuery()) {
                if (!rows.next()) return true;
            }
            Files.deleteIfExists(path(name));
            try (var remove =
                    db.prepareStatement("DELETE FROM MMR_Tai_Nguyen_Hieu_Ung WHERE Ten_Tep=?")) {
                remove.setString(1, name);
                remove.executeUpdate();
            }
            return true;
        } catch (IOException | SQLException failure) {
            System.err.println("EFFECT_CLEANUP_PENDING");
            return false;
        }
    }

    void retryCleanup(Connection db) throws SQLException {
        try (var query =
                        db.prepareStatement(
                                """
SELECT t.Ten_Tep FROM MMR_Tai_Nguyen_Hieu_Ung t
WHERE t.Ngay_Tao < TIMESTAMPADD(HOUR,-1,CURRENT_TIMESTAMP)
AND NOT EXISTS (SELECT 1 FROM MMR_Hieu_Ung h WHERE h.Ten_Tep=t.Ten_Tep)
AND NOT EXISTS (SELECT 1 FROM MMR_Effect_Public p WHERE p.Ten_Tep=t.Ten_Tep)
LIMIT 25
""");
                var rows = query.executeQuery()) {
            while (rows.next()) removeUnused(db, rows.getString(1));
        }
    }
}
