package server.launcher;

import java.nio.file.Files;
import java.nio.file.Path;

public final class StunTurnMain {
    private StunTurnMain() {}

    public static void main(String[] args) throws Exception {
        Path role = Path.of("deployment/stun-turn");
        Path config = Path.of("config/stun-turn/turnserver.conf").toAbsolutePath();
        ProcessBuilder builder;
        if (Files.isRegularFile(config)) {
            builder = new ProcessBuilder(System.getenv().getOrDefault("MMR_TURNSERVER", "turnserver"),
                    "-c", config.toString());
        } else if (Files.isRegularFile(role.resolve("config/turnserver.conf"))
                && Files.isRegularFile(role.resolve(".env"))) {
            builder = new ProcessBuilder("docker", "compose", "up", "--no-deps", "coturn")
                    .directory(role.toFile());
        } else {
            throw new IllegalStateException("Configure " + config + " or deployment/stun-turn first");
        }
        var process = builder.inheritIO().start();
        Runtime.getRuntime().addShutdownHook(new Thread(process::destroy));
        if (process.waitFor() != 0) throw new IllegalStateException("COTURN_START_FAILED");
    }
}
