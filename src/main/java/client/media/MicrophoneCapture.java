package client.media;

import dev.onvoid.webrtc.media.audio.*;

import java.util.Arrays;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.logging.Level;
import java.util.logging.Logger;

/** One microphone per publisher. The output is 10 ms of mono PCM16 at 48 kHz. */
final class MicrophoneCapture {
    private static final Logger LOG = Logger.getLogger(MicrophoneCapture.class.getName());

    interface AiFilter extends AutoCloseable {
        void processFrame(byte[] pcmIn, byte[] pcmOut) throws Exception;

        default void reset() {}

        @Override
        void close();
    }

    @FunctionalInterface
    interface AiFilterFactory {
        AiFilter create() throws Exception;
    }

    static final double DEFAULT_OVERLOAD_BUDGET_MS = 10.5;
    static final int DEFAULT_CONSECUTIVE_OVERLOAD_LIMIT = 15;
    static final long DEFAULT_HARD_TIMEOUT_MS = 80L;
    static final int DEFAULT_QUEUE_CAPACITY = 8;

    private final AudioRecorder device;
    private final Consumer<byte[]> output;
    private final AiFilterFactory filterFactory;
    private final double overloadBudgetMs;
    private final int consecutiveOverloadLimit;
    private final long hardTimeoutNanos;
    private final int queueCapacity;

    private volatile boolean aiEnabled;
    private CaptureSink active;

    MicrophoneCapture(AudioRecorder device, Consumer<byte[]> output) {
        this(
                device,
                output,
                HarmoChronoFilter::new,
                DEFAULT_OVERLOAD_BUDGET_MS,
                DEFAULT_CONSECUTIVE_OVERLOAD_LIMIT,
                DEFAULT_HARD_TIMEOUT_MS,
                DEFAULT_QUEUE_CAPACITY);
    }

    MicrophoneCapture(
            AudioRecorder device,
            Consumer<byte[]> output,
            AiFilterFactory filterFactory,
            double overloadBudgetMs,
            int consecutiveOverloadLimit,
            long hardTimeoutMs,
            int queueCapacity) {
        this.device = device;
        this.output = output;
        this.filterFactory = filterFactory;
        this.overloadBudgetMs = overloadBudgetMs;
        this.consecutiveOverloadLimit = Math.max(1, consecutiveOverloadLimit);
        this.hardTimeoutNanos = TimeUnit.MILLISECONDS.toNanos(Math.max(10L, hardTimeoutMs));
        this.queueCapacity = Math.max(2, queueCapacity);
    }

    synchronized void aiNoiseSuppression(boolean enabled) {
        this.aiEnabled = enabled;
        if (active != null) {
            active.setAiEnabled(enabled);
        }
    }

    boolean aiNoiseSuppression() {
        return aiEnabled;
    }

    boolean aiFallbackActive() {
        CaptureSink sink;
        synchronized (this) {
            sink = active;
        }
        return sink != null && sink.isFallbackTripped();
    }

    double aiEmaMs() {
        CaptureSink sink;
        synchronized (this) {
            sink = active;
        }
        return sink == null ? 0.0 : sink.emaMs();
    }

    double aiRollingP95Ms() {
        CaptureSink sink;
        synchronized (this) {
            sink = active;
        }
        return sink == null ? 0.0 : sink.rollingP95Ms();
    }

    synchronized void start() {
        if (active != null) return;
        active =
                new CaptureSink(
                        output,
                        filterFactory,
                        aiEnabled,
                        overloadBudgetMs,
                        consecutiveOverloadLimit,
                        hardTimeoutNanos,
                        queueCapacity);
        try {
            device.setAudioSink(active);
            device.start();
        } catch (RuntimeException | Error failure) {
            try {
                stop();
            } catch (RuntimeException cleanup) {
                failure.addSuppressed(cleanup);
            }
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
        private static final AudioProcessingStreamConfig MONO =
                new AudioProcessingStreamConfig(48000, 1);
        private static final int FRAME_BYTES = 960;
        private static final int WARMUP_FRAMES = 6;
        private static final int WINDOW_SIZE = 32;

        private record QueuedFrame(byte[] pcm, int epoch) {}

        private final Object audioLock = new Object();
        private final Consumer<byte[]> output;
        private final AiFilterFactory filterFactory;
        private final double overloadBudgetMs;
        private final int consecutiveOverloadLimit;
        private final long hardTimeoutNanos;
        private final ArrayBlockingQueue<QueuedFrame> aiQueue;
        private final ArrayBlockingQueue<byte[]> bufferPool;

        private final AudioProcessing processor = new AudioProcessing();
        private final byte[] converted = new byte[FRAME_BYTES];
        private final byte[] filtered = new byte[FRAME_BYTES];
        private AudioConverter converter;
        private int inputRate, inputChannels;
        private boolean webRtcNsEnabled = true;
        private boolean closed;

        private boolean aiWanted;
        private boolean aiReady;
        private boolean aiFallbackTripped;
        private boolean resetRequested;
        private int aiEpoch;
        private Thread workerThread;
        private volatile long inFlightStartNanos;

        private final double[] recentMs = new double[WINDOW_SIZE];
        private final double[] sortScratch = new double[WINDOW_SIZE];
        private int recentIdx;
        private int recentCount;
        private long processedFrames;
        private int consecutiveOverBudget;
        private volatile double emaMs;
        private volatile double rollingP95Ms;

        CaptureSink(
                Consumer<byte[]> output,
                AiFilterFactory filterFactory,
                boolean initialAiEnabled,
                double overloadBudgetMs,
                int consecutiveOverloadLimit,
                long hardTimeoutNanos,
                int queueCapacity) {
            this.output = output;
            this.filterFactory = filterFactory;
            this.overloadBudgetMs = overloadBudgetMs;
            this.consecutiveOverloadLimit = consecutiveOverloadLimit;
            this.hardTimeoutNanos = hardTimeoutNanos;
            this.aiQueue = new ArrayBlockingQueue<>(queueCapacity);
            this.bufferPool = new ArrayBlockingQueue<>(queueCapacity + 4);
            for (int i = 0; i < queueCapacity + 4; i++) {
                bufferPool.offer(new byte[FRAME_BYTES]);
            }
            applyWebRtcConfig(true);
            if (initialAiEnabled) {
                setAiEnabled(true);
            }
        }

        private void applyWebRtcConfig(boolean enableNoiseSuppression) {
            var config = new AudioProcessingConfig();
            config.highPassFilter.enabled = true;
            config.noiseSuppression.enabled = enableNoiseSuppression;
            config.echoCanceller.enabled = false;
            config.gainController.enabled = false;
            config.gainControllerDigital.enabled = false;
            processor.applyConfig(config);
            webRtcNsEnabled = enableNoiseSuppression;
        }

        void setAiEnabled(boolean enabled) {
            synchronized (audioLock) {
                if (closed || aiWanted == enabled) return;
                aiWanted = enabled;
                aiEpoch++;
                if (enabled) {
                    aiFallbackTripped = false;
                    resetRequested = true;
                    resetMetricsLocked();
                    ensureWorkerLocked();
                } else {
                    drainQueueToFallbackLocked();
                }
            }
        }

        boolean isFallbackTripped() {
            synchronized (audioLock) {
                return aiFallbackTripped;
            }
        }

        double emaMs() {
            return emaMs;
        }

        double rollingP95Ms() {
            return rollingP95Ms;
        }

        private void resetMetricsLocked() {
            recentIdx = 0;
            recentCount = 0;
            processedFrames = 0;
            consecutiveOverBudget = 0;
            emaMs = 0.0;
            rollingP95Ms = 0.0;
        }

        private void ensureWorkerLocked() {
            if (workerThread != null && workerThread.isAlive()) return;
            aiReady = false;
            inFlightStartNanos = 0L;
            Thread worker =
                    Thread.ofPlatform()
                            .daemon()
                            .name("harmochrono-audio-worker")
                            .priority(Thread.MAX_PRIORITY)
                            .unstarted(this::runAiWorker);
            workerThread = worker;
            worker.start();
        }

        @Override
        public void onRecordedData(
                byte[] data,
                int frames,
                int bytesPerFrame,
                int channels,
                int rate,
                int delay,
                int drift) {
            if (data == null
                    || channels < 1
                    || channels > 2
                    || rate < 8000
                    || rate > 192000
                    || frames != rate / 100
                    || data.length < frames * channels * 2
                    || (bytesPerFrame != 2 && bytesPerFrame != channels * 2)) return;

            synchronized (audioLock) {
                if (closed) return;
                if (inputRate != rate || inputChannels != channels) {
                    if (converter != null) converter.dispose();
                    converter = null;
                    if (rate != MONO.sampleRate || channels != MONO.channels) {
                        converter =
                                new AudioConverter(
                                        rate, channels, MONO.sampleRate, MONO.channels);
                    }
                    inputRate = rate;
                    inputChannels = channels;
                }
                byte[] mono48k = data;
                if (converter != null) {
                    converter.convert(data, converted);
                    mono48k = converted;
                }

                if (aiWanted && !aiFallbackTripped && aiReady) {
                    long started = inFlightStartNanos;
                    if (started != 0L && System.nanoTime() - started > hardTimeoutNanos) {
                        Thread hung = workerThread;
                        workerThread = null;
                        aiReady = false;
                        inFlightStartNanos = 0L;
                        tripFallbackLocked(
                                "HarmoChrono inference timed out (> "
                                        + TimeUnit.NANOSECONDS.toMillis(hardTimeoutNanos)
                                        + " ms); falling back to WebRTC noise suppression.",
                                null);
                        if (hung != null) hung.interrupt();
                        emitWebRtcFallbackLocked(mono48k);
                        return;
                    }

                    byte[] copy = borrowBuffer();
                    System.arraycopy(mono48k, 0, copy, 0, FRAME_BYTES);
                    if (aiQueue.offer(new QueuedFrame(copy, aiEpoch))) {
                        return;
                    }
                    recycleBuffer(copy);
                    tripFallbackLocked(
                            "HarmoChrono audio queue overflowed; falling back to WebRTC noise"
                                    + " suppression.",
                            null);
                    emitWebRtcFallbackLocked(mono48k);
                    return;
                }

                // While model is loading, disabled, or after fallback: never drop mic audio.
                emitWebRtcFallbackLocked(mono48k);
            }
        }

        private void runAiWorker() {
            HarmoChronoFilter.requestRealtimeThreadQos();
            final Thread self = Thread.currentThread();
            AiFilter filter = null;
            try {
                filter = filterFactory.create();
                synchronized (audioLock) {
                    if (closed || workerThread != self) return;
                    aiReady = true;
                    resetRequested = false;
                }

                final byte[] denoised = new byte[FRAME_BYTES];
                while (true) {
                    QueuedFrame item = aiQueue.take();
                    boolean shouldReset;
                    synchronized (audioLock) {
                        if (closed || workerThread != self) return;
                        if (!aiWanted || aiFallbackTripped || item.epoch() != aiEpoch) {
                            recycleBuffer(item.pcm());
                            continue;
                        }
                        shouldReset = resetRequested;
                        resetRequested = false;
                    }

                    if (shouldReset) {
                        filter.reset();
                    }

                    long t0 = System.nanoTime();
                    inFlightStartNanos = t0;
                    Exception failure = null;
                    try {
                        filter.processFrame(item.pcm(), denoised);
                    } catch (Exception ex) {
                        failure = ex;
                    } finally {
                        inFlightStartNanos = 0L;
                    }
                    double elapsedMs = (System.nanoTime() - t0) / 1_000_000.0;

                    synchronized (audioLock) {
                        if (closed || workerThread != self) {
                            recycleBuffer(item.pcm());
                            return;
                        }
                        if (!aiWanted || aiFallbackTripped || item.epoch() != aiEpoch) {
                            recycleBuffer(item.pcm());
                            continue;
                        }
                        if (failure != null) {
                            tripFallbackLocked(
                                    "HarmoChrono inference failed; falling back to WebRTC noise"
                                            + " suppression.",
                                    failure);
                            emitWebRtcFallbackLocked(item.pcm());
                            recycleBuffer(item.pcm());
                            continue;
                        }

                        recycleBuffer(item.pcm());
                        if (webRtcNsEnabled) {
                            applyWebRtcConfig(false);
                        }
                        // Copy before emitting so downstream consumers own an independent 960-byte array
                        // matching WebRTC filtered behavior.
                        System.arraycopy(denoised, 0, filtered, 0, FRAME_BYTES);
                        output.accept(filtered);
                        observeLatencyLocked(elapsedMs);
                    }
                }
            } catch (InterruptedException shutdown) {
                Thread.currentThread().interrupt();
            } catch (Throwable initFailure) {
                synchronized (audioLock) {
                    if (!closed && workerThread == self) {
                        workerThread = null;
                        aiReady = false;
                        tripFallbackLocked(
                                "Unable to initialize HarmoChrono model; keeping WebRTC noise"
                                        + " suppression active.",
                                initFailure);
                    }
                }
            } finally {
                inFlightStartNanos = 0L;
                if (filter != null) {
                    try {
                        filter.close();
                    } catch (Exception ignored) {
                    }
                }
            }
        }

        private void observeLatencyLocked(double elapsedMs) {
            processedFrames++;
            if (processedFrames <= WARMUP_FRAMES) return;

            emaMs = (processedFrames == WARMUP_FRAMES + 1)
                    ? elapsedMs
                    : (0.2 * elapsedMs + 0.8 * emaMs);

            recentMs[recentIdx] = elapsedMs;
            recentIdx = (recentIdx + 1) % WINDOW_SIZE;
            if (recentCount < WINDOW_SIZE) recentCount++;
            System.arraycopy(recentMs, 0, sortScratch, 0, recentCount);
            Arrays.sort(sortScratch, 0, recentCount);
            int p95Index = Math.min(recentCount - 1, Math.max(0, (int) Math.ceil(recentCount * 0.95) - 1));
            rollingP95Ms = sortScratch[p95Index];

            if (elapsedMs > overloadBudgetMs) {
                consecutiveOverBudget++;
            } else {
                consecutiveOverBudget = 0;
            }

            if (consecutiveOverBudget >= consecutiveOverloadLimit) {
                tripFallbackLocked(
                        String.format(
                                "HarmoChrono CPU overload (%.2f ms/frame, EMA=%.2f ms, p95=%.2f ms"
                                        + " > %.2f ms for %d frames); falling back to WebRTC noise"
                                        + " suppression.",
                                elapsedMs,
                                emaMs,
                                rollingP95Ms,
                                overloadBudgetMs,
                                consecutiveOverBudget),
                        null);
            }
        }

        private void tripFallbackLocked(String message, Throwable cause) {
            if (!aiFallbackTripped) {
                aiFallbackTripped = true;
                aiEpoch++;
                if (cause != null) {
                    LOG.log(Level.WARNING, message, cause);
                } else {
                    LOG.warning(message);
                }
            }
            drainQueueToFallbackLocked();
        }

        private void drainQueueToFallbackLocked() {
            QueuedFrame pending;
            while ((pending = aiQueue.poll()) != null) {
                emitWebRtcFallbackLocked(pending.pcm());
                recycleBuffer(pending.pcm());
            }
        }

        private void emitWebRtcFallbackLocked(byte[] mono48k) {
            if (!webRtcNsEnabled) {
                applyWebRtcConfig(true);
            }
            // A filter error must not turn a healthy microphone into silence.
            output.accept(
                    processor.processStream(mono48k, MONO, MONO, filtered) == 0
                            ? filtered
                            : mono48k);
        }

        private byte[] borrowBuffer() {
            byte[] buf = bufferPool.poll();
            return buf != null ? buf : new byte[FRAME_BYTES];
        }

        private void recycleBuffer(byte[] buf) {
            if (buf != null && buf.length == FRAME_BYTES) {
                bufferPool.offer(buf);
            }
        }

        void close() {
            Thread toInterrupt;
            synchronized (audioLock) {
                if (closed) return;
                closed = true;
                aiQueue.clear();
                bufferPool.clear();
                toInterrupt = workerThread;
                workerThread = null;
                if (converter != null) converter.dispose();
                processor.dispose();
            }
            if (toInterrupt != null) {
                toInterrupt.interrupt();
            }
        }
    }
}
