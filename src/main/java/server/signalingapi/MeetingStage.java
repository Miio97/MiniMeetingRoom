package server.signalingapi;

import common.meeting.RoomSnapshot;
import java.util.*;

/** Room-wide focus, with a two-second speech hold and bounded report lifetime. */
final class MeetingStage {
    record View(long revision, String primary, boolean sharing, List<String> order) {}
    private record Voice(double level, long until) {}
    private static final class State {
        final Map<String, Voice> voices = new HashMap<>();
        View view;
    }
    private final Map<String, State> states = new HashMap<>();
    synchronized Set<String> rooms() { return Set.copyOf(states.keySet()); }
    synchronized void remove(String room) { states.remove(room); }

    synchronized View update(RoomSnapshot room, String speaker, Double level, long now) {
        var state = states.computeIfAbsent(room.roomId(), ignored -> new State());
        var ids = room.participants().stream().map(p -> p.participantId()).toList();
        state.voices.keySet().retainAll(ids);
        state.voices.values().removeIf(v -> v.until() <= now);
        if (speaker != null && ids.contains(speaker) && level != null && Double.isFinite(level)) {
            if (level >= .025) state.voices.put(speaker, new Voice(level, now + 2500));
            else {
                var previous = state.voices.get(speaker);
                if (previous != null && previous.level() > 0)
                    state.voices.put(speaker, new Voice(0, Math.min(previous.until(), now + 2000)));
            }
        }
        String primary = room.hostParticipantId();
        var screen = room.participants().stream().filter(p -> p.mediaState().sharePublishing()).findFirst();
        boolean sharing = screen.isPresent();
        if (sharing) primary = screen.get().participantId();
        else if (!state.voices.containsKey(primary)) {
            String current = state.view == null ? null : state.view.primary();
            if (current != null && state.voices.containsKey(current)) primary = current;
            else primary = state.voices.entrySet().stream()
                    .max(Comparator.<Map.Entry<String, Voice>>comparingDouble(e -> e.getValue().level())
                            .thenComparing(Map.Entry::getKey))
                    .map(Map.Entry::getKey).orElse(primary);
        }
        var order = new ArrayList<>(room.participants());
        order.sort(Comparator.comparingInt(p -> state.voices.containsKey(p.participantId()) ? 0 :
                p.mediaState().videoPublishing() ? 1 : 2));
        var sorted = order.stream().map(p -> p.participantId()).toList();
        var old = state.view;
        if (old != null && Objects.equals(primary, old.primary()) && sharing == old.sharing() && sorted.equals(old.order())) return old;
        state.view = new View(old == null ? 1 : old.revision() + 1, primary, sharing, sorted);
        return state.view;
    }
}
