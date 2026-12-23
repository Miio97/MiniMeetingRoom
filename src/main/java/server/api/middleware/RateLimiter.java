package server.api.middleware;

import server.api.ApiError;

import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

/** One set of request windows per HTTPS server, shared across all controllers. */
public final class RateLimiter {
    private final ConcurrentHashMap<String, Window> rates = new ConcurrentHashMap<>();
    private static final class Window { long start = System.nanoTime(); int count; }

    public void checkRequest(String address, boolean auth) {
        if (!allow(address, auth ? 30 : 180, auth ? "auth" : "api"))
            throw new ApiError(429, "RATE_LIMIT");
    }

    public void checkRoomPin(String tokenHash) {
        if (!allow(tokenHash, 5, "room-pin")) throw new ApiError(429, "PIN_RATE_LIMIT");
    }

    private boolean allow(String identity, int limit, String bucket) {
        long now = System.nanoTime();
        rates.entrySet().removeIf(entry -> now - entry.getValue().start > TimeUnit.MINUTES.toNanos(2));
        String key = bucket + ":" + identity;
        if (rates.size() >= 4096 && !rates.containsKey(key)) return false;
        Window window = rates.computeIfAbsent(key, ignored -> new Window());
        synchronized (window) {
            if (now - window.start >= TimeUnit.MINUTES.toNanos(1)) { window.start = now; window.count = 0; }
            return ++window.count <= limit;
        }
    }
}
