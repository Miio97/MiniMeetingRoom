package client.UI;

import client.UI.components.*;
import client.meeting.MeetingSession;
import com.google.gson.JsonObject;
import common.meeting.MiniGame;
import common.meeting.ParticipantView;
import common.meeting.RoomRole;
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

    @Test void gameSettingsAndResultsFollowHostAndFrozenRound() throws Exception {
        fx(() -> {
            var sent = new java.util.ArrayList<JsonObject>();
            var members = java.util.List.of(
                    new ParticipantView("a", "Minh Anh", RoomRole.HOST, null),
                    new ParticipantView("b", "Hoàng Nam", RoomRole.MEMBER, null),
                    new ParticipantView("c", "Thu Linh", RoomRole.MEMBER, null));
            try (var pane = new MiniGamePane(() -> 8000, (action, body) -> {
                assertEquals("GAME_START", action);
                sent.add(body);
            })) {
                var root = new StackPane(pane);
                ThemeManager.setLight(true);
                ThemeManager.attach(root);
                var scene = new Scene(root, 1024, 520);
                scene.getStylesheets().add(getClass().getResource("/styles/app.css").toExternalForm());
                pane.update(MiniGame.idle(1, true), members, false);
                assertNull(pane.lookup("#game-start"));
                pane.update(MiniGame.idle(1, true), members, true);
                root.applyCss(); root.layout();
                var start = (Button) pane.lookup("#game-start");
                var time = (TextField) pane.lookup("#game-seconds");
                assertTrue(time.getWidth() >= 56);
                time.setText("61");
                assertTrue(start.isDisabled());
                time.setText("5");
                ((TextField) pane.lookup("#game-name-b")).setText("Nam");
                snapshot(root, "target/game-setup.png");
                start.fire();
                assertEquals("WHEEL", sent.getFirst().get("kind").getAsString());
                assertEquals("Nam", sent.getFirst().getAsJsonArray("players").get(1).getAsJsonObject().get("name").getAsString());
                int rev = 1;
                for (String kind : java.util.List.of("WHEEL", "DUCKS", "ROULETTE")) {
                    var round = new MiniGame(++rev, 1, kind,
                            java.util.List.of(new MiniGame.Player("a", "Minh Anh"), new MiniGame.Player("b", "Nam"),
                                    new MiniGame.Player("c", "Thu Linh")), 5, 1000, 1);
                    pane.update(round, members, true);
                    pane.update(round, members.subList(0, 1), true);
                    root.applyCss(); root.layout();
                    assertEquals("Chiến thắng · #2  Nam", ((Label) pane.lookup("#game-status")).getText());
                    assertTrue(pane.getCenter().isVisible());
                    snapshot(root, "target/game-" + kind + ".png");
                    ((Button) pane.lookup("#game-replay")).fire();
                    root.applyCss(); root.layout();
                    assertTrue(pane.lookup("#game-start").isDisabled());
                    pane.update(round, members, true);
                    root.resize(640, 440); root.applyCss(); root.layout();
                    assertFalse(pane.lookup("#game-start").isDisabled());
                    root.resize(1024, 520);
                }
            }
        });
    }

    @Test void boardRailFitsAndKeepsAccessibleLabelsAtMeetingWidths() throws Exception {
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
                    var scroll = (ScrollPane) board.lookup(".scroll-pane");
                    var rail = (VBox) scroll.getContent();
                    assertTrue(scroll.getBoundsInParent().getMaxY() <= board.getCenter().getBoundsInLocal().getHeight());
                    assertTrue(scroll.getWidth() < 70);
                    for (var child : rail.getChildren()) {
                        assertNotNull(child.getAccessibleText());
                        assertTrue(child.getBoundsInParent().getMaxX() <= scroll.getWidth());
                        assertTrue(child.getLayoutY()+child.getLayoutBounds().getHeight() <= rail.getHeight()+.5, child.getAccessibleText()+" at "+child.getLayoutY()+" in "+rail.getHeight());
                    }
                    assertTrue(board.getCenter().getBoundsInParent().getHeight() > 300);
                    if (width == 720 || width == 1000) snapshot(root, "target/whiteboard-" + width + ".png");
                }
                var shapes = board.lookupAll(".toggle-button").stream()
                        .filter(ToggleButton.class::isInstance).map(ToggleButton.class::cast)
                        .filter(b -> java.util.Set.of("Đường thẳng","Mũi tên","Chữ nhật","Elip").contains(b.getText())).toList();
                assertEquals(4, shapes.size());
                var arrow = shapes.stream().filter(b -> "Mũi tên".equals(b.getText())).findFirst().orElseThrow();
                arrow.fire();
                assertTrue(arrow.isSelected());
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
