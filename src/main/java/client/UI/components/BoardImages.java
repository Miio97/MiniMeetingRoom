package client.UI.components;

import client.UI.SceneManager;
import client.filetransfer.FileTransferClient;
import client.meeting.MeetingSession;
import javafx.application.Platform;
import javafx.scene.image.Image;
import javafx.stage.Window;
import java.io.IOException;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Consumer;

/** Shares temporary image files with peers for the lifetime of the meeting. */
public final class BoardImages implements AutoCloseable {
    public record Uploaded(String fileId, int width, int height) {}
    private final MeetingSession session;
    private final Window owner;
    private final String identity;
    private final long room;
    private final ThreadPoolExecutor worker = new ThreadPoolExecutor(2, 2, 0, TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(12), Thread.ofPlatform().daemon().name("board-images-", 0).factory());
    private final Map<String, Image> cache = new ConcurrentHashMap<>();
    private final Set<String> requested = ConcurrentHashMap.newKeySet();
    private final Set<FileTransferClient.Cancellation> transfers = ConcurrentHashMap.newKeySet();
    private volatile boolean closed;

    private final FileTransferClient storage;
    private final String token;

    public BoardImages(SceneManager manager) { this(manager, false); }

    /** Notes use the server-backed transport so browser and desktop share one file ID. */
    public BoardImages(SceneManager manager, boolean notes) {
        storage = notes ? manager.fileTransferClient() : null;
        token = notes ? manager.sessionToken() : null;
        session = manager.sfuSession(); owner = manager.stage();
        room = manager.serverRoom().id(); identity = session.snapshot().roomId();
    }

    public CompletableFuture<Uploaded> upload(Image image) {
        boolean stored = storage != null || session.serverFiles();
        if (stored && !session.fileBackup())
            return CompletableFuture.failedFuture(new IOException("Quản trị viên đã tắt lưu ảnh trên máy chủ."));
        if (closed || !FilePanel.confirmShare(owner, storage == null ? "ảnh bảng trắng" : "ảnh ghi chú", stored, null))
            return CompletableFuture.failedFuture(new IOException("Đã hủy chia sẻ ảnh."));
        var result = new CompletableFuture<Uploaded>();
        try { worker.execute(() -> {
            Path temporary = null;
            var cancel = new FileTransferClient.Cancellation(); transfers.add(cancel);
            try {
                if (closed) throw new IOException("Đã đóng bảng trắng.");
                var prepared = BoardImageCodec.prepare(image);
                temporary = Files.createTempFile("bang-trang-", "." + prepared.extension());
                Files.write(temporary, prepared.bytes());
                common.filetransfer.FileMetadata file;
                if (storage != null) {
                    var upload = storage.prepareUpload(room, temporary, UUID.randomUUID(), cancel, null);
                    file = storage.upload(token, upload.inMeeting(identity), cancel, null);
                } else {
                    var files = session.peerFiles(identity);
                    var upload = files.prepareUpload(room, temporary, UUID.randomUUID(), cancel, null);
                    temporary = null;
                    file = files.uploadOwned(upload, cancel, null);
                }
                if (closed) throw new IOException("Đã đóng bảng trắng.");
                String id = Long.toString(file.id());
                cache.put(id, BoardImageCodec.decode(prepared.bytes()));
                result.complete(new Uploaded(id, prepared.width(), prepared.height()));
            } catch (Exception failure) { result.completeExceptionally(failure); }
            finally { cancel.close(); transfers.remove(cancel); delete(temporary); }
        }); } catch (RejectedExecutionException busy) { result.completeExceptionally(new IOException("Đang tải nhiều ảnh. Hãy thử lại sau.")); }
        return result;
    }

    public Image get(String id, Runnable redraw, Consumer<String> error) {
        Image ready = cache.get(id);
        if (ready != null || closed || !requested.add(id)) return ready;
        try { worker.execute(() -> {
            Path directory = null;
            var cancel = new FileTransferClient.Cancellation(); transfers.add(cancel);
            try {
                if (closed || !id.matches("[1-9][0-9]{0,18}")) return;
                var matches = storage != null
                        ? storage.listFiles(token, room, Long.parseLong(id)-1, cancel)
                        : session.peerFiles(identity).listFiles(Long.parseLong(id)-1, cancel);
                var metadata = matches.stream()
                        .filter(f -> Long.toString(f.id()).equals(id)).findFirst()
                        .orElseThrow(() -> new IOException("Không tìm thấy ảnh trong phòng."));
                if (metadata.sizeBytes() > BoardImageCodec.MAX_BYTES) throw new IOException("Ảnh vượt giới hạn bảng trắng.");
                directory = Files.createTempDirectory("mmr-board-");
                Path destination = directory.resolve("image");
                if (storage != null) storage.download(token, metadata, destination, cancel, null);
                else session.peerFiles(identity).download(metadata, destination, cancel, null);
                var image = BoardImageCodec.decode(Files.readAllBytes(destination));
                if (!closed) { cache.put(id, image); Platform.runLater(redraw); }
            } catch (Exception failure) {
                if (!closed) Platform.runLater(() -> error.accept("Không tải được ảnh: " + failure.getMessage()));
            } finally {
                cancel.close(); transfers.remove(cancel);
                if (directory != null) {
                    try (var children = Files.newDirectoryStream(directory)) { for (Path path : children) delete(path); }
                    catch (IOException ignored) {}
                    delete(directory);
                }
            }
        }); } catch (RejectedExecutionException busy) { requested.remove(id); }
        return null;
    }

    public void retain(Set<String> ids) { cache.keySet().retainAll(ids); requested.retainAll(ids); }
    public void retryFailed() { requested.removeIf(id -> !cache.containsKey(id)); }

    private static void delete(Path path) { if (path != null) try { Files.deleteIfExists(path); } catch (IOException ignored) {} }
    @Override public void close() { closed = true; transfers.forEach(FileTransferClient.Cancellation::cancel); worker.shutdownNow(); cache.clear(); }
}
