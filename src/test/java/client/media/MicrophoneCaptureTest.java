package client.media;

import client.recording.RecordingAudio;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class MicrophoneCaptureTest {
    @Test void sharedStereoKeepsBothChannelsWhenMicrophoneIsMuted() {
        var device = new SyntheticMicrophone();
        try (var mixer = new RecordingAudio(); var mic = device.session();
             var sender = mic.publisher(); var share = new NativeAudioSession(true, true, null, null);
             var screenAudio = share.publisher()) {
            sender.pauseInput();
            byte[] stereo = tone(48000, 2, 0);
            for (int i = 2; i < stereo.length; i += 4) {
                stereo[i] = 0;
                stereo[i + 1] = 0;
            }
            share.pushSystemAudio(stereo);
            assertArrayEquals(stereo, mixer.mix());
            assertArrayEquals(new byte[1920], mixer.mix());
            screenAudio.pauseInput();
            share.pushSystemAudio(stereo);
            assertArrayEquals(new byte[1920], mixer.mix());
        }
    }

    @Test void muteReleasesDeviceAndLateCallbacksCannotReachRecording() {
        var device = new SyntheticMicrophone();
        try (var mixer = new RecordingAudio(); var session = device.session();
             var sender = session.publisher()) {
            assertNull(device.live);
            sender.pauseInput();
            sender.resumeInput();
            var oldSink = device.live;
            assertNotNull(oldSink);
            assertEquals(1, device.starts);
            verifyAudio(device, mixer, 48000, 1);
            sender.pauseInput();
            assertNull(device.live);
            assertEquals(1, device.stops);
            sender.resumeInput();
            oldSink.onRecordedData(tone(48000, 1, 0), 480, 2, 1, 48000, 0, 0);
            assertArrayEquals(new byte[1920], mixer.mix());
            verifyAudio(device, mixer, 48000, 2);
            verifyAudio(device, mixer, 44100, 2);
            verifyAudio(device, mixer, 96000, 2);
            verifyAudio(device, mixer, 16000, 1);
        }
        assertEquals(2, device.stops);
        assertNull(device.live);
    }

    private static void verifyAudio(SyntheticMicrophone device, RecordingAudio mixer, int rate, int channels) {
        double peak = 0;
        for (int i = 0; i < 12; i++) {
            device.live.onRecordedData(tone(rate, channels, i), rate / 100, 2 * channels, channels, rate, 0, 0);
            peak = Math.max(peak, AudioDeviceTester.rms(mixer.mix(), 16));
        }
        assertTrue(peak > 0.01, "Silent mic at " + rate + " Hz, " + channels + " channels");
        assertArrayEquals(new byte[1920], mixer.mix(), "PCM must be offered only once");
    }

    private static byte[] tone(int rate, int channels, int tick) {
        byte[] pcm = new byte[rate / 100 * 2 * channels];
        for (int i = 0; i < pcm.length / 2; i++) {
            short value = (short)(12000 * Math.sin(2 * Math.PI * (330 + 30 * tick) * (i / channels) / rate));
            pcm[2 * i] = (byte)value;
            pcm[2 * i + 1] = (byte)(value >> 8);
        }
        return pcm;
    }
}
