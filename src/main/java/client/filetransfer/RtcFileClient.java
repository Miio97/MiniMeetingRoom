package client.filetransfer;

import com.google.gson.JsonObject;
import common.filetransfer.FileMetadata;
import common.filetransfer.TransferException;
import common.filetransfer.TransferProtocol;
import dev.onvoid.webrtc.*;
import dev.onvoid.webrtc.media.audio.AudioDeviceModule;
import dev.onvoid.webrtc.media.audio.AudioLayer;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.StandardOpenOption;
import java.util.*;
import java.util.concurrent.*;
import static client.filetransfer.FileTransferClient.*;

/** Ordered pull protocol: one 16 KiB chunk per offset, up to 16 outstanding after negotiation. */
public final class RtcFileClient implements AutoCloseable {
    private static final int CHUNK = 16384, WINDOW = 16;
    private final PeerFileClient.Signaling signal;
    private final Map<String, Upload> shared = new ConcurrentHashMap<>();
    private final Map<String, Exchange> active = new HashMap<>();
    private volatile boolean closed;

    public RtcFileClient(PeerFileClient.Signaling signal) { this.signal = signal; }

    public FileMetadata share(Upload file, Cancellation cancel) throws IOException {
        return share(file, cancel, false);
    }

    public FileMetadata share(Upload file, Cancellation cancel, boolean backup) throws IOException {
        cancel.check();
        checkSource(file);
        String id = file.transferId().toString();
        var body = new JsonObject();
        body.addProperty("shareId", id); body.addProperty("name", file.originalName());
        body.addProperty("mimeType", file.mimeType()); body.addProperty("sizeBytes", file.sizeBytes());
        body.addProperty("checksum", file.checksum());
        if (backup) body.addProperty("backup", true);
        synchronized (this) {
            if (closed || shared.size() >= 16 && !shared.containsKey(id)) throw new IOException("P2P_BUSY");
            shared.put(id, file);
        }
        try {
            var response = signal.request("P2P_RTC_SHARE", body);
            var result = TransferProtocol.GSON.fromJson(response.get("file"), FileMetadata.class);
            validateFile(result);
            return result;
        } catch (IOException | RuntimeException failure) {
            shared.remove(id, file);
            throw failure;
        }
    }

    public void withdraw(UUID id) throws IOException {
        shared.remove(id.toString());
        var body = new JsonObject(); body.addProperty("shareId", id.toString());
        signal.request("P2P_RTC_UNSHARE", body);
    }

    private synchronized Exchange begin(String id, String participant) throws IOException {
        if (closed || active.size() >= 4 || active.containsKey(id)) throw new IOException("P2P_BUSY");
        var exchange = new Exchange();
        exchange.participant = participant;
        active.put(id, exchange);
        return exchange;
    }

    public synchronized void retainParticipants(Set<String> members) {
        for (var exchange : active.values())
            if (exchange.participant != null && !members.contains(exchange.participant)) exchange.ended = true;
    }

    private synchronized void finish(String id) { active.remove(id); }

    public void event(String type, JsonObject event) {
        String id = event.get("transferId").getAsString(), participant = event.get("participantId").getAsString();
        if (type.equals("P2P_RTC_ANSWER")) {
            synchronized (this) {
                var ex = active.get(id);
                if (ex != null) {
                    ex.participant = participant;
                    ex.window = window(event);
                    ex.answer.complete(event.get("sdp").getAsString());
                }
            }
            return;
        }
        String shareId = event.get("shareId").getAsString();
        var file = shared.get(shareId);
        if (file == null) return;
        final Exchange ex;
        try { ex = begin(id, participant); } catch (IOException busy) { return; }
        Thread.ofVirtual().name("rtc-file-sender").start(() -> {
            boolean relay = event.has("relay") && event.get("relay").getAsBoolean();
            try (var peer = new Peer(ex, configuration(servers(), relay)); var source = FileChannel.open(file.source(), StandardOpenOption.READ)) {
                checkSource(file);
                peer.remote(RTCSdpType.OFFER, event.get("sdp").getAsString());
                var reply = envelope(id, event.get("fileId").getAsLong(), peer.local(false), relay, window(event));
                signal.request("P2P_RTC_ANSWER", reply);
                var channel = ex.await(ex.channel, null);
                ex.await(ex.open, null);
                long next = -1;
                while (shared.get(shareId) == file && !ex.ended) {
                    byte[] request = ex.next(null, false);
                    long offset = Long.parseLong(new String(request, StandardCharsets.US_ASCII));
                    if (offset < 0 || offset >= file.sizeBytes() || next >= 0 && next != offset) break;
                    int count = (int)Math.min(CHUNK, file.sizeBytes() - offset);
                    var chunk = ByteBuffer.allocateDirect(count);
                    source.position(offset);
                    while (chunk.hasRemaining()) if (source.read(chunk) < 0) throw new IOException("SOURCE_CHANGED");
                    chunk.flip();
                    channel.send(new RTCDataChannelBuffer(chunk, true));
                    next = offset + count;
                }
            } catch (Exception ignored) {
                // The receiver keeps its verified prefix and can reconnect.
            } finally { finish(id); }
        });
    }

    void receive(FileMetadata file, FileChannel output, long offset, Cancellation cancel, Reporter progress)
            throws IOException {
        if (offset == file.sizeBytes()) return;
        var servers = servers();
        for (boolean relay : new boolean[]{false, true}) {
            var config = configuration(servers, relay);
            if (relay && config.iceServers.isEmpty()) break;
            cancel.check();
            progress.status(relay ? "Đang kết nối qua TURN" : "Đang kết nối trực tiếp", offset);
            String id = UUID.randomUUID().toString();
            var ex = begin(id, null);
            try (var peer = new Peer(ex, config)) {
                var channel = peer.connection.createDataChannel("mmr-file-v1", new RTCDataChannelInit());
                peer.attach(channel);
                signal.request("P2P_RTC_OFFER", envelope(id, file.id(), peer.local(true), relay, WINDOW));
                peer.remote(RTCSdpType.ANSWER, ex.await(ex.answer, cancel));
                ex.await(ex.open, cancel);
                progress.status(relay ? "Đang tải qua TURN" : "Đang tải trực tiếp", offset);
                output.position(offset);
                long requested = offset;
                while (offset < file.sizeBytes()) {
                    cancel.check();
                    while (requested < file.sizeBytes() && requested - offset < (long) ex.window * CHUNK) {
                        channel.send(new RTCDataChannelBuffer(ByteBuffer.wrap(Long.toString(requested)
                                .getBytes(StandardCharsets.US_ASCII)), false));
                        requested += CHUNK;
                    }
                    byte[] data = ex.next(cancel, true);
                    if (data.length != Math.min(CHUNK, file.sizeBytes() - offset))
                        throw new TransferException("INVALID_CHUNK", "Kích thước gói tệp không hợp lệ.");
                    var bytes = ByteBuffer.wrap(data);
                    try {
                        while (bytes.hasRemaining()) output.write(bytes);
                    } catch (IOException failure) {
                        throw new TransferException("DISK_WRITE", "Không ghi được tệp trên thiết bị.");
                    }
                    offset += data.length;
                    progress.report(offset, offset == file.sizeBytes());
                }
                return;
            } catch (TransferException failure) {
                throw failure;
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new IOException(interrupted);
            } catch (Exception connectionFailed) {
                cancel.check();
                if (closed) throw new IOException("ROOM_LEFT");
            } finally { finish(id); }
        }
        throw new TransferException("P2P_UNAVAILABLE", "Không kết nối được với người gửi.");
    }

    private JsonObject servers() {
        try { return signal.request("ICE_CONFIG", new JsonObject()); }
        catch (IOException unavailable) { return new JsonObject(); }
    }

    static RTCConfiguration configuration(JsonObject data, boolean relay) {
        var config = new RTCConfiguration();
        if (relay) config.iceTransportPolicy = RTCIceTransportPolicy.RELAY;
        if (data.has("iceServers")) for (var value : data.getAsJsonArray("iceServers")) {
            var item = value.getAsJsonObject();
            var server = new RTCIceServer();
            var urls = item.get("urls");
            var all = urls.isJsonArray() ? urls.getAsJsonArray().asList() : List.of(urls);
            for (var url : all) {
                String address = url.getAsString();
                if (address.matches(relay ? "turns?:[^\\s@]+" : "stuns?:[^\\s@]+")) server.urls.add(address);
            }
            if (server.urls.isEmpty()) continue;
            if (relay) {
                if (!item.has("username") || !item.has("credential")) continue;
                server.username = item.get("username").getAsString();
                server.password = item.get("credential").getAsString();
            }
            config.iceServers.add(server);
        }
        var stun = System.getProperty("meeting.files.stun", "");
        if (!relay && stun.matches("stuns?:[^\\s]+")) {
            var server = new RTCIceServer();
            server.urls.add(stun);
            config.iceServers.add(server);
        }
        return config;
    }

    private static int window(JsonObject body) {
        return body.has("window") && body.get("window").getAsInt() == WINDOW ? WINDOW : 1;
    }

    private static JsonObject envelope(String id, long file, String sdp, boolean relay, int window) {
        var body = new JsonObject();
        body.addProperty("transferId", id); body.addProperty("fileId", file); body.addProperty("sdp", sdp);
        if (relay) body.addProperty("relay", true);
        if (window == WINDOW) body.addProperty("window", WINDOW);
        return body;
    }

    @Override public synchronized void close() {
        closed = true;
        shared.clear();
        active.values().forEach(ex -> ex.ended = true);
    }

    private record Packet(boolean binary, byte[] bytes) {}
    private static final class Exchange {
        volatile boolean ended;
        volatile int window = 1;
        final long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(8);
        volatile String participant;
        final CompletableFuture<String> answer = new CompletableFuture<>();
        final CompletableFuture<RTCDataChannel> channel = new CompletableFuture<>();
        final CompletableFuture<Boolean> open = new CompletableFuture<>();
        final BlockingQueue<Packet> messages = new ArrayBlockingQueue<>(WINDOW);

        <T> T await(CompletableFuture<T> future, Cancellation cancel) throws Exception {
            while (!ended && System.nanoTime() < deadline) {
                if (cancel != null) cancel.check();
                try { return future.get(200, TimeUnit.MILLISECONDS); } catch (TimeoutException waiting) {}
            }
            throw new IOException("P2P_UNAVAILABLE");
        }

        byte[] next(Cancellation cancel, boolean binary) throws Exception {
            long start = System.nanoTime();
            while (!ended && System.nanoTime() - start < TimeUnit.SECONDS.toNanos(30)) {
                if (cancel != null) cancel.check();
                var packet = messages.poll(200, TimeUnit.MILLISECONDS);
                if (packet == null) continue;
                if (packet.binary() != binary) throw new IOException("INVALID_CHUNK");
                return packet.bytes();
            }
            throw new IOException("P2P_UNAVAILABLE");
        }
    }

    private static final class Peer implements PeerConnectionObserver, AutoCloseable {
        final Exchange ex;
        final AudioDeviceModule audio = new AudioDeviceModule(AudioLayer.kDummyAudio);
        final PeerConnectionFactory factory = new PeerConnectionFactory(audio);
        final RTCPeerConnection connection;
        final CompletableFuture<Boolean> ice = new CompletableFuture<>();
        volatile RTCDataChannel data;
        Peer(Exchange ex, RTCConfiguration config) {
            this.ex = ex;
            connection = factory.createPeerConnection(config, this);
        }
        @Override public void onIceCandidate(RTCIceCandidate candidate) {}
        @Override public void onIceGatheringChange(RTCIceGatheringState state) {
            if (state == RTCIceGatheringState.COMPLETE) ice.complete(true);
        }
        @Override public void onDataChannel(RTCDataChannel channel) { attach(channel); }
        void attach(RTCDataChannel channel) {
            if (data != null || !"mmr-file-v1".equals(channel.getLabel())) { ex.ended = true; return; }
            data = channel;
            channel.registerObserver(new RTCDataChannelObserver() {
                public void onBufferedAmountChange(long previous) {}
                public void onStateChange() {
                    switch (channel.getState()) {
                        case OPEN -> ex.open.complete(true);
                        case CLOSED, CLOSING -> ex.ended = true;
                        default -> {}
                    }
                }
                public void onMessage(RTCDataChannelBuffer buffer) {
                    if (buffer.data.remaining() > (buffer.binary ? CHUNK : 16)) { ex.ended = true; return; }
                    byte[] copy = new byte[buffer.data.remaining()]; buffer.data.get(copy);
                    if (!ex.messages.offer(new Packet(buffer.binary, copy))) ex.ended = true;
                }
            });
            if (channel.getState() == RTCDataChannelState.OPEN) ex.open.complete(true);
            ex.channel.complete(channel);
        }
        String local(boolean offer) throws Exception {
            var result = new CompletableFuture<RTCSessionDescription>();
            var cb = new CreateSessionDescriptionObserver() {
                public void onSuccess(RTCSessionDescription sdp) { result.complete(sdp); }
                public void onFailure(String reason) { result.completeExceptionally(new IOException(reason)); }
            };
            if (offer) connection.createOffer(new RTCOfferOptions(), cb);
            else connection.createAnswer(new RTCAnswerOptions(), cb);
            set(ex.await(result, null), false);
            try { ice.get(3000, TimeUnit.MILLISECONDS); }
            catch (TimeoutException slowNetwork) {
                if (!connection.getLocalDescription().sdp.contains("a=candidate:")) ex.await(ice, null);
            }
            return connection.getLocalDescription().sdp;
        }
        void remote(RTCSdpType type, String sdp) throws Exception {
            set(new RTCSessionDescription(type, sdp), true);
        }
        void set(RTCSessionDescription sdp, boolean remote) throws Exception {
            var done = new CompletableFuture<Boolean>();
            var cb = new SetSessionDescriptionObserver() {
                public void onSuccess() { done.complete(true); }
                public void onFailure(String reason) { done.completeExceptionally(new IOException(reason)); }
            };
            if (remote) connection.setRemoteDescription(sdp, cb); else connection.setLocalDescription(sdp, cb);
            ex.await(done, null);
        }
        public void close() {
            ex.ended = true;
            if (data != null) { data.unregisterObserver(); data.close(); data.dispose(); }
            connection.close(); factory.dispose(); audio.dispose();
        }
    }
}
