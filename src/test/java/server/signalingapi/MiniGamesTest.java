package server.signalingapi;

import com.google.gson.*;
import common.meeting.*;
import common.signaling.SignalException;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class MiniGamesTest {
    private final MiniGames games = new MiniGames();
    private final RoomSnapshot room = new RoomSnapshot("room", "code", "Test", RoomStatus.ACTIVE,
            false, 3, "a", 1, List.of(new ParticipantView("a", "Anh", RoomRole.HOST, null),
            new ParticipantView("b", "Bình", RoomRole.MEMBER, null)));

    private JsonObject request(int revision, String kind) {
        var body = JsonParser.parseString("""
                {"seconds":5, "winner":99, "players":[
                  {"participantId":"a","name":" An "},{"participantId":"b","name":"An"}]}
                """).getAsJsonObject();
        body.addProperty("revision", revision);
        body.addProperty("kind", kind);
        return body;
    }

    private MiniGame current() {
        return new Gson().fromJson(games.snapshot("room"), MiniGame.class);
    }

    @Test void freezesRosterAndResultUntilFinishForAllThreeGames() throws Exception {
        games.change(room, "GAME_OPEN", request(0, ""), 0);
        long now = 1000;
        for (String kind : List.of("WHEEL", "DUCKS", "ROULETTE")) {
            var req = request(current().revision(), kind);
            games.change(room, "GAME_START", req, now);
            var round = current();
            assertEquals(kind, round.kind());
            assertEquals(1, round.session());
            assertTrue(round.winner() == 0 || round.winner() == 1);
            assertEquals("An", round.players().getFirst().name());
            assertEquals("b", round.players().getLast().participantId());
            assertEquals(0, round.progress(now));
            assertEquals(.5, round.progress(round.startsAt() + 2500));
            assertEquals(1, round.progress(round.startsAt() + 5000));
            assertThrows(SignalException.class, () -> games.change(room, "GAME_START",
                    request(round.revision(), kind), round.startsAt() + 4999));
            assertThrows(SignalException.class, () -> games.change(room, "GAME_START", req, round.startsAt() + 5000));
            req.getAsJsonArray("players").remove(0);
            assertEquals(round, current());
            now = round.startsAt() + 5000;
        }
        assertEquals(0, games.snapshot("other").get("session").getAsInt());
        games.change(room, "GAME_CLOSE", request(current().revision(), ""), now);
        assertFalse(current().open());
        assertTrue(current().players().isEmpty());
        games.remove("room");
        assertEquals(0, current().revision());
    }

    @Test void rejectsInvalidTimeNamesMissingAndDuplicatePlayers() throws Exception {
        games.change(room, "GAME_OPEN", request(0, ""), 0);
        for (var seconds : List.of(0, 61, 1.5)) {
            var body = request(1, "WHEEL");
            body.addProperty("seconds", seconds);
            assertThrows(SignalException.class, () -> games.change(room, "GAME_START", body, 0));
        }
        for (String id : List.of("a", "missing")) {
            var body = request(1, "DUCKS");
            body.getAsJsonArray("players").get(1).getAsJsonObject().addProperty("participantId", id);
            assertThrows(SignalException.class, () -> games.change(room, "GAME_START", body, 0));
        }
        var body = request(1, "ROULETTE");
        body.getAsJsonArray("players").get(0).getAsJsonObject().addProperty("name", " ");
        assertThrows(SignalException.class, () -> games.change(room, "GAME_START", body, 0));
        body.getAsJsonArray("players").remove(0);
        assertThrows(SignalException.class, () -> games.change(room, "GAME_START", body, 0));
        assertThrows(SignalException.class, () -> games.change(room, "GAME_START", request(1, "OTHER"), 0));
        assertEquals(MiniGame.idle(1, true), current());
    }
}
