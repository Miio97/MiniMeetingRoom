package server.signalingapi;

import com.google.gson.*;

import common.signaling.SignalException;

import java.util.*;

/** RAM only, giống RoomChatStore. Gọi bên trong rooms.withChatMember(...). */
final class RoomInteractionStore {
    static final Set<String> REACTIONS = Set.of("LIKE", "CLAP", "HEART", "LAUGH", "WOW", "PARTY");
    private static final int MAX_STROKES = 1000, MAX_POINTS = 60_000, MAX_STROKE_POINTS = 2000,
            MAX_CHUNK = 200, PAGE_POINTS = 4000;

    private static final class Board {
        final LinkedHashMap<String, JsonObject> strokes = new LinkedHashMap<>();
        int points, nextSeq = 1;
    }

    private final Map<String, Board> boards = new HashMap<>();
    private final Map<String, Set<String>> hands = new HashMap<>();

    synchronized void hand(String room, String participant, boolean up) {
        var set = hands.computeIfAbsent(room, r -> new LinkedHashSet<>());
        if (up) { if (set.size() < 200) set.add(participant); } else set.remove(participant);
    }

    synchronized JsonArray hands(String room, Collection<String> live) {
        var result = new JsonArray();
        var set = hands.get(room);
        if (set != null) { set.retainAll(live); set.forEach(result::add); }
        return result;
    }

    /** Trả về chunk để broadcast. Nét được ghép theo id nên có thể gửi nhiều chunk. */
    synchronized JsonObject stroke(String room, String owner, JsonObject in) throws SignalException {
        String id = string(in, "id");
        if (!id.matches("[A-Za-z0-9_-]{8,36}")) throw invalid();
        JsonArray pts = in.has("pts") && in.get("pts").isJsonArray() ? in.getAsJsonArray("pts") : null;
        if (pts == null || pts.isEmpty() || pts.size() % 2 != 0 || pts.size() > MAX_CHUNK * 2) throw invalid();
        for (var p : pts) {
            if (!p.isJsonPrimitive() || !p.getAsJsonPrimitive().isNumber()) throw invalid();
            double v = p.getAsDouble();
            if (!(v >= 0 && v <= 1)) throw invalid();
        }
        Board board = boards.computeIfAbsent(room, r -> new Board());
        JsonObject stroke = board.strokes.get(id);
        if (stroke == null) {
            if (board.strokes.size() >= MAX_STROKES) throw new SignalException("WHITEBOARD_FULL");
            String color = string(in, "color");
            if (!color.matches("#[0-9a-fA-F]{6}")) throw invalid();
            int width = Math.max(1, Math.min(40, in.get("width").getAsInt()));
            stroke = new JsonObject();
            stroke.addProperty("id", id);
            stroke.addProperty("owner", owner);
            stroke.addProperty("color", color);
            stroke.addProperty("width", width);
            stroke.addProperty("eraser", in.has("eraser") && in.get("eraser").getAsBoolean());
            stroke.addProperty("seq", board.nextSeq++);
            stroke.add("pts", new JsonArray());
            board.strokes.put(id, stroke);
        } else if (!owner.equals(stroke.get("owner").getAsString())) throw new SignalException("FORBIDDEN");
        JsonArray all = stroke.getAsJsonArray("pts");
        if (all.size() + pts.size() > MAX_STROKE_POINTS * 2
                || board.points + pts.size() / 2 > MAX_POINTS) throw new SignalException("WHITEBOARD_FULL");
        all.addAll(pts);
        board.points += pts.size() / 2;
        var chunk = stroke.deepCopy();
        chunk.remove("seq");
        chunk.add("pts", pts.deepCopy());
        return chunk;
    }

    /** Xóa nét cuối cùng của chính người gọi. */
    synchronized String undo(String room, String owner) {
        Board board = boards.get(room);
        if (board == null) return null;
        String found = null;
        for (var e : board.strokes.entrySet())
            if (e.getValue().get("owner").getAsString().equals(owner)) found = e.getKey();
        if (found == null) return null;
        board.points -= board.strokes.remove(found).getAsJsonArray("pts").size() / 2;
        return found;
    }

    synchronized void clear(String room) { boards.remove(room); }

    synchronized void removeRoom(String room) { boards.remove(room); hands.remove(room); }

    /** Một trang snapshot, giữ dưới giới hạn frame. */
    synchronized void page(String room, int after, JsonObject out) {
        var strokes = new JsonArray();
        int budget = 0, last = after;
        boolean done = true;
        Board board = boards.get(room);
        if (board != null)
            for (var s : board.strokes.values()) {
                int seq = s.get("seq").getAsInt();
                if (seq <= after) continue;
                int n = s.getAsJsonArray("pts").size() / 2;
                if (!strokes.isEmpty() && budget + n > PAGE_POINTS) { done = false; break; }
                strokes.add(s.deepCopy());
                budget += n;
                last = seq;
            }
        out.add("strokes", strokes);
        out.addProperty("done", done);
        out.addProperty("next", last);
    }

    private static String string(JsonObject o, String k) throws SignalException {
        if (!o.has(k) || !o.get(k).isJsonPrimitive() || !o.getAsJsonPrimitive(k).isString()) throw invalid();
        return o.get(k).getAsString();
    }

    private static SignalException invalid() { return new SignalException("INVALID_REQUEST"); }
}
