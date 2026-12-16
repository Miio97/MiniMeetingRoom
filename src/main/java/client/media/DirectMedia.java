package client.media;

import com.google.gson.JsonObject;

import common.meeting.RoomSnapshot;
import common.meeting.RoomType;

import dev.onvoid.webrtc.*;

import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

/**
 * Shared by the four media controllers for one call. Each sender owns its offer. The receiver
 * answers on its own worker, so two simultaneous publishers cannot deadlock.
 */
final class DirectMedia implements VideoCallController.Signaling {
    interface Peer {
        String accept(String sdp) throws Exception;

        void answer(String sdp) throws Exception;

        boolean connected();

        CompletableFuture<RTCStatsReport> statsAsync();

        void turnLimit();
    }

    private static final class Link {
        final Peer peer;
        final String publication;
        boolean answered;
        volatile boolean replace;
        boolean limited;
        long lastStats;
        long waitingSince;

        Link(Peer peer, String publication) {
            this.peer = peer;
            this.publication = publication;
        }
    }

    private final VideoCallController.Signaling delegate;
    private final Supplier<RoomSnapshot> room;
    private final ConcurrentHashMap<String, Link> links = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, String> answers = new ConcurrentHashMap<>();
    private final java.util.concurrent.atomic.AtomicBoolean failed =
            new java.util.concurrent.atomic.AtomicBoolean();
    private final java.util.concurrent.atomic.AtomicBoolean turn =
            new java.util.concurrent.atomic.AtomicBoolean();
    private JsonObject ice;
    private long refresh;
    private CompletableFuture<JsonObject> pendingIce;

    DirectMedia(VideoCallController.Signaling signaling, Supplier<RoomSnapshot> room) {
        this.delegate = signaling;
        this.room = room;
    }

    static boolean enabled(VideoCallController.Signaling signaling) {
        if (!(signaling instanceof DirectMedia media)) return false;
        var current = media.room.get();
        return current != null && current.roomType() == RoomType.PERSONAL;
    }

    @Override
    public CompletableFuture<JsonObject> request(String type, JsonObject body, String requestId) {
        if (type.endsWith("_PUBLISH") && enabled(this)) body.addProperty("direct", true);
        return delegate.request(type, body, requestId);
    }

    private synchronized CompletableFuture<JsonObject> servers() {
        if (ice != null && System.nanoTime() < refresh)
            return CompletableFuture.completedFuture(ice);
        if (pendingIce == null || pendingIce.isDone()) {
            pendingIce =
                    request("ICE_CONFIG", new JsonObject(), UUID.randomUUID().toString())
                            .thenApply(
                                    config -> {
                                        synchronized (this) {
                                            ice = config;
                                            refresh =
                                                    System.nanoTime()
                                                            + TimeUnit.MINUTES.toNanos(45);
                                        }
                                        return config;
                                    });
        }
        return pendingIce;
    }

    static RTCConfiguration configuration(VideoCallController.Signaling signaling) {
        var config = new RTCConfiguration();
        if (!(signaling instanceof DirectMedia media)) return config;
        try {
            var result = media.servers().get(5, TimeUnit.SECONDS);
            if (!result.has("iceServers")) return config;
            for (var item : result.getAsJsonArray("iceServers")) {
                var data = item.getAsJsonObject();
                var server = new RTCIceServer();
                var urls = data.get("urls");
                if (urls.isJsonArray())
                    urls.getAsJsonArray().forEach(url -> server.urls.add(url.getAsString()));
                else server.urls.add(urls.getAsString());
                if (data.has("username")) server.username = data.get("username").getAsString();
                if (data.has("credential")) server.password = data.get("credential").getAsString();
                config.iceServers.add(server);
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        } catch (Exception unavailable) {
            // Legacy servers can still negotiate local candidates.
        }
        return config;
    }

    // VPN adapters or unreachable ICE servers can delay COMPLETE after usable addresses exist.
    static String description(RTCPeerConnection peer, CompletableFuture<Void> gathered)
            throws Exception {
        try {
            gathered.get(3500, TimeUnit.MILLISECONDS);
        } catch (java.util.concurrent.TimeoutException slowAdapter) {
            var local = peer.getLocalDescription();
            if (local != null && local.sdp.contains("a=candidate:")) return local.sdp;
            gathered.get(6, TimeUnit.SECONDS);
        }
        return peer.getLocalDescription().sdp;
    }

    void event(String type, JsonObject body) {
        switch (type) {
            case "DIRECT_RESET" -> {
                links.values().forEach(link -> link.replace = true);
                answers.clear();
                failed.set(false);
                turn.set(false);
            }
            case "DIRECT_TURN" -> turn.set(true);
            case "DIRECT_FAILED" -> failed.set(true);
            case "DIRECT_ANSWER" -> {
                if (answers.size() < 8)
                    answers.put(
                            body.get("publication").getAsString(), body.get("sdp").getAsString());
            }
        }
    }

    private void report(String type, java.util.concurrent.atomic.AtomicBoolean flag) {
        if (!flag.compareAndSet(false, true)) return;
        request(type, new JsonObject(), UUID.randomUUID().toString())
                .whenComplete(
                        (reply, error) -> {
                            if (error != null) flag.set(false);
                        });
    }

    private void failure() {
        report("DIRECT_FAILED", failed);
    }

    static boolean usingTurn(RTCStatsReport report) {
        if (report == null) return false;
        var stats = report.getStats();
        for (var row : stats.values()) {
            if (row.getType() != RTCStatsType.TRANSPORT) continue;
            var pair = stats.get(row.getAttributes().get("selectedCandidatePairId"));
            if (pair == null) continue;
            for (String side : java.util.List.of("localCandidateId", "remoteCandidateId")) {
                var candidate = stats.get(pair.getAttributes().get(side));
                if (candidate != null
                        && "relay".equals(candidate.getAttributes().get("candidateType")))
                    return true;
            }
        }
        return false;
    }

    private void monitor(Link link) {
        if (turn.get()) {
            if (!link.limited) {
                link.peer.turnLimit();
                link.limited = true;
            }
        } else if (System.nanoTime() - link.lastStats > TimeUnit.SECONDS.toNanos(3)) {
            link.lastStats = System.nanoTime();
            link.peer
                    .statsAsync()
                    .thenAccept(
                            report -> {
                                if (links.containsValue(link) && !link.replace && usingTurn(report))
                                    report("DIRECT_TURN", turn);
                            });
        }
    }

    static void published(
            VideoCallController.Signaling signaling, String kind, Peer peer, JsonObject reply)
            throws Exception {
        if (signaling instanceof DirectMedia media) {
            var old = media.links.remove(kind);
            if (old != null) media.answers.remove(old.publication);
            if (reply.has("direct") && reply.get("direct").getAsBoolean()) {
                media.failed.set(false);
                media.links.put(kind, new Link(peer, reply.get("transport").getAsString()));
                return;
            }
        }
        peer.answer(reply.get("sdp").getAsString());
    }

    // Called by the controller's serialized watchdog, including while waiting for a second user.
    static boolean migrate(VideoCallController.Signaling signaling, String kind, Peer peer) {
        if (!(signaling instanceof DirectMedia media)) return false;
        var link = media.links.get(kind);
        if (link == null || link.peer != peer) return false;
        if (link.replace) return true;
        String answer = media.answers.remove(link.publication);
        if (answer != null && !link.answered) {
            try {
                peer.answer(answer);
                link.answered = true;
                link.waitingSince = System.nanoTime();
            } catch (Exception failure) {
                media.failure();
            }
        }
        var room = media.room.get();
        if (room == null || room.participants().size() < 2 || peer.connected())
            link.waitingSince = 0;
        else if (link.waitingSince == 0) link.waitingSince = System.nanoTime();
        else if (System.nanoTime() - link.waitingSince > TimeUnit.SECONDS.toNanos(15))
            media.failure();
        if (peer.connected()) media.monitor(link);
        return false;
    }

    static void received(
            VideoCallController.Signaling signaling, Peer peer, JsonObject body, JsonObject reply)
            throws Exception {
        if (!reply.has("direct") || !reply.get("direct").getAsBoolean()) {
            peer.answer(reply.get("sdp").getAsString());
            return;
        }
        try {
            var response = new JsonObject();
            response.add("publication", body.get("publication"));
            response.addProperty("sdp", peer.accept(reply.get("sdp").getAsString()));
            signaling
                    .request("DIRECT_ANSWER", response, UUID.randomUUID().toString())
                    .get(10, TimeUnit.SECONDS);
        } catch (Exception failure) {
            if (signaling instanceof DirectMedia media) media.failure();
            throw failure;
        }
    }

    static boolean waiting(VideoCallController.Signaling signaling, String kind, Peer peer) {
        if (!(signaling instanceof DirectMedia media)) return false;
        var link = media.links.get(kind);
        return link != null && link.peer == peer;
    }
}
