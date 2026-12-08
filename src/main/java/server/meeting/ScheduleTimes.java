package server.meeting;

import java.time.DateTimeException;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;

final class ScheduleTimes {
    static final Duration REMINDER_LEAD = Duration.ofMinutes(10);
    static final Duration OPEN_WINDOW = Duration.ofMinutes(10);
    private static final Duration DEFAULT_DURATION = Duration.ofHours(1);
    private static final Duration MINIMUM_LEAD = Duration.ofMinutes(15);
    private static final ZoneId VIETNAM = ZoneId.of("Asia/Ho_Chi_Minh");
    private static final long SLOT_SECONDS = Duration.ofMinutes(15).toSeconds();
    private static final Instant END_OF_CALENDAR = LocalDate.of(10000, 1, 1)
            .atStartOfDay(VIETNAM).toInstant();

    private ScheduleTimes() {}

    static LocalDate earliestDate(Instant now) {
        return firstSlot(now).atZone(VIETNAM).toLocalDate();
    }

    static List<Instant> slots(LocalDate date, Instant now) {
        Instant first = firstSlot(now);
        Instant dayStart = date.atStartOfDay(VIETNAM).toInstant();
        Instant nextDay = date.plusDays(1).atStartOfDay(VIETNAM).toInstant();
        var result = new ArrayList<Instant>();
        for (Instant slot = dayStart.isAfter(first) ? dayStart : first;
                slot.isBefore(nextDay); slot = slot.plusSeconds(SLOT_SECONDS)) {
            result.add(slot);
        }
        return List.copyOf(result);
    }

    static boolean canBook(Instant start, Instant now) {
        return start.getNano() == 0
                && Math.floorMod(start.getEpochSecond(), SLOT_SECONDS) == 0
                && !start.isBefore(now.plus(MINIMUM_LEAD))
                && start.isBefore(END_OF_CALENDAR);
    }

    private static Instant firstSlot(Instant now) {
        Instant earliest = now.plus(MINIMUM_LEAD);
        long seconds = earliest.getEpochSecond();
        Instant floor = Instant.ofEpochSecond(seconds - Math.floorMod(seconds, SLOT_SECONDS));
        return floor.isBefore(earliest) ? floor.plusSeconds(SLOT_SECONDS) : floor;
    }

    static boolean canOpen(Instant start, Instant now) {
        return !now.isBefore(start) && now.isBefore(start.plus(OPEN_WINDOW));
    }

    static Instant end(Instant start, String endsAt) {
        Instant end;
        try {
            end = endsAt == null
                    ? start.plus(DEFAULT_DURATION)
                    : Instant.parse(endsAt).truncatedTo(ChronoUnit.SECONDS);
        } catch (DateTimeException failure) {
            throw new RoomException("SCHEDULE_END_INVALID");
        }
        if (!end.isAfter(start)) throw new RoomException("SCHEDULE_END_INVALID");
        return end;
    }
}
