package server.signalingapi;

import client.meeting.RoomInteraction;
import com.google.gson.*;
import common.signaling.SignalException;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.concurrent.*;

import static org.junit.jupiter.api.Assertions.*;

class RoomDiskCacheTest {
    @Test void diskRoundTripDetachesHeapObjectAndDiscardMakesItUnreadable() throws Exception {
        var original = new JsonArray();
        original.add("cuộc họp");
        try (var file = new DiskSnapshot<>(original, JsonArray.class)) {
            var restored = file.read();
            assertEquals(original, restored);
            assertNotSame(original, restored);
            file.close();
            assertThrows(SignalException.class, file::read);
        }
    }

    @Test void pagesAcrossRamAndDiskRetainExactlyTheLast500AndOriginalReceipts() throws Exception {
        try (var chat = new RoomChatStore()) {
            var now = Instant.now();
            for (int i = 1; i <= 623; i++) {
                chat.send("a", 1, "n" + i, "Tin " + i, 7, "An", now, () -> true, m -> {});
                if (i % 5 == 0)
                    chat.send("b", 2, "n" + i, "Other", 8, "Bình", now, () -> true, m -> {});
            }
            int expected = 623;
            Long before = null;
            while (true) {
                var page = chat.history("a", before, 37);
                if (page.isEmpty()) break;
                before = page.get(0).getAsJsonObject().get("id").getAsLong();
                for (int i = page.size() - 1; i >= 0; i--) {
                    assertEquals("Tin " + expected--, page.get(i).getAsJsonObject().get("content").getAsString());
                }
            }
            assertEquals(123, expected);
            var ack = chat.send("a", 1, "n200", "Tin 200", 7, "An", now,
                    () -> { throw new AssertionError(); }, m -> fail("duplicate broadcast"));
            assertEquals("n200", ack.get("clientMessageId").getAsString());
            assertThrows(SignalException.class, () -> chat.send("a", 1, "n200", "changed", 7, "An",
                    now, () -> true, m -> {}));
            chat.removeRoom("a");
            assertTrue(chat.history("a", null, 50).isEmpty());
            assertEquals(50, chat.history("b", null, 50).size());
        }
    }

    @Test void dormantBoardReloadsForTwoReadersAndCanStillBeEditedAndCleared() throws Exception {
        try (var store = new RoomInteractionStore(); var pool = Executors.newFixedThreadPool(2)) {
            var stroke = JsonParser.parseString("""
                    {"id":"text-12345678","kind":"TEXT","text":"Cũ","color":"#112233","width":20,"pts":[0.1,0.2]}
                    """).getAsJsonObject();
            store.withBoard("a", () -> store.stroke("a", "An", stroke));
            var screen = stroke.deepCopy();
            screen.addProperty("layer", "screen");
            store.stroke("a", "An", screen);
            store.spillIdleBoards(Long.MAX_VALUE);
            var asleep = new JsonObject();
            store.page("a", 0, asleep);
            assertTrue(asleep.getAsJsonArray("strokes").isEmpty());
            assertEquals(1, asleep.getAsJsonArray("screenStrokes").size());
            var start = new CountDownLatch(1);
            Callable<String> reader = () -> {
                start.await();
                return store.withBoard("a", () -> {
                    var out = new JsonObject();
                    store.page("a", 0, out);
                    return out.getAsJsonArray("strokes").get(0).getAsJsonObject().get("text").getAsString();
                });
            };
            var first = pool.submit(reader);
            var second = pool.submit(reader);
            start.countDown();
            for (var read : List.of(first, second)) assertEquals("Cũ", read.get(5, TimeUnit.SECONDS));
            store.spillIdleBoards(Long.MAX_VALUE);
            store.withBoard("a", () -> {
                assertThrows(SignalException.class, () -> store.erase("a", "Bình", false, "text-12345678", "board"));
                return store.undo("a", "An", "board");
            });
            store.spillIdleBoards(Long.MAX_VALUE);
            store.removeRoom("a");
            store.withBoard("a", () -> {
                var out = new JsonObject();
                store.page("a", 0, out);
                assertTrue(out.getAsJsonArray("strokes").isEmpty());
                assertTrue(out.getAsJsonArray("screenStrokes").isEmpty());
                return null;
            });
        }
    }

    @Test void largeBoardKeepsPageOrderAndRevisionAfterSpilling() throws Exception {
        try (var store = new RoomInteractionStore()) {
            var pen = new JsonObject();
            pen.addProperty("color", "#112233");
            pen.addProperty("width", 3);
            var points = new JsonArray();
            for (int i = 0; i < 400; i++) points.add(0.5);
            pen.add("pts", points);
            store.withBoard("a", () -> {
                for (int i = 1; i <= 3; i++) {
                    pen.addProperty("id", "long-stroke-" + i);
                    for (int chunk = 0; chunk < 10; chunk++)
                        store.stampBoardChange("a", store.stroke("a", "An", pen));
                }
                return null;
            });
            store.spillIdleBoards(Long.MAX_VALUE);
            store.withBoard("a", () -> {
                var first = new JsonObject();
                store.page("a", 0, first, true, false);
                assertFalse(first.get("done").getAsBoolean());
                assertFalse(first.has("screenStrokes"));
                assertEquals(2, first.getAsJsonArray("strokes").size());
                assertEquals(30, first.get("boardRevision").getAsLong());
                var second = new JsonObject();
                store.spillIdleBoards(Long.MAX_VALUE);
                store.page("a", first.get("next").getAsInt(), second, true, false);
                assertTrue(second.get("done").getAsBoolean());
                assertEquals(first.get("boardRevision"), second.get("boardRevision"));
                assertEquals(1, second.getAsJsonArray("strokes").size());
                var last = second.getAsJsonArray("strokes").get(0).getAsJsonObject();
                assertEquals("long-stroke-3", last.get("id").getAsString());
                assertEquals(4000, last.getAsJsonArray("pts").size());
                return null;
            });
        }
    }

    @Test void lateEventsAndSnapshotsCannotOverwriteNewerBoard() {
        var model = new RoomInteraction();
        var stroke = JsonParser.parseString("""
                {"id":"stroke-123","owner":"a","color":"#112233","width":3,"eraser":false,"pts":[0,0]}
                """).getAsJsonObject();
        var page = new JsonArray();
        page.add(stroke);
        assertTrue(model.replaceBoard(page, 3));
        stroke.addProperty("boardRevision", 3);
        model.onEvent("WB_STROKE", stroke);
        assertEquals(1, model.strokes().getFirst().points.size());
        var clear = new JsonObject();
        clear.addProperty("boardRevision", 4);
        model.onEvent("WB_CLEARED", clear);
        assertFalse(model.replaceBoard(page, 3));
        assertTrue(model.strokes().isEmpty());
    }
}
