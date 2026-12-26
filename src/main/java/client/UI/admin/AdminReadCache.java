package client.UI.admin;

import com.google.gson.JsonObject;

import javafx.application.Platform;

import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.BiConsumer;
import java.util.function.LongSupplier;

/** One Admin window. All lookups, invalidations and callbacks run on the FX thread. */
final class AdminReadCache {
    static final class Superseded extends java.util.concurrent.CancellationException {}
    private record Key(String action, JsonObject params) {}
    private record Entry(JsonObject data, long time) {}

    private final Glass.Api api;
    private final LongSupplier clock;
    private final LinkedHashMap<Key, Entry> pages = new LinkedHashMap<>(32, .75f, true);
    private final LinkedHashMap<Key, Entry> images = new LinkedHashMap<>(32, .75f, true);
    private final Map<Key, CompletableFuture<JsonObject>> pending = new HashMap<>();
    private static final Key LIVE = new Key("ADMIN_LIVE", new JsonObject());

    AdminReadCache(Glass.Api api, LongSupplier clock) {
        this.api = api;
        this.clock = clock;
    }

    void expireLive() {
        pages.remove(LIVE);
    }

    JsonObject recentLive() {
        var entry = pages.get(LIVE);
        return entry != null && clock.getAsLong() - entry.time < TimeUnit.SECONDS.toNanos(5)
                ? entry.data.deepCopy() : null;
    }

    private static int lifetime(String action, boolean maintenance) {
        return switch (action) {
            case "ADMIN_DRAFT" -> maintenance ? 30 : 300;
            case "ADMIN_OVERVIEW", "ADMIN_SFU_LIST" -> 300;
            case "ADMIN_FEEDBACK", "ADMIN_LOG", "ADMIN_TRASH" -> 30;
            case "ADMIN_EFFECT_LIST" -> 600;
            case "ADMIN_EFFECT_IMAGE" -> Integer.MAX_VALUE;
            case "ADMIN_LIVE" -> 5;
            default -> 0;
        };
    }

    void request(String action, JsonObject params, boolean maintenance,
            BiConsumer<JsonObject, Throwable> reply) {
        int ttl = lifetime(action, maintenance);
        if (ttl == 0) {
            // Reads issued after a write wait behind it on the session owner.
            // Do not let an immediate tab switch bypass that ordering via RAM.
            invalidateForWrite(action);
            api.call(action, params).whenComplete((data, error) ->
                    Platform.runLater(() -> reply.accept(data, error)));
            return;
        }
        var key = new Key(action, params.deepCopy());
        boolean image = action.equals("ADMIN_EFFECT_IMAGE");
        var entries = image ? images : pages;
        var entry = entries.get(key);
        long age = entry == null ? Long.MAX_VALUE : clock.getAsLong() - entry.time;
        if (age < TimeUnit.SECONDS.toNanos(ttl)) {
            reply.accept(entry.data.deepCopy(), null);
            return;
        }
        // Only render twice for replaceable views. Dialogs, live controls and the
        // effect bridge require exactly one reply per request.
        boolean preview = age < TimeUnit.SECONDS.toNanos(ttl + 30L) && switch (action) {
            case "ADMIN_OVERVIEW", "ADMIN_SFU_LIST", "ADMIN_DRAFT",
                    "ADMIN_FEEDBACK", "ADMIN_TRASH", "ADMIN_LOG" -> true;
            default -> false;
        };
        if (preview) reply.accept(entry.data.deepCopy(), null);
        var request = pending.get(key);
        if (request == null) {
            var shared = new CompletableFuture<JsonObject>();
            pending.put(key, shared);
            api.call(action, params).whenComplete((data, error) -> Platform.runLater(() -> {
                boolean current = pending.remove(key, shared);
                if (error != null) {
                    shared.completeExceptionally(error);
                    return;
                }
                if (!current) {
                    shared.completeExceptionally(new Superseded());
                    return;
                }
                entries.put(key, new Entry(data.deepCopy(), clock.getAsLong()));
                if (action.equals("ADMIN_OVERVIEW") && data.has("hosts"))
                    pages.put(LIVE, entries.get(key));
                // Each image chunk is at most 72 KiB before Base64 encoding.
                while (entries.size() > (image ? 96 : 48)) entries.pollFirstEntry();
                shared.complete(data);
            }));
            request = shared;
        }
        request.whenComplete((data, error) -> {
            if (error != null) reply.accept(null, error);
            else if (!preview || !entry.data.equals(data)) reply.accept(data.deepCopy(), null);
        });
    }

    private void invalidateForWrite(String action) {
        switch (action) {
            case "ADMIN_SAVE" -> invalidate("ADMIN_DRAFT", "ADMIN_LOG");
            case "ADMIN_SYNC" -> invalidate("ADMIN_DRAFT", "ADMIN_LOG", "ADMIN_EFFECT_LIST");
            case "ADMIN_REPLY" -> invalidate("ADMIN_FEEDBACK", "ADMIN_OVERVIEW", "ADMIN_LOG");
            case "ADMIN_PURGE" -> invalidate("ADMIN_TRASH", "ADMIN_OVERVIEW", "ADMIN_LOG");
            case "ADMIN_ADMISSION" -> invalidate("ADMIN_LIVE", "ADMIN_OVERVIEW", "ADMIN_LOG");
            case "ADMIN_EFFECT_CHANGE" -> invalidate("ADMIN_EFFECT_LIST", "ADMIN_LOG");
        }
    }

    private void invalidate(String... actions) {
        var types = Set.of(actions);
        pages.keySet().removeIf(key -> types.contains(key.action));
        pending.keySet().removeIf(key -> types.contains(key.action));
    }

    void settingsChanged() {
        invalidate("ADMIN_DRAFT", "ADMIN_EFFECT_LIST", "ADMIN_LOG");
    }

    void clear() {
        pages.clear();
        images.clear();
        pending.clear();
    }
}
