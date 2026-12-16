package server.signalingapi;

import com.google.gson.*;

import common.signaling.SignalException;

import java.util.*;
import java.util.concurrent.*;

/** Live interaction state. Idle whiteboards can be detached from the JVM heap. */
final class RoomInteractionStore implements AutoCloseable {
    static final Set<String> REACTIONS = Set.of("LIKE", "CLAP", "HEART", "LAUGH", "WOW", "PARTY");
    private static final Set<String> KINDS = Set.of("PEN", "LINE", "ARROW", "RECT", "ELLIPSE", "TEXT", "IMAGE");
    private static final int MAX_STROKES = 1000, MAX_POINTS = 60_000, MAX_STROKE_POINTS = 2000,
            MAX_CHUNK = 200, PAGE_POINTS = 4000;

    private static final class Board {
        final LinkedHashMap<String, JsonObject> strokes = new LinkedHashMap<>();
        int points, nextSeq = 1;
    }

    private final Map<String, Board> boards = new HashMap<>();
    private final Map<String, Long> revisions = new HashMap<>();

    synchronized void stampBoardChange(String room, JsonObject event) {
        event.addProperty("boardRevision", revisions.merge(room, 1L, Long::sum));
    }
    synchronized void stampScreenChange(String room, JsonObject event) {
        event.addProperty("screenRevision", revisions.merge(boardKey(room, "screen"), 1L, Long::sum));
    }
    private record ArchivedBoard(DiskSnapshot<Board> file) {}
    private final Map<String, ArchivedBoard> archived = new HashMap<>();
    private final Map<String, Long> lastUse = new HashMap<>();
    private final Map<String, Integer> boardRequests = new HashMap<>();
    private final ScheduledExecutorService maintenance = Executors.newSingleThreadScheduledExecutor(
            Thread.ofPlatform().daemon().name("whiteboard-cache").factory());

    void startCache() {
        maintenance.scheduleWithFixedDelay(() -> spillIdleBoards(System.nanoTime() - TimeUnit.SECONDS.toNanos(30)),
                30, 30, TimeUnit.SECONDS);
    }

    synchronized void spillIdleBoards(long cutoff) {
        lastUse.entrySet().removeIf(entry -> {
            String room = entry.getKey();
            if (entry.getValue() > cutoff || boardRequests.containsKey(room)) return false;
            Board board = boards.remove(boardKey(room, "board"));
            if (board != null) archived.put(room, new ArchivedBoard(new DiskSnapshot<>(board, Board.class)));
            return true;
        });
    }

    /** Load before entering the membership lock; pin the board until the authorized operation ends. */
    <T> T withBoard(String room, Callable<T> action) throws Exception {
        ArchivedBoard entry;
        synchronized (this) {
            boardRequests.merge(room, 1, Integer::sum);
            entry = archived.get(room);
        }
        try {
            if (entry != null) restoreBoard(room, entry);
            return action.call();
        } finally {
            synchronized (this) {
                boardRequests.computeIfPresent(room, (key, n) -> n == 1 ? null : n - 1);
                if (boards.containsKey(boardKey(room, "board"))) lastUse.put(room, System.nanoTime());
            }
        }
    }

    private void restoreBoard(String room, ArchivedBoard entry) throws SignalException {
        // Concurrent openers share one disk read. Other rooms can continue processing strokes.
        synchronized (entry) {
            synchronized (this) {
                if (archived.get(room) != entry) return;
            }
            Board restored = entry.file().read();
            synchronized (this) {
                if (archived.remove(room, entry)) {
                    boards.put(boardKey(room, "board"), restored);
                    entry.file().close();
                }
            }
        }
    }
    private final Map<String, Set<String>> hands = new HashMap<>();
    private final Map<String, Boolean> open = new HashMap<>();
    private final Map<String, Set<String>> editors = new HashMap<>();
    private final Map<String, JsonObject> documents = new HashMap<>();

    // A block is one Markdown line. Never infer block identity across a structural change.
    private record Snapshot(int revision, String title, String text, int structure) {}
    private final Map<String, Deque<Snapshot>> history = new HashMap<>();

    private static String mergeField(String base, String local, String remote) {
        if (base.equals(local)) return remote;
        if (base.equals(remote) || remote.equals(local)) return local;
        return null;
    }

    private static String mergeLines(String base, String local, String remote) {
        String[] a = base.split("\n", -1), b = local.split("\n", -1), c = remote.split("\n", -1);
        if (a.length != b.length || a.length != c.length) return null;
        for (int i = 0; i < a.length; i++) {
            b[i] = mergeField(a[i], b[i], c[i]);
            if (b[i] == null) return null;
        }
        return String.join("\n", b);
    }

    synchronized JsonObject document(String room) {
        return documents.computeIfAbsent(room, r -> {
            var doc = new JsonObject();
            doc.addProperty("title", "Tài liệu cuộc họp");
            doc.addProperty("text", "");
            doc.addProperty("revision", 0);
            return doc;
        }).deepCopy();
    }

    synchronized JsonObject saveDocument(String room, JsonObject in) throws SignalException {
        String title = string(in, "title"), text = string(in, "text");
        if (title.length() > 120 || text.length() > 16000) throw invalid();
        if (!in.has("revision") || !in.get("revision").isJsonPrimitive()
                || !in.getAsJsonPrimitive("revision").isNumber()) throw invalid();
        JsonObject current = document(room);
        int expected = in.get("revision").getAsBigDecimal().intValueExact();
        int actual = current.get("revision").getAsInt();
        var versions = history.computeIfAbsent(room, k -> new ArrayDeque<>());
        int structure = versions.isEmpty() ? 0 : versions.getLast().structure;
        String oldTitle = current.get("title").getAsString(), oldText = current.get("text").getAsString();
        if (!versions.isEmpty() && versions.getLast().text.chars().filter(c -> c == '\n').count()
                != oldText.chars().filter(c -> c == '\n').count()) structure = actual;
        boolean accepted = expected == actual;
        if (!accepted && new JsonPrimitive(1).equals(in.get("format"))) {
            Snapshot base = versions.stream().filter(v -> v.revision == expected).findFirst().orElse(null);
            if (base != null && base.structure == structure) {
                title = mergeField(base.title, title, oldTitle);
                text = mergeLines(base.text, text, oldText);
                accepted = title != null && text != null && text.length() <= 16000;
            }
        }
        if (accepted) {
            versions.addLast(new Snapshot(actual, oldTitle, oldText, structure));
            if (versions.size() > 8) versions.removeFirst();
            current.addProperty("format", 1);
            current.addProperty("title", title);
            current.addProperty("text", text);
            current.addProperty("revision", current.get("revision").getAsInt() + 1);
            documents.put(room, current.deepCopy());
        }
        current.addProperty("accepted", accepted);
        return current;
    }

    synchronized JsonObject updateText(String room, String owner, boolean host, JsonObject in) throws SignalException {
        var board = boards.get(boardKey(room, "board"));
        var s = board == null ? null : board.strokes.get(string(in, "id"));
        if (s == null || !Set.of("TEXT", "IMAGE").contains(s.get("kind").getAsString())) throw invalid();
        if (!host && !owner.equals(s.get("owner").getAsString())) throw new SignalException("FORBIDDEN");
        String text = string(in, "text");
        for (String field : List.of("x", "y"))
            if (!in.has(field) || !in.get(field).isJsonPrimitive()
                    || !in.getAsJsonPrimitive(field).isNumber()) throw invalid();
        double x = in.get("x").getAsDouble(), y = in.get("y").getAsDouble();
        if (text.isBlank() || text.length() > 200 || !(x >= 0 && x <= 1 && y >= 0 && y <= 1)) throw invalid();
        var pts = new JsonArray();
        pts.add(x); pts.add(y);
        boolean image = "IMAGE".equals(s.get("kind").getAsString());
        double w = 0, h = 0;
        if (image) {
            if (!text.equals(s.get("text").getAsString())) throw invalid();
            for (String field : List.of("w", "h"))
                if (!in.has(field) || !in.get(field).isJsonPrimitive() || !in.getAsJsonPrimitive(field).isNumber()) throw invalid();
            w = in.get("w").getAsDouble(); h = in.get("h").getAsDouble();
            if (!(w >= .01 && h >= .01 && x+w <= 1.000001 && y+h <= 1.000001)) throw invalid();
            pts.add(Math.min(1, x+w)); pts.add(Math.min(1, y+h));
        }
        s.add("pts", pts);
        s.addProperty("text", text);
        var out = new JsonObject();
        out.addProperty("id", s.get("id").getAsString());
        out.addProperty("text", text);
        out.addProperty("x", x); out.addProperty("y", y);
        if (image) { out.addProperty("w", w); out.addProperty("h", h); }
        return out;
    }

    synchronized boolean canDraw(String room, String who, boolean host) {
        return host || open.getOrDefault(room, true) || editors.getOrDefault(room, Set.of()).contains(who);
    }

    synchronized void setOpen(String room, boolean v) {
        open.put(room, v);
    }

    synchronized void setEditor(String room, String participantId, boolean on) {
        var set = editors.computeIfAbsent(room, r -> new LinkedHashSet<>());
        if (on) set.add(participantId);
        else set.remove(participantId);
    }

    synchronized JsonObject permissions(String room) {
        var out = new JsonObject();
        out.addProperty("open", open.getOrDefault(room, true));
        var arr = new JsonArray();
        editors.getOrDefault(room, Set.of()).forEach(arr::add);
        out.add("editors", arr);
        return out;
    }

    private static String boardKey(String room, String layer) {
        return room + ":" + layer;
    }

    static String layer(JsonObject in) throws SignalException {
        if (!in.has("layer")) return "board";
        String l = string(in, "layer");
        if (!"board".equals(l) && !"screen".equals(l)) throw invalid();
        return l;
    }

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
        String layer = layer(in);
        String kind = in.has("kind") ? string(in, "kind") : "PEN";
        if (!KINDS.contains(kind)) throw invalid();
        JsonArray pts = in.has("pts") && in.get("pts").isJsonArray() ? in.getAsJsonArray("pts") : null;
        if (pts == null || pts.isEmpty() || pts.size() % 2 != 0 || pts.size() > MAX_CHUNK * 2) throw invalid();
        for (var p : pts) {
            if (!p.isJsonPrimitive() || !p.getAsJsonPrimitive().isNumber()) throw invalid();
            double v = p.getAsDouble();
            if (!(v >= 0 && v <= 1)) throw invalid();
        }
        Board board = boards.computeIfAbsent(boardKey(room, layer), r -> new Board());
        JsonObject stroke = board.strokes.get(id);
        if (stroke == null) {
            if (!kind.equals("PEN") && pts.size() != (kind.equals("TEXT") ? 2 : 4)) throw invalid();
            if (board.strokes.size() >= MAX_STROKES) throw new SignalException("WHITEBOARD_FULL");
            if (kind.equals("IMAGE")) {
                if (!"board".equals(layer) || board.strokes.values().stream()
                        .filter(s -> "IMAGE".equals(s.get("kind").getAsString())).count() >= 12) throw invalid();
                String file = string(in, "text");
                if (!file.matches("[1-9][0-9]{0,18}") || pts.get(2).getAsDouble() <= pts.get(0).getAsDouble()
                        || pts.get(3).getAsDouble() <= pts.get(1).getAsDouble()) throw invalid();
            }
            String color = string(in, "color");
            if (!color.matches("#[0-9a-fA-F]{6}")) throw invalid();
            int maxW = kind.equals("TEXT") ? 96 : 40;
            int minW = kind.equals("TEXT") ? 10 : 1;
            int width = Math.max(minW, Math.min(maxW, in.get("width").getAsInt()));
            stroke = new JsonObject();
            stroke.addProperty("id", id);
            stroke.addProperty("owner", owner);
            stroke.addProperty("color", color);
            stroke.addProperty("width", width);
            stroke.addProperty("eraser", kind.equals("PEN") && in.has("eraser") && in.get("eraser").getAsBoolean());
            stroke.addProperty("kind", kind);
            stroke.addProperty("fill", in.has("fill") && in.get("fill").getAsBoolean());
            stroke.addProperty("layer", layer);
            if (kind.equals("TEXT") || kind.equals("IMAGE")) {
                String text = string(in, "text");
                if (text.isBlank() || text.length() > 200) throw invalid();
                stroke.addProperty("text", text);
            }
            stroke.addProperty("seq", board.nextSeq++);
            stroke.add("pts", new JsonArray());
            board.strokes.put(id, stroke);
        } else if (!kind.equals("PEN")) {
            throw invalid();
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
    synchronized String undo(String room, String owner, String layer) {
        Board board = boards.get(boardKey(room, layer));
        if (board == null) return null;
        String found = null;
        for (var e : board.strokes.entrySet())
            if (e.getValue().get("owner").getAsString().equals(owner)) found = e.getKey();
        if (found == null) return null;
        board.points -= board.strokes.remove(found).getAsJsonArray("pts").size() / 2;
        return found;
    }

    synchronized boolean erase(String room, String owner, boolean host, String id, String layer) throws SignalException {
        var board = boards.get(boardKey(room, layer));
        var stroke = board == null ? null : board.strokes.get(id);
        if (stroke == null) return false;
        if (!host && !owner.equals(stroke.get("owner").getAsString())) throw new SignalException("FORBIDDEN");
        board.points -= board.strokes.remove(id).getAsJsonArray("pts").size()/2;
        return true;
    }

    synchronized void clear(String room, String layer) { boards.remove(boardKey(room, layer)); }

    synchronized void removeRoom(String room) {
        var entry = archived.remove(room);
        if (entry != null) entry.file().close();
        lastUse.remove(room);
        revisions.remove(room);
        revisions.remove(boardKey(room, "screen"));
        boards.remove(boardKey(room, "screen"));
        boards.remove(boardKey(room, "board"));
        hands.remove(room);
        open.remove(room);
        editors.remove(room);
        documents.remove(room);
        history.remove(room);
    }

    @Override public synchronized void close() {
        maintenance.shutdownNow();
        archived.values().forEach(entry -> entry.file().close());
        archived.clear();
        boards.clear();
        lastUse.clear();
        revisions.clear();
    }

    /** Một trang snapshot, giữ dưới giới hạn frame. */
    synchronized void page(String room, int after, JsonObject out) {
        page(room, after, out, true);
    }

    synchronized void page(String room, int after, JsonObject out, boolean includeBoard) {
        pageLayer(room, after, out, includeBoard, "board");
    }

    synchronized void screenPage(String room, int after, JsonObject out) {
        pageLayer(room, after, out, true, "screen");
    }

    private void pageLayer(String room, int after, JsonObject out, boolean include, String layer) {
        var strokes = new JsonArray();
        int budget = 0, last = after;
        boolean done = true;
        Board board = include ? boards.get(boardKey(room, layer)) : null;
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
        boolean screen = "screen".equals(layer);
        out.addProperty(screen ? "screenRevision" : "boardRevision",
                revisions.getOrDefault(screen ? boardKey(room, layer) : room, 0L));
    }

    private static String string(JsonObject o, String k) throws SignalException {
        if (!o.has(k) || !o.get(k).isJsonPrimitive() || !o.getAsJsonPrimitive(k).isString()) throw invalid();
        return o.get(k).getAsString();
    }

    private static SignalException invalid() { return new SignalException("INVALID_REQUEST"); }
}
