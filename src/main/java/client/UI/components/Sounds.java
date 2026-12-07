package client.UI.components;

import javax.sound.sampled.AudioFormat;
import javax.sound.sampled.AudioSystem;
import javax.sound.sampled.SourceDataLine;
import javax.sound.sampled.DataLine;
import javax.sound.sampled.Mixer;
import java.util.EnumMap;
import java.util.Locale;
import java.util.function.Supplier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Synthesizes short UI notification tones without requiring javafx-media. */
public final class Sounds {
    public enum Kind {
        CHAT(880, 90),
        FILE(660, 140),
        REACTION(1040, 60),
        HAND(520, 160);

        final int hz;
        final int ms;

        Kind(int hz, int ms) {
            this.hz = hz;
            this.ms = ms;
        }
    }

    private static final ExecutorService POOL =
            Executors.newSingleThreadExecutor(
                    r -> {
                        Thread t = new Thread(r, "ui-sound");
                        t.setDaemon(true);
                        return t;
                    });
    private static volatile boolean enabled = true;
    private static final EnumMap<Kind, Long> lastPlayed = new EnumMap<>(Kind.class);
    private static volatile Supplier<String> output = () -> null;

    public static void output(Supplier<String> speakerName) { output = speakerName; }

    private Sounds() {}

    public static void enabled(boolean value) {
        enabled = value;
    }

    public static boolean isEnabled() {
        return enabled;
    }

    public static synchronized void play(Kind kind) {
        long now = System.nanoTime();
        if (!enabled || now - lastPlayed.getOrDefault(kind, now - 1_000_000_000L) < 250_000_000L) return;
        lastPlayed.put(kind, now);
        POOL.execute(
                () -> {
                    if (!enabled) return;
                    try {
                        AudioFormat format = new AudioFormat(44100, 16, 1, true, false);
                        int samples = 44100 * kind.ms / 1000;
                        byte[] pcm = new byte[samples * 2];
                        for (int i = 0; i < samples; i++) {
                            double env = 1.0 - (double) i / samples;
                            short sample =
                                    (short)
                                            (Math.sin(2 * Math.PI * kind.hz * i / 44100.0)
                                                    * 7000
                                                    * env);
                            pcm[2 * i] = (byte) sample;
                            pcm[2 * i + 1] = (byte) (sample >> 8);
                        }
                        try (SourceDataLine line = openLine(format, output.get())) {
                            line.open(format);
                            line.start();
                            line.write(pcm, 0, pcm.length);
                            line.drain();
                        }
                    } catch (Exception failure) {
                        System.err.println("[Sounds] Không phát được âm báo: " + failure.getClass().getSimpleName());
                    }
                });
    }

    private static SourceDataLine openLine(AudioFormat format, String name) throws Exception {
        if (name != null && !name.isBlank()) {
            var info = new DataLine.Info(SourceDataLine.class, format);
            String wanted = name.toLowerCase(Locale.ROOT);
            for (Mixer.Info candidate : AudioSystem.getMixerInfo()) {
                String actual = candidate.getName().toLowerCase(Locale.ROOT);
                if (actual.contains(wanted) || wanted.contains(actual)) {
                    Mixer mixer = AudioSystem.getMixer(candidate);
                    if (mixer.isLineSupported(info)) return (SourceDataLine) mixer.getLine(info);
                }
            }
        }
        return AudioSystem.getSourceDataLine(format);
    }
}
