package client.assistant;

import com.google.gson.JsonParser;
import com.sun.jna.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.BiConsumer;

/** Bundled Windows speech pack. Only the worker owns recognizers and calls the native API. */
public final class LocalSpeech implements AutoCloseable {
    public interface Api extends Library {
        void vosk_set_log_level(int level);
        Pointer vosk_model_new(String path);
        void vosk_model_free(Pointer model);
        Pointer vosk_recognizer_new(Pointer model, float rate);
        void vosk_recognizer_free(Pointer recognizer);
        int vosk_recognizer_accept_waveform(Pointer recognizer, byte[] bytes, int length);
        String vosk_recognizer_result(Pointer recognizer);
        String vosk_recognizer_partial_result(Pointer recognizer);
    }

    private static final String PACK = "voice-vn-0.4";
    private static final List<String> DLLS = List.of("libwinpthread-1.dll", "libgcc_s_seh-1.dll", "libstdc++-6.dll");

    private static Path directory() {
        String override = System.getProperty("mmr.voice.dir");
        if (override != null) return Path.of(override).toAbsolutePath().normalize();
        for (String folder : List.of("tools", ".tools")) {
            Path bundled = Path.of(folder, PACK).toAbsolutePath().normalize();
            if (Files.isDirectory(bundled)) return bundled;
        }
        return Path.of(System.getenv().getOrDefault("LOCALAPPDATA", System.getProperty("user.home")),
                "MiniMeetingRoom", PACK).toAbsolutePath();
    }

    public static boolean installed() {
        Path base = directory();
        return Files.isRegularFile(base.resolve("model/am/final.mdl"))
                && Files.isRegularFile(base.resolve("model/graph/HCLr.fst"))
                && Files.isRegularFile(base.resolve("libvosk.dll"))
                && DLLS.stream().allMatch(name -> Files.isRegularFile(base.resolve(name)));
    }

    private static final List<NativeLibrary> dependencies = new ArrayList<>();
    private static Api api;
    private static Pointer model;
    private static int users;
    private static synchronized void acquire() {
        Path base = directory();
        if (api == null) {
            for (String dll : DLLS)
                dependencies.add(NativeLibrary.getInstance(base.resolve(dll).toString()));
            api = Native.load(base.resolve("libvosk.dll").toString(), Api.class,
                    Map.of(Library.OPTION_STRING_ENCODING, "UTF-8"));
            api.vosk_set_log_level(-1);
        }
        if (model == null) model = Objects.requireNonNull(api.vosk_model_new(base.resolve("model").toString()));
        users++;
    }
    private static synchronized void release() {
        if (--users == 0) {
            api.vosk_model_free(model);
            model = null;
        }
    }

    private record Chunk(String speaker, byte[] pcm, int rate) {}
    private final BlockingQueue<Chunk> queue = new ArrayBlockingQueue<>(80);
    private final Thread worker;
    private volatile boolean stopped;
    public volatile boolean ready;

    public LocalSpeech(BiConsumer<Boolean,String> result, Runnable failed) {
        worker = Thread.ofPlatform().daemon().name("local-speech").start(() -> run(result, failed));
    }

    /** Never block a WebRTC thread. An empty speaker ID denotes our own live mic. */
    public void offer(String speaker, byte[] data, int bits, int rate, int channels, int frames) {
        if (!ready || stopped || data == null || bits != 16 || rate < 16000 || channels < 1 || frames < 1
                || frames > 4800 || data.length < frames * channels * 2 || queue.remainingCapacity() == 0) return;
        byte[] mono = new byte[frames * 2];
        for (int i = 0; i < mono.length; i += 2) {
            mono[i] = data[i * channels];
            mono[i+1] = data[i * channels + 1];
        }
        queue.offer(new Chunk(speaker, mono, rate));
    }

    private static final class Decoder {
        final Pointer recognizer;
        final int rate;
        long lastVoice, lastRead;
        String previous = "";
        Decoder(int rate) {
            this.rate = rate;
            recognizer = Objects.requireNonNull(api.vosk_recognizer_new(model, rate));
        }
    }

    private void run(BiConsumer<Boolean,String> result, Runnable failed) {
        Map<String, Decoder> decoders = new HashMap<>();
        try {
            acquire();
            ready = true;
            while (!stopped) {
                Chunk c = queue.take();
                long now = System.nanoTime() / 1_000_000;
                Decoder d = decoders.get(c.speaker);
                if (d != null && (now - d.lastVoice > 2500 || c.rate != d.rate)) {
                    api.vosk_recognizer_free(d.recognizer);
                    decoders.remove(c.speaker);
                    d = null;
                }
                boolean voiced = false;
                for (int i = 1; i < c.pcm.length; i += 8)
                    if (Math.abs((int)c.pcm[i]) >= 2) { voiced = true; break; }
                if (!voiced && (d == null || now - d.lastVoice > 1100)) continue;
                if (d == null) {
                    if (!c.speaker.isEmpty() && decoders.size() - (decoders.containsKey("") ? 1 : 0) >= 2) {
                        var idle = decoders.entrySet().stream().filter(e -> !e.getKey().isEmpty())
                                .min(Comparator.comparingLong(e -> e.getValue().lastVoice)).orElseThrow();
                        if (now - idle.getValue().lastVoice < 1100) continue;
                        api.vosk_recognizer_free(decoders.remove(idle.getKey()).recognizer);
                    }
                    d = new Decoder(c.rate);
                    decoders.put(c.speaker, d);
                }
                if (voiced) d.lastVoice = now;
                int state = api.vosk_recognizer_accept_waveform(d.recognizer, c.pcm, c.pcm.length);
                if (state < 0) throw new IllegalStateException();
                if (state == 0 && now - d.lastRead < 350) continue;
                d.lastRead = now;
                String json = state == 0 ? api.vosk_recognizer_partial_result(d.recognizer)
                        : api.vosk_recognizer_result(d.recognizer);
                String line = JsonParser.parseString(json).getAsJsonObject()
                        .get(state == 0 ? "partial" : "text").getAsString();
                if (!line.isBlank() && !line.equals(d.previous) && !stopped) result.accept(c.speaker.isEmpty(), line);
                d.previous = state == 0 ? line : "";
            }
        } catch (InterruptedException ignored) {
            Thread.currentThread().interrupt();
        } catch (RuntimeException | LinkageError error) {
            if (!stopped) failed.run();
        } finally {
            for (var d : decoders.values()) api.vosk_recognizer_free(d.recognizer);
            if (ready) release();
            ready = false;
            queue.clear();
        }
    }
    @Override public void close() {
        stopped = true;
        worker.interrupt();
    }
}
