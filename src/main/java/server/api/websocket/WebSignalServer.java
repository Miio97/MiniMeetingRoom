package server.api.websocket;

import common.signaling.SignalMessage;
import common.signaling.SignalWire;
import org.java_websocket.WebSocket;
import org.java_websocket.drafts.Draft_6455;
import org.java_websocket.exceptions.InvalidDataException;
import org.java_websocket.handshake.ClientHandshake;
import org.java_websocket.handshake.ServerHandshakeBuilder;
import org.java_websocket.server.DefaultSSLWebSocketServerFactory;
import org.java_websocket.server.WebSocketServer;
import server.api.middleware.ClientAddress;
import server.api.middleware.WebOrigins;
import server.signalingapi.SignalingServer;

import javax.net.ssl.SSLContext;
import java.io.*;
import java.net.InetSocketAddress;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;

/** JSON text over WSS, using the exact TCP signaling validator and connection owner. */
public final class WebSignalServer extends WebSocketServer implements AutoCloseable {
    private final SignalingServer signaling;
    private final WebOrigins origins;
    private final ClientAddress clients = ClientAddress.configured();
    private final int maximum;
    private final ConcurrentHashMap<WebSocket, Peer> peers = new ConcurrentHashMap<>();
    private final CompletableFuture<Void> ready = new CompletableFuture<>();

    public WebSignalServer(SSLContext tls, InetSocketAddress address, SignalingServer signaling,
            WebOrigins origins, int maximum) {
        super(address, 2, List.of(new Draft_6455(List.of(),
                List.of(new org.java_websocket.protocols.Protocol("")), maximum)));
        this.signaling = signaling;
        this.origins = origins;
        this.maximum = maximum;
        setWebSocketFactory(new DefaultSSLWebSocketServerFactory(tls));
        setReuseAddr(true);
        setConnectionLostTimeout(30);
    }

    @Override public ServerHandshakeBuilder onWebsocketHandshakeReceivedAsServer(
            WebSocket socket, org.java_websocket.drafts.Draft draft, ClientHandshake request)
            throws InvalidDataException {
        if (!"/signaling".equals(request.getResourceDescriptor())
                || !origins.permits(request.getFieldValue("Origin")))
            throw new InvalidDataException(1008, "ORIGIN_OR_PATH_DENIED");
        return super.onWebsocketHandshakeReceivedAsServer(socket, draft, request);
    }

    @Override public void onOpen(WebSocket socket, ClientHandshake request) {
        Peer peer = new Peer(socket, clients.resolve(socket.getRemoteSocketAddress().getAddress(),
                request.getFieldValue("X-Forwarded-For")));
        peers.put(socket, peer);
        try { peer.connection = signaling.attach(peer); }
        catch (IOException rejected) { peer.close(); peers.remove(socket); }
    }
    @Override public void onMessage(WebSocket socket, String text) {
        Peer peer = peers.get(socket);
        if (peer == null) { socket.close(1008, "CONNECTION_CLOSED"); return; }
        byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
        if (bytes.length > maximum || !peer.inbound.offer(bytes)) peer.close();
    }
    @Override public void onMessage(WebSocket socket, ByteBuffer bytes) {
        socket.close(1003, "TEXT_REQUIRED");
    }
    @Override public void onClose(WebSocket socket, int code, String reason, boolean remote) {
        Peer peer = peers.remove(socket);
        if (peer != null) {
            peer.close();
            if (peer.connection != null) peer.connection.terminate("MAT_KET_NOI");
        }
    }
    @Override public void onError(WebSocket socket, Exception failure) {
        if (socket == null) ready.completeExceptionally(new IOException("WEB_SIGNAL_BIND_FAILED"));
        else socket.close(1011, "TRANSPORT_ERROR");
    }
    @Override public void onStart() { ready.complete(null); }
    public void startAndAwait() throws Exception { start(); ready.get(10, TimeUnit.SECONDS); }
    @Override public void close() {
        peers.values().forEach(Peer::close);
        try { stop(2000); }
        catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); }
    }

    private static final class Peer implements SignalingServer.Transport {
        final WebSocket socket;
        final String address;
        final ArrayBlockingQueue<byte[]> inbound = new ArrayBlockingQueue<>(16);
        final AtomicBoolean closed = new AtomicBoolean();
        volatile SignalingServer.Connection connection;
        Peer(WebSocket socket, String address) { this.socket = socket; this.address = address; }
        public SignalMessage read(int maximum) throws IOException {
            try {
                byte[] bytes = inbound.poll(20, TimeUnit.SECONDS);
                if (bytes == null || closed.get()) throw new IOException("SIGNAL_TIMEOUT");
                // Keep strict JSON, type, length and depth validation in SignalWire.
                byte[] frame = new byte[bytes.length + 4];
                ByteBuffer.wrap(frame).putInt(bytes.length).put(bytes);
                return SignalWire.read(new DataInputStream(new ByteArrayInputStream(frame)), maximum);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new IOException("INTERRUPTED");
            }
        }
        public void write(byte[] encoded) throws IOException {
            if (closed.get() || !socket.isOpen()
                    || socket instanceof org.java_websocket.WebSocketImpl peer && peer.outQueue.size() > 8)
                throw new IOException("OUTPUT_BACKPRESSURE");
            socket.send(new String(encoded, StandardCharsets.UTF_8));
        }
        public String remoteAddress() { return address; }
        public void close() {
            if (closed.compareAndSet(false, true)) {
                inbound.clear(); inbound.offer(new byte[0]); socket.close(1000);
            }
        }
    }
}
