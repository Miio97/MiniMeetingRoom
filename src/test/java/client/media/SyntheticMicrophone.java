package client.media;

import dev.onvoid.webrtc.media.audio.AudioRecorder;
import dev.onvoid.webrtc.media.audio.AudioSink;

/** Replaces only the hardware endpoint. Native processing and WebRTC are real. */
public final class SyntheticMicrophone extends AudioRecorder {
    private AudioSink sink;
    volatile AudioSink live;
    int starts, stops;

    public NativeAudioSession session() {
        return new NativeAudioSession(false, true, null, null, this);
    }

    @Override public void setAudioSink(AudioSink sink) { this.sink = sink; }
    @Override public void start() { live = sink; starts++; }
    @Override public void stop() { live = null; stops++; }

    public void emit(byte[] pcm) {
        AudioSink current = live;
        if (current != null) current.onRecordedData(pcm, 480, 2, 1, 48000, 0, 0);
    }
}
