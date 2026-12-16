package server.media;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;

class IceServersTest {
    @Test
    void temporaryCredentialsMatchCoturnAndDoNotExposeSecret() throws Exception {
        String secret = "x".repeat(32);
        var reply =
                IceServers.issue(
                        17,
                        1000,
                        "[]",
                        "stun:example.org",
                        "turn:example.org,turns:example.org:5349",
                        secret);
        var servers = reply.getAsJsonArray("iceServers");
        assertEquals(2, servers.size());
        var turn = servers.get(1).getAsJsonObject();
        assertEquals(2, turn.getAsJsonArray("urls").size());
        assertEquals("4600:17", turn.get("username").getAsString());
        assertEquals("YUvEixef8RcZ/0Na1XZtl5F2/L8=", turn.get("credential").getAsString());
        assertFalse(reply.toString().contains(secret));
        assertThrows(
                IllegalStateException.class,
                () -> IceServers.issue(17, 1000, "[]", "", "turn:example.org", ""));
    }

    @Test
    void externalEndpointIsLazyAndCannotSendKeysOverRemoteHttp() {
        var key = "k".repeat(43);
        assertThrows(
                IllegalArgumentException.class,
                () -> new VideoEngineClient(java.net.URI.create("http://192.0.2.1:8766"), key));
        try (var client =
                new VideoEngineClient(
                        java.net.URI.create("https://sfu.example.invalid:8766"), key)) {
            assertEquals(0L, client.processId());
        }
    }
}
