package server.signalingapi;

import com.google.gson.*;
import common.signaling.SignalException;
import java.util.*;

/** Grants follow the reserved room session only through RoomService's authenticated resume. */
final class RecordingPermissions {
    private static final class Member {
        final String participant;
        boolean requested, allowed, active, paused;
        Member(String participant) { this.participant = participant; }
    }
    private final Map<String, Map<String, Member>> rooms = new HashMap<>();
    // Increment on each grant or revocation so a resumed client can detect a missed off/on.
    private final Map<String, Long> catchUpEpoch = new HashMap<>();
    private final Map<String, Long> revisions = new HashMap<>();

    synchronized JsonObject apply(String room, String connection, String participant, boolean host,
                                  String action, String target, boolean allowed) throws SignalException {
        var members = rooms.computeIfAbsent(room, k -> new LinkedHashMap<>());
        var me = members.computeIfAbsent(connection, k -> new Member(participant));
        switch (action) {
            case "RECORDING_SYNC" -> { return snapshot(room); }
            case "RECORDING_CATCHUP" -> {
                if (!host) throw new SignalException("HOST_REQUIRED");
                long epoch = catchUpEpoch.getOrDefault(room, 0L);
                if (allowed != ((epoch & 1) != 0)) catchUpEpoch.put(room, epoch + 1);
            }
            case "RECORDING_REQUEST" -> { if (!me.allowed) me.requested = true; }
            case "RECORDING_PERMISSION" -> {
                if (!host) throw new SignalException("HOST_REQUIRED");
                var person = members.values().stream().filter(p -> p.participant.equals(target)).findFirst()
                        .orElseThrow(() -> new SignalException("PARTICIPANT_NOT_FOUND"));
                person.allowed = allowed; person.requested = false;
                if (!allowed) person.active = person.paused = false;
            }
            case "RECORDING_START", "RECORDING_PAUSE", "RECORDING_RESUME" -> {
                if (!host && !me.allowed) throw new SignalException("RECORDING_FORBIDDEN");
                if (!action.equals("RECORDING_START") && !me.active && !me.paused)
                    throw new SignalException("RECORDING_NOT_STARTED");
                me.paused = action.equals("RECORDING_PAUSE");
                me.active = !me.paused;
            }
            case "RECORDING_STOP" -> me.active = me.paused = false;
            default -> throw new SignalException("UNKNOWN_OPERATION");
        }
        revisions.merge(room, 1L, Long::sum);
        return snapshot(room);
    }

    synchronized JsonObject snapshot(String room) {
        var out = new JsonObject();
        out.addProperty("revision", revisions.getOrDefault(room, 0L));
        long epoch = catchUpEpoch.getOrDefault(room, 0L);
        out.addProperty("catchUp", (epoch & 1) != 0);
        out.addProperty("catchUpEpoch", epoch);
        for (String kind : List.of("requested", "allowed", "active", "paused")) {
            var ids = new JsonArray();
            for (var m : rooms.getOrDefault(room, Map.of()).values())
                if (switch (kind) { case "requested" -> m.requested; case "allowed" -> m.allowed;
                    case "paused" -> m.paused; default -> m.active; })
                    ids.add(m.participant);
            out.add(kind, ids);
        }
        return out;
    }
    synchronized boolean connectionRemoved(String room, String connection, String retainedId) {
        var members = rooms.get(room);
        var member = members == null ? null : members.remove(connection);
        if (member == null) return false;
        if (retainedId != null) {
            members.put(retainedId, member);
            if (!member.active) return false;
            member.active = false;
            member.paused = true;
        }
        revisions.merge(room, 1L, Long::sum);
        return true;
    }
    synchronized void removeRoom(String room) { rooms.remove(room); revisions.remove(room); catchUpEpoch.remove(room); }
}
