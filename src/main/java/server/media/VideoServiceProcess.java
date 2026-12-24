package server.media;

import common.auth.TlsSupport;
import server.admin.HostMonitor;
import server.config.ServerConfig;

import java.net.URI;
import java.nio.file.*;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.TimeUnit;
import javax.net.ssl.SSLContext;

/** One Java-owned child process; local build works with Run File and survives Maven clean. */
public final class VideoServiceProcess implements AutoCloseable {
    private final Process process;
    private final VideoEngineClient client;

    private VideoServiceProcess(Process process, VideoEngineClient client) {
        this.process = process;
        this.client = client;
    }

    public VideoEngineClient client() {
        return client;
    }

    static VideoServiceProcess embedded() throws Exception { return local(null); }

    static VideoServiceProcess external(String node, String url, String key, String certificate)
            throws Exception {
        if (!Set.of("sfu-01","sfu-02").contains(node)) throw new IllegalArgumentException("INVALID_MEDIA_NODE");
        var endpoint = URI.create(url);
        if (key.isEmpty() && "127.0.0.1".equals(endpoint.getHost()))
            key = localKey(Path.of("config", node, "control.properties"));
        return new VideoServiceProcess(null, new VideoEngineClient(endpoint, key, trust(certificate)));
    }

    private static SSLContext trust(String certificate) throws Exception {
        return certificate.isBlank() ? null : TlsSupport.client(Path.of(certificate));
    }

    public static void runNode(String node) throws Exception {
        System.setProperty("mmr.server.config", "config/" + node + "/server.properties");
        if (!node.equals(ServerConfig.get("server.id", node)))
            throw new IllegalArgumentException("server.id must be " + node);
        try (var service = local(node)) {
            boolean loopback = service.client.local();
            Thread monitor = null;
            if (Boolean.parseBoolean(ServerConfig.get("monitor.enabled", Boolean.toString(!loopback)))) {
                monitor = HostMonitor.start(
                        ServerConfig.get("backend.url", ""), node,
                        ServerConfig.get("monitor.key", ""),
                        trust(ServerConfig.get("backend.certificate", "")));
            }
            var hook = new Thread(service::close);
            Runtime.getRuntime().addShutdownHook(hook);
            try {
                System.out.println(node + (loopback ? " ready on loopback" : " ready on LAN (HTTPS)"));
                service.process.waitFor();
            } finally {
                if (monitor != null) monitor.interrupt();
                try {
                    Runtime.getRuntime().removeShutdownHook(hook);
                } catch (IllegalStateException shuttingDown) {
                    // The JVM has already started its shutdown hooks.
                }
            }
        }
    }

    private static VideoServiceProcess local(String node) throws Exception {
        Path root = Path.of("").toAbsolutePath();
        Path binary =
                root.resolve(".tools/bin/mmr-video" + (node == null ? "" : "-" + node) + ".exe");
        Path go = root.resolve(".tools/go1.27.2/go/bin/go.exe");
        Path sources = root.resolve("media/video");
        Files.createDirectories(binary.getParent());
        long binaryTime = Files.exists(binary) ? Files.getLastModifiedTime(binary).toMillis() : 0;
        boolean rebuild;
        try (var files = Files.list(sources)) {
            rebuild =
                    files.filter(
                                    p ->
                                            p.toString().endsWith(".go")
                                                    || Set.of("go.mod", "go.sum")
                                                            .contains(p.getFileName().toString()))
                            .anyMatch(
                                    p -> {
                                        try {
                                            return Files.getLastModifiedTime(p).toMillis()
                                                    > binaryTime;
                                        } catch (Exception error) {
                                            return true;
                                        }
                                    });
        }
        if (rebuild) {
            if (!Files.isRegularFile(go))
                throw new IllegalStateException("RUN_INIT_GO_TOOLCHAIN_SCRIPT");
            ProcessBuilder builder =
                    new ProcessBuilder(
                                    go.toString(),
                                    "build",
                                    "-ldflags=-H=windowsgui",
                                    "-o",
                                    binary.toString(),
                                    ".")
                            .directory(sources.toFile());
            builder.environment().put("GOTOOLCHAIN", "local");
            builder.environment().put("GOCACHE", root.resolve(".tools/go-cache").toString());
            builder.environment().put("GOMODCACHE", root.resolve(".tools/go-modules").toString());
            builder.redirectOutput(ProcessBuilder.Redirect.DISCARD);
            builder.redirectError(ProcessBuilder.Redirect.DISCARD);
            Process build = builder.start();
            if (!build.waitFor(90, TimeUnit.SECONDS)) {
                build.destroyForcibly();
                throw new IllegalStateException("VIDEO_BUILD_TIMEOUT");
            }
            if (build.exitValue() != 0) throw new IllegalStateException("VIDEO_BUILD_FAILED");
        }
        String secret = ServerConfig.get("media.control.secret", "");
        if (secret.isEmpty())
            secret =
                    localKey(
                            node == null
                                    ? root.resolve("config/video-server.private.properties")
                                    : root.resolve("config/" + node + "/control.properties"));
        boolean first = "sfu-01".equals(node);
        int port =
                ServerConfig.getInt(
                        "media.control.port", node == null ? 8766 : first ? 8767 : 8768);
        String bind = node == null ? "127.0.0.1" : ServerConfig.get("media.control.bind", "127.0.0.1");
        boolean loopback = "127.0.0.1".equals(bind);
        if (!loopback && (!bind.matches("[0-9.]+") || !java.net.InetAddress.getByName(bind).isSiteLocalAddress()))
            throw new IllegalArgumentException("media.control.bind requires 127.0.0.1 or a private IPv4");
        boolean useTls = !loopback || (node != null
                && Boolean.parseBoolean(ServerConfig.get("media.control.tls", "false")));
        URI endpoint = URI.create((useTls ? "https://" : "http://") + bind + ":" + port);
        ProcessBuilder builder = new ProcessBuilder(binary.toString()).directory(root.toFile());
        SSLContext tls = null;
        if (useTls) {
            String cert = ServerConfig.get("media.tls.cert", "");
            String key = ServerConfig.get("media.tls.key", "");
            if (!Files.isRegularFile(Path.of(cert)) || !Files.isRegularFile(Path.of(key)))
                throw new IllegalArgumentException("HTTPS SFU requires media.tls.cert and media.tls.key");
            builder.environment().put("MMR_MEDIA_TLS_CERT", cert);
            builder.environment().put("MMR_MEDIA_TLS_KEY", key);
            tls = trust(cert);
        }
        if (node != null) {
            builder.environment()
                    .put(
                            "MMR_MEDIA_PORT_MIN",
                            ServerConfig.get("media.port.min", first ? "40000" : "41000"));
            builder.environment()
                    .put(
                            "MMR_MEDIA_PORT_MAX",
                            ServerConfig.get("media.port.max", first ? "40999" : "41999"));
            String mediaIp = ServerConfig.get("media.public.ip", "");
            builder.environment().put("MMR_MEDIA_PUBLIC_IP", !loopback && mediaIp.isBlank() ? bind : mediaIp);
        }
        builder.environment().put("MMR_MEDIA_CONTROL_SECRET", secret);
        builder.environment().put("MMR_MEDIA_CONTROL_PORT", Integer.toString(port));
        builder.environment().keySet().removeIf(key -> key.startsWith("MMR_") && !key.startsWith("MMR_MEDIA_"));
        builder.environment().put("MMR_MEDIA_CONTROL_BIND", bind);
        builder.redirectOutput(ProcessBuilder.Redirect.DISCARD);
        builder.redirectError(ProcessBuilder.Redirect.INHERIT);
        var candidate = new VideoEngineClient(endpoint, secret, tls);
        Process process = null;
        try {
            process = builder.start();
            long deadline = System.nanoTime() + Duration.ofSeconds(8).toNanos();
            while (process.isAlive() && System.nanoTime() < deadline) {
                try {
                    if (!candidate.ownsProcess(process.pid()))
                        throw new IllegalStateException(
                                "SFU already running at " + endpoint + " (PID " + candidate.processId() + ")");
                    if (process.isAlive()) return new VideoServiceProcess(process, candidate);
                    break;
                } catch (java.net.ConnectException notReady) {
                    Thread.sleep(100);
                }
            }
            throw new IllegalStateException("VIDEO_SERVICE_UNAVAILABLE at " + endpoint);
        } catch (Exception failure) {
            if (process != null && process.isAlive()) process.destroyForcibly();
            candidate.close();
            throw failure;
        }
    }

    private static String localKey(Path keyFile) throws Exception {
        Files.createDirectories(keyFile.getParent());
        Properties keys = new Properties();
        if (Files.exists(keyFile)) {
            try (var reader = Files.newBufferedReader(keyFile)) {
                keys.load(reader);
            }
        } else {
            byte[] bytes = new byte[32];
            new java.security.SecureRandom().nextBytes(bytes);
            keys.setProperty(
                    "control.key", Base64.getUrlEncoder().withoutPadding().encodeToString(bytes));
            try (var writer = Files.newBufferedWriter(keyFile, StandardOpenOption.CREATE_NEW)) {
                keys.store(writer, "Server-only video control; never copy to clients.");
            }
        }
        String secret = keys.getProperty("control.key", "");
        if (!secret.matches("[A-Za-z0-9_-]{43}"))
            throw new IllegalStateException("VIDEO_PRIVATE_CONFIG_INVALID");
        return secret;
    }

    @Override
    public void close() {
        if (process == null) {
            client.close();
            return;
        }
        if (!process.isAlive()) {
            client.close();
            return;
        }
        // Go only exposes /shutdown for loopback. Only the owning launcher has a Process.
        if (client.local()) client.shutdown();
        else process.destroy();
        client.close();
        try {
            if (!process.waitFor(6, TimeUnit.SECONDS)) process.destroyForcibly();
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            process.destroyForcibly();
        }
    }
}
