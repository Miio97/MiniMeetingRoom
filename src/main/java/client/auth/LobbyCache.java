package client.auth;

import com.google.gson.Gson;
import common.meeting.ScheduledMeeting;
import common.room.RoomInfo;

import java.io.IOException;
import java.nio.file.*;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Objects;

/** One authenticated account on one server. Access is serialized by the client's cache worker. */
public final class LobbyCache {
    public record Rooms(List<RoomInfo> rooms, boolean hasMore) {}
    private record Snapshot(long roomsAt, Rooms rooms, long scheduleAt, ScheduledMeeting.Board board) {}

    private static final Gson JSON = new Gson();
    private static final int MAX_BYTES = 512 * 1024;
    private static final int MAX_ROOMS = 200;
    private final Path file;
    private final Clock clock;
    private Snapshot data = new Snapshot(0, null, 0, null);

    LobbyCache(Path file, Clock clock) {
        this.file = file;
        this.clock = clock;
    }

    public Path avatarFile(long user) {
        return file == null ? null : file.resolveSibling(file.getFileName() + ".avatar-" + user);
    }

    public void load() {
        if (file == null) return;
        try {
            if (!Files.isRegularFile(file) || Files.size(file) > MAX_BYTES) return;
            Snapshot saved = JSON.fromJson(Files.readString(file), Snapshot.class);
            if (saved == null) return;
            Rooms page = saved.rooms();
            if (page != null && (page.rooms() == null || page.rooms().size() > MAX_ROOMS
                    || !page.rooms().stream().allMatch(AuthClient::validRoom))) return;
            if (saved.board() != null) {
                var board = saved.board();
                LocalDate.parse(board.date());
                LocalDate.parse(board.earliestDate());
                board.slots().forEach(Instant::parse);
                for (var meeting : board.meetings()) {
                    Objects.requireNonNull(meeting.joinCode());
                    Objects.requireNonNull(meeting.title());
                    Instant.parse(meeting.startsAt());
                    Instant.parse(meeting.endsAt());
                }
            }
            data = saved;
        } catch (IOException | RuntimeException ignored) {
            // A missing or damaged cache is a cache miss.
        }
    }

    public Rooms rooms() {
        return fresh(data.roomsAt(), Duration.ofMinutes(5)) ? data.rooms() : null;
    }

    public void saveRooms(List<RoomInfo> rooms, boolean hasMore) {
        // Lobby pages only need room summaries, including when the user selects "Xem thêm".
        var summaries = rooms.stream().limit(MAX_ROOMS).map(room -> new RoomInfo(room.id(), room.name(),
                room.code(), room.hostId(), room.createdAt(), room.status(), room.locked(),
                room.capacity(), room.people(), List.of())).toList();
        var page = new Rooms(summaries, hasMore || rooms.size() > summaries.size());
        if (page.equals(rooms())) return;
        save(new Snapshot(clock.millis(), page, data.scheduleAt(), data.board()));
    }

    public void invalidateRooms() {
        if (data.rooms() != null) save(new Snapshot(0, null, data.scheduleAt(), data.board()));
    }

    public ScheduledMeeting.Board schedule(LocalDate date) {
        var board = data.board();
        if (board == null || !fresh(data.scheduleAt(), Duration.ofMinutes(1))) return null;
        String requested = date == null ? board.earliestDate() : date.toString();
        return requested.equals(board.date()) ? board : null;
    }

    public void saveSchedule(ScheduledMeeting.Board board) {
        if (board.date() != null && board.earliestDate() != null)
            save(new Snapshot(data.roomsAt(), data.rooms(), clock.millis(), board));
    }

    public void invalidateSchedule() {
        if (data.board() != null) save(new Snapshot(data.roomsAt(), data.rooms(), 0, null));
    }

    private boolean fresh(long saved, Duration lifetime) {
        long now = clock.millis();
        return saved <= now && saved > now - lifetime.toMillis();
    }

    private void save(Snapshot next) {
        data = next;
        if (file == null) return;
        try {
            Files.createDirectories(file.getParent());
            Path tmp = Files.createTempFile(file.getParent(), "lobby-", ".tmp");
            try {
                Files.writeString(tmp, JSON.toJson(next));
                try {
                    Files.move(tmp, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
                } catch (AtomicMoveNotSupportedException unsupported) {
                    Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
                }
            } finally {
                Files.deleteIfExists(tmp);
            }
        } catch (IOException | SecurityException ignored) {
            // The UI can still use the server response and the in-memory copy.
        }
    }
}
