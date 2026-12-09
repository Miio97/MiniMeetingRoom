package server.signalingapi;
import common.meeting.*;
import org.junit.jupiter.api.Test;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

class MeetingStageTest {
    private ParticipantView person(String id, boolean camera, boolean share) {
        return new ParticipantView(id, id, id.equals("host") ? RoomRole.HOST : RoomRole.MEMBER,
                new MediaState(true, camera, share, true, camera, share));
    }
    private RoomSnapshot room(boolean sharing) {
        return new RoomSnapshot("room", "CODE", "Test", RoomStatus.ACTIVE, false, 15, "host", 1,
                List.of(person("host", false, false), person("camera", true, sharing), person("voice", false, false)));
    }
    @Test void hostSpeechHoldScreenPriorityAndAvatarSpeaker() {
        var stage = new MeetingStage();
        assertEquals("host", stage.update(room(false), null, null, 0).primary());
        var voice = stage.update(room(false), "voice", .5, 10);
        assertEquals("voice", voice.primary());
        assertEquals("voice", voice.order().getFirst());
        stage.update(room(false), "voice", 0.0, 100);
        assertEquals("voice", stage.update(room(false), null, null, 2099).primary());
        assertEquals("host", stage.update(room(false), null, null, 2100).primary());
        assertEquals("camera", stage.update(room(true), "voice", .6, 2200).primary());
        assertEquals("voice", stage.update(room(false), "voice", .6, 2300).primary());
        assertEquals("host", stage.update(room(false), "host", .3, 2350).primary());
        var same = stage.update(room(false), null, null, 2351);
        assertEquals(same.revision(), stage.update(room(false), null, null, 2352).revision());
        stage.remove("room");
        assertTrue(stage.rooms().isEmpty());
    }
}
