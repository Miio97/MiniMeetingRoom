package server.web;

import com.google.gson.*;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;
import java.net.*;
import java.nio.file.*;
import java.util.concurrent.*;
import static org.junit.jupiter.api.Assertions.*;

@EnabledIfSystemProperty(named="mmr.web.view",matches="true")
class BrowserVideoViewTest {
    @TempDir Path directory;
    @Test void mainVideoRebindsAndFailedHighLayerRequestRetries() throws Exception {
        var result = new CompletableFuture<JsonObject>();
        var root = Path.of("web_client/build/camera-check").toAbsolutePath();
        assertTrue(Files.isRegularFile(root.resolve("index.html")), "Build pushed_camera_check.dart first");
        var workers = Executors.newVirtualThreadPerTaskExecutor();
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1",0),8);
        server.setExecutor(workers);
        server.createContext("/", exchange -> {
            try (exchange) {
                String path = exchange.getRequestURI().getPath();
                if (path.equals("/result")) {
                    var body = JsonParser.parseString(new String(exchange.getRequestBody().readNBytes(16000),
                            java.nio.charset.StandardCharsets.UTF_8)).getAsJsonObject();
                    exchange.sendResponseHeaders(200,2); exchange.getResponseBody().write("{}".getBytes());
                    result.complete(body);
                    return;
                }
                Path file = root.resolve(path.equals("/")?"index.html":path.substring(1)).normalize();
                if (!file.startsWith(root) || !Files.isRegularFile(file)) { exchange.sendResponseHeaders(404,-1); return; }
                String name = file.getFileName().toString();
                exchange.getResponseHeaders().set("Content-Type",name.endsWith(".html")?"text/html":
                        name.endsWith(".js")?"application/javascript":name.endsWith(".wasm")?"application/wasm":"application/octet-stream");
                exchange.sendResponseHeaders(200,Files.size(file)); Files.copy(file,exchange.getResponseBody());
            } catch (Exception failure) { result.completeExceptionally(failure); }
        });
        Process browser = null;
        try {
            server.start();
            browser = new ProcessBuilder("C:/Program Files (x86)/Microsoft/Edge/Application/msedge.exe",
                    "--headless=new","--disable-gpu","--autoplay-policy=no-user-gesture-required",
                    "--user-data-dir="+directory.resolve("edge"),"http://localhost:"+server.getAddress().getPort()+"/?report=true")
                    .redirectError(ProcessBuilder.Redirect.DISCARD).redirectOutput(ProcessBuilder.Redirect.DISCARD).start();
            var reply = result.get(75,TimeUnit.SECONDS);
            assertTrue(reply.get("passed").getAsBoolean(), reply.toString());
        } finally {
            if (browser != null) {
                var children = browser.descendants().toList();
                browser.destroyForcibly(); browser.waitFor(5,TimeUnit.SECONDS);
                children.forEach(ProcessHandle::destroyForcibly);
                Thread.sleep(1500);
            }
            server.stop(0); workers.shutdownNow();
        }
    }
}
