package server.web;

import server.api.middleware.WebOrigins;
import server.api.websocket.WebSignalServer;

import client.signalingapi.SignalingClient;
import com.google.gson.*;
import client.media.*;
import client.meeting.MeetingSession;
import server.media.*;
import common.meeting.CreateRoomParams;
import com.sun.net.httpserver.HttpServer;
import dev.onvoid.webrtc.media.video.*;
import java.nio.file.Files;
import java.time.Instant;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import common.signaling.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import server.auth.*;
import server.meeting.*;
import server.signalingapi.*;

import java.net.*;

import java.nio.file.Path;
import java.sql.*;
import java.time.Clock;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

/** Isolated TLS signaling, synthetic camera/mic, production Pion and optionally headless Edge. */
@EnabledIfSystemProperty(named = "mmr.personal", matches = "true")
class PersonalMediaInteropTest {
    @TempDir Path directory;
    private static final Gson JSON = new Gson();
    private final Queue<String> reports = new ConcurrentLinkedQueue<>();
    private final List<Process> children = new ArrayList<>();

    private static final class Camera implements VideoInput {
        final CustomVideoSource source = new CustomVideoSource();
        final ScheduledExecutorService frames = Executors.newSingleThreadScheduledExecutor();
        int count;
        public VideoTrackSource source() { return source; }
        public int width() { return 640; }
        public int height() { return 360; }
        public int fps() { return 20; }
        public void start() {
            frames.scheduleAtFixedRate(() -> {
                var buffer = NativeI420Buffer.allocate(width(), height());
                for (var plane : List.of(buffer.getDataY(), buffer.getDataU(), buffer.getDataV()))
                    while (plane.hasRemaining()) plane.put((byte) (count + plane.position() / 400));
                count++;
                var frame = new VideoFrame(buffer, System.nanoTime());
                try { source.pushFrame(frame); } finally { frame.release(); }
            }, 0, 50, TimeUnit.MILLISECONDS);
        }
        public void close() {
            frames.shutdownNow();
            try { frames.awaitTermination(2, TimeUnit.SECONDS); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
            source.dispose();
        }
    }

    private MeetingSession client(int user, int port) throws Exception {
        var tls = WebTestSupport.clientTls();
        return new MeetingSession(String.valueOf((char) ('A' + user - 1)).repeat(43), Instant.now().plusSeconds(240),
                listener -> new SignalingClient(new SignalingClient.Settings("localhost", port,
                        directory.resolve("unused.cer"), SignalWire.DEFAULT_MAX_BYTES), tls, event -> {
                    // Simulate a sender whose HD screen encoder never starts. Keep real ICE,
                    // SFU forwarding and the browser subscription unchanged.
                    if (Boolean.getBoolean("mmr.screen.lowOnly") && event.type().equals("MEDIA_SOURCES")) {
                        var demands = event.body().getAsJsonObject("demands");
                        if (demands != null && demands.has("SCREEN"))
                            demands.add("SCREEN", JSON.toJsonTree(List.of("low")));
                    }
                    listener.accept(event);
                }),
                session -> new VideoCallController((action, body, id) ->
                        action.equals("DIRECT_ANSWER") && Boolean.getBoolean("mmr.dropAnswer")
                                ? CompletableFuture.completedFuture(new JsonObject()) : session.videoRequest(action, body, id), session::snapshot, session::selfParticipantId,
                        new CameraConsentStore(directory.resolve("cam" + user)), List::of, true,
                        new MicrophoneConsentStore(directory.resolve("mic" + user))));
    }

    private void await(String stage, BooleanSupplier condition) throws Exception {
        for (int i = 0; i < 240; i++) {
            if (condition.getAsBoolean()) return;
            if (reports.stream().anyMatch(v -> v.contains("failure"))) break;
            Thread.sleep(100);
        }
        fail(stage + " " + reports);
    }

    private void start(MeetingSession session) throws Exception {
        var video = session.video();
        video.publishPreparedCamera().get(10, TimeUnit.SECONDS);
        video.audio().access(true).get(5, TimeUnit.SECONDS);
        video.startInput(Camera::new).get(12, TimeUnit.SECONDS);
        video.audio().toggle().get(12, TimeUnit.SECONDS);
    }

    private void browser(int port, int wss, String room, String code, String user) throws Exception {
        var edge = Path.of("C:/Program Files (x86)/Microsoft/Edge/Application/msedge.exe");
        var temp = Files.createTempDirectory(directory, "edge-");
        children.add(new ProcessBuilder(edge.toString(), "--headless=new", "--disable-gpu",
                "--ignore-certificate-errors", "--use-fake-device-for-media-stream", "--use-fake-ui-for-media-stream",
                "--autoplay-policy=no-user-gesture-required", "--user-data-dir=" + temp,
                "http://localhost:" + port + "/?port=" + wss + "&room=" + room + "&code=" + code + "&user=" + user)
                .redirectOutput(ProcessBuilder.Redirect.DISCARD).redirectError(ProcessBuilder.Redirect.DISCARD).start());
    }

    @Test
    @EnabledIfSystemProperty(named = "mmr.cluster", matches = "true")
    void twoLiveSfusRouteIndependentRooms() throws Exception {
        verifyLocalCluster(false);
    }

    @Test
    @EnabledIfSystemProperty(named = "mmr.cluster", matches = "true")
    void twoLiveSfusAllowLocalTestsAboveLoadThresholds() throws Exception {
        verifyLocalCluster(true);
    }

    private void verifyLocalCluster(boolean ignoreLocalLoad) throws Exception {
        support.FxTestSupport.start();
        var processes = new ArrayList<Process>();
        var config = new HashMap<String, String>();
        config.put("media.mode", "external");
        if (ignoreLocalLoad) config.put("media.ignore.local.load", "true");
        try {
            for (String id : List.of("sfu-01", "sfu-02")) {
                var process = new ProcessBuilder(Path.of(".tools/bin/mmr-direct-test.exe").toAbsolutePath().toString());
                var key = new byte[32];
                new java.security.SecureRandom().nextBytes(key);
                var secret = Base64.getUrlEncoder().withoutPadding().encodeToString(key);
                int port;
                try (var socket = new ServerSocket(0)) { port = socket.getLocalPort(); }
                config.put("media." + id + ".url", "http://127.0.0.1:" + port);
                config.put("media." + id + ".secret", secret);
                process.environment().put("MMR_MEDIA_CONTROL_SECRET", secret);
                process.environment().put("MMR_MEDIA_CONTROL_PORT", Integer.toString(port));
                processes.add(process.start());
            }
            String url = "jdbc:h2:mem:cluster_" + UUID.randomUUID() + ";MODE=MySQL;DATABASE_TO_UPPER=false;DB_CLOSE_DELAY=-1";
            ConnectionProvider db = () -> DriverManager.getConnection(url);
            WebRoomInteropTest.schema(db, 5);
            var live = new AtomicReference<SignalingServer>();
            var cluster = new AtomicReference<MediaCluster>();
            try (var rooms = new RoomService(new RoomRepository(db), Clock.systemUTC(), "cluster",
                    new byte[32], e -> {
                        cluster.get().roomEvent(e);
                        live.get().event(e.recipientConnectionId(), e.type(), e.roomId(),
                                e.revision(), JSON.toJsonTree(e.body()).getAsJsonObject());
                    });
                    var media = new MediaCluster(rooms, config::getOrDefault);
                    var handler = new MeetingHandler(rooms, media, db, null);
                    var signaling = new SignalingServer(WebTestSupport.serverTls(directory),
                            new InetSocketAddress("127.0.0.1", 0), new SessionValidator(db, Clock.systemUTC()),
                            handler, rooms.serverEpoch(), SignalingServer.Options.defaults());
                    var a = client(1, signaling.port()); var b = client(2, signaling.port());
                    var c = client(3, signaling.port()); var d = client(4, signaling.port());
                    var e = client(5, signaling.port())) {
                live.set(signaling);
                cluster.set(media);
                rooms.start();
                signaling.start();
                var sample = JsonParser.parseString("{\"cpu\":20,\"ram\":30,\"disk\":15}").getAsJsonObject();
                if (ignoreLocalLoad) sample.addProperty("disk", 82.76);
                rooms.fleet().record("backend", sample);
                for (String id : List.of("sfu-01", "sfu-02"))
                    await(id, () -> rooms.fleet().status().getAsJsonObject(id).get("engine").getAsBoolean());
                var params = new CreateRoomParams("Group", "", 0, false, "MEETING");
                int index = 0;
                for (var pair : List.of(List.of(a,b), List.of(c,d))) {
                    var host = pair.getFirst();
                    var guest = pair.getLast();
                    var room = host.create(params).get(10, TimeUnit.SECONDS);
                    assertEquals("sfu-0" + (++index), rooms.fleet().route(room.roomId()));
                    host.join(false, false).get(10, TimeUnit.SECONDS);
                    guest.lookup(room.joinCode(), "").get(10, TimeUnit.SECONDS);
                    guest.join(false, false).get(10, TimeUnit.SECONDS);
                    guest.video().visibleParticipants(List.of(host.selfParticipantId()), null, "low");
                    start(host);
                    await("video in room " + index, () -> guest.video().frames(host.selfParticipantId()).receivedFrames() > 3);
                }
                if (ignoreLocalLoad) {
                    sample.addProperty("cpu", 96);
                    rooms.fleet().record("backend", sample);
                    var room = e.create(params).get(10, TimeUnit.SECONDS);
                    assertNotNull(rooms.fleet().route(room.roomId()));
                    e.join(false, false).get(10, TimeUnit.SECONDS);
                    return;
                }
                sample.addProperty("cpu", 80);
                rooms.fleet().record("backend", sample);
                assertThrows(ExecutionException.class, () -> e.create(params).get(10, TimeUnit.SECONDS));
                var personal = e.create(new CreateRoomParams("Pair", "", 0, false, "PERSONAL")).get(10, TimeUnit.SECONDS);
                assertNull(rooms.fleet().route(personal.roomId()));
                sample.addProperty("cpu", 92);
                rooms.fleet().record("backend", sample);
                for (var pair : List.of(List.of(a,b), List.of(c,d))) {
                    var frames = pair.getLast().video().frames(pair.getFirst().selfParticipantId());
                    long before = frames.receivedFrames();
                    await("existing stream during drain", () -> frames.receivedFrames() > before + 3);
                }
            }
        } finally {
            for (var process : processes) process.destroyForcibly().waitFor(3, TimeUnit.SECONDS);
        }
    }

    @Test void twoEndpointsAndDirectFailure() throws Exception {
        int port;
        try (var socket = new ServerSocket(0)) { port = socket.getLocalPort(); }
        boolean needsSfu = Boolean.getBoolean("mmr.grid") || Boolean.getBoolean("mmr.social")
                || Boolean.getBoolean("mmr.screen.web");
        var process = new ProcessBuilder(Path.of(".tools/bin/mmr-direct-test.exe").toAbsolutePath().toString());
        var key = new byte[32];
        new java.security.SecureRandom().nextBytes(key);
        var secret = Base64.getUrlEncoder().withoutPadding().encodeToString(key);
        process.environment().put("MMR_MEDIA_CONTROL_SECRET", secret);
        process.environment().put("MMR_MEDIA_CONTROL_PORT", Integer.toString(port));
        var go = needsSfu ? process.start() : null;
        var http = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 8);
        var root = Path.of("web_client/build/personal").toAbsolutePath();
        http.createContext("/", exchange -> {
            try (exchange) {
                var path = exchange.getRequestURI().getPath();
                if (path.equals("/result")) {
                    String message = new String(exchange.getRequestBody().readNBytes(2000));
                    System.out.println("Browser: " + message);
                    reports.add(message);
                    exchange.sendResponseHeaders(204, -1);
                    return;
                }
                var file = root.resolve(path.equals("/") ? "index.html" : path.substring(1)).normalize();
                if (!file.startsWith(root) || !Files.isRegularFile(file)) {
                    exchange.sendResponseHeaders(404, -1);
                    return;
                }
                exchange.getResponseHeaders().set("Content-Type", path.endsWith(".js") || path.endsWith(".mjs") ?
                        "application/javascript" : path.endsWith(".wasm") ? "application/wasm" : "text/html");
                if (path.equals("/meeting_io.js") && Boolean.getBoolean("mmr.personal.turn")) {
                    var js = (Files.readString(file) + """
                            ;window.RTCPeerConnection = class extends window.RTCPeerConnection {
                              constructor(config) { super({...config, iceTransportPolicy:"relay"}); }
                            };
                            """).getBytes(java.nio.charset.StandardCharsets.UTF_8);
                    exchange.sendResponseHeaders(200, js.length);
                    exchange.getResponseBody().write(js);
                    return;
                }
                exchange.sendResponseHeaders(200, Files.size(file));
                Files.copy(file, exchange.getResponseBody());
            }
        });
        http.start();
        try {
            if (!needsSfu) {
                exercise(null, http.getAddress().getPort());
                return;
            }
            VideoEngineClient engine = null;
            for (int i = 0; i < 40 && engine == null; i++)
                try { engine = new VideoEngineClient(port, secret); } catch (Exception e) { Thread.sleep(100); }
            assertNotNull(engine);
            try (VideoEngineClient media = engine) { exercise(media, http.getAddress().getPort()); }
        } finally {
            for (var child : children) {
                var helpers = child.descendants().toList();
                child.destroyForcibly().waitFor(3, TimeUnit.SECONDS);
                for (var helper : helpers) {
                    if (helper.isAlive()) helper.destroyForcibly();
                }
                CompletableFuture.allOf(helpers.stream().map(ProcessHandle::onExit)
                        .toArray(CompletableFuture<?>[]::new)).completeOnTimeout(null, 5, TimeUnit.SECONDS).join();
            }
            http.stop(0);
            if (go != null) go.destroyForcibly().waitFor(3, TimeUnit.SECONDS);
            // Windows can keep Edge database handles open briefly after the process exits.
            if (!children.isEmpty()) Thread.sleep(1000);
        }
    }

    private void measure(VideoEngineClient engine, String room, String label) throws Exception {
        var snapshot = engine.sources(0).getAsJsonObject("rooms").getAsJsonObject(room);
        System.out.println(label + " demands=" + snapshot.get("demands"));
        var member = snapshot.getAsJsonObject("generations").entrySet().iterator().next();
        var state = new JsonObject();
        state.addProperty("operation", "state");
        state.addProperty("room", room);
        state.addProperty("participant", member.getKey());
        state.add("generation", member.getValue());
        long started = System.nanoTime();
        var first = engine.control(state);
        Thread.sleep(3000);
        var last = engine.control(state);
        for (var key : List.of("ingress_bytes", "forwarded_bytes")) {
            long delta = last.get(key).getAsLong() - first.get(key).getAsLong();
            System.out.printf("%s %s %.1f kbps%n", label, key, delta * 8e6 / (System.nanoTime()-started));
            if (label.equals("Direct")) assertEquals(0, delta);
        }
    }

    private void exercise(VideoEngineClient engine, int httpPort) throws Exception {
        support.FxTestSupport.start();
        String url = "jdbc:h2:mem:pairs_" + UUID.randomUUID() + ";MODE=MySQL;DATABASE_TO_UPPER=false;DB_CLOSE_DELAY=-1";
        ConnectionProvider connections = () -> DriverManager.getConnection(url);
        WebRoomInteropTest.schema(connections, 12);
        var current = new AtomicReference<SignalingServer>();
        var adapter = new AtomicReference<VideoCoordinator>();
        var tls = WebTestSupport.serverTls(directory);
        try (var rooms = new RoomService(new RoomRepository(connections), Clock.systemUTC(), "pairs",
                    new byte[32], event -> {
                        if (adapter.get() != null) adapter.get().roomEvent(event);
                        current.get().event(event.recipientConnectionId(), event.type(), event.roomId(),
                                event.revision(), JSON.toJsonTree(event.body()).getAsJsonObject());
                    });
             var coordinator = engine == null ? null : new VideoCoordinator(rooms, engine);
             var handler = new MeetingHandler(rooms, coordinator, connections, null);
             var signaling = new SignalingServer(tls, new InetSocketAddress("127.0.0.1", 0),
                     new SessionValidator(connections, Clock.systemUTC()), handler, rooms.serverEpoch(), SignalingServer.Options.defaults());
             var wss = new WebSignalServer(tls, new InetSocketAddress("127.0.0.1", 0), signaling,
                     new WebOrigins("http://localhost:" + httpPort), SignalWire.DEFAULT_MAX_BYTES);
             var a = client(1, signaling.port()); var b = client(2, signaling.port())) {
            current.set(signaling);
            adapter.set(coordinator);
            rooms.start();
            signaling.start();
            wss.startAndAwait();
            if (Boolean.getBoolean("mmr.grid")) {
                var preview = a.create(new CreateRoomParams("12 seats", "", 50, false, "SOCIAL")).get(10, TimeUnit.SECONDS);
                a.join(false, false).get(10, TimeUnit.SECONDS);
                a.video().publishPreparedCamera().get(5, TimeUnit.SECONDS);
                var publishers = new ArrayList<MeetingSession>();
                try {
                    for (int i = 2; i <= 12; i++) {
                        var sender = client(i, signaling.port());
                        publishers.add(sender);
                        sender.lookup(preview.joinCode(), "").get(10, TimeUnit.SECONDS);
                        sender.join(false, false).get(10, TimeUnit.SECONDS);
                        sender.video().visibleParticipants(List.of(), null);
                        sender.video().startInput(Camera::new).get(15, TimeUnit.SECONDS);
                    }
                    var ids = publishers.stream().map(MeetingSession::selfParticipantId).toList();
                    a.video().visibleParticipants(ids, null, "low");
                    assertEquals(12, rooms.participantCount());
                    await("11 remote cameras", () -> ids.stream().allMatch(id -> a.video().frames(id).receivedFrames() > 2));
                    System.out.println("Grid: 12 joined, 11 live remote videos decoded by one receiver");
                    measure(engine, preview.roomId(), "Grid");
                    a.video().visibleParticipants(ids.subList(0, 5), null);
                    await("unsubscribe", () -> {
                        try {
                            var demands = engine.sources(0).getAsJsonObject("rooms").getAsJsonObject(preview.roomId())
                                    .getAsJsonObject("demands");
                            return demands.entrySet().stream().filter(e -> !e.getValue().getAsJsonArray().isEmpty()).count() == 5;
                        } catch (Exception e) { return false; }
                    });
                } finally {
                    publishers.forEach(MeetingSession::close);
                }
                return;
            }
            if (Boolean.getBoolean("mmr.social")) {
                var social = a.create(new CreateRoomParams("Grid", "", 50, false, "SOCIAL")).get(10, TimeUnit.SECONDS);
                a.join(false, false).get(10, TimeUnit.SECONDS);
                b.lookup(social.joinCode(), "").get(10, TimeUnit.SECONDS);
                b.join(false, false).get(10, TimeUnit.SECONDS);
                var ids = List.of(a.selfParticipantId(), b.selfParticipantId());
                a.video().visibleParticipants(ids, null, "high");
                b.video().visibleParticipants(ids, null, "high");
                start(a);
                start(b);
                for (String layer : List.of("high", "mid", "low")) {
                    a.video().visibleParticipants(ids, null, layer);
                    b.video().visibleParticipants(ids, null, layer);
                    Thread.sleep(2200);
                    measure(engine, social.roomId(), layer);
                    System.out.println(a.video().latestStats() + " " + b.video().latestStats());
                    var box = a.video().frames(b.selfParticipantId());
                    long before = box.receivedFrames();
                    await("grid " + layer, () -> box.receivedFrames() > before + 5);
                    System.out.println("Grid " + layer + " " + a.video().latestStats());
                }
                return;
            }
            if (Boolean.getBoolean("mmr.screen.web")) {
                var room = a.create(new CreateRoomParams("Screen", "", 0, false, "MEETING")).get(10, TimeUnit.SECONDS);
                a.join(false, false).get(10, TimeUnit.SECONDS);
                a.video().publishPreparedCamera().get(5, TimeUnit.SECONDS);
                browser(httpPort, wss.getPort(), room.roomId(), room.joinCode(), "B");
                await("first viewer joined", () -> rooms.participantCount() == 2);
                browser(httpPort, wss.getPort(), room.roomId(), room.joinCode(), "C");
                await("web joined", () -> rooms.participantCount() == 3);
                a.video().startInput(Camera::new).get(12, TimeUnit.SECONDS);
                await("camera before screen", () -> Collections.frequency(reports, "playing VIDEO") == 2);
                a.video().screen().toggleInput(Camera::new).get(10, TimeUnit.SECONDS);
                await("web screen", () -> Collections.frequency(reports, "playing SCREEN") == 2);
                return;
            }
            var preview = a.create(new CreateRoomParams("Pair", "", 2, false, "PERSONAL")).get(10, TimeUnit.SECONDS);
            String id = preview.roomId();
            if (Boolean.getBoolean("mmr.personal.twoBrowsers")) {
                browser(httpPort, wss.getPort(), id, preview.joinCode(), "A");
                await("first browser", () -> rooms.participantCount() == 1);
                browser(httpPort, wss.getPort(), id, preview.joinCode(), "B");
                await("both browsers decode", () -> Collections.frequency(reports, "playing AUDIO") >= 2
                        && Collections.frequency(reports, "playing VIDEO") >= 2);
                assertNull(engine);
                return;
            }
            a.join(false, false).get(10, TimeUnit.SECONDS);
            boolean web = Boolean.getBoolean("mmr.personal.web");
            if (web) browser(httpPort, wss.getPort(), id, preview.joinCode(), "B");
            else {
                b.lookup(preview.joinCode(), "").get(10, TimeUnit.SECONDS);
                b.join(false, false).get(10, TimeUnit.SECONDS);
                start(b);
            }
            await("peer did not join", () -> a.snapshot().participants().size() == 2);
            String other = a.snapshot().participants().stream().map(p -> p.participantId())
                    .filter(p -> !p.equals(a.selfParticipantId())).findFirst().orElseThrow();
            start(a);
            if (Boolean.getBoolean("mmr.dropAnswer")) {
                await("both endpoints notified", () -> a.video().directNoticeProperty().get().contains("rời phòng")
                        && b.video().directNoticeProperty().get().contains("rời phòng"));
                assertEquals(2, rooms.participantCount());
                assertNull(engine);
                return;
            }
            await("inbound video", () -> a.video().frames(other).receivedFrames() > 5);
            await("inbound audio", () -> a.video().audio().receivedSamples() > 4800);
            await("outbound video", () -> web ? reports.contains("playing VIDEO")
                    : b.video().frames(a.selfParticipantId()).receivedFrames() > 5);
            a.video().screen().toggleInput(Camera::new).get(10, TimeUnit.SECONDS);
            await("screen", () -> web ? reports.contains("playing SCREEN")
                    : b.video().screen().frames(a.selfParticipantId()).receivedFrames() > 4);
            var state = a.videoRequest("VIDEO_STATE", new JsonObject(), UUID.randomUUID().toString()).get();
            assertTrue(state.getAsJsonObject("sources").get(other).getAsString().startsWith("d_"), state.toString());
            System.out.println("Direct frames=" + a.video().frames(other).receivedFrames() + " samples=" + a.video().audio().receivedSamples());
            assertNull(engine);
            if (Boolean.getBoolean("mmr.personal.turn"))
                await("TURN notification", () -> reports.contains("TURN") && a.video().directNoticeProperty().get().contains("TURN"));
            a.videoRequest("DIRECT_FAILED", new JsonObject(), UUID.randomUUID().toString()).get();
            await("failure notice", () -> a.video().directNoticeProperty().get().contains("rời phòng")
                    && (web || b.video().directNoticeProperty().get().contains("rời phòng")));
            assertEquals(2, rooms.participantCount());
            a.leave().get(12, TimeUnit.SECONDS);
        }
    }
}
