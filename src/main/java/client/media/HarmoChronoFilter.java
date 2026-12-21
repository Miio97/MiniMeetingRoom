package client.media;

import ai.onnxruntime.*;

import com.sun.jna.Library;
import com.sun.jna.Memory;
import com.sun.jna.Native;
import com.sun.jna.Pointer;

import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.*;

/**
 * Causal 48 kHz mono 10 ms/hop (480 samples = 960 bytes PCM16) streaming speech isolator
 * matching {@code harmochrono/runtime.py} ({@code base/model_int8.onnx}).
 *
 * <p>Not thread-safe across concurrent {@link #processFrame(byte[], byte[])} calls; intended to be
 * owned by a single dedicated audio worker thread.
 */
public final class HarmoChronoFilter implements MicrophoneCapture.AiFilter, AutoCloseable {
    public static final int SAMPLE_RATE = 48_000;
    public static final int N_FFT = 2048;
    public static final int HOP_SAMPLES = 480;
    public static final int FRAME_BYTES = HOP_SAMPLES * 2;
    public static final int N_BINS = N_FFT / 2 + 1;
    public static final int PAD_LEFT = N_FFT - HOP_SAMPLES;

    static final long EXPECTED_MODEL_BYTES = 15_518_972L;
    static final String EXPECTED_MODEL_SHA256 =
            "93a31acd429dd6ead09df18a5be611594144319e6cca46131ccdc219da33283c";
    private static final String[] MODEL_URLS = {
        "https://huggingface.co/VoVanPhuc/HarmoChrono/resolve/d50368440d176bfb8a697257168e6db653bb4ed4/base/model_int8.onnx",
        "https://huggingface.co/VoVanPhuc/HarmoChrono/resolve/main/base/model_int8.onnx"
    };
    private static final Object DOWNLOAD_LOCK = new Object();

    private static final float[] HANN_2048 = buildPeriodicHann();
    private static final float[] INV_ENV_480 = buildInverseEnvelope(HANN_2048);

    private final OrtSession session;
    private final Map<String, OnnxTensor> feeds = new LinkedHashMap<>();
    private final Set<String> requestedOutputs;
    private final int deltaRiIdx;
    private final int lookaheadFrames;
    private final int algorithmicDelaySamples;
    private final float wet;
    private final boolean fullState;

    private final FloatBuffer xInRiBuf;
    private final FloatBuffer xApplyRiBuf;
    private final FloatBuffer ropeCosBuf;
    private final FloatBuffer ropeSinBuf;
    private final int halfHd;
    private final double[] invFreqF64;

    private final int nLayers;
    private final FloatBuffer[] convBuffers;
    private final float[][] convArrays;
    private final int convRows;
    private final int convWidth;
    private final float[] uCurScratch;
    private final int[] uCurIdx;
    private final int[] outConvIdx;

    private final FloatBuffer[] ssmBuffers;
    private final int[] outSsmIdx;

    private final int nAttn;
    private final FloatBuffer[] kCacheBuffers;
    private final FloatBuffer[] vCacheBuffers;
    private final FloatBuffer[] kvValidBuffers;
    private final int[] kvOuter;
    private final int[] wPasts;
    private final int[] kvDim;
    private final int[] slots;
    private final float[] kvCurScratch;
    private final int[] kCurIdx;
    private final int[] vCurIdx;
    private final int[] outKCacheIdx;
    private final int[] outVCacheIdx;
    private final int[] outKvValidIdx;

    private final float[] cHist = new float[PAD_LEFT];
    private final float[] olaDelta = new float[N_FFT];
    private final float[] rawFifo;
    private final float[][] xFifo;
    private int xFifoCount;
    private int xFifoHead;
    private long framePos;

    private final float[] rawFrame = new float[HOP_SAMPLES];
    private final float[] alignedFrame = new float[HOP_SAMPLES];
    private final float[] stftWindow = new float[N_FFT];
    private final float[] specRi = new float[N_BINS * 2];
    private final float[] deltaRi = new float[N_BINS * 2];
    private final float[] istftFrame = new float[N_FFT];
    private final float[] correction = new float[HOP_SAMPLES];
    private final RealFft2048 fft = new RealFft2048();

    private boolean closed;

    public HarmoChronoFilter() throws IOException, OrtException {
        this(ensureModel(), defaultIntraOpThreads(), 1.0f);
    }

    public HarmoChronoFilter(Path onnxPath) throws OrtException {
        this(onnxPath, defaultIntraOpThreads(), 1.0f);
    }

    public HarmoChronoFilter(Path onnxPath, int intraOpThreads, float suppressionWet)
            throws OrtException {
        Objects.requireNonNull(onnxPath, "onnxPath");
        if (!Float.isFinite(suppressionWet)) {
            throw new IllegalArgumentException("suppressionWet must be finite");
        }
        this.wet = Math.max(0.0f, Math.min(1.0f, suppressionWet));

        requestRealtimeThreadQos();
        OrtEnvironment env = OrtEnvironment.getEnvironment();
        OrtSession created = null;
        try (OrtSession.SessionOptions opts = new OrtSession.SessionOptions()) {
            opts.setIntraOpNumThreads(Math.max(1, intraOpThreads));
            opts.setInterOpNumThreads(1);
            opts.setExecutionMode(OrtSession.SessionOptions.ExecutionMode.SEQUENTIAL);
            opts.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT);
            opts.addConfigEntry("session.set_denormal_as_zero", "1");
            opts.addConfigEntry("session.intra_op.allow_spinning", "1");
            created = env.createSession(onnxPath.toString(), opts);

            Map<String, NodeInfo> ins = created.getInputInfo();
            Map<String, NodeInfo> outs = created.getOutputInfo();
            this.requestedOutputs = Collections.unmodifiableSet(new LinkedHashSet<>(outs.keySet()));
            Map<String, Integer> outIndex = new HashMap<>();
            int idxCounter = 0;
            for (String outName : requestedOutputs) {
                outIndex.put(outName, idxCounter++);
            }
            validateSpectrumTensor(ins, "x_in_ri", new long[] {1, 1, N_BINS, 2});
            validateSpectrumTensor(ins, "x_apply_ri", new long[] {1, 1, N_BINS, 2});
            if (!outs.containsKey("delta_ri")) {
                throw new IllegalArgumentException("Missing delta_ri output in ONNX graph");
            }
            this.deltaRiIdx = outIndex.get("delta_ri");
            long[] deltaShape = tensorShape(outs.get("delta_ri"));
            long deltaCount = elementCount(deltaShape);
            if (deltaCount != (long) N_BINS * 2) {
                throw new IllegalArgumentException(
                        "Unexpected delta_ri shape: " + Arrays.toString(deltaShape));
            }

            Map<String, String> meta = created.getMetadata().getCustomMetadata();
            int sr = parseMetaInt(meta, "sample_rate", SAMPLE_RATE);
            int nFft = parseMetaInt(meta, "n_fft", N_FFT);
            int hop = parseMetaInt(meta, "hop_length", HOP_SAMPLES);
            if (sr != SAMPLE_RATE || nFft != N_FFT || hop != HOP_SAMPLES) {
                throw new IllegalArgumentException(
                        "Expected 48kHz/2048/480 model, got " + sr + "/" + nFft + "/" + hop);
            }
            this.lookaheadFrames = parseMetaInt(meta, "lookahead_frames", 2);
            if (lookaheadFrames < 0 || lookaheadFrames > 8) {
                throw new IllegalArgumentException("Invalid lookahead_frames: " + lookaheadFrames);
            }
            this.algorithmicDelaySamples = PAD_LEFT + lookaheadFrames * HOP_SAMPLES;
            this.fullState = outs.containsKey("out_conv_0") && outs.containsKey("out_k_cache_0");

            long[] ropeShape = tensorShape(requireNode(ins, "rope_cos"));
            validateSpectrumTensor(ins, "rope_sin", ropeShape);
            if (ropeShape.length != 2 || ropeShape[0] != 1 || ropeShape[1] <= 0) {
                throw new IllegalArgumentException(
                        "Unexpected rope_cos shape: " + Arrays.toString(ropeShape));
            }
            this.halfHd = (int) ropeShape[1];
            this.invFreqF64 = new double[halfHd];
            for (int k = 0; k < halfHd; k++) {
                invFreqF64[k] = Math.pow(10000.0, -((double) k) / (double) halfHd);
            }

            this.xInRiBuf = registerFeed(env, "x_in_ri", new long[] {1, 1, N_BINS, 2});
            this.xApplyRiBuf = registerFeed(env, "x_apply_ri", new long[] {1, 1, N_BINS, 2});
            this.ropeCosBuf = registerFeed(env, "rope_cos", ropeShape);
            this.ropeSinBuf = registerFeed(env, "rope_sin", ropeShape);

            int layers = 0;
            while (ins.containsKey("ssm_" + layers)) layers++;
            if (layers == 0) {
                throw new IllegalArgumentException("No ssm_* state inputs found in ONNX graph");
            }
            this.nLayers = layers;
            this.convBuffers = new FloatBuffer[nLayers];
            this.convArrays = new float[nLayers][];
            this.uCurIdx = new int[nLayers];
            this.outConvIdx = new int[nLayers];
            this.ssmBuffers = new FloatBuffer[nLayers];
            this.outSsmIdx = new int[nLayers];

            long[] conv0Shape = tensorShape(requireNode(ins, "conv_0"));
            if (conv0Shape.length != 3) {
                throw new IllegalArgumentException(
                        "Expected 3D conv_0 tensor, got " + Arrays.toString(conv0Shape));
            }
            this.convRows = Math.toIntExact(conv0Shape[0] * conv0Shape[1]);
            this.convWidth = Math.toIntExact(conv0Shape[2]);
            this.uCurScratch = new float[convRows];

            for (int i = 0; i < nLayers; i++) {
                String convKey = "conv_" + i;
                long[] cShape = tensorShape(requireNode(ins, convKey));
                if (!Arrays.equals(cShape, conv0Shape)) {
                    throw new IllegalArgumentException("Mismatched shape for " + convKey);
                }
                convBuffers[i] = registerFeed(env, convKey, cShape);
                convArrays[i] = new float[convRows * convWidth];
                if (fullState) {
                    outConvIdx[i] = requireOutputIdx(outIndex, "out_" + convKey);
                } else {
                    uCurIdx[i] = requireOutputIdx(outIndex, "u_cur_" + i);
                }

                String ssmKey = "ssm_" + i;
                long[] sShape = tensorShape(requireNode(ins, ssmKey));
                ssmBuffers[i] = registerFeed(env, ssmKey, sShape);
                String outSsm = "out_" + ssmKey;
                if (!outIndex.containsKey(outSsm)) outSsm = "ssm_out_" + i;
                outSsmIdx[i] = requireOutputIdx(outIndex, outSsm);
            }

            int attn = 0;
            while (ins.containsKey("k_cache_" + attn)) attn++;
            this.nAttn = attn;
            this.kCacheBuffers = new FloatBuffer[nAttn];
            this.vCacheBuffers = new FloatBuffer[nAttn];
            this.kvValidBuffers = new FloatBuffer[nAttn];
            this.kvOuter = new int[nAttn];
            this.wPasts = new int[nAttn];
            this.kvDim = new int[nAttn];
            this.slots = new int[nAttn];
            this.kCurIdx = new int[nAttn];
            this.vCurIdx = new int[nAttn];
            this.outKCacheIdx = new int[nAttn];
            this.outVCacheIdx = new int[nAttn];
            this.outKvValidIdx = new int[nAttn];

            int maxKvCur = 0;
            for (int j = 0; j < nAttn; j++) {
                String kKey = "k_cache_" + j;
                String vKey = "v_cache_" + j;
                String valKey = "kv_valid_" + j;
                long[] kShape = tensorShape(requireNode(ins, kKey));
                validateSpectrumTensor(ins, vKey, kShape);
                if (kShape.length != 4) {
                    throw new IllegalArgumentException(
                            "Expected 4D " + kKey + ", got " + Arrays.toString(kShape));
                }
                kvOuter[j] = Math.toIntExact(kShape[0] * kShape[1]);
                wPasts[j] = Math.toIntExact(kShape[2]);
                kvDim[j] = Math.toIntExact(kShape[3]);
                maxKvCur = Math.max(maxKvCur, kvOuter[j] * kvDim[j]);

                long[] valShape = tensorShape(requireNode(ins, valKey));
                if (elementCount(valShape) != wPasts[j]) {
                    throw new IllegalArgumentException(
                            "Unexpected " + valKey + " shape: " + Arrays.toString(valShape));
                }

                kCacheBuffers[j] = registerFeed(env, kKey, kShape);
                vCacheBuffers[j] = registerFeed(env, vKey, kShape);
                kvValidBuffers[j] = registerFeed(env, valKey, valShape);

                if (fullState) {
                    outKCacheIdx[j] = requireOutputIdx(outIndex, "out_" + kKey);
                    outVCacheIdx[j] = requireOutputIdx(outIndex, "out_" + vKey);
                    outKvValidIdx[j] = requireOutputIdx(outIndex, "out_" + valKey);
                } else {
                    kCurIdx[j] = requireOutputIdx(outIndex, "k_cur_" + j);
                    vCurIdx[j] = requireOutputIdx(outIndex, "v_cur_" + j);
                }
            }
            this.kvCurScratch = new float[maxKvCur];

            this.rawFifo = new float[algorithmicDelaySamples + HOP_SAMPLES];
            this.xFifo = new float[Math.max(1, lookaheadFrames)][N_BINS * 2];

            this.session = created;
            reset();
        } catch (OrtException | RuntimeException failure) {
            for (OnnxTensor tensor : feeds.values()) {
                try {
                    tensor.close();
                } catch (Exception ignored) {
                }
            }
            feeds.clear();
            if (created != null) {
                try {
                    created.close();
                } catch (Exception ignored) {
                }
            }
            throw failure;
        }
    }

    private static int defaultIntraOpThreads() {
        return Math.max(2, Math.min(4, Runtime.getRuntime().availableProcessors()));
    }

    private FloatBuffer registerFeed(OrtEnvironment env, String name, long[] shape)
            throws OrtException {
        int count = Math.toIntExact(elementCount(shape));
        FloatBuffer buffer =
                ByteBuffer.allocateDirect(count * Float.BYTES)
                        .order(ByteOrder.nativeOrder())
                        .asFloatBuffer();
        buffer.rewind();
        feeds.put(name, OnnxTensor.createTensor(env, buffer, shape));
        return buffer;
    }

    /** Reset all recurrent SSM, Conv, KV-cache, STFT and overlap-add buffers to zero. */
    public void reset() {
        Arrays.fill(cHist, 0.0f);
        Arrays.fill(olaDelta, 0.0f);
        Arrays.fill(rawFifo, 0.0f);
        for (float[] slot : xFifo) Arrays.fill(slot, 0.0f);
        xFifoCount = 0;
        xFifoHead = 0;
        framePos = 0;
        Arrays.fill(slots, 0);

        zeroBuffer(xInRiBuf);
        zeroBuffer(xApplyRiBuf);
        zeroBuffer(ropeCosBuf);
        zeroBuffer(ropeSinBuf);
        for (int i = 0; i < nLayers; i++) {
            Arrays.fill(convArrays[i], 0.0f);
            zeroBuffer(convBuffers[i]);
            zeroBuffer(ssmBuffers[i]);
        }
        for (int j = 0; j < nAttn; j++) {
            zeroBuffer(kCacheBuffers[j]);
            zeroBuffer(vCacheBuffers[j]);
            zeroBuffer(kvValidBuffers[j]);
        }
    }

    /**
     * Process one 10 ms frame (480 samples = 960 bytes signed 16-bit little-endian mono PCM).
     */
    public void processFrame(byte[] pcmIn, byte[] pcmOut) throws OrtException {
        if (closed) throw new IllegalStateException("HarmoChronoFilter is closed");
        if (pcmIn == null || pcmOut == null || pcmIn.length < FRAME_BYTES || pcmOut.length < FRAME_BYTES) {
            throw new IllegalArgumentException("Expected 960-byte PCM16 mono buffers");
        }

        // 1. PCM16 LE -> float32 [-1.0, 1.0)
        for (int i = 0; i < HOP_SAMPLES; i++) {
            short s = (short) ((pcmIn[2 * i] & 0xff) | (pcmIn[2 * i + 1] << 8));
            rawFrame[i] = s * (1.0f / 32768.0f);
        }

        // 2. Delay raw signal by algorithmicDelaySamples (2528 samples) to phase-align with residual
        System.arraycopy(rawFifo, HOP_SAMPLES, rawFifo, 0, algorithmicDelaySamples);
        System.arraycopy(rawFrame, 0, rawFifo, algorithmicDelaySamples, HOP_SAMPLES);
        System.arraycopy(rawFifo, 0, alignedFrame, 0, HOP_SAMPLES);

        // 3. Causal STFT window (1568 history + 480 new = 2048) * periodic Hann -> rfft(2048)
        System.arraycopy(cHist, 0, stftWindow, 0, PAD_LEFT);
        System.arraycopy(rawFrame, 0, stftWindow, PAD_LEFT, HOP_SAMPLES);
        System.arraycopy(stftWindow, HOP_SAMPLES, cHist, 0, PAD_LEFT);
        for (int i = 0; i < N_FFT; i++) {
            stftWindow[i] *= HANN_2048[i];
        }
        fft.rfft(stftWindow, specRi);

        // 4. Populate x_in_ri and lookahead-delayed x_apply_ri
        boolean warmup = framePos < lookaheadFrames;
        putBuffer(xInRiBuf, specRi);
        if (lookaheadFrames == 0) {
            putBuffer(xApplyRiBuf, specRi);
        } else if (xFifoCount < lookaheadFrames) {
            System.arraycopy(specRi, 0, xFifo[xFifoCount++], 0, specRi.length);
            zeroBuffer(xApplyRiBuf);
        } else {
            float[] delayed = xFifo[xFifoHead];
            putBuffer(xApplyRiBuf, delayed);
            System.arraycopy(specRi, 0, delayed, 0, specRi.length);
            xFifoHead = (xFifoHead + 1) % lookaheadFrames;
        }

        // 5. Drift-free float64 RoPE phase
        double twoPi = 2.0 * Math.PI;
        for (int k = 0; k < halfHd; k++) {
            double angle = (framePos * invFreqF64[k]) % twoPi;
            ropeCosBuf.put(k, (float) Math.cos(angle));
            ropeSinBuf.put(k, (float) Math.sin(angle));
        }
        framePos++;

        // 6. Run ONNX Runtime step and update streaming states in-place
        try (OrtSession.Result result = session.run(feeds, requestedOutputs)) {
            FloatBuffer deltaBuf = ((OnnxTensor) result.get(deltaRiIdx)).getFloatBuffer();
            deltaBuf.get(deltaRi, 0, deltaRi.length);
            for (float v : deltaRi) {
                if (!Float.isFinite(v)) {
                    reset();
                    throw new IllegalStateException("Non-finite spectral delta from ONNX model");
                }
            }

            for (int i = 0; i < nLayers; i++) {
                copyOutputToBuffer(result, outSsmIdx[i], ssmBuffers[i]);
                if (fullState) {
                    copyOutputToBuffer(result, outConvIdx[i], convBuffers[i]);
                } else {
                    FloatBuffer uCur = ((OnnxTensor) result.get(uCurIdx[i])).getFloatBuffer();
                    uCur.get(uCurScratch, 0, convRows);
                    float[] c = convArrays[i];
                    if (convWidth == 3) {
                        for (int r = 0, base = 0; r < convRows; r++, base += 3) {
                            c[base] = c[base + 1];
                            c[base + 1] = c[base + 2];
                            c[base + 2] = uCurScratch[r];
                        }
                    } else {
                        for (int r = 0, base = 0; r < convRows; r++, base += convWidth) {
                            for (int k = 0; k < convWidth - 1; k++) {
                                c[base + k] = c[base + k + 1];
                            }
                            c[base + convWidth - 1] = uCurScratch[r];
                        }
                    }
                    putBuffer(convBuffers[i], c);
                }
            }

            for (int j = 0; j < nAttn; j++) {
                if (fullState) {
                    copyOutputToBuffer(result, outKCacheIdx[j], kCacheBuffers[j]);
                    copyOutputToBuffer(result, outVCacheIdx[j], vCacheBuffers[j]);
                    copyOutputToBuffer(result, outKvValidIdx[j], kvValidBuffers[j]);
                } else {
                    int slot = slots[j];
                    int wPast = wPasts[j];
                    int outer = kvOuter[j];
                    int dim = kvDim[j];
                    updateKvSlot(result, kCurIdx[j], kCacheBuffers[j], outer, wPast, dim, slot);
                    updateKvSlot(result, vCurIdx[j], vCacheBuffers[j], outer, wPast, dim, slot);
                    kvValidBuffers[j].put(slot, 1.0f);
                    slots[j] = (slot + 1) % wPast;
                }
            }
        }

        // 7. iSTFT(delta_ri, 2048) * periodic Hann + exact COLA overlap-add
        fft.irfft(deltaRi, istftFrame);
        for (int i = 0; i < N_FFT; i++) {
            istftFrame[i] *= HANN_2048[i];
        }
        if (!warmup) {
            for (int i = 0; i < N_FFT; i++) {
                olaDelta[i] += istftFrame[i];
            }
            for (int i = 0; i < HOP_SAMPLES; i++) {
                correction[i] = olaDelta[i] * INV_ENV_480[i];
            }
            System.arraycopy(olaDelta, HOP_SAMPLES, olaDelta, 0, PAD_LEFT);
            Arrays.fill(olaDelta, PAD_LEFT, N_FFT, 0.0f);
        } else {
            Arrays.fill(correction, 0.0f);
        }

        // 8. Blend aligned raw + wet * correction and encode back to PCM16 LE
        for (int i = 0; i < HOP_SAMPLES; i++) {
            float mixed = alignedFrame[i] + wet * correction[i];
            if (!Float.isFinite(mixed)) {
                reset();
                throw new IllegalStateException("Non-finite synthesized audio sample");
            }
            float clamped = Math.max(-1.0f, Math.min(1.0f, mixed));
            int pcm =
                    Math.max(
                            Short.MIN_VALUE,
                            Math.min(Short.MAX_VALUE, Math.round(clamped * 32767.0f)));
            pcmOut[2 * i] = (byte) pcm;
            pcmOut[2 * i + 1] = (byte) (pcm >> 8);
        }
    }

    public int algorithmicDelaySamples() {
        return algorithmicDelaySamples;
    }

    @Override
    public void close() {
        if (closed) return;
        closed = true;
        for (OnnxTensor tensor : feeds.values()) {
            try {
                tensor.close();
            } catch (Exception ignored) {
            }
        }
        feeds.clear();
        try {
            session.close();
        } catch (Exception ignored) {
        }
    }

    private void updateKvSlot(
            OrtSession.Result result,
            int curIdx,
            FloatBuffer cacheBuf,
            int outer,
            int wPast,
            int dim,
            int slot) {
        FloatBuffer cur = ((OnnxTensor) result.get(curIdx)).getFloatBuffer();
        cur.get(kvCurScratch, 0, outer * dim);
        for (int o = 0; o < outer; o++) {
            cacheBuf.position((o * wPast + slot) * dim);
            cacheBuf.put(kvCurScratch, o * dim, dim);
        }
        cacheBuf.rewind();
    }

    private static void copyOutputToBuffer(
            OrtSession.Result result, int outIdx, FloatBuffer target) {
        FloatBuffer src = ((OnnxTensor) result.get(outIdx)).getFloatBuffer();
        target.clear();
        target.put(src);
        target.rewind();
    }

    private static void putBuffer(FloatBuffer target, float[] src) {
        target.clear();
        target.put(src);
        target.rewind();
    }

    private static void zeroBuffer(FloatBuffer buffer) {
        buffer.clear();
        int cap = buffer.capacity();
        for (int i = 0; i < cap; i++) buffer.put(i, 0.0f);
        buffer.rewind();
    }

    /**
     * Resolve or download {@code base/model_int8.onnx} into the local user cache without
     * committing binary weights into Git.
     */
    public static Path ensureModel() throws IOException {
        String override = System.getProperty("mmr.harmochrono.model");
        if (override != null && !override.isBlank()) {
            Path custom = Path.of(override).toAbsolutePath().normalize();
            if (!Files.isRegularFile(custom)) {
                throw new NoSuchFileException(custom.toString());
            }
            return custom;
        }

        Path cached = defaultCachePath();
        if (isValidCachedModel(cached)) return cached;

        synchronized (DOWNLOAD_LOCK) {
            if (isValidCachedModel(cached)) return cached;
            Files.createDirectories(cached.getParent());

            // 1. Check dev workspace cache (.tools/harmochrono/base/model_int8.onnx)
            Path workspaceCache = Path.of(".tools", "harmochrono", "base", "model_int8.onnx");
            if (isValidCachedModel(workspaceCache)) {
                copyAtomically(workspaceCache, cached);
                return cached;
            }

            // 2. Check classpath resource if bundled in distribution
            try (InputStream bundled =
                    HarmoChronoFilter.class.getResourceAsStream(
                            "/models/harmochrono/base/model_int8.onnx")) {
                if (bundled != null) {
                    writeStreamAtomically(bundled, cached);
                    return cached;
                }
            }

            // 3. Download from Hugging Face into local app cache with SHA-256 verification
            IOException lastFailure = null;
            for (String url : MODEL_URLS) {
                try {
                    downloadModel(url, cached);
                    return cached;
                } catch (IOException failure) {
                    lastFailure = failure;
                }
            }
            throw lastFailure != null
                    ? lastFailure
                    : new IOException("Unable to download HarmoChrono model");
        }
    }

    public static Path defaultCachePath() {
        String local = System.getenv("LOCALAPPDATA");
        Path root =
                (local == null || local.isBlank())
                        ? Path.of(System.getProperty("user.home"), ".minimeetingroom")
                        : Path.of(local, "MiniMeetingRoom");
        return root.resolve("models")
                .resolve("harmochrono")
                .resolve("base")
                .resolve("model_int8.onnx")
                .toAbsolutePath()
                .normalize();
    }

    private static boolean isValidCachedModel(Path file) {
        try {
            return Files.isRegularFile(file)
                    && Files.size(file) == EXPECTED_MODEL_BYTES
                    && sha256Hex(file).equalsIgnoreCase(EXPECTED_MODEL_SHA256);
        } catch (IOException ignored) {
            return false;
        }
    }

    private static void copyAtomically(Path source, Path target) throws IOException {
        Path temp = Files.createTempFile(target.getParent(), "harmochrono-", ".part");
        try {
            Files.copy(source, temp, StandardCopyOption.REPLACE_EXISTING);
            moveAtomically(temp, target);
        } finally {
            Files.deleteIfExists(temp);
        }
    }

    private static void writeStreamAtomically(InputStream in, Path target) throws IOException {
        Path temp = Files.createTempFile(target.getParent(), "harmochrono-", ".part");
        try {
            Files.copy(in, temp, StandardCopyOption.REPLACE_EXISTING);
            if (!isValidCachedModel(temp)) {
                throw new IOException("Invalid checksum for bundled HarmoChrono model");
            }
            moveAtomically(temp, target);
        } finally {
            Files.deleteIfExists(temp);
        }
    }

    private static void downloadModel(String url, Path target) throws IOException {
        Path temp = Files.createTempFile(target.getParent(), "harmochrono-", ".part");
        try {
            HttpURLConnection conn = (HttpURLConnection) URI.create(url).toURL().openConnection();
            conn.setInstanceFollowRedirects(true);
            conn.setConnectTimeout(15_000);
            conn.setReadTimeout(120_000);
            conn.setRequestProperty("User-Agent", "MiniMeetingRoom-Desktop/1.0");
            int code = conn.getResponseCode();
            if (code < 200 || code >= 300) {
                throw new IOException("HTTP " + code + " downloading HarmoChrono model");
            }
            try (InputStream in = conn.getInputStream()) {
                Files.copy(in, temp, StandardCopyOption.REPLACE_EXISTING);
            }
            if (!isValidCachedModel(temp)) {
                throw new IOException("SHA-256 verification failed for downloaded HarmoChrono model");
            }
            moveAtomically(temp, target);
        } finally {
            Files.deleteIfExists(temp);
        }
    }

    private static void moveAtomically(Path temp, Path target) throws IOException {
        try {
            Files.move(
                    temp,
                    target,
                    StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING);
        } catch (AtomicMoveNotSupportedException unsupported) {
            Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    private static String sha256Hex(Path file) throws IOException {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            try (InputStream in = Files.newInputStream(file)) {
                byte[] buf = new byte[65536];
                int r;
                while ((r = in.read(buf)) > 0) md.update(buf, 0, r);
            }
            return HexFormat.of().formatHex(md.digest());
        } catch (java.security.NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    static float[] buildPeriodicHann() {
        float[] w = new float[N_FFT];
        for (int n = 0; n < N_FFT; n++) {
            w[n] = (float) (0.5 - 0.5 * Math.cos(2.0 * Math.PI * n / N_FFT));
        }
        return w;
    }

    static float[] buildInverseEnvelope(float[] hann) {
        double[] env = new double[HOP_SAMPLES];
        for (int i = 0; i < N_FFT; i += HOP_SAMPLES) {
            int len = Math.min(HOP_SAMPLES, N_FFT - i);
            for (int j = 0; j < len; j++) {
                double v = hann[i + j];
                env[j] += v * v;
            }
        }
        float[] inv = new float[HOP_SAMPLES];
        for (int j = 0; j < HOP_SAMPLES; j++) {
            inv[j] = (float) (1.0 / env[j]);
        }
        return inv;
    }

    private static NodeInfo requireNode(Map<String, NodeInfo> map, String name) {
        NodeInfo info = map.get(name);
        if (info == null) throw new IllegalArgumentException("Missing ONNX input: " + name);
        return info;
    }

    private static int requireOutputIdx(Map<String, Integer> outIndex, String name) {
        Integer idx = outIndex.get(name);
        if (idx == null) {
            throw new IllegalArgumentException("Missing ONNX output: " + name);
        }
        return idx;
    }

    /**
     * Opt real-time audio inference out of Windows 11 EcoQoS (E-core throttling) on hybrid Intel
     * CPUs using standard Win32 {@code SetProcessInformation}/{@code SetThreadInformation}.
     */
    static void requestRealtimeThreadQos() {
        try {
            Thread.currentThread().setPriority(Thread.MAX_PRIORITY);
            String os = System.getProperty("os.name", "");
            if (!os.regionMatches(true, 0, "Windows", 0, 7)) return;
            WinKernel32 k = WinKernel32.INSTANCE;
            if (k == null) return;
            try (Memory state = new Memory(12)) {
                state.setInt(0, 1); // POWER_THROTTLING_STATE_VERSION
                state.setInt(4, 1); // PROCESS_POWER_THROTTLING_EXECUTION_SPEED
                state.setInt(8, 0); // StateMask = 0 -> HighQoS (prefer P-cores)
                k.SetProcessInformation(k.GetCurrentProcess(), 4, state, 12);
                k.SetThreadInformation(k.GetCurrentThread(), 3, state, 12);
            }
            k.SetPriorityClass(k.GetCurrentProcess(), 0x00008000); // ABOVE_NORMAL_PRIORITY_CLASS
        } catch (Throwable ignored) {
        }
    }

    public interface WinKernel32 extends Library {
        WinKernel32 INSTANCE = loadKernel32();

        private static WinKernel32 loadKernel32() {
            try {
                return Native.load("kernel32", WinKernel32.class);
            } catch (Throwable unavailable) {
                return null;
            }
        }

        Pointer GetCurrentProcess();

        Pointer GetCurrentThread();

        boolean SetPriorityClass(Pointer hProcess, int dwPriorityClass);

        boolean SetProcessInformation(Pointer hProcess, int infoClass, Pointer info, int size);

        boolean SetThreadInformation(Pointer hThread, int infoClass, Pointer info, int size);
    }

    private static void validateSpectrumTensor(
            Map<String, NodeInfo> map, String name, long[] expectedShape) {
        long[] actual = tensorShape(requireNode(map, name));
        if (!Arrays.equals(actual, expectedShape)) {
            throw new IllegalArgumentException(
                    "Unexpected shape for "
                            + name
                            + ": "
                            + Arrays.toString(actual)
                            + " (expected "
                            + Arrays.toString(expectedShape)
                            + ")");
        }
    }

    private static long[] tensorShape(NodeInfo node) {
        if (!(node.getInfo() instanceof TensorInfo ti)) {
            throw new IllegalArgumentException("Expected tensor node: " + node.getName());
        }
        if (ti.type != OnnxJavaType.FLOAT) {
            throw new IllegalArgumentException(
                    "Expected FLOAT tensor for " + node.getName() + ", got " + ti.type);
        }
        return ti.getShape();
    }

    private static long elementCount(long[] shape) {
        long product = 1;
        for (long d : shape) {
            if (d <= 0) throw new IllegalArgumentException("Dynamic dimension unsupported: " + d);
            product = Math.multiplyExact(product, d);
        }
        return product;
    }

    private static int parseMetaInt(Map<String, String> meta, String key, int fallback) {
        if (meta == null) return fallback;
        String raw = meta.get(key);
        if (raw == null || raw.isBlank()) return fallback;
        return Integer.parseInt(raw.trim());
    }

    /**
     * Zero-allocation 2048-point real FFT / inverse real FFT matching {@code numpy.fft.rfft} and
     * {@code numpy.fft.irfft(..., n=2048)} via packed 1024-point radix-2 complex FFT.
     */
    static final class RealFft2048 {
        private static final int N = 2048;
        private static final int M = N / 2; // 1024
        private static final int[] BIT_REV = buildBitRev();
        private static final double[] STAGE_COS = new double[M];
        private static final double[] STAGE_SIN = new double[M];
        private static final double[] UNPACK_COS = new double[M];
        private static final double[] UNPACK_SIN = new double[M];

        static {
            for (int len = 2; len <= M; len <<= 1) {
                int half = len >> 1;
                double step = -2.0 * Math.PI / len;
                for (int j = 0; j < half; j++) {
                    STAGE_COS[half + j] = Math.cos(step * j);
                    STAGE_SIN[half + j] = Math.sin(step * j);
                }
            }
            for (int k = 0; k < M; k++) {
                double angle = 2.0 * Math.PI * k / N;
                UNPACK_COS[k] = Math.cos(angle);
                UNPACK_SIN[k] = Math.sin(angle);
            }
        }

        private static int[] buildBitRev() {
            int[] rev = new int[M];
            int bits = Integer.numberOfTrailingZeros(M);
            for (int i = 0; i < M; i++) {
                rev[i] = Integer.reverse(i) >>> (32 - bits);
            }
            return rev;
        }

        private final double[] zr = new double[M];
        private final double[] zi = new double[M];

        void rfft(float[] timeIn, float[] riOut) {
            for (int m = 0; m < M; m++) {
                int r = BIT_REV[m];
                zr[r] = timeIn[2 * m];
                zi[r] = timeIn[2 * m + 1];
            }
            complexFft(false);

            riOut[0] = (float) (zr[0] + zi[0]);
            riOut[1] = 0.0f;
            riOut[2 * M] = (float) (zr[0] - zi[0]);
            riOut[2 * M + 1] = 0.0f;

            for (int k = 1; k < M; k++) {
                int kp = M - k;
                double er = 0.5 * (zr[k] + zr[kp]);
                double ei = 0.5 * (zi[k] - zi[kp]);
                double or = 0.5 * (zi[k] + zi[kp]);
                double oi = -0.5 * (zr[k] - zr[kp]);
                double ck = UNPACK_COS[k];
                double sk = UNPACK_SIN[k];
                double tr = ck * or + sk * oi;
                double ti = ck * oi - sk * or;
                riOut[2 * k] = (float) (er + tr);
                riOut[2 * k + 1] = (float) (ei + ti);
            }
        }

        void irfft(float[] riIn, float[] timeOut) {
            double x0 = riIn[0];
            double xm = riIn[2 * M];
            zr[0] = 0.5 * (x0 + xm);
            zi[0] = 0.5 * (x0 - xm);

            for (int k = 1; k < M; k++) {
                int kp = M - k;
                double xkr = riIn[2 * k];
                double xki = riIn[2 * k + 1];
                double xkpr = riIn[2 * kp];
                double xkpi = riIn[2 * kp + 1];

                double er = 0.5 * (xkr + xkpr);
                double ei = 0.5 * (xki - xkpi);
                double dr = xkr - xkpr;
                double di = xki + xkpi;
                double ck = UNPACK_COS[k];
                double sk = UNPACK_SIN[k];
                double or = 0.5 * (ck * dr - sk * di);
                double oi = 0.5 * (ck * di + sk * dr);

                int r = BIT_REV[k];
                zr[r] = er - oi;
                zi[r] = ei + or;
            }
            // Bit-reverse index 0 is 0, already placed at zr[0], zi[0].
            complexFft(true);

            double invM = 1.0 / M;
            for (int m = 0; m < M; m++) {
                timeOut[2 * m] = (float) (zr[m] * invM);
                timeOut[2 * m + 1] = (float) (zi[m] * invM);
            }
        }

        private void complexFft(boolean inverse) {
            double sign = inverse ? -1.0 : 1.0;
            for (int len = 2; len <= M; len <<= 1) {
                int half = len >> 1;
                for (int i = 0; i < M; i += len) {
                    for (int j = 0; j < half; j++) {
                        double wr = STAGE_COS[half + j];
                        double wi = sign * STAGE_SIN[half + j];
                        int u = i + j;
                        int v = u + half;
                        double tr = wr * zr[v] - wi * zi[v];
                        double ti = wr * zi[v] + wi * zr[v];
                        zr[v] = zr[u] - tr;
                        zi[v] = zi[u] - ti;
                        zr[u] += tr;
                        zi[u] += ti;
                    }
                }
            }
        }
    }
}
