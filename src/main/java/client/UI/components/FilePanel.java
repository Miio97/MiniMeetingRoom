package client.UI.components;

import client.UI.SceneManager;
import client.UI.VietnamTime;
import client.filetransfer.FileTransferClient;
import client.filetransfer.FileTransferClient.Cancellation;
import client.filetransfer.FileTransferClient.Progress;
import client.filetransfer.PeerFileClient;
import client.meeting.MeetingSession;

import common.filetransfer.FileMetadata;
import common.filetransfer.TransferException;

import javafx.application.Platform;
import javafx.geometry.Insets;
import javafx.scene.control.*;
import javafx.scene.layout.*;
import javafx.stage.FileChooser;
import javafx.stage.Window;

import java.io.File;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

/** Room file announcements and downloads directly from the sharing participant. */
public final class FilePanel extends BorderPane implements AutoCloseable {
    private final SceneManager manager;
    private final MeetingSession session;
    private final String roomIdentity;
    private final long roomId;
    private final Consumer<FileMetadata> onNewFile;
    private final VBox list = new VBox(12);
    private final Label status = Ui.label("Đang lấy danh sách tệp…", "caption");
    private record FileKey(long id, boolean rtc) {}
    private final Map<FileKey, TransferRow> files = new HashMap<>();
    private final Set<TransferRow> transfers = new HashSet<>();
    private final ThreadPoolExecutor workers =
            new ThreadPoolExecutor(
                    3,
                    3,
                    0,
                    TimeUnit.MILLISECONDS,
                    new ArrayBlockingQueue<>(8),
                    runnable -> daemon(runnable, "mini-meeting-files"),
                    new ThreadPoolExecutor.AbortPolicy());
    private final ExecutorService events =
            Executors.newSingleThreadExecutor(
                    runnable -> daemon(runnable, "mini-meeting-file-events"));
    private final Cancellation eventCancellation = new Cancellation();
    private final AtomicBoolean refreshNeeded = new AtomicBoolean();
    private final AtomicBoolean refreshing = new AtomicBoolean();
    private final Runnable stopWatching;
    private volatile boolean disposed;
    private boolean primed;

    public FilePanel(SceneManager manager) {
        this(manager, file -> {});
    }

    public FilePanel(SceneManager manager, Consumer<FileMetadata> onNewFile) {
        this.manager = manager;
        this.onNewFile = Objects.requireNonNull(onNewFile);
        session = manager.hasVideoRoom() ? manager.sfuSession() : null;
        roomId = manager.serverRoom().id();
        var room = session == null ? null : session.snapshot();
        roomIdentity = room == null ? null : room.roomId();
        list.setPadding(new Insets(16));
        setCenter(Ui.scroll(list));
        boolean rtc = session != null && session.rtcFiles();
        Button send = Ui.button(rtc ? "Chia sẻ trực tiếp" : "+  Gửi tệp", "primary", () -> chooseUpload(rtc));
        send.setMaxWidth(Double.MAX_VALUE);
        VBox bottom = Ui.column(8, send, status);
        if (rtc && session.serverFiles()) bottom.getChildren().add(1,
                Ui.button("Lưu tệp lên server", "small-button", () -> chooseUpload(false)));
        bottom.setPadding(new Insets(12));
        setBottom(bottom);
        if (roomIdentity == null) {
            send.setDisable(true);
            status.setText("Phòng này chưa hỗ trợ chia sẻ tệp trực tiếp.");
            stopWatching = () -> {};
        } else {
            stopWatching = session.watchPeerFiles(roomIdentity, this::requestRefresh);
            requestRefresh();
        }
    }

    private static Thread daemon(Runnable runnable, String name) {
        Thread thread = new Thread(runnable, name);
        thread.setDaemon(true);
        return thread;
    }

    private void requestRefresh() {
        if (disposed) return;
        refreshNeeded.set(true);
        if (!refreshing.compareAndSet(false, true)) return;
        try {
            events.execute(this::refresh);
        } catch (RejectedExecutionException stopped) {
            refreshing.set(false);
        }
    }

    private void refresh() {
        try {
            while (!disposed && refreshNeeded.getAndSet(false)) {
                try {
                    List<FileMetadata> available =
                            session.peerFiles(roomIdentity).listFiles(0, eventCancellation);
                    var direct = session.rtcFiles() ? session.peerFiles(roomIdentity).listFiles(0, eventCancellation, true) : List.<FileMetadata>of();
                    fx(() -> showAvailable(available, direct));
                } catch (Exception error) {
                    fx(() -> ToastLayer.forView(this).error("Chưa cập nhật được danh sách: " + message(error)));
                }
            }
        } finally {
            refreshing.set(false);
            if (refreshNeeded.get()) requestRefresh();
        }
    }

    private void showAvailable(List<FileMetadata> available, List<FileMetadata> direct) {
        Set<FileKey> visible = new HashSet<>();
        for (boolean rtc : List.of(false, true)) for (FileMetadata file : rtc ? direct : available) {
            if (file.roomId() != roomId) continue;
            var key = new FileKey(file.id(), rtc);
            visible.add(key);
            TransferRow row = files.get(key);
            if (row == null) {
                if (primed && file.userId() != manager.authenticatedUser().id()) {
                    onNewFile.accept(file);
                }
                addFile(file, rtc);
            } else {
                row.shared = true;
                if (!row.running) row.download.setDisable(false);
            }
        }
        for (var iterator = files.entrySet().iterator(); iterator.hasNext(); ) {
            var entry = iterator.next();
            if (visible.contains(entry.getKey())) continue;
            TransferRow row = entry.getValue();
            row.shared = false;
            row.download.setDisable(true);
            row.retry.setDisable(true);
            if (!row.running && row.destination == null) {
                list.getChildren().remove(row.view);
                transfers.remove(row);
                iterator.remove();
            } else if (!row.running && !row.finished) {
                row.state.setText("Người gửi đã ngừng chia sẻ tệp.");
            }
        }
        primed = true;
        status.setText(visible.isEmpty() ? "Chưa có tệp đang chia sẻ."
                : "Chọn tệp để tải về máy");
    }

    static boolean confirmShare(Window owner, String fileName) {
        Alert confirmation = new Alert(Alert.AlertType.CONFIRMATION);
        confirmation.initOwner(owner);
        confirmation.setTitle("Chia sẻ tệp trực tiếp");
        confirmation.setHeaderText("Chia sẻ " + fileName + " với các thành viên trong phòng?");
        confirmation.setContentText(
                "Cả phòng sẽ nhận thông báo có tệp mới cùng tên và dung lượng tệp. "
                        + "Người tải kết nối trực tiếp và có thể thấy địa chỉ mạng của bạn. "
                        + "Giữ ứng dụng trực tuyến và giữ nguyên tệp cho đến khi họ tải xong.");
        var agree = new ButtonType("Chia sẻ", ButtonBar.ButtonData.OK_DONE);
        var cancel = new ButtonType("Hủy", ButtonBar.ButtonData.CANCEL_CLOSE);
        confirmation.getButtonTypes().setAll(cancel, agree);
        Ui.style(confirmation);
        return confirmation.showAndWait().filter(agree::equals).isPresent();
    }

    private void chooseUpload(boolean rtc) {
        FileChooser chooser = new FileChooser();
        chooser.setTitle("Chọn tệp để chia sẻ trong phòng");
        File source = chooser.showOpenDialog(manager.stage());
        if (source == null || disposed) return;
        if ((rtc || !session.serverFiles()) && !confirmShare(manager.stage(), source.getName())) return;
        TransferRow row = new TransferRow(source.getName());
        row.rtc = rtc;
        row.source = source.toPath();
        row.uploadId = UUID.randomUUID();
        transfers.add(row);
        list.getChildren().addFirst(row.view);
        start(row);
    }

    private void addFile(FileMetadata file, boolean rtc) {
        var key = new FileKey(file.id(), rtc);
        if (file.roomId() != roomId || files.containsKey(key)) return;
        TransferRow row = new TransferRow(file.originalName());
        row.rtc = rtc;
        row.file = file;
        row.available();
        files.put(key, row);
        transfers.add(row);
        list.getChildren().add(row.view);
    }

    private void chooseDownload(TransferRow row) {
        if (!row.shared) return;
        FileChooser chooser = new FileChooser();
        chooser.setTitle("Lưu " + row.file.originalName());
        chooser.setInitialFileName(row.file.originalName());
        File destination = chooser.showSaveDialog(manager.stage());
        if (destination == null) return;
        row.destination = destination.toPath();
        row.finished = false;
        start(row);
    }

    private void start(TransferRow row) {
        if (disposed || row.running || roomIdentity == null || row.source == null && !row.shared) return;
        row.cancellation = new Cancellation();
        row.cancelRequested = false;
        row.pauseRequested = false;
        row.running = true;
        row.progress.setVisible(true);
        row.progress.setManaged(true);
        row.pause.setVisible(true);
        row.pause.setManaged(true);
        row.pause.setDisable(false);
        row.cancel.setDisable(false);
        row.retry.setDisable(false);
        row.retry.setVisible(false);
        row.retry.setManaged(false);
        row.cancel.setVisible(true);
        row.cancel.setManaged(true);
        row.download.setDisable(true);
        row.state.setText("Đang chuẩn bị…");
        try {
            workers.execute(() -> transfer(row));
        } catch (RejectedExecutionException busy) {
            row.running = false;
            row.failed("Hàng đợi đã đầy. Vui lòng thử lại.");
        }
    }

    private void transfer(TransferRow row) {
        try {
            PeerFileClient client = session.peerFiles(roomIdentity);
            row.client = client;
            FileMetadata completed = null;
            if (row.source != null) {
                if (row.upload == null)
                    row.upload =
                            client.prepareUpload(
                                            roomId,
                                            row.source,
                                            row.uploadId,
                                            row.cancellation,
                                            p -> progress(row, p));
                completed =
                        row.rtc ? client.rtc.share(row.upload, row.cancellation) : client.upload(row.upload, row.cancellation, p -> progress(row, p));
            } else
                client.download(
                        row.file, row.destination, row.cancellation, p -> progress(row, p), row.rtc);
            FileMetadata uploaded = completed;
            fx(
                    () -> {
                        row.running = false;
                        row.finished = true;
                        row.hideActions();
                        row.progress.setProgress(1);
                        row.state.setText(
                                uploaded != null
                                        ? "Đã thông báo chia sẻ"
                                        : "Đã lưu: " + row.destination);
                        if (uploaded != null) {
                            list.getChildren().remove(row.view);
                            transfers.remove(row);
                            addFile(uploaded, row.rtc);
                        } else row.download.setDisable(!row.shared);
                    });
        } catch (Exception error) {
            if (row.cancelRequested) cleanupCancelled(row);
            else
                fx(
                        () -> {
                            row.running = false;
                            row.failed(
                                    row.pauseRequested
                                            ? "Đã tạm dừng. Có thể tiếp tục."
                                            : message(error));
                        });
        }
    }

    private void progress(TransferRow row, Progress progress) {
        fx(
                () -> {
                    if (!row.running || row.cancelRequested || row.pauseRequested) return;
                    double fraction =
                            progress.total() == 0
                                    ? 1
                                    : Math.min(
                                            1, (double) progress.transferred() / progress.total());
                    row.progress.setProgress(fraction);
                    row.state.setText(
                            progress.status()
                                    + String.format(Locale.ROOT, " · %.0f%%", fraction * 100));
                    row.detail.setText(
                            bytes(progress.transferred())
                                    + " / "
                                    + bytes(progress.total())
                                    + String.format(
                                            Locale.ROOT,
                                            " · %.2f MB/s",
                                            progress.bytesPerSecond() / 1_000_000.0));
                });
    }

    private void stop(TransferRow row, boolean cancel) {
        if (disposed || row.finished) return;
        row.cancelRequested = cancel;
        row.pauseRequested = !cancel;
        row.state.setText(cancel ? "Đang hủy…" : "Đang tạm dừng…");
        row.pause.setDisable(true);
        row.cancel.setDisable(true);
        row.retry.setDisable(true);
        if (row.cancellation != null) row.cancellation.cancel();
        if (!row.running && cancel) {
            row.running = true;
            try {
                workers.execute(() -> cleanupCancelled(row));
            } catch (RejectedExecutionException busy) {
                row.running = false;
                row.failed("Chưa thể hủy. Vui lòng thử lại.");
            }
        }
    }

    private void cleanupCancelled(TransferRow row) {
        String result = "Đã hủy.";
        boolean removed = false;
        FileMetadata completed = null;
        try {
            PeerFileClient client = row.client;
            if (client != null) {
                if (row.source != null && row.rtc) client.rtc.withdraw(row.uploadId);
                else if (row.source != null) completed = client.cancelUpload(row.uploadId);
                else if (row.destination != null) client.deletePartialDownload(row.file, row.destination);
            }
            removed = true;
        } catch (Exception error) {
            result = "Đã dừng. Chưa dọn được tệp tạm: " + message(error);
        }
        String message = result;
        boolean cleaned = removed;
        FileMetadata alreadyComplete = completed;
        fx(
                () -> {
                    row.running = false;
                    row.cancel.setDisable(false);
                    row.pause.setDisable(false);
                    row.retry.setDisable(false);
                    if (cleaned) {
                        row.finished = true;
                        row.hideActions();
                        row.download.setDisable(!row.shared);
                        row.state.setText(
                                alreadyComplete == null
                                        ? message
                                        : "Thông báo chia sẻ đã gửi trước yêu cầu hủy.");
                        if (alreadyComplete != null) addFile(alreadyComplete, row.rtc);
                    } else {
                        row.failed(message);
                        row.retry.setVisible(false);
                        row.retry.setManaged(false);
                    }
                });
    }

    private void fx(Runnable action) {
        if (!disposed)
            Platform.runLater(
                    () -> {
                        if (!disposed) action.run();
                    });
    }

    private static String message(Throwable error) {
        String value = SceneManager.connectionError(error);
        return error instanceof TransferException transfer ? transfer.code() + ": " + value : value;
    }

    private static String bytes(long size) {
        if (size < 1000) return size + " B";
        if (size < 1_000_000) return String.format(Locale.ROOT, "%.1f KB", size / 1000.0);
        if (size < 1_000_000_000) return String.format(Locale.ROOT, "%.1f MB", size / 1_000_000.0);
        return String.format(Locale.ROOT, "%.2f GB", size / 1_000_000_000.0);
    }

    @Override
    public void close() {
        if (disposed) return;
        disposed = true;
        stopWatching.run();
        eventCancellation.cancel();
        transfers.forEach(
                row -> {
                    if (row.cancellation != null) row.cancellation.cancel();
                });
        events.shutdownNow();
        workers.shutdownNow();
    }

    private final class TransferRow {
        final VBox view;
        final Label state = Ui.label("", "caption"), detail = Ui.label("", "caption");
        final ProgressBar progress = new ProgressBar(0);
        final IconButton download;
        final Button pause, retry, cancel;
        Path source, destination;
        UUID uploadId;
        FileMetadata file;
        FileTransferClient.Upload upload;
        volatile PeerFileClient client;
        volatile Cancellation cancellation;
        volatile boolean running, pauseRequested, cancelRequested;
        boolean rtc, finished, shared = true;

        TransferRow(String name) {
            Label title = Ui.label(name, "strong");
            title.setMaxWidth(190);
            download = new IconButton("arrow", "Tải " + name);
            download.setVisible(false);
            download.setManaged(false);
            download.setOnAction(event -> chooseDownload(this));
            pause = Ui.button("Tạm dừng", "small-button", () -> stop(this, false));
            retry = Ui.button("Tiếp tục", "small-button", () -> start(this));
            cancel = Ui.button("Hủy", "small-button", () -> stop(this, true));
            progress.setMaxWidth(Double.MAX_VALUE);
            view =
                    Ui.column(
                            10,
                            Ui.row(8, IconButton.icon("file"), title, Ui.spacer(), download),
                            detail,
                            progress,
                            state,
                            Ui.row(6, pause, retry, cancel));
            view.getStyleClass().add("file-row");
            hideActions();
        }

        void available() {
            detail.setText(
                    bytes(file.sizeBytes())
                            + " · "
                            + file.senderName()
                            + " · "
                            + VietnamTime.formatFileTime(file.createdAt()));
            download.setVisible(true);
            download.setManaged(true);
            progress.setVisible(false);
            progress.setManaged(false);
            state.setText(rtc ? "Trực tiếp · WebRTC" : session.serverFiles() ? "Đã lưu trên server" : "Trực tiếp · TLS");
        }

        void hideActions() {
            for (Button button : List.of(pause, retry, cancel)) {
                button.setVisible(false);
                button.setManaged(false);
                button.setDisable(false);
            }
        }

        void failed(String text) {
            state.setText(text);
            pause.setVisible(false);
            pause.setManaged(false);
            pause.setDisable(false);
            retry.setVisible(true);
            retry.setManaged(true);
            retry.setDisable(!shared);
            cancel.setVisible(true);
            cancel.setManaged(true);
            cancel.setDisable(false);
        }
    }
}
