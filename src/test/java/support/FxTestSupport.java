package support;

import javafx.application.Platform;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

public final class FxTestSupport {
    public static void snapshot(javafx.scene.Node node, String file) {
        var image = node.snapshot(null, null);
        var buffered = new java.awt.image.BufferedImage((int) image.getWidth(), (int) image.getHeight(), java.awt.image.BufferedImage.TYPE_INT_ARGB);
        var pixels = image.getPixelReader();
        for (int y = 0; y < buffered.getHeight(); y++) for (int x = 0; x < buffered.getWidth(); x++) buffered.setRGB(x,y,pixels.getArgb(x,y));
        try { javax.imageio.ImageIO.write(buffered,"png",new java.io.File(file)); }
        catch (java.io.IOException e) { throw new AssertionError(e); }
    }
    private static boolean started;
    public static synchronized void start() throws Exception {
        if (started) return;
        var ready = new CountDownLatch(1);
        try { Platform.startup(ready::countDown); }
        catch (IllegalStateException alreadyStarted) { Platform.runLater(ready::countDown); }
        if (!ready.await(15, TimeUnit.SECONDS)) throw new AssertionError("JavaFX startup timed out");
        Platform.setImplicitExit(false);
        started = true;
    }
}
