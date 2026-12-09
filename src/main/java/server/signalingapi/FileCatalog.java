package server.signalingapi;

import com.google.gson.*;
import common.filetransfer.FileMetadata;
import common.signaling.SignalException;
import java.util.*;

/** Versioned metadata only; transfer bytes stay on the existing transports. */
final class FileCatalog {
    private static final Gson JSON = new Gson();
    private final Map<String, State> rooms = new HashMap<>();
    private static final class State {
        long revision;
        final Map<String, JsonObject> entries = new LinkedHashMap<>();
    }
    synchronized JsonObject update(String room, List<FileMetadata> stored, List<FileMetadata> tls, List<FileMetadata> rtc) {
        State state = rooms.computeIfAbsent(room, ignored -> new State());
        var next = new LinkedHashMap<String, JsonObject>();
        for (String kind : List.of("server", "tls", "rtc")) {
            var items = kind.equals("server") ? stored : kind.equals("tls") ? tls : rtc;
            for (var file : items) {
                var entry = JSON.toJsonTree(file).getAsJsonObject();
                entry.addProperty("transport", kind);
                next.put(kind + ":" + file.id(), entry);
            }
        }
        var added = new JsonArray();
        var removed = new JsonArray();
        for (var entry : next.entrySet())
            if (!entry.getValue().equals(state.entries.get(entry.getKey()))) added.add(entry.getValue());
        for (String key : state.entries.keySet()) if (!next.containsKey(key)) removed.add(key);
        if (added.isEmpty() && removed.isEmpty()) return null;
        var delta = new JsonObject();
        delta.addProperty("baseVersion", state.revision);
        delta.addProperty("version", ++state.revision);
        delta.add("added", added);
        delta.add("removed", removed);
        state.entries.clear();
        state.entries.putAll(next);
        return delta;
    }
    synchronized JsonObject page(String room, JsonObject request) throws SignalException {
        State state = rooms.computeIfAbsent(room, ignored -> new State());
        int offset = request.has("offset") ? request.get("offset").getAsInt() : 0;
        if (offset < 0 || offset > state.entries.size()) throw new SignalException("INVALID_REQUEST");
        if (offset > 0 && (!request.has("version") || request.get("version").getAsLong() != state.revision))
            throw new SignalException("FILE_VERSION_GAP");
        var values = new ArrayList<>(state.entries.values());
        var result = new JsonObject();
        var files = new JsonArray();
        for (int i = offset; i < Math.min(offset + 6, values.size()); i++) files.add(values.get(i));
        result.add("files", files);
        result.addProperty("version", state.revision);
        result.addProperty("next", offset + files.size());
        result.addProperty("more", offset + files.size() < values.size());
        return result;
    }
    synchronized void remove(String room) { rooms.remove(room); }
}
