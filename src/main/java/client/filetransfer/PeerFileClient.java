package client.filetransfer;

import com.google.gson.JsonObject;
import client.filetransfer.FileTransferClient.Cancellation;
import client.filetransfer.FileTransferClient.Progress;
import client.filetransfer.FileTransferClient.ProgressListener;
import client.filetransfer.FileTransferClient.Reporter;
import client.filetransfer.FileTransferClient.Upload;
import common.filetransfer.FileMetadata;
import common.filetransfer.PeerFileTicket;
import common.filetransfer.TransferException;
import common.filetransfer.TransferProtocol;

import java.io.*;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.*;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;

import javax.net.ssl.SSLServerSocket;
import javax.net.ssl.SSLSocket;

/** One room's file shares. Signaling carries metadata and tickets, TLS peers carry the bytes. */
public final class PeerFileClient implements AutoCloseable {
    @FunctionalInterface
    public interface Signaling {
        JsonObject request(String type, JsonObject body) throws IOException;
    }

    private static final int BUFFER_BYTES = 65536;
    private static final int MAX_SERVING = 4;
    private static final int MAX_LOCAL_SHARES = 16;
    private static final int MAX_ROOM_SHARES = 256;
    private static final int CONNECT_TIMEOUT = 5000;
    private static final int TRANSFER_TIMEOUT = 30000;
    private static final SecureRandom RANDOM = new SecureRandom();

    private final Supplier<InetAddress> localAddress;
    private final Signaling signaling;
    public final RtcFileClient rtc;
    private final FileTransferClient localFiles = new FileTransferClient();
    private final Map<UUID, Offer> offers = new ConcurrentHashMap<>();
    private final Set<SSLSocket> serving = new HashSet<>();
    private final Set<Cancellation> downloads = new HashSet<>();
    private SSLServerSocket listener;
    private PeerTls tls;
    private boolean closed;
    private record Catalog(long version, java.util.Map<String, com.google.gson.JsonObject> entries) {}
    private volatile Catalog catalog;
    private long catalogChanges;
    public synchronized void fileDelta(com.google.gson.JsonObject delta) {
        catalogChanges++;
        if (catalog == null) return;
        long version = delta.get("version").getAsLong();
        if (version <= catalog.version()) return;
        if (delta.get("baseVersion").getAsLong() != catalog.version()) { catalog = null; return; }
        var entries = new java.util.LinkedHashMap<>(catalog.entries());
        for (var key : delta.getAsJsonArray("removed")) entries.remove(key.getAsString());
        for (var value : delta.getAsJsonArray("added")) {
            var file = value.getAsJsonObject();
            entries.put(file.get("transport").getAsString() + ":" + file.get("id").getAsLong(), file);
        }
        catalog = new Catalog(version, java.util.Map.copyOf(entries));
    }
    public synchronized void invalidateFiles() { catalog = null; catalogChanges++; }

    private Catalog readCatalog(Cancellation cancellation) throws IOException {
        for (int attempt = 0; attempt < 3; attempt++) {
            long changes;
            synchronized (this) { if (catalog != null) return catalog; changes = catalogChanges; }
            var entries = new java.util.LinkedHashMap<String, com.google.gson.JsonObject>();
            int offset = 0;
            long version = -1;
            try {
                while (true) {
                    cancellation.check();
                    var body = new JsonObject();
                    body.addProperty("offset", offset);
                    if (version >= 0) body.addProperty("version", version);
                    var page = signaling.request("FILES_WATCH", body);
                    version = page.get("version").getAsLong();
                    for (var value : page.getAsJsonArray("files")) {
                        var file = value.getAsJsonObject();
                        entries.put(file.get("transport").getAsString() + ":" + file.get("id").getAsLong(), file);
                    }
                    if (!page.get("more").getAsBoolean()) break;
                    int next = page.get("next").getAsInt();
                    if (next <= offset) throw invalidSignal();
                    offset = next;
                }
            } catch (common.signaling.SignalException failure) {
                if ("FILE_VERSION_GAP".equals(failure.code())) continue;
                throw failure;
            }
            synchronized (this) {
                if (changes == catalogChanges) return catalog = new Catalog(version, java.util.Map.copyOf(entries));
            }
        }
        throw new common.signaling.SignalException("FILE_VERSION_GAP");
    }

    private final Map<UUID, Upload> backupFiles = new ConcurrentHashMap<>();
    private final Set<UUID> uploading = ConcurrentHashMap.newKeySet();
    private final Set<Long> failedBackups = ConcurrentHashMap.newKeySet();
    private String serverToken;
    private long serverRoom;

    /** Enabled only when the server advertises a shared browser/desktop file transport. */
    public synchronized void useServerFiles(String token, long roomId) {
        if (listener != null || !offers.isEmpty()) throw new IllegalStateException("FILES_ALREADY_STARTED");
        serverToken = Objects.requireNonNull(token);
        serverRoom = roomId;
    }

    public PeerFileClient(Supplier<InetAddress> localAddress, Signaling signaling) {
        rtc = new RtcFileClient(signaling);
        this.localAddress = Objects.requireNonNull(localAddress);
        this.signaling = Objects.requireNonNull(signaling);
    }

    public Upload prepareUpload(long roomId, Path source, UUID shareId, Cancellation cancellation,
            ProgressListener progress) throws IOException {
        return localFiles.prepareUpload(roomId, source, shareId, cancellation, progress);
    }

    public FileMetadata shareRtc(Upload upload, Cancellation cancel, boolean backup) throws IOException {
        if (backup) backupFiles.put(upload.transferId(), upload);
        try { return rtc.share(upload, cancel, backup); }
        catch (IOException | RuntimeException failure) {
            backupFiles.remove(upload.transferId());
            throw failure;
        }
    }

    public void withdrawRtc(UUID id) throws IOException {
        backupFiles.remove(id);
        rtc.withdraw(id);
    }

    public synchronized void backupEvent(String type, JsonObject body) {
        long fileId = body.get("fileId").getAsLong();
        if ("P2P_RTC_BACKUP_FAILED".equals(type)) {
            failedBackups.add(fileId);
            return;
        }
        var id = UUID.fromString(body.get("shareId").getAsString());
        var upload = backupFiles.get(id);
        if (closed || serverToken == null || upload == null || !uploading.add(id)) return;
        var cancel = new Cancellation();
        downloads.add(cancel);
        Thread.ofVirtual().name("file-backup").start(() -> {
            try (cancel) {
                localFiles.upload(serverToken, upload, cancel, null);
                backupFiles.remove(id);
            } catch (IOException failure) {
                var error = new JsonObject();
                error.addProperty("fileId", fileId);
                try { signaling.request("P2P_RTC_BACKUP_FAILED", error); }
                catch (IOException ignored) {}
            } finally {
                uploading.remove(id);
                synchronized (PeerFileClient.this) { downloads.remove(cancel); }
            }
        });
    }

    private FileMetadata awaitBackup(FileMetadata file, Cancellation cancel, ProgressListener progress)
            throws IOException {
        var request = new JsonObject();
        request.addProperty("fileId", file.id());
        failedBackups.remove(file.id());
        try { signaling.request("P2P_RTC_BACKUP", request); }
        catch (IOException unavailable) { throw backupUnavailable(); }
        if (progress != null) progress.onProgress(new Progress(
                "Đang chờ bản lưu tạm", 0, file.sizeBytes(), 0));
        long limit = System.nanoTime() + java.util.concurrent.TimeUnit.MINUTES.toNanos(30);
        while (System.nanoTime() < limit && !failedBackups.contains(file.id())) {
            cancel.check();
            for (var copy : listFiles(0, cancel)) {
                if (copy.roomId() == file.roomId() && copy.userId() == file.userId()
                        && copy.originalName().equals(file.originalName()) && copy.sizeBytes() == file.sizeBytes()
                        && file.checksum().equals(copy.checksum())) return copy;
            }
            if (listFiles(0, cancel, true).stream().noneMatch(entry -> entry.id() == file.id())) break;
            try { Thread.sleep(500); }
            catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new IOException(interrupted);
            }
        }
        throw backupUnavailable();
    }

    private static TransferException backupUnavailable() {
        return new TransferException("P2P_UNAVAILABLE", "Không kết nối được với người gửi và chưa có bản lưu tạm.");
    }

    public FileMetadata uploadOwned(Upload upload, Cancellation cancellation, ProgressListener progress)
            throws IOException {
        if (serverToken != null) {
            try { return localFiles.upload(serverToken, upload, cancellation, progress); }
            finally { deleteOwned(upload.source()); }
        }
        try {
            return share(upload, cancellation, progress, true);
        } catch (IOException | RuntimeException failure) {
            try {
                cancelUpload(upload.transferId());
            } catch (IOException | RuntimeException cleanup) {
                failure.addSuppressed(cleanup);
            }
            deleteOwned(upload.source());
            throw failure;
        }
    }

    private FileMetadata share(Upload upload, Cancellation cancellation, ProgressListener progress,
            boolean owned) throws IOException {
        cancellation.check();
        FileTransferClient.checkSource(upload);
        JsonObject body = new JsonObject();
        synchronized (this) {
            ensureOpen();
            Offer offer = offers.get(upload.transferId());
            if (offer == null) {
                if (offers.size() >= MAX_LOCAL_SHARES)
                    throw new TransferException("SHARE_LIMIT", "Bạn đã chia sẻ quá nhiều tệp trong phòng.");
                listen();
                cancellation.check();
                offer = new Offer(upload, owned);
                offers.put(upload.transferId(), offer);
            } else if (!offer.upload.equals(upload) || offer.owned != owned) {
                throw new TransferException("SHARE_CONFLICT", "Mã chia sẻ đã được dùng cho tệp khác.");
            }
            body.addProperty("shareId", upload.transferId().toString());
            body.addProperty("secret", Base64.getUrlEncoder().withoutPadding().encodeToString(offer.secret));
            body.addProperty("port", listener.getLocalPort());
            body.addProperty("fingerprint", tls.fingerprint());
        }
        body.addProperty("name", upload.originalName());
        body.addProperty("mimeType", upload.mimeType());
        body.addProperty("sizeBytes", upload.sizeBytes());
        body.addProperty("checksum", upload.checksum());
        if (progress != null)
            progress.onProgress(new Progress("Đang thông báo tệp cho phòng", 0, upload.sizeBytes(), 0));

        FileMetadata file;
        cancellation.check();
        JsonObject response = signaling.request("P2P_FILE_SHARE", body);
        try {
            file = TransferProtocol.GSON.fromJson(response.get("file"), FileMetadata.class);
        } catch (RuntimeException invalid) {
            throw invalidSignal();
        }
        FileTransferClient.validateFile(file);
        if (file.roomId() != upload.roomId()
                || file.sizeBytes() != upload.sizeBytes()
                || !upload.checksum().equals(file.checksum())) throw invalidSignal();
        cancellation.check();
        if (progress != null)
            progress.onProgress(new Progress("Đã chia sẻ trực tiếp", upload.sizeBytes(), upload.sizeBytes(), 0));
        return file;
    }

    public List<FileMetadata> listFiles(long afterId, Cancellation cancellation) throws IOException {
        return listFiles(afterId, cancellation, false);
    }

    public List<FileMetadata> listFiles(long afterId, Cancellation cancellation, boolean dataChannel) throws IOException {
        String kind = dataChannel ? "rtc" : serverToken == null ? "tls" : "server";
        var result = new ArrayList<FileMetadata>();
        for (var entry : readCatalog(cancellation).entries().values()) {
            if (!kind.equals(entry.get("transport").getAsString())) continue;
            var file = TransferProtocol.GSON.fromJson(entry, FileMetadata.class);
            FileTransferClient.validateFile(file);
            if (file.id() > afterId) result.add(file);
        }
        result.sort(java.util.Comparator.comparingLong(FileMetadata::id));
        return List.copyOf(result);
    }

    public Path download(FileMetadata file, Path destination, Cancellation cancellation,
            ProgressListener progress) throws IOException {
        return download(file, destination, cancellation, progress, false);
    }

    public Path download(FileMetadata file, Path destination, Cancellation cancellation, ProgressListener progress,
            boolean dataChannel) throws IOException {
        if (!dataChannel && serverToken != null) return localFiles.download(serverToken, file, destination, cancellation, progress);
        FileTransferClient.validateFile(file);
        cancellation.check();
        Path target = destination.toAbsolutePath().normalize();
        Path part = FileTransferClient.partialPath(file, target);
        if (!Files.isDirectory(target.getParent()) || Files.isSymbolicLink(target))
            throw new TransferException("INVALID_PATH", "Nơi lưu tệp không hợp lệ.");

        synchronized (this) {
            ensureOpen();
            downloads.add(cancellation);
        }
        try {
            try (FileChannel output = FileChannel.open(part, StandardOpenOption.CREATE,
                            StandardOpenOption.READ, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS);
                    var locked = output.tryLock()) {
                if (locked == null) throw busyDownload();
                long offset = output.size();
                if (offset > file.sizeBytes()) {
                    output.truncate(0);
                    offset = 0;
                }
                var reporter = new Reporter(progress, "Đang tải trực tiếp", file.sizeBytes(), offset);
                if (dataChannel) rtc.receive(file, output, offset, cancellation, reporter);
                else receive(endpoint(file.id()), output, offset, file.sizeBytes(), cancellation, reporter);
                cancellation.check();
                output.force(true);
                reporter.status("Đang xác minh SHA-256", file.sizeBytes());
                if (!file.checksum().equals(FileTransferClient.hash(output, file.sizeBytes(), cancellation))) {
                    output.truncate(0);
                    throw new TransferException("CHECKSUM_MISMATCH", "SHA-256 không khớp. Hãy tải lại tệp.");
                }
                cancellation.check();
            } catch (OverlappingFileLockException alreadyDownloading) {
                throw busyDownload();
            } catch (TransferException failure) {
                if (!dataChannel || serverToken == null || !"P2P_UNAVAILABLE".equals(failure.code())) throw failure;
                cancellation.check();
                var copy = awaitBackup(file, cancellation, progress);
                // The server copy has a different ID. Resume from the original RTC partial.
                return localFiles.downloadFromPartial(serverToken, copy, target, part, cancellation, progress);
            }
            try {
                Files.move(part, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException unsupported) {
                Files.move(part, target, StandardCopyOption.REPLACE_EXISTING);
            }
            if (progress != null)
                progress.onProgress(new Progress("Tải trực tiếp thành công", file.sizeBytes(), file.sizeBytes(), 0));
            return target;
        } finally {
            synchronized (this) {
                downloads.remove(cancellation);
            }
        }
    }

    private Endpoint endpoint(long fileId) throws IOException {
        JsonObject body = new JsonObject();
        body.addProperty("fileId", fileId);
        JsonObject reply = signaling.request("P2P_FILE_REQUEST", body);
        try {
            String address = reply.get("address").getAsString();
            int port = reply.get("port").getAsInt();
            String shareId = reply.get("shareId").getAsString();
            String ticket = reply.get("ticket").getAsString();
            if (address.length() > 80 || address.isBlank() || port < 1 || port > 65535
                    || !UUID.fromString(shareId).toString().equals(shareId) || ticket.length() != 70)
                throw invalidSignal();
            return new Endpoint(address, port, reply.get("fingerprint").getAsString(), shareId, ticket);
        } catch (RuntimeException invalid) {
            throw invalidSignal();
        }
    }

    private void receive(Endpoint peer, FileChannel output, long offset, long size,
            Cancellation cancellation, Reporter reporter) throws IOException {
        cancellation.check();
        try (SSLSocket socket = (SSLSocket) PeerTls.client(peer.fingerprint).getSocketFactory().createSocket()) {
            cancellation.bind(socket);
            try {
                socket.setEnabledProtocols(new String[] {"TLSv1.3"});
                InetAddress address = localAddress.get();
                if (address == null || address.isAnyLocalAddress())
                    throw new TransferException("PEER_ADDRESS_UNAVAILABLE", "Chưa xác định được địa chỉ trực tiếp của máy bạn.");
                socket.bind(new InetSocketAddress(address, 0));
                socket.connect(new InetSocketAddress(peer.address, peer.port), CONNECT_TIMEOUT);
                socket.setSoTimeout(TRANSFER_TIMEOUT);
                socket.startHandshake();
                var request = new DataOutputStream(socket.getOutputStream());
                request.writeUTF(peer.shareId);
                request.writeUTF(peer.ticket);
                request.writeLong(offset);
                request.flush();
                var input = new DataInputStream(new BufferedInputStream(socket.getInputStream()));
                if (!input.readBoolean())
                    throw new TransferException("PEER_UNAVAILABLE", "Máy gửi chưa thể cung cấp tệp này.");
                output.position(offset);
                reporter.report(offset, true);
                byte[] buffer = new byte[BUFFER_BYTES];
                while (offset < size) {
                    cancellation.check();
                    int count = input.read(buffer, 0, (int) Math.min(buffer.length, size - offset));
                    if (count < 0)
                        throw new TransferException("PEER_INTERRUPTED", "Máy gửi đã ngắt. Hãy thử tải tiếp khi máy gửi online.");
                    ByteBuffer bytes = ByteBuffer.wrap(buffer, 0, count);
                    while (bytes.hasRemaining()) output.write(bytes);
                    offset += count;
                    reporter.report(offset, false);
                }
            } finally {
                cancellation.unbind(socket);
            }
        } catch (TransferException failure) {
            throw failure;
        } catch (IOException failure) {
            cancellation.check();
            throw new TransferException("PEER_CONNECTION_FAILED",
                    "Không thể kết nối trực tiếp với máy gửi. Hãy kiểm tra kết nối giữa hai máy rồi thử lại.");
        }
    }

    public FileMetadata cancelUpload(UUID shareId) throws IOException {
        if (serverToken != null) return localFiles.cancelUpload(serverToken, shareId);
        Offer offer = offers.remove(shareId);
        if (offer != null) offer.withdraw();
        JsonObject body = new JsonObject();
        body.addProperty("shareId", shareId.toString());
        signaling.request("P2P_FILE_UNSHARE", body);
        return null;
    }

    public void deletePartialDownload(FileMetadata file, Path destination) throws IOException {
        localFiles.deletePartialDownload(file, destination);
    }

    private void listen() throws IOException {
        InetAddress address = localAddress.get();
        if (address == null || address.isAnyLocalAddress())
            throw new TransferException("PEER_ADDRESS_UNAVAILABLE", "Chưa xác định được địa chỉ trực tiếp của máy bạn.");
        if (listener != null) {
            if (!listener.getInetAddress().equals(address))
                throw new TransferException("PEER_ADDRESS_CHANGED", "Địa chỉ mạng đã thay đổi. Hãy vào lại phòng.");
            return;
        }
        PeerTls credentials = PeerTls.create();
        var server = (SSLServerSocket) credentials.context().getServerSocketFactory().createServerSocket();
        try {
            server.setEnabledProtocols(new String[] {"TLSv1.3"});
            server.bind(new InetSocketAddress(address, 0), MAX_SERVING);
        } catch (IOException | RuntimeException failure) {
            closeQuietly(server);
            throw failure;
        }
        listener = server;
        tls = credentials;
        Thread.ofVirtual().name("peer-file-listener").start(() -> accept(server));
    }

    private void accept(SSLServerSocket server) {
        try {
            while (!server.isClosed()) {
                var socket = (SSLSocket) server.accept();
                synchronized (this) {
                    if (closed || serving.size() >= MAX_SERVING) {
                        closeQuietly(socket);
                        continue;
                    }
                    serving.add(socket);
                    Thread.ofVirtual().name("peer-file-upload").start(() -> serve(socket));
                }
            }
        } catch (IOException failure) {
            closeQuietly(server);
        }
    }

    private void serve(SSLSocket socket) {
        Offer offer = null;
        try (socket) {
            socket.setSoTimeout(TRANSFER_TIMEOUT);
            var input = new DataInputStream(socket.getInputStream());
            var output = new DataOutputStream(new BufferedOutputStream(socket.getOutputStream()));
            String shareId = input.readUTF();
            String ticket = input.readUTF();
            long offset = input.readLong();
            offer = offers.get(UUID.fromString(shareId));
            if (offer == null || offer.withdrawn || offset < 0 || offset > offer.upload.sizeBytes()
                    || !PeerFileTicket.verify(offer.secret, shareId, ticket, Instant.now())) {
                output.writeBoolean(false);
                output.flush();
                return;
            }
            try {
                FileTransferClient.checkSource(offer.upload);
            } catch (IOException unavailable) {
                output.writeBoolean(false);
                output.flush();
                return;
            }
            try (var source = FileChannel.open(offer.upload.source(), StandardOpenOption.READ,
                            LinkOption.NOFOLLOW_LINKS)) {
                source.position(offset);
                output.writeBoolean(true);
                output.flush();
                ByteBuffer buffer = ByteBuffer.allocate(BUFFER_BYTES);
                for (long remaining = offer.upload.sizeBytes() - offset; remaining > 0 && !offer.withdrawn;) {
                    buffer.clear();
                    buffer.limit((int) Math.min(remaining, buffer.capacity()));
                    int count = source.read(buffer);
                    if (count < 0) break;
                    if (!offer.withdrawn) output.write(buffer.array(), 0, count);
                    remaining -= count;
                }
                output.flush();
            }
        } catch (IOException | IllegalArgumentException disconnected) {
            // The requester can retry using a fresh ticket.
        } finally {
            synchronized (this) {
                serving.remove(socket);
            }
            if (offer != null && offer.withdrawn && offer.owned) deleteOwned(offer.upload.source());
        }
    }

    private void ensureOpen() throws IOException {
        if (closed) throw new TransferException("CLOSED", "Kết nối chia sẻ của phòng đã đóng.");
    }

    @Override
    public synchronized void close() {
        if (closed) return;
        closed = true;
        catalog = null;
        rtc.close();
        backupFiles.clear();
        failedBackups.clear();
        if (listener != null) closeQuietly(listener);
        downloads.forEach(Cancellation::cancel);
        serving.forEach(PeerFileClient::closeQuietly);
        offers.values().forEach(Offer::withdraw);
        offers.clear();
    }

    private static TransferException invalidSignal() {
        return new TransferException("INVALID_RESPONSE", "Thông tin kết nối chia sẻ không hợp lệ.");
    }

    private static TransferException busyDownload() {
        return new TransferException("BUSY", "Tệp này đang được tải ở tác vụ khác.");
    }

    private static void closeQuietly(Closeable value) {
        try {
            value.close();
        } catch (IOException ignored) {
            // Closing an already disconnected peer needs no retry.
        }
    }

    private static void deleteOwned(Path path) {
        try {
            Files.deleteIfExists(path);
        } catch (IOException ignored) {
            // A serving thread still holding the file retries when it finishes.
        }
    }

    private record Endpoint(String address, int port, String fingerprint, String shareId, String ticket) {}

    private static final class Offer {
        final Upload upload;
        final boolean owned;
        final byte[] secret = new byte[32];
        volatile boolean withdrawn;

        Offer(Upload upload, boolean owned) {
            this.upload = upload;
            this.owned = owned;
            RANDOM.nextBytes(secret);
        }

        void withdraw() {
            withdrawn = true;
            if (owned) deleteOwned(upload.source());
        }
    }
}
