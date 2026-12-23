package client.UI.admin;

import static org.junit.jupiter.api.Assertions.*;

import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Base64;
import java.util.Random;

import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

public class LogoImageTest {
    @TempDir Path directory;

    private static byte[] sample(int width, int height, String format) throws Exception {
        var random = new Random(71);
        var source = new BufferedImage(width, height, format.equals("png")
                ? BufferedImage.TYPE_INT_ARGB : BufferedImage.TYPE_INT_RGB);
        for (int y = 0; y < height; y++)
            for (int x = width / 8; x < width; x++)
                source.setRGB(x, y, random.nextInt() | 0xff000000);
        var out = new ByteArrayOutputStream();
        assertTrue(ImageIO.write(source, format, out));
        return out.toByteArray();
    }

    public static String preparedLogo(Path directory) throws Exception {
        var original = sample(300, 180, "png");
        assertTrue(original.length > 30_000 && original.length < 200 * 1024);
        return LogoImage.prepare(Files.write(directory.resolve("logo.png"), Arrays.copyOf(original, 200 * 1024)));
    }

    @Test
    void accepts200KbKeepingTransparencyAndAspectRatio() throws Exception {
        var data = preparedLogo(directory);
        assertTrue(data.length() <= 40_000);
        var result = ImageIO.read(new ByteArrayInputStream(Base64.getDecoder().decode(data)));
        assertEquals(0, result.getRGB(0, 0) >>> 24);
        assertEquals(255, result.getRGB(result.getWidth() - 1, 0) >>> 24);
        assertEquals(300.0 / 180, (double) result.getWidth() / result.getHeight(), .025);
    }

    @Test
    void keepsSmallLogosIntactAndFitsLargeJpeg() throws Exception {
        var file = directory.resolve("logo.jpg");
        var original = sample(40, 30, "jpeg");
        assertArrayEquals(original, Base64.getDecoder().decode(LogoImage.prepare(Files.write(file, original))));
        var large = sample(600, 400, "jpeg");
        assertTrue(large.length > 30_000 && large.length <= 200 * 1024);
        var encoded = LogoImage.prepare(Files.write(file, large));
        assertTrue(encoded.length() <= 40_000);
        assertNotNull(ImageIO.read(new ByteArrayInputStream(Base64.getDecoder().decode(encoded))));
    }

    @Test
    void refusesOversizedAndInvalidFiles() throws Exception {
        var file = directory.resolve("logo.png");
        Files.write(file, Arrays.copyOf(sample(100, 100, "png"), 200 * 1024 + 1));
        assertTrue(assertThrows(IllegalArgumentException.class,
                () -> LogoImage.prepare(file)).getMessage().contains("200 KB"));
        Files.write(file, sample(1601, 2, "png"));
        assertThrows(IllegalArgumentException.class, () -> LogoImage.prepare(file));
        Files.writeString(file, "invalid");
        assertThrows(IllegalArgumentException.class, () -> LogoImage.prepare(file));
    }
}
