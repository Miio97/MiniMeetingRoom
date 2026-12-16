package client.UI.model;

/** Presentation models for room labels and participant tiles. Server DTOs remain authoritative. */
public final class MeetingUiModels {
    private MeetingUiModels() {}

    public record Room(String name, String code, int people, String time, String pin) {
        public Room {
            if (people < 1) throw new IllegalArgumentException("Số người trong phòng không hợp lệ");
        }
    }

    public record Participant(
            String name, boolean host, boolean muted, boolean camera, String color) {}

    /** Empty navigation state; it never represents a persisted room. */
    public static Room emptyRoom() {
        return new Room("Phòng họp", "", 1, "", "");
    }
}
