package common.meeting;

import java.util.List;

public record ScheduledMeeting(String joinCode, String title, String startsAt, String endsAt, boolean reserved) {
    public record Board(List<String> slots, List<ScheduledMeeting> meetings, String date, String earliestDate) {}
}
