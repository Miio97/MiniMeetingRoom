package server.meeting;

import common.meeting.CreateRoomParams;
import common.meeting.RoomRequest;
import common.meeting.RoomSnapshot;
import org.junit.jupiter.api.Test;
import server.auth.ConnectionProvider;
import server.auth.SessionPrincipal;
import server.auth.SessionValidator;
import server.web.WebRoomInteropTest;

import java.sql.DriverManager;
import java.time.Clock;
import java.util.ArrayList;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

class MultiRoomAdmissionTest {
    private final String url = "jdbc:h2:mem:admission_" + UUID.randomUUID()
            + ";MODE=MySQL;DATABASE_TO_UPPER=false;DB_CLOSE_DELAY=-1";
    private final ConnectionProvider connections = () -> DriverManager.getConnection(url);
    private final Clock clock = Clock.systemUTC();

    private RoomService service() throws Exception {
        WebRoomInteropTest.schema(connections);
        var rooms = new RoomService(new RoomRepository(connections), clock, "tabs", new byte[32], event -> {});
        rooms.start();
        return rooms;
    }

    private SessionPrincipal user(String letter) throws Exception {
        return new SessionValidator(connections, clock).validate(letter.repeat(43)).orElseThrow();
    }

    private RoomSnapshot open(RoomService rooms, String host, int index, boolean approval) throws Exception {
        var principal = user(host);
        var room = rooms.create(principal, UUID.randomUUID().toString(),
                new CreateRoomParams("Room " + index, "", 2, false, "PERSONAL"));
        var joined = rooms.join(principal, "host-" + index, 1, UUID.randomUUID().toString(),
                room.roomId(), room.joinCode(), "", false, false);
        if (approval) assertTrue(rooms.handle(RoomRequest.settings(host.repeat(43),
                room.collaborationRoom().id(), joined.selfParticipantId(), null, true)).success());
        return joined.room();
    }

    private String join(RoomService rooms, SessionPrincipal guest, String tab, RoomSnapshot room) throws Exception {
        return rooms.join(guest, tab, 1, UUID.randomUUID().toString(),
                room.roomId(), room.joinCode(), "", false, false).selfParticipantId();
    }

    @Test void pendingTabsAndReconnectsCannotClaimAnotherTabsTransport() throws Exception {
        try (var rooms = service()) {
            var guest = user("B");
            var first = open(rooms, "A", 1, false);
            var second = open(rooms, "A", 2, true);
            var third = open(rooms, "A", 3, true);
            String self = join(rooms, guest, "first", first);
            assertEquals("APPROVAL_PENDING", assertThrows(RoomException.class,
                    () -> join(rooms, guest, "second", second)).code());
            assertEquals("APPROVAL_PENDING", assertThrows(RoomException.class,
                    () -> join(rooms, guest, "third", third)).code());
            assertTrue(rooms.handle(RoomRequest.command("ROOM_PENDING_APPROVE", "A".repeat(43),
                    second.collaborationRoom().id(), second.hostParticipantId(), guest.userId())).success());
            assertEquals("ALREADY_IN_ROOM", assertThrows(RoomException.class,
                    () -> rooms.admissionStatus(guest, "first", 1, second.roomId())).code());
            assertEquals("ALREADY_IN_ROOM", assertThrows(RoomException.class,
                    () -> rooms.admissionStatus(guest, "third", 1, second.roomId())).code());
            rooms.suspend("first");
            assertEquals("ALREADY_IN_ROOM", assertThrows(RoomException.class,
                    () -> rooms.resume(guest, "third", 2, first.roomId(), self)).code());
            rooms.resume(guest, "new-first", 2, first.roomId(), self);
            rooms.admissionStatus(guest, "new-second", 2, second.roomId());
            assertTrue(rooms.cancelAdmission(guest, "third", 1, third.roomId()));
            rooms.assertMember("new-first", first.roomId());
            rooms.assertMember("new-second", second.roomId());
        }
    }

    @Test void racingJoinsCountPendingAndSuspendedTabsOnlyOnce() throws Exception {
        try (var rooms = service(); var pool = Executors.newFixedThreadPool(2)) {
            var guest = user("B");
            var opened = new ArrayList<RoomSnapshot>();
            for (int i = 0; i < 6; i++) opened.add(open(rooms, i < 5 ? "A" : "C", i, i == 3));
            for (int i = 0; i < 3; i++) join(rooms, guest, "active-" + i, opened.get(i));
            rooms.suspend("active-0");
            assertEquals("APPROVAL_PENDING", assertThrows(RoomException.class,
                    () -> join(rooms, guest, "pending", opened.get(3))).code());
            var start = new CyclicBarrier(2);
            var results = new ArrayList<java.util.concurrent.Future<String>>();
            for (int i : new int[] {4, 5}) results.add(pool.submit(() -> {
                start.await(5, TimeUnit.SECONDS);
                try {
                    join(rooms, guest, "next-" + i, opened.get(i));
                    return "JOINED";
                } catch (RoomException e) {
                    return e.code();
                }
            }));
            var a = results.getFirst().get(10, TimeUnit.SECONDS);
            var b = results.getLast().get(10, TimeUnit.SECONDS);
            assertEquals(java.util.Set.of("ROOM_TAB_LIMIT", "JOINED"), java.util.Set.of(a, b));
            assertTrue(rooms.cancelAdmission(guest, "pending", 1, opened.get(3).roomId()));
            join(rooms, guest, "last", opened.get(a.equals("JOINED") ? 5 : 4));
        }
    }
}
