package client.auth;

import common.auth.AuthUser;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

class DeviceSessionStoreIsolationTest {
    @TempDir Path temporary;

    @Test void simultaneousClientsKeepSeparateSessionsAndReuseProfilesAfterExit() throws Exception {
        try (Client first = start("first", null)) {
            assertEquals("0:first:true", first.state);
            try (Client second = start("second", null)) {
                assertEquals("0:second:true", second.state);
                assertNotEquals(first.device, second.device);
                second.kill();
            }
            try (Client reopened = start("second", null)) {
                assertEquals("1:second:true", reopened.state);
                assertNotEquals(first.device, reopened.device);
            }
        }
        try (Client primary = start("first", null)) {
            assertEquals("1:first:true", primary.state);
        }
    }

    @Test void explicitSessionPathRemainsSupported() throws Exception {
        Path override = temporary.resolve("custom/session.properties");
        try (Client client = start("custom", override)) {
            assertEquals("0:custom:true", client.state);
            assertTrue(Files.isRegularFile(override));
            assertFalse(Files.exists(temporary.resolve("MiniMeetingRoom/device-sessions.properties")));
        }
    }

    private Client start(String username, Path override) throws Exception {
        var command = new ArrayList<String>();
        command.add(Path.of(System.getProperty("java.home"), "bin", "java.exe").toString());
        if (override != null) command.add("-Dmmr.session.store=" + override);
        command.add("-cp");
        command.add(System.getProperty("surefire.test.class.path", System.getProperty("java.class.path")));
        command.add(Probe.class.getName());
        command.add(username);
        var builder = new ProcessBuilder(command).redirectError(ProcessBuilder.Redirect.INHERIT);
        builder.environment().put("LOCALAPPDATA", temporary.toString());
        Process process = builder.start();
        try {
            var reader = new BufferedReader(new InputStreamReader(process.getInputStream()));
            String state = line(reader), device = line(reader);
            assertNotNull(state, "Client exited before reporting its session");
            assertNotNull(device, "Client exited before reporting its device");
            return new Client(process, state, device);
        } catch (Throwable failure) {
            process.destroyForcibly();
            process.waitFor(10, TimeUnit.SECONDS);
            throw failure;
        }
    }

    private static String line(BufferedReader reader) throws Exception {
        return CompletableFuture.supplyAsync(() -> {
            try { return reader.readLine(); }
            catch (java.io.IOException failure) { throw new java.io.UncheckedIOException(failure); }
        }).get(15, TimeUnit.SECONDS);
    }

    private record Client(Process process, String state, String device) implements AutoCloseable {
        void kill() throws Exception {
            process.destroyForcibly();
            assertTrue(process.waitFor(10, TimeUnit.SECONDS));
        }

        @Override public void close() throws Exception {
            if (process.isAlive()) {
                process.getOutputStream().write(1);
                process.getOutputStream().flush();
                if (!process.waitFor(10, TimeUnit.SECONDS)) kill();
            }
        }
    }

    public static class Probe {
        public static void main(String[] args) throws Exception {
            DeviceSessionStore store = DeviceSessionStore.local();
            int previous = store.listSessions().size();
            if (previous > 0 && !store.activeSession().orElseThrow().username().equals(args[0]))
                throw new IllegalStateException("Another client's session leaked into this profile");
            var user = new AuthUser(1, args[0], args[0], args[0] + "@example.test");
            store.saveSession(user, "test-token-" + args[0], Instant.now().plusSeconds(3600), true);
            System.out.println(previous + ":" + store.activeSession().orElseThrow().username()
                    + ":" + DeviceSessionStore.local().clientInfo().equals(store.clientInfo()));
            System.out.println(store.clientInfo());
            System.out.flush();
            System.in.read();
        }
    }
}
