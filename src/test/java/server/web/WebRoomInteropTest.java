package server.web;

import client.signalingapi.SignalingClient;
import com.google.gson.*;
import common.auth.AuthResponse;
import common.signaling.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import server.auth.*;
import server.meeting.*;
import server.signalingapi.*;

import java.net.*;
import java.net.http.*;
import java.nio.file.Path;
import java.sql.*;
import java.time.Clock;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

/** Browser control transport and production JavaFX signaling share real room/chat authority. */
class WebRoomInteropTest {
    @TempDir Path directory;
    private static final Gson JSON = new Gson();

    @Test void mixedClientsJoinChatApproveRecoverAndTransferHost() throws Exception {
        String url = "jdbc:h2:mem:webrooms_" + UUID.randomUUID() + ";MODE=MySQL;DATABASE_TO_UPPER=false;DB_CLOSE_DELAY=-1";
        ConnectionProvider connections = () -> DriverManager.getConnection(url);
        schema(connections);
        var current = new AtomicReference<SignalingServer>();
        var desktopEvents = new LinkedBlockingQueue<SignalMessage>();
        var tls = WebTestSupport.serverTls(directory);
        var clientTls = WebTestSupport.clientTls();
        try (var rooms = new RoomService(new RoomRepository(connections), Clock.systemUTC(), "web-test",
                    new byte[32], 20, event -> {
                        var server = current.get();
                        if (server != null) server.event(event.recipientConnectionId(), event.type(), event.roomId(),
                                event.revision(), JSON.toJsonTree(event.body()).getAsJsonObject());
                    });
             var handler = new MeetingHandler(rooms, null, connections, null);
             var signaling = new SignalingServer(tls, new InetSocketAddress("127.0.0.1", 0),
                     new SessionValidator(connections, Clock.systemUTC()), handler, rooms.serverEpoch(), SignalingServer.Options.defaults());
             var wss = new WebSignalServer(tls, new InetSocketAddress("127.0.0.1", 0), signaling,
                     new WebOrigins("https://meeting.test"), SignalWire.DEFAULT_MAX_BYTES);
             var api = new WebApiServer(tls, new InetSocketAddress("127.0.0.1", 0),
                     request -> AuthResponse.ok("ok", null, null, null), new SessionValidator(connections, Clock.systemUTC()),
                     rooms, null, null, new WebOrigins("https://meeting.test"), "wss://meeting.test/signaling", directory);
             var http = HttpClient.newBuilder().sslContext(clientTls).build();
             var desktop = new SignalingClient(new SignalingClient.Settings("localhost", signaling.port(), directory.resolve("unused.cer"),
                     SignalWire.DEFAULT_MAX_BYTES), clientTls, desktopEvents::add)) {
            rooms.start(); current.set(signaling); signaling.start(); wss.startAndAwait(); api.start();
            JsonObject created = post(http, api.port(), 1, "rooms", obj("name", "Mixed clients", "pin", "1234", "capacity", 4));
            JsonObject room = created.getAsJsonObject("room");
            String roomId = room.get("roomId").getAsString(), code = room.get("joinCode").getAsString();
            try (var host = new Browser(http, wss.getPort(), token(1));
                 var waiting = new Browser(http, wss.getPort(), token(3))) {
                JsonObject joined = host.request("JOIN_ROOM", roomId, obj("joinCode", code, "pin", "1234",
                        "watchBoard", false, "boardViewVersion", 0));
                String self = joined.getAsJsonObject("join").get("selfParticipantId").getAsString();
                long stored = joined.getAsJsonObject("join").getAsJsonObject("room").getAsJsonObject("collaborationRoom").get("id").getAsLong();
                desktop.connect(token(2));
                var guest = desktop.request("JOIN_ROOM", roomId, obj("joinCode", code, "pin", "1234")).get(8, TimeUnit.SECONDS);
                String guestId = guest.body().getAsJsonObject("join").get("selfParticipantId").getAsString();
                var gameDenied = assertThrows(ExecutionException.class,
                        () -> desktop.request("GAME_OPEN", roomId, obj("revision", 0)).get(8, TimeUnit.SECONDS));
                assertEquals("HOST_REQUIRED", ((SignalException) gameDenied.getCause()).code());
                var lobby = host.request("GAME_OPEN", roomId, obj("revision", 0));
                assertEquals(lobby, nextGame(desktopEvents));
                var game = host.request("GAME_START", roomId, obj("revision", 1, "kind", "DUCKS", "seconds", 5,
                        "players", List.of(obj("participantId", self, "name", "An"), obj("participantId", guestId, "name", "Bình"))));
                assertEquals(game, nextGame(desktopEvents));
                assertEquals(2, game.getAsJsonArray("players").size());
                // Web host grants a desktop recorder; server carries metadata only.
                desktop.request("RECORDING_REQUEST", roomId, obj()).get(8, TimeUnit.SECONDS);
                assertThrows(Exception.class, () -> desktop.request("RECORDING_START", roomId, obj()).get(8, TimeUnit.SECONDS));
                var grant = host.request("RECORDING_PERMISSION", roomId, obj("targetParticipantId", guestId, "allowed", true));
                assertEquals(guestId, grant.getAsJsonArray("allowed").get(0).getAsString());
                desktop.request("RECORDING_START", roomId, obj()).get(8, TimeUnit.SECONDS);
                var recordingView = host.request("INTERACTION_SYNC", roomId, obj("includeBoard", false));
                assertEquals(guestId, recordingView.getAsJsonObject("recording").getAsJsonArray("active").get(0).getAsString());
                var revoke = host.request("RECORDING_PERMISSION", roomId, obj("targetParticipantId", guestId, "allowed", false));
                assertTrue(revoke.getAsJsonArray("active").isEmpty());
                assertThrows(Exception.class, () -> desktop.request("RECORDING_START", roomId, obj()).get(8, TimeUnit.SECONDS));
                assertEquals(2, host.request("GET_ROOM", roomId, obj()).getAsJsonObject("room").getAsJsonArray("participants").size());
                var stroke = obj("id", "board-pen", "color", "#001122", "width", 3,
                        "pts", List.of(.2, .3), "returnChange", true);
                var drawn = desktop.request("WB_STROKE", roomId, stroke).get(8, TimeUnit.SECONDS).body();
                var notice = host.nextBoardEvent("WB_CHANGED");
                assertEquals(Set.of("boardRevision"), notice.keySet());
                assertEquals(drawn.get("boardRevision"), notice.get("boardRevision"));
                assertEquals(guestId, drawn.get("owner").getAsString());
                assertFalse(drawn.has("pts"));
                var board = host.request("INTERACTION_SYNC", roomId, obj("boardOnly", true,
                        "watchBoard", true, "boardViewVersion", 2));
                assertEquals(1, board.getAsJsonArray("strokes").size());
                // A delayed close from the previous view must not cancel the new subscription.
                host.request("INTERACTION_SYNC", roomId, obj("boardOnly", true, "includeBoard", false,
                        "watchBoard", false, "boardViewVersion", 1));
                var undo = desktop.request("WB_UNDO", roomId, obj()).get(8, TimeUnit.SECONDS).body();
                assertEquals(undo, host.nextBoardEvent("WB_UNDONE"));
                var metadataLoads = new java.util.concurrent.atomic.AtomicInteger();
                rooms.fileListing((userId, storedId) -> {
                    metadataLoads.incrementAndGet();
                    assertEquals(2, CompletableFuture.supplyAsync(rooms::participantCount).get(2, TimeUnit.SECONDS),
                            "A file database read must not hold the global room lock");
                    return List.of();
                });
                String sharedId = UUID.randomUUID().toString();
                var shared = host.request("P2P_RTC_SHARE", roomId, obj("shareId", sharedId,
                        "name", "direct.bin", "mimeType", "application/octet-stream", "sizeBytes", 123, "checksum", "a".repeat(64)));
                long directId = shared.getAsJsonObject("file").get("id").getAsLong();
                assertEquals(1, desktop.request("P2P_RTC_LIST", roomId, obj("afterId", 0)).get(8, TimeUnit.SECONDS)
                        .body().getAsJsonArray("files").size());
                assertEquals(0, metadataLoads.get(), "Sharing a P2P offer must not read the file database");
                var filesSnapshot = desktop.request("FILES_WATCH", roomId, obj("offset", 0)).get(8, TimeUnit.SECONDS).body();
                assertEquals(1, metadataLoads.get());
                assertEquals("rtc", filesSnapshot.getAsJsonArray("files").get(0).getAsJsonObject().get("transport").getAsString());
                SignalMessage fileDelta;
                do { fileDelta = desktopEvents.poll(5, TimeUnit.SECONDS); assertNotNull(fileDelta); }
                while (!fileDelta.type().equals("FILES_DELTA"));
                assertEquals(1, fileDelta.body().getAsJsonArray("added").size());
                assertEquals(filesSnapshot.get("version"), fileDelta.body().get("version"));
                String directTransfer = UUID.randomUUID().toString();
                var directOffer = obj("transferId", directTransfer, "fileId", directId,
                        "sdp", "m=application 9 UDP/DTLS/SCTP webrtc-datachannel");
                desktop.request("P2P_RTC_OFFER", roomId, directOffer).get(8, TimeUnit.SECONDS);
                assertEquals(guestId, host.nextDirectOffer().get("participantId").getAsString());
                host.request("P2P_RTC_ANSWER", roomId, directOffer);
                host.request("P2P_RTC_UNSHARE", roomId, obj("shareId", sharedId));
                do { fileDelta = desktopEvents.poll(5, TimeUnit.SECONDS); assertNotNull(fileDelta); }
                while (!fileDelta.type().equals("FILES_DELTA"));
                assertEquals("rtc:" + directId, fileDelta.body().getAsJsonArray("removed").get(0).getAsString());
                host.request("CHAT_SEND", roomId, obj("content", "Hello from web", "clientMessageId", "web-message"));
                var history = desktop.request("CHAT_HISTORY", roomId, obj()).get(8, TimeUnit.SECONDS);
                assertEquals("Hello from web", history.body().getAsJsonArray("messages").get(0).getAsJsonObject().get("content").getAsString());
                desktop.request("CHAT_SEND", roomId, obj("content", "Hello from JavaFX", "clientMessageId", "desktop-message")).get(8, TimeUnit.SECONDS);
                assertEquals(2, host.request("CHAT_HISTORY", roomId, obj()).getAsJsonArray("messages").size());
                var transferDenied = assertThrows(ExecutionException.class,
                        () -> desktop.request("TRANSFER_HOST", roomId, obj("targetParticipantId", self)).get(8, TimeUnit.SECONDS));
                assertEquals("HOST_REQUIRED", ((SignalException) transferDenied.getCause()).code());
                var before = host.request("GET_ROOM", roomId, obj()).getAsJsonObject("room").get("revision");
                assertEquals(guestId, host.request("TRANSFER_HOST", roomId, obj("targetParticipantId", guestId,
                        "sinceRevision", before)).getAsJsonObject("delta").get("host").getAsString());
                assertEquals(guestId, desktop.request("GET_ROOM", roomId, obj()).get(8, TimeUnit.SECONDS)
                        .body().getAsJsonObject("room").get("hostParticipantId").getAsString());
                assertEquals("HOST_REQUIRED", assertThrows(SignalException.class,
                        () -> host.request("GAME_CLOSE", roomId, obj("revision", 2))).code());
                desktop.request("GAME_CLOSE", roomId, obj("revision", 2)).get(8, TimeUnit.SECONDS);
                assertEquals(0, host.nextEvent("GAME_CHANGED").get("session").getAsInt());
                desktop.request("GAME_OPEN", roomId, obj("revision", 3)).get(8, TimeUnit.SECONDS);
                assertEquals(4, host.nextEvent("GAME_CHANGED").get("session").getAsInt());
                var replay = desktop.request("GAME_START", roomId, obj("revision", 4, "kind", "WHEEL", "seconds", 1,
                        "players", game.get("players"))).get(8, TimeUnit.SECONDS).body();
                assertEquals(replay, host.nextEvent("GAME_CHANGED"));
                desktop.request("TRANSFER_HOST", roomId, obj("targetParticipantId", self)).get(8, TimeUnit.SECONDS);
                var denied = assertThrows(ExecutionException.class,
                        () -> desktop.request("SET_LOCKED", roomId, obj("locked", true)).get(8, TimeUnit.SECONDS));
                assertEquals("HOST_REQUIRED", ((SignalException) denied.getCause()).code());
                host.request("SET_LOCKED", roomId, obj("locked", true));
                assertTrue(desktop.request("GET_ROOM", roomId, obj()).get(8, TimeUnit.SECONDS).body().getAsJsonObject("room").get("locked").getAsBoolean());
                host.request("SET_LOCKED", roomId, obj("locked", false));
                post(http, api.port(), 1, "room-control", obj("action", "ROOM_SETTINGS", "roomId", stored, "ticket", self, "approval", true));
                assertEquals("APPROVAL_PENDING", assertThrows(SignalException.class,
                        () -> waiting.request("JOIN_ROOM", roomId, obj("joinCode", code, "pin", "1234"))).code());
                var admission = host.request("GET_ADMISSION_VIEW", roomId, obj()).getAsJsonObject("admission").getAsJsonObject("state");
                assertEquals(1, admission.getAsJsonArray("waiting").size());
                assertEquals("User 3", admission.getAsJsonArray("waiting").get(0).getAsJsonObject().get("name").getAsString());
                post(http, api.port(), 1, "room-control", obj("action", "ROOM_PENDING_APPROVE", "roomId", stored, "ticket", self, "target", 3));
                var decision = waiting.nextEvent("ADMISSION_DECISION");
                assertTrue(decision.get("approved").getAsBoolean());
                waiting.request("ADMISSION_ACK", roomId, obj("decisionId", decision.get("decisionId").getAsString()));
                waiting.socket.abort();
                try (var pendingRecovery = new Browser(http, wss.getPort(), token(3))) {
                    pendingRecovery.request("ADMISSION_STATUS", roomId, obj());
                    assertEquals(3, rooms.participantCount());
                    pendingRecovery.request("LEAVE_ROOM", roomId, obj());
                }
                host.socket.abort();
                try (var recovered = new Browser(http, wss.getPort(), token(1))) {
                    var resumed = recovered.request("RESUME_ROOM", roomId, obj("participantId", self));
                    var restored = recovered.request("INTERACTION_SYNC", roomId, obj("includeBoard", false)).getAsJsonObject("game");
                    for (var field : List.of("revision", "session", "players", "winner", "startsAt", "kind"))
                        assertEquals(replay.get(field), restored.get(field));
                    assertEquals(self, resumed.getAsJsonObject("join").getAsJsonObject("room").get("hostParticipantId").getAsString());
                    recovered.request("LEAVE_ROOM", roomId, obj("successorParticipantId", guestId, "closeRoom", false));
                    var snapshot = desktop.request("GET_ROOM", roomId, obj()).get(8, TimeUnit.SECONDS).body().getAsJsonObject("room");
                    assertEquals(guestId, snapshot.get("hostParticipantId").getAsString());
                    desktop.request("LEAVE_ROOM", roomId, obj("closeRoom", true)).get(8, TimeUnit.SECONDS);
                }
            }
            support.FxTestSupport.start();
            try (var ownerFlow = new client.meeting.MeetingSession(token(1), java.time.Instant.now().plusSeconds(120),
                        listener -> new SignalingClient(new SignalingClient.Settings("localhost", signaling.port(),
                                directory.resolve("unused.cer"), SignalWire.DEFAULT_MAX_BYTES), clientTls, listener));
                 var guestFlow = new client.meeting.MeetingSession(token(3), java.time.Instant.now().plusSeconds(120),
                        listener -> new SignalingClient(new SignalingClient.Settings("localhost", signaling.port(),
                                directory.resolve("unused.cer"), SignalWire.DEFAULT_MAX_BYTES), clientTls, listener))) {
                var preview = ownerFlow.create(new common.meeting.CreateRoomParams("Desktop lifecycle", "1234", 4, false))
                        .get(8, TimeUnit.SECONDS);
                var joined = ownerFlow.join(false, false).get(8, TimeUnit.SECONDS);
                assertEquals(preview.roomId(), joined.roomId());
                guestFlow.lookup(preview.joinCode(), "1234").get(8, TimeUnit.SECONDS);
                var guestRoom = guestFlow.join(false, false).get(8, TimeUnit.SECONDS);
                assertEquals(2, guestRoom.participants().size());
                var outcome = new CompletableFuture<common.meeting.MiniGame>();
                guestFlow.interaction().addListener(new client.meeting.RoomInteraction.Listener() {
                    @Override public void gameChanged() {
                        var game = guestFlow.interaction().game();
                        if (game.kind() != null) outcome.complete(game);
                    }
                });
                ownerFlow.gameCommand("GAME_OPEN", obj()).get(8, TimeUnit.SECONDS);
                ownerFlow.gameCommand("GAME_START", obj("kind", "ROULETTE", "seconds", 5,
                        "players", List.of(obj("participantId", ownerFlow.selfParticipantId(), "name", "Chủ phòng"),
                                obj("participantId", guestFlow.selfParticipantId(), "name", "Khách")))).get(8, TimeUnit.SECONDS);
                assertEquals(ownerFlow.interaction().game(), outcome.get(8, TimeUnit.SECONDS));
                guestFlow.leave().get(8, TimeUnit.SECONDS);
                assertEquals(2, ownerFlow.interaction().game().players().size());
                assertFalse(guestFlow.interaction().game().open());
                ownerFlow.leave(null, true).get(8, TimeUnit.SECONDS);
                var reopened = ownerFlow.reopen(Long.toString(joined.collaborationRoom().id())).get(8, TimeUnit.SECONDS);
                assertEquals(preview.joinCode(), reopened.joinCode());
                assertEquals(reopened.roomId(), ownerFlow.join(false, false).get(8, TimeUnit.SECONDS).roomId());
                ownerFlow.leave(null, true).get(8, TimeUnit.SECONDS);
            }
        } finally {
            try (var connection = connections.getConnection(); var sql = connection.createStatement()) { sql.execute("DROP ALL OBJECTS"); }
        }
    }
    private static JsonObject nextGame(LinkedBlockingQueue<SignalMessage> events) throws Exception {
        SignalMessage event;
        do { event = events.poll(5, TimeUnit.SECONDS); assertNotNull(event); }
        while (!event.type().equals("GAME_CHANGED"));
        return event.body();
    }
    private static final class Browser implements AutoCloseable {
        final WebTransportTest.Messages messages = new WebTransportTest.Messages();
        final WebSocket socket;
        final SignalMessage welcome;
        Browser(HttpClient http, int port, String token) throws Exception {
            socket = http.newWebSocketBuilder().header("Origin", "https://meeting.test")
                    .buildAsync(URI.create("wss://localhost:" + port + "/signaling"), messages).get(8, TimeUnit.SECONDS);
            welcome = messages.next(); request("AUTHENTICATE", null, obj("token", token));
        }
        JsonObject request(String type, String room, JsonObject body) throws Exception {
            String id = UUID.randomUUID().toString();
            socket.sendText(JSON.toJson(new SignalMessage(1, type, id, welcome.serverEpoch(), welcome.connectionId(),
                    welcome.generation(), room, null, null, body)), true).join();
            for (int i = 0; i < 100; i++) {
                var result = messages.next();
                if (!id.equals(result.requestId())) continue;
                if (result.type().equals("ERROR")) throw new SignalException(result.body().get("code").getAsString());
                return result.body();
            }
            throw new AssertionError("No reply");
        }
        JsonObject nextEvent(String type) throws Exception {
            while (true) {
                var event = messages.next();
                if (event.type().equals(type)) return event.body();
            }
        }
        JsonObject nextDirectOffer() throws Exception {
            while (true) {
                var event = messages.next();
                if (event.type().equals("P2P_RTC_OFFER")) return event.body();
            }
        }
        public void close() { socket.abort(); }
        JsonObject nextBoardEvent(String type) throws Exception {
            while (true) {
                var event = messages.next();
                if (event.type().startsWith("WB_")) {
                    assertEquals(type, event.type());
                    return event.body();
                }
            }
        }
    }
    private static JsonObject post(HttpClient http, int port, int user, String path, JsonObject body) throws Exception {
        var response = http.send(HttpRequest.newBuilder(URI.create("https://localhost:" + port + "/api/v1/" + path))
                .header("Content-Type", "application/json").header("Authorization", "Bearer " + token(user))
                .POST(HttpRequest.BodyPublishers.ofString(body.toString())).build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(200, response.statusCode(), response.body());
        var result = JsonParser.parseString(response.body()).getAsJsonObject();
        if (result.has("success")) assertTrue(result.get("success").getAsBoolean(), response.body());
        return result;
    }
    private static JsonObject obj(Object... values) {
        var result = new JsonObject();
        for (int i = 0; i < values.length; i += 2) result.add(values[i].toString(), JSON.toJsonTree(values[i + 1]));
        return result;
    }
    private static String token(int user) { return String.valueOf((char) ('A' + user - 1)).repeat(43); }
    private static void schema(ConnectionProvider connections) throws SQLException {
        try (var connection = connections.getConnection(); var sql = connection.createStatement()) {
            for (String statement : List.of(
                    "CREATE TABLE Nguoi_Dung(Ma_Nguoi_Dung BIGINT PRIMARY KEY,Ten_Hien_Thi VARCHAR(100),Trang_Thai VARCHAR(20))",
                    "CREATE TABLE Phien_Dang_Nhap(Ma_Phien BIGINT PRIMARY KEY,Ma_Nguoi_Dung BIGINT,Token_Bam VARCHAR(43),Het_Han_Luc TIMESTAMP,Thu_Hoi_Luc TIMESTAMP)",
                    "CREATE TABLE Phong_Hop(Ma_Phong BIGINT AUTO_INCREMENT PRIMARY KEY,Ma_Phong_Tham_Gia VARCHAR(20) UNIQUE,Ten_Phong VARCHAR(100),Ma_PIN_Bam VARCHAR(255),Ma_Chu_Phong BIGINT,Trang_Thai VARCHAR(20),Da_Khoa BOOLEAN,So_Nguoi_Toi_Da INT,Ngay_Tao TIMESTAMP,Ngay_Dong TIMESTAMP)",
                    "CREATE TABLE Thanh_Vien_Phong(Ma_Thanh_Vien_Phong BIGINT AUTO_INCREMENT PRIMARY KEY,Ma_Phong BIGINT,Ma_Nguoi_Dung BIGINT,Vai_Tro VARCHAR(20),Tham_Gia_Luc TIMESTAMP,Roi_Phong_Luc TIMESTAMP,Ly_Do_Roi VARCHAR(30))",
                    "CREATE TABLE MMR_Phong_Van_Hanh(Ma_Phong BIGINT PRIMARY KEY,Room_Opaque_ID VARCHAR(24),Instance_ID VARCHAR(64),Server_Epoch VARCHAR(24),Ngay_Tao TIMESTAMP)",
                    "CREATE TABLE MMR_Yeu_Cau_Phong(Ma_Phien BIGINT,Request_ID VARCHAR(64),Operation VARCHAR(32),Body_HMAC BINARY(32),Result_Code VARCHAR(32),Ma_Phong BIGINT,Ma_Thanh_Vien_Phong BIGINT,Participant_Opaque_ID VARCHAR(24),Ngay_Tao TIMESTAMP,Het_Han_Luc TIMESTAMP,PRIMARY KEY(Ma_Phien,Request_ID))",
                    "CREATE TABLE Tin_Nhan(Ma_Tin_Nhan BIGINT AUTO_INCREMENT PRIMARY KEY,Ma_Phong BIGINT)")) sql.execute(statement);
            for (int user = 1; user <= 3; user++) {
                sql.execute("INSERT INTO Nguoi_Dung VALUES(" + user + ",'User " + user + "','HOAT_DONG')");
                sql.execute("INSERT INTO Phien_Dang_Nhap VALUES(" + user + "," + user + ",'" + AuthService.tokenHash(token(user)) + "',TIMESTAMP '2099-01-01 00:00:00',NULL)");
            }
        }
    }
}
