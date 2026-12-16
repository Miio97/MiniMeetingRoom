package common.meeting;

public record CreateRoomParams(String name, String pin, int capacity, boolean locked, String roomType) {
    public CreateRoomParams(String name, String pin, int capacity, boolean locked) {
        this(name, pin, capacity, locked, "MEETING");
    }

    @Override
    public String toString() {
        return "CreateRoomParams[capacity=" + capacity + ", locked=" + locked + "]";
    }
}
