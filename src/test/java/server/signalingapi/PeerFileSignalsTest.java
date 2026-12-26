package server.signalingapi;

import com.google.gson.JsonObject;
import common.signaling.SignalException;
import common.signaling.SignalMessage;
import common.signaling.SignalWire;
import org.junit.jupiter.api.Test;
import server.auth.SessionPrincipal;

import java.time.Instant;
import java.util.Base64;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PeerFileSignalsTest {
    private static final Instant NOW = Instant.parse("2026-12-01T10:00:00Z");
    private static final SessionPrincipal OWNER =
            new SessionPrincipal(1, 2, "\u2028".repeat(100), NOW.plusSeconds(60), "A".repeat(43));
    private final PeerFileSignals signals = new PeerFileSignals();

    @Test
    void shareAcceptsOnlyBoundedMetadata() throws Exception {
        JsonObject offer = offer();
        offer.addProperty("payload", "dGVzdA==");
        assertEquals("INVALID_REQUEST", assertThrows(SignalException.class, () -> share(offer)).code());
        offer.remove("payload");
        offer.addProperty("port", 65536);
        assertEquals("INVALID_REQUEST", assertThrows(SignalException.class, () -> share(offer)).code());
        offer.addProperty("port", 55001);
        offer.addProperty("name", "../file");
        assertEquals("INVALID_REQUEST", assertThrows(SignalException.class, () -> share(offer)).code());
        offer.addProperty("name", "file.txt");
        long id = share(offer).file().id();
        assertFalse(share(offer).added());
        assertEquals(id, share(offer).file().id());
    }

    @Test
    void isolatesRoomsAndOnlyOwnerCanWithdraw() throws Exception {
        JsonObject body = offer();
        long id = share(body).file().id();
        JsonObject withdrawal = new JsonObject();
        withdrawal.add("shareId", body.get("shareId"));
        JsonObject request = new JsonObject();
        request.addProperty("fileId", id);
        assertFalse(signals.unpublish("room", "another-connection", withdrawal));
        assertFalse(signals.unpublish("different-room", "owner-connection", withdrawal));
        assertTrue(signals.list("different-room", after(0)).getAsJsonArray("files").isEmpty());
        assertEquals("P2P_FILE_UNAVAILABLE", assertThrows(SignalException.class,
                () -> signals.request("different-room", NOW, request, ignored -> true)).code());
        assertEquals("P2P_FILE_UNAVAILABLE", assertThrows(SignalException.class,
                () -> signals.request("room", NOW, request, ignored -> false)).code());

        JsonObject grant = signals.request("room", NOW, request, "owner-connection"::equals);
        assertEquals("26.1.2.3", grant.get("address").getAsString());
        assertTrue(grant.has("ticket"));
        assertFalse(grant.has("secret"));
        assertTrue(signals.unpublish("room", "owner-connection", withdrawal));
        assertFalse(signals.unpublish("room", "owner-connection", withdrawal));
        assertTrue(signals.list("room", after(0)).getAsJsonArray("files").isEmpty());
    }

    @Test
    void pagesInOrderWithinMinimumSignalingFrame() throws Exception {
        for (int i = 0; i < 9; i++) {
            JsonObject offer = offer();
            offer.addProperty("name", "&".repeat(255));
            share(offer);
        }
        JsonObject page = signals.list("room", after(0));
        var first = page.getAsJsonArray("files");
        assertTrue(page.get("more").getAsBoolean());
        assertEquals(1, first.get(0).getAsJsonObject().get("id").getAsLong());
        var envelope = new SignalMessage(1, "P2P_FILE_REPLY", "1", "epoch", "connection",
                1, "room", null, null, page);
        assertTrue(SignalWire.encode(envelope, 16384).length <= 16384);
        long cursor = first.asList().getLast().getAsJsonObject().get("id").getAsLong();
        JsonObject following = signals.list("room", after(cursor));
        assertFalse(following.get("more").getAsBoolean());
        var remaining = following.getAsJsonArray("files");
        assertEquals(cursor + 1, remaining.get(0).getAsJsonObject().get("id").getAsLong());
        assertEquals(9, remaining.asList().getLast().getAsJsonObject().get("id").getAsLong());
        assertTrue(signals.removePeer("room", "owner-connection"));
        assertTrue(signals.list("room", after(0)).getAsJsonArray("files").isEmpty());
    }

    @Test void rtcOffersAreRoomScopedAndRequireExplicitRelayMode() throws Exception {
        var meta=offer();meta.remove("secret");meta.remove("port");meta.remove("fingerprint");
        long id=signals.publish("room",42,"owner",null,OWNER,NOW,meta).file().id();
        var b=new JsonObject();b.addProperty("fileId",id);b.addProperty("transferId",UUID.randomUUID().toString());
        b.addProperty("sdp","v=0\r\nm=application 9 UDP/DTLS/SCTP webrtc-datachannel\r\n");
        assertThrows(SignalException.class,()->signals.negotiate("other","receiver","person",b,true,NOW,true));
        var relay=b.deepCopy();relay.addProperty("sdp",b.get("sdp").getAsString()+"a=candidate:1 1 UDP 1 1.1.1.1 9 typ relay\r\n");
        assertThrows(SignalException.class,()->signals.negotiate("room","receiver","person",relay,true,NOW,true));
        relay.addProperty("transferId", UUID.randomUUID().toString());
        relay.addProperty("relay", true);
        relay.addProperty("window", 16);
        assertThrows(SignalException.class, () -> signals.negotiate("room","receiver","person",relay,true,NOW,false));
        var forwarded = signals.negotiate("room","receiver","person",relay,true,NOW,true).body();
        assertTrue(forwarded.get("relay").getAsBoolean());
        assertEquals(16, forwarded.get("window").getAsInt());
        assertEquals("owner",signals.negotiate("room","receiver","person",b,true,NOW,true).connection());
        assertThrows(SignalException.class,()->signals.negotiate("room","intruder","person",b,false,NOW,true));
        assertEquals("receiver",signals.negotiate("room","owner","person",b,false,NOW,true).connection());
        assertThrows(SignalException.class,()->signals.negotiate("room","owner","person",b,false,NOW,true));
    }

    @Test void backupRequiresPolicyAndOwnerConsentAndKeepsOneVisibleEntry() throws Exception {
        var meta = offer();
        for (var key : java.util.List.of("secret", "port", "fingerprint")) meta.remove(key);
        var plain = signals.publish("room", 42, "owner", null, OWNER, NOW, meta).file();
        var request = new JsonObject();
        request.addProperty("fileId", plain.id());
        meta.addProperty("shareId", UUID.randomUUID().toString());
        meta.addProperty("backup", true);
        assertThrows(SignalException.class, () -> signals.publish("room", 42, "owner", null, OWNER, NOW, meta));
        try {
            server.admin.FilePolicyFixture.enable(1);
            assertThrows(SignalException.class, () -> signals.backup("room", "receiver", request, false));
            var file = signals.publish("room", 42, "owner", null, OWNER, NOW, meta).file();
            request.addProperty("fileId", file.id());
            assertThrows(SignalException.class, () -> signals.backup("different", "receiver", request, false));
            assertThrows(SignalException.class, () -> signals.backup("room", "receiver", request, true));
            assertThrows(SignalException.class, () -> signals.backup("room", "receiver", request, false));
            var attempt = request.deepCopy();
            attempt.addProperty("transferId", UUID.randomUUID().toString());
            attempt.addProperty("sdp", "v=0\r\nm=application 9 UDP/DTLS/SCTP webrtc-datachannel\r\n");
            signals.negotiate("room", "receiver", "person", attempt, true, NOW, true);
            assertThrows(SignalException.class, () -> signals.backup("room", "other", request, false));
            assertEquals("owner", signals.backup("room", "receiver", request, false).connection());
            assertThrows(SignalException.class, () -> signals.backup("room", "receiver", request, false));
            assertEquals(java.util.List.of(plain), signals.visibleShares("room", java.util.List.of(file)));
        } finally { server.admin.FilePolicyFixture.clear(); }
        assertThrows(SignalException.class, () -> signals.backup("room", "receiver", request, false));
    }

    private PeerFileSignals.Publication share(JsonObject body) throws SignalException {
        return signals.publish("room", 42, "owner-connection", "26.1.2.3", OWNER, NOW, body);
    }

    private static JsonObject after(long id) {
        var result = new JsonObject();
        result.addProperty("afterId", id);
        return result;
    }

    private static JsonObject offer() {
        var result = new JsonObject();
        result.addProperty("shareId", UUID.randomUUID().toString());
        result.addProperty("secret", Base64.getUrlEncoder().withoutPadding().encodeToString(new byte[32]));
        result.addProperty("port", 55001);
        result.addProperty("fingerprint", "a".repeat(64));
        result.addProperty("name", "file.txt");
        result.addProperty("mimeType", "text/plain");
        result.addProperty("sizeBytes", 1024);
        result.addProperty("checksum", "b".repeat(64));
        return result;
    }
}
