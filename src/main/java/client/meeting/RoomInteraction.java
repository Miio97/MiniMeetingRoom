package client.meeting;

import com.google.gson.*;

import java.util.*;
import java.util.concurrent.CopyOnWriteArrayList;

public final class RoomInteraction {
    public static final class Stroke {
        public final String id, owner, color, kind, layer;
        public volatile String text;
        public final int width;
        public final boolean eraser, fill;
        public final List<double[]> points = new CopyOnWriteArrayList<>();

        Stroke(
                String id,
                String owner,
                String color,
                int width,
                boolean eraser,
                String kind,
                boolean fill,
                String text,
                String layer) {
            this.id = id;
            this.owner = owner;
            this.color = color;
            this.width = width;
            this.eraser = eraser;
            this.kind = kind == null ? "PEN" : kind;
            this.fill = fill;
            this.text = text == null ? "" : text;
            this.layer = layer == null ? "board" : layer;
        }
    }

    /** Có thể được gọi từ thread bất kỳ: listener tự Platform.runLater. */
    public interface Listener {
        default void hands(Set<String> ids) {}
        default void reaction(String participantId, String kind) {}
        default void stroke(Stroke stroke, int fromIndex) {}
        default void permissions(boolean open, Set<String> editors) {}
        default void redraw() {}
        default void document(JsonObject document) {}
    }

    private final List<Listener> listeners = new CopyOnWriteArrayList<>();
    private final Map<String, Stroke> strokes = new LinkedHashMap<>();
    private final Map<String, Stroke> screenStrokes = new LinkedHashMap<>();
    private volatile Set<String> hands = Set.of();
    private volatile boolean wbOpen = true;
    private volatile Set<String> wbEditors = Set.of();
    private JsonObject document;
    private long boardRevision = -1;

    public synchronized JsonObject document() { return document == null ? null : document.deepCopy(); }

    public void updateDocument(JsonObject value) {
        synchronized (this) {
            if (document != null && value.get("revision").getAsInt() < document.get("revision").getAsInt()) return;
            document = value.deepCopy();
        }
        listeners.forEach(l -> l.document(value.deepCopy()));
    }

    public void updateText(JsonObject value) {
        synchronized (this) {
            var s = strokes.get(value.get("id").getAsString());
            if (s == null) return;
            s.text = value.get("text").getAsString();
            s.points.set(0, new double[] {value.get("x").getAsDouble(), value.get("y").getAsDouble()});
            if ("IMAGE".equals(s.kind) && value.has("w") && value.has("h"))
                s.points.set(1, new double[] {value.get("x").getAsDouble() + value.get("w").getAsDouble(),
                        value.get("y").getAsDouble() + value.get("h").getAsDouble()});
        }
        listeners.forEach(Listener::redraw);
    }

    public void addListener(Listener l) { listeners.add(l); }
    public void removeListener(Listener l) { listeners.remove(l); }
    public Set<String> hands() { return hands; }
    public boolean wbOpen() { return wbOpen; }
    public Set<String> wbEditors() { return wbEditors; }
    public synchronized List<Stroke> strokes() { return List.copyOf(strokes.values()); }
    public synchronized List<Stroke> strokes(String layer) {
        return List.copyOf(("screen".equals(layer) ? screenStrokes : strokes).values());
    }

    public void append(String id, String owner, String color, int width, boolean eraser, List<double[]> pts) {
        append(id, owner, color, width, eraser, "PEN", false, "", "board", pts);
    }

    public void append(
            String id,
            String owner,
            String color,
            int width,
            boolean eraser,
            String kind,
            boolean fill,
            String text,
            String layer,
            List<double[]> pts) {
        String targetLayer = "screen".equals(layer) ? "screen" : "board";
        Map<String, Stroke> map = "screen".equals(targetLayer) ? screenStrokes : strokes;
        Stroke s;
        int from;
        synchronized (this) {
            s = map.get(id);
            if (s == null) {
                if (map.size() >= 1000) return;
                s = new Stroke(id, owner, color, width, eraser, kind, fill, text, targetLayer);
                map.put(id, s);
            }
            from = s.points.size();
            s.points.addAll(pts);
        }
        for (var l : listeners) l.stroke(s, from);
    }

    public void remove(String id) {
        remove(id, "board");
    }

    public void remove(String id, String layer) {
        synchronized (this) {
            ("screen".equals(layer) ? screenStrokes : strokes).remove(id);
        }
        listeners.forEach(Listener::redraw);
    }

    public void clearBoard() {
        clearBoard("board");
    }

    public void clearBoard(String layer) {
        synchronized (this) {
            ("screen".equals(layer) ? screenStrokes : strokes).clear();
        }
        listeners.forEach(Listener::redraw);
    }

    public void reset() {
        synchronized (this) {
            boardRevision = -1;
            strokes.clear();
            screenStrokes.clear();
            document = null;
        }
        hands = Set.of();
        wbOpen = true;
        wbEditors = Set.of();
        listeners.forEach(Listener::redraw);
        listeners.forEach(l -> l.hands(Set.of()));
        listeners.forEach(l -> l.permissions(true, Set.of()));
    }

    public void beginSync() {
        synchronized (this) {
            screenStrokes.clear();
        }
        listeners.forEach(Listener::redraw);
    }

    public synchronized boolean replaceBoard(JsonArray page, long revision) {
        if (revision >= 0 && revision < boardRevision) return false;
        var restored = new LinkedHashMap<String, Stroke>();
        addSnapshotStrokes(page, restored, "board");
        strokes.clear();
        strokes.putAll(restored);
        boardRevision = revision;
        listeners.forEach(Listener::redraw);
        return true;
    }

    public void applySnapshot(JsonObject reply) {
        synchronized (this) {
            addSnapshotStrokes(reply.getAsJsonArray("strokes"), strokes, "board");
            if (reply.has("screenStrokes") && reply.get("screenStrokes").isJsonArray()) {
                addSnapshotStrokes(reply.getAsJsonArray("screenStrokes"), screenStrokes, "screen");
            }
        }
        if (reply.has("hands")) setHands(reply.getAsJsonArray("hands"));
        if (reply.has("document")) updateDocument(reply.getAsJsonObject("document"));
        if (reply.has("wb") && reply.get("wb").isJsonObject()) {
            setPermissions(reply.getAsJsonObject("wb"));
        }
        listeners.forEach(Listener::redraw);
    }

    private static void addSnapshotStrokes(JsonArray arr, Map<String, Stroke> target, String defaultLayer) {
        for (var e : arr) {
            var o = e.getAsJsonObject();
            String kind = o.has("kind") ? o.get("kind").getAsString() : "PEN";
            boolean fill = o.has("fill") && o.get("fill").getAsBoolean();
            String text = o.has("text") ? o.get("text").getAsString() : "";
            String layer = o.has("layer") ? o.get("layer").getAsString() : defaultLayer;
            var s = new Stroke(
                    o.get("id").getAsString(),
                    o.get("owner").getAsString(),
                    o.get("color").getAsString(),
                    o.get("width").getAsInt(),
                    o.get("eraser").getAsBoolean(),
                    kind,
                    fill,
                    text,
                    layer);
            s.points.addAll(parse(o.getAsJsonArray("pts")));
            target.put(s.id, s);
        }
    }

    public synchronized void onEvent(String type, JsonObject b) {
        try {
            if (b.has("boardRevision")) {
                long revision = b.get("boardRevision").getAsLong();
                if (revision <= boardRevision) return;
                boardRevision = revision;
            }
            switch (type) {
                case "HAND_CHANGED" -> setHands(b.getAsJsonArray("raised"));
                case "REACTION" -> listeners.forEach(l ->
                        l.reaction(b.get("participantId").getAsString(), b.get("kind").getAsString()));
                case "WB_STROKE" -> append(
                        b.get("id").getAsString(),
                        b.get("owner").getAsString(),
                        b.get("color").getAsString(),
                        b.get("width").getAsInt(),
                        b.get("eraser").getAsBoolean(),
                        b.has("kind") ? b.get("kind").getAsString() : "PEN",
                        b.has("fill") && b.get("fill").getAsBoolean(),
                        b.has("text") ? b.get("text").getAsString() : "",
                        b.has("layer") ? b.get("layer").getAsString() : "board",
                        parse(b.getAsJsonArray("pts")));
                case "WB_UNDONE" -> remove(
                        b.get("id").getAsString(),
                        b.has("layer") ? b.get("layer").getAsString() : "board");
                case "WB_CLEARED" -> clearBoard(b.has("layer") ? b.get("layer").getAsString() : "board");
                case "WB_PERMISSION" -> setPermissions(b);
                case "WB_TEXT_UPDATED" -> updateText(b);
                case "DOC_CHANGED" -> updateDocument(b);
                default -> {}
            }
        } catch (RuntimeException malformed) { /* bỏ qua event hỏng */ }
    }

    private void setPermissions(JsonObject b) {
        boolean open = !b.has("open") || b.get("open").getAsBoolean();
        var set = new LinkedHashSet<String>();
        if (b.has("editors") && b.get("editors").isJsonArray()) {
            b.getAsJsonArray("editors").forEach(e -> set.add(e.getAsString()));
        }
        wbOpen = open;
        wbEditors = Set.copyOf(set);
        listeners.forEach(l -> l.permissions(wbOpen, wbEditors));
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
