package client.meeting;

import common.meeting.*;
import common.room.RoomInfo;
import common.room.RoomParticipant;
import javafx.collections.FXCollections;
import javafx.collections.ListChangeListener;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class RoomDeltaTest {
    private static ParticipantView person(String id, RoomRole role, boolean mic) {
        return new ParticipantView(id, id, role, new MediaState(mic, false, false, false, false, false));
    }

    private static RoomSnapshot baseline() {
        return new RoomSnapshot("room", "code", "Họp", RoomStatus.ACTIVE, false, 10, "an", 1,
                List.of(person("an", RoomRole.HOST, false)),
                new RoomInfo(2, "Họp", "code", 1, "now", "DANG_HOAT_DONG", false, 10, 1,
                        List.of(new RoomParticipant(1, "an", "CHU_PHONG"))));
    }

    @Test void joinsEditsTransferAndDepartureKeepIdentitiesAndRolesAligned() {
        var a = baseline();
        var join = new RoomDelta(2, person("binh", RoomRole.MEMBER, false), 17L, null, null, null);
        var b = join.apply(a);
        var mic = new RoomDelta(3, person("binh", RoomRole.MEMBER, true), 17L, null, null, null).apply(b);
        assertSame(a.participants().getFirst(), mic.participants().getFirst());
        assertTrue(mic.participants().getLast().mediaState().micRequested());
        var transferred = new RoomDelta(4, null, null, null, "binh", true).apply(mic);
        assertEquals("binh", transferred.hostParticipantId());
        assertEquals(17L, transferred.collaborationRoom().hostId());
        assertTrue(transferred.collaborationRoom().locked());
        assertEquals("THANH_VIEN", transferred.collaborationRoom().participants().getFirst().role());
        var left = new RoomDelta(5, null, null, "binh", "an", null).apply(transferred);
        assertEquals(a.participants(), left.participants());
        assertEquals(a.collaborationRoom().participants(), left.collaborationRoom().participants());
        assertEquals(1, left.collaborationRoom().people());
        assertThrows(IllegalArgumentException.class, () -> join.apply(left));
        assertThrows(IllegalArgumentException.class, () -> new RoomDelta(8, null, null, null, null, true).apply(left));
    }

    @Test void editingOnePersonOnlyReplacesTheirObservableRow() {
        var first = person("an", RoomRole.HOST, false);
        var second = person("binh", RoomRole.MEMBER, false);
        var updated = person("binh", RoomRole.MEMBER, true);
        var rows = FXCollections.observableArrayList(first, second);
        var changed = new AtomicInteger();
        ListChangeListener<ParticipantView> listener = event -> {
            while (event.next()) {
                assertTrue(event.wasReplaced());
                assertEquals(1, event.getFrom());
                assertEquals(1, event.getRemovedSize());
                changed.incrementAndGet();
            }
        };
        rows.addListener(listener);
        MeetingSession.reconcileParticipants(rows, List.of(first, updated), ParticipantView::participantId);
        MeetingSession.reconcileParticipants(rows, List.of(first, updated), ParticipantView::participantId);
        assertEquals(1, changed.get());
        rows.removeListener(listener);
        MeetingSession.reconcileParticipants(rows, List.of(updated, first), ParticipantView::participantId);
        assertEquals(List.of(updated, first), rows);
    }
}
