package client.catchup;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/** Owned by one joined room, including its audio queues and playback clock. */
public final class CatchUpBuffer {
    public static final int WINDOW = 600_000;
    public record Page(long time, byte[] ogg, boolean quiet) {}
    public record Mark(long time, String label) {}
    private final ArrayDeque<Page> pages = new ArrayDeque<>();
    private final ArrayDeque<Mark> marks = new ArrayDeque<>();
    private long bytes;
    private boolean closed;
    public static long now() { return System.nanoTime() / 1_000_000; }

    public synchronized void add(Page page) {
        if (closed || page.ogg.length > 8192) return;
        expire(page.time);
        pages.add(page);
        bytes += page.ogg.length;
        while (pages.size() > 600 || bytes > 3_000_000) drop();
    }
    private void drop() { bytes -= pages.remove().ogg.length; }
    public synchronized void expire(long time) {
        while (!pages.isEmpty() && pages.peek().time < time - WINDOW) drop();
        while (!marks.isEmpty() && marks.peek().time < time - WINDOW) marks.remove();
    }
    public synchronized void mark(long time, String label) {
        if (closed) return;
        if (marks.size() >= 256) marks.remove();
        marks.add(new Mark(time, label));
    }
    public synchronized List<Mark> marks() { return List.copyOf(marks); }
    public synchronized long first() { return pages.isEmpty() ? -1 : pages.peek().time; }
    public synchronized long end() { return pages.isEmpty() ? -1 : pages.getLast().time + 1000; }
    public synchronized long bytes() { return bytes; }
    public synchronized Page next(long from) {
        for (var p : pages) if (p.time + 1000 > from) return p;
        return null;
    }
    public synchronized void clear() {
        closed = true;
        pages.clear();
        marks.clear();
        bytes = 0;
    }

    // WebRTC callbacks only copy a small block. A slow encoder cannot block a call.
    static final class Mixer {
        private static final class Source {
            final short[] samples = new short[9600]; // 200 ms at 48 kHz
            int read, size;
            volatile long last;
            synchronized void append(byte[] pcm, int rate, int channels, int frames, double gain) {
                last = now();
                int count = (int)Math.min(4800, frames * 48000L / rate);
                for (int i = 0; i < count; i++) {
                    int pos = (int)(i * (long)rate / 48000) * channels * 2;
                    int value = (short)((pcm[pos] & 255) | pcm[pos + 1] << 8);
                    if (channels == 2) value = (value + (short)((pcm[pos+2] & 255) | pcm[pos+3] << 8)) / 2;
                    if (size == samples.length) {
                        read = (read + 1) % samples.length;
                        size--;
                    }
                    samples[(read + size++) % samples.length] = (short)Math.clamp(
                            Math.round(value * gain), Short.MIN_VALUE, Short.MAX_VALUE);
                }
            }
            synchronized void take(int[] mix) {
                int length = Math.min(mix.length, size);
                for (int i = 0; i < length; i++) {
                    mix[i] += samples[read];
                    read = (read+1) % samples.length;
                }
                size -= length;
            }
        }
        final Map<Object, Source> sources = new ConcurrentHashMap<>();
        private final int[] mix = new int[960];
        void offer(Object id, byte[] pcm, int bits, int rate, int channels, int frames, double gain) {
            if (pcm == null || bits != 16 || rate < 8000 || channels < 1 || channels > 2 ||
                    frames <= 0 || frames > pcm.length / channels / 2 || gain <= 0) return;
            sources.computeIfAbsent(id, ignored -> new Source()).append(pcm, rate, channels, frames, gain);
        }
        boolean read(byte[] output) {
            Arrays.fill(mix, 0);
            long cutoff = now() - 1000;
            sources.forEach((key, source) -> {
                if (source.last > 0 && source.last < cutoff) sources.remove(key, source);
                else source.take(mix);
            });
            long energy = 0;
            for (int i = 0; i < mix.length; i++) {
                int value = Math.clamp(mix[i], Short.MIN_VALUE, Short.MAX_VALUE);
                energy += (long)value * value;
                output[2*i] = (byte)value;
                output[2*i+1] = (byte)(value >> 8);
            }
            return energy < mix.length * 150L * 150;
        }
    }
}
