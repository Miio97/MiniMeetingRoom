package common.meeting;

public record ParticipantView(
        String participantId, String displayName, RoomRole role, MediaState mediaState,
        boolean stickersAllowed) {
    public ParticipantView(String participantId, String displayName, RoomRole role, MediaState mediaState) {
        this(participantId, displayName, role, mediaState, false);
    }

    public boolean canUseStickers() {
        return role == RoomRole.HOST || stickersAllowed;
    }
}
