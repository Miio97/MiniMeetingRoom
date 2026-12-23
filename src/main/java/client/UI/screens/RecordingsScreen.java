package client.UI.screens;

import client.UI.SceneManager;
import client.UI.VietnamTime;
import client.UI.components.*;
import client.recording.DesktopRecorder;
import client.recording.RecordingLibrary;
import javafx.application.Platform;
import javafx.geometry.Pos;
import javafx.scene.control.*;
import javafx.scene.layout.*;
import javafx.stage.FileChooser;
import java.awt.Desktop;
import java.io.File;
import java.io.IOException;
import java.nio.file.*;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;

public final class RecordingsScreen extends Workspace {
    public record Video(Path path, Instant added, long bytes) {
        String name() { return path.getFileName().toString(); }
    }

    private final RecordingLibrary library;
    private final Map<Path, Video> selections;
    private final Map<Path, Video> videos = new LinkedHashMap<>();
    private final TextField search = new TextField();
    private final CardGrid cards = new CardGrid(3, 308, 236);
    private final Label empty = Ui.label("", "section-title");
    private final VBox placeholder = sheet(Icons.icon("video", 48), empty);
    private final Button choose = Ui.button("＋  Chọn video", "primary", this::choose);
    private boolean newest = true;
    private volatile boolean disposed;

    public RecordingsScreen(SceneManager manager, Map<Path, Video> selections) {
        super(manager, "video");
        this.library = manager.recordingLibrary();
        this.selections = selections;
        videos.putAll(selections);
        search.setPromptText("Tìm video");
        search.setAccessibleText("Tìm video");
        search.setPrefWidth(340);
        search.textProperty().addListener(o -> render());
        var sort = new Button("Ngày thêm ↓");
        sort.setOnAction(e -> {
            newest = !newest;
            sort.setText(newest ? "Ngày thêm ↓" : "Ngày thêm ↑");
            render();
        });
        placeholder.setAlignment(Pos.CENTER);
        placeholder.setPrefHeight(310);
        placeholder.managedProperty().bind(placeholder.visibleProperty());
        var folder = new Button("Mở thư mục");
        folder.setTooltip(new Tooltip("Xem bản ghi trong File Explorer"));
        folder.setOnAction(e -> openFolder(folder));
        main.getChildren().addAll(Ui.column(4, Ui.label("Bản ghi", "title"),
                Ui.label("Bản ghi tự lưu trên máy này. Video chọn từ nơi khác chỉ hiện trong phiên đăng nhập hiện tại.", "muted")),
                Ui.row(12, search, sort, Ui.spacer(), folder, choose), placeholder, cards);
        empty.setText("Đang tải bản ghi…");
        library.pendingSaves().thenApplyAsync(ignored -> scan(library)).whenComplete((saved, error) ->
                Platform.runLater(() -> {
                    if (disposed) return;
                    if (error != null) ToastLayer.on(this).error("Không đọc được thư mục bản ghi. Kiểm tra quyền truy cập.");
                    else saved.forEach(v -> videos.put(v.path(), v));
                    render();
                }));
    }

    static List<Video> scan(RecordingLibrary library) {
        var result = new ArrayList<Video>();
        try (var files = Files.newDirectoryStream(library.directory())) {
            for (var file : files) {
                if (!library.contains(file) || !readable(file)) continue;
                try {
                    long bytes = Files.size(file);
                    if (bytes > 0) result.add(new Video(file, Files.getLastModifiedTime(file).toInstant(), bytes));
                } catch (NoSuchFileException moved) {
                    // The user can move a video in Explorer while the list is loading.
                }
            }
        } catch (IOException e) { throw new CompletionException(e); }
        return result;
    }

    private void openFolder(Button button) {
        button.setDisable(true);
        CompletableFuture.runAsync(() -> {
            try { Desktop.getDesktop().open(library.directory().toFile()); }
            catch (IOException e) { throw new CompletionException(e); }
        }).whenComplete((ignored, error) -> Platform.runLater(() -> {
            if (disposed) return;
            button.setDisable(false);
            if (error != null) ToastLayer.on(this).error("Không mở được thư mục bản ghi.");
        }));
    }

    private void delete(Video video, Button button) {
        var cancel = new ButtonType("Hủy", ButtonBar.ButtonData.CANCEL_CLOSE);
        var remove = new ButtonType("Xóa", ButtonBar.ButtonData.OK_DONE);
        var confirm = new Alert(Alert.AlertType.CONFIRMATION, video.name(), cancel, remove);
        confirm.initOwner(manager.stage());
        confirm.setTitle("Xóa bản ghi");
        confirm.setHeaderText("Chuyển bản ghi này vào Thùng rác Windows?");
        Ui.style(confirm);
        if (confirm.showAndWait().orElse(cancel) != remove || disposed) return;
        button.setDisable(true);
        CompletableFuture.runAsync(() -> {
            try { library.moveToTrash(video.path()); }
            catch (IOException e) { throw new CompletionException(e); }
        }).whenComplete((ignored, error) -> Platform.runLater(() -> {
            if (disposed) return;
            if (error != null) {
                button.setDisable(false);
                ToastLayer.on(this).error("Không chuyển được bản ghi vào Thùng rác. Kiểm tra vị trí và quyền truy cập.");
                return;
            }
            videos.remove(video.path());
            render();
            ToastLayer.on(this).success("Đã chuyển vào Thùng rác", video.name());
        }));
    }

    private void choose() {
        var picker = new FileChooser();
        picker.setTitle("Chọn video");
        picker.getExtensionFilters().add(new FileChooser.ExtensionFilter("Video", "*.mp4", "*.mkv", "*.mov", "*.webm", "*.avi"));
        var files = picker.showOpenMultipleDialog(manager.stage());
        if (files == null || files.isEmpty()) return;
        choose.setDisable(true);
        CompletableFuture.supplyAsync(() -> {
            var items = new ArrayList<Video>();
            for (File file : files) {
                if (disposed) break;
                try {
                    var path = file.toPath().toAbsolutePath().normalize();
                    if (readable(path)) items.add(new Video(path, Instant.now(), Files.size(path)));
                } catch (IOException | SecurityException ignored) {
                    // Report inaccessible selections together, without exposing paths.
                }
            }
            return items;
        }).whenComplete((items, error) -> Platform.runLater(() -> {
            if (disposed) return;
            choose.setDisable(false);
            if (error != null || items.size() < files.size())
                ToastLayer.on(this).error("Không đọc được một số video. Kiểm tra định dạng, vị trí và quyền truy cập.");
            if (items != null && !items.isEmpty()) {
                items.forEach(v -> {
                    if (!library.contains(v.path())) selections.put(v.path(), v);
                    videos.putIfAbsent(v.path(), v);
                });
                search.clear();
                render();
            }
        }));
    }

    static boolean readable(Path path) {
        return path.getFileName().toString().toLowerCase(Locale.ROOT).matches(".+[.](mp4|mov|mkv|webm|avi)")
                && Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS) && Files.isReadable(path);
    }

    static List<Video> filter(Collection<Video> items, String query, boolean newest) {
        var order = Comparator.comparing(Video::added);
        var term = query.strip().toLowerCase(Locale.ROOT);
        return items.stream().filter(v -> v.name().toLowerCase(Locale.ROOT).contains(term)
                        || VietnamTime.formatDateTime(v.added().toString()).contains(term))
                .sorted(newest ? order.reversed() : order).toList();
    }

    private void render() {
        cards.getChildren().clear();
        for (var video : filter(videos.values(), search.getText(), newest)) {
            var art = new StackPane(Icons.icon("video", 44));
            art.getStyleClass().add("film");
            art.setPrefHeight(108);
            if (library.contains(video.path())) {
                var delete = new Button("Xóa");
                delete.getStyleClass().add("text-button");
                delete.setAccessibleText("Xóa bản ghi " + video.name());
                delete.setOnAction(e -> delete(video, delete));
                StackPane.setAlignment(delete, Pos.TOP_RIGHT);
                art.getChildren().add(delete);
            }
            var name = Ui.label(video.name(), "strong");
            name.setWrapText(false);
            name.setMinWidth(0);
            name.setTooltip(new Tooltip(video.name()));
            var play = new Button("Phát");
            play.getStyleClass().add("primary");
            play.setOnAction(e -> play(video, play));
            var info = Ui.label(VietnamTime.formatDateTime(video.added().toString())
                    + "   ·   " + size(video.bytes()), "caption");
            cards.getChildren().add(sheet(art, name, Ui.row(6, info, Ui.spacer(), play)));
        }
        empty.setText(videos.isEmpty() ? "Chưa có video" : "Không tìm thấy video");
        placeholder.setVisible(cards.getChildren().isEmpty());
    }

    private static String size(long bytes) {
        if (bytes < 1000) return bytes + " B";
        if (bytes < 1000000) return String.format(Locale.ROOT, "%.1f KB", bytes / 1e3);
        return String.format(Locale.ROOT, "%.1f MB", bytes / 1e6);
    }

    private void play(Video video, Button button) {
        button.setDisable(true);
        CompletableFuture.supplyAsync(() -> {
            try {
                if (!readable(video.path())) return "Video đã di chuyển hoặc không còn quyền đọc.";
                if (!decodable(video.path())) return "Tệp bị hỏng hoặc codec video không được hỗ trợ.";
                if (!disposed) Desktop.getDesktop().open(video.path().toFile());
                return "";
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                return "Đã dừng kiểm tra video.";
            } catch (IOException | RuntimeException error) {
                return "Không mở được video. Kiểm tra quyền đọc và trình phát mặc định.";
            }
        }).thenAccept(message -> Platform.runLater(() -> {
            if (disposed) return;
            button.setDisable(false);
            if (!message.isEmpty()) ToastLayer.on(this).error(message);
        }));
    }

    // Only on Play. The desktop player remains responsible for playback.
    static boolean decodable(Path path) throws IOException, InterruptedException {
        Path decoder;
        try { decoder = DesktopRecorder.ffmpeg(); }
        catch (IllegalStateException unavailable) { return true; }
        var process = new ProcessBuilder(decoder.toString(), "-nostdin", "-v", "error", "-xerror",
                "-protocol_whitelist", "file", "-format_whitelist", "mov,matroska,webm,avi",
                "-i", path.toString(), "-map", "0:v:0", "-frames:v", "1", "-f", "null", "-")
                .redirectError(ProcessBuilder.Redirect.DISCARD).redirectOutput(ProcessBuilder.Redirect.DISCARD).start();
        try {
            return process.waitFor(10, TimeUnit.SECONDS) && process.exitValue() == 0;
        } finally {
            if (process.isAlive()) process.destroyForcibly();
        }
    }

    @Override public void dispose() { disposed = true; }
}
