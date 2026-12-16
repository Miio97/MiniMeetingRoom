package common.meeting;

import java.util.List;

public record ScheduledMeeting(String joinCode, String title, String startsAt, String endsAt, boolean reserved, boolean hasPin) {
    public ScheduledMeeting(String joinCode, String title, String startsAt, String endsAt, boolean reserved) {
        this(joinCode, title, startsAt, endsAt, reserved, true);
    }
    public record Board(List<String> slots, List<ScheduledMeeting> meetings, String date, String earliestDate) {}
}
