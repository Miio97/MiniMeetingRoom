package server.signalingapi;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import common.meeting.MiniGame;
import common.meeting.RoomSnapshot;
import common.signaling.SignalException;

import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import static server.signalingapi.MeetingHandler.integer;
import static server.signalingapi.MeetingHandler.text;

/** Commands run under RoomService.withChatMember, serialized with changes to the roster. */
final class MiniGames {
    private static final Gson JSON = new Gson();
    private final Map<String, MiniGame> games = new ConcurrentHashMap<>();
    private final SecureRandom random = new SecureRandom();

    void remove(String roomId) { games.remove(roomId); }

    JsonObject snapshot(String roomId) {
        var body = JSON.toJsonTree(games.getOrDefault(roomId, MiniGame.idle(0, false))).getAsJsonObject();
        body.addProperty("serverTime", System.currentTimeMillis());
        return body;
    }

    void change(RoomSnapshot room, String action, JsonObject body, long now) throws SignalException {
        var game = games.getOrDefault(room.roomId(), MiniGame.idle(0, false));
        if (integer(body, "revision") != game.revision()) throw new SignalException("GAME_CHANGED");
        int next = game.revision() + 1;
        if ("GAME_OPEN".equals(action)) {
            if (game.open()) throw new SignalException("GAME_CHANGED");
            games.put(room.roomId(), MiniGame.idle(next, true));
            return;
        }
        if (!game.open()) throw new SignalException("GAME_CHANGED");
        if ("GAME_CLOSE".equals(action)) {
            games.put(room.roomId(), MiniGame.idle(next, false));
            return;
        }
        if (game.running(now)) throw new SignalException("GAME_RUNNING");
        String kind = text(body, "kind", 12);
        int seconds = integer(body, "seconds");
        if (!Set.of("WHEEL", "DUCKS", "ROULETTE").contains(kind) || seconds < 1 || seconds > 60
                || !body.has("players") || !body.get("players").isJsonArray())
            throw new SignalException("INVALID_REQUEST");
        var entries = body.getAsJsonArray("players");
        if (entries.size() < 2 || entries.size() > room.participants().size())
            throw new SignalException("GAME_PLAYERS");
        var available = new HashSet<String>();
        room.participants().forEach(member -> available.add(member.participantId()));
        var players = new ArrayList<MiniGame.Player>();
        for (var entry : entries) {
            if (!entry.isJsonObject()) throw new SignalException("GAME_PLAYERS");
            var player = entry.getAsJsonObject();
            String id = text(player, "participantId", 96);
            String name = text(player, "name", 100).strip();
            if (!available.remove(id) || name.isBlank() || name.chars().anyMatch(Character::isISOControl))
                throw new SignalException("GAME_PLAYERS");
            players.add(new MiniGame.Player(id, name));
        }
        // Give both transports time to deliver the same start before the animation begins.
        games.put(room.roomId(), new MiniGame(next, game.session(), kind, List.copyOf(players),
                seconds, now + 600, random.nextInt(players.size())));
    }
}
