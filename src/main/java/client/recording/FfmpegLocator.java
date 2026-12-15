package client.recording;

import java.io.File;
import java.io.IOException;
import java.net.URISyntaxException;
import java.nio.file.*;
import java.util.*;

/** Resolve the local encoder even when a shortcut or IDE has an old PATH. */
final class FfmpegLocator {
    private FfmpegLocator() {}

    static Optional<Path> find(String name) {
        return find(name, applicationRoot(), Path.of("").toAbsolutePath(),
                System.getProperty("meeting.recording.ffmpeg", ""),
                System.getenv("PATH"), System.getenv("LOCALAPPDATA"));
    }

    private static Path applicationRoot() {
        var code = FfmpegLocator.class.getProtectionDomain().getCodeSource();
        if (code != null) {
            try {
                return rootOf(Path.of(code.getLocation().toURI()));
            } catch (URISyntaxException | IllegalArgumentException | FileSystemNotFoundException ignored) {
                // A non-file class loader can still use the working directory and system tools.
            }
        }
        return Path.of("").toAbsolutePath();
    }

    static Path rootOf(Path location) {
        // Maven loads target/classes or target/*.jar. Portable and jpackage use app/*.jar.
        Path folder = Files.isDirectory(location) ? location : location.getParent();
        if (folder.endsWith("target/classes")) return folder.getParent().getParent();
        if (folder.endsWith("target") || folder.endsWith("app")) return folder.getParent();
        return folder;
    }

    static Optional<Path> find(String name, Path root, Path cwd, String override, String path, String local) {
        if (!override.isBlank()) {
            try {
                Path configured = cwd.resolve(override);
                if (!name.equals("ffmpeg.exe")) configured = configured.resolveSibling(name);
                if (Files.isRegularFile(configured)) return Optional.of(configured);
            } catch (InvalidPathException ignored) { }
        }
        for (Path base : List.of(root, cwd)) {
            for (String directory : List.of("tools", ".tools/bin")) {
                Path file = base.resolve(directory).resolve(name);
                if (Files.isRegularFile(file)) return Optional.of(file);
            }
        }
        if (path != null) for (String entry : path.split(File.pathSeparator)) {
            try {
                Path folder = Path.of(entry.strip().replace("\"", ""));
                if (folder.isAbsolute() && Files.isRegularFile(folder.resolve(name)))
                    return Optional.of(folder.resolve(name));
            } catch (InvalidPathException ignored) { }
        }
        if (local == null || local.isBlank()) return Optional.empty();
        try {
            Path winget = Path.of(local, "Microsoft", "WinGet");
            Path link = winget.resolve("Links").resolve(name);
            if (Files.isRegularFile(link)) return Optional.of(link);
            // Gyan's portable package can update the user's PATH without creating a link.
            Path gyan = winget.resolve("Packages/Gyan.FFmpeg_Microsoft.Winget.Source_8wekyb3d8bbwe");
            try (var versions = Files.newDirectoryStream(gyan, "ffmpeg-*")) {
                Path newest = null;
                for (Path version : versions) {
                    Path file = version.resolve("bin").resolve(name);
                    if (Files.isRegularFile(file) && (newest == null ||
                            Files.getLastModifiedTime(file).compareTo(Files.getLastModifiedTime(newest)) > 0))
                        newest = file;
                }
                return Optional.ofNullable(newest);
            }
        } catch (IOException | DirectoryIteratorException | InvalidPathException ignored) {
            return Optional.empty();
        }
    }
}
