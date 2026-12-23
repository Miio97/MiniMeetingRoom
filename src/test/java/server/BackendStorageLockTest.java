package server;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.concurrent.TimeUnit;

class BackendStorageLockTest {
    @TempDir Path directory;

    @Test
    void duplicateExitsBeforeDatabaseAccessAndFailedStartupReleasesStorage() throws Exception {
        var lockFile = Files.createDirectory(directory.resolve("storage")).resolve(".lock");
        try (var channel = FileChannel.open(lockFile, StandardOpenOption.CREATE, StandardOpenOption.WRITE)) {
            try (var owner = channel.lock()) {
                String duplicate = runBackend();
                assertTrue(duplicate.contains("STORAGE_IN_USE"), duplicate);
                assertFalse(duplicate.contains("DATABASE_POOL_UNAVAILABLE"), duplicate);
                assertTrue(owner.isValid());
            }
            // A leftover .lock file alone does not prevent a restart.
            String retry = runBackend();
            assertTrue(retry.contains("DATABASE_POOL_UNAVAILABLE"), retry);
            assertFalse(retry.contains("STORAGE_IN_USE"), retry);
            try (var released = channel.tryLock()) {
                assertNotNull(released);
            }
        }
    }

    private String runBackend() throws Exception {
        var log = directory.resolve("startup.log");
        var command = new ProcessBuilder(
                Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-cp", System.getProperty("java.class.path"), "server.launcher.BackendMain")
                .directory(directory.toFile()).redirectErrorStream(true).redirectOutput(log.toFile());
        command.environment().keySet().removeIf(key -> key.startsWith("MMR_"));
        // A deliberately unsupported URL makes any attempt to reach the database observable.
        command.environment().put("MMR_DB_URL", "jdbc:disabled:storage-test");
        var process = command.start();
        try {
            assertTrue(process.waitFor(15, TimeUnit.SECONDS));
            assertNotEquals(0, process.exitValue());
            return Files.readString(log, java.nio.charset.StandardCharsets.ISO_8859_1);
        } finally {
            if (process.isAlive()) process.destroyForcibly().waitFor(5, TimeUnit.SECONDS);
        }
    }
}
