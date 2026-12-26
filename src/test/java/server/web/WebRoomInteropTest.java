package server.web;

import server.api.ApiRouter;
import server.api.ApiServer;
import server.api.middleware.WebOrigins;
import server.api.websocket.WebSignalServer;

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
public class WebRoomInteropTest {
    @TempDir Path directory;

    private static <T> T fx(Callable<T> action) throws Exception {
        var task = new FutureTask<>(action);
        javafx.application.Platform.runLater(task);
        return task.get(12, TimeUnit.SECONDS);
    }

    @Test void desktopTabsKeepTwoLiveRoomsWhileHomeIsSelected() throws Exception {
        String url = "jdbc:h2:mem:desktopTabs_" + UUID.randomUUID() + ";MODE=MySQL;DATABASE_TO_UPPER=false;DB_CLOSE_DELAY=-1";
        ConnectionProvider connections = () -> DriverManager.getConnection(url);
        schema(connections);
        support.FxTestSupport.start();
        var tls = WebTestSupport.serverTls(directory);
        var clientTls = WebTestSupport.clientTls();
        try (var rooms = new RoomService(new RoomRepository(connections), Clock.systemUTC(),
                    "tabs-test", new byte[32], event -> {});
             var handler = new MeetingHandler(rooms);
             var signaling = new SignalingServer(tls, new InetSocketAddress("127.0.0.1", 0),
                     new SessionValidator(connections, Clock.systemUTC()), handler, rooms.serverEpoch(), SignalingServer.Options.defaults())) {
            rooms.start();
            signaling.start();
            var consent = new client.media.CameraConsentStore(directory.resolve("camera.properties"));
            consent.access(true);
            var manager = fx(() -> {
                var stage = new javafx.stage.Stage();
                stage.initStyle(javafx.stage.StageStyle.UNDECORATED);
                stage.setOpacity(0);
                var m = new client.UI.SceneManager(stage, new client.auth.AuthClient("localhost", 1, clientTls, 500),
                        new client.filetransfer.FileTransferClient(),
                        (key, expiry) -> new client.meeting.MeetingSession(key, expiry,
                                listener -> new SignalingClient(new SignalingClient.Settings("localhost", signaling.port(),
                                        directory.resolve("unused.cer"), SignalWire.DEFAULT_MAX_BYTES), clientTls, listener),
                                session -> new client.media.VideoCallController(session::videoRequest,
                                        session::snapshot, session::selfParticipantId, consent, List::of, true,
                                        new client.media.MicrophoneConsentStore(directory.resolve("mic.properties")))),
                        client.auth.DeviceSessionStore.noop());
                m.acceptSession(AuthResponse.ok("OK", new common.auth.AuthUser(1, "test", "User 1", null),
                        token(1), java.time.Instant.now().plusSeconds(120).toString()));
                m.lobby();
                stage.show();
                var root = stage.getScene().getRoot();
                root.applyCss();
                root.layout();
                var name = (javafx.scene.control.Button) root.lookup("#room-home");
                assertEquals("", name.getText());
                assertNotNull(name.getGraphic());
                assertFalse(name.isWrapText());
                assertTrue(name.getWidth() >= Math.floor(name.prefWidth(-1)));
                assertEquals(1, root.lookupAll(".window-title-bar").size());
                assertNotNull(root.lookup("#window-close"));
                assertNull(root.lookup("#workspace-add-room"));
                assertFalse(root.lookup("#room-add").isVisible());
                assertFalse(root.lookup("#room-add").isManaged());
                for (int width : List.of(960, 1280)) {
                    root.resize(width, 760);
                    root.layout(); // Propagate the new width before resolving :compact styles.
                    root.applyCss();
                    root.layout();
                    var nav = root.lookup(".desktop-nav");
                    var first = nav.lookup(".tab-link.current");
                    var brand = (javafx.scene.control.Label) nav.lookup(".brand-text");
                    assertEquals("MiniMeeting", brand.getText());
                    assertTrue(brand.getWidth() >= Math.floor(brand.prefWidth(-1)));
                    assertTrue(brand.localToScene(brand.getBoundsInLocal()).getMaxX()
                            < first.localToScene(first.getBoundsInLocal()).getMinX());
                    var account = nav.lookup(".menu-button");
                    for (var link : nav.lookupAll(".tab-link"))
                        assertTrue(link.localToScene(link.getBoundsInLocal()).getMaxX()
                                < account.localToScene(account.getBoundsInLocal()).getMinX());
                }
                root.resize(stage.getScene().getWidth(), stage.getScene().getHeight());
                return m;
            });
            try {
                var codes = new ArrayList<String>();
                for (String name : List.of("Room A", "Room B")) {
                    var ready = new CompletableFuture<String>();
                    fx(() -> {
                        manager.requestCreateRoom(name, "", false, room -> {
                            try {
                                manager.preJoin(room);
                                ready.complete(room.code());
                            } catch (Throwable failure) { ready.completeExceptionally(failure); }
                        }, ready::completeExceptionally);
                        return null;
                    });
                    codes.add(ready.get(15, TimeUnit.SECONDS));
                    for (int i = 0; i < 100 && !fx(() -> {
                        var root = manager.stage().getScene().getRoot();
                        root.applyCss();
                        var enter = root.lookup("#enter-meeting");
                        return enter != null && !enter.isDisabled();
                    }); i++) Thread.sleep(50);
                    fx(() -> {
                        var root = manager.stage().getScene().getRoot();
                        var enter = (javafx.scene.control.Button) root.lookup("#enter-meeting");
                        assertFalse(enter.isDisabled());
                        enter.fire();
                        root.applyCss();
                        assertNotNull(root.lookup("#meeting-video-area"));
                        assertEquals(1, root.lookupAll(".window-title-bar").size());
                        assertNotNull(root.lookup("#window-maximize"));
                        assertNull(root.lookup(".meeting-top"));
                        root.layout();
                        assertNull(root.lookup("#copy-room-link"));
                        ((javafx.scene.control.Button) root.lookup("#meeting-whiteboard")).fire();
                        root.applyCss();
                        root.layout();
                        var bar = root.lookup(".window-title-bar");
                        var heading = root.lookup(".board-heading");
                        assertNotNull(heading);
                        assertTrue(heading.localToScene(heading.getLayoutBounds()).getMinY()
                                >= bar.localToScene(bar.getLayoutBounds()).getMaxY());
                        assertNotNull(heading.lookup("#board-reset"));
                        ((javafx.scene.control.Button) heading.lookup("#board-close")).fire();
                        root.layout();
                        assertNotNull(root.lookup("#room-tab-" + codes.getLast()));
                        assertEquals("", ((javafx.scene.control.Button) root.lookup("#room-home")).getText());
                        ((javafx.scene.control.Button) root.lookup("#room-home")).fire();
                        return null;
                    });
                    for (int i = 0; i < 100 && !fx(() -> manager.stage().getScene().lookup("#join-room-identifier") != null); i++)
                        Thread.sleep(50);
                    assertTrue(fx(() -> manager.stage().getScene().lookup("#join-room-identifier") != null));
                    fx(() -> {
                        var scene = manager.stage().getScene();
                        var tab = (javafx.scene.control.Button) scene.lookup("#room-tab-" + codes.getLast());
                        var preview = (javafx.scene.image.ImageView) tab.getTooltip().getGraphic().lookup("#room-preview-image");
                        var tip = tab.getTooltip();
                        tip.show(tab, 100, 100);
                        try {
                            assertTrue(tip.isShowing());
                            assertNotNull(preview.getImage());
                        } finally {
                            tip.hide();
                        }
                        assertTrue(preview.getImage().getWidth() <= 289);
                        assertNotNull(scene.lookup("#join-room-identifier"));
                        return null;
                    });
                }
                assertTrue(fx(() -> manager.focusExistingRoom(codes.getFirst())));
                fx(() -> {
                    var root = manager.stage().getScene().getRoot();
                    root.applyCss();
                    assertNotNull(root.lookup("#meeting-video-area"));
                    for (var code : codes) assertNotNull(root.lookup("#room-tab-" + code));
                    return null;
                });
            } finally {
                fx(() -> { manager.shutdown(); manager.stage().hide(); return null; });
            }
        }
    }

    @Test void concurrentTabsKeepIndependentRoomTicketsAndReleaseOneSlot() throws Exception {
        String url = "jdbc:h2:mem:tabs_" + UUID.randomUUID() + ";MODE=MySQL;DATABASE_TO_UPPER=false;DB_CLOSE_DELAY=-1";
        ConnectionProvider connections = () -> DriverManager.getConnection(url);
        schema(connections);
        var user = new SessionValidator(connections, Clock.systemUTC()).validate(token(1)).orElseThrow();
        try (var rooms = new RoomService(new RoomRepository(connections), Clock.systemUTC(),
                "tabs-test", new byte[32], event -> {})) {
            rooms.start();
            var opened = new ArrayList<common.meeting.RoomSnapshot>();
            for (int i = 0; i < 6; i++) {
                var room = rooms.create(user, UUID.randomUUID().toString(),
                        new common.meeting.CreateRoomParams("Room " + i, "", 2, false, "PERSONAL"));
                opened.add(room);
                if (i < 5) rooms.join(user, "tab-" + i, 1, UUID.randomUUID().toString(),
                        room.roomId(), room.joinCode(), "", false, false);
            }
            var first = opened.getFirst();
            var last = opened.getLast();
            assertEquals("ALREADY_JOINED", assertThrows(RoomException.class, () -> rooms.join(user,
                    "duplicate", 1, UUID.randomUUID().toString(), first.roomId(), first.joinCode(), "", false, false)).code());
            assertEquals("ROOM_TAB_LIMIT", assertThrows(RoomException.class, () -> rooms.join(user,
                    "tab-5", 1, UUID.randomUUID().toString(), last.roomId(), last.joinCode(), "", false, false)).code());
            assertThrows(RoomException.class, () -> rooms.assertMember("tab-1", first.roomId()));
            rooms.leave("tab-2", "TU_ROI");
            rooms.join(user, "tab-5", 1, UUID.randomUUID().toString(),
                    last.roomId(), last.joinCode(), "", false, false);
            rooms.assertMember("tab-0", first.roomId());
            rooms.assertMember("tab-5", last.roomId());
        }
    }
    private static final Gson JSON = new Gson();

    @Test void sfuPagesRequireCurrentAdminRightsAndDesktopTransport() throws Exception {
        String url = "jdbc:h2:mem:sfu_" + UUID.randomUUID() + ";MODE=MySQL;DATABASE_TO_UPPER=false;DB_CLOSE_DELAY=-1";
        ConnectionProvider connections = () -> DriverManager.getConnection(url);
        schema(connections);
        try (var db = connections.getConnection(); var sql = db.createStatement()) {
            server.admin.AdminEffectsTest.schema(db);
            sql.execute("CREATE TABLE Quan_Tri_Vien(Ma_Nguoi_Dung BIGINT PRIMARY KEY)");
            sql.execute("INSERT INTO Quan_Tri_Vien VALUES (1), (2)");
            sql.execute("CREATE TABLE MMR_Admin_Settings(Id INT PRIMARY KEY,Revision BIGINT,Data_Json TEXT)");
            sql.execute("INSERT INTO MMR_Admin_Settings VALUES (1,0,'{}'),(2,0,'{}')");
            sql.execute("CREATE TABLE MMR_Admin_Log(Actor BIGINT,Action_Name VARCHAR(64),Detail VARCHAR(700))");
            sql.execute("CREATE TABLE MMR_Server_Control(Node_ID VARCHAR(64) PRIMARY KEY,Paused BOOLEAN,Revision BIGINT)");
            sql.execute("INSERT INTO MMR_Server_Control VALUES ('backend',false,0)");
            sql.execute("""
                    CREATE TABLE MMR_Feedback(Id BIGINT AUTO_INCREMENT PRIMARY KEY,Owner_Id BIGINT,Kind VARCHAR(20),
                        Detail VARCHAR(1500),Image_Data TEXT,State VARCHAR(16) DEFAULT 'OPEN',Reply VARCHAR(600),
                        Created_At TIMESTAMP DEFAULT CURRENT_TIMESTAMP)
                    """);
            sql.execute("""
                    CREATE TABLE May_Chu_SFU(Ma_SFU VARCHAR(64) PRIMARY KEY, Ten_SFU VARCHAR(100),
                        Dia_Chi_Noi_Bo VARCHAR(253), Cong_Dieu_Khien INT, Dia_Chi_Public VARCHAR(253),
                        Trang_Thai VARCHAR(20), Bang_Thong_Toi_Da_Mbps INT, Lan_Kiem_Tra_Cuoi TIMESTAMP)
                    """);
            sql.execute("INSERT INTO May_Chu_SFU(Ma_SFU,Ten_SFU) VALUES ('a','A'), ('b','B')");
            sql.execute("""
                    CREATE TABLE Phan_Bo_Phong_SFU(Ma_Phan_Bo BIGINT PRIMARY KEY, Ma_Phong BIGINT,
                        Ma_SFU VARCHAR(64), Thoi_Gian_Bat_Dau TIMESTAMP, Thoi_Gian_Ket_Thuc TIMESTAMP)
                    """);
            sql.execute("INSERT INTO Phong_Hop(Ma_Phong,Ten_Phong) VALUES (1,'Room')");
            sql.execute("""
                    INSERT INTO Phan_Bo_Phong_SFU SELECT X, 1, 'a', CURRENT_TIMESTAMP,
                        CASE WHEN X < 52 THEN CURRENT_TIMESTAMP END FROM SYSTEM_RANGE(1,52)
                    """);
        }
        support.FxTestSupport.start();
        var tls = WebTestSupport.serverTls(directory);
        var clientTls = WebTestSupport.clientTls();
        try (var rooms = new RoomService(new RoomRepository(connections), Clock.systemUTC(), "sfu-test",
                    new byte[32], event -> {});
             var handler = new MeetingHandler(rooms);
             var signaling = new SignalingServer(tls, new InetSocketAddress("127.0.0.1", 0),
                     new SessionValidator(connections, Clock.systemUTC()), handler, rooms.serverEpoch(), SignalingServer.Options.defaults());
             var wss = new WebSignalServer(tls, new InetSocketAddress("127.0.0.1", 0), signaling,
                     new WebOrigins("https://meeting.test"), SignalWire.DEFAULT_MAX_BYTES);
             var http = HttpClient.newBuilder().sslContext(clientTls).build()) {
            rooms.start();
            handler.startAdmin(signaling);
            signaling.start();
            wss.startAndAwait();
            try (var web = new Browser(http, wss.getPort(), token(1));
                 var desktop = new client.meeting.MeetingSession(token(2), java.time.Instant.now().plusSeconds(120),
                         listener -> new SignalingClient(new SignalingClient.Settings("localhost", signaling.port(),
                                 directory.resolve("unused.cer"), SignalWire.DEFAULT_MAX_BYTES), clientTls, listener))) {
                assertEquals("ADMIN_REQUIRED", assertThrows(SignalException.class,
                        () -> web.request("ADMIN_SFU_LIST", null, obj())).code());
                assertEquals("ADMIN_REQUIRED", assertThrows(SignalException.class,
                        () -> web.request("ADMIN_PURGE", null, obj())).code());
                assertFalse(web.request("APP_PROFILE", null, obj()).has("admin"));
                var pause = obj("id", "backend", "paused", true, "revision", 0);
                assertEquals("ADMIN_REQUIRED", assertThrows(SignalException.class,
                        () -> web.request("ADMIN_ADMISSION", null, pause)).code());
                var paused = desktop.applicationRequest("ADMIN_ADMISSION", pause).get(8, TimeUnit.SECONDS);
                assertTrue(paused.getAsJsonObject("hosts").getAsJsonObject("backend").get("manual").getAsBoolean());
                assertEquals("BACKEND_DRAINING", assertThrows(RoomException.class,
                        () -> rooms.fleet().requireJoin("room")).code());
                assertThrows(java.util.concurrent.ExecutionException.class,
                        () -> desktop.applicationRequest("ADMIN_ADMISSION", pause).get(8, TimeUnit.SECONDS));
                var resumed = desktop.applicationRequest("ADMIN_ADMISSION", obj("id", "backend", "paused", false, "revision", 1))
                        .get(8, TimeUnit.SECONDS).getAsJsonObject("hosts").getAsJsonObject("backend");
                assertFalse(resumed.get("manual").getAsBoolean());
                assertEquals(2, resumed.get("revision").getAsInt());
                assertTrue(desktop.applicationRequest("APP_PROFILE", obj()).get(8, TimeUnit.SECONDS).get("admin").getAsBoolean());
                var filterPage = obj("kind", "FILTER", "offset", 0);
                assertEquals("ADMIN_REQUIRED", assertThrows(SignalException.class,
                        () -> web.request("ADMIN_EFFECT_LIST", null, filterPage)).code());
                var empty = desktop.applicationRequest("ADMIN_EFFECT_LIST", filterPage).get(8, TimeUnit.SECONDS);
                assertTrue(empty.getAsJsonArray("items").isEmpty());
                desktop.applicationRequest("ADMIN_EFFECT_CHANGE", obj("op", "SAVE", "kind", "FILTER",
                        "name", "Nắng", "visible", true, "revision", empty.get("revision"),
                        "options", obj("warmth", 52))).get(8, TimeUnit.SECONDS);
                var filters = desktop.applicationRequest("ADMIN_EFFECT_LIST", filterPage).get(8, TimeUnit.SECONDS);
                assertEquals("Nắng", filters.getAsJsonArray("items").get(0).getAsJsonObject().get("name").getAsString());
                assertTrue(web.request("EFFECT_PAGE", null, filterPage).getAsJsonArray("items").isEmpty());
                var preview = desktop.applicationRequest("ADMIN_SYNC_PREVIEW", obj()).get(8, TimeUnit.SECONDS);
                assertEquals("ADMIN_REQUIRED", assertThrows(SignalException.class,
                        () -> web.request("ADMIN_SYNC", null, preview)).code());
                String logo = client.UI.admin.LogoImageTest.preparedLogo(directory);
                desktop.applicationRequest("ADMIN_SAVE", obj("revision", 0, "name", "Họp chung", "logo", logo,
                        "theme", "DARK", "faq", "Cách tham gia", "FPS", 24, "FILE_BACKUP", 1)).get(8, TimeUnit.SECONDS);
                var beforePublish = web.request("APP_PROFILE", null, obj());
                assertFalse(beforePublish.has("name"));
                assertFalse(beforePublish.has("logo"));
                assertEquals(logo, desktop.applicationRequest("ADMIN_DRAFT", obj())
                        .get(8, TimeUnit.SECONDS).get("logo").getAsString());
                var stale = assertThrows(ExecutionException.class,
                        () -> desktop.applicationRequest("ADMIN_SYNC", preview).get(8, TimeUnit.SECONDS));
                assertEquals("STALE_SETTINGS", assertInstanceOf(SignalException.class, stale.getCause()).code());
                var current = desktop.applicationRequest("ADMIN_SYNC_PREVIEW", obj()).get(8, TimeUnit.SECONDS);
                var desktopProfile = new java.util.concurrent.CompletableFuture<JsonObject>();
                desktop.onApplicationChange(desktopProfile::complete);
                var effectsChanged = new java.util.concurrent.CompletableFuture<Void>();
                desktop.effectRevisionProperty().addListener(c -> effectsChanged.complete(null));
                desktop.applicationRequest("ADMIN_SYNC", current).get(8, TimeUnit.SECONDS);
                var profile = web.nextEvent("APP_CHANGED");
                assertEquals(logo, profile.get("logo").getAsString());
                assertEquals("DARK", profile.get("theme").getAsString());
                assertEquals("Cách tham gia", profile.get("faq").getAsString());
                assertEquals(24, profile.get("FPS").getAsInt());
                assertEquals(profile, desktopProfile.get(8, TimeUnit.SECONDS));
                assertEquals(1, profile.get("FILE_BACKUP").getAsInt());
                assertEquals(desktop.serverFiles(), desktop.fileBackup());
                assertNotNull(web.nextEvent("EFFECTS_CHANGED"));
                effectsChanged.get(8, TimeUnit.SECONDS);
                assertEquals("Họp chung", web.request("APP_PROFILE", null, obj()).get("name").getAsString());
                assertEquals("Nắng", web.request("EFFECT_PAGE", null, filterPage)
                        .getAsJsonArray("items").get(0).getAsJsonObject().get("name").getAsString());
                assertTrue(desktop.applicationRequest("ADMIN_SYNC_PREVIEW", obj())
                        .get(8, TimeUnit.SECONDS).getAsJsonArray("changes").isEmpty());
                int size = empty.get("chunkBytes").getAsInt();
                var chunk = obj("offset", 0, "data", Base64.getEncoder().encodeToString(new byte[size]));
                assertEquals("ADMIN_REQUIRED", assertThrows(SignalException.class,
                        () -> web.request("ADMIN_EFFECT_CHUNK", null, obj("offset", 0, "data", "YQ=="))).code());
                var ack = desktop.applicationRequest("ADMIN_EFFECT_CHUNK", chunk).get(8, TimeUnit.SECONDS);
                assertEquals(36, ack.get("upload").getAsString().length());
                web.request("FEEDBACK_NEW", null, obj("kind", "HELP", "detail", "Question"));
                var response = obj("id", 1, "state", "DONE", "reply", "Answer");
                desktop.applicationRequest("ADMIN_REPLY", response).get(8, TimeUnit.SECONDS);
                desktop.applicationRequest("ADMIN_REPLY", response).get(8, TimeUnit.SECONDS);
                assertEquals("Answer", web.request("MY_FEEDBACK", null, obj()).getAsJsonArray("items")
                        .get(0).getAsJsonObject().get("reply").getAsString());
                try (var db = connections.getConnection(); var sql = db.createStatement();
                        var notices = sql.executeQuery("SELECT COUNT(*) FROM MMR_Thong_Bao WHERE Owner_Id=1 AND Kind='SUPPORT'")) {
                    assertTrue(notices.next());
                    assertEquals(1, notices.getInt(1));
                }
                var nodes = desktop.adminSfuList(null).get(8, TimeUnit.SECONDS).getAsJsonArray("items");
                assertEquals(2, nodes.size());
                assertEquals(1, nodes.get(0).getAsJsonObject().get("activeRooms").getAsInt());
                assertEquals(0, nodes.get(1).getAsJsonObject().get("activeRooms").getAsInt());
                assertEquals(1, desktop.adminSfuList("a").get(8, TimeUnit.SECONDS).getAsJsonArray("items").size());
                var active = desktop.adminSfuAllocations(null, true, null).get(8, TimeUnit.SECONDS);
                assertEquals(1, active.getAsJsonArray("items").size());
                assertFalse(active.get("hasMore").getAsBoolean());
                var first = desktop.adminSfuAllocations("a", false, null).get(8, TimeUnit.SECONDS);
                assertTrue(first.get("hasMore").getAsBoolean());
                assertEquals(50, first.getAsJsonArray("items").size());
                long cursor = first.getAsJsonArray("items").get(49).getAsJsonObject().get("allocationId").getAsLong();
                assertEquals(3, cursor);
                var last = desktop.adminSfuAllocations("a", false, cursor).get(8, TimeUnit.SECONDS);
                assertFalse(last.get("hasMore").getAsBoolean());
                assertEquals(2, last.getAsJsonArray("items").size());
                assertEquals(2, last.getAsJsonArray("items").get(0).getAsJsonObject().get("allocationId").getAsLong());
                assertTrue(desktop.adminSfuAllocations("b", true, null).get(8, TimeUnit.SECONDS).getAsJsonArray("items").isEmpty());
                try (var db = connections.getConnection(); var sql = db.createStatement()) {
                    sql.execute("DELETE FROM Quan_Tri_Vien WHERE Ma_Nguoi_Dung = 2");
                }
                var revoked = assertThrows(ExecutionException.class,
                        () -> desktop.applicationRequest("ADMIN_LIVE", obj()).get(8, TimeUnit.SECONDS));
                assertEquals("ADMIN_REQUIRED", assertInstanceOf(SignalException.class, revoked.getCause()).code());
                var revokedEffects = assertThrows(ExecutionException.class,
                        () -> desktop.applicationRequest("ADMIN_EFFECT_LIST", filterPage).get(8, TimeUnit.SECONDS));
                assertEquals("ADMIN_REQUIRED", assertInstanceOf(SignalException.class, revokedEffects.getCause()).code());
                var denied = assertThrows(ExecutionException.class,
                        () -> desktop.adminSfuAllocations(null, false, null).get(8, TimeUnit.SECONDS));
                assertEquals("ADMIN_REQUIRED", assertInstanceOf(SignalException.class, denied.getCause()).code());
            }
        }
    }

    @Test void mixedClientsJoinChatApproveRecoverAndTransferHost() throws Exception {
        String url = "jdbc:h2:mem:webrooms_" + UUID.randomUUID() + ";MODE=MySQL;DATABASE_TO_UPPER=false;DB_CLOSE_DELAY=-1";
        ConnectionProvider connections = () -> DriverManager.getConnection(url);
        schema(connections);
        var current = new AtomicReference<SignalingServer>();
        var desktopEvents = new LinkedBlockingQueue<SignalMessage>();
        var tls = WebTestSupport.serverTls(directory);
        var clientTls = WebTestSupport.clientTls();
        try (var rooms = new RoomService(new RoomRepository(connections), Clock.systemUTC(), "web-test",
                    new byte[32], event -> {
                        var server = current.get();
                        if (server != null) server.event(event.recipientConnectionId(), event.type(), event.roomId(),
                                event.revision(), JSON.toJsonTree(event.body()).getAsJsonObject());
                    });
             var handler = new MeetingHandler(rooms, null, connections, null);
             var signaling = new SignalingServer(tls, new InetSocketAddress("127.0.0.1", 0),
                     new SessionValidator(connections, Clock.systemUTC()), handler, rooms.serverEpoch(), SignalingServer.Options.defaults());
             var wss = new WebSignalServer(tls, new InetSocketAddress("127.0.0.1", 0), signaling,
                     new WebOrigins("https://meeting.test"), SignalWire.DEFAULT_MAX_BYTES);
             var api = new ApiServer(tls, new InetSocketAddress("127.0.0.1", 0),
                     new WebOrigins("https://meeting.test"),
                     new ApiRouter(request -> AuthResponse.ok("ok", null, null, null),
                             new SessionValidator(connections, Clock.systemUTC()), rooms, null, null,
                             "wss://meeting.test/signaling"), new StaticFileHandler(directory));
             var auth = new server.AuthServer(tls, new InetSocketAddress("127.0.0.1", 0),
                     request -> AuthResponse.ok("ok", null, null, null), rooms);
             var http = HttpClient.newBuilder().sslContext(clientTls).build();
             var desktop = new SignalingClient(new SignalingClient.Settings("localhost", signaling.port(), directory.resolve("unused.cer"),
                     SignalWire.DEFAULT_MAX_BYTES), clientTls, desktopEvents::add)) {
            rooms.start(); current.set(signaling); signaling.start(); wss.startAndAwait(); api.start();
            auth.start();
            var profile = new client.auth.AuthClient("localhost", auth.port(), clientTls, 5000);
            assertEquals("", profile.avatar("AVATAR_GET", token(1), 1, "", null).get("version").getAsString());
            assertEquals("", post(http, api.port(), 1, "avatar/get", obj()).get("version").getAsString());
            JsonObject created = post(http, api.port(), 1, "rooms", obj("name", "Mixed clients", "pin", "1234", "capacity", 4, "roomType", "DEVELOPMENT"));
            JsonObject room = created.getAsJsonObject("room");
            String roomId = room.get("roomId").getAsString(), code = room.get("joinCode").getAsString();
            try (var host = new Browser(http, wss.getPort(), token(1));
                 var waiting = new Browser(http, wss.getPort(), token(3))) {
                var catalog = host.request("ROOM_CATALOG_WATCH", null, obj("limit", 10));
                assertEquals("DEVELOPMENT", catalog.getAsJsonArray("rooms").get(0).getAsJsonObject().get("roomType").getAsString());
                host.request("ROOM_CATALOG_UNWATCH", null, obj());
                JsonObject joined = host.request("JOIN_ROOM", roomId, obj("joinCode", code, "pin", "1234",
                        "watchBoard", false, "boardViewVersion", 0));
                String self = joined.getAsJsonObject("join").get("selfParticipantId").getAsString();
                long stored = joined.getAsJsonObject("join").getAsJsonObject("room").getAsJsonObject("collaborationRoom").get("id").getAsLong();
                desktop.connect(token(2));
                var effectsCatalog = host.welcome.body().getAsJsonObject("effectCatalog");
                assertEquals(effectsCatalog.toString(), desktop.effectCatalog());
                assertEquals(16, effectsCatalog.getAsJsonArray("filters").size());
                assertFalse(effectsCatalog.toString().contains("samples"));
                var sent = host.request("INVITE_MEMBERS", roomId, obj("emails", "person2@example.org,wrong"));
                assertEquals(1, sent.get("sent").getAsInt());
                assertEquals(1, sent.get("skipped").getAsInt());
                SignalMessage pushed;
                do {
                    pushed = desktopEvents.poll(5, TimeUnit.SECONDS);
                    assertNotNull(pushed);
                } while (!pushed.type().equals("INBOX_CHANGED"));
                assertEquals("INVITATION", pushed.body().get("kind").getAsString());
                assertFalse(pushed.body().has("pin"));
                assertEquals(1, desktop.request("INBOX_SYNC", null, obj()).get(8, TimeUnit.SECONDS)
                        .body().get("unread").getAsInt());
                assertEquals(0, waiting.request("INBOX_SYNC", null, obj()).get("unread").getAsInt());
                var guest = desktop.request("JOIN_ROOM", roomId, obj("joinCode", code, "pin", "1234")).get(8, TimeUnit.SECONDS);
                String guestId = guest.body().getAsJsonObject("join").get("selfParticipantId").getAsString();
                var note = host.request("DOC_SAVE", roomId, obj("revision", 0, "title", "Notes",
                        "format", 1, "text", "A\n- [ ] B"));
                assertTrue(note.get("accepted").getAsBoolean());
                var draft = desktop.request("DOC_GET", roomId, obj()).get(8, TimeUnit.SECONDS).body();
                assertEquals(1, draft.get("revision").getAsInt());
                host.request("DOC_SAVE", roomId, obj("revision", 1, "title", "Notes",
                        "format", 1, "text", "**A**\n- [ ] B"));
                draft.addProperty("text", "A\n- [x] B");
                var merged = desktop.request("DOC_SAVE", roomId, draft).get(8, TimeUnit.SECONDS).body();
                assertTrue(merged.get("accepted").getAsBoolean());
                assertEquals("**A**\n- [x] B", host.request("DOC_GET", roomId, obj()).get("text").getAsString());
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
                desktop.request("RECORDING_PAUSE", roomId, obj()).get(8, TimeUnit.SECONDS);
                assertEquals(guestId, host.request("RECORDING_SYNC", roomId, obj()).getAsJsonArray("paused").get(0).getAsString());
                desktop.request("RECORDING_RESUME", roomId, obj()).get(8, TimeUnit.SECONDS);
                var revoke = host.request("RECORDING_PERMISSION", roomId, obj("targetParticipantId", guestId, "allowed", false));
                assertTrue(revoke.getAsJsonArray("active").isEmpty());
                assertThrows(Exception.class, () -> desktop.request("RECORDING_START", roomId, obj()).get(8, TimeUnit.SECONDS));
                assertEquals(2, host.request("GET_ROOM", roomId, obj()).getAsJsonObject("room").getAsJsonArray("participants").size());
                var stickerGrant = obj("targetParticipantId", guestId, "allowed", true);
                var deniedStickers = assertThrows(ExecutionException.class,
                        () -> desktop.request("SET_STICKERS", roomId, stickerGrant).get(8, TimeUnit.SECONDS));
                assertEquals("HOST_REQUIRED", ((SignalException) deniedStickers.getCause()).code());
                for (boolean allowed : new boolean[]{true, false}) {
                    host.request("SET_STICKERS", roomId, obj("targetParticipantId", guestId, "allowed", allowed));
                    var people = desktop.request("GET_ROOM", roomId, obj()).get(8, TimeUnit.SECONDS)
                            .body().getAsJsonObject("room").getAsJsonArray("participants");
                    assertEquals(allowed, people.asList().stream().map(JsonElement::getAsJsonObject)
                            .filter(p -> guestId.equals(p.get("participantId").getAsString())).findFirst()
                            .orElseThrow().get("stickersAllowed").getAsBoolean());
                }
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
                desktop.request("WB_CURSOR", roomId, obj("x", .25, "y", .75, "participantId", "fake"))
                        .get(8, TimeUnit.SECONDS);
                var pointer = host.nextBoardEvent("WB_CURSOR");
                assertEquals(guestId, pointer.get("participantId").getAsString());
                assertEquals(.25, pointer.get("x").getAsDouble());
                assertFalse(pointer.has("boardRevision"));
                // A delayed close from the previous view must not cancel the new subscription.
                host.request("INTERACTION_SYNC", roomId, obj("boardOnly", true, "includeBoard", false,
                        "watchBoard", false, "boardViewVersion", 1));
                var undo = desktop.request("WB_UNDO", roomId, obj()).get(8, TimeUnit.SECONDS).body();
                assertEquals(undo, host.nextBoardEvent("WB_UNDONE"));
                // Screen ink travels over the same signaling server without touching the board revision.
                var ink = obj("id", "screen-pen", "layer", "screen", "color", "#001122",
                        "width", 3, "pts", List.of(.2, .3, .4, .5));
                host.request("WB_STROKE", roomId, ink);
                var inkEvent = nextEvent(desktopEvents, "SCREEN_ANNOTATION_STROKE");
                assertEquals(self, inkEvent.get("owner").getAsString());
                assertFalse(inkEvent.has("boardRevision"));
                var inkSnapshot = desktop.request("INTERACTION_SYNC", roomId, obj("screenOnly", true))
                        .get(8, TimeUnit.SECONDS).body();
                assertEquals(inkEvent.get("screenRevision"), inkSnapshot.get("screenRevision"));
                assertEquals(1, inkSnapshot.getAsJsonArray("strokes").size());
                var deniedInk = assertThrows(ExecutionException.class, () -> desktop.request("WB_ERASE", roomId,
                        obj("id", "screen-pen", "layer", "screen")).get(8, TimeUnit.SECONDS));
                assertEquals("FORBIDDEN", ((SignalException) deniedInk.getCause()).code());
                host.request("WB_ERASE", roomId, obj("id", "screen-pen", "layer", "screen"));
                assertEquals("screen-pen", nextEvent(desktopEvents, "SCREEN_ANNOTATION_UNDONE").get("id").getAsString());
                var boardAfterInk = host.request("INTERACTION_SYNC", roomId, obj("boardOnly", true));
                assertEquals(undo.get("boardRevision"), boardAfterInk.get("boardRevision"));
                assertTrue(boardAfterInk.getAsJsonArray("strokes").isEmpty());
                // A JavaFX sender's annotation must reach the WebSocket browser unchanged.
                ink.addProperty("id", "desktop-ink");
                desktop.request("WB_STROKE", roomId, ink).get(8, TimeUnit.SECONDS);
                var browserInk = host.nextEvent("SCREEN_ANNOTATION_STROKE");
                assertEquals("desktop-ink", browserInk.get("id").getAsString());
                assertEquals(ink.get("pts"), browserInk.get("pts"));
                assertEquals(guestId, browserInk.get("owner").getAsString());
                desktop.request("WB_ERASE", roomId, obj("id", "desktop-ink", "layer", "screen"))
                        .get(8, TimeUnit.SECONDS);
                assertEquals("desktop-ink", host.nextEvent("SCREEN_ANNOTATION_UNDONE").get("id").getAsString());
                var metadataLoads = new java.util.concurrent.atomic.AtomicInteger();
                rooms.fileListing((userId, storedId) -> {
                    metadataLoads.incrementAndGet();
                    assertEquals(2, CompletableFuture.supplyAsync(rooms::participantCount).get(2, TimeUnit.SECONDS),
                            "A file database read must not hold the global room lock");
                    return List.of();
                });
                String sharedId = UUID.randomUUID().toString();
                server.admin.FilePolicyFixture.enable(1);
                try {
                    var shared = host.request("P2P_RTC_SHARE", roomId, obj("shareId", sharedId, "backup", true,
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
                    desktop.request("P2P_RTC_BACKUP", roomId, obj("fileId", directId)).get(8, TimeUnit.SECONDS);
                    assertEquals(sharedId, host.nextEvent("P2P_RTC_BACKUP").get("shareId").getAsString());
                    host.request("P2P_RTC_UNSHARE", roomId, obj("shareId", sharedId));
                    do { fileDelta = desktopEvents.poll(5, TimeUnit.SECONDS); assertNotNull(fileDelta); }
                    while (!fileDelta.type().equals("FILES_DELTA"));
                    assertEquals("rtc:" + directId, fileDelta.body().getAsJsonArray("removed").get(0).getAsString());
                } finally { server.admin.FilePolicyFixture.clear(); }
                // Test image checks after the first catalog watch, which independently verifies lazy loading.
                rooms.fileListing((userId, storedId) -> List.of(new common.filetransfer.FileMetadata(
                        17, storedId, userId, "Member", "photo.png", "image/png", 160, "a".repeat(64),
                        java.time.Instant.now().toString())));
                assertThrows(SignalException.class, () -> host.request("DOC_SAVE", roomId,
                        obj("revision", 3, "title", "Notes", "text", "![75](mm:9999)")));
                var imageNote = host.request("DOC_SAVE", roomId,
                        obj("revision", 3, "title", "Notes", "text", "![75](mm:17)", "format", 1));
                assertTrue(imageNote.get("accepted").getAsBoolean());
                assertEquals("![75](mm:17)", desktop.request("DOC_GET", roomId, obj())
                        .get(8, TimeUnit.SECONDS).body().get("text").getAsString());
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
                host.request("RECORDING_START", roomId, obj());
                host.socket.abort();
                try (var recovered = new Browser(http, wss.getPort(), token(1))) {
                    var resumed = recovered.request("RESUME_ROOM", roomId, obj("participantId", self));
                    assertEquals(self, recovered.request("RECORDING_SYNC", roomId, obj()).getAsJsonArray("paused").get(0).getAsString());
                    assertEquals(self, recovered.request("RECORDING_RESUME", roomId, obj()).getAsJsonArray("active").get(0).getAsString());
                    recovered.request("RECORDING_STOP", roomId, obj());
                    var restored = recovered.request("INTERACTION_SYNC", roomId, obj("includeBoard", false)).getAsJsonObject("game");
                    for (var field : List.of("revision", "session", "players", "winner", "startsAt", "kind"))
                        assertEquals(replay.get(field), restored.get(field));
                    assertEquals(self, resumed.getAsJsonObject("join").getAsJsonObject("room").get("hostParticipantId").getAsString());
                    recovered.request("LEAVE_ROOM", roomId, obj("successorParticipantId", guestId, "closeRoom", false));
                    var snapshot = desktop.request("GET_ROOM", roomId, obj()).get(8, TimeUnit.SECONDS).body().getAsJsonObject("room");
                    assertEquals(guestId, snapshot.get("hostParticipantId").getAsString());
                    desktop.request("LEAVE_ROOM", roomId, obj("closeRoom", true)).get(8, TimeUnit.SECONDS);
                    var recent = recovered.request("ROOM_CATALOG_WATCH", null, obj("recent", true))
                            .getAsJsonArray("rooms").get(0).getAsJsonObject();
                    assertEquals(0, recent.get("people").getAsInt());
                    assertEquals(3, recent.get("participantCount").getAsInt());
                    assertTrue(recent.has("recentAt"));
                    var names = new HashSet<String>();
                    for (var person : recent.getAsJsonArray("participants")) {
                        assertEquals(Set.of("displayName", "userId"), person.getAsJsonObject().keySet());
                        names.add(person.getAsJsonObject().get("displayName").getAsString());
                    }
                    assertEquals(Set.of("User 1", "User 2", "User 3"), names);
                    assertTrue(rooms.avatarVisible(1, 2));
                    assertFalse(rooms.avatarVisible(1, 4));
                    recovered.request("ROOM_CATALOG_UNWATCH", null, obj());
                    assertFalse(rooms.avatarVisible(1, 2));
                }
            }
            support.FxTestSupport.start();
            try (var ownerFlow = new client.meeting.MeetingSession(token(1), java.time.Instant.now().plusSeconds(120),
                        listener -> new SignalingClient(new SignalingClient.Settings("localhost", signaling.port(),
                                directory.resolve("unused.cer"), SignalWire.DEFAULT_MAX_BYTES), clientTls, listener));
                 var guestFlow = new client.meeting.MeetingSession(token(3), java.time.Instant.now().plusSeconds(120),
                        listener -> new SignalingClient(new SignalingClient.Settings("localhost", signaling.port(),
                                directory.resolve("unused.cer"), SignalWire.DEFAULT_MAX_BYTES), clientTls, listener))) {
                var preview = ownerFlow.create(new common.meeting.CreateRoomParams("Desktop lifecycle", "1234", 4, false, "SOCIAL"))
                        .get(8, TimeUnit.SECONDS);
                var joined = ownerFlow.join(false, false).get(8, TimeUnit.SECONDS);
                assertEquals(preview.roomId(), joined.roomId());
                assertEquals("1234", ownerFlow.viewRoomPin(preview.joinCode()).get(8, TimeUnit.SECONDS));
                post(http, api.port(), 1, "room-control", obj("action", "ROOM_SETTINGS",
                        "roomId", joined.collaborationRoom().id(), "ticket", ownerFlow.selfParticipantId(), "approval", true));
                ownerFlow.invite("person3@example.org;PERSON3@example.org,unknown@example.org")
                        .get(8, TimeUnit.SECONDS);
                var inbox = rooms.inbox().page(3, 0);
                assertEquals(1, inbox.get("unread").getAsInt());
                var item = inbox.getAsJsonArray("items").get(0).getAsJsonObject();
                String invitation = item.get("invitationId").getAsString();
                var other = new SessionValidator(connections, Clock.systemUTC()).validate(token(2)).orElseThrow();
                assertEquals("HOST_REQUIRED", assertThrows(RoomException.class,
                        () -> rooms.viewRoomPin(other, preview.joinCode())).code());
                assertEquals("INVITATION_EXPIRED", assertThrows(RoomException.class,
                        () -> rooms.lookup(other, preview.joinCode(), "", invitation)).code());
                assertEquals("WRONG_PIN", assertThrows(RoomException.class,
                        () -> rooms.lookup(other, preview.joinCode(), "")).code());
                guestFlow.lookup(preview.joinCode(), "", invitation).get(8, TimeUnit.SECONDS);
                assertEquals(1, rooms.participantCount(), "Preview must not join or consume a seat");
                assertEquals(1, rooms.inbox().page(3, 0).get("unread").getAsInt());
                guestFlow.updateInbox(item.get("id").getAsLong(), false).get(8, TimeUnit.SECONDS);
                assertEquals(0, rooms.inbox().page(3, 0).get("unread").getAsInt());
                var guestRoom = guestFlow.join(false, false).get(8, TimeUnit.SECONDS);
                assertEquals(2, guestRoom.participants().size());
                assertThrows(ExecutionException.class, () ->
                        guestFlow.invite("person2@example.org").get(8, TimeUnit.SECONDS));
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
                var afterReopen = ownerFlow.join(false, false).get(8, TimeUnit.SECONDS);
                assertEquals(reopened.roomId(), afterReopen.roomId());
                assertEquals(common.meeting.RoomType.SOCIAL, afterReopen.roomType());
                var invited = new SessionValidator(connections, Clock.systemUTC()).validate(token(3)).orElseThrow();
                assertEquals("INVITATION_EXPIRED", assertThrows(RoomException.class,
                        () -> rooms.lookup(invited, preview.joinCode(), "", invitation)).code());
                assertEquals("INVITATION_EXPIRED", assertThrows(RoomException.class,
                        () -> rooms.join(invited, "connection-invited", 1, UUID.randomUUID().toString(),
                                reopened.roomId(), preview.joinCode(), "", false, false, invitation)).code());
                rooms.inbox().update(2, item.get("id").getAsLong(), true);
                assertEquals(1, rooms.inbox().page(3, 0).getAsJsonArray("items").size());
                rooms.inbox().update(3, 0, true);
                assertEquals(0, rooms.inbox().page(3, 0).getAsJsonArray("items").size());
                ownerFlow.leave(null, true).get(8, TimeUnit.SECONDS);
                assertEquals("INVALID_ROOM", assertThrows(RoomException.class, () ->
                        rooms.create(other, UUID.randomUUID().toString(),
                                new common.meeting.CreateRoomParams("Oversized pair", "", 3, false, "PERSONAL"))).code());
                var noPin = rooms.create(other, UUID.randomUUID().toString(),
                        new common.meeting.CreateRoomParams("No PIN", "", 2, false, "PERSONAL"));
                rooms.join(other, "other-owner", 1, UUID.randomUUID().toString(),
                        noPin.roomId(), noPin.joinCode(), "", false, false);
                assertEquals(noPin.roomId(), rooms.lookup(invited, noPin.joinCode(), "").roomId());
                var guestInOpenRoom = rooms.join(invited, "invitee", 1, UUID.randomUUID().toString(),
                        noPin.roomId(), noPin.joinCode(), "", false, false);
                assertEquals(2, rooms.participantCount());
                rooms.invite("other-owner", noPin.roomId(), "person3@example.org");
                var grant = rooms.inbox().page(3, 0).getAsJsonArray("items").get(0)
                        .getAsJsonObject().get("invitationId").getAsString();
                assertEquals(noPin.roomId(), rooms.lookup(invited, noPin.joinCode(), "", grant).roomId());
                var third = new SessionValidator(connections, Clock.systemUTC()).validate(token(1)).orElseThrow();
                rooms.invite("other-owner", noPin.roomId(), "person1@example.org");
                String extraGrant = rooms.inbox().page(1, 0).getAsJsonArray("items").get(0)
                        .getAsJsonObject().get("invitationId").getAsString();
                assertEquals("ROOM_FULL", assertThrows(RoomException.class,
                        () -> rooms.join(third, "third", 1, UUID.randomUUID().toString(), noPin.roomId(),
                                noPin.joinCode(), "", false, false, extraGrant)).code());
                rooms.kick("other-owner", guestInOpenRoom.selfParticipantId());
                assertEquals("INVITATION_EXPIRED", assertThrows(RoomException.class,
                        () -> rooms.lookup(invited, noPin.joinCode(), "", grant)).code());
            }
        } finally {
            try (var connection = connections.getConnection(); var sql = connection.createStatement()) { sql.execute("DROP ALL OBJECTS"); }
        }
    }
    private static JsonObject nextEvent(LinkedBlockingQueue<SignalMessage> events, String type) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(8);
        for (long remaining; (remaining = deadline - System.nanoTime()) > 0;) {
            var event = events.poll(remaining, TimeUnit.NANOSECONDS);
            if (event == null) break;
            if (event.type().equals(type)) return event.body();
        }
        fail("Missing signaling event: " + type);
        return null;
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
    public static void schema(ConnectionProvider connections) throws Exception {
        schema(connections, 3);
    }
    static void schema(ConnectionProvider connections, int users) throws Exception {
        try (var connection = connections.getConnection(); var sql = connection.createStatement()) {
            for (String statement : List.of(
                    "CREATE TABLE Nguoi_Dung(Ma_Nguoi_Dung BIGINT PRIMARY KEY,Ten_Hien_Thi VARCHAR(100),Trang_Thai VARCHAR(20))",
                    "CREATE TABLE Phien_Dang_Nhap(Ma_Phien BIGINT PRIMARY KEY,Ma_Nguoi_Dung BIGINT,Token_Bam VARCHAR(43),Het_Han_Luc TIMESTAMP,Thu_Hoi_Luc TIMESTAMP)",
                    "CREATE TABLE Phong_Hop(Ma_Phong BIGINT AUTO_INCREMENT PRIMARY KEY,Ma_Phong_Tham_Gia VARCHAR(20) UNIQUE,Ten_Phong VARCHAR(100),Ma_PIN_Bam VARCHAR(255),Ma_Chu_Phong BIGINT,Trang_Thai VARCHAR(20),Da_Khoa BOOLEAN,So_Nguoi_Toi_Da INT,Ma_Loai_Phong INT DEFAULT 1,Ngay_Tao TIMESTAMP,Ngay_Dong TIMESTAMP)",
                    "CREATE TABLE Thanh_Vien_Phong(Ma_Thanh_Vien_Phong BIGINT AUTO_INCREMENT PRIMARY KEY,Ma_Phong BIGINT,Ma_Nguoi_Dung BIGINT,Vai_Tro VARCHAR(20),Tham_Gia_Luc TIMESTAMP,Roi_Phong_Luc TIMESTAMP,Ly_Do_Roi VARCHAR(30))",
                    "CREATE TABLE MMR_Phong_Van_Hanh(Ma_Phong BIGINT PRIMARY KEY,Room_Opaque_ID VARCHAR(24),Instance_ID VARCHAR(64),Server_Epoch VARCHAR(24),Ngay_Tao TIMESTAMP,Loai_Phong VARCHAR(16))",
                    "CREATE TABLE MMR_Yeu_Cau_Phong(Ma_Phien BIGINT,Request_ID VARCHAR(64),Operation VARCHAR(32),Body_HMAC BINARY(32),Result_Code VARCHAR(32),Ma_Phong BIGINT,Ma_Thanh_Vien_Phong BIGINT,Participant_Opaque_ID VARCHAR(24),Ngay_Tao TIMESTAMP,Het_Han_Luc TIMESTAMP,PRIMARY KEY(Ma_Phien,Request_ID))",
                    "CREATE TABLE Tin_Nhan(Ma_Tin_Nhan BIGINT AUTO_INCREMENT PRIMARY KEY,Ma_Phong BIGINT)")) sql.execute(statement);
            String features = java.nio.file.Files.readString(Path.of("scripts/011-account-features.sql"))
                    .replaceAll("(?m)^--.*", "").replace(" ENGINE=InnoDB DEFAULT CHARSET=utf8mb4", "")
                    .replace(" ENGINE=InnoDB", "");
            for (String statement : features.split(";")) if (!statement.isBlank()) sql.execute(statement);
            sql.execute("CREATE TABLE Auth_Email_OTP(Email VARCHAR(255), Account_Id BIGINT, Purpose VARCHAR(20), Consumed BOOLEAN)");
            sql.execute("ALTER TABLE Nguoi_Dung ADD Email VARCHAR(255)");
            for (int user = 1; user <= users; user++) {
                sql.execute("INSERT INTO Nguoi_Dung VALUES(" + user + ",'User " + user
                        + "','HOAT_DONG','person" + user + "@example.org')");
                sql.execute("INSERT INTO Auth_Email_OTP VALUES('person" + user
                        + "@example.org'," + user + ",'VERIFIED',TRUE)");
                sql.execute("INSERT INTO Phien_Dang_Nhap VALUES(" + user + "," + user + ",'" + AuthService.tokenHash(token(user)) + "',TIMESTAMP '2099-01-01 00:00:00',NULL)");
            }
        }
    }
}
