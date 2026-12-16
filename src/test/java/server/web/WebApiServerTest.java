package server.web;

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

    @Test void pageRevalidatesRecordingAssetsAfterLiveRebuild() throws Exception {
        Files.writeString(directory.resolve("index.html"), "<base href=\"/\" data-versioned>");
        var recording = Files.writeString(directory.resolve("meeting_recording.js"), "old()");
        Files.setLastModifiedTime(recording, java.nio.file.attribute.FileTime.fromMillis(1000));
        try (var api = new WebApiServer(WebTestSupport.serverTls(directory), new InetSocketAddress("127.0.0.1", 0),
                request -> AuthResponse.ok("ok", null, null, null),
                WebTestSupport.validator(new AtomicBoolean(true)), null, null, null,
                new WebOrigins("https://meeting.test"), "wss://meeting.test/signaling", directory);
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
        Files.writeString(directory.resolve("flutter_bootstrap.js"), "bootstrap()");
        try (var api = new WebApiServer(WebTestSupport.serverTls(directory), new InetSocketAddress("127.0.0.1", 0),
                request -> {
                    captured.set(request);
                    if ("FAIL".equals(request.action())) throw new java.sql.SQLException("secret-do-not-expose");
                    return AuthResponse.ok("ok", null, null, null);
                }, WebTestSupport.validator(new AtomicBoolean(true)), null, null, null,
                new WebOrigins("https://meeting.test"), "wss://meeting.test/signaling", directory);
             var client = HttpClient.newBuilder().sslContext(WebTestSupport.clientTls()).build()) {
            api.start();
            String base = "https://localhost:" + api.port();
            assertEquals(200, client.send(HttpRequest.newBuilder(URI.create(base + "/")).GET().build(), HttpResponse.BodyHandlers.ofString()).statusCode());
            var index = client.send(HttpRequest.newBuilder(URI.create(base + "/")).GET().build(), HttpResponse.BodyHandlers.ofString());
            assertEquals("no-cache", index.headers().firstValue("Cache-Control").orElseThrow());
            var match = java.util.regex.Pattern.compile("/_build/[a-f0-9]{24}/").matcher(index.body());
            assertTrue(match.find());
            String buildPath = match.group();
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
    @Test void originsRequireExactSchemeHostAndPort() {
        var origins = new WebOrigins("https://meeting.test,http://localhost:8080");
        assertTrue(origins.permits("http://localhost:8080"));
        assertFalse(origins.permits("http://localhost:8081"));
        assertFalse(origins.permits("https://meeting.test.evil.test"));
        assertFalse(origins.permits("null"));
        assertThrows(IllegalArgumentException.class, () -> new WebOrigins("*"));
    }
}
