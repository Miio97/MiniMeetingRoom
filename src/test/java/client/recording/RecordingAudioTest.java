package client.recording;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class RecordingAudioTest {
    @Test void mixesMonoAndStereoWithGainClippingAndSilence() {
        try (var mixer = new RecordingAudio()) {
            byte[] pcm = new byte[960];
            for (int i = 0; i < pcm.length; i += 2) { pcm[i] = 0x10; pcm[i+1] = 0x27; }
            RecordingAudio.offer("one", pcm, 16, 48000, 1, 480, 1);
            RecordingAudio.offer("two", pcm, 16, 48000, 1, 480, 2);
            var result = mixer.mix();
            assertEquals(30000, (short)((result[0]&255) | result[1]<<8));
            assertEquals(result[0], result[2]);
            assertArrayEquals(new byte[1920], mixer.mix());
            for (int n = 0; n < 4; n++) RecordingAudio.offer(n, pcm, 16, 48000, 1, 480, 1);
            var clipped=mixer.mix(); assertEquals(Short.MAX_VALUE, (short)((clipped[0]&255) | clipped[1]<<8));
        }
    }
}
