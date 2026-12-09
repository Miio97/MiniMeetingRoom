package client.filetransfer;

import com.google.gson.JsonObject;
import common.filetransfer.FileMetadata;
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

/** Ordered pull protocol: one decimal byte offset, one binary chunk, at most 16 KiB in flight. */
public final class RtcFileClient implements AutoCloseable {
    private static final int CHUNK = 16384;
    private final PeerFileClient.Signaling signal;
    private final Map<String, Upload> shared = new ConcurrentHashMap<>();
    private final Map<String, Exchange> active = new HashMap<>();
    private volatile boolean closed;

    public RtcFileClient(PeerFileClient.Signaling signal) { this.signal = signal; }

    public FileMetadata share(Upload file, Cancellation cancel) throws IOException {
        cancel.check();
        checkSource(file);
        String id = file.transferId().toString();
        var body = new JsonObject();
        body.addProperty("shareId", id); body.addProperty("name", file.originalName());
        body.addProperty("mimeType", file.mimeType()); body.addProperty("sizeBytes", file.sizeBytes());
        body.addProperty("checksum", file.checksum());
        synchronized (this) {
            if (closed || shared.size() >= 16 && !shared.containsKey(id)) throw new IOException("P2P_BUSY");
            shared.put(id, file);
        }
        var response = signal.request("P2P_RTC_SHARE", body);
        var result = TransferProtocol.GSON.fromJson(response.get("file"), FileMetadata.class);
        validateFile(result);
        return result;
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
            try (var peer = new Peer(ex); var source = FileChannel.open(file.source(), StandardOpenOption.READ)) {
                checkSource(file);
                peer.remote(RTCSdpType.OFFER, event.get("sdp").getAsString());
                var reply = envelope(id, event.get("fileId").getAsLong(), peer.local(false));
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
        String id = UUID.randomUUID().toString();
        var ex = begin(id, null);
        try (var peer = new Peer(ex)) {
            var channel = peer.connection.createDataChannel("mmr-file-v1", new RTCDataChannelInit());
            peer.attach(channel);
            signal.request("P2P_RTC_OFFER", envelope(id, file.id(), peer.local(true)));
            peer.remote(RTCSdpType.ANSWER, ex.await(ex.answer, cancel));
            ex.await(ex.open, cancel);
            output.position(offset);
            while (offset < file.sizeBytes()) {
                cancel.check();
                channel.send(new RTCDataChannelBuffer(ByteBuffer.wrap(Long.toString(offset)
                        .getBytes(StandardCharsets.US_ASCII)), false));
                byte[] data = ex.next(cancel, true);
                if (data.length != Math.min(CHUNK, file.sizeBytes() - offset)) throw new IOException("INVALID_CHUNK");
                var bytes = ByteBuffer.wrap(data);
                while (bytes.hasRemaining()) output.write(bytes);
                offset += data.length;
                progress.report(offset, offset == file.sizeBytes());
            }
        } catch (Exception e) { throw new IOException("Không thể tải trực tiếp. Kiểm tra kết nối với người gửi rồi thử lại.", e); }
        finally { finish(id); }
    }

    private static JsonObject envelope(String id, long file, String sdp) {
        var body = new JsonObject();
        body.addProperty("transferId", id); body.addProperty("fileId", file); body.addProperty("sdp", sdp);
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
        volatile String participant;
        final CompletableFuture<String> answer = new CompletableFuture<>();
        final CompletableFuture<RTCDataChannel> channel = new CompletableFuture<>();
        final CompletableFuture<Boolean> open = new CompletableFuture<>();
        final BlockingQueue<Packet> messages = new ArrayBlockingQueue<>(2);

        <T> T await(CompletableFuture<T> future, Cancellation cancel) throws Exception {
            long start = System.nanoTime();
            while (!ended && System.nanoTime() - start < TimeUnit.SECONDS.toNanos(25)) {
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
        Peer(Exchange ex) {
            this.ex = ex;
            var config = new RTCConfiguration();
            var stun = System.getProperty("meeting.files.stun", "");
            if (stun.matches("stuns?:[^\\s]+")) {
                var server = new RTCIceServer(); server.urls.add(stun); config.iceServers.add(server);
            }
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
            ex.await(ice, null);
            return connection.getLocalDescription().sdp;
        }
        void remote(RTCSdpType type, String sdp) throws Exception {
            if (sdp.contains(" typ relay")) throw new IOException("RELAY_DISABLED");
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
