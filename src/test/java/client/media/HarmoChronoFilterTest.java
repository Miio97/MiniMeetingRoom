package client.media;

import client.recording.RecordingAudio;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Random;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class HarmoChronoFilterTest {

    @Test
    void stftAndExactColaInverseEnvelopeReconstructSignalAccurately() {
        var fft = new HarmoChronoFilter.RealFft2048();
        float[] hann = HarmoChronoFilter.buildPeriodicHann();
        float[] invEnv = HarmoChronoFilter.buildInverseEnvelope(hann);

        float[] testWindow = new float[HarmoChronoFilter.N_FFT];
        Random rng = new Random(42L);
        for (int i = 0; i < testWindow.length; i++) {
            testWindow[i] = (rng.nextFloat() * 2.0f - 1.0f) * 0.8f;
        }
        float[] spec = new float[HarmoChronoFilter.N_BINS * 2];
        float[] roundTrip = new float[HarmoChronoFilter.N_FFT];
        fft.rfft(testWindow, spec);
        fft.irfft(spec, roundTrip);
        for (int i = 0; i < testWindow.length; i++) {
            assertEquals(testWindow[i], roundTrip[i], 1e-5f, "FFT roundtrip mismatch at " + i);
        }

        // Verify streaming causal STFT -> iSTFT + OLA * invEnv exact unity reconstruction
        float[] cHist = new float[HarmoChronoFilter.PAD_LEFT];
        float[] ola = new float[HarmoChronoFilter.N_FFT];
        float[] winBuf = new float[HarmoChronoFilter.N_FFT];
        int totalFrames = 20;
        float[][] inputs = new float[totalFrames][HarmoChronoFilter.HOP_SAMPLES];
        float[][] outputs = new float[totalFrames][HarmoChronoFilter.HOP_SAMPLES];
        for (int f = 0; f < totalFrames; f++) {
            for (int i = 0; i < HarmoChronoFilter.HOP_SAMPLES; i++) {
                int sampleIdx = f * HarmoChronoFilter.HOP_SAMPLES + i;
                inputs[f][i] = (float) (0.6 * Math.sin(2.0 * Math.PI * 440.0 * sampleIdx / 48000.0));
            }
            System.arraycopy(cHist, 0, winBuf, 0, HarmoChronoFilter.PAD_LEFT);
            System.arraycopy(
                    inputs[f], 0, winBuf, HarmoChronoFilter.PAD_LEFT, HarmoChronoFilter.HOP_SAMPLES);
            System.arraycopy(
                    winBuf, HarmoChronoFilter.HOP_SAMPLES, cHist, 0, HarmoChronoFilter.PAD_LEFT);
            for (int i = 0; i < HarmoChronoFilter.N_FFT; i++) winBuf[i] *= hann[i];
            fft.rfft(winBuf, spec);
            fft.irfft(spec, roundTrip);
            for (int i = 0; i < HarmoChronoFilter.N_FFT; i++) ola[i] += roundTrip[i] * hann[i];
            for (int i = 0; i < HarmoChronoFilter.HOP_SAMPLES; i++) {
                outputs[f][i] = ola[i] * invEnv[i];
            }
            System.arraycopy(
                    ola, HarmoChronoFilter.HOP_SAMPLES, ola, 0, HarmoChronoFilter.PAD_LEFT);
            Arrays.fill(ola, HarmoChronoFilter.PAD_LEFT, HarmoChronoFilter.N_FFT, 0.0f);
        }

        // Check steady-state delayed samples match original input with PAD_LEFT = 1568 delay
        for (int t = 3000; t < totalFrames * HarmoChronoFilter.HOP_SAMPLES; t++) {
            int srcIdx = t - HarmoChronoFilter.PAD_LEFT;
            float expected =
                    inputs[srcIdx / HarmoChronoFilter.HOP_SAMPLES][
                            srcIdx % HarmoChronoFilter.HOP_SAMPLES];
            float actual =
                    outputs[t / HarmoChronoFilter.HOP_SAMPLES][t % HarmoChronoFilter.HOP_SAMPLES];
            assertEquals(expected, actual, 1e-5f, "COLA mismatch at sample " + t);
        }
    }

    @Test
    void loadsBaseInt8ModelStreams120FramesWithoutStateLeakAndBenchmarksLatency() throws Exception {
        Path modelPath = HarmoChronoFilter.ensureModel();
        assertNotNull(modelPath);
        assertEquals(HarmoChronoFilter.EXPECTED_MODEL_BYTES, java.nio.file.Files.size(modelPath));

        final int warmupFrames = 20;
        final int benchmarkFrames = 120; // 1.2 seconds (> 100 frames required)
        byte[][] inputFrames = new byte[benchmarkFrames][HarmoChronoFilter.FRAME_BYTES];
        Random noiseRng = new Random(12345L);
        for (int f = 0; f < benchmarkFrames; f++) {
            inputFrames[f] = voicedWithNoiseFrame(f, noiseRng);
        }

        try (HarmoChronoFilter filter = new HarmoChronoFilter(modelPath)) {
            assertEquals(2528, filter.algorithmicDelaySamples());

            // 1. Warmup JIT & ONNX Runtime thread pool
            byte[] warmOut = new byte[HarmoChronoFilter.FRAME_BYTES];
            for (int i = 0; i < warmupFrames; i++) {
                filter.processFrame(inputFrames[i % benchmarkFrames], warmOut);
                assertEquals(HarmoChronoFilter.FRAME_BYTES, warmOut.length);
            }

            // 2. Verify reset() clears all recurrent SSM / Conv / KV-cache / STFT states (no state leak)
            filter.reset();
            byte[] firstRunFrame10 = new byte[HarmoChronoFilter.FRAME_BYTES];
            for (int i = 0; i <= 10; i++) {
                filter.processFrame(inputFrames[i], firstRunFrame10);
            }

            filter.reset();
            byte[] secondRunFrame10 = new byte[HarmoChronoFilter.FRAME_BYTES];
            for (int i = 0; i <= 10; i++) {
                filter.processFrame(inputFrames[i], secondRunFrame10);
            }
            assertArrayEquals(
                    firstRunFrame10,
                    secondRunFrame10,
                    "Filter state leaked across reset(): identical inputs produced different outputs");

            // 3. Stream 120 continuous 10 ms frames (1.2 s @ 48 kHz mono), measure avg & p95
            filter.reset();
            long[] durationsNanos = new long[benchmarkFrames];
            double maxRms = 0.0;
            for (int f = 0; f < benchmarkFrames; f++) {
                byte[] out = new byte[HarmoChronoFilter.FRAME_BYTES];
                long t0 = System.nanoTime();
                filter.processFrame(inputFrames[f], out);
                durationsNanos[f] = System.nanoTime() - t0;

                assertEquals(HarmoChronoFilter.FRAME_BYTES, out.length);
                maxRms = Math.max(maxRms, AudioDeviceTester.rms(out, 16));
            }

            assertTrue(maxRms > 0.01, "Expected non-silent isolated speech output, got RMS=" + maxRms);

            long[] sorted = durationsNanos.clone();
            Arrays.sort(sorted);
            double avgMs = Arrays.stream(durationsNanos).average().orElse(0.0) / 1_000_000.0;
            double p50Ms = sorted[benchmarkFrames / 2] / 1_000_000.0;
            int p95Idx = Math.min(benchmarkFrames - 1, (int) Math.ceil(benchmarkFrames * 0.95) - 1);
            double p95Ms = sorted[p95Idx] / 1_000_000.0;

            System.out.printf(
                    "[HarmoChrono Benchmark] frames=%d avg=%.3f ms p50=%.3f ms p95=%.3f ms%n",
                    benchmarkFrames, avgMs, p50Ms, p95Ms);

            assertTrue(
                    avgMs < 20.0,
                    "Unexpectedly slow HarmoChrono processing time on CPU: " + avgMs + " ms");
        }
    }

    @Test
    void modelErrorFallsBackToWebRtcAndContinuesPushingValidAudioToNativeAudioSession() {
        var device = new SyntheticMicrophone();
        AtomicInteger calls = new AtomicInteger();
        MicrophoneCapture.AiFilterFactory failingFactory =
                () ->
                        new MicrophoneCapture.AiFilter() {
                            @Override
                            public void processFrame(byte[] pcmIn, byte[] pcmOut) throws Exception {
                                if (calls.incrementAndGet() >= 2) {
                                    throw new IOException("Simulated ONNX runtime failure");
                                }
                                System.arraycopy(pcmIn, 0, pcmOut, 0, pcmIn.length);
                            }

                            @Override
                            public void close() {}
                        };

        try (var mixer = new RecordingAudio();
                var session =
                        new NativeAudioSession(
                                false,
                                true,
                                null,
                                null,
                                device,
                                failingFactory,
                                9.5,
                                5,
                                80L,
                                8);
                var publisher = session.publisher()) {
            session.aiNoiseSuppression(true);
            publisher.pauseInput();
            publisher.resumeInput();

            double peak = 0.0;
            for (int i = 0; i < 20; i++) {
                device.emit(sineToneFrame(i));
                sleepQuietly(8);
                peak = Math.max(peak, AudioDeviceTester.rms(mixer.mix(), 16));
            }
            assertTrue(session.aiFallbackActive(), "Expected fallback to trip after model failure");
            assertTrue(peak > 0.02, "Microphone became silent after model error fallback");

            // Confirm subsequent frames after fallback remain healthy and synchronous
            double postFallbackPeak = 0.0;
            for (int i = 20; i < 30; i++) {
                device.emit(sineToneFrame(i));
                postFallbackPeak = Math.max(postFallbackPeak, AudioDeviceTester.rms(mixer.mix(), 16));
            }
            assertTrue(
                    postFallbackPeak > 0.02,
                    "Post-fallback frames must continue pushing valid audio to NativeAudioSession");
        }
    }

    @Test
    void modelTimeoutDoesNotBlockCallbackAndFallsBackWithoutDroppingAudio() throws Exception {
        var device = new SyntheticMicrophone();
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch releaseWorker = new CountDownLatch(1);

        MicrophoneCapture.AiFilterFactory hangingFactory =
                () ->
                        new MicrophoneCapture.AiFilter() {
                            @Override
                            public void processFrame(byte[] pcmIn, byte[] pcmOut) throws Exception {
                                entered.countDown();
                                releaseWorker.await(2, TimeUnit.SECONDS);
                                System.arraycopy(pcmIn, 0, pcmOut, 0, pcmIn.length);
                            }

                            @Override
                            public void close() {
                                releaseWorker.countDown();
                            }
                        };

        try (var mixer = new RecordingAudio();
                var session =
                        new NativeAudioSession(
                                false,
                                true,
                                null,
                                null,
                                device,
                                hangingFactory,
                                9.5,
                                5,
                                25L,
                                4);
                var publisher = session.publisher()) {
            session.aiNoiseSuppression(true);
            publisher.pauseInput();
            publisher.resumeInput();

            // Wait briefly for background worker to mark ready, then feed first frame so worker hangs
            for (int i = 0; i < 10 && entered.getCount() > 0; i++) {
                device.emit(sineToneFrame(i));
                mixer.mix();
                sleepQuietly(10);
            }
            assertTrue(entered.await(1, TimeUnit.SECONDS), "Worker should enter processFrame");

            // Wait past the 25 ms hard timeout so the next callback detects the hung model
            sleepQuietly(40);

            long callbackStart = System.nanoTime();
            double peak = 0.0;
            for (int i = 10; i < 22; i++) {
                device.emit(sineToneFrame(i));
                peak = Math.max(peak, AudioDeviceTester.rms(mixer.mix(), 16));
            }
            long callbackElapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - callbackStart);

            assertTrue(
                    callbackElapsedMs < 200,
                    "onRecordedData must not block on hung ONNX worker (took "
                            + callbackElapsedMs
                            + " ms)");
            assertTrue(session.aiFallbackActive(), "Expected hard timeout to trip fallback");
            assertTrue(
                    peak > 0.02,
                    "Microphone audio must still reach NativeAudioSession.push(...) on timeout");
        } finally {
            releaseWorker.countDown();
        }
    }

    @Test
    void preferenceStoreDefaultsToOffAndPersistsHotToggle(@TempDir Path temp) throws IOException {
        MicrophoneConsentStore store = new MicrophoneConsentStore(temp.resolve("mic.properties"));
        assertFalse(store.read().aiNoiseSuppression(), "AI noise suppression must default to false");

        store.access(true);
        store.aiNoiseSuppression(true);
        var loaded = store.read();
        assertEquals(MicrophoneConsentStore.Access.ALLOWED, loaded.access());
        assertTrue(loaded.aiNoiseSuppression());

        store.device("mic-1");
        assertTrue(store.read().aiNoiseSuppression(), "Changing device must preserve AI preference");

        store.aiNoiseSuppression(false);
        assertFalse(store.read().aiNoiseSuppression());
    }

    @Test
    void sustainedCpuOverloadTripsFallbackAndHotToggleRecoversWithoutRestartingSession() {
        var device = new SyntheticMicrophone();
        var artificialDelayMs = new AtomicInteger(15);
        MicrophoneCapture.AiFilterFactory slowThenFastFactory =
                () ->
                        new MicrophoneCapture.AiFilter() {
                            @Override
                            public void processFrame(byte[] pcmIn, byte[] pcmOut) {
                                int delay = artificialDelayMs.get();
                                if (delay > 0) sleepQuietly(delay);
                                System.arraycopy(pcmIn, 0, pcmOut, 0, pcmIn.length);
                            }

                            @Override
                            public void close() {}
                        };

        try (var mixer = new RecordingAudio();
                var session =
                        new NativeAudioSession(
                                false,
                                true,
                                null,
                                null,
                                device,
                                slowThenFastFactory,
                                9.0,
                                4,
                                200L,
                                16);
                var publisher = session.publisher()) {
            session.aiNoiseSuppression(true);
            publisher.pauseInput();
            publisher.resumeInput();

            double peak = 0.0;
            // 6 warmup frames + 4 consecutive > 9.0 ms frames -> fallback trips cleanly
            for (int i = 0; i < 16; i++) {
                device.emit(sineToneFrame(i));
                sleepQuietly(18);
                peak = Math.max(peak, AudioDeviceTester.rms(mixer.mix(), 16));
            }
            assertTrue(session.aiFallbackActive(), "Expected sustained > 9 ms overload to fallback");
            assertTrue(peak > 0.02, "Audio must remain non-silent during CPU overload fallback");

            // Hot-toggle OFF -> ON once CPU load subsides
            artificialDelayMs.set(1);
            session.aiNoiseSuppression(false);
            session.aiNoiseSuppression(true);
            assertFalse(session.aiFallbackActive(), "Hot-toggle should reset fallback latch");

            double recoveredPeak = 0.0;
            for (int i = 16; i < 28; i++) {
                device.emit(sineToneFrame(i));
                sleepQuietly(8);
                recoveredPeak = Math.max(recoveredPeak, AudioDeviceTester.rms(mixer.mix(), 16));
            }
            assertFalse(session.aiFallbackActive(), "Fast inference should stay active without fallback");
            assertTrue(recoveredPeak > 0.02, "Audio must remain healthy after hot-toggle recovery");
        }
    }

    @Test
    void audioControllerHotTogglesAiNoiseSuppressionAndPersistsPreference(@TempDir Path temp)
            throws Exception {
        support.FxTestSupport.start();
        MicrophoneConsentStore store = new MicrophoneConsentStore(temp.resolve("audio.properties"));
        try (AudioCallController controller =
                new AudioCallController(
                        (type, body, id) ->
                                java.util.concurrent.CompletableFuture.failedFuture(
                                        new AssertionError("No signaling expected")),
                        () -> null,
                        () -> "self",
                        true,
                        store)) {
            assertFalse(controller.choice().get(5, TimeUnit.SECONDS).aiNoiseSuppression());
            assertFalse(
                    java.util.concurrent.CompletableFuture.supplyAsync(
                                    () -> controller.aiNoiseSuppressionProperty().get(),
                                    javafx.application.Platform::runLater)
                            .get(5, TimeUnit.SECONDS));

            controller.aiNoiseSuppression(true).get(5, TimeUnit.SECONDS);
            assertTrue(
                    java.util.concurrent.CompletableFuture.supplyAsync(
                                    () -> controller.aiNoiseSuppressionProperty().get(),
                                    javafx.application.Platform::runLater)
                            .get(5, TimeUnit.SECONDS));
            assertTrue(store.read().aiNoiseSuppression());

            controller.aiNoiseSuppression(false).get(5, TimeUnit.SECONDS);
            assertFalse(
                    java.util.concurrent.CompletableFuture.supplyAsync(
                                    () -> controller.aiNoiseSuppressionProperty().get(),
                                    javafx.application.Platform::runLater)
                            .get(5, TimeUnit.SECONDS));
            assertFalse(store.read().aiNoiseSuppression());
        }
    }

    private static byte[] sineToneFrame(int tick) {
        byte[] pcm = new byte[HarmoChronoFilter.FRAME_BYTES];
        double freq = 360.0 + (tick % 5) * 20.0;
        for (int i = 0; i < HarmoChronoFilter.HOP_SAMPLES; i++) {
            long sampleIndex = (long) tick * HarmoChronoFilter.HOP_SAMPLES + i;
            short value = (short) (12000.0 * Math.sin(2.0 * Math.PI * freq * sampleIndex / 48000.0));
            pcm[2 * i] = (byte) value;
            pcm[2 * i + 1] = (byte) (value >> 8);
        }
        return pcm;
    }

    private static byte[] voicedWithNoiseFrame(int frameIndex, Random rng) {
        byte[] pcm = new byte[HarmoChronoFilter.FRAME_BYTES];
        for (int i = 0; i < HarmoChronoFilter.HOP_SAMPLES; i++) {
            long t = (long) frameIndex * HarmoChronoFilter.HOP_SAMPLES + i;
            double voice =
                    0.35 * Math.sin(2.0 * Math.PI * 180.0 * t / 48000.0)
                            + 0.20 * Math.sin(2.0 * Math.PI * 360.0 * t / 48000.0)
                            + 0.10 * Math.sin(2.0 * Math.PI * 720.0 * t / 48000.0);
            double noise = (rng.nextDouble() * 2.0 - 1.0) * 0.05;
            int val =
                    (int)
                            Math.max(
                                    Short.MIN_VALUE,
                                    Math.min(Short.MAX_VALUE, Math.round((voice + noise) * 32767.0)));
            pcm[2 * i] = (byte) val;
            pcm[2 * i + 1] = (byte) (val >> 8);
        }
        return pcm;
    }

    private static void sleepQuietly(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
