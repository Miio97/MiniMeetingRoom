package client.UI.components;

import javafx.scene.image.Image;
import java.awt.image.BufferedImage;
import java.io.*;
import javax.imageio.ImageIO;

/** Bounded clipboard image preparation on a client worker; no image processing on the server. */
public final class BoardImageCodec {
    public static final int MAX_BYTES = 512 * 1024, MAX_EDGE = 1280;
    public record Prepared(byte[] bytes, String extension, int width, int height) {}
    private BoardImageCodec() {}

    public static Prepared prepare(Image source) throws IOException {
        int sw = (int) source.getWidth(), sh = (int) source.getHeight();
        if (sw < 1 || sh < 1 || (long) sw * sh > 16_000_000 || source.getPixelReader() == null)
            throw new IOException("Ảnh không hợp lệ hoặc vượt quá 16 triệu điểm ảnh.");
        double scale = Math.min(1, (double) MAX_EDGE / Math.max(sw, sh));
        int w = Math.max(1, (int) (sw * scale)), h = Math.max(1, (int) (sh * scale));
        BufferedImage image = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
        var pixels = source.getPixelReader();
        for (int y = 0; y < h; y++) for (int x = 0; x < w; x++)
            image.setRGB(x, y, pixels.getArgb(Math.min(sw-1, (int) ((long) x*sw/w)), Math.min(sh-1, (int) ((long) y*sh/h))));
        var png = new ByteArrayOutputStream();
        ImageIO.write(image, "png", png);
        if (png.size() <= MAX_BYTES) return new Prepared(png.toByteArray(), "png", w, h);
        while (true) {
            var flattened = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
            var g = flattened.createGraphics();
            try { g.setColor(java.awt.Color.WHITE); g.fillRect(0, 0, w, h); g.drawImage(image, 0, 0, w, h, null); }
            finally { g.dispose(); }
            var jpeg = new ByteArrayOutputStream();
            ImageIO.write(flattened, "jpg", jpeg);
            if (jpeg.size() <= MAX_BYTES) return new Prepared(jpeg.toByteArray(), "jpg", w, h);
            w = Math.max(1, w * 3 / 4); h = Math.max(1, h * 3 / 4);
        }
    }

    public static Image decode(byte[] bytes) throws IOException {
        if (bytes.length > MAX_BYTES) throw new IOException("Ảnh bảng trắng vượt giới hạn 512 KB.");
        try (var in = ImageIO.createImageInputStream(new ByteArrayInputStream(bytes))) {
            var readers = ImageIO.getImageReaders(in);
            if (!readers.hasNext()) throw new IOException("Định dạng ảnh không hợp lệ.");
            var reader = readers.next();
            try {
                reader.setInput(in);
                int w = reader.getWidth(0), h = reader.getHeight(0);
                if (w < 1 || h < 1 || w > MAX_EDGE || h > MAX_EDGE) throw new IOException("Ảnh có kích thước quá lớn.");
            } finally { reader.dispose(); }
        }
        var image = new Image(new ByteArrayInputStream(bytes));
        if (image.isError()) throw new IOException("Không đọc được ảnh.");
        return image;
    }
}
