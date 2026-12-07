package client.UI;

import client.UI.components.*;
import client.meeting.MeetingSession;
import com.google.gson.JsonObject;
import javafx.application.Platform;
import javafx.scene.Scene;
import javafx.scene.control.*;
import javafx.scene.layout.*;
import org.junit.jupiter.api.*;
import java.time.Instant;
import java.util.concurrent.*;
import static org.junit.jupiter.api.Assertions.*;

class MeetingWorkspaceUpdatesTest {
    @BeforeAll static void toolkit() throws Exception {
        support.FxTestSupport.start();
    }

    private static void fx(Runnable action) throws Exception {
        var task = new FutureTask<>(action, null);
        Platform.runLater(task); task.get(15, TimeUnit.SECONDS);
    }

    private MeetingSession session() {
        return new MeetingSession("test", Instant.now().plusSeconds(60),
                listener -> { throw new java.io.IOException("No network in UI tests"); }, ignored -> null);
    }

    @Test void boardToolbarWrapsAndKeepsLabelsAtMeetingWidths() throws Exception {
        fx(() -> {
            var session = session();
            var board = new WhiteboardPane(session, () -> {});
            try {
                var root = new StackPane(board);
                ThemeManager.setLight(true);
                ThemeManager.attach(root);
                var scene = new Scene(root, 1000, 620);
                scene.getStylesheets().add(getClass().getResource("/styles/app.css").toExternalForm());
                for (int width : new int[] {720, 1000, 1280}) {
                    root.resize(width, 620); root.applyCss(); root.layout();
                    var toolbar = (FlowPane) ((VBox) board.getTop()).getChildren().getFirst();
                    assertTrue(toolbar.getHeight() >= 40);
                    for (var child : toolbar.getChildren()) {
                        if (child.isManaged() && child instanceof Region region) {
                            assertTrue(region.getWidth() + .5 >= region.prefWidth(-1), "Clipped toolbar control at " + width);
                            assertTrue(child.getBoundsInParent().getMaxX() <= width + .5);
                        }
                    }
                    assertTrue(board.getCenter().getBoundsInParent().getHeight() > 300);
                    if (width == 720 || width == 1000) snapshot(root, "target/whiteboard-" + width + ".png");
                }
                var shapes = ((FlowPane) ((VBox) board.getTop()).getChildren().getFirst()).getChildren().stream()
                        .filter(MenuButton.class::isInstance).map(MenuButton.class::cast)
                        .filter(m -> m.getText().startsWith("Hình:")).findFirst().orElseThrow();
                assertEquals(4, shapes.getItems().size());
                shapes.getItems().get(1).fire();
                assertEquals("Hình: Mũi tên", shapes.getText());
            } finally { board.close(); session.close(); }
        });
    }

    private static void snapshot(javafx.scene.Node node, String path) {
        var image = node.snapshot(null, null);
        var output = new java.awt.image.BufferedImage((int) image.getWidth(), (int) image.getHeight(), java.awt.image.BufferedImage.TYPE_INT_ARGB);
        var pixels = image.getPixelReader();
        for (int y = 0; y < output.getHeight(); y++)
            for (int x = 0; x < output.getWidth(); x++) output.setRGB(x, y, pixels.getArgb(x, y));
        try { javax.imageio.ImageIO.write(output, "png", new java.io.File(path)); }
        catch (java.io.IOException e) { throw new AssertionError(e); }
    }

    @Test void remoteDocumentSavePreservesLocalDraftAndBlocksStaleOverwrite() throws Exception {
        var ref = new MeetingDocumentPane[1]; var sessions = new MeetingSession[1];
        fx(() -> {
            var session = session(); sessions[0] = session;
            var doc = new JsonObject(); doc.addProperty("revision", 0); doc.addProperty("title", "Test"); doc.addProperty("text", "Ban đầu");
            session.interaction().updateDocument(doc);
            var pane = new MeetingDocumentPane(session, () -> {}); ref[0] = pane;
            new Scene(pane, 800, 600);
            ((TextArea) pane.lookup("#meeting-document-text")).setText("Bản đang soạn");
            var remote = doc.deepCopy(); remote.addProperty("revision", 1); remote.addProperty("text", "Bản người khác");
            session.interaction().updateDocument(remote);
        });
        fx(() -> {
            var pane = ref[0];
            try {
                assertEquals("Bản đang soạn", ((TextArea) pane.lookup("#meeting-document-text")).getText());
                assertTrue(((Button) pane.lookup("#meeting-document-save")).isDisabled());
            } finally { pane.close(); sessions[0].close(); }
        });
    }

    @Test void delayedDocumentCallbackCannotReplaceNewerVersion() throws Exception {
        var ref = new MeetingDocumentPane[1]; var sessions = new MeetingSession[1];
        fx(() -> {
            var session = session(); sessions[0] = session;
            var doc = new JsonObject(); doc.addProperty("revision", 0); doc.addProperty("title", "Test"); doc.addProperty("text", "Ban đầu");
            session.interaction().updateDocument(doc);
            var pane = new MeetingDocumentPane(session, () -> {}); ref[0] = pane;
            new Scene(pane, 800, 600);
            var newer = doc.deepCopy(); newer.addProperty("revision", 2); newer.addProperty("text", "Bản mới nhất");
            var older = doc.deepCopy(); older.addProperty("revision", 1); older.addProperty("text", "Bản cũ");
            pane.document(newer); pane.document(older);
        });
        fx(() -> {
            try {
                assertEquals("Bản mới nhất", ((TextArea) ref[0].lookup("#meeting-document-text")).getText());
            } finally { ref[0].close(); sessions[0].close(); }
        });
    }
}
