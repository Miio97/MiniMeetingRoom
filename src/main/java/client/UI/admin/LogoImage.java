package client.UI.admin;

import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.Locale;

import javax.imageio.ImageIO;
import javax.imageio.stream.MemoryCacheImageInputStream;

/** The application profile is sent inline to both Desktop and Web, including older clients. */
final class LogoImage {
    static final int MAX_KB = 200;
    static final int MAX_BYTES = MAX_KB * 1024;
    static final int MAX_EDGE = 1600;
    // AdminPolicy accepts at most 40,000 Base64 characters for an inline logo.
    private static final int INLINE_BYTES = 30_000;

    private LogoImage() {}

    static String prepare(Path path) {
        try (var file = Files.newInputStream(path)) {
            byte[] bytes = file.readNBytes(MAX_BYTES + 1);
            if (bytes.length > MAX_BYTES)
                throw new IllegalArgumentException("Logo vượt quá " + MAX_KB + " KB.");
            try (var input = new MemoryCacheImageInputStream(new ByteArrayInputStream(bytes))) {
                var readers = ImageIO.getImageReaders(input);
                if (!readers.hasNext()) throw new IOException();
                var reader = readers.next();
                try {
                    reader.setInput(input, true, true);
                    String format = reader.getFormatName().toLowerCase(Locale.ROOT);
                    if (!format.equals("png") && !format.equals("jpeg")) throw new IOException();
                    if (reader.getWidth(0) > MAX_EDGE || reader.getHeight(0) > MAX_EDGE)
                        throw new IllegalArgumentException("Cạnh dài nhất của logo tối đa 1.600 px.");
                    var image = reader.read(0);
                    if (bytes.length > INLINE_BYTES) bytes = fit(image, format);
                    return Base64.getEncoder().encodeToString(bytes);
                } finally {
                    reader.dispose();
                }
            }
        } catch (IOException failure) {
            throw new IllegalArgumentException("Không đọc được logo. Hãy chọn ảnh PNG hoặc JPEG hợp lệ.", failure);
        }
    }

    private static byte[] fit(BufferedImage source, String format) throws IOException {
        int longest = Math.max(source.getWidth(), source.getHeight());
        boolean alpha = format.equals("png") && source.getColorModel().hasAlpha();
        // Render each candidate from the original to avoid compounding resampling losses.
        for (int edge = longest; edge >= 1; edge = edge * 4 / 5) {
            double scale = (double) edge / longest;
            int width = Math.max(1, (int) Math.round(source.getWidth() * scale));
            int height = Math.max(1, (int) Math.round(source.getHeight() * scale));
            var image = new BufferedImage(width, height,
                    alpha ? BufferedImage.TYPE_INT_ARGB : BufferedImage.TYPE_INT_RGB);
            var g = image.createGraphics();
            try {
                g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
                g.drawImage(source, 0, 0, width, height, null);
            } finally {
                g.dispose();
            }
            var output = new ByteArrayOutputStream();
            if (!ImageIO.write(image, format, output)) throw new IOException();
            if (output.size() <= INLINE_BYTES) return output.toByteArray();
        }
        throw new IOException();
    }
}
