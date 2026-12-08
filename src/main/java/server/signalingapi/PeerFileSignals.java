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
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;

/** Room-scoped announcements and download authorization. It never opens a transfer socket. */
final class PeerFileSignals {
    static final Set<String> ACTIONS = Set.of(
            "P2P_FILE_SHARE", "P2P_FILE_LIST", "P2P_FILE_REQUEST", "P2P_FILE_UNSHARE");
    private static final int MAX_ROOM_FILES = 64;
    private static final int MAX_USER_FILES = 16;
    private static final int PAGE_SIZE = 6;
    private static final long MAX_FILE_BYTES = 1024L * 1024 * 1024;
    private static final Gson JSON = new Gson();

    private record Share(FileMetadata file, String connection, String shareId,
            String address, int port, String fingerprint, byte[] secret) {}

    private final Map<String, Map<Long, Share>> rooms = new HashMap<>();
    private long sequence;

    record Publication(FileMetadata file, boolean added) {}

    synchronized Publication publish(String roomId, long storedRoomId, String connection,
            String address, SessionPrincipal sender, Instant now, JsonObject body)
            throws SignalException {
        if (!body.keySet().equals(Set.of(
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
        String fingerprint = sha256(body, "fingerprint");
        long port = number(body, "port");
        long size = number(body, "sizeBytes");
        if (port < 1 || port > 65535 || size < 0 || size > MAX_FILE_BYTES) throw invalid();
        byte[] secret;
        try {
            secret = Base64.getUrlDecoder().decode(text(body, "secret", 44));
        } catch (IllegalArgumentException badEncoding) {
            throw invalid();
        }
        if (secret.length != 32) throw invalid();

        Map<Long, Share> files = rooms.computeIfAbsent(roomId, ignored -> new LinkedHashMap<>());
        int ownerFiles = 0;
        for (Share previous : files.values()) {
            if (!previous.connection().equals(connection)) continue;
            ownerFiles++;
            if (!previous.shareId().equals(shareId)) continue;
            var file = previous.file();
            if (!name.equals(file.originalName()) || !mimeType.equals(file.mimeType())
                    || size != file.sizeBytes() || !checksum.equals(file.checksum())
                    || port != previous.port() || !fingerprint.equals(previous.fingerprint())
                    || !MessageDigest.isEqual(secret, previous.secret()))
                throw new SignalException("REQUEST_ID_REUSED");
            return new Publication(file, false);
        }
        if (files.size() >= MAX_ROOM_FILES || ownerFiles >= MAX_USER_FILES)
            throw new SignalException("P2P_FILE_LIMIT");
        var file = new FileMetadata(++sequence, storedRoomId, sender.userId(), sender.displayName(),
                name, mimeType, size, checksum, now.toString());
        files.put(file.id(), new Share(file, connection, shareId, address, (int) port, fingerprint, secret));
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

    synchronized boolean unpublish(String roomId, String connection, JsonObject body)
            throws SignalException {
        if (!body.keySet().equals(Set.of("shareId"))) throw invalid();
        String id = shareId(body);
        return remove(roomId, share -> share.connection().equals(connection) && share.shareId().equals(id));
    }

    synchronized boolean removePeer(String roomId, String connection) {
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
    }

    synchronized void clear() {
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
