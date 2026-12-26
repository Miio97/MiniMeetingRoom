package server.api;

import com.google.gson.JsonParseException;
import com.sun.net.httpserver.*;
import server.api.middleware.WebOrigins;
import server.meeting.RoomException;

import javax.net.ssl.SSLContext;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.sql.SQLException;
import java.util.Map;
import java.util.concurrent.*;

import static server.api.ApiJson.reply;

/** HTTPS transport shared by API clients and the Flutter web build. */
public final class ApiServer implements AutoCloseable {
    private final HttpsServer http;
    private final ExecutorService workers = Executors.newVirtualThreadPerTaskExecutor();
    private final Semaphore slots = new Semaphore(32);
    private final ScheduledExecutorService deadlines = Executors.newSingleThreadScheduledExecutor(
            Thread.ofPlatform().daemon().name("web-request-deadline").factory());
    private final WebOrigins origins;
    private final ApiRouter router;
    private final HttpHandler staticFiles;

    public ApiServer(SSLContext tls, InetSocketAddress address, WebOrigins origins,
            ApiRouter router, HttpHandler staticFiles) throws IOException {
        this.origins = origins;
        this.router = router;
        this.staticFiles = staticFiles;
        http = HttpsServer.create(address, 32);
        http.setHttpsConfigurator(new HttpsConfigurator(tls));
        http.setExecutor(workers);
        http.createContext("/", this::handle);
    }
    public int port() { return http.getAddress().getPort(); }
    public void start() { http.start(); }

    private void handle(HttpExchange exchange) throws IOException {
        boolean transfer = "/api/v1/transfers".equals(exchange.getRequestURI().getPath());
        var deadline = deadlines.schedule(exchange::close, transfer ? 1800 : 180, TimeUnit.SECONDS);
        try (exchange) {
            Headers response = exchange.getResponseHeaders();
            response.set("Cache-Control", "no-store");
            response.set("X-Content-Type-Options", "nosniff");
            response.set("Referrer-Policy", "no-referrer");
            response.set("Permissions-Policy", "camera=(self), microphone=(self), display-capture=(self)");
            String origin = exchange.getRequestHeaders().getFirst("Origin");
            if (origin != null && !origins.permits(origin)) {
                reply(exchange, 403, error("ORIGIN_DENIED")); return;
            }
            if (origin != null) {
                response.set("Access-Control-Allow-Origin", origin);
                response.set("Vary", "Origin");
                response.set("Access-Control-Allow-Methods", "GET, POST, OPTIONS");
                response.set("Access-Control-Allow-Headers", "Authorization, Content-Type, Idempotency-Key, X-Avatar-Version, X-Avatar-Target");
            }
            if ("OPTIONS".equals(exchange.getRequestMethod())) {
                exchange.sendResponseHeaders(204, -1); return;
            }
            if (!slots.tryAcquire()) { reply(exchange, 503, error("SERVER_BUSY")); return; }
            try {
                if (exchange.getRequestURI().getPath().startsWith("/api/")) router.route(exchange);
                else staticFiles.handle(exchange);
            } catch (ApiError failure) {
                if (exchange.getResponseCode() == -1) reply(exchange, failure.status, error(failure.code));
            } catch (RoomException failure) {
                if (exchange.getResponseCode() == -1) reply(exchange, 400, error(failure.code()));
            } catch (SQLException failure) {
                if (exchange.getResponseCode() == -1) reply(exchange, 503, error("DATABASE_UNAVAILABLE"));
            } catch (IllegalArgumentException | JsonParseException failure) {
                if (exchange.getResponseCode() == -1) reply(exchange, 400, error("INVALID_REQUEST"));
            } catch (Exception failure) {
                if (exchange.getResponseCode() == -1) reply(exchange, 500, error("SERVER_ERROR"));
            } finally { slots.release(); }
        } finally { deadline.cancel(false); }
    }

    private static Map<String, Object> error(String code) {
        return Map.of("success", false, "code", code, "message", "Không thể xử lý yêu cầu (" + code + ").");
    }

    @Override public void close() {
        http.stop(1); deadlines.shutdownNow(); workers.shutdownNow();
        try { workers.awaitTermination(5, TimeUnit.SECONDS); }
        catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); }
    }
}
