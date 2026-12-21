package client.media;

import dev.onvoid.webrtc.media.MediaDevices;
import dev.onvoid.webrtc.media.audio.*;

import javax.sound.sampled.AudioFileFormat;
import javax.sound.sampled.AudioFormat;
import javax.sound.sampled.AudioInputStream;
import javax.sound.sampled.AudioSystem;
import javax.sound.sampled.UnsupportedAudioFileException;
import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Random;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Local real-time A/B audio engine for HarmoChrono noise-suppression inspection.
 *
 * <p>Supports looping 48 kHz WAV playback and live microphone loopback. All ONNX inference, WebRTC
 * baseline filtering, and 0–8 kHz 2048-point FFT extraction execute on a dedicated background DSP
 * thread; the JavaFX UI polls immutable snapshots at 60 FPS without blocking audio I/O.
 */
public final class HarmoChronoAbTester implements AutoCloseable {
    private static final Logger LOG = Logger.getLogger(HarmoChronoAbTester.class.getName());

    public static final int SAMPLE_RATE = 48_000;
    public static final int HOP_SAMPLES = 480;
    public static final int FRAME_BYTES = HOP_SAMPLES * 2;
    public static final int FFT_SIZE = 2048;
    public static final int MAX_SPECTROGRAM_HZ = 8_000;
    /** Number of 2048-point FFT bins spanning 0 Hz .. 8,000 Hz at 48 kHz (bins 0..341). */
    public static final int BINS_0_TO_8K = (MAX_SPECTROGRAM_HZ * FFT_SIZE) / SAMPLE_RATE + 1; // 342
    public static final int SPECTRUM_BARS = 48;
    public static final int WAVEFORM_SAMPLES = 960; // 20 ms oscilloscope window

    private static final int COLUMN_RING_CAPACITY = 64;
    private static final int MAX_WAV_FRAMES = 30_000; // 5 minutes @ 10 ms/frame
    private static final double OVERLOAD_BUDGET_MS = 14.5;
    private static final int CONSECUTIVE_OVERLOAD_LIMIT = 25;
    private static final int WARMUP_FRAMES = 20;

    public enum SourceMode {
        WAV_FILE,
        MIC_LOOPBACK
    }

    public enum OffBaseline {
        BYPASS_RAW,
        WEBRTC_DEFAULT
    }

    public enum ActiveMode {
        BYPASS_RAW("BYPASS (RAW)"),
        WEBRTC_DEFAULT("WEBRTC DEFAULT"),
        ISOLATED_VOICE("ISOLATED VOICE");

        private final String label;

        ActiveMode(String label) {
            this.label = label;
        }

        public String label() {
            return label;
        }
    }

    /** Official real-world noisy speech benchmark clips & Vietnamese noisy-cafe mixes (48 kHz WAV). */
    public enum SamplePreset {
        VI_CAFE_REAL("00_vi_cafe_real", "Tiếng Việt · Giọng thật trong quán cafe rất ồn (10s)"),
        VI_CAFE_MEETING("00_vi_cafe_meeting", "Tiếng Việt · Họp online giữa quán cafe rất ồn (16s)"),
        DOG_BARKING("04_dog_barking", "L2 · Giọng nói + Chó sủa lớn (10s)"),
        BABY_CRYING("03_baby_crying", "L2 · Giọng nói + Em bé khóc phía sau (10s)"),
        SPEAKERPHONE_CHATTER("06_speakerphone_48k", "L3 · Loa ngoài + Đám đông ồn ào (10s)"),
        EXTREME_SIREN("08_extreme_siren_babble", "L4 · Còi hú cứu thương + Đám đông (10s)"),
        HEADSET_CALL("05_headset_48k", "L2 · Gọi tai nghe trong tiếng ồn lớn (10s)"),
        MIC_BREATHING("02_mic_breathing", "L2 · Tiếng thở mạnh & nhiễu sát mic (10s)"),
        DOOR_ROOM("01_door_room", "L1 · Tiếng ồn phòng & đóng cửa (10s)"),
        BABBLE_3TALKER("07_babble_3talker", "L3 · 3 người nói đè nhau +2 dB (2.1s)"),
        SYNTHETIC_DEMO(null, "Mẫu tổng hợp offline (Hài âm + Nhiễu trắng)");

        private final String slug;
        private final String displayName;

        SamplePreset(String slug, String displayName) {
            this.slug = slug;
            this.displayName = displayName;
        }

        public String slug() {
            return slug;
        }

        public String displayName() {
            return displayName;
        }

        @Override
        public String toString() {
            return displayName;
        }
    }

    public record SpectrogramColumn(
            long sequence,
            float[] bins0To8k,
            boolean harmoChronoEffective,
            ActiveMode mode,
            double progress) {}

    public record Snapshot(
            long sequence,
            boolean running,
            SourceMode sourceMode,
            boolean harmoChronoRequested,
            boolean harmoChronoEffective,
            boolean modelLoading,
            boolean fallbackActive,
            String fallbackReason,
            ActiveMode activeMode,
            double latencyEmaMs,
            double progress,
            int currentFrame,
            int totalFrames,
            float[] spectrumBars,
            float[] waveform,
            String errorMessage) {
        static Snapshot idle(boolean requested, OffBaseline baseline, SourceMode sourceMode) {
            ActiveMode mode =
                    requested
                            ? ActiveMode.ISOLATED_VOICE
                            : (baseline == OffBaseline.WEBRTC_DEFAULT
                                    ? ActiveMode.WEBRTC_DEFAULT
                                    : ActiveMode.BYPASS_RAW);
            return new Snapshot(
                    0L,
                    false,
                    sourceMode,
                    requested,
                    false,
                    false,
                    false,
                    "",
                    mode,
                    0.0,
                    0.0,
                    0,
                    0,
                    new float[SPECTRUM_BARS],
                    new float[WAVEFORM_SAMPLES],
                    "");
        }
    }

    /**
     * Stateful 2048-point Hann-windowed real FFT analyzer extracting 0–8 kHz magnitudes (342 bins),
     * 48 spectrum analyzer bars, and a 960-sample rolling waveform from 10 ms 48 kHz mono PCM16 frames.
     */
    public static final class SpectrumAnalyzer0To8k {
        private static final float[] HANN = HarmoChronoFilter.buildPeriodicHann();
        // Per-bin 2048-FFT display dynamic range [-88 dBFS .. -3 dBFS] accounts for 1024-bin
        // broadband processing gain so -55 dBFS/bin noise floors are clearly visible when OFF.
        private static final double DB_FLOOR = -88.0;
        private static final double DB_CEIL = -3.0;
        private static final double DB_SPAN = DB_CEIL - DB_FLOOR;

        private final HarmoChronoFilter.RealFft2048 fft = new HarmoChronoFilter.RealFft2048();
        private final float[] history = new float[FFT_SIZE];
        private final float[] windowed = new float[FFT_SIZE];
        private final float[] specRi = new float[(FFT_SIZE / 2 + 1) * 2];
        private final float[] waveform = new float[WAVEFORM_SAMPLES];

        public void reset() {
            Arrays.fill(history, 0.0f);
            Arrays.fill(waveform, 0.0f);
        }

        /**
         * Push one 960-byte (480-sample) signed 16-bit little-endian 48 kHz mono frame and output
         * single-sided Hann-compensated linear amplitudes for bins 0..341 (0–8 kHz).
         *
         * <p>A full-scale 0 dBFS sine wave aligned to bin {@code k} yields amplitude {@code ~1.0f}.
         */
        public void pushPcm16Linear(byte[] pcm960, float[] linearBinsOut) {
            if (pcm960 == null || pcm960.length < FRAME_BYTES) {
                throw new IllegalArgumentException("Expected 960-byte PCM16 mono frame");
            }
            if (linearBinsOut == null || linearBinsOut.length < BINS_0_TO_8K) {
                throw new IllegalArgumentException(
                        "Expected output array of at least " + BINS_0_TO_8K + " bins");
            }

            int keep = FFT_SIZE - HOP_SAMPLES;
            System.arraycopy(history, HOP_SAMPLES, history, 0, keep);
            System.arraycopy(waveform, HOP_SAMPLES, waveform, 0, WAVEFORM_SAMPLES - HOP_SAMPLES);

            int waveTail = WAVEFORM_SAMPLES - HOP_SAMPLES;
            for (int i = 0; i < HOP_SAMPLES; i++) {
                short s = (short) ((pcm960[2 * i] & 0xff) | (pcm960[2 * i + 1] << 8));
                float sample = s * (1.0f / 32768.0f);
                history[keep + i] = sample;
                waveform[waveTail + i] = sample;
            }

            computeWindowLinearMagnitudes(history, windowed, specRi, fft, linearBinsOut);
        }

        /**
         * Push one 960-byte PCM16 frame and output normalized dBFS magnitudes in {@code [0, 1]} for
         * spectrogram rendering (342 bins, 0–8 kHz), 48 grouped spectrum bars, and a 960-sample
         * waveform snapshot.
         */
        public void pushPcm16Normalized(
                byte[] pcm960, float[] dbBinsOut, float[] bars48Out, float[] waveformOut) {
            pushPcm16Linear(pcm960, dbBinsOut);
            for (int k = 0; k < BINS_0_TO_8K; k++) {
                dbBinsOut[k] = linearToNormalizedDb(dbBinsOut[k]);
            }
            if (bars48Out != null && bars48Out.length >= SPECTRUM_BARS) {
                int usable = BINS_0_TO_8K - 1; // bins 1..341 (skip DC bin 0)
                for (int b = 0; b < SPECTRUM_BARS; b++) {
                    int start = 1 + (b * usable) / SPECTRUM_BARS;
                    int end = Math.max(start + 1, 1 + ((b + 1) * usable) / SPECTRUM_BARS);
                    float peak = 0.0f;
                    float sumSq = 0.0f;
                    int count = 0;
                    for (int k = start; k < end && k < BINS_0_TO_8K; k++) {
                        float v = dbBinsOut[k];
                        if (v > peak) peak = v;
                        sumSq += v * v;
                        count++;
                    }
                    float rms = count > 0 ? (float) Math.sqrt(sumSq / count) : 0.0f;
                    bars48Out[b] = 0.65f * peak + 0.35f * rms;
                }
            }
            if (waveformOut != null && waveformOut.length >= WAVEFORM_SAMPLES) {
                System.arraycopy(waveform, 0, waveformOut, 0, WAVEFORM_SAMPLES);
            }
        }

        /** Stateless 2048-sample PCM16 -> 0–8 kHz linear amplitude extraction. */
        public static float[] analyzeWindowPcm16Linear(byte[] pcm4096Bytes) {
            if (pcm4096Bytes == null || pcm4096Bytes.length < FFT_SIZE * 2) {
                throw new IllegalArgumentException("Expected at least 4096 bytes (2048 PCM16 samples)");
            }
            float[] samples = new float[FFT_SIZE];
            for (int i = 0; i < FFT_SIZE; i++) {
                short s = (short) ((pcm4096Bytes[2 * i] & 0xff) | (pcm4096Bytes[2 * i + 1] << 8));
                samples[i] = s * (1.0f / 32768.0f);
            }
            float[] out = new float[BINS_0_TO_8K];
            computeWindowLinearMagnitudes(
                    samples,
                    new float[FFT_SIZE],
                    new float[(FFT_SIZE / 2 + 1) * 2],
                    new HarmoChronoFilter.RealFft2048(),
                    out);
            return out;
        }

        public static double binFrequencyHz(int binIndex) {
            return (binIndex * (double) SAMPLE_RATE) / FFT_SIZE;
        }

        public static int frequencyToBin(double frequencyHz) {
            int bin = (int) Math.round((frequencyHz * FFT_SIZE) / SAMPLE_RATE);
            return Math.max(0, Math.min(BINS_0_TO_8K - 1, bin));
        }

        public static float linearToNormalizedDb(float linearAmplitude) {
            if (!(linearAmplitude > 1e-6f)) return 0.0f;
            double db = 20.0 * Math.log10(linearAmplitude);
            return (float) Math.max(0.0, Math.min(1.0, (db - DB_FLOOR) / DB_SPAN));
        }

        private static void computeWindowLinearMagnitudes(
                float[] samples2048,
                float[] windowedScratch,
                float[] riScratch,
                HarmoChronoFilter.RealFft2048 fft,
                float[] out342) {
            for (int i = 0; i < FFT_SIZE; i++) {
                windowedScratch[i] = samples2048[i] * HANN[i];
            }
            fft.rfft(windowedScratch, riScratch);
            // Coherent gain of periodic Hann window is 0.5: DC bin scales by N*0.5, AC single-sided by N*0.25
            float dcScale = 1.0f / (FFT_SIZE * 0.5f);
            float acScale = 1.0f / (FFT_SIZE * 0.25f);
            out342[0] = Math.abs(riScratch[0]) * dcScale;
            for (int k = 1; k < BINS_0_TO_8K; k++) {
                float re = riScratch[2 * k];
                float im = riScratch[2 * k + 1];
                out342[k] = (float) Math.hypot(re, im) * acScale;
            }
        }
    }

    private final MicrophoneCapture.AiFilterFactory filterFactory;
    private final AtomicBoolean closed = new AtomicBoolean();
    private volatile boolean harmoChronoWanted;
    private volatile OffBaseline offBaseline = OffBaseline.BYPASS_RAW;
    private volatile SourceMode currentSourceMode = SourceMode.WAV_FILE;
    private volatile byte[][] loadedWavFrames;
    private volatile String loadedWavName = "";

    // All WebRTC WASAPI / COM calls (MediaDevices, AudioPlayer, AudioRecorder) MUST run on a pure
    // non-UI MTA thread — calling them from the JavaFX STA thread triggers WebRTC's native
    // ScopedCOMInitializer RPC_E_CHANGED_MODE fatal check on Windows.
    private final ExecutorService deviceOwner =
            Executors.newSingleThreadExecutor(
                    Thread.ofPlatform().daemon().name("harmochrono-ab-device-owner").factory());
    private final Object lifecycleLock = new Object();
    private AtomicBoolean sessionStopFlag;
    private Thread dspWorker;
    private AudioRecorder activeRecorder;
    private AudioPlayer activePlayer;

    private final Object sharedFilterLock = new Object();
    private volatile MicrophoneCapture.AiFilter sharedAiFilter;
    private volatile boolean sharedLoadingAi;
    private volatile Throwable sharedAiLoadFailure;
    private Thread sharedLoaderThread;

    private final AtomicReference<Snapshot> latestSnapshot =
            new AtomicReference<>(
                    Snapshot.idle(false, OffBaseline.BYPASS_RAW, SourceMode.WAV_FILE));
    private final Object columnRingLock = new Object();
    private final SpectrogramColumn[] columnRing = new SpectrogramColumn[COLUMN_RING_CAPACITY];
    private int columnRingWrite;
    private long sequenceCounter;

    public HarmoChronoAbTester() {
        this(HarmoChronoFilter::new);
    }

    HarmoChronoAbTester(MicrophoneCapture.AiFilterFactory filterFactory) {
        this.filterFactory = filterFactory;
        ensureSharedModelLoad();
    }

    private void ensureSharedModelLoad() {
        synchronized (sharedFilterLock) {
            if (closed.get() || sharedLoadingAi || sharedAiFilter != null) return;
            sharedLoadingAi = true;
            sharedAiLoadFailure = null;
            Thread loader =
                    Thread.ofPlatform()
                            .daemon()
                            .name("harmochrono-ab-loader")
                            .unstarted(
                                    () -> {
                                        try {
                                            MicrophoneCapture.AiFilter created =
                                                    filterFactory.create();
                                            synchronized (sharedFilterLock) {
                                                if (closed.get()) {
                                                    created.close();
                                                    return;
                                                }
                                                sharedAiFilter = created;
                                            }
                                        } catch (Throwable failure) {
                                            sharedAiLoadFailure = failure;
                                        } finally {
                                            sharedLoadingAi = false;
                                        }
                                    });
            sharedLoaderThread = loader;
            loader.start();
        }
    }

    public void setHarmoChronoEnabled(boolean enabled) {
        this.harmoChronoWanted = enabled;
        Snapshot snap = latestSnapshot.get();
        if (!snap.running()) {
            latestSnapshot.set(Snapshot.idle(enabled, offBaseline, currentSourceMode));
        }
    }

    public boolean isHarmoChronoEnabled() {
        return harmoChronoWanted;
    }

    public void setOffBaseline(OffBaseline baseline) {
        if (baseline == null) return;
        this.offBaseline = baseline;
        Snapshot snap = latestSnapshot.get();
        if (!snap.running()) {
            latestSnapshot.set(Snapshot.idle(harmoChronoWanted, baseline, currentSourceMode));
        }
    }

    public OffBaseline getOffBaseline() {
        return offBaseline;
    }

    public String loadedWavName() {
        return loadedWavName;
    }

    public int loadedWavFrameCount() {
        byte[][] frames = loadedWavFrames;
        return frames == null ? 0 : frames.length;
    }

    /** Load and resample any PCM/Float WAV file to 48 kHz mono 10 ms (960-byte) PCM16 frames. */
    public int loadWavFile(Path wavPath) throws IOException {
        byte[][] frames = decodeWavTo48kMonoFrames(wavPath);
        this.loadedWavFrames = frames;
        this.loadedWavName = wavPath.getFileName().toString();
        return frames.length;
    }

    /** Load a built-in demo sample (prefers cached Vietnamese noisy-cafe WAV if present). */
    public int loadBuiltInDemoSample() {
        for (SamplePreset preferred :
                new SamplePreset[] {
                    SamplePreset.VI_CAFE_REAL,
                    SamplePreset.VI_CAFE_MEETING,
                    SamplePreset.DOG_BARKING
                }) {
            Path cached = cachedSamplePath(preferred.slug());
            if (cached != null && Files.isRegularFile(cached)) {
                try {
                    byte[][] frames = decodeWavTo48kMonoFrames(cached);
                    this.loadedWavFrames = frames;
                    this.loadedWavName = preferred.displayName();
                    return frames.length;
                } catch (IOException ignored) {
                }
            }
        }
        byte[][] frames = buildSyntheticNoisySpeechFrames(600);
        this.loadedWavFrames = frames;
        this.loadedWavName = SamplePreset.SYNTHETIC_DEMO.displayName();
        return frames.length;
    }

    /** Load one of the 8 real HarmoChrono noisy-speech benchmark WAVs (from local cache or GitHub). */
    public int loadPreset(SamplePreset preset) throws IOException {
        if (preset == null || preset.slug() == null) {
            byte[][] frames = buildSyntheticNoisySpeechFrames(600);
            this.loadedWavFrames = frames;
            this.loadedWavName = SamplePreset.SYNTHETIC_DEMO.displayName();
            return frames.length;
        }
        Path wavPath = ensurePresetSampleFile(preset);
        byte[][] frames = decodeWavTo48kMonoFrames(wavPath);
        this.loadedWavFrames = frames;
        this.loadedWavName = preset.displayName();
        return frames.length;
    }

    public CompletableFuture<Integer> loadPresetAsync(SamplePreset preset) {
        return CompletableFuture.supplyAsync(
                () -> {
                    try {
                        return loadPreset(preset);
                    } catch (IOException failure) {
                        throw new java.io.UncheckedIOException(failure);
                    }
                });
    }

    private static Path cachedSamplePath(String slug) {
        if (slug == null || slug.isBlank()) return null;
        Path appCache =
                HarmoChronoFilter.defaultCachePath()
                        .getParent()
                        .getParent()
                        .resolve("samples")
                        .resolve(slug + ".wav");
        if (Files.isRegularFile(appCache)) return appCache;
        Path wsCache = Path.of(".tools", "harmochrono", "samples", slug + ".wav");
        if (Files.isRegularFile(wsCache)) return wsCache;
        return appCache;
    }

    static Path ensurePresetSampleFile(SamplePreset preset) throws IOException {
        String slug = preset.slug();
        Path appCache =
                HarmoChronoFilter.defaultCachePath()
                        .getParent()
                        .getParent()
                        .resolve("samples")
                        .resolve(slug + ".wav");
        if (Files.isRegularFile(appCache) && Files.size(appCache) > 4096) {
            return appCache;
        }
        Files.createDirectories(appCache.getParent());
        Path wsCache = Path.of(".tools", "harmochrono", "samples", slug + ".wav");
        if (Files.isRegularFile(wsCache) && Files.size(wsCache) > 4096) {
            Files.copy(wsCache, appCache, StandardCopyOption.REPLACE_EXISTING);
            return appCache;
        }
        if (slug.startsWith("00_vi_cafe_")) {
            return buildAndCacheVietnameseCafeFallback(appCache);
        }
        String url =
                "https://raw.githubusercontent.com/vovanphuc/HarmoChrono/main/samples/"
                        + slug
                        + "/raw.wav";
        downloadToPath(url, appCache);
        return appCache;
    }

    private static void downloadToPath(String url, Path destination) throws IOException {
        Files.createDirectories(destination.getParent());
        Path temp = Files.createTempFile(destination.getParent(), "sample-", ".part");
        try {
            HttpURLConnection conn = (HttpURLConnection) URI.create(url).toURL().openConnection();
            conn.setInstanceFollowRedirects(true);
            conn.setConnectTimeout(15_000);
            conn.setReadTimeout(60_000);
            conn.setRequestProperty("User-Agent", "Mozilla/5.0 MiniMeetingRoom-Desktop/1.0");
            int status = conn.getResponseCode();
            if (status < 200 || status >= 300) {
                throw new IOException("HTTP " + status + " khi tải mẫu âm thanh");
            }
            try (InputStream in = conn.getInputStream()) {
                Files.copy(in, temp, StandardCopyOption.REPLACE_EXISTING);
            }
            Files.move(temp, destination, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(temp);
        }
    }

    /**
     * If running on a fresh machine without pre-cached {@code 00_vi_cafe_*.wav}, synthesize the 48
     * kHz Vietnamese noisy-cafe clip on the fly from HarmoChrono's public Vietnamese voice + real
     * 48 kHz crowd/room residuals and cache it locally.
     */
    private static Path buildAndCacheVietnameseCafeFallback(Path targetWav) throws IOException {
        Path dir = targetWav.getParent();
        Files.createDirectories(dir);
        Path viVoice = dir.resolve("_vi_enroll_src.wav");
        if (!Files.isRegularFile(viVoice)) {
            downloadToPath(
                    "https://huggingface.co/spaces/VoVanPhuc/HarmoChrono-WebGPU/resolve/c3db7959a63a20c42af6e5cd3faa43c6b1ccce6b/presets/tse_06_vi_overlap_enroll_a.wav",
                    viVoice);
        }
        Path chatterRaw = ensurePresetSampleFile(SamplePreset.SPEAKERPHONE_CHATTER);
        Path chatterClean = dir.resolve("_06_clean.wav");
        if (!Files.isRegularFile(chatterClean)) {
            downloadToPath(
                    "https://raw.githubusercontent.com/vovanphuc/HarmoChrono/main/samples/06_speakerphone_48k/harmochrono_pro_int8.wav",
                    chatterClean);
        }
        Path doorRaw = ensurePresetSampleFile(SamplePreset.DOOR_ROOM);
        Path doorClean = dir.resolve("_01_clean.wav");
        if (!Files.isRegularFile(doorClean)) {
            downloadToPath(
                    "https://raw.githubusercontent.com/vovanphuc/HarmoChrono/main/samples/01_door_room/harmochrono_pro_int8.wav",
                    doorClean);
        }

        float[] voice48 = framesToFloat(decodeWavTo48kMonoFrames(viVoice));
        float[] chatR = framesToFloat(decodeWavTo48kMonoFrames(chatterRaw));
        float[] chatC = framesToFloat(decodeWavTo48kMonoFrames(chatterClean));
        float[] doorR = framesToFloat(decodeWavTo48kMonoFrames(doorRaw));
        float[] doorC = framesToFloat(decodeWavTo48kMonoFrames(doorClean));

        int total = SAMPLE_RATE * 10;
        float[] mix = new float[total];
        int chatLen = Math.min(chatR.length, chatC.length);
        int doorLen = Math.min(doorR.length, doorC.length);
        for (int i = 0; i < total; i++) {
            float c1 = chatR[i % chatLen] - chatC[i % chatLen];
            float c2 = chatR[(i + 180_000) % chatLen] - chatC[(i + 180_000) % chatLen];
            float d1 = doorR[i % doorLen] - doorC[i % doorLen];
            mix[i] = 1.4f * c1 + 0.9f * c2 + 1.5f * d1;
        }
        int off1 = (int) (0.45 * SAMPLE_RATE);
        for (int i = 0; i < voice48.length && off1 + i < total; i++) {
            mix[off1 + i] += voice48[i] * 1.15f;
        }
        int off2 = off1 + voice48.length + (int) (0.85 * SAMPLE_RATE);
        for (int i = 0; i < voice48.length && off2 + i < total - 2400; i++) {
            mix[off2 + i] += voice48[i] * 1.15f;
        }
        float peak = 0.01f;
        for (float v : mix) peak = Math.max(peak, Math.abs(v));
        float gain = peak > 0.94f ? (0.94f / peak) : 1.0f;

        byte[] pcm16 = new byte[total * 2];
        for (int i = 0; i < total; i++) {
            int s =
                    Math.max(
                            Short.MIN_VALUE,
                            Math.min(Short.MAX_VALUE, Math.round(mix[i] * gain * 32767.0f)));
            pcm16[2 * i] = (byte) s;
            pcm16[2 * i + 1] = (byte) (s >> 8);
        }
        AudioFormat fmt = new AudioFormat(SAMPLE_RATE, 16, 1, true, false);
        try (AudioInputStream ais =
                new AudioInputStream(new ByteArrayInputStream(pcm16), fmt, total)) {
            AudioSystem.write(ais, AudioFileFormat.Type.WAVE, targetWav.toFile());
        }
        return targetWav;
    }

    private static float[] framesToFloat(byte[][] frames) {
        float[] out = new float[frames.length * HOP_SAMPLES];
        for (int f = 0; f < frames.length; f++) {
            byte[] b = frames[f];
            int base = f * HOP_SAMPLES;
            for (int i = 0; i < HOP_SAMPLES; i++) {
                short s = (short) ((b[2 * i] & 0xff) | (b[2 * i + 1] << 8));
                out[base + i] = s * (1.0f / 32768.0f);
            }
        }
        return out;
    }

    /** Drain new spectrogram columns produced since {@code afterSequence} in chronological order. */
    public List<SpectrogramColumn> drainColumnsSince(long afterSequence) {
        synchronized (columnRingLock) {
            if (sequenceCounter <= afterSequence) return List.of();
            List<SpectrogramColumn> out = new ArrayList<>();
            int available = (int) Math.min(COLUMN_RING_CAPACITY, sequenceCounter);
            int startOffset = (columnRingWrite - available + COLUMN_RING_CAPACITY) % COLUMN_RING_CAPACITY;
            for (int i = 0; i < available; i++) {
                SpectrogramColumn col = columnRing[(startOffset + i) % COLUMN_RING_CAPACITY];
                if (col != null && col.sequence() > afterSequence) {
                    out.add(col);
                }
            }
            return out;
        }
    }

    public Snapshot snapshot() {
        return latestSnapshot.get();
    }

    public CompletableFuture<Void> startWavPlayback(AudioDevice speaker) {
        if (closed.get()) {
            return CompletableFuture.failedFuture(new IllegalStateException("AB_TESTER_CLOSED"));
        }
        return submitDeviceTask(
                () -> {
                    if (closed.get()) return null;
                    byte[][] frames = loadedWavFrames;
                    if (frames == null || frames.length == 0) {
                        frames = buildSyntheticNoisySpeechFrames(600);
                        loadedWavFrames = frames;
                        loadedWavName = "Mẫu thử tích hợp (Giọng + Tạp âm 48 kHz)";
                    }
                    final byte[][] activeFrames = frames;
                    synchronized (lifecycleLock) {
                        stopLocked();
                        currentSourceMode = SourceMode.WAV_FILE;
                        AtomicBoolean stopFlag = new AtomicBoolean(false);
                        sessionStopFlag = stopFlag;

                        ArrayBlockingQueue<byte[]> playbackQueue = new ArrayBlockingQueue<>(8);
                        AudioDevice outDevice = null;
                        try {
                            outDevice =
                                    speaker != null
                                            ? speaker
                                            : MediaDevices.getDefaultAudioRenderDevice();
                        } catch (RuntimeException | LinkageError ignored) {
                        }
                        if (outDevice != null) {
                            try {
                                AudioPlayer player = new AudioPlayer();
                                player.setAudioDevice(outDevice);
                                player.setAudioSource(
                                        new QueuePlaybackSource(playbackQueue, stopFlag));
                                activePlayer = player;
                                player.start();
                            } catch (RuntimeException | LinkageError playerFailure) {
                                LOG.log(
                                        Level.WARNING,
                                        "AudioPlayer unavailable for A/B WAV preview; continuing"
                                                + " with real-time visual clock",
                                        playerFailure);
                                activePlayer = null;
                            }
                        }

                        Thread worker =
                                Thread.ofPlatform()
                                        .daemon()
                                        .name("harmochrono-ab-wav-dsp")
                                        .priority(Thread.MAX_PRIORITY)
                                        .unstarted(
                                                () ->
                                                        runWavDspLoop(
                                                                activeFrames,
                                                                playbackQueue,
                                                                stopFlag,
                                                                activePlayer != null));
                        dspWorker = worker;
                        worker.start();
                    }
                    return null;
                });
    }

    public CompletableFuture<Void> startMicLoopback(AudioDevice microphone, AudioDevice speaker) {
        if (closed.get()) {
            return CompletableFuture.failedFuture(new IllegalStateException("AB_TESTER_CLOSED"));
        }
        return submitDeviceTask(
                () -> {
                    if (closed.get()) return null;
                    synchronized (lifecycleLock) {
                        stopLocked();
                        currentSourceMode = SourceMode.MIC_LOOPBACK;
                        AtomicBoolean stopFlag = new AtomicBoolean(false);
                        sessionStopFlag = stopFlag;

                        ArrayBlockingQueue<byte[]> micQueue = new ArrayBlockingQueue<>(12);
                        ArrayBlockingQueue<byte[]> playbackQueue = new ArrayBlockingQueue<>(6);
                        try {
                            AudioDevice inDevice =
                                    microphone != null
                                            ? microphone
                                            : MediaDevices.getDefaultAudioCaptureDevice();
                            if (inDevice == null) {
                                throw new IllegalStateException(
                                        "Không tìm thấy thiết bị microphone.");
                            }
                            AudioDevice outDevice =
                                    speaker != null
                                            ? speaker
                                            : MediaDevices.getDefaultAudioRenderDevice();
                            if (outDevice == null) {
                                throw new IllegalStateException(
                                        "Không tìm thấy thiết bị loa/tai nghe.");
                            }

                            AudioPlayer player = new AudioPlayer();
                            player.setAudioDevice(outDevice);
                            player.setAudioSource(new QueuePlaybackSource(playbackQueue, stopFlag));
                            activePlayer = player;
                            player.start();

                            AudioRecorder recorder = new AudioRecorder();
                            recorder.setAudioDevice(inDevice);
                            MicResamplingSink micSink = new MicResamplingSink(micQueue, stopFlag);
                            recorder.setAudioSink(micSink);
                            activeRecorder = recorder;

                            Thread worker =
                                    Thread.ofPlatform()
                                            .daemon()
                                            .name("harmochrono-ab-mic-dsp")
                                            .priority(Thread.MAX_PRIORITY)
                                            .unstarted(
                                                    () -> {
                                                        try {
                                                            runMicDspLoop(
                                                                    micQueue,
                                                                    playbackQueue,
                                                                    stopFlag,
                                                                    micSink);
                                                        } finally {
                                                            micSink.dispose();
                                                        }
                                                    });
                            dspWorker = worker;
                            worker.start();
                            recorder.start();
                        } catch (RuntimeException | LinkageError failure) {
                            stopLocked();
                            publishError(
                                    SourceMode.MIC_LOOPBACK,
                                    failure.getMessage() != null
                                            ? failure.getMessage()
                                            : "Không mở được microphone hoặc loa.");
                            throw failure;
                        }
                    }
                    return null;
                });
    }

    public CompletableFuture<Void> stop() {
        AtomicBoolean flag = sessionStopFlag;
        if (flag != null) flag.set(true);
        return submitDeviceTask(
                () -> {
                    if (closed.get()) return null;
                    synchronized (lifecycleLock) {
                        stopLocked();
                        latestSnapshot.set(
                                Snapshot.idle(harmoChronoWanted, offBaseline, currentSourceMode));
                    }
                    return null;
                });
    }

    @Override
    public void close() {
        if (!closed.compareAndSet(false, true)) return;
        AtomicBoolean flag = sessionStopFlag;
        if (flag != null) flag.set(true);
        try {
            deviceOwner
                    .submit(
                            () -> {
                                synchronized (lifecycleLock) {
                                    stopLocked();
                                }
                            })
                    .get(3, TimeUnit.SECONDS);
        } catch (Exception ignored) {
        } finally {
            deviceOwner.shutdownNow();
            try {
                deviceOwner.awaitTermination(2, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            Thread loader;
            synchronized (sharedFilterLock) {
                loader = sharedLoaderThread;
            }
            if (loader != null) {
                loader.interrupt();
                try {
                    loader.join(1500);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
            MicrophoneCapture.AiFilter filter;
            synchronized (sharedFilterLock) {
                filter = sharedAiFilter;
                sharedAiFilter = null;
            }
            if (filter != null) {
                try {
                    filter.close();
                } catch (Exception ignored) {
                }
            }
        }
    }

    private <T> CompletableFuture<T> submitDeviceTask(Callable<T> action) {
        if (closed.get()) {
            return CompletableFuture.failedFuture(new IllegalStateException("AB_TESTER_CLOSED"));
        }
        CompletableFuture<T> future = new CompletableFuture<>();
        try {
            deviceOwner.execute(
                    () -> {
                        try {
                            future.complete(action.call());
                        } catch (Throwable failure) {
                            future.completeExceptionally(failure);
                        }
                    });
        } catch (RejectedExecutionException rejected) {
            future.completeExceptionally(new IllegalStateException("AB_TESTER_CLOSED", rejected));
        }
        return future;
    }

    private void stopLocked() {
        AtomicBoolean flag = sessionStopFlag;
        if (flag != null) {
            flag.set(true);
            sessionStopFlag = null;
        }
        AudioRecorder rec = activeRecorder;
        activeRecorder = null;
        if (rec != null) {
            try {
                rec.stop();
            } catch (Exception ignored) {
            }
        }
        AudioPlayer play = activePlayer;
        activePlayer = null;
        if (play != null) {
            try {
                play.stop();
            } catch (Exception ignored) {
            }
        }
        Thread worker = dspWorker;
        dspWorker = null;
        if (worker != null) {
            worker.interrupt();
            try {
                worker.join(2500);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
    }

    private void runWavDspLoop(
            byte[][] wavFrames,
            ArrayBlockingQueue<byte[]> playbackQueue,
            AtomicBoolean stopFlag,
            boolean hasHardwarePlayer) {
        HarmoChronoFilter.requestRealtimeThreadQos();
        DspPipeline pipeline = new DspPipeline(SourceMode.WAV_FILE, wavFrames.length);
        int cursor = 0;
        boolean clockFallback = !hasHardwarePlayer;
        long nextTickNanos = System.nanoTime();
        try {
            while (!stopFlag.get() && !Thread.currentThread().isInterrupted()) {
                byte[] rawFrame = wavFrames[cursor];
                double progress =
                        wavFrames.length > 1 ? (double) cursor / (wavFrames.length - 1) : 0.0;
                byte[] outFrame = pipeline.processOneFrame(rawFrame, cursor, progress, false);
                cursor = (cursor + 1) % wavFrames.length;

                if (!clockFallback) {
                    // Wait up to 120 ms for WASAPI AudioPlayer to pull; if stalled, switch cleanly
                    // to 10 ms monotonic pacing so the visualizers never freeze.
                    if (!playbackQueue.offer(outFrame, 120, TimeUnit.MILLISECONDS)) {
                        clockFallback = true;
                        nextTickNanos = System.nanoTime();
                    }
                }
                if (clockFallback) {
                    if (!playbackQueue.offer(outFrame)) {
                        playbackQueue.poll();
                        playbackQueue.offer(outFrame);
                    }
                    nextTickNanos += TimeUnit.MILLISECONDS.toNanos(10);
                    long sleepNanos = nextTickNanos - System.nanoTime();
                    if (sleepNanos > 0) {
                        TimeUnit.NANOSECONDS.sleep(sleepNanos);
                    } else if (sleepNanos < -TimeUnit.MILLISECONDS.toNanos(50)) {
                        nextTickNanos = System.nanoTime();
                    }
                }
            }
        } catch (InterruptedException shutdown) {
            Thread.currentThread().interrupt();
        } finally {
            pipeline.close();
        }
    }

    private void runMicDspLoop(
            ArrayBlockingQueue<byte[]> micQueue,
            ArrayBlockingQueue<byte[]> playbackQueue,
            AtomicBoolean stopFlag,
            MicResamplingSink micSink) {
        HarmoChronoFilter.requestRealtimeThreadQos();
        DspPipeline pipeline = new DspPipeline(SourceMode.MIC_LOOPBACK, 0);
        int frameCounter = 0;
        try {
            while (!stopFlag.get() && !Thread.currentThread().isInterrupted()) {
                byte[] rawFrame = micQueue.poll(30, TimeUnit.MILLISECONDS);
                if (rawFrame == null) continue;
                boolean queueOverflowed = micSink.consumeOverflowFlag();
                byte[] outFrame = pipeline.processOneFrame(rawFrame, frameCounter++, 0.0, queueOverflowed);
                if (!playbackQueue.offer(outFrame)) {
                    playbackQueue.poll(); // Bound loopback latency cleanly
                    playbackQueue.offer(outFrame);
                }
            }
        } catch (InterruptedException shutdown) {
            Thread.currentThread().interrupt();
        } finally {
            pipeline.close();
        }
    }

    private void publishError(SourceMode mode, String message) {
        latestSnapshot.set(
                new Snapshot(
                        sequenceCounter,
                        false,
                        mode,
                        harmoChronoWanted,
                        false,
                        false,
                        false,
                        "",
                        ActiveMode.BYPASS_RAW,
                        0.0,
                        0.0,
                        0,
                        0,
                        new float[SPECTRUM_BARS],
                        new float[WAVEFORM_SAMPLES],
                        message));
    }

    private final class DspPipeline implements AutoCloseable {
        private static final AudioProcessingStreamConfig MONO =
                new AudioProcessingStreamConfig(SAMPLE_RATE, 1);

        private final SourceMode sourceMode;
        private final int totalFrames;
        private final AudioProcessing webRtcProcessor = new AudioProcessing();
        private final SpectrumAnalyzer0To8k analyzer = new SpectrumAnalyzer0To8k();
        private final byte[] webRtcScratch = new byte[FRAME_BYTES];

        private boolean prevAiWanted;
        private boolean resetFilterOnNextAiFrame = true;
        private boolean fallbackActive;
        private String fallbackReason = "";
        private long aiProcessedFrames;
        private int consecutiveOverBudget;
        private double emaMs;

        DspPipeline(SourceMode sourceMode, int totalFrames) {
            this.sourceMode = sourceMode;
            this.totalFrames = totalFrames;
            var cfg = new AudioProcessingConfig();
            cfg.highPassFilter.enabled = true;
            cfg.noiseSuppression.enabled = true;
            cfg.echoCanceller.enabled = false;
            cfg.gainController.enabled = false;
            cfg.gainControllerDigital.enabled = false;
            webRtcProcessor.applyConfig(cfg);
            ensureSharedModelLoad();
        }

        byte[] processOneFrame(
                byte[] raw48kMono, int frameIndex, double progress, boolean inputOverflow) {
            boolean wantAi = harmoChronoWanted;
            OffBaseline baseline = offBaseline;

            // Reset fallback latch and recurrent filter state whenever user toggles OFF -> ON
            if (wantAi && !prevAiWanted) {
                fallbackActive = false;
                fallbackReason = "";
                aiProcessedFrames = 0;
                consecutiveOverBudget = 0;
                emaMs = 0.0;
                resetFilterOnNextAiFrame = true;
                if (sharedAiFilter == null) {
                    ensureSharedModelLoad();
                }
            } else if (!wantAi) {
                emaMs = 0.0;
                consecutiveOverBudget = 0;
            }
            prevAiWanted = wantAi;

            if (wantAi && !fallbackActive && sharedAiLoadFailure != null) {
                fallbackActive = true;
                fallbackReason = "Lỗi nạp model · Fallback WebRTC";
                LOG.log(
                        Level.WARNING,
                        "HarmoChrono A/B model load failed; falling back to WebRTC",
                        sharedAiLoadFailure);
            }

            byte[] out = new byte[FRAME_BYTES];
            ActiveMode activeMode;
            boolean aiEffective = false;
            boolean isLoading = sharedLoadingAi;

            MicrophoneCapture.AiFilter filter = sharedAiFilter;
            if (wantAi && !fallbackActive && filter != null) {
                if (resetFilterOnNextAiFrame) {
                    filter.reset();
                    resetFilterOnNextAiFrame = false;
                }
                long t0 = System.nanoTime();
                try {
                    filter.processFrame(raw48kMono, out);
                    double elapsedMs = (System.nanoTime() - t0) / 1_000_000.0;
                    aiEffective = true;
                    activeMode = ActiveMode.ISOLATED_VOICE;
                    observeLatency(elapsedMs);
                } catch (Exception ex) {
                    fallbackActive = true;
                    fallbackReason = "Lỗi suy luận · Fallback WebRTC";
                    LOG.log(
                            Level.WARNING,
                            "HarmoChrono A/B inference failed; falling back to WebRTC",
                            ex);
                    runWebRtc(raw48kMono, out);
                    activeMode = ActiveMode.WEBRTC_DEFAULT;
                }
            } else if (wantAi && fallbackActive) {
                runWebRtc(raw48kMono, out);
                activeMode = ActiveMode.WEBRTC_DEFAULT;
                emaMs = 0.0;
            } else if (wantAi && isLoading) {
                // Keep audio flowing cleanly while ONNX session initializes in background
                runWebRtc(raw48kMono, out);
                activeMode = ActiveMode.WEBRTC_DEFAULT;
            } else if (baseline == OffBaseline.WEBRTC_DEFAULT) {
                runWebRtc(raw48kMono, out);
                activeMode = ActiveMode.WEBRTC_DEFAULT;
            } else {
                System.arraycopy(raw48kMono, 0, out, 0, FRAME_BYTES);
                activeMode = ActiveMode.BYPASS_RAW;
            }

            float[] bins = new float[BINS_0_TO_8K];
            float[] bars = new float[SPECTRUM_BARS];
            float[] wave = new float[WAVEFORM_SAMPLES];
            analyzer.pushPcm16Normalized(out, bins, bars, wave);

            long seq;
            synchronized (columnRingLock) {
                seq = ++sequenceCounter;
                columnRing[columnRingWrite] =
                        new SpectrogramColumn(seq, bins, aiEffective, activeMode, progress);
                columnRingWrite = (columnRingWrite + 1) % COLUMN_RING_CAPACITY;
            }

            latestSnapshot.set(
                    new Snapshot(
                            seq,
                            true,
                            sourceMode,
                            wantAi,
                            aiEffective,
                            wantAi && isLoading && !fallbackActive,
                            fallbackActive,
                            fallbackReason,
                            activeMode,
                            aiEffective ? emaMs : 0.0,
                            progress,
                            frameIndex,
                            totalFrames,
                            bars,
                            wave,
                            ""));
            return out;
        }

        private void observeLatency(double elapsedMs) {
            aiProcessedFrames++;
            if (aiProcessedFrames <= 4) {
                emaMs = elapsedMs;
            } else {
                emaMs = 0.22 * elapsedMs + 0.78 * emaMs;
            }
            if (aiProcessedFrames <= WARMUP_FRAMES) return;

            if (elapsedMs > OVERLOAD_BUDGET_MS) {
                consecutiveOverBudget++;
                if (consecutiveOverBudget >= CONSECUTIVE_OVERLOAD_LIMIT) {
                    fallbackActive = true;
                    fallbackReason =
                            String.format(
                                    java.util.Locale.ROOT,
                                    "Quá tải CPU (%.1f ms) · Fallback WebRTC",
                                    emaMs);
                    LOG.warning("HarmoChrono A/B sustained CPU overload; falling back to WebRTC");
                }
            } else {
                consecutiveOverBudget = 0;
            }
        }

        private void runWebRtc(byte[] in48k, byte[] out48k) {
            if (webRtcProcessor.processStream(in48k, MONO, MONO, webRtcScratch) == 0) {
                System.arraycopy(webRtcScratch, 0, out48k, 0, FRAME_BYTES);
            } else {
                System.arraycopy(in48k, 0, out48k, 0, FRAME_BYTES);
            }
        }

        @Override
        public void close() {
            webRtcProcessor.dispose();
        }
    }

    private static final class MicResamplingSink implements AudioSink {
        private final ArrayBlockingQueue<byte[]> outputQueue;
        private final AtomicBoolean stopFlag;
        private final AtomicBoolean overflowed = new AtomicBoolean();
        private final byte[] converted = new byte[FRAME_BYTES];
        private AudioConverter converter;
        private int inputRate;
        private int inputChannels;
        private boolean disposed;

        MicResamplingSink(ArrayBlockingQueue<byte[]> outputQueue, AtomicBoolean stopFlag) {
            this.outputQueue = outputQueue;
            this.stopFlag = stopFlag;
        }

        @Override
        public synchronized void onRecordedData(
                byte[] data,
                int frames,
                int bytesPerFrame,
                int channels,
                int rate,
                int delay,
                int drift) {
            if (disposed
                    || stopFlag.get()
                    || data == null
                    || channels < 1
                    || channels > 2
                    || rate < 8000
                    || rate > 192000
                    || frames != rate / 100
                    || data.length < frames * channels * 2
                    || (bytesPerFrame != 2 && bytesPerFrame != channels * 2)) return;

            if (inputRate != rate || inputChannels != channels) {
                if (converter != null) converter.dispose();
                converter = null;
                if (rate != SAMPLE_RATE || channels != 1) {
                    converter = new AudioConverter(rate, channels, SAMPLE_RATE, 1);
                }
                inputRate = rate;
                inputChannels = channels;
            }

            byte[] src = data;
            if (converter != null) {
                converter.convert(data, converted);
                src = converted;
            }
            byte[] copy = new byte[FRAME_BYTES];
            System.arraycopy(src, 0, copy, 0, FRAME_BYTES);
            if (!outputQueue.offer(copy)) {
                overflowed.set(true);
                outputQueue.poll();
                outputQueue.offer(copy);
            }
        }

        boolean consumeOverflowFlag() {
            return overflowed.getAndSet(false);
        }

        synchronized void dispose() {
            disposed = true;
            if (converter != null) {
                converter.dispose();
                converter = null;
            }
        }
    }

    private static final class QueuePlaybackSource implements AudioSource {
        private final ArrayBlockingQueue<byte[]> queue;
        private final AtomicBoolean stopFlag;
        private final short[] current480 = new short[HOP_SAMPLES];
        private short prevLastSample;

        QueuePlaybackSource(ArrayBlockingQueue<byte[]> queue, AtomicBoolean stopFlag) {
            this.queue = queue;
            this.stopFlag = stopFlag;
        }

        @Override
        public int onPlaybackData(
                byte[] data, int nSamples, int bytesPerSample, int channels, int sampleRate) {
            if (channels < 1 || nSamples <= 0 || data == null || data.length < 2) return 0;
            // WebRTC AudioTransport passes bytesPerInterleavedFrame (e.g. 4 for stereo PCM16, 2 for mono PCM16).
            int bytesPerChannelSample =
                    (channels > 1 && bytesPerSample == channels * 2)
                            ? 2
                            : Math.max(2, bytesPerSample);
            int frameStride = bytesPerChannelSample * channels;
            int count = Math.min(nSamples, data.length / frameStride);
            byte[] frame = stopFlag.get() ? null : queue.poll();
            if (frame == null || count <= 0) {
                Arrays.fill(data, 0, Math.min(data.length, count * frameStride), (byte) 0);
                prevLastSample = 0;
                return count;
            }

            for (int i = 0; i < HOP_SAMPLES; i++) {
                current480[i] = (short) ((frame[2 * i] & 0xff) | (frame[2 * i + 1] << 8));
            }

            if (count == HOP_SAMPLES) {
                for (int i = 0; i < count; i++) {
                    writeInterleavedSample(
                            data, i, channels, bytesPerChannelSample, frameStride, current480[i]);
                }
            } else {
                // Smooth linear resampling if speaker render endpoint uses 44.1 kHz / 96 kHz
                for (int i = 0; i < count; i++) {
                    double pos = ((i + 1) * (double) HOP_SAMPLES) / count - 1.0;
                    short sample;
                    if (pos < 0.0) {
                        double frac = pos + 1.0;
                        sample =
                                (short)
                                        Math.round(
                                                prevLastSample * (1.0 - frac)
                                                        + current480[0] * frac);
                    } else {
                        int idx = Math.min(HOP_SAMPLES - 1, (int) pos);
                        int next = Math.min(HOP_SAMPLES - 1, idx + 1);
                        double frac = pos - idx;
                        sample =
                                (short)
                                        Math.round(
                                                current480[idx] * (1.0 - frac)
                                                        + current480[next] * frac);
                    }
                    writeInterleavedSample(
                            data, i, channels, bytesPerChannelSample, frameStride, sample);
                }
            }
            prevLastSample = current480[HOP_SAMPLES - 1];
            return count;
        }

        private static void writeInterleavedSample(
                byte[] data,
                int sampleIndex,
                int channels,
                int bytesPerChannelSample,
                int frameStride,
                short pcm16) {
            int base = sampleIndex * frameStride;
            for (int ch = 0; ch < channels; ch++) {
                int offset = base + ch * bytesPerChannelSample;
                if (offset + 1 < data.length) {
                    data[offset] = (byte) pcm16;
                    data[offset + 1] = (byte) (pcm16 >> 8);
                }
                for (int extra = 2;
                        extra < bytesPerChannelSample && offset + extra < data.length;
                        extra++) {
                    data[offset + extra] = 0;
                }
            }
        }
    }

    /** Decode a WAV file of any PCM/float format & sample rate into 48 kHz mono 10 ms frames. */
    public static byte[][] decodeWavTo48kMonoFrames(Path wavPath) throws IOException {
        File file = wavPath.toFile();
        try (AudioInputStream rawStream = AudioSystem.getAudioInputStream(file)) {
            AudioFormat srcFormat = rawStream.getFormat();
            int channels = Math.max(1, srcFormat.getChannels());
            float srcRate = srcFormat.getSampleRate();
            if (!(srcRate >= 4000.0f && srcRate <= 384000.0f)) {
                throw new IOException("Tần số lấy mẫu WAV không hợp lệ: " + srcRate);
            }

            AudioFormat pcm16Format =
                    new AudioFormat(
                            AudioFormat.Encoding.PCM_SIGNED,
                            srcRate,
                            16,
                            channels,
                            channels * 2,
                            srcRate,
                            false);

            byte[] pcmBytes;
            try (AudioInputStream pcmStream = AudioSystem.getAudioInputStream(pcm16Format, rawStream)) {
                long maxSrcBytes =
                        (long) Math.ceil((MAX_WAV_FRAMES * 0.010 * srcRate) * channels * 2);
                pcmBytes = readUpTo(pcmStream, (int) Math.min(Integer.MAX_VALUE - 8, maxSrcBytes));
            }

            int srcSamples = pcmBytes.length / (channels * 2);
            if (srcSamples < (int) (srcRate * 0.02)) {
                throw new IOException("File WAV quá ngắn (cần tối thiểu 20 ms âm thanh).");
            }

            float[] monoSrc = new float[srcSamples];
            float invCh = 1.0f / channels;
            for (int i = 0; i < srcSamples; i++) {
                int base = i * channels * 2;
                float sum = 0.0f;
                for (int ch = 0; ch < channels; ch++) {
                    int off = base + ch * 2;
                    short s = (short) ((pcmBytes[off] & 0xff) | (pcmBytes[off + 1] << 8));
                    sum += s * (1.0f / 32768.0f);
                }
                monoSrc[i] = sum * invCh;
            }

            float[] mono48k = resampleTo48k(monoSrc, srcRate);
            int frameCount = Math.min(MAX_WAV_FRAMES, Math.max(1, mono48k.length / HOP_SAMPLES));
            byte[][] frames = new byte[frameCount][FRAME_BYTES];
            for (int f = 0; f < frameCount; f++) {
                int sampleOffset = f * HOP_SAMPLES;
                byte[] dst = frames[f];
                for (int i = 0; i < HOP_SAMPLES; i++) {
                    float v = sampleOffset + i < mono48k.length ? mono48k[sampleOffset + i] : 0.0f;
                    float clamped = Math.max(-1.0f, Math.min(1.0f, v));
                    int pcm =
                            Math.max(
                                    Short.MIN_VALUE,
                                    Math.min(Short.MAX_VALUE, Math.round(clamped * 32767.0f)));
                    dst[2 * i] = (byte) pcm;
                    dst[2 * i + 1] = (byte) (pcm >> 8);
                }
            }
            return frames;
        } catch (UnsupportedAudioFileException unsupported) {
            throw new IOException("Định dạng file WAV không được hỗ trợ.", unsupported);
        }
    }

    private static byte[] readUpTo(AudioInputStream stream, int maxBytes) throws IOException {
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream(Math.min(maxBytes, 262144));
        byte[] buf = new byte[16384];
        int remaining = maxBytes;
        while (remaining > 0) {
            int n = stream.read(buf, 0, Math.min(buf.length, remaining));
            if (n < 0) break;
            out.write(buf, 0, n);
            remaining -= n;
        }
        return out.toByteArray();
    }

    static float[] resampleTo48k(float[] src, float srcRate) {
        if (Math.abs(srcRate - SAMPLE_RATE) < 0.5f) {
            return src;
        }
        double ratio = srcRate / (double) SAMPLE_RATE;
        int outLen = Math.max(HOP_SAMPLES, (int) Math.round(src.length / ratio));
        float[] dst = new float[outLen];

        // Simple box anti-aliasing filter when downsampling from > 48 kHz (e.g. 96 kHz)
        float[] filtered = src;
        if (ratio > 1.05) {
            int radius = Math.max(1, (int) Math.ceil(ratio * 0.5));
            filtered = new float[src.length];
            for (int i = 0; i < src.length; i++) {
                float acc = 0.0f;
                int count = 0;
                int lo = Math.max(0, i - radius);
                int hi = Math.min(src.length - 1, i + radius);
                for (int j = lo; j <= hi; j++) {
                    acc += src[j];
                    count++;
                }
                filtered[i] = acc / count;
            }
        }

        // Catmull-Rom 4-tap cubic interpolation for smooth upsampling/downsampling
        int n = filtered.length;
        for (int i = 0; i < outLen; i++) {
            double pos = i * ratio;
            int i1 = Math.min(n - 1, (int) pos);
            float t = (float) (pos - i1);
            int i0 = Math.max(0, i1 - 1);
            int i2 = Math.min(n - 1, i1 + 1);
            int i3 = Math.min(n - 1, i1 + 2);

            float y0 = filtered[i0], y1 = filtered[i1], y2 = filtered[i2], y3 = filtered[i3];
            float a0 = -0.5f * y0 + 1.5f * y1 - 1.5f * y2 + 0.5f * y3;
            float a1 = y0 - 2.5f * y1 + 2.0f * y2 - 0.5f * y3;
            float a2 = -0.5f * y0 + 0.5f * y2;
            float a3 = y1;
            dst[i] = ((a0 * t + a1) * t + a2) * t + a3;
        }
        return dst;
    }

    /**
     * Synthesize speech-like harmonic syllables mixed with stationary broadband hiss + hum (0–8 kHz)
     * so users can A/B test noise floor disappearance immediately even before selecting an external WAV.
     */
    static byte[][] buildSyntheticNoisySpeechFrames(int frameCount) {
        byte[][] frames = new byte[frameCount][FRAME_BYTES];
        Random rng = new Random(2026L);
        double phaseF0 = 0.0;
        for (int f = 0; f < frameCount; f++) {
            double timeSec = f * 0.010;
            // Speech syllable cadence: ~3.2 syllables/sec with natural pauses every 1.5s
            double phraseGate = (timeSec % 1.8) < 1.25 ? 1.0 : 0.0;
            double syllableEnv =
                    phraseGate * Math.pow(Math.max(0.0, Math.sin(Math.PI * (timeSec * 3.2))), 0.65);
            double f0 = 145.0 + 28.0 * Math.sin(2.0 * Math.PI * 0.85 * timeSec);

            byte[] dst = frames[f];
            for (int i = 0; i < HOP_SAMPLES; i++) {
                double t = timeSec + (i / (double) SAMPLE_RATE);
                phaseF0 += (2.0 * Math.PI * f0) / SAMPLE_RATE;
                if (phaseF0 > 2.0 * Math.PI) phaseF0 -= 2.0 * Math.PI;

                // Voiced harmonic stack (fundamental + vowel formants around 500 Hz, 1.4 kHz, 2.6 kHz)
                double voice = 0.0;
                if (syllableEnv > 0.001) {
                    voice =
                            0.28 * Math.sin(phaseF0)
                                    + 0.22 * Math.sin(2.0 * phaseF0)
                                    + 0.19 * Math.sin(3.0 * phaseF0)
                                    + 0.14 * Math.sin(4.0 * phaseF0)
                                    + 0.10 * Math.sin(9.0 * phaseF0)
                                    + 0.07 * Math.sin(10.0 * phaseF0)
                                    + 0.05 * Math.sin(17.0 * phaseF0);
                    voice *= syllableEnv * 0.62;
                }

                // Stationary fan hum (120/240 Hz) + broadband hiss across 0–8 kHz
                double fanHum =
                        0.035 * Math.sin(2.0 * Math.PI * 120.0 * t)
                                + 0.022 * Math.sin(2.0 * Math.PI * 240.0 * t);
                double hiss = (rng.nextDouble() * 2.0 - 1.0) * 0.055;

                double mixed = Math.max(-1.0, Math.min(1.0, voice + fanHum + hiss));
                int pcm =
                        (int)
                                Math.max(
                                        Short.MIN_VALUE,
                                        Math.min(Short.MAX_VALUE, Math.round(mixed * 32767.0)));
                dst[2 * i] = (byte) pcm;
                dst[2 * i + 1] = (byte) (pcm >> 8);
            }
        }
        return frames;
    }
}
