package server.signalingapi;

import client.meeting.RoomInteraction;
import com.google.gson.*;
import common.signaling.SignalException;
import org.junit.jupiter.api.Test;
import java.util.List;
import java.util.concurrent.*;
import static org.junit.jupiter.api.Assertions.*;

class RoomInteractionUpdatesTest {
    @Test void screenAnnotationsSyncAndClearIndependentlyOfWhiteboard() throws Exception {
        try (var store = new RoomInteractionStore()) {
            store.stroke("room","owner",textStroke());
            var ink = textStroke();
            ink.addProperty("layer","screen");
            var change = store.stroke("room", "owner", ink);
            store.stampScreenChange("room", change);
            var desktop = new RoomInteraction();
            desktop.onEvent("SCREEN_ANNOTATION_STROKE", change);
            assertEquals(1, desktop.strokes("screen").size());
            assertTrue(desktop.strokes().isEmpty());
            var screen = new JsonObject();
            store.screenPage("room", 0, screen);
            assertEquals(1, screen.getAsJsonArray("strokes").size());
            assertTrue(desktop.replaceScreen(screen.getAsJsonArray("strokes"), screen.get("screenRevision").getAsLong()));
            var board = new JsonObject();
            store.page("room",0,board);
            assertEquals(0, board.get("boardRevision").getAsLong());
            assertEquals(1, board.getAsJsonArray("strokes").size());
            store.clear("room", "screen");
            var reset = new JsonObject();
            reset.addProperty("layer", "screen");
            store.stampScreenChange("room", reset);
            desktop.onEvent("SCREEN_ANNOTATION_CLEARED", reset);
            assertTrue(desktop.strokes("screen").isEmpty());
            assertFalse(desktop.replaceScreen(screen.getAsJsonArray("strokes"), screen.get("screenRevision").getAsLong()));
            var boardAfter = new JsonObject();
            store.page("room",0,boardAfter);
            assertEquals(board, boardAfter);
        }
    }
    @Test void eraserRemovesAuthorizedStrokeAndIsIdempotent() throws Exception {
        var store=new RoomInteractionStore();
        var stroke=textStroke(); stroke.addProperty("layer","board");
        store.stroke("room","owner",stroke);
        assertThrows(SignalException.class,()->store.erase("room","stranger",false,"text-12345678","board"));
        store.erase("room","owner",false,"text-12345678","board");
        store.erase("room","owner",false,"text-12345678","board");
        var snapshot=new JsonObject(); store.page("room",0,snapshot);
        assertTrue(snapshot.getAsJsonArray("strokes").isEmpty());
        store.stroke("room","owner",stroke); store.erase("room","host",true,"text-12345678","board");
        snapshot=new JsonObject(); store.page("room",0,snapshot); assertTrue(snapshot.getAsJsonArray("strokes").isEmpty());
    }
    @Test void imageReferenceSynchronizesAndMoveResizeDoesNotResendImageBytes() throws Exception {
        var store = new RoomInteractionStore();
        var body = textStroke(); body.addProperty("kind", "IMAGE"); body.addProperty("text", "123");
        body.add("pts", JsonParser.parseString("[0.1,0.2,0.4,0.5]"));
        var event = store.stroke("room", "owner", body);
        assertEquals("123", event.get("text").getAsString());
        assertTrue(event.toString().length() < 350);
        var move = update("123", .4, .5); move.addProperty("w", .3); move.addProperty("h", .2);
        var changed = store.updateText("room", "owner", false, move);
        var client = new RoomInteraction();
        var snapshot = new JsonObject(); store.page("room", 0, snapshot); client.applySnapshot(snapshot);
        client.onEvent("WB_TEXT_UPDATED", changed);
        assertArrayEquals(new double[] {.4, .5}, client.strokes().getFirst().points.getFirst());
        assertArrayEquals(new double[] {.7, .7}, client.strokes().getFirst().points.get(1), .000001);
        assertThrows(SignalException.class, () -> store.updateText("room", "other", false, move));
        var invalid = move.deepCopy(); invalid.addProperty("text", "999");
        assertThrows(SignalException.class, () -> store.updateText("room", "owner", false, invalid));
    }

    @Test void imageCountIsBoundedAndEmbeddedBinaryIsRejected() throws Exception {
        var store = new RoomInteractionStore();
        for (int i = 0; i < 12; i++) {
            var image = textStroke(); image.addProperty("id", "image-123456"+i);
            image.addProperty("kind", "IMAGE"); image.addProperty("text", "123");
            image.add("pts", JsonParser.parseString("[0.1,0.2,0.4,0.5]"));
            store.stroke("room", "owner", image);
        }
        var extra = textStroke(); extra.addProperty("kind", "IMAGE"); extra.addProperty("text", "124");
        extra.add("pts", JsonParser.parseString("[0.1,0.2,0.4,0.5]"));
        assertThrows(SignalException.class, () -> store.stroke("room", "owner", extra));
        extra.addProperty("text", "data:image/png;base64,invalid");
        assertThrows(SignalException.class, () -> store.stroke("other", "owner", extra));
    }
    private JsonObject save(int rev, String text) {
        var b = new JsonObject();
        b.addProperty("revision", rev); b.addProperty("title", "Biên bản"); b.addProperty("text", text);
        return b;
    }

    private JsonObject textStroke() {
        return JsonParser.parseString("""
                {"id":"text-12345678","kind":"TEXT","color":"#123456","width":24,
                 "text":"Xin chào","pts":[0.2,0.4]}
                """).getAsJsonObject();
    }

    private JsonObject update(String text, double x, double y) {
        var b = new JsonObject();
        b.addProperty("id", "text-12345678"); b.addProperty("text", text);
        b.addProperty("x", x); b.addProperty("y", y);
        return b;
    }

    @Test void simultaneousSavesAcceptOnlyOneAndPreserveTheWinner() throws Exception {
        var store = new RoomInteractionStore();
        try (var pool = Executors.newFixedThreadPool(2)) {
            var start = new CountDownLatch(1);
            var a = pool.submit(() -> { start.await(); return store.saveDocument("room", save(0, "A")); });
            var b = pool.submit(() -> { start.await(); return store.saveDocument("room", save(0, "B")); });
            start.countDown();
            var first = a.get(5, TimeUnit.SECONDS); var second = b.get(5, TimeUnit.SECONDS);
            assertNotEquals(first.get("accepted").getAsBoolean(), second.get("accepted").getAsBoolean());
            assertEquals(1, store.document("room").get("revision").getAsInt());
            assertEquals(first.get("text"), second.get("text"));
        }
    }

    @Test void mergesIndependentNotesAndPreservesConflictingDrafts() throws Exception {
        var store = new RoomInteractionStore();
        store.saveDocument("r", save(0, "A\nB"));
        store.saveDocument("r", save(1, "A1\nB"));
        var other = save(1, "A\nB2");
        assertFalse(store.saveDocument("r", other).get("accepted").getAsBoolean());
        other.addProperty("format", 1);
        assertEquals("A1\nB2", store.saveDocument("r", other).get("text").getAsString());
        other.addProperty("text", "A2\nB");
        assertFalse(store.saveDocument("r", other).get("accepted").getAsBoolean());
        other.addProperty("text", "A\nB\nC");
        assertFalse(store.saveDocument("r", other).get("accepted").getAsBoolean());
        store.removeRoom("r");
        assertFalse(store.saveDocument("r", other).get("accepted").getAsBoolean());
    }

    @Test void documentsAreIsolatedBoundedAndCleanedUpWithRoom() throws Exception {
        var store = new RoomInteractionStore();
        store.saveDocument("one", save(0, "Nội dung"));
        assertEquals("", store.document("two").get("text").getAsString());
        assertThrows(SignalException.class, () -> store.saveDocument("one", save(1, "x".repeat(16001))));
        assertEquals(1, store.document("one").get("revision").getAsInt());
        var copy = store.document("one"); copy.addProperty("text", "tamper");
        assertEquals("Nội dung", store.document("one").get("text").getAsString());
        store.removeRoom("one");
        assertEquals(0, store.document("one").get("revision").getAsInt());
    }

    @Test void textEditsPreserveIdentityAndReachExistingAndLateClients() throws Exception {
        var store = new RoomInteractionStore();
        store.stroke("room", "owner", textStroke());
        var event = store.updateText("room", "owner", false, update("Đã sửa", .7, .8));
        var client = new RoomInteraction();
        client.append("text-12345678", "owner", "#123456", 24, false, "TEXT", false, "Xin chào", "board",
                List.of(new double[] {.2, .4}));
        client.onEvent("WB_TEXT_UPDATED", event);
        assertEquals("Đã sửa", client.strokes().getFirst().text);
        assertArrayEquals(new double[] {.7, .8}, client.strokes().getFirst().points.getFirst());
        var snapshot = new JsonObject(); store.page("room", 0, snapshot);
        var late = new RoomInteraction(); late.applySnapshot(snapshot);
        assertEquals("Đã sửa", late.strokes().getFirst().text);
        assertArrayEquals(new double[] {.7, .8}, late.strokes().getFirst().points.getFirst());
        assertEquals(1, late.strokes().size());
    }

    @Test void unauthorizedOrInvalidTextEditsDoNotMutateBoard() throws Exception {
        var store = new RoomInteractionStore(); store.stroke("room", "owner", textStroke());
        assertThrows(SignalException.class, () -> store.updateText("room", "stranger", false, update("bad", .3, .4)));
        assertThrows(SignalException.class, () -> store.updateText("room", "owner", false, update("bad", Double.NaN, .4)));
        assertThrows(SignalException.class, () -> store.updateText("room", "owner", false, update(" ", .3, .4)));
        var snapshot = new JsonObject(); store.page("room", 0, snapshot);
        assertEquals("Xin chào", snapshot.getAsJsonArray("strokes").get(0).getAsJsonObject().get("text").getAsString());
        store.updateText("room", "host", true, update("Host sửa", .3, .4));
        assertEquals("text-12345678", store.undo("room", "owner", "board"));
        snapshot = new JsonObject(); store.page("room", 0, snapshot);
        assertTrue(snapshot.getAsJsonArray("strokes").isEmpty());
    }

    @Test void documentEventsIgnoreOlderRevisionsAndResetWithSession() {
        var model = new RoomInteraction();
        var newer = save(3, "mới"); var older = save(2, "cũ");
        model.onEvent("DOC_CHANGED", newer); model.onEvent("DOC_CHANGED", older);
        assertEquals("mới", model.document().get("text").getAsString());
        model.reset(); assertNull(model.document());
    }
}
