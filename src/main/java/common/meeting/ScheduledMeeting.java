package common.meeting;

import java.util.List;

public record ScheduledMeeting(String joinCode, String title, String startsAt,
                               boolean reserved, boolean hasPin, String roomType) {
    public static final java.time.Duration OPEN_WINDOW = java.time.Duration.ofMinutes(10);

    public record Board(List<String> slots, List<ScheduledMeeting> meetings, String date, String earliestDate) {}
}
