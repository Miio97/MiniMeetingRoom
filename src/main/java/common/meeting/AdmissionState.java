package common.meeting;

/** Private settings and waiting list for the current host. Version is separate from the public roster. */
public record AdmissionState(String roomId, long version, RoomResponse state) {}
