package server.admin;

import com.google.gson.JsonObject;

import server.auth.OtpMailSender.MailDeliveryException;
import server.config.ServerConfig;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.Executor;
import java.util.function.ToDoubleFunction;

/** Detect crossings per metric so a full disk cannot mask a later CPU or network alert. */
final class ResourceMailAlerts {
    @FunctionalInterface
    interface Sender {
        void deliver(String to, String subject, String body) throws MailDeliveryException;
    }

    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm:ss")
            .withZone(ZoneId.of("Asia/Ho_Chi_Minh"));
    private static final Map<String, String> LABELS = Map.of(
            "cpu", "CPU", "ram", "RAM", "disk", "Ổ đĩa", "up", "Mạng gửi", "down", "Mạng nhận");
    private static final class State {
        int sent;
        boolean pending;
        long retryAt, lastSample, lowSince;
    }

    private final Map<String, State> states = new HashMap<>();
    private final String recipient;
    private final Executor executor;
    private final Sender sender;
    private final ToDoubleFunction<String> bandwidth;

    ResourceMailAlerts(String recipient, Executor executor, Sender sender, ToDoubleFunction<String> bandwidth) {
        this.recipient = recipient.strip();
        this.executor = executor;
        this.sender = sender;
        this.bandwidth = bandwidth;
    }

    static double configuredMbps(String key) {
        try {
            return Double.parseDouble(ServerConfig.get(key, "0"));
        } catch (NumberFormatException invalid) {
            return 0;
        }
    }

    boolean enabled() {
        return !recipient.isEmpty();
    }

    synchronized void review(JsonObject hosts) {
        if (!enabled()) return;
        for (var host : hosts.entrySet()) {
            var sample = host.getValue().getAsJsonObject();
            if (!sample.get("online").getAsBoolean()) continue;
            String id = host.getKey();
            long now = sample.get("time").getAsLong();
            var changes = new HashMap<State, Integer>();
            var lines = new ArrayList<String>();
            for (var metric : LABELS.entrySet()) {
                String key = metric.getKey();
                if (!sample.has(key)) continue;
                double value = sample.get(key).getAsDouble();
                if (key.equals("up") || key.equals("down")) {
                    double mbps = bandwidth.applyAsDouble("monitor." + id + "." + key + ".mbps");
                    if (!Double.isFinite(mbps) || mbps <= 0) continue;
                    value = value * 100 / mbps;
                }
                var state = states.computeIfAbsent(id + "." + key, ignored -> new State());
                if (now <= state.lastSample) continue;
                if (now - state.lastSample >= 20_000 || value > 80) state.lowSince = 0;
                state.lastSample = now;
                if (value <= 80 && state.lowSince == 0) state.lowSince = now;
                if (state.pending || now < state.retryAt) continue;
                int level = value >= 92 ? 92 : value >= 90 ? 90 : 0;
                boolean recovered = state.sent > 0 && state.lowSince != 0 && now - state.lowSince >= 30_000;
                if (!recovered && level <= state.sent) continue;
                changes.put(state, level);
                state.pending = true;
                lines.add(String.format(Locale.ROOT, "%s %.1f%% (%s)", metric.getValue(), value,
                        recovered ? "đã phục hồi" : "đạt ngưỡng " + level + "%"));
            }
            if (changes.isEmpty()) continue;
            String title = changes.values().stream().anyMatch(level -> level > 0)
                    ? "Cảnh báo tài nguyên" : "Tài nguyên đã phục hồi";
            String body = "Máy chủ " + id + " · " + TIME.format(Instant.ofEpochMilli(now))
                    + " (giờ Việt Nam)\n" + String.join("\n", lines);
            executor.execute(() -> {
                boolean delivered = false;
                try {
                    sender.deliver(recipient, "MiniMeetingRoom · " + title + " · " + id, body);
                    delivered = true;
                } catch (MailDeliveryException unavailable) {
                    System.err.println("RESOURCE_MAIL_FAILED " + id);
                } finally {
                    synchronized (ResourceMailAlerts.this) {
                        for (var entry : changes.entrySet()) {
                            var state = entry.getKey();
                            state.pending = false;
                            if (delivered) state.sent = entry.getValue();
                            state.retryAt = delivered ? 0 : state.lastSample + 60_000;
                        }
                    }
                }
            });
        }
    }
}
