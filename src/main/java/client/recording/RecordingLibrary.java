package client.recording;

import java.awt.Desktop;
import java.io.IOException;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;

/** The account's MP4 files are the library, including after restarting the client. */
public final class RecordingLibrary {
    private static final DateTimeFormatter STAMP = DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss_SSS");
    private final Path root;
    private final Path directory;
    private CompletableFuture<Void> pending = CompletableFuture.completedFuture(null);

    public static RecordingLibrary local(long account) {
        return new RecordingLibrary(FfmpegLocator.applicationRoot(), account);
    }

    public RecordingLibrary(Path applicationRoot, long account) {
        this.root = applicationRoot.toAbsolutePath().normalize();
        this.directory = root.resolve("minimeeting/record").resolve(Long.toString(account));
    }

    // Called on the FX thread. A second recording may start while the first one is flushing.
    public void track(CompletableFuture<Path> recording) {
        pending = CompletableFuture.allOf(pending, recording.handle((path, error) -> null));
    }

    public CompletableFuture<Void> pendingSaves() { return pending; }

    public Path directory() throws IOException {
        Path folder = root;
        for (var part : root.relativize(directory)) {
            folder = folder.resolve(part);
            if (Files.notExists(folder, LinkOption.NOFOLLOW_LINKS)) Files.createDirectories(folder);
            var attrs = Files.readAttributes(folder, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            if (!attrs.isDirectory() || attrs.isOther()) throw new IOException("Thư mục bản ghi không hợp lệ.");
        }
        return folder;
    }

    public Path destination(String room) throws IOException {
        Path folder = directory();
        if (!Files.isWritable(folder)) throw new IOException("Không có quyền ghi vào " + folder);
        String title = room.replaceAll("[\\p{Cntrl}<>:\"/\\\\|?*.]+", "-").strip();
        if (title.isBlank()) title = "MiniMeeting";
        if (title.codePointCount(0, title.length()) > 64) title = title.substring(0, title.offsetByCodePoints(0, 64));
        String base = title + "_" + LocalDateTime.now().format(STAMP);
        Path file = folder.resolve(base + ".mp4");
        for (int i = 2; Files.exists(file, LinkOption.NOFOLLOW_LINKS); i++)
            file = folder.resolve(base + "_" + i + ".mp4");
        return file;
    }

    public boolean contains(Path file) {
        return directory.equals(file.getParent())
                && file.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".mp4");
    }

    public void moveToTrash(Path file) throws IOException {
        if (!contains(file) || !directory().equals(file.getParent())
                || !Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS))
            throw new IOException("Không tìm thấy bản ghi trong thư mục tài khoản.");
        if (!Desktop.getDesktop().moveToTrash(file.toFile()))
            throw new IOException("Không thể chuyển bản ghi vào Thùng rác.");
    }
}
