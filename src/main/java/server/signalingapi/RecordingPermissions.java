package server.signalingapi;

import com.google.gson.*;
import common.signaling.SignalException;
import java.util.*;

/** Ephemeral metadata only. Grants belong to a live connection, never an account. */
final class RecordingPermissions {
    private static final class Member {
        final String connection, participant;
        boolean requested, allowed, active;
        Member(String connection, String participant) { this.connection = connection; this.participant = participant; }
    }
    private final Map<String, Map<String, Member>> rooms = new HashMap<>();
    private final Map<String, Long> revisions = new HashMap<>();

    synchronized JsonObject apply(String room, String connection, String participant, boolean host,
                                  String action, String target, boolean allowed) throws SignalException {
        var members = rooms.computeIfAbsent(room, k -> new LinkedHashMap<>());
        var me = members.computeIfAbsent(connection, k -> new Member(connection, participant));
        switch (action) {
            case "RECORDING_SYNC" -> { return snapshot(room); }
            case "RECORDING_REQUEST" -> { if (!me.allowed) me.requested = true; }
            case "RECORDING_PERMISSION" -> {
                if (!host) throw new SignalException("HOST_REQUIRED");
                var person = members.values().stream().filter(p -> p.participant.equals(target)).findFirst()
                        .orElseThrow(() -> new SignalException("PARTICIPANT_NOT_FOUND"));
                person.allowed = allowed; person.requested = false;
                if (!allowed) person.active = false;
            }
            case "RECORDING_START" -> {
                if (!host && !me.allowed) throw new SignalException("RECORDING_FORBIDDEN");
                me.active = true;
            }
            case "RECORDING_STOP" -> me.active = false;
            default -> throw new SignalException("UNKNOWN_OPERATION");
        }
        revisions.merge(room, 1L, Long::sum);
        return snapshot(room);
    }

    synchronized JsonObject snapshot(String room) {
        var out = new JsonObject();
        out.addProperty("revision", revisions.getOrDefault(room, 0L));
        for (String kind : List.of("requested", "allowed", "active")) {
            var ids = new JsonArray();
            for (var m : rooms.getOrDefault(room, Map.of()).values())
                if (switch (kind) { case "requested" -> m.requested; case "allowed" -> m.allowed; default -> m.active; })
                    ids.add(m.participant);
            out.add(kind, ids);
        }
        return out;
    }
    synchronized List<String> disconnect(String connection) {
        var changed = new ArrayList<String>();
        rooms.forEach((room, members) -> {
            if (members.remove(connection) != null) { revisions.merge(room, 1L, Long::sum); changed.add(room); }
        });
        return changed;
    }
    synchronized void removeRoom(String room) { rooms.remove(room); revisions.remove(room); }
}
