package client.media;

import com.google.gson.JsonObject;
import common.meeting.RoomSnapshot;
import common.meeting.RoomType;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

/** Shared by the four media controllers for one call. Each sender owns its offer.
 * The receiver answers on its own worker, so two simultaneous publishers cannot deadlock. */
final class DirectMedia implements VideoCallController.Signaling {
    interface Peer {
        String accept(String sdp) throws Exception;
        void answer(String sdp) throws Exception;
        boolean connected();
    }

    private static final class Link {
        final Peer peer;
        final String publication;
        boolean answered;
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
    private volatile boolean relay;

    DirectMedia(VideoCallController.Signaling signaling, Supplier<RoomSnapshot> room) {
        this.delegate = signaling;
        this.room = room;
    }

    static boolean enabled(VideoCallController.Signaling signaling) {
        if (!(signaling instanceof DirectMedia media) || media.relay) return false;
        var current = media.room.get();
        return current != null && current.roomType() == RoomType.PERSONAL;
    }

    @Override public CompletableFuture<JsonObject> request(String type, JsonObject body, String requestId) {
        if (type.endsWith("_PUBLISH") && enabled(this)) body.addProperty("direct", true);
        return delegate.request(type, body, requestId);
    }

    void event(String type, JsonObject body) {
        if (type.equals("DIRECT_RELAY")) relay = true;
        else if (answers.size() < 8)
            answers.put(body.get("publication").getAsString(), body.get("sdp").getAsString());
    }

    private void fallback() {
        if (relay) return;
        request("DIRECT_RELAY", new JsonObject(), UUID.randomUUID().toString())
                .thenRun(() -> relay = true);
    }

    static void published(VideoCallController.Signaling signaling, String kind, Peer peer, JsonObject reply)
            throws Exception {
        if (signaling instanceof DirectMedia media) {
            var old = media.links.remove(kind);
            if (old != null) media.answers.remove(old.publication);
            if (reply.has("direct") && reply.get("direct").getAsBoolean()) {
                media.links.put(kind, new Link(peer, reply.get("transport").getAsString()));
                return;
            }
            if (enabled(media)) media.relay = true;
        }
        peer.answer(reply.get("sdp").getAsString());
    }

    // Called by the controller's serialized watchdog, including while waiting for a second user.
    static boolean migrate(VideoCallController.Signaling signaling, String kind, Peer peer) {
        if (!(signaling instanceof DirectMedia media)) return false;
        var link = media.links.get(kind);
        if (link == null || link.peer != peer) return false;
        if (media.relay) return true;
        String answer = media.answers.remove(link.publication);
        if (answer != null && !link.answered) {
            try {
                peer.answer(answer);
                link.answered = true;
                link.waitingSince = System.nanoTime();
            } catch (Exception failure) {
                media.fallback();
            }
        }
        var room = media.room.get();
        if (room == null || room.participants().size() < 2 || peer.connected()) link.waitingSince = 0;
        else if (link.waitingSince == 0) link.waitingSince = System.nanoTime();
        else if (System.nanoTime() - link.waitingSince > TimeUnit.SECONDS.toNanos(5)) media.fallback();
        return media.relay;
    }

    static void received(VideoCallController.Signaling signaling, Peer peer, JsonObject body, JsonObject reply)
            throws Exception {
        if (!reply.has("direct") || !reply.get("direct").getAsBoolean()) {
            peer.answer(reply.get("sdp").getAsString());
            return;
        }
        try {
            var response = new JsonObject();
            response.add("publication", body.get("publication"));
            response.addProperty("sdp", peer.accept(reply.get("sdp").getAsString()));
            signaling.request("DIRECT_ANSWER", response, UUID.randomUUID().toString()).get(10, TimeUnit.SECONDS);
        } catch (Exception failure) {
            if (signaling instanceof DirectMedia media) media.fallback();
            throw failure;
        }
    }

    static boolean waiting(VideoCallController.Signaling signaling, String kind, Peer peer) {
        if (!(signaling instanceof DirectMedia media)) return false;
        var link = media.links.get(kind);
        return link != null && link.peer == peer;
    }
}
