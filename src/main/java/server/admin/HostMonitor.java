package server.admin;

import com.google.gson.*;
import com.sun.management.OperatingSystemMXBean;

import java.lang.management.ManagementFactory;
import java.net.URI;
import java.net.http.*;
import java.nio.file.*;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import javax.net.ssl.SSLContext;

/** Samples a whole host. The same probe can run independently on each VPS. */
public final class HostMonitor implements AutoCloseable {
    private Process counters;
    private static final Map<String, JsonObject> HOSTS = new ConcurrentHashMap<>();
    private final OperatingSystemMXBean os =
            (OperatingSystemMXBean) ManagementFactory.getOperatingSystemMXBean();
    private final String network = System.getenv().getOrDefault("MMR_MONITOR_INTERFACE", "");
    private long rx, tx, previous;
    private double disk;
    private long diskTime;

    static double ramPercent(long total, long free, List<String> memInfo) {
        // Linux can reclaim page cache. Only use host figures if the JVM sees the same total.
        long hostKiB = -1, availableKiB = -1;
        for (String line : memInfo) {
            if (!line.startsWith("MemTotal:") && !line.startsWith("MemAvailable:")) continue;
            String[] fields = line.split("\\s+");
            if (fields.length != 3 || !fields[2].equals("kB")) continue;
            try {
                long kib = Long.parseLong(fields[1]);
                if (fields[0].equals("MemTotal:")) hostKiB = kib;
                else if (fields[0].equals("MemAvailable:")) availableKiB = kib;
            } catch (NumberFormatException invalid) {
                // Fall back to the JVM if either counter cannot be parsed.
            }
        }
        if (hostKiB > 0 && hostKiB == total / 1024 && availableKiB >= 0 && availableKiB <= hostKiB)
            free = availableKiB * 1024;
        return 100.0 * (total - free) / total;
    }

    public synchronized JsonObject sample() {
        var o = new JsonObject();
        o.addProperty("cpu", Math.max(0, os.getCpuLoad() * 100));
        long total = os.getTotalMemorySize();
        List<String> memInfo = List.of();
        var path = Path.of("/proc/meminfo");
        if (Files.isReadable(path)) {
            try {
                memInfo = Files.readAllLines(path);
            } catch (java.io.IOException unavailable) {
                // Keep the JVM reading if procfs is unavailable.
            }
        }
        o.addProperty("ram", ramPercent(total, os.getFreeMemorySize(), memInfo));
        o.addProperty("ramGb", total / 1073741824.0);
        var root = new java.io.File(".").getAbsoluteFile();
        if (System.currentTimeMillis() - diskTime >= 60000) {
            disk =
                    100.0
                            * (root.getTotalSpace() - root.getUsableSpace())
                            / Math.max(1L, root.getTotalSpace());
            diskTime = System.currentTimeMillis();
        }
        o.addProperty("disk", disk);
        try {
            long down = 0, up = 0;
            if (Files.isReadable(Path.of("/proc/net/dev"))) {
                boolean found = false;
                for (String line : Files.readAllLines(Path.of("/proc/net/dev"))) {
                    if (!line.contains(":") || line.trim().startsWith("lo:")) continue;
                    if (!network.isEmpty() && !line.trim().startsWith(network + ":")) continue;
                    found = true;
                    String[] fields = line.split(":")[1].strip().split("\\s+");
                    down += Long.parseLong(fields[0]);
                    up += Long.parseLong(fields[8]);
                }
                if (!found) return o;
            } else if (System.getProperty("os.name").startsWith("Windows")) {
                if (counters == null || !counters.isAlive())
                    counters =
                            new ProcessBuilder(
                                            "powershell.exe",
                                            "-NoProfile",
                                            "-NonInteractive",
                                            "-WindowStyle",
                                            "Hidden",
                                            "-Command",
                                            "while($null -ne"
                                                + " [Console]::ReadLine()){$r=0L;$s=0L;foreach($n"
                                                + " in [Net.NetworkInformation.NetworkInterface]::GetAllNetworkInterfaces()){if($n.OperationalStatus"
                                                + " -eq 'Up' -and $n.NetworkInterfaceType -ne"
                                                + " 'Loopback'){"
                                                + "$v=$n.GetIPv4Statistics();$r+=$v.BytesReceived;$s+=$v.BytesSent}};[Console]::WriteLine([string]$r+','+[string]$s)}")
                                    .redirectError(ProcessBuilder.Redirect.DISCARD)
                                    .start();
                counters.outputWriter().write("\n");
                counters.outputWriter().flush();
                var reader = counters.inputReader();
                long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
                while (counters.isAlive() && !reader.ready() && System.nanoTime() < deadline)
                    Thread.sleep(10);
                if (!reader.ready()) {
                    close();
                    return o;
                }
                String[] values = reader.readLine().split(",");
                down = Long.parseLong(values[0]);
                up = Long.parseLong(values[1]);
            } else return o;
            long now = System.nanoTime();
            if (previous != 0 && down >= rx && up >= tx) {
                o.addProperty("down", (down - rx) * 8000.0 / (now - previous));
                o.addProperty("up", (up - tx) * 8000.0 / (now - previous));
            }
            rx = down;
            tx = up;
            previous = now;
        } catch (InterruptedException stopped) {
            Thread.currentThread().interrupt();
        } catch (Exception unavailable) {
            close();
        }
        return o;
    }

    @Override
    public synchronized void close() {
        if (counters != null) {
            counters.destroyForcibly();
            counters = null;
        }
        previous = 0;
    }

    public static void record(String id, JsonObject data) {
        var sample = new JsonObject();
        for (String key :
                List.of("cpu", "ram", "disk", "ramGb", "up", "down", "streams", "relays")) {
            if (data.has(key)) {
                double v = data.get(key).getAsDouble();
                if (!Double.isFinite(v) || v < 0) throw new IllegalArgumentException();
                sample.addProperty(key, v);
            }
        }
        sample.addProperty("time", System.currentTimeMillis());
        HOSTS.put(id, sample);
    }

    static JsonObject hosts() {
        var result = new JsonObject();
        HOSTS.forEach(
                (id, stats) -> {
                    var copy = stats.deepCopy();
                    copy.addProperty(
                            "online",
                            System.currentTimeMillis() - stats.get("time").getAsLong() < 20000);
                    for (String direction : List.of("up", "down")) {
                        double limit = ResourceMailAlerts.configuredMbps("monitor." + id + "." + direction + ".mbps");
                        if (Double.isFinite(limit) && limit > 0) copy.addProperty(direction + "Limit", limit);
                    }
                    result.add(id, copy);
                });
        return result;
    }

    public static void main(String[] args) throws Exception {
        String key = System.getenv("MMR_AGENT_KEY");
        if (args.length != 2) throw new IllegalArgumentException("HTTPS URL and node id required");
        publish(endpoint(args[0], args[1], key), key, null);
    }

    public static Thread start(String backend, String id, String key, SSLContext tls) {
        var endpoint = endpoint(backend, id, key);
        return Thread.ofPlatform().daemon().name("monitor-" + id).start(() -> {
            try {
                publish(endpoint, key, tls);
            } catch (InterruptedException stopped) {
                Thread.currentThread().interrupt();
            }
        });
    }

    private static URI endpoint(String backend, String id, String key) {
        var base = URI.create(backend);
        if (!"https".equals(base.getScheme()) || base.getHost() == null
                || base.getUserInfo() != null || base.getQuery() != null || base.getFragment() != null
                || !base.getPath().matches("/?") || !id.matches("[a-z0-9-]{1,64}")
                || key == null || key.length() < 32)
            throw new IllegalArgumentException("HTTPS backend URL, node id and monitor key required");
        return base.resolve("/api/monitor/" + id);
    }

    private static void publish(URI endpoint, String key, SSLContext tls) throws InterruptedException {
        var builder = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(4));
        if (tls != null) builder.sslContext(tls);
        String port = System.getenv().getOrDefault("MMR_TURN_METRICS_PORT", "9641");
        boolean turn = endpoint.getPath().endsWith("/stun") && port.matches("[1-9][0-9]{0,4}")
                && Integer.parseInt(port) <= 65535;
        try (var probe = new HostMonitor(); var client = builder.build()) {
            while (!Thread.currentThread().isInterrupted()) {
                var sample = probe.sample();
                if (turn) {
                    try {
                        var metrics = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/metrics"))
                                .timeout(Duration.ofSeconds(1)).GET().build();
                        var response = client.send(metrics, HttpResponse.BodyHandlers.ofString());
                        if (response.statusCode() == 200) {
                            long count = allocations(response.body());
                            if (count >= 0) sample.addProperty("relays", count);
                        }
                    } catch (java.io.IOException unavailable) {
                        // Metrics are optional. Do not drop the host sample or report a false zero.
                    }
                }
                var req =
                        HttpRequest.newBuilder(endpoint)
                                .timeout(Duration.ofSeconds(5))
                                .header("Authorization", "Bearer " + key)
                                .POST(
                                        HttpRequest.BodyPublishers.ofString(
                                                sample.toString()))
                                .build();
                try {
                    int status =
                            client.send(req, HttpResponse.BodyHandlers.discarding()).statusCode();
                    if (status != 204) System.err.println("MONITOR_HTTP_" + status);
                } catch (java.io.IOException e) {
                    System.err.println("MONITOR_OFFLINE");
                }
                Thread.sleep(5000);
            }
        }
    }

    static long allocations(String metrics) {
        long total = 0;
        boolean found = false;
        var rows = java.util.regex.Pattern.compile(
                "(?m)^turn_total_allocations(?:\\{[^}\\r\\n]*})?[ \\t]+([^\\s]+)").matcher(metrics);
        while (rows.find()) {
            try {
                long value = new java.math.BigDecimal(rows.group(1)).longValueExact();
                if (value < 0) return -1;
                total = Math.addExact(total, value);
                found = true;
            } catch (NumberFormatException | ArithmeticException invalid) {
                return -1;
            }
        }
        return found ? total : -1;
    }
}
