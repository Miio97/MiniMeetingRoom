package server.web;

import server.api.ApiRouter;
import server.api.ApiServer;
import server.api.middleware.ClientAddress;
import server.api.middleware.RateLimiter;
import server.api.middleware.WebOrigins;
import common.auth.AuthResponse;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.net.*;
import java.net.http.*;
import java.nio.file.*;
import java.util.concurrent.atomic.*;

import static org.junit.jupiter.api.Assertions.*;

class WebApiServerTest {
    @TempDir Path directory;

    @Test void routesSeparatePublicConfigAndMonitorFromUserSessions() throws Exception {
        var reads = new AtomicInteger();
        var valid = new AtomicBoolean(true);
        var router = new ApiRouter(null, WebTestSupport.validator(valid, reads),
                null, null, null, "wss://meeting.test/signaling");
        try (var api = new ApiServer(WebTestSupport.serverTls(directory), new InetSocketAddress("127.0.0.1", 0),
                new WebOrigins("https://meeting.test"), router, new StaticFileHandler(directory));
             var client = HttpClient.newBuilder().sslContext(WebTestSupport.clientTls()).build()) {
            api.start();
            String base = "https://localhost:" + api.port() + "/api/";
            var config = HttpRequest.newBuilder(URI.create(base + "v1/config")).build();
            var response = client.send(config, HttpResponse.BodyHandlers.ofString());
            assertEquals(200, response.statusCode());
            var json = com.google.gson.JsonParser.parseString(response.body()).getAsJsonObject();
            assertEquals("wss://meeting.test/signaling", json.get("signalingUrl").getAsString());
            assertFalse(json.get("serverFiles").getAsBoolean());
            assertEquals(512L * 1048576, json.get("maxWebFileBytes").getAsLong());
            assertEquals(0, json.get("maxWebStoredFileBytes").getAsLong());
            var monitor = HttpRequest.newBuilder(URI.create(base + "monitor/sfu-01"))
                    .POST(HttpRequest.BodyPublishers.noBody()).build();
            assertEquals(403, client.send(monitor, HttpResponse.BodyHandlers.discarding()).statusCode());
            assertEquals(0, reads.get());

            var transfer = HttpRequest.newBuilder(URI.create(base + "v1/transfers"))
                    .header("Authorization", "Bearer " + WebTestSupport.TOKEN)
                    .POST(HttpRequest.BodyPublishers.noBody()).build();
            var disabled = client.send(transfer, HttpResponse.BodyHandlers.ofString());
            assertEquals(503, disabled.statusCode());
            assertTrue(disabled.body().contains("FILES_DISABLED"));
            valid.set(false);
            assertEquals(401, client.send(transfer, HttpResponse.BodyHandlers.discarding()).statusCode());
            assertEquals(2, reads.get());
        }
    }

    @Test void roomPinLimitPersistsAcrossRequests() throws Exception {
        var router = new ApiRouter(null, WebTestSupport.validator(new AtomicBoolean(true)),
                null, null, null, "wss://meeting.test/signaling");
        try (var api = new ApiServer(WebTestSupport.serverTls(directory), new InetSocketAddress("127.0.0.1", 0),
                new WebOrigins("https://meeting.test"), router, new StaticFileHandler(directory));
             var client = HttpClient.newBuilder().sslContext(WebTestSupport.clientTls()).build()) {
            api.start();
            URI rooms = URI.create("https://localhost:" + api.port() + "/api/v1/rooms");
            // Missing joinCode fails validation without creating a room or touching a live database.
            var lookup = HttpRequest.newBuilder(rooms).header("Content-Type", "application/json")
                    .header("Authorization", "Bearer " + WebTestSupport.TOKEN)
                    .POST(HttpRequest.BodyPublishers.ofString("{\"action\":\"LOOKUP_ROOM\"}")).build();
            for (int i = 0; i < 5; i++)
                assertEquals(400, client.send(lookup, HttpResponse.BodyHandlers.discarding()).statusCode());
            var limited = client.send(lookup, HttpResponse.BodyHandlers.ofString());
            assertEquals(429, limited.statusCode());
            assertTrue(limited.body().contains("PIN_RATE_LIMIT"));
        }
    }

    @Test void pageRevalidatesRecordingAssetsAfterLiveRebuild() throws Exception {
        Files.writeString(directory.resolve("index.html"), "<base href=\"/\" data-versioned>");
        var recording = Files.writeString(directory.resolve("meeting_recording.js"), "old()");
        Files.setLastModifiedTime(recording, java.nio.file.attribute.FileTime.fromMillis(1000));
        var router = new ApiRouter(request -> AuthResponse.ok("ok", null, null, null),
                WebTestSupport.validator(new AtomicBoolean(true)), null, null, null, "wss://meeting.test/signaling");
        try (var api = new ApiServer(WebTestSupport.serverTls(directory), new InetSocketAddress("127.0.0.1", 0),
                new WebOrigins("https://meeting.test"), router, new StaticFileHandler(directory));
             var client = HttpClient.newBuilder().sslContext(WebTestSupport.clientTls()).build()) {
            api.start();
            String base = "https://localhost:" + api.port();
            var index = HttpRequest.newBuilder(URI.create(base + "/")).GET().build();
            var first = client.send(index, HttpResponse.BodyHandlers.ofString());
            var conditional = HttpRequest.newBuilder(index, (name, value) -> true)
                    .header("If-None-Match", first.headers().firstValue("ETag").orElseThrow()).build();
            assertEquals(304, client.send(conditional, HttpResponse.BodyHandlers.ofString()).statusCode());
            Files.writeString(recording, "new()"); // Equal length must still invalidate the cached page.
            var second = client.send(conditional, HttpResponse.BodyHandlers.ofString());
            assertEquals(200, second.statusCode());
            assertNotEquals(first.body(), second.body());
            var match = java.util.regex.Pattern.compile("/_build/[a-f0-9]{24}/").matcher(second.body());
            assertTrue(match.find());
            var js = HttpRequest.newBuilder(URI.create(base + match.group() + "meeting_recording.js")).build();
            assertEquals("new()", client.send(js, HttpResponse.BodyHandlers.ofString()).body());
        }
    }

    @Test void httpsEnforcesOriginBearerLimitsAndSanitizedErrors() throws Exception {
        AtomicReference<common.auth.AuthRequest> captured = new AtomicReference<>();
        Files.writeString(directory.resolve("index.html"), "<base href=\"/\"><title>MiniMeeting</title>");
        Files.writeString(directory.resolve("main.dart.js"), "app()");
        Files.write(directory.resolve("NotoSans.ttf"), new byte[8]);
        Files.write(directory.resolve("MaterialIcons.otf"), new byte[8]);
        Files.writeString(directory.resolve("flutter_bootstrap.js"), "bootstrap()");
        var router = new ApiRouter(request -> {
            captured.set(request);
            if ("FAIL".equals(request.action())) throw new java.sql.SQLException("secret-do-not-expose");
            return AuthResponse.ok("ok", null, null, null);
        }, WebTestSupport.validator(new AtomicBoolean(true)), null, null, null, "wss://meeting.test/signaling");
        try (var api = new ApiServer(WebTestSupport.serverTls(directory), new InetSocketAddress("127.0.0.1", 0),
                new WebOrigins("https://meeting.test"), router, new StaticFileHandler(directory));
             var client = HttpClient.newBuilder().sslContext(WebTestSupport.clientTls()).build()) {
            api.start();
            String base = "https://localhost:" + api.port();
            assertEquals(200, client.send(HttpRequest.newBuilder(URI.create(base + "/")).GET().build(), HttpResponse.BodyHandlers.ofString()).statusCode());
            var index = client.send(HttpRequest.newBuilder(URI.create(base + "/")).GET().build(), HttpResponse.BodyHandlers.ofString());
            assertEquals("no-cache", index.headers().firstValue("Cache-Control").orElseThrow());
            var match = java.util.regex.Pattern.compile("/_build/[a-f0-9]{24}/").matcher(index.body());
            assertTrue(match.find());
            String buildPath = match.group();
            for (var font : java.util.List.of("NotoSans.ttf", "MaterialIcons.otf")) {
                var request = HttpRequest.newBuilder(URI.create(base + buildPath + font)).GET().build();
                var response = client.send(request, HttpResponse.BodyHandlers.discarding());
                assertEquals("font/" + font.substring(font.length() - 3),
                        response.headers().firstValue("Content-Type").orElseThrow());
            }
            var asset = client.send(HttpRequest.newBuilder(URI.create(base + buildPath + "main.dart.js")).GET().build(), HttpResponse.BodyHandlers.ofString());
            assertEquals("public, max-age=31536000, immutable", asset.headers().firstValue("Cache-Control").orElseThrow());
            assertEquals("app()", asset.body());
            var unchanged = client.send(HttpRequest.newBuilder(URI.create(base + buildPath + "main.dart.js"))
                    .header("If-None-Match", asset.headers().firstValue("ETag").orElseThrow()).GET().build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(304, unchanged.statusCode());
            var bootstrap = client.send(HttpRequest.newBuilder(URI.create(base + buildPath + "flutter_bootstrap.js")).GET().build(), HttpResponse.BodyHandlers.ofString());
            assertEquals("no-cache", bootstrap.headers().firstValue("Cache-Control").orElseThrow());
            assertEquals(404, client.send(HttpRequest.newBuilder(URI.create(base + "/_build/old/main.dart.js")).GET().build(), HttpResponse.BodyHandlers.ofString()).statusCode());
            var evil = client.send(HttpRequest.newBuilder(URI.create(base + "/api/v1/config"))
                    .header("Origin", "https://evil.test").GET().build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(403, evil.statusCode());
            var preflight = client.send(HttpRequest.newBuilder(URI.create(base + "/api/v1/auth"))
                    .header("Origin", "https://meeting.test").method("OPTIONS", HttpRequest.BodyPublishers.noBody()).build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(204, preflight.statusCode());
            assertEquals("https://meeting.test", preflight.headers().firstValue("Access-Control-Allow-Origin").orElseThrow());
            assertEquals(401, client.send(HttpRequest.newBuilder(URI.create(base + "/api/v1/ice")).GET().build(), HttpResponse.BodyHandlers.ofString()).statusCode());
            var auth = client.send(HttpRequest.newBuilder(URI.create(base + "/api/v1/auth"))
                    .header("Content-Type", "application/json").header("Authorization", "Bearer " + WebTestSupport.TOKEN)
                    .POST(HttpRequest.BodyPublishers.ofString("{\"action\":\"LOGOUT\",\"token\":\"injected\"}")).build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(200, auth.statusCode());
            assertEquals(WebTestSupport.TOKEN, captured.get().token());
            var huge = client.send(HttpRequest.newBuilder(URI.create(base + "/api/v1/auth"))
                    .header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofString("x".repeat(16385))).build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(413, huge.statusCode());
            var failure = client.send(HttpRequest.newBuilder(URI.create(base + "/api/v1/auth"))
                    .header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofString("{\"action\":\"FAIL\"}")).build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(503, failure.statusCode());
            assertFalse(failure.body().contains("secret-do-not-expose"));
            assertEquals("no-store", failure.headers().firstValue("Cache-Control").orElseThrow());
        }
    }
    @Test void onlyExplicitLocalProxyCanSupplyOneClientIp() throws Exception {
        var local = InetAddress.getByName("127.0.0.1");
        var remote = InetAddress.getByName("192.0.2.10");
        var proxy = new ClientAddress(true);
        assertEquals("127.0.0.1", new ClientAddress(false).resolve(local, "192.0.2.1"));
        assertEquals("192.0.2.10", proxy.resolve(remote, "192.0.2.1"));
        assertEquals("127.0.0.1", proxy.resolve(local, null));
        assertEquals("127.0.0.1", proxy.resolve(local, "192.0.2.1, 192.0.2.2"));
        assertEquals("127.0.0.1", proxy.resolve(local, "proxy.example.org"));
        assertEquals("127.0.0.1", proxy.resolve(local, "192.0.2.1:1234"));
        assertEquals("2001:db8::1", proxy.resolve(local, "2001:db8::1"));
        var limits = new RateLimiter();
        String first = proxy.resolve(local, "192.0.2.1");
        assertEquals("192.0.2.1", first);
        for (int i = 0; i < 30; i++) limits.checkRequest(first, true);
        assertThrows(server.api.ApiError.class, () -> limits.checkRequest(first, true));
        limits.checkRequest(proxy.resolve(local, "192.0.2.2"), true);
    }

    @Test void originsRequireExactSchemeHostAndPort() {
        var origins = new WebOrigins("https://meeting.test,http://localhost:8080");
        assertTrue(origins.permits("http://localhost:8080"));
        assertFalse(origins.permits("http://localhost:8081"));
        assertFalse(origins.permits("https://meeting.test.evil.test"));
        assertFalse(origins.permits("null"));
        assertThrows(IllegalArgumentException.class, () -> new WebOrigins("*"));
    }
}
