package client.media;

import dev.onvoid.webrtc.media.audio.*;
import java.util.function.Consumer;

/** One microphone per publisher. The output is 10 ms of mono PCM16 at 48 kHz. */
final class MicrophoneCapture {
    private final AudioRecorder device;
    private final Consumer<byte[]> output;
    private CaptureSink active;

    MicrophoneCapture(AudioRecorder device, Consumer<byte[]> output) {
        this.device = device;
        this.output = output;
    }

    synchronized void start() {
        if (active != null) return;
        active = new CaptureSink(output);
        try {
            device.setAudioSink(active);
            device.start();
        } catch (RuntimeException | Error failure) {
            try { stop(); } catch (RuntimeException cleanup) { failure.addSuppressed(cleanup); }
            throw failure;
        }
    }

    synchronized void stop() {
        if (active == null) return;
        // Fence late callbacks before stopping the device. Its stop may join the callback thread.
        active.close();
        active = null;
        device.stop();
    }

    private static final class CaptureSink implements AudioSink {
        private static final AudioProcessingStreamConfig MONO = new AudioProcessingStreamConfig(48000, 1);
        private final Consumer<byte[]> output;
        private final AudioProcessing processor = new AudioProcessing();
        private final byte[] converted = new byte[960];
        private final byte[] filtered = new byte[960];
        private AudioConverter converter;
        private int inputRate, inputChannels;
        private boolean closed;

        CaptureSink(Consumer<byte[]> output) {
            this.output = output;
            var config = new AudioProcessingConfig();
            config.highPassFilter.enabled = true;
            config.noiseSuppression.enabled = true;
            config.echoCanceller.enabled = false;
            config.gainController.enabled = false;
            config.gainControllerDigital.enabled = false;
            processor.applyConfig(config);
        }

        @Override
        public synchronized void onRecordedData(byte[] data, int frames, int bytesPerFrame,
                                                int channels, int rate, int delay, int drift) {
            if (closed || data == null || channels < 1 || channels > 2 || rate < 8000
                    || rate > 192000 || frames != rate / 100 || data.length < frames * channels * 2
                    || (bytesPerFrame != 2 && bytesPerFrame != channels * 2)) return;
            if (inputRate != rate || inputChannels != channels) {
                if (converter != null) converter.dispose();
                converter = null;
                if (rate != MONO.sampleRate || channels != MONO.channels)
                    converter = new AudioConverter(rate, channels, MONO.sampleRate, MONO.channels);
                inputRate = rate;
                inputChannels = channels;
            }
            if (converter != null) {
                converter.convert(data, converted);
                data = converted;
            }
            // A filter error must not turn a healthy microphone into silence.
            output.accept(processor.processStream(data, MONO, MONO, filtered) == 0 ? filtered : data);
        }

        synchronized void close() {
            closed = true;
            if (converter != null) converter.dispose();
            processor.dispose();
        }
    }
}
