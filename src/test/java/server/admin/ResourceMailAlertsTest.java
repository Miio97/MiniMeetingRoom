package server.admin;

import static org.junit.jupiter.api.Assertions.*;

import com.google.gson.JsonObject;

import org.junit.jupiter.api.Test;

import server.auth.OtpMailSender.MailDeliveryException;

import java.util.ArrayList;
import java.util.concurrent.atomic.AtomicInteger;

class ResourceMailAlertsTest {
    private final ArrayList<String> messages = new ArrayList<>();
    private final ResourceMailAlerts alerts = new ResourceMailAlerts(
            "ops@example.invalid", Runnable::run, (to, subject, body) -> messages.add(body),
            key -> key.equals("monitor.sfu-01.up.mbps") ? 1000 : 0);

    private static JsonObject host(String name, int second, double cpu, double disk, double up) {
        var sample = new JsonObject();
        sample.addProperty("time", 1_800_000_000_000L + second * 1000L);
        sample.addProperty("online", true);
        sample.addProperty("cpu", cpu);
        sample.addProperty("disk", disk);
        sample.addProperty("up", up);
        var hosts = new JsonObject();
        hosts.add(name, sample);
        return hosts;
    }

    @Test
    void groupsNewAlertsAndEscalatesEachMetricIndependently() {
        alerts.review(host("sfu-01", 0, 89.9, 90, 900));
        alerts.review(host("sfu-01", 5, 89.9, 91, 910));
        assertEquals(1, messages.size());
        assertTrue(messages.get(0).contains("Ổ đĩa 90.0%"));
        assertTrue(messages.get(0).contains("Mạng gửi 90.0%"));
        alerts.review(host("sfu-01", 10, 90, 92, 899));
        alerts.review(host("sfu-01", 15, 90, 96, 901));
        assertEquals(2, messages.size());
        assertTrue(messages.get(1).contains("CPU 90.0%"));
        assertTrue(messages.get(1).contains("đạt ngưỡng 92%"));
        alerts.review(host("sfu-02", 15, 0, 0, 950));
        assertEquals(2, messages.size(), "Mbps alone cannot determine the load percentage");
        alerts.review(host("sfu-02", 20, 92, 0, 0));
        assertTrue(messages.get(2).contains("sfu-02"));
    }

    @Test
    void recoveryRequiresContinuousFreshMeasurementsThenRearms() {
        alerts.review(host("backend", 0, 95, 0, 0));
        alerts.review(host("backend", 5, 80, 0, 0));
        var stale = host("backend", 35, 80, 0, 0);
        stale.getAsJsonObject("backend").addProperty("online", false);
        alerts.review(stale);
        for (int second = 40; second < 70; second += 5)
            alerts.review(host("backend", second, 80, 0, 0));
        assertEquals(1, messages.size());
        alerts.review(host("backend", 70, 80, 0, 0));
        assertTrue(messages.get(1).contains("đã phục hồi"));
        alerts.review(host("backend", 75, 90, 0, 0));
        assertEquals(3, messages.size());
    }

    @Test
    void skipsDisabledMailAndDoesNotQueueDuplicatesDuringDelivery() {
        var queue = new ArrayList<Runnable>();
        var disabled = new ResourceMailAlerts("  ", queue::add, (to, title, body) -> fail(), k -> 0);
        disabled.review(host("stun", 0, 100, 100, 100));
        assertTrue(queue.isEmpty());
        var active = new ResourceMailAlerts("ops@example.invalid", queue::add,
                (to, title, body) -> messages.add(body), k -> 0);
        active.review(host("stun", 0, 92, 0, 0));
        active.review(host("stun", 5, 93, 0, 0));
        assertEquals(1, queue.size());
        assertTrue(messages.isEmpty());
        queue.removeFirst().run();
        active.review(host("stun", 10, 97, 0, 0));
        assertTrue(queue.isEmpty());
        assertEquals(1, messages.size());
    }

    @Test
    void failedMailRetriesAfterOneMinuteWhileProblemPersists() {
        var attempts = new AtomicInteger();
        var active = new ResourceMailAlerts("ops@example.invalid", Runnable::run,
                (to, title, body) -> {
                    if (attempts.incrementAndGet() == 1) throw new MailDeliveryException();
                }, k -> 0);
        for (int second = 0; second <= 120; second += 5)
            active.review(host("sfu-02", second, 91, 0, 0));
        assertEquals(2, attempts.get());
    }
}
