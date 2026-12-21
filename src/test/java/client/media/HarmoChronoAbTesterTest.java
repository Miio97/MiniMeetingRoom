package client.media;

import client.UI.dialogs.HarmoChronoAbTestWindow;
import client.media.HarmoChronoAbTester.SpectrumAnalyzer0To8k;

import javafx.application.Platform;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.ToggleButton;
import javafx.stage.Stage;
import javafx.stage.Window;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.sound.sampled.AudioFileFormat;
import javax.sound.sampled.AudioFormat;
import javax.sound.sampled.AudioInputStream;
import javax.sound.sampled.AudioSystem;
import java.io.ByteArrayInputStream;
import java.nio.file.Path;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

class HarmoChronoAbTesterTest {

    @Test
    void silenceProducesZeroAcrossAll0To8kHzBinsAndBars() {
        var analyzer = new SpectrumAnalyzer0To8k();
        byte[] silentFrame = new byte[HarmoChronoAbTester.FRAME_BYTES];
        float[] dbBins = new float[HarmoChronoAbTester.BINS_0_TO_8K];
        float[] bars = new float[HarmoChronoAbTester.SPECTRUM_BARS];
        float[] wave = new float[HarmoChronoAbTester.WAVEFORM_SAMPLES];

        for (int i = 0; i < 6; i++) {
            analyzer.pushPcm16Normalized(silentFrame, dbBins, bars, wave);
        }
        assertEquals(342, HarmoChronoAbTester.BINS_0_TO_8K);
        for (float v : dbBins) assertEquals(0.0f, v, 1e-6f);
        for (float b : bars) assertEquals(0.0f, b, 1e-6f);
        for (float w : wave) assertEquals(0.0f, w, 1e-6f);
    }

    @Test
    void pcm16ToFftBinsAccuratelyLocalizesFrequenciesIn0To8kHzAndRejectsAbove8kHz() {
        // 1. Exact bin-centered tone at 7,875 Hz (bin 336: 336 * 48000 / 2048 = 7875.0 Hz)
        byte[] tone7875 = generatePcm16Samples(HarmoChronoAbTester.FFT_SIZE, 48_000, 7875.0, 1.0);
        float[] bins7875 = SpectrumAnalyzer0To8k.analyzeWindowPcm16Linear(tone7875);
        assertEquals(342, bins7875.length);
        assertEquals(336, argMax(bins7875), "7875 Hz must peak at bin 336");
        assertEquals(1.0f, bins7875[336], 0.015f, "Full-scale Hann-compensated peak must be ~1.0");
        assertEquals(1.0f, SpectrumAnalyzer0To8k.linearToNormalizedDb(bins7875[336]), 0.01f);

        // 2. 1,000 Hz tone (42.67 -> bin 43 = 1007.8 Hz) & 4,000 Hz tone (170.67 -> bin 171 = 4007.8 Hz)
        byte[] tone1k = generatePcm16Samples(HarmoChronoAbTester.FFT_SIZE, 48_000, 1000.0, 0.8);
        float[] bins1k = SpectrumAnalyzer0To8k.analyzeWindowPcm16Linear(tone1k);
        int peak1k = argMax(bins1k);
        assertTrue(Math.abs(peak1k - SpectrumAnalyzer0To8k.frequencyToBin(1000.0)) <= 1);
        assertTrue(bins1k[peak1k] > 0.65f && bins1k[peak1k] < 0.85f);
        // Far bins must have negligible leakage
        for (int k = 0; k < bins1k.length; k++) {
            if (Math.abs(k - peak1k) > 5) {
                assertTrue(bins1k[k] < 0.005f, "Unexpected spectral leakage at bin " + k);
            }
        }

        byte[] tone4k = generatePcm16Samples(HarmoChronoAbTester.FFT_SIZE, 48_000, 4000.0, 0.5);
        float[] bins4k = SpectrumAnalyzer0To8k.analyzeWindowPcm16Linear(tone4k);
        int peak4k = argMax(bins4k);
        assertTrue(Math.abs(peak4k - SpectrumAnalyzer0To8k.frequencyToBin(4000.0)) <= 1);
        assertTrue(bins4k[peak4k] > 0.40f && bins4k[peak4k] < 0.55f);

        // 3. Out-of-band 12,000 Hz tone (bin 512 > 341) must not appear in 0–8 kHz bins
        byte[] tone12k = generatePcm16Samples(HarmoChronoAbTester.FFT_SIZE, 48_000, 12000.0, 0.9);
        float[] bins12k = SpectrumAnalyzer0To8k.analyzeWindowPcm16Linear(tone12k);
        for (int k = 0; k < bins12k.length; k++) {
            assertTrue(
                    bins12k[k] < 0.002f,
                    "12 kHz out-of-band tone leaked into 0-8 kHz bin " + k + ": " + bins12k[k]);
        }
    }

    @Test
    void streaming10msHopAnalyzerPopulatesNormalizedBinsBarsAndWaveform() {
        var analyzer = new SpectrumAnalyzer0To8k();
        // Continuous 2,250 Hz sine wave (bin 96 = 2250.0 Hz) across 8 x 10 ms frames
        byte[] continuous = generatePcm16Samples(8 * HarmoChronoAbTester.HOP_SAMPLES, 48_000, 2250.0, 0.75);
        float[] dbBins = new float[HarmoChronoAbTester.BINS_0_TO_8K];
        float[] bars = new float[HarmoChronoAbTester.SPECTRUM_BARS];
        float[] wave = new float[HarmoChronoAbTester.WAVEFORM_SAMPLES];

        byte[] hop = new byte[HarmoChronoAbTester.FRAME_BYTES];
        for (int f = 0; f < 8; f++) {
            System.arraycopy(continuous, f * hop.length, hop, 0, hop.length);
            analyzer.pushPcm16Normalized(hop, dbBins, bars, wave);
        }

        assertEquals(96, argMax(dbBins), "Streaming 10 ms hops must preserve phase and peak at bin 96");
        assertTrue(dbBins[96] > 0.90f, "Expected high normalized dB at 2250 Hz peak");

        int expectedBar = ((96 - 1) * HarmoChronoAbTester.SPECTRUM_BARS) / (HarmoChronoAbTester.BINS_0_TO_8K - 1);
        int actualBar = argMax(bars);
        assertTrue(Math.abs(actualBar - expectedBar) <= 1, "Spectrum bar peak mismatch");

        float maxWave = 0.0f;
        for (float sample : wave) {
            assertTrue(Float.isFinite(sample) && sample >= -1.0f && sample <= 1.0f);
            maxWave = Math.max(maxWave, Math.abs(sample));
        }
        assertEquals(0.75f, maxWave, 0.02f);
    }

    @Test
    void decodesAndResamples16kHzStereoWavTo48kHzMonoFramesPreservingDualTones(@TempDir Path temp)
            throws Exception {
        int srcRate = 16_000;
        int durationSamples = srcRate; // 1.0 second -> 100 frames @ 10 ms
        byte[] stereo16k = new byte[durationSamples * 4];
        for (int i = 0; i < durationSamples; i++) {
            short left1k = (short) Math.round(20000 * Math.sin(2.0 * Math.PI * 1000.0 * i / srcRate));
            short right3k = (short) Math.round(20000 * Math.sin(2.0 * Math.PI * 3000.0 * i / srcRate));
            int off = i * 4;
            stereo16k[off] = (byte) left1k;
            stereo16k[off + 1] = (byte) (left1k >> 8);
            stereo16k[off + 2] = (byte) right3k;
            stereo16k[off + 3] = (byte) (right3k >> 8);
        }

        Path wavFile = temp.resolve("stereo16k.wav");
        AudioFormat fmt = new AudioFormat(srcRate, 16, 2, true, false);
        try (AudioInputStream ais =
                new AudioInputStream(new ByteArrayInputStream(stereo16k), fmt, durationSamples)) {
            AudioSystem.write(ais, AudioFileFormat.Type.WAVE, wavFile.toFile());
        }

        byte[][] frames48k = HarmoChronoAbTester.decodeWavTo48kMonoFrames(wavFile);
        assertEquals(100, frames48k.length);
        assertEquals(960, frames48k[0].length);

        var analyzer = new SpectrumAnalyzer0To8k();
        float[] linearBins = new float[HarmoChronoAbTester.BINS_0_TO_8K];
        for (int f = 0; f < 10; f++) {
            analyzer.pushPcm16Linear(frames48k[f], linearBins);
        }
        int bin1k = SpectrumAnalyzer0To8k.frequencyToBin(1000.0);
        int bin3k = SpectrumAnalyzer0To8k.frequencyToBin(3000.0);
        assertTrue(linearBins[bin1k] > 0.20f, "1 kHz tone missing after 16k->48k stereo resample");
        assertTrue(linearBins[bin3k] > 0.20f, "3 kHz tone missing after 16k->48k stereo resample");
    }

    @Test
    void abTestWindowRendersCardsHotTogglesModesAndDisposesCleanly() throws Exception {
        support.FxTestSupport.start();
        Stage[] openedStage = new Stage[1];
        try {
            fx(
                    () -> {
                        HarmoChronoAbTestWindow.open(null, null, () -> null, () -> null);
                        Stage found =
                                Window.getWindows().stream()
                                        .filter(
                                                w ->
                                                        w instanceof Stage s
                                                                && s.isShowing()
                                                                && s.getScene() != null
                                                                && s.getScene()
                                                                                .getRoot()
                                                                                .lookup(
                                                                                        "#harmochrono-ab-test-root")
                                                                        != null)
                                        .map(w -> (Stage) w)
                                        .findFirst()
                                        .orElseThrow();
                        openedStage[0] = found;
                        Node root = found.getScene().getRoot();

                        Button toggle = (Button) root.lookup("#ab-harmochrono-toggle");
                        Label mode = (Label) root.lookup("#ab-active-mode");
                        Label latency = (Label) root.lookup("#ab-live-latency");
                        @SuppressWarnings("unchecked")
                        javafx.scene.control.ComboBox<HarmoChronoAbTester.SamplePreset> presets =
                                (javafx.scene.control.ComboBox<HarmoChronoAbTester.SamplePreset>)
                                        root.lookup("#ab-preset-selector");
                        assertNotNull(toggle);
                        assertNotNull(presets);
                        assertEquals(11, presets.getItems().size());
                        assertEquals(
                                HarmoChronoAbTester.SamplePreset.VI_CAFE_REAL, presets.getValue());
                        assertEquals("BYPASS (RAW)", mode.getText());
                        assertEquals("0.00 ms (OFF)", latency.getText());

                        // Keep default Vietnamese noisy-cafe preset active for live A/B test

                        // Switch OFF baseline to WEBRTC DEFAULT
                        ((ToggleButton) root.lookup("#ab-baseline-webrtc")).fire();
                        assertEquals("WEBRTC DEFAULT", mode.getText());
                    });

            // Let live OFF baseline stream for ~650 ms (while ONNX pre-warms)
            Thread.sleep(650);

            fx(
                    () -> {
                        Node root = openedStage[0].getScene().getRoot();
                        Button toggle = (Button) root.lookup("#ab-harmochrono-toggle");
                        Label mode = (Label) root.lookup("#ab-active-mode");

                        // Hot-toggle HARMOCHRONO -> ON
                        toggle.fire();
                        assertTrue(toggle.getText().contains("HARMOCHRONO: ON"));
                        assertEquals("ISOLATED VOICE", mode.getText());
                    });

            // Let HarmoChrono ON stream for ~750 ms so denoised columns scroll into spectrogram
            Thread.sleep(750);

            fx(
                    () -> {
                        Node root = openedStage[0].getScene().getRoot();
                        root.applyCss();
                        if (root instanceof javafx.scene.Parent p) p.layout();
                        support.FxTestSupport.snapshot(root, "target/harmochrono-ab-live.png");

                        // Switch source to Mic Loopback -> headphone advisory banner appears
                        ToggleButton micBtn = (ToggleButton) root.lookup("#ab-source-mic");
                        micBtn.fire();
                        assertTrue(root.lookup(".ab-headphone-banner").isVisible());

                        // Verify ALL sections (including bottom history bar) fit inside Scene without clipping
                        root.applyCss();
                        if (root instanceof javafx.scene.layout.VBox vbox) {
                            vbox.layout();
                            Node bottomCard = vbox.getChildren().getLast();
                            double bottomMaxY = bottomCard.getBoundsInParent().getMaxY();
                            assertTrue(
                                    bottomMaxY <= openedStage[0].getScene().getHeight() + 0.5,
                                    "Bottom history card clipped ("
                                            + bottomMaxY
                                            + " > "
                                            + openedStage[0].getScene().getHeight()
                                            + ")");
                        }
                        support.FxTestSupport.snapshot(root, "target/harmochrono-ab-mic-layout.png");
                    });
        } finally {
            fx(
                    () -> {
                        if (openedStage[0] != null) {
                            openedStage[0].close();
                        }
                    });
        }
    }

    private static void fx(Runnable action) throws Exception {
        FutureTask<Void> task = new FutureTask<>(action, null);
        Platform.runLater(task);
        task.get(15, TimeUnit.SECONDS);
    }

    private static int argMax(float[] values) {
        int best = 0;
        for (int i = 1; i < values.length; i++) {
            if (values[i] > values[best]) best = i;
        }
        return best;
    }

    private static byte[] generatePcm16Samples(
            int sampleCount, int sampleRate, double frequencyHz, double amplitude) {
        byte[] pcm = new byte[sampleCount * 2];
        for (int i = 0; i < sampleCount; i++) {
            double v = amplitude * Math.sin(2.0 * Math.PI * frequencyHz * i / sampleRate);
            int s =
                    (int)
                            Math.max(
                                    Short.MIN_VALUE,
                                    Math.min(Short.MAX_VALUE, Math.round(v * 32767.0)));
            pcm[2 * i] = (byte) s;
            pcm[2 * i + 1] = (byte) (s >> 8);
        }
        return pcm;
    }
}
