package client.recording;

import java.util.*;
import java.util.concurrent.CopyOnWriteArrayList;

/** PCM tee: no device capture, no blocking encoder work on WebRTC callbacks. */
public final class RecordingAudio implements AutoCloseable {
    private static final List<RecordingAudio> listeners = new CopyOnWriteArrayList<>();
    private final Map<Object, ArrayDeque<short[]>> sources = new HashMap<>();
    private final Map<Object, Long> touched = new HashMap<>();
    public RecordingAudio() { listeners.add(this); }
    public static void offer(Object source, byte[] data, int bits, int rate, int channels, int frames, double gain) {
        if (listeners.isEmpty() || bits != 16 || rate <= 0 || channels < 1 || frames < 1 || data.length < frames * channels * 2) return;
        int count = Math.min(9600, (int)((long)frames * 48000 / rate));
        short[] stereo = new short[count * 2];
        for (int f = 0; f < count; f++) for (int c = 0; c < 2; c++) {
            int at = (Math.min(frames - 1, (int)((long)f * rate / 48000)) * channels + Math.min(c, channels - 1)) * 2;
            short value = (short)((data[at] & 255) | data[at + 1] << 8);
            stereo[f * 2 + c] = (short)Math.clamp(Math.round(value * gain), Short.MIN_VALUE, Short.MAX_VALUE);
        }
        for (var listener : listeners) listener.append(source, stereo);
    }
    private synchronized void append(Object id, short[] data) {
        touched.put(id, System.nanoTime());
        var queue = sources.computeIfAbsent(id, k -> new ArrayDeque<>());
        int queued = queue.stream().mapToInt(chunk -> chunk.length).sum();
        while (!queue.isEmpty() && (queue.size() >= 20 || queued + data.length > 19200)) {
            queued -= queue.remove().length; offsets.put(id, 0);
        }
        queue.add(data);
    }
    private final Map<Object, Integer> offsets = new HashMap<>();
    public synchronized byte[] mix() {
        long cutoff = System.nanoTime() - 500_000_000L;
        touched.entrySet().removeIf(entry -> {
            if (entry.getValue() >= cutoff) return false;
            sources.remove(entry.getKey()); offsets.remove(entry.getKey()); return true;
        });
        int[] sum = new int[960];
        for (var entry : sources.entrySet()) {
            var q = entry.getValue(); int pos = offsets.getOrDefault(entry.getKey(), 0), out = 0;
            while (out < sum.length && !q.isEmpty()) {
                var chunk = q.peek();
                int n = Math.min(sum.length - out, chunk.length - pos);
                for (int i = 0; i < n; i++) sum[out++] += chunk[pos++];
                if (pos == chunk.length) { q.poll(); pos = 0; }
            }
            offsets.put(entry.getKey(), pos);
        }
        byte[] pcm = new byte[1920];
        for (int i = 0; i < sum.length; i++) {
            int v = Math.clamp(sum[i], Short.MIN_VALUE, Short.MAX_VALUE);
            pcm[i * 2] = (byte)v; pcm[i * 2 + 1] = (byte)(v >> 8);
        }
        return pcm;
    }
    @Override public synchronized void close() { listeners.remove(this); sources.clear(); offsets.clear(); touched.clear(); }
}
