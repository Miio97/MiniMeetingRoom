package server.web;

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
                        directory.resolve("unused.cer"), SignalWire.DEFAULT_MAX_BYTES), tls, listener),
                session -> new VideoCallController((action, body, id) ->
                        action.equals("DIRECT_ANSWER") && Boolean.getBoolean("mmr.dropAnswer")
                                ? CompletableFuture.completedFuture(new JsonObject()) : session.videoRequest(action, body, id), session::snapshot, session::selfParticipantId,
                        new CameraConsentStore(directory.resolve("cam" + user)), List::of, true,
                        new MicrophoneConsentStore(directory.resolve("mic" + user))));
    }

    private void await(String stage, BooleanSupplier condition) throws Exception {
        for (int i = 0; i < 140; i++) {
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

    @Test void twoEndpointsAndFallback() throws Exception {
        int port;
        try (var socket = new ServerSocket(0)) { port = socket.getLocalPort(); }
        var process = new ProcessBuilder(Path.of(".tools/bin/mmr-direct-test.exe").toAbsolutePath().toString());
        var key = new byte[32];
        new java.security.SecureRandom().nextBytes(key);
        var secret = Base64.getUrlEncoder().withoutPadding().encodeToString(key);
        process.environment().put("MMR_MEDIA_CONTROL_SECRET", secret);
        process.environment().put("MMR_MEDIA_CONTROL_PORT", Integer.toString(port));
        var go = process.start();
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
                exchange.sendResponseHeaders(200, Files.size(file));
                Files.copy(file, exchange.getResponseBody());
            }
        });
        http.start();
        try {
            VideoEngineClient engine = null;
            for (int i = 0; i < 40 && engine == null; i++)
                try { engine = new VideoEngineClient(port, secret); } catch (Exception e) { Thread.sleep(100); }
            assertNotNull(engine);
            try (VideoEngineClient media = engine) { exercise(media, http.getAddress().getPort()); }
        } finally {
            for (var child : children) {
                var helpers = child.descendants().toList();
                helpers.forEach(ProcessHandle::destroy);
                child.destroyForcibly().waitFor(3, TimeUnit.SECONDS);
                for (var helper : helpers) {
                    if (helper.isAlive()) helper.destroyForcibly();
                }
                CompletableFuture.allOf(helpers.stream().map(ProcessHandle::onExit)
                        .toArray(CompletableFuture<?>[]::new)).completeOnTimeout(null, 5, TimeUnit.SECONDS).join();
            }
            http.stop(0);
            go.destroyForcibly().waitFor(3, TimeUnit.SECONDS);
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
                    new byte[32], 50, event -> {
                        adapter.get().roomEvent(event);
                        current.get().event(event.recipientConnectionId(), event.type(), event.roomId(),
                                event.revision(), JSON.toJsonTree(event.body()).getAsJsonObject());
                    });
             var coordinator = new VideoCoordinator(rooms, engine);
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
            var preview = a.create(new CreateRoomParams("Pair", "", 2, false, "PERSONAL")).get(10, TimeUnit.SECONDS);
            String id = preview.roomId();
            if (Boolean.getBoolean("mmr.personal.twoBrowsers")) {
                browser(httpPort, wss.getPort(), id, preview.joinCode(), "A");
                await("first browser", () -> rooms.participantCount() == 1);
                browser(httpPort, wss.getPort(), id, preview.joinCode(), "B");
                await("both browsers decode", () -> Collections.frequency(reports, "playing AUDIO") >= 2
                        && Collections.frequency(reports, "playing VIDEO") >= 2);
                var sources = engine.sources(0).getAsJsonObject("rooms").getAsJsonObject(id).getAsJsonObject("sources");
                for (String kind : List.of("AUDIO", "VIDEO")) {
                    assertEquals(2, sources.getAsJsonObject(kind).size());
                    for (var entry : sources.getAsJsonObject(kind).entrySet())
                        assertTrue(entry.getValue().getAsString().startsWith("d_"));
                }
                await("both browsers relayed", () -> Collections.frequency(reports, "playing AUDIO") >= 4
                        && Collections.frequency(reports, "playing VIDEO") >= 4);
                var relayed = engine.sources(0).getAsJsonObject("rooms").getAsJsonObject(id).getAsJsonObject("sources");
                assertFalse(relayed.toString().contains("d_"));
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
                await("fallback video", () -> a.video().frames(other).receivedFrames() > 5);
                await("fallback audio", () -> a.video().audio().receivedSamples() > 4800);
                var state = a.videoRequest("VIDEO_STATE", new JsonObject(), UUID.randomUUID().toString()).get();
                assertFalse(state.getAsJsonObject("sources").get(other).getAsString().startsWith("d_"));
                System.out.println("Automatic relay after simulated lost answers");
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
            measure(engine, id, "Direct");
            a.videoRequest("DIRECT_RELAY", new JsonObject(), UUID.randomUUID().toString()).get();
            await("relay publications", () -> {
                try {
                    var sources = engine.sources(0).getAsJsonObject("rooms").getAsJsonObject(id).getAsJsonObject("sources");
                    return sources.getAsJsonObject("VIDEO").size() == 2 && sources.getAsJsonObject("AUDIO").size() == 2 &&
                            sources.getAsJsonObject("SCREEN").size() == 1 && !sources.toString().contains("d_");
                } catch (Exception e) { return false; }
            });
            long frames = a.video().frames(other).receivedFrames();
            measure(engine, id, "SFU");
            System.out.println("native=" + a.video().statusProperty().get() + " " + a.video().latestStats());
            await("relayed video", () -> a.video().frames(other).receivedFrames() > frames + 8);
            if (web) {
                await("relayed web screen", () -> Collections.frequency(reports, "playing SCREEN") >= 2);
                await("relayed web camera", () -> Collections.frequency(reports, "playing VIDEO") >= 2);
            } else {
                var viewer = b.video().screen().frames(a.selfParticipantId());
                long previous = viewer.receivedFrames();
                await("relayed screen", () -> viewer.receivedFrames() > previous + 4);
            }
            System.out.println("Relayed frames=" + a.video().frames(other).receivedFrames());
            a.leave().get(12, TimeUnit.SECONDS);
        }
    }
}
