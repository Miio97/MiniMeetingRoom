package server.signalingapi;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

import common.filetransfer.FileMetadata;
import common.filetransfer.PeerFileTicket;
import common.signaling.SignalException;

import server.auth.SessionPrincipal;

import java.security.MessageDigest;
import java.time.Instant;
import java.util.Base64;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;

/** Room-scoped announcements and download authorization. It never opens a transfer socket. */
final class PeerFileSignals {
    static final Set<String> ACTIONS = Set.of(
            "P2P_FILE_SHARE", "P2P_FILE_LIST", "P2P_FILE_REQUEST", "P2P_FILE_UNSHARE",
            "P2P_RTC_BACKUP", "P2P_RTC_BACKUP_FAILED", "P2P_RTC_SHARE", "P2P_RTC_LIST", "P2P_RTC_OFFER", "P2P_RTC_ANSWER", "P2P_RTC_UNSHARE");
    private static final int MAX_ROOM_FILES = 64;
    private static final int MAX_USER_FILES = 16;
    private static final int PAGE_SIZE = 6;
    private static final long MAX_FILE_BYTES = 1024L * 1024 * 1024;
    private static final Gson JSON = new Gson();

    private record Share(FileMetadata file, String connection, String shareId,
            String address, int port, String fingerprint, byte[] secret, boolean backup, Set<String> receivers) {}

    private final Map<String, Map<Long, Share>> rooms = new HashMap<>();
    private long sequence;

    record Publication(FileMetadata file, boolean added) {}

    synchronized Publication publish(String roomId, long storedRoomId, String connection,
            String address, SessionPrincipal sender, Instant now, JsonObject body)
            throws SignalException {
        boolean rtc = address == null;
        boolean backup = rtc && body.has("backup") && body.get("backup").isJsonPrimitive()
                && body.getAsJsonPrimitive("backup").isBoolean() && body.get("backup").getAsBoolean();
        if (backup) {
            if (!server.admin.AdminPolicy.fileBackup()) throw new SignalException("FILES_DISABLED");
            body = body.deepCopy();
            body.remove("backup");
        }
        if (!body.keySet().equals(rtc ? Set.of("shareId", "name", "mimeType", "sizeBytes", "checksum") : Set.of(
                "shareId", "secret", "port", "fingerprint", "name", "mimeType", "sizeBytes", "checksum")))
            throw invalid();
        String shareId = shareId(body);
        String name = text(body, "name", 255);
        if (name.isBlank() || name.equals(".") || name.equals("..")
                || name.chars().anyMatch(character -> Character.isISOControl(character)
                        || "<>:\"/\\|?*".indexOf(character) >= 0)) throw invalid();
        String mimeType = text(body, "mimeType", 100);
        if (!mimeType.matches("[a-zA-Z0-9!#$&^_.+\\-]+/[a-zA-Z0-9!#$&^_.+\\-]+")) throw invalid();
        String checksum = sha256(body, "checksum");
        String fingerprint = rtc ? "" : sha256(body, "fingerprint");
        long port = rtc ? 1 : number(body, "port");
        long size = number(body, "sizeBytes");
        if (port < 1 || port > 65535 || size < 0 || size > Math.min(MAX_FILE_BYTES, server.admin.AdminPolicy.value(common.admin.Limit.FILE_MB) * 1048576L)) throw invalid();
        byte[] secret;
        try {
            secret = rtc ? new byte[0] : Base64.getUrlDecoder().decode(text(body, "secret", 44));
        } catch (IllegalArgumentException badEncoding) {
            throw invalid();
        }
        if (!rtc && secret.length != 32) throw invalid();

        Map<Long, Share> files = rooms.computeIfAbsent(roomId, ignored -> new LinkedHashMap<>());
        int ownerFiles = 0;
        for (Share previous : files.values()) {
            if (!previous.connection().equals(connection)) continue;
            ownerFiles++;
            if (!previous.shareId().equals(shareId)) continue;
            var file = previous.file();
            if (!name.equals(file.originalName()) || !mimeType.equals(file.mimeType())
                    || size != file.sizeBytes() || !checksum.equals(file.checksum())
                    || backup != previous.backup() || port != previous.port() || !fingerprint.equals(previous.fingerprint())
                    || !MessageDigest.isEqual(secret, previous.secret()))
                throw new SignalException("REQUEST_ID_REUSED");
            return new Publication(file, false);
        }
        if (files.size() >= server.admin.AdminPolicy.value(common.admin.Limit.FILES, MAX_ROOM_FILES) || ownerFiles >= MAX_USER_FILES)
            throw new SignalException("P2P_FILE_LIMIT");
        var file = new FileMetadata(++sequence, storedRoomId, sender.userId(), sender.displayName(),
                name, mimeType, size, checksum, now.toString());
        files.put(file.id(), new Share(file, connection, shareId, address, (int) port, fingerprint, secret, backup, new HashSet<>()));
        return new Publication(file, true);
    }

    synchronized JsonObject list(String roomId, JsonObject body) throws SignalException {
        if (!body.keySet().equals(Set.of("afterId"))) throw invalid();
        long after = number(body, "afterId");
        if (after < 0) throw invalid();
        var items = new JsonArray();
        boolean more = false;
        for (Share share : rooms.getOrDefault(roomId, Map.of()).values()) {
            if (share.file().id() <= after) continue;
            if (items.size() == PAGE_SIZE) {
                more = true;
                break;
            }
            items.add(JSON.toJsonTree(share.file()));
        }
        var out = new JsonObject();
        out.add("files", items);
        out.addProperty("more", more);
        return out;
    }

    synchronized JsonObject request(String roomId, Instant now, JsonObject body,
            Predicate<String> connected) throws SignalException {
        if (!body.keySet().equals(Set.of("fileId"))) throw invalid();
        long id = number(body, "fileId");
        if (id <= 0) throw invalid();
        Share share = rooms.getOrDefault(roomId, Map.of()).get(id);
        if (share == null || !connected.test(share.connection()))
            throw new SignalException("P2P_FILE_UNAVAILABLE");
        var out = new JsonObject();
        out.addProperty("address", share.address());
        out.addProperty("port", share.port());
        out.addProperty("fingerprint", share.fingerprint());
        out.addProperty("shareId", share.shareId());
        out.addProperty("ticket", PeerFileTicket.issue(share.secret(), share.shareId(), now));
        return out;
    }

    synchronized java.util.List<FileMetadata> metadata(String room) {
        return rooms.getOrDefault(room, Map.of()).values().stream().map(Share::file).toList();
    }

    synchronized java.util.List<FileMetadata> visibleShares(String room, java.util.List<FileMetadata> stored) {
        return rooms.getOrDefault(room, Map.of()).values().stream()
                .filter(share -> !share.backup() || stored.stream().noneMatch(copy -> {
                    var file = share.file();
                    return copy.userId() == file.userId() && copy.sizeBytes() == file.sizeBytes()
                            && copy.originalName().equals(file.originalName()) && file.checksum().equals(copy.checksum());
                })).map(Share::file).toList();
    }

    private record Pending(String room, String owner, String receiver, long fileId, boolean relay, Instant expires) {}
    private final Map<String, Pending> pending = new HashMap<>();
    record Delivery(String connection, JsonObject body) {}

    synchronized Delivery negotiate(String room, String caller, String participant, JsonObject body,
            boolean offer, Instant now, boolean allowRelay) throws SignalException {
        boolean relay = body.has("relay") && body.get("relay").getAsBoolean();
        if (relay && !allowRelay) throw new SignalException("RELAY_DISABLED");
        String id = text(body, "transferId", 36);
        if (!id.matches("[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}")) throw invalid();
        String sdp = text(body, "sdp", 24000);
        var media = sdp.lines().filter(line -> line.startsWith("m=")).toList();
        if (media.size() != 1 || !media.getFirst().matches("m=application [0-9]+ UDP/DTLS/SCTP webrtc-datachannel")
                || !relay && sdp.lines().anyMatch(l -> l.startsWith("a=candidate:") && l.contains(" typ relay"))) throw invalid();
        pending.values().removeIf(p -> !p.expires().isAfter(now));
        long fileId = number(body, "fileId");
        Share share = rooms.getOrDefault(room, Map.of()).get(fileId);
        if (share == null) throw new SignalException("P2P_FILE_UNAVAILABLE");
        boolean window = body.has("window") && number(body, "window") == 16;
        String target;
        if (offer) {
            target = share.connection();
            if (caller.equals(target) || pending.containsKey(id) || pending.size() >= 1024 ||
                    pending.values().stream().filter(p -> p.receiver().equals(caller) || p.owner().equals(target)).count() >= 8)
                throw new SignalException("P2P_BUSY");
            if (share.backup()) share.receivers().add(caller);
            pending.put(id, new Pending(room, target, caller, fileId, relay, now.plusSeconds(30)));
        } else {
            var p = pending.get(id);
            if (p == null || !p.room().equals(room) || !p.owner().equals(caller) || p.fileId() != fileId || p.relay() != relay)
                throw new SignalException("P2P_FILE_UNAVAILABLE");
            pending.remove(id);
            target = p.receiver();
        }
        var event = new JsonObject();
        event.addProperty("transferId", id);
        event.addProperty("participantId", participant);
        event.addProperty("fileId", fileId);
        event.addProperty("sdp", sdp);
        if (relay) event.addProperty("relay", true);
        if (window) event.addProperty("window", 16);
        if (offer) event.addProperty("shareId", share.shareId());
        return new Delivery(target, event);
    }

    synchronized Delivery backup(String room, String caller, JsonObject body, boolean failed)
            throws SignalException {
        long id = number(body, "fileId");
        var share = rooms.getOrDefault(room, Map.of()).get(id);
        if (share == null || !share.backup() || failed != caller.equals(share.connection())
                || !failed && (!server.admin.AdminPolicy.fileBackup() || !share.receivers().remove(caller)))
            throw new SignalException("P2P_FILE_UNAVAILABLE");
        var event = new JsonObject();
        event.addProperty("fileId", id);
        if (!failed) event.addProperty("shareId", share.shareId());
        return new Delivery(share.connection(), event);
    }

    synchronized boolean unpublish(String roomId, String connection, JsonObject body)
            throws SignalException {
        if (!body.keySet().equals(Set.of("shareId"))) throw invalid();
        String id = shareId(body);
        return remove(roomId, share -> share.connection().equals(connection) && share.shareId().equals(id));
    }

    synchronized boolean removePeer(String roomId, String connection) {
        pending.values().removeIf(p -> p.owner().equals(connection) || p.receiver().equals(connection));
        for (var share : rooms.getOrDefault(roomId, Map.of()).values()) share.receivers().remove(connection);
        return remove(roomId, share -> share.connection().equals(connection));
    }

    private boolean remove(String roomId, Predicate<Share> predicate) {
        Map<Long, Share> files = rooms.get(roomId);
        if (files == null) return false;
        boolean changed = files.values().removeIf(predicate);
        if (files.isEmpty()) rooms.remove(roomId);
        return changed;
    }

    synchronized void removeRoom(String roomId) {
        rooms.remove(roomId);
        pending.values().removeIf(p -> p.room().equals(roomId));
    }

    synchronized void clear() {
        pending.clear();
        rooms.clear();
    }

    private static long number(JsonObject body, String key) throws SignalException {
        var value = body.get(key);
        if (value == null || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isNumber())
            throw invalid();
        try {
            return value.getAsBigDecimal().longValueExact();
        } catch (ArithmeticException | NumberFormatException failure) {
            throw invalid();
        }
    }

    private static String text(JsonObject body, String key, int maximum) throws SignalException {
        var value = body.get(key);
        if (value == null || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isString())
            throw invalid();
        String result = value.getAsString();
        if (result.length() > maximum) throw invalid();
        return result;
    }

    private static String shareId(JsonObject body) throws SignalException {
        String id = text(body, "shareId", 36);
        if (!id.matches("[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}")) throw invalid();
        return id;
    }

    private static String sha256(JsonObject body, String key) throws SignalException {
        String value = text(body, key, 64);
        if (!value.matches("[0-9a-f]{64}")) throw invalid();
        return value;
    }

    private static SignalException invalid() {
        return new SignalException("INVALID_REQUEST");
    }
}
