package client.catchup;

import client.recording.DesktopRecorder;
import java.io.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.locks.LockSupport;
import java.util.function.*;
import javax.sound.sampled.*;
import static client.catchup.CatchUpBuffer.*;

/** FFmpeg uses anonymous pipes. One encoder per capturing room, a decoder only while listening. */
public final class OpusReplay implements AutoCloseable {
    public final CatchUpBuffer buffer = new CatchUpBuffer();
    private final Consumer<String> error;
    private volatile Capture capture;
    private volatile Player player;
    private volatile byte[] header;
    byte[] headerForPlayback() { return header; }
    public volatile double volume = .9;
    public volatile long cursor;
    public volatile boolean caughtUp;

    public OpusReplay(Consumer<String> error) { this.error = error; }
    public void offer(Object id, byte[] pcm, int bits, int rate, int channels, int frames, double gain) {
        var c = capture;
        if (c != null) c.mixer.offer(id, pcm, bits, rate, channels, frames, gain);
    }
    public void capturing(boolean enabled) {
        if (enabled == (capture != null)) return;
        if (enabled) {
            var next = new Capture();
            capture = next;
            next.start();
        } else {
            var old = capture;
            capture = null;
            old.stop();
        }
    }
    public void pause() {
        var old = player;
        player = null;
        if (old != null) old.stop();
        caughtUp = false;
    }
    public void play(long from, double speed, boolean trim, String device) {
        pause();
        cursor = Math.max(buffer.first(), from);
        var next = new Player(cursor, speed, trim, device);
        player = next;
        next.start();
    }
    public boolean playing() { return player != null; }
    @Override public void close() {
        pause();
        capturing(false);
        buffer.clear();
        header = null;
    }

    private abstract class Job {
        volatile Process process;
        volatile boolean stopped;
        abstract Process open() throws Exception;
        abstract void feed(OutputStream stream) throws Exception;
        abstract void consume(InputStream stream) throws Exception;
        void start() {
            Thread.ofPlatform().daemon().name("catchup-pipe").start(() -> {
                try {
                    if (stopped) return;
                    process = open();
                    if (stopped) return;
                    Thread.ofPlatform().daemon().name("catchup-feed").start(() -> {
                        try (var out = process.getOutputStream()) { feed(out); }
                        catch (Exception e) { if (!stopped) process.destroyForcibly(); }
                    });
                    try (var in = process.getInputStream()) { consume(in); }
                    if (!stopped && process.waitFor() != 0) throw new IOException();
                } catch (Exception failure) {
                    if (!stopped) error.accept("Không thể xử lý nghe bù. Kiểm tra FFmpeg và loa.");
                } finally {
                    stop();
                }
            });
        }
        void stop() {
            stopped = true;
            if (process != null && process.isAlive()) process.destroyForcibly();
        }
    }
    static Process pipe(String... args) throws IOException {
        var cmd = new ArrayList<>(List.of(DesktopRecorder.ffmpeg().toString(), "-nostdin", "-v","error"));
        cmd.addAll(List.of(args));
        return new ProcessBuilder(cmd).redirectError(ProcessBuilder.Redirect.DISCARD).start();
    }

    private final class Capture extends Job {
        final CatchUpBuffer.Mixer mixer = new CatchUpBuffer.Mixer();
        record Stamp(long time, boolean quiet) {}
        final BlockingQueue<Stamp> stamps = new ArrayBlockingQueue<>(8);
        @Override Process open() throws IOException {
            return pipe("-f","s16le","-ar","48000","-ac","1","-probesize","32","-analyzeduration","0",
                    "-i","pipe:0","-c:a","libopus","-b:a","32000","-vbr","off","-frame_duration","20",
                    "-page_duration","1000000","-flush_packets","1","-f","ogg","pipe:1");
        }
        @Override void feed(OutputStream out) throws Exception {
            byte[] block = new byte[1920];
            long deadline = now();
            while (!stopped) {
                long start = deadline;
                int quiet = 0;
                for (int i=0; i<50 && !stopped; i++) {
                    if (mixer.read(block)) quiet++;
                    out.write(block);
                    deadline += 20;
                    LockSupport.parkNanos((deadline - now()) * 1_000_000);
                }
                if (stopped) break;
                stamps.add(new Stamp(start, quiet == 50));
                if (now() - deadline > 250) {
                    buffer.mark(now(), "Gián đoạn");
                    deadline = now();
                }
            }
        }
        @Override void consume(InputStream in) throws Exception {
            byte[] first = page(in), tags = page(in);
            byte[] init = Arrays.copyOf(first, first.length + tags.length);
            System.arraycopy(tags, 0, init, first.length, tags.length);
            if (!stopped) header = init;
            while (!stopped) {
                byte[] audio = page(in);
                var stamp = stamps.poll(2,TimeUnit.SECONDS);
                if (stamp == null) throw new IOException();
                if (!stopped && capture == this) buffer.add(new Page(stamp.time, audio, stamp.quiet));
            }
        }
    }

    static byte[] page(InputStream in) throws IOException {
        var data = new DataInputStream(in);
        byte[] base = new byte[27];
        data.readFully(base);
        if (base[0]!='O' || base[1]!='g' || base[2]!='g' || base[3]!='S') throw new IOException();
        int segments = base[26] & 255;
        byte[] lengths = new byte[segments];
        data.readFully(lengths);
        int size = 0;
        for (byte value : lengths) size += value & 255;
        if (size > 8192) throw new IOException();
        byte[] result = Arrays.copyOf(base,27+segments+size);
        System.arraycopy(lengths,0,result,27,segments);
        data.readFully(result,27+segments,size);
        return result;
    }

    // Restore a continuous Ogg timeline after seeking, removing silence or reopening the encoder.
    static byte[] numbered(byte[] source, byte[] init, int index) {
        byte[] page = source.clone();
        var fields = java.nio.ByteBuffer.wrap(page).order(java.nio.ByteOrder.LITTLE_ENDIAN);
        fields.putLong(6, (index + 1L) * 48000);
        System.arraycopy(init,14,page,14,4);
        fields.putInt(18,index + 2);
        fields.putInt(22,0);
        int crc = 0;
        for (byte b : page) {
            crc ^= b << 24;
            for (int i=0; i<8; i++) crc = (crc << 1) ^ (crc < 0 ? 0x04c11db7 : 0);
        }
        fields.putInt(22,crc);
        return page;
    }
    static Process decoder(double speed) throws IOException {
        String filter = speed <= 2 ? "atempo="+speed : "atempo=2,atempo="+speed/2;
        return pipe("-probesize","32","-analyzeduration","0","-f","ogg","-i","pipe:0",
                "-af",filter,"-ac","1","-ar","48000","-f","s16le","-flush_packets","1","pipe:1");
    }
    private final class Player extends Job {
        final BlockingQueue<Long> times = new ArrayBlockingQueue<>(5);
        final double speed;
        final boolean trim;
        final String speaker;
        final long from;
        volatile SourceDataLine line;
        volatile long skippedTo;
        Player(long from, double speed, boolean trim, String speaker) {
            this.from=from; this.speed=speed; this.trim=trim; this.speaker=speaker;
        }
        @Override Process open() throws IOException { return decoder(speed); }
        @Override void feed(OutputStream out) throws Exception {
            var init = headerForPlayback();
            if (init == null) return;
            out.write(init);
            long pos = from;
            int i = 0, quiet = 0;
            while (!stopped) {
                var p = buffer.next(pos);
                if (p == null) {
                    // Read-ahead can reach the edge several seconds before the speaker.
                    // Keep the decoder open while there is queued audio to play.
                    if (capture != null && times.size() > 1 && skippedTo < pos) {
                        Thread.sleep(50);
                        continue;
                    }
                    return;
                }
                pos = p.time() + 1000;
                quiet = p.quiet() ? quiet+1 : 0;
                if (trim && quiet > 1) { skippedTo = pos; continue; }
                while (!stopped && !times.offer(p.time(),100,TimeUnit.MILLISECONDS)) { /* bounded read ahead */ }
                if (stopped) return;
                out.write(numbered(p.ogg(),init,i++));
                out.flush();
            }
        }
        @Override void consume(InputStream in) throws Exception {
            var format = new AudioFormat(48000,16,1,true,false);
            var speakerLine = outputLine(format, speaker);
            try {
                speakerLine.open(format, 9600);
                line = speakerLine;
                speakerLine.start();
                byte[] samples = new byte[1920];
                double offset = 1000;
                long base = from;
                int length;
                while (!stopped && (length = in.readNBytes(samples,0,samples.length)) > 0) {
                    if (offset >= 1000) {
                        var next = times.poll();
                        if (next != null) { base = next; offset -= 1000; }
                    }
                    double gain = volume;
                    for (int i=0; i+1<length; i+=2) {
                        int v = (int)((short)((samples[i]&255) | samples[i+1]<<8) * gain);
                        samples[i]=(byte)v;
                        samples[i+1]=(byte)(v >> 8);
                    }
                    if (base + offset >= from && !stopped) speakerLine.write(samples,0,length);
                    offset += speed * length / 96;
                    if (player == this) cursor = Math.max(from, base + (long)offset);
                }
                if (!stopped) {
                    speakerLine.drain();
                    if (process.waitFor() != 0) throw new IOException();
                    if (player == this) {
                        cursor = Math.max(cursor, skippedTo);
                        caughtUp = true;
                    }
                }
            } finally {
                speakerLine.stop();
                speakerLine.flush();
                speakerLine.close();
                line = null;
            }
        }
        @Override void stop() {
            super.stop();
            var current = line;
            if (current != null) current.flush();
        }
    }
    private static SourceDataLine outputLine(AudioFormat format, String name) throws LineUnavailableException {
        if (name != null && !name.isBlank()) {
            var info = new DataLine.Info(SourceDataLine.class, format);
            for (var device : AudioSystem.getMixerInfo()) {
                if (device.getName().toLowerCase(Locale.ROOT).contains(name.toLowerCase(Locale.ROOT))
                        && AudioSystem.getMixer(device).isLineSupported(info))
                    return (SourceDataLine) AudioSystem.getMixer(device).getLine(info);
            }
        }
        return AudioSystem.getSourceDataLine(format);
    }
}
