package client.recording;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.*;
import java.util.Optional;
import static org.junit.jupiter.api.Assertions.*;

class FfmpegLocatorTest {
    @TempDir Path temp;

    private Path create(String relative) throws Exception {
        Path file = temp.resolve(relative);
        Files.createDirectories(file.getParent());
        return Files.createFile(file);
    }

    @Test void packagedToolsFollowJarInsteadOfShortcutDirectory() throws Exception {
        Path root = FfmpegLocator.rootOf(create("Mini Meeting/app/MiniMeetingRoom.jar"));
        Path bundled = create("Mini Meeting/tools/ffmpeg.exe");
        create("shortcut/tools/ffmpeg.exe");
        assertEquals(Optional.of(bundled), FfmpegLocator.find("ffmpeg.exe", root,
                temp.resolve("shortcut"), "", null, null));
    }

    @Test void projectToolsWorkForMavenAndLanWithoutPath() throws Exception {
        var classes = Files.createDirectories(temp.resolve("target/classes"));
        var jar = create("target/MiniMeetingRoom.jar");
        var local = create(".tools/bin/ffmpeg.exe");
        for (var location : new Path[] {classes, jar})
            assertEquals(Optional.of(local), FfmpegLocator.find("ffmpeg.exe",
                    FfmpegLocator.rootOf(location), temp.resolve("elsewhere"), "", "", null));
    }

    @Test void stalePathStillFindsWinGetAndExplicitOverrideWins() throws Exception {
        var pkg = create("Microsoft/WinGet/Packages/Gyan.FFmpeg_Microsoft.Winget.Source_8wekyb3d8bbwe/"
                + "ffmpeg-9.0-full_build/bin/ffmpeg.exe");
        assertEquals(Optional.of(pkg), FfmpegLocator.find("ffmpeg.exe", temp, temp, "", "", temp.toString()));
        var override = create("custom/encoder.exe");
        assertEquals(Optional.of(override), FfmpegLocator.find("ffmpeg.exe", temp, temp,
                override.toString(), "", temp.toString()));
        assertTrue(FfmpegLocator.find("ffmpeg.exe", temp, temp, "", "", null).isEmpty());
    }
}
