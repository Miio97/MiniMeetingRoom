package common.meeting;

import common.room.RoomInfo;
import common.room.RoomParticipant;
import java.util.ArrayList;
import java.util.Objects;

/** One authoritative room revision. A null field leaves the corresponding value intact. */
public record RoomDelta(long revision, ParticipantView member, Long userId, String removed,
                        String host, Boolean locked) {
    public RoomSnapshot apply(RoomSnapshot before) {
        if (revision != before.revision() + 1) throw new IllegalArgumentException("Missing room revision");
        RoomInfo info = before.collaborationRoom();
        var people = new ArrayList<>(before.participants());
        var identities = new ArrayList<>(info.participants());
        String nextHost = host == null ? before.hostParticipantId() : host;
        boolean nextLock = locked == null ? before.locked() : locked;
        long hostUserId = info.hostId();
        boolean found = false;
        for (int i = 0; i < people.size(); i++) {
            var person = people.get(i);
            if (person.participantId().equals(removed)) {
                people.remove(i);
                identities.remove(i--);
                found = true;
                continue;
            }
            long id = identities.get(i).userId();
            if (member != null && person.participantId().equals(member.participantId())) {
                person = member;
                id = Objects.requireNonNull(userId);
                found = true;
            }
            var role = person.participantId().equals(nextHost) ? RoomRole.HOST : RoomRole.MEMBER;
            if (role == RoomRole.HOST) hostUserId = id;
            if (role != person.role())
                person = new ParticipantView(person.participantId(), person.displayName(), role,
                        person.mediaState(), person.stickersAllowed());
            if (!person.equals(people.get(i)) || id != identities.get(i).userId()) {
                people.set(i, person);
                identities.set(i, identity(person, id));
            }
        }
        if (member != null && !found) {
            people.add(member);
            identities.add(identity(member, Objects.requireNonNull(userId)));
            if (member.role() == RoomRole.HOST) hostUserId = userId;
        }
        var collaboration = new RoomInfo(info.id(), info.name(), info.code(), hostUserId, info.createdAt(),
                info.status(), nextLock, info.capacity(), people.size(), identities);
        return new RoomSnapshot(before.roomId(), before.joinCode(), before.name(), before.status(), nextLock,
                before.capacity(), nextHost, revision, people, collaboration, before.roomType());
    }

    private static RoomParticipant identity(ParticipantView person, long id) {
        return new RoomParticipant(id, person.displayName(), person.role() == RoomRole.HOST ? "CHU_PHONG" : "THANH_VIEN");
    }
}
