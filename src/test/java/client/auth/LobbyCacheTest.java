package client.auth;

import common.meeting.ScheduledMeeting;
import common.room.RoomInfo;
import common.room.RoomParticipant;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.*;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class LobbyCacheTest {
    @TempDir Path directory;
    private final Instant now = Instant.parse("2026-12-08T00:00:00Z");
    private final LocalDate day = LocalDate.parse("2026-12-09");
    private final ScheduledMeeting meeting = new ScheduledMeeting("MMR-ABCD", "Planning",
            "2026-12-09T04:00:00Z", "2026-12-09T05:00:00Z", true);
    private final ScheduledMeeting.Board board = new ScheduledMeeting.Board(
            List.of(meeting.startsAt()), List.of(meeting), day.toString(), day.toString());

    private LobbyCache open(String server, long user, long secondsLater) {
        var store = new DeviceSessionStore(directory.resolve("sessions.properties"),
                Clock.fixed(now.plusSeconds(secondsLater), ZoneOffset.UTC));
        var cache = store.lobbyCache(server, user);
        cache.load();
        return cache;
    }

    private RoomInfo room(long id) {
        return new RoomInfo(id, "Room " + id, "MMR-ABCD", 1, now.toString(), "DANG_HOAT_DONG",
                false, 10, 1, List.of(new RoomParticipant(1, "Member", "CHU_PHONG")));
    }

    @Test void restartingRestoresOnlyThisServersAccountAndKeepsFetchedPages() {
        var first = open("first", 1, 0);
        first.saveSchedule(board);
        first.saveRooms(List.of(room(1), room(2), room(3), room(4)), false);
        var reopened = open("first", 1, 10);
        assertEquals(List.of(1L, 2L, 3L, 4L), reopened.rooms().rooms().stream().map(RoomInfo::id).toList());
        assertFalse(reopened.rooms().hasMore());
        assertTrue(reopened.rooms().rooms().getFirst().participants().isEmpty());
        assertEquals(board, reopened.schedule(null));
        assertEquals(board, reopened.schedule(day));
        assertNull(reopened.schedule(day.plusDays(1)));
        for (var other : List.of(open("second", 1, 10), open("first", 2, 10))) {
            assertNull(other.rooms());
            assertNull(other.schedule(day));
        }
    }

    @Test void expiryAndInvalidationAreIndependentAndEmptyIsAValidHit() {
        var first = open("first", 1, 0);
        first.saveRooms(List.of(), false);
        first.saveSchedule(board);
        assertEquals(new LobbyCache.Rooms(List.of(), false), open("first", 1, 60).rooms());
        assertNull(open("first", 1, 60).schedule(day));
        assertNull(open("first", 1, 300).rooms());
        first.invalidateSchedule();
        var cleared = open("first", 1, 1);
        assertNull(cleared.schedule(day));
        assertNotNull(cleared.rooms());
        cleared.saveSchedule(board);
        cleared.invalidateRooms();
        assertNull(open("first", 1, 2).rooms());
        assertEquals(board, open("first", 1, 2).schedule(day));
    }

    @Test void brokenFileAndUnwritableDirectoryDoNotBlockServerResults() throws Exception {
        Path file = directory.resolve("cache.json");
        Files.writeString(file, "{truncated");
        var cache = new LobbyCache(file, Clock.systemUTC());
        cache.load();
        assertNull(cache.rooms());
        cache.saveRooms(List.of(), false);
        assertTrue(Files.readString(file).contains("roomsAt"));

        var memoryOnly = new LobbyCache(file.resolve("impossible.json"), Clock.systemUTC());
        memoryOnly.load();
        memoryOnly.saveSchedule(board);
        assertEquals(board, memoryOnly.schedule(day));
    }
}
