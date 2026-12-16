package common.meeting;

import java.util.List;

public record ScheduledMeeting(String joinCode, String title, String startsAt, String endsAt, boolean reserved, boolean hasPin, RoomType roomType) {
    public ScheduledMeeting { if (roomType == null) roomType = RoomType.MEETING; }
    public ScheduledMeeting(String joinCode, String title, String startsAt, String endsAt, boolean reserved, boolean hasPin) {
        this(joinCode, title, startsAt, endsAt, reserved, hasPin, RoomType.MEETING);
    }
    public ScheduledMeeting(String joinCode, String title, String startsAt, String endsAt, boolean reserved) {
        this(joinCode, title, startsAt, endsAt, reserved, true);
    }
    public record Board(List<String> slots, List<ScheduledMeeting> meetings, String date, String earliestDate) {}
}
