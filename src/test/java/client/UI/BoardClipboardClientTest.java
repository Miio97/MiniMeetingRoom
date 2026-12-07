package client.UI;

import client.UI.components.*;
import client.meeting.MeetingSession;
import javafx.application.Platform;
import javafx.scene.Scene;
import javafx.scene.image.WritableImage;
import javafx.scene.input.*;
import org.junit.jupiter.api.*;
import java.time.Instant;
import java.util.concurrent.*;
import static org.junit.jupiter.api.Assertions.*;

class BoardClipboardClientTest {
    @BeforeAll static void toolkit() throws Exception { support.FxTestSupport.start(); }

    @Test void imagePreparationBoundsDimensionsAndPreservesSmallPngTransparency() throws Exception {
        var image = new WritableImage(2000, 1000);
        image.getPixelWriter().setArgb(0, 0, 0x804488cc);
        var prepared = BoardImageCodec.prepare(image);
        assertEquals(1280, prepared.width()); assertEquals(640, prepared.height());
        assertTrue(prepared.bytes().length <= BoardImageCodec.MAX_BYTES);
        var decoded = BoardImageCodec.decode(prepared.bytes());
        assertEquals(1280, decoded.getWidth());
        int pixel = decoded.getPixelReader().getArgb(0, 0);
        assertEquals(0x80, pixel >>> 24);
        for (int shift : new int[] {0, 8, 16})
            assertEquals((0x804488cc >>> shift) & 255, (pixel >>> shift) & 255, 2);
    }

    @Test void noisyImageIsCompressedToTransferBudgetAndInvalidImagesAreRejected() throws Exception {
        var image = new WritableImage(1280, 1280);
        var random = new java.util.Random(1);
        for (int y = 0; y < 1280; y++) for (int x = 0; x < 1280; x++)
            image.getPixelWriter().setArgb(x, y, 0xff000000 | random.nextInt(0x1000000));
        var prepared = BoardImageCodec.prepare(image);
        assertTrue(prepared.bytes().length <= BoardImageCodec.MAX_BYTES);
        assertEquals("jpg", prepared.extension());
        assertDoesNotThrow(() -> BoardImageCodec.decode(prepared.bytes()));
        assertThrows(java.io.IOException.class, () -> BoardImageCodec.decode(new byte[] {1, 2, 3}));
        assertThrows(java.io.IOException.class, () -> BoardImageCodec.decode(new byte[BoardImageCodec.MAX_BYTES+1]));
    }

    @Test void shortcutPastesMultilineTextIntoBoardAndPermissionStopsPaste() throws Exception {
        var task = new FutureTask<Void>(() -> {
            var clipboard = Clipboard.getSystemClipboard();
            var previous = new java.util.HashMap<DataFormat, Object>();
            for (var format : clipboard.getContentTypes()) {
                var value = clipboard.getContent(format); if (value != null) previous.put(format, value);
            }
            var session = new MeetingSession("test", Instant.now().plusSeconds(60),
                    listener -> { throw new java.io.IOException("No network"); }, ignored -> null);
            var board = new WhiteboardPane(session, () -> {});
            try {
                new Scene(board, 800, 600);
                var content = new ClipboardContent(); content.putString("Dòng thứ nhất\nDòng thứ hai");
                clipboard.setContent(content);
                board.fireEvent(new KeyEvent(KeyEvent.KEY_PRESSED, "", "", KeyCode.V, false, true, false, false));
                assertEquals(1, session.interaction().strokes().size());
                assertEquals("Dòng thứ nhất\nDòng thứ hai", session.interaction().strokes().getFirst().text);
                session.interaction().onEvent("WB_PERMISSION", com.google.gson.JsonParser.parseString("{\"open\":false,\"editors\":[]}").getAsJsonObject());
                board.fireEvent(new KeyEvent(KeyEvent.KEY_PRESSED, "", "", KeyCode.V, false, true, false, false));
                assertEquals(1, session.interaction().strokes().size());
            } finally { board.close(); session.close(); clipboard.setContent(previous); }
            return null;
        });
        Platform.runLater(task); task.get(15, TimeUnit.SECONDS);
    }
}
