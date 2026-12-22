package common.meeting;

public record RoomPreview(
        String roomId,
        String joinCode,
        String name,
        RoomStatus status,
        boolean locked,
        int capacity,
        int participantCount, RoomType roomType) {
    public RoomPreview(String id, String code, String name, RoomStatus status,
            boolean locked, int capacity, int count) {
        this(id, code, name, status, locked, capacity, count, RoomType.MEETING);
    }
}
