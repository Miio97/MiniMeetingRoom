package client.meeting;

import com.google.gson.*;

import java.util.*;
import java.util.concurrent.CopyOnWriteArrayList;

public final class RoomInteraction {
    public static final class Stroke {
        public final String id, owner, color;
        public final int width;
        public final boolean eraser;
        public final List<double[]> points = new CopyOnWriteArrayList<>();

        Stroke(String id, String owner, String color, int width, boolean eraser) {
            this.id = id;
            this.owner = owner;
            this.color = color;
            this.width = width;
            this.eraser = eraser;
        }
    }

    /** Có thể được gọi từ thread bất kỳ: listener tự Platform.runLater. */
    public interface Listener {
        default void hands(Set<String> ids) {}
        default void reaction(String participantId, String kind) {}
        default void stroke(Stroke stroke, int fromIndex) {}
        default void redraw() {}
    }

    private final List<Listener> listeners = new CopyOnWriteArrayList<>();
    private final Map<String, Stroke> strokes = new LinkedHashMap<>();
    private volatile Set<String> hands = Set.of();

    public void addListener(Listener l) { listeners.add(l); }
    public void removeListener(Listener l) { listeners.remove(l); }
    public Set<String> hands() { return hands; }
    public synchronized List<Stroke> strokes() { return List.copyOf(strokes.values()); }

    public void append(String id, String owner, String color, int width, boolean eraser, List<double[]> pts) {
        Stroke s;
        int from;
        synchronized (this) {
            s = strokes.get(id);
            if (s == null) {
                if (strokes.size() >= 1000) return;
                s = new Stroke(id, owner, color, width, eraser);
                strokes.put(id, s);
            }
            from = s.points.size();
            s.points.addAll(pts);
        }
        for (var l : listeners) l.stroke(s, from);
    }

    public void remove(String id) {
        synchronized (this) { strokes.remove(id); }
        listeners.forEach(Listener::redraw);
    }

    public void clearBoard() {
        synchronized (this) { strokes.clear(); }
        listeners.forEach(Listener::redraw);
    }

    public void reset() {
        synchronized (this) { strokes.clear(); }
        hands = Set.of();
        listeners.forEach(Listener::redraw);
        listeners.forEach(l -> l.hands(Set.of()));
    }

    public void beginSync() { clearBoard(); }

    public void applySnapshot(JsonObject reply) {
        synchronized (this) {
            for (var e : reply.getAsJsonArray("strokes")) {
                var o = e.getAsJsonObject();
                var s = new Stroke(o.get("id").getAsString(), o.get("owner").getAsString(),
                        o.get("color").getAsString(), o.get("width").getAsInt(), o.get("eraser").getAsBoolean());
                s.points.addAll(parse(o.getAsJsonArray("pts")));
                strokes.put(s.id, s);
            }
        }
        if (reply.has("hands")) setHands(reply.getAsJsonArray("hands"));
        listeners.forEach(Listener::redraw);
    }

    public void onEvent(String type, JsonObject b) {
        try {
            switch (type) {
                case "HAND_CHANGED" -> setHands(b.getAsJsonArray("raised"));
                case "REACTION" -> listeners.forEach(l ->
                        l.reaction(b.get("participantId").getAsString(), b.get("kind").getAsString()));
                case "WB_STROKE" -> append(b.get("id").getAsString(), b.get("owner").getAsString(),
                        b.get("color").getAsString(), b.get("width").getAsInt(),
                        b.get("eraser").getAsBoolean(), parse(b.getAsJsonArray("pts")));
                case "WB_UNDONE" -> remove(b.get("id").getAsString());
                case "WB_CLEARED" -> clearBoard();
                default -> {}
            }
        } catch (RuntimeException malformed) { /* bỏ qua event hỏng */ }
    }

    private void setHands(JsonArray array) {
        var set = new LinkedHashSet<String>();
        array.forEach(e -> set.add(e.getAsString()));
        hands = Set.copyOf(set);
        listeners.forEach(l -> l.hands(hands));
    }

    private static List<double[]> parse(JsonArray flat) {
        var list = new ArrayList<double[]>(flat.size() / 2);
        for (int i = 0; i + 1 < flat.size(); i += 2)
            list.add(new double[] {flat.get(i).getAsDouble(), flat.get(i + 1).getAsDouble()});
        return list;
    }
}
