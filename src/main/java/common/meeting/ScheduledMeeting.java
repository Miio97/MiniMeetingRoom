package common.meeting;

import java.util.List;

public record ScheduledMeeting(String joinCode, String title, String startsAt,
                               boolean reserved, boolean hasPin, String roomType) {
    public record Board(List<String> slots, List<ScheduledMeeting> meetings, String date, String earliestDate,
                        int openWindowMinutes) {
        public Board {
            // Old cached boards have no duration.
            if (openWindowMinutes <= 0) openWindowMinutes = 10;
        }

        public Board(List<String> slots, List<ScheduledMeeting> meetings, String date, String earliestDate) {
            this(slots, meetings, date, earliestDate, 10);
        }
    }
}
