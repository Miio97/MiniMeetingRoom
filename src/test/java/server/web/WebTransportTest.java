package server.web;

import server.api.middleware.WebOrigins;
import server.api.websocket.WebSignalServer;

import com.google.gson.*;
import common.signaling.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import server.signalingapi.SignalingServer;

import javax.net.ssl.SSLSocket;
import java.io.*;
import java.net.*;
import java.net.http.*;
import java.nio.file.Path;
import java.time.Duration;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.*;

class WebTransportTest {
    @TempDir Path directory;
    private static final Gson JSON = new Gson();

    @Test void tcpAndWssShareAuthenticationEventsAndRevocation() throws Exception {
        var valid = new AtomicBoolean(true);
        var reads = new java.util.concurrent.atomic.AtomicInteger();
        var tls = WebTestSupport.serverTls(directory);
        var clientTls = WebTestSupport.clientTls();
        SignalingServer.Handler handler = new SignalingServer.Handler() {
            public SignalMessage handle(SignalingServer.Connection connection, SignalMessage request) {
                return connection.message("TEST_REPLY", request.requestId(), request.roomId(), null, request.body());
            }
            public void disconnected(SignalingServer.Connection connection, String reason) {}
        };
        try (var signaling = new SignalingServer(tls, new InetSocketAddress("127.0.0.1", 0),
                WebTestSupport.validator(valid, reads), handler, "test-epoch", SignalingServer.Options.defaults());
             var wss = new WebSignalServer(tls, new InetSocketAddress("127.0.0.1", 0), signaling,
                     new WebOrigins("https://meeting.test"), SignalWire.DEFAULT_MAX_BYTES);
             var client = HttpClient.newBuilder().sslContext(clientTls).connectTimeout(Duration.ofSeconds(5)).build()) {
            signaling.start(); wss.startAndAwait();
            var listener = new Messages();
            WebSocket socket = client.newWebSocketBuilder().header("Origin", "https://meeting.test")
                    .buildAsync(URI.create("wss://localhost:" + wss.getPort() + "/signaling"), listener).get(8, TimeUnit.SECONDS);
            SignalMessage welcome = listener.next();
            assertEquals("SERVER_WELCOME", welcome.type());
            var empty = new JsonObject();
            send(socket, welcome, "GET_ROOM", "unauthenticated", empty);
            assertEquals("AUTH_REQUIRED", listener.next().body().get("code").getAsString());
            var credentials = new JsonObject(); credentials.addProperty("token", WebTestSupport.TOKEN);
            send(socket, welcome, "AUTHENTICATE", "auth", credentials);
            assertEquals("AUTHENTICATED", listener.next().type());
            int authenticatedReads = reads.get();
            assertTrue(authenticatedReads > 0);
            for (int i = 0; i < 6; i++) {
                send(socket, welcome, "VIDEO_STATE", "media-" + i, empty);
                assertEquals("TEST_REPLY", listener.next().type());
            }
            assertEquals(authenticatedReads, reads.get(), "media reuses the verified live session");
            send(socket, welcome, "GET_ROOM", "read", empty);
            assertEquals("TEST_REPLY", listener.next().type());
            signaling.event(welcome.connectionId(), "ROOM_STATE", "shared-room", 2L, empty);
            assertEquals("ROOM_STATE", listener.next().type());

            try (SSLSocket tcp = (SSLSocket) clientTls.getSocketFactory().createSocket("localhost", signaling.port())) {
                tcp.setSoTimeout(5000); tcp.startHandshake();
                var input = new DataInputStream(tcp.getInputStream());
                var output = new DataOutputStream(tcp.getOutputStream());
                var tcpWelcome = SignalWire.read(input, SignalWire.DEFAULT_MAX_BYTES);
                SignalWire.write(output, request(tcpWelcome, "AUTHENTICATE", "auth-tcp", credentials), SignalWire.DEFAULT_MAX_BYTES);
                assertEquals("AUTHENTICATED", SignalWire.read(input, SignalWire.DEFAULT_MAX_BYTES).type());
                signaling.event(tcpWelcome.connectionId(), "ROOM_STATE", "shared-room", 2L, empty);
                assertEquals("ROOM_STATE", SignalWire.read(input, SignalWire.DEFAULT_MAX_BYTES).type());
                // One revocation method closes both transport kinds.
                signaling.revokeSession(server.auth.AuthService.tokenHash(WebTestSupport.TOKEN));
                assertTrue(listener.closed.await(5, TimeUnit.SECONDS));
                assertThrows(IOException.class, () -> SignalWire.read(input, SignalWire.DEFAULT_MAX_BYTES));
            } finally { socket.abort(); }

            assertThrows(ExecutionException.class, () -> client.newWebSocketBuilder().header("Origin", "https://evil.test")
                    .buildAsync(URI.create("wss://localhost:" + wss.getPort() + "/signaling"), new Messages()).get(5, TimeUnit.SECONDS));
            assertThrows(ExecutionException.class, () -> client.newWebSocketBuilder().header("Origin", "https://meeting.test")
                    .buildAsync(URI.create("wss://localhost:" + wss.getPort() + "/signaling?token=forbidden"), new Messages()).get(5, TimeUnit.SECONDS));
        }
    }
    private static void send(WebSocket socket, SignalMessage welcome, String type, String id, JsonObject body) {
        socket.sendText(JSON.toJson(request(welcome, type, id, body)), true).join();
    }
    private static SignalMessage request(SignalMessage welcome, String type, String id, JsonObject body) {
        return new SignalMessage(1, type, id, welcome.serverEpoch(), welcome.connectionId(),
                welcome.generation(), null, null, null, body);
    }
    static final class Messages implements WebSocket.Listener {
        final BlockingQueue<String> messages = new LinkedBlockingQueue<>();
        final CountDownLatch closed = new CountDownLatch(1);
        final StringBuilder partial = new StringBuilder();
        public void onOpen(WebSocket socket) { socket.request(1); }
        public CompletionStage<?> onText(WebSocket socket, CharSequence data, boolean last) {
            partial.append(data);
            if (last) { messages.offer(partial.toString()); partial.setLength(0); }
            socket.request(1); return null;
        }
        public CompletionStage<?> onClose(WebSocket socket, int status, String reason) { closed.countDown(); return null; }
        public void onError(WebSocket socket, Throwable failure) { closed.countDown(); }
        SignalMessage next() throws Exception {
            String value = messages.poll(5, TimeUnit.SECONDS);
            assertNotNull(value, "No signaling frame received");
            return JSON.fromJson(value, SignalMessage.class);
        }
    }
}
