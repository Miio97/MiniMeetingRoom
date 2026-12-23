package client.recording;

import java.io.*;
import java.net.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import java.util.function.Consumer;

/** Two local raw streams into FFmpeg. At most one pending video frame. */
public final class DesktopRecorder implements AutoCloseable {
    private final RecordingProfile profile;
    private RecordingAudio audio = new RecordingAudio();
    private final AtomicReference<byte[]> frame = new AtomicReference<>();
    private final AtomicBoolean stopped = new AtomicBoolean();
    private final List<Socket> sockets = new CopyOnWriteArrayList<>();
    private final ExecutorService workers = Executors.newCachedThreadPool(Thread.ofPlatform().daemon().name("meeting-recorder-", 0).factory());
    private final CompletableFuture<Void> ready = new CompletableFuture<>();
    private final CompletableFuture<Void> firstFrame = new CompletableFuture<>();
    private final CompletableFuture<Path> complete = new CompletableFuture<>();
    private final AtomicInteger connected = new AtomicInteger();
    private final AtomicLong videoWritten = new AtomicLong(), audioWritten = new AtomicLong();
    private volatile String encoderMessages = "";
    long videoFramesWritten() { return videoWritten.get(); }
    long audioBlocksWritten() { return audioWritten.get(); }
    private final Process encoder;
    private final ServerSocket videoPort, audioPort;
    private final Consumer<String> failure;
    private long startNanos, pausedAt;
    public final Path destination;

    public static Path ffmpeg() {
        return FfmpegLocator.find("ffmpeg.exe")
                .orElseThrow(() -> new IllegalStateException(
                        "Không tìm thấy FFmpeg. Hãy đặt ffmpeg.exe vào thư mục tools của client rồi bấm Ghi hình lại."));
    }
    public DesktopRecorder(Path destination, RecordingProfile profile, Consumer<String> failure) throws IOException {
        this.profile = profile; this.destination = destination; this.failure = failure;
        Path executable;
        try { executable = ffmpeg(); } catch (RuntimeException e) { audio.close(); throw e; }
        videoPort = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"));
        audioPort = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"));
        videoPort.setSoTimeout(15000); audioPort.setSoTimeout(15000);
        var command = new ArrayList<>(List.of(executable.toString(), "-hide_banner", "-loglevel", "error", "-nostdin", "-n",
                "-probesize", "32", "-analyzeduration", "0", "-fpsprobesize", "0", "-thread_queue_size", "8", "-f", "rawvideo", "-pixel_format", "bgra", "-video_size", profile.width + "x" + profile.height,
                "-framerate", "" + profile.fps, "-i", "tcp://127.0.0.1:" + videoPort.getLocalPort(),
                "-probesize", "32", "-analyzeduration", "0", "-thread_queue_size", "32", "-f", "s16le", "-ar", "48000", "-ac", "2", "-i", "tcp://127.0.0.1:" + audioPort.getLocalPort(),
                "-c:v", "libx264", "-preset", "veryfast", "-bf", "0", "-threads", "2", "-pix_fmt", "yuv420p", "-b:v", "" + profile.bitrate,
                "-maxrate", "" + profile.bitrate * 2, "-bufsize", "" + profile.bitrate * 2, "-g", "" + profile.fps * 2,
                "-c:a", "aac", "-b:a", "96k", "-movflags", "+frag_keyframe+empty_moov+default_base_moof", "-shortest", destination.toAbsolutePath().toString()));
        try { encoder = new ProcessBuilder(command).redirectOutput(ProcessBuilder.Redirect.DISCARD).start(); }
        catch (IOException e) { videoPort.close(); audioPort.close(); audio.close(); workers.shutdownNow(); throw e; }
        workers.submit(() -> pump(videoPort, true));
        workers.submit(() -> pump(audioPort, false));
        workers.submit(() -> {
            try (var log = encoder.getErrorStream()) {
                // Drain stderr without retaining an unbounded process log.
                byte[] buffer = new byte[2048];
                for (int count; (count = log.read(buffer)) >= 0;) {
                    String tail = encoderMessages + new String(buffer, 0, count, java.nio.charset.StandardCharsets.UTF_8);
                    encoderMessages = tail.substring(Math.max(0, tail.length() - 2048));
                }
                int exit = encoder.waitFor();
                if (!stopped.get()) fail("Bộ mã hóa đã dừng (" + exit + "). Kiểm tra dung lượng lưu.");
            } catch (Exception e) { if (!stopped.get()) fail("Không đọc được trạng thái bộ ghi."); }
        });
    }
    public CompletableFuture<Void> ready() { return ready.orTimeout(18, TimeUnit.SECONDS); }
    public CompletableFuture<Path> completion() { return complete; }
    public void frame(byte[] bgra) {
        if (bgra == null || bgra.length != profile.width * profile.height * 4)
            throw new IllegalArgumentException("Kích thước khung ghi không hợp lệ.");
        if (!stopped.get()) { frame.set(bgra); firstFrame.complete(null); }
    }
    public synchronized boolean isPaused() { return pausedAt != 0; }
    public synchronized void pause() {
        if (stopped.get() || isPaused()) return;
        pausedAt = System.nanoTime();
        audio.close();
    }
    public synchronized void resume(byte[] freshFrame) {
        if (stopped.get() || !isPaused()) return;
        frame(freshFrame);
        audio = new RecordingAudio();
        if (startNanos != 0) startNanos += System.nanoTime() - pausedAt;
        pausedAt = 0;
        notifyAll();
    }

    // Both streams share a clock that excludes pauses. Socket writes stay outside this lock.
    private synchronized byte[] nextBlock(boolean video, long index) throws IOException, InterruptedException {
        long step = video ? 1_000_000_000L / profile.fps : 10_000_000L;
        while (!stopped.get()) {
            if (isPaused()) { wait(); continue; }
            long delay = startNanos + index * step - System.nanoTime();
            if (delay > 0) { TimeUnit.NANOSECONDS.timedWait(this, delay); continue; }
            if (delay < -2_000_000_000L) throw new IOException("Encoder backlog");
            return video ? frame.get() : audio.mix();
        }
        return null;
    }
    private void pump(ServerSocket port, boolean video) {
        try (port; Socket socket = port.accept()) {
            sockets.add(socket);
            socket.setSendBufferSize(4 * 1024 * 1024);
            socket.setTcpNoDelay(true);
            var out = socket.getOutputStream();
            if (connected.incrementAndGet() == 2) {
                synchronized (this) { startNanos = isPaused() ? pausedAt : System.nanoTime(); }
                ready.complete(null);
            }
            // Video must flow while FFmpeg probes its first input, before it opens audio.
            long index = 0;
            if (video) {
                // Do not declare a recorder ready while it is only encoding a synthetic black frame.
                firstFrame.get(10, TimeUnit.SECONDS);
                out.write(frame.get()); videoWritten.incrementAndGet(); ready.get(18, TimeUnit.SECONDS); index = 1;
            }
            byte[] block;
            while ((block = nextBlock(video, index)) != null) {
                out.write(block);
                (video ? videoWritten : audioWritten).incrementAndGet();
                index++;
            }
            socket.shutdownOutput();
        } catch (Exception e) { if (!stopped.get()) fail("Ghi hình bị gián đoạn. Kiểm tra FFmpeg và dung lượng đĩa."); }
    }
    private void fail(String reason) {
        ready.completeExceptionally(new IOException(reason));
        if (!stopped.get()) { failure.accept(reason); close(); }
    }
    public synchronized long elapsedSeconds() {
        return startNanos == 0 ? 0 : ((isPaused() ? pausedAt : System.nanoTime()) - startNanos) / 1_000_000_000L;
    }
    @Override public void close() {
        if (!stopped.compareAndSet(false, true)) return;
        firstFrame.completeExceptionally(new IOException("Đã dừng ghi hình."));
        ready.completeExceptionally(new IOException("Đã dừng ghi hình."));
        synchronized (this) { audio.close(); notifyAll(); }
        try { videoPort.close(); } catch (IOException ignored) { }
        try { audioPort.close(); } catch (IOException ignored) { }
        // Application.stop() can run without a window close request. Keep the JVM alive
        // for the bounded flush even if the FX thread has already stopped.
        Thread.ofPlatform().daemon(false).name("meeting-recorder-save").start(() -> {
            try {
                if (!encoder.waitFor(15, TimeUnit.SECONDS)) { encoder.destroyForcibly(); throw new IOException("Hết thời gian hoàn tất bản ghi."); }
                if (encoder.exitValue() != 0 || !Files.isRegularFile(destination) || Files.size(destination) == 0)
                    throw new IOException("Bản ghi chưa hoàn tất. " + encoderMessages);
                complete.complete(destination);
            } catch (Exception e) { if (e instanceof InterruptedException) Thread.currentThread().interrupt(); encoder.destroyForcibly(); complete.completeExceptionally(e); }
            finally {
                for (var socket : sockets) try { socket.close(); } catch (IOException ignored) { }
                frame.set(null); workers.shutdown();
            }
        });
    }
}
