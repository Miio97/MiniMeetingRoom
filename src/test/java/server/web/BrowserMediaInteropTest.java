package server.web;

import client.media.*;
import com.google.gson.*;
import com.sun.net.httpserver.HttpServer;
import dev.onvoid.webrtc.media.video.*;
import javafx.application.Platform;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import server.media.VideoEngineClient;

import java.net.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.*;

/** Real Chromium <-> production Pion <-> JavaFX native media, with synthetic inputs only. */
@EnabledIfSystemProperty(named = "mmr.web.interop", matches = "true")
class BrowserMediaInteropTest {
    @Test void browserAndJavaFxExchangeVp8AndOpusInBothDirections() throws Exception {
        Path root = Path.of("").toAbsolutePath();
        int mediaPort;
        try (var reservation = new java.net.ServerSocket(0)) { mediaPort = reservation.getLocalPort(); }
        String secret = Base64.getUrlEncoder().withoutPadding().encodeToString(new byte[32]);
        var builder = new ProcessBuilder(root.resolve(System.getProperty("mmr.media.binary", ".tools/bin/mmr-video-test.exe")).toString());
        builder.environment().put("MMR_MEDIA_CONTROL_SECRET", secret);
        builder.environment().put("MMR_MEDIA_CONTROL_PORT", Integer.toString(mediaPort));
        builder.environment().remove("MMR_MEDIA_PUBLIC_IP");
        builder.environment().remove("MMR_MEDIA_ICE_SERVERS");
        Path engineLog = Files.createTempFile(root.resolve("target"), "media-interop-", ".log");
        builder.redirectOutput(ProcessBuilder.Redirect.DISCARD).redirectError(engineLog.toFile());
        Process engineProcess = builder.start();
        VideoEngineClient engine = null;
        HttpServer bridge = null;
        Process browserProcess = null;
        Path browserProfile = Files.createTempDirectory("mmr-simulcast-browser-");
        var workers = Executors.newScheduledThreadPool(3);
        var httpWorkers = Executors.newVirtualThreadPerTaskExecutor();
        var nativePeers = new CopyOnWriteArrayList<AutoCloseable>();
        try {
            for (int i = 0; i < 50 && engine == null; i++) {
                try { engine = new VideoEngineClient(mediaPort, secret); }
                catch (Exception notReady) { Thread.sleep(100); }
            }
            assertNotNull(engine, "Pion did not start");
            var ready = new CountDownLatch(1);
            try { Platform.startup(ready::countDown); }
            catch (IllegalStateException alreadyStarted) { ready.countDown(); }
            assertTrue(ready.await(5, TimeUnit.SECONDS));
            final VideoEngineClient media = engine;
            for (String participant : List.of("native", "browser")) media.control(command("renew", participant, "VIDEO", null, null));
            workers.scheduleAtFixedRate(() -> {
                for (String participant : List.of("native", "browser"))
                    try { media.control(command("renew", participant, "VIDEO", null, null)); } catch (Exception ignored) {}
            }, 3, 3, TimeUnit.SECONDS);
            var mailbox = new VideoFrameMailbox(); nativePeers.add(mailbox);
            var receiveMailbox = new VideoFrameMailbox(); nativePeers.add(receiveMailbox);
            var video = new NativeVideoSession(); nativePeers.add(video);
            var source = new CustomVideoSource(); nativePeers.add(source::dispose);
            VideoInput input = new VideoInput() {
                public VideoTrackSource source() { return source; }
                public int width() { return 1280; }
                public int height() { return 720; }
                public int fps() { return 20; }
                public void start() {}
                public void close() {}
            };
            var videoSender = video.publisher(input, mailbox); nativePeers.add(videoSender);
            var microphone = new SyntheticMicrophone();
            var audioSenderOwner = microphone.session(); nativePeers.add(audioSenderOwner);
            var audioReceiverOwner = new NativeAudioSession(true, false, null, null); nativePeers.add(audioReceiverOwner);
            var audioSender = audioSenderOwner.publisher(); nativePeers.add(audioSender);
            String nativeVideoId = UUID.randomUUID().toString(), nativeAudioId = UUID.randomUUID().toString();
            var videoPublish = command("publish", "native", "VIDEO", nativeVideoId, videoSender.offer());
            assertTrue(videoPublish.get("sdp").getAsString().contains("a=simulcast:send"));
            videoPublish.addProperty("simulcast", true);
            videoSender.answer(media.control(videoPublish).get("sdp").getAsString());
            videoSender.layers(Set.of());
            audioSender.answer(media.control(command("publish", "native", "AUDIO", nativeAudioId, audioSender.offer())).get("sdp").getAsString());
            workers.scheduleWithFixedDelay(() -> {
                try {
                    var wanted = new HashSet<String>();
                    media.sources(0).getAsJsonObject("rooms").getAsJsonObject("web-interop")
                            .getAsJsonObject("demands").getAsJsonArray(nativeVideoId)
                            .forEach(layer -> wanted.add(layer.getAsString()));
                    videoSender.layers(wanted);
                } catch (Exception ignored) {}
            }, 500, 500, TimeUnit.MILLISECONDS);
            workers.scheduleAtFixedRate(() -> {
                var buffer = NativeI420Buffer.allocate(1280, 720);
                fill(buffer.getDataY(), (byte) 100); fill(buffer.getDataU(), (byte) 80); fill(buffer.getDataV(), (byte) 180);
                var frame = new VideoFrame(buffer, System.nanoTime());
                try { source.pushFrame(frame); } finally { frame.release(); }
            }, 0, 50, TimeUnit.MILLISECONDS);
            AtomicLong samples = new AtomicLong();
            workers.scheduleAtFixedRate(() -> {
                byte[] pcm = new byte[960];
                long start = samples.getAndAdd(480);
                for (int i = 0; i < 480; i++) {
                    short value = (short) (Math.sin((start + i) * 2 * Math.PI * 440 / 48000) * 8000);
                    pcm[2 * i] = (byte) value; pcm[2 * i + 1] = (byte) (value >> 8);
                }
                microphone.emit(pcm);
            }, 0, 10, TimeUnit.MILLISECONDS);
            AtomicLong audioFrames = new AtomicLong();
            Map<String, String> browserPublications = new ConcurrentHashMap<>();
            var browserFinished = new CompletableFuture<Boolean>();
            Path browserRoot = root.resolve("web_client/build/interop");
            bridge = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 8);
            bridge.setExecutor(httpWorkers);
            bridge.createContext("/", exchange -> {
                try (exchange) {
                    exchange.getResponseHeaders().set("Access-Control-Allow-Origin", "*");
                    exchange.getResponseHeaders().set("Access-Control-Allow-Headers", "Content-Type");
                    exchange.getResponseHeaders().set("Content-Type", "application/json");
                    if (exchange.getRequestMethod().equals("OPTIONS")) { exchange.sendResponseHeaders(204, -1); return; }
                    JsonObject result;
                    try {
                        String path = exchange.getRequestURI().getPath();
                        if (exchange.getRequestMethod().equals("GET") && !path.equals("/counts")) {
                            Path file = browserRoot.resolve(path.equals("/") ? "index.html" : path.substring(1)).normalize();
                            if (!file.startsWith(browserRoot) || !Files.isRegularFile(file)) {
                                exchange.sendResponseHeaders(404, -1); return;
                            }
                            String name = file.getFileName().toString();
                            exchange.getResponseHeaders().set("Content-Type", name.endsWith(".html") ? "text/html; charset=utf-8"
                                    : name.endsWith(".js") || name.endsWith(".mjs") ? "application/javascript"
                                    : name.endsWith(".wasm") ? "application/wasm" : "application/octet-stream");
                            exchange.sendResponseHeaders(200, Files.size(file));
                            Files.copy(file, exchange.getResponseBody()); return;
                        }
                        if (path.equals("/counts")) {
                            result = new JsonObject();
                            result.addProperty("videoFrames", receiveMailbox.receivedFrames());
                            result.addProperty("audioFrames", audioFrames.get());
                        } else {
                            var body = JsonParser.parseString(new String(exchange.getRequestBody().readNBytes(131073), java.nio.charset.StandardCharsets.UTF_8)).getAsJsonObject();
                            if (path.equals("/result")) {
                                boolean passed = body.get("passed").getAsBoolean();
                                if (!passed && body.has("error")) {
                                    System.out.println("INTEROP_BROWSER_FAILED: " + body.get("error").getAsString());
                                    System.out.println("NATIVE_VIDEO_FRAMES: " + mailbox.receivedFrames());

                                }
                                byte[] bytes = "{}".getBytes(java.nio.charset.StandardCharsets.UTF_8);
                                exchange.sendResponseHeaders(200, bytes.length); exchange.getResponseBody().write(bytes);
                                workers.schedule(() -> browserFinished.complete(passed), 500, TimeUnit.MILLISECONDS);
                                return;
                            }
                            String kind = body.get("kind").getAsString();
                            if (!Set.of("VIDEO", "AUDIO").contains(kind)) throw new IllegalArgumentException();
                            if (path.equals("/layer")) {
                                var change = command("layer", "browser", "VIDEO", body.get("transport").getAsString(), null);
                                change.addProperty("layer", body.get("layer").getAsString());
                                result = media.control(change);
                                var layers = media.sources(0).getAsJsonObject("rooms").getAsJsonObject("web-interop")
                                        .getAsJsonObject("demands").getAsJsonArray(nativeVideoId);
                                var wanted = new HashSet<String>();
                                layers.forEach(layer -> wanted.add(layer.getAsString()));
                                assertTrue(wanted.contains(body.get("layer").getAsString()));
                                videoSender.layers(wanted);
                            } else if (path.equals("/native-subscribe")) {
                                var request = command("subscribe", "native", kind, UUID.randomUUID().toString(), null);
                                request.addProperty("layer", "high");
                                request.addProperty("source", "browser"); request.addProperty("publication", browserPublications.get(kind));
                                if (kind.equals("VIDEO")) {
                                    var peer = video.subscriber(receiveMailbox); nativePeers.add(peer);
                                    request.addProperty("sdp", peer.offer()); peer.answer(media.control(request).get("sdp").getAsString());
                                } else {
                                    var peer = audioReceiverOwner.subscriber(audioFrames::addAndGet); nativePeers.add(peer);
                                    request.addProperty("sdp", peer.offer()); peer.answer(media.control(request).get("sdp").getAsString());
                                }
                                result = new JsonObject(); result.addProperty("ok", true);
                            } else if (path.equals("/offer")) {
                                String operation = body.get("operation").getAsString();
                                if (!Set.of("publish", "subscribe").contains(operation)) throw new IllegalArgumentException();
                                String id = UUID.randomUUID().toString();
                                var request = command(operation, "browser", kind, id, body.get("sdp").getAsString());
                                if (kind.equals("VIDEO")) {
                                    request.addProperty("simulcast", operation.equals("publish"));
                                    request.addProperty("layer", "high");
                                }
                                if (operation.equals("subscribe")) {
                                    request.addProperty("source", "native");
                                    request.addProperty("publication", kind.equals("VIDEO") ? nativeVideoId : nativeAudioId);
                                }
                                result = media.control(request);
                                if (operation.equals("publish")) browserPublications.put(kind, id);
                                if (operation.equals("subscribe") && kind.equals("VIDEO")) videoSender.layers(Set.of("high"));
                            } else throw new IllegalArgumentException();
                        }
                        byte[] bytes = result.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8);
                        exchange.sendResponseHeaders(200, bytes.length); exchange.getResponseBody().write(bytes);
                    } catch (Exception failure) {
                        System.out.println("BRIDGE_FAILURE: " + failure);
                        System.out.println("ENGINE_LOG: " + Files.readString(engineLog));
                        byte[] bytes = "{\"code\":\"INTEROP_FAILED\"}".getBytes(java.nio.charset.StandardCharsets.UTF_8);
                        exchange.sendResponseHeaders(500, bytes.length); exchange.getResponseBody().write(bytes);
                    }
                }
            });
            bridge.start();
            assertTrue(Files.isRegularFile(browserRoot.resolve("index.html")), "Build test/browser/interop_app.dart first");
            System.out.println("MMR_WEB_INTEROP_OPEN=http://localhost:" + bridge.getAddress().getPort());
            System.out.flush();
            Path edge = Path.of("C:/Program Files (x86)/Microsoft/Edge/Application/msedge.exe");
            browserProcess = new ProcessBuilder(edge.toString(), "--headless=new", "--disable-gpu",
                    "--autoplay-policy=no-user-gesture-required", "--user-data-dir=" + browserProfile,
                    "http://localhost:" + bridge.getAddress().getPort() + "/?autorun=true")
                    .redirectOutput(ProcessBuilder.Redirect.DISCARD).redirectError(ProcessBuilder.Redirect.DISCARD).start();
            assertTrue(browserFinished.get(120, TimeUnit.SECONDS), "Browser media interop failed");
            assertTrue(receiveMailbox.receivedFrames() >= 5, "JavaFX did not decode browser VP8 frames");
            assertTrue(audioFrames.get() > 4800, "JavaFX did not decode browser Opus audio");
        } finally {
            if (browserProcess != null) {
                browserProcess.descendants().forEach(ProcessHandle::destroy);
                browserProcess.destroyForcibly();
                browserProcess.waitFor(5, TimeUnit.SECONDS);
            }
            if (bridge != null) bridge.stop(0);
            httpWorkers.shutdownNow(); workers.shutdownNow(); workers.awaitTermination(3, TimeUnit.SECONDS);
            Collections.reverse(nativePeers);
            for (var peer : nativePeers) try { peer.close(); } catch (Exception ignored) {}
            if (engine != null) { engine.shutdown(); engine.close(); }
            if (!engineProcess.waitFor(5, TimeUnit.SECONDS)) engineProcess.destroyForcibly();
        }
    }
    private static JsonObject command(String operation, String participant, String kind, String transport, String sdp) {
        var body = new JsonObject();
        body.addProperty("operation", operation); body.addProperty("participant", participant);
        body.addProperty("room", "web-interop"); body.addProperty("generation", 1);
        body.addProperty("kind", kind); body.addProperty("ttl_ms", 15000);
        if (transport != null) body.addProperty("transport", transport);
        if (sdp != null) body.addProperty("sdp", sdp);
        return body;
    }
    private static void fill(java.nio.ByteBuffer buffer, byte value) {
        while (buffer.hasRemaining()) buffer.put(value);
    }
}
