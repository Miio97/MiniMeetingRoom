package server.media;

import static org.junit.jupiter.api.Assertions.*;

import com.google.gson.JsonParser;
import com.sun.net.httpserver.HttpsConfigurator;
import com.sun.net.httpserver.HttpsServer;
import common.auth.TlsSupport;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import server.admin.HostMonitor;
import server.web.WebTestSupport;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

class LanControlTest {
    @TempDir Path directory;

    @Test
    void serverCertificateAndIndependentKeysForControlAndMonitoring() throws Exception {
        var tls = WebTestSupport.serverTls(directory);
        var keys = KeyStore.getInstance(directory.resolve("test.p12").toFile(),
                "test-only-password".toCharArray());
        var cert = Files.write(directory.resolve("public.cer"), keys.getCertificate("test").getEncoded());
        var server = HttpsServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        String media = "m".repeat(43), monitor = "a".repeat(64);
        var report = new CompletableFuture<Boolean>();
        server.setHttpsConfigurator(new HttpsConfigurator(tls));
        server.createContext("/health", exchange -> {
            try (exchange) {
                boolean auth = media.equals(exchange.getRequestHeaders().getFirst("X-MMR-Media-Key"));
                byte[] body = ("{\"instance\":\"" + "1".repeat(32) + "\",\"pid\":42}")
                        .getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(auth ? 200 : 401, body.length);
                exchange.getResponseBody().write(body);
            }
        });
        server.createContext("/api/monitor/sfu-01", exchange -> {
            try (exchange) {
                var body = JsonParser.parseString(new String(exchange.getRequestBody().readAllBytes(),
                        StandardCharsets.UTF_8)).getAsJsonObject();
                boolean valid = ("Bearer " + monitor).equals(exchange.getRequestHeaders().getFirst("Authorization"))
                        && body.has("cpu") && body.has("ram") && body.has("disk");
                exchange.sendResponseHeaders(valid ? 204 : 403, -1);
                report.complete(valid);
            }
        });
        server.start();
        String backend = "https://127.0.0.1:" + server.getAddress().getPort();
        try (var engine = VideoServiceProcess.external("sfu-01", backend, media, cert.toString())) {
            assertTrue(engine.client().ownsProcess(42));
            var agent = HostMonitor.start(backend, "sfu-01", monitor, TlsSupport.client(cert));
            try {
                assertTrue(report.get(12, TimeUnit.SECONDS));
            } finally {
                agent.interrupt();
                agent.join(5000);
            }
            assertFalse(agent.isAlive());
        } finally {
            server.stop(0);
        }
    }

    @Test
    void refusesUnsecuredMonitoringOrMissingKey() {
        assertThrows(IllegalArgumentException.class,
                () -> HostMonitor.start("http://192.168.1.2:9443", "sfu-01", "a".repeat(64), null));
        assertThrows(IllegalArgumentException.class,
                () -> HostMonitor.start("https://192.168.1.2:9443", "sfu-01", "", null));
    }
}
