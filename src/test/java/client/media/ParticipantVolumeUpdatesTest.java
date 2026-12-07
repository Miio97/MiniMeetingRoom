package client.media;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Path;
import static org.junit.jupiter.api.Assertions.*;

class ParticipantVolumeUpdatesTest {
    @BeforeAll static void toolkit() throws Exception { support.FxTestSupport.start(); }
    @TempDir Path temp;
    @Test void volumesAreIndependentAndBounded() {
        try (var audio = new AudioCallController((type, body, id) -> { throw new AssertionError("No signaling expected"); },
                () -> null, () -> "self", true, new MicrophoneConsentStore(temp.resolve("audio.properties")))) {
            audio.personVolume("alice", 0);
            audio.personVolume("bob", 1.75);
            assertEquals(0, audio.personVolume("alice"));
            assertEquals(1.75, audio.personVolume("bob"));
            assertEquals(1, audio.personVolume("newcomer"));
            audio.personVolume("alice", 9); assertEquals(2, audio.personVolume("alice"));
            audio.personVolume("alice", -1); assertEquals(0, audio.personVolume("alice"));
            audio.personVolume("alice", Double.NaN); assertEquals(1, audio.personVolume("alice"));
            assertEquals(1.75, audio.personVolume("bob"));
        }
    }

    @Test void pcmGainMutesScalesAndClipsWithoutWrapping() {
        byte[] input = { (byte) 0xe8, 3, 0x18, (byte) 0xfc, 0x20, 0x4e, (byte) 0xe0, (byte) 0xb1 };
        assertArrayEquals(new byte[8], NativeAudioSession.scalePcm16(input, 8, 0));
        assertArrayEquals(input, NativeAudioSession.scalePcm16(input, 8, 1));
        byte[] doubled = NativeAudioSession.scalePcm16(input, 8, 2);
        assertEquals(2000, sample(doubled, 0));
        assertEquals(-2000, sample(doubled, 2));
        assertEquals(Short.MAX_VALUE, sample(doubled, 4));
        assertEquals(Short.MIN_VALUE, sample(doubled, 6));
        assertEquals(500, sample(NativeAudioSession.scalePcm16(input, 8, .5), 0));
        assertEquals(1000, sample(input, 0));
    }
    private static short sample(byte[] bytes, int offset) {
        return (short) ((bytes[offset] & 255) | (bytes[offset + 1] << 8));
    }
}
