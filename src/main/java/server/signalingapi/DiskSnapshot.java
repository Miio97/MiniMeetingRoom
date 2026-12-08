package server.signalingapi;

import com.google.gson.Gson;
import common.signaling.SignalException;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.concurrent.*;

/** An immutable piece of live-room data. A failed or backlogged spill keeps its RAM copy. */
final class DiskSnapshot<T> implements AutoCloseable {
    private static final Gson JSON = new Gson();
    private static final ExecutorService WRITER = new ThreadPoolExecutor(0, 1, 30, TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(64), Thread.ofPlatform().daemon().name("room-cache-io").factory());
    private final Class<T> type;
    private T memory;
    private FileChannel file;
    private boolean closed;
    private final CompletableFuture<Void> written = new CompletableFuture<>();

    DiskSnapshot(T detached, Class<T> type) {
        this.type = type;
        memory = detached;
        try {
            WRITER.execute(() -> persist(detached));
        } catch (RejectedExecutionException busy) {
            written.complete(null);
        }
    }

    private void persist(T detached) {
        FileChannel channel = null;
        try {
            synchronized (this) { if (closed) return; }
            var bytes = ByteBuffer.wrap(JSON.toJson(detached).getBytes(StandardCharsets.UTF_8));
            Path path = Files.createTempFile("mmr-room-", ".cache");
            try {
                channel = FileChannel.open(path, StandardOpenOption.READ, StandardOpenOption.WRITE,
                        StandardOpenOption.DELETE_ON_CLOSE);
            } catch (IOException | RuntimeException failure) {
                Files.deleteIfExists(path);
                throw failure;
            }
            while (bytes.hasRemaining()) channel.write(bytes);
            synchronized (this) {
                if (!closed) {
                    file = channel;
                    channel = null;
                    memory = null;
                }
            }
        } catch (IOException | RuntimeException unavailable) {
            // memory remains authoritative until the entire file is written.
        } finally {
            closeFile(channel);
            written.complete(null);
        }
    }

    T read() throws SignalException {
        written.join();
        FileChannel source;
        synchronized (this) {
            if (closed) throw new SignalException("ROOM_CLOSED");
            if (memory != null) return memory;
            source = file;
        }
        try {
            var bytes = ByteBuffer.allocate(Math.toIntExact(source.size()));
            while (bytes.hasRemaining())
                if (source.read(bytes, bytes.position()) < 0) throw new IOException("Incomplete room cache");
            return JSON.fromJson(StandardCharsets.UTF_8.decode(bytes.flip()).toString(), type);
        } catch (IOException | RuntimeException failure) {
            synchronized (this) {
                throw new SignalException(closed ? "ROOM_CLOSED" : "STORAGE_ERROR");
            }
        }
    }

    @Override public synchronized void close() {
        closed = true;
        memory = null;
        FileChannel discarded = file;
        if (discarded != null) CompletableFuture.runAsync(() -> closeFile(discarded));
        file = null;
    }

    private static void closeFile(FileChannel channel) {
        if (channel != null) try { channel.close(); } catch (IOException ignored) {}
    }
}
