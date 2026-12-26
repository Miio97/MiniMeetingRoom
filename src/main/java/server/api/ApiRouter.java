package server.api;

import com.sun.net.httpserver.HttpExchange;
import server.AuthServer;
import server.api.controllers.*;
import server.api.middleware.Authentication;
import server.api.middleware.ClientAddress;
import server.api.middleware.RateLimiter;
import server.auth.SessionPrincipal;
import server.auth.SessionValidator;
import server.filetransfer.FileTransferService;
import server.meeting.RoomService;

import java.util.Map;

import static server.api.ApiJson.reply;

/** Routes /api requests. Public and ticket-based routes precede the session check. */
public final class ApiRouter {
    private static final String MONITOR = "/api/monitor/";
    private static final String AVATAR = "/api/v1/avatar/";
    private final RateLimiter limits = new RateLimiter();
    private final ClientAddress clients = ClientAddress.configured();
    private final Authentication authentication;
    private final AuthController auth;
    private final AccountController account;
    private final RoomController rooms;
    private final FileController files;
    private final MonitorController monitor;
    private final String signalingUrl;

    public ApiRouter(AuthServer.Handler handler, SessionValidator sessions, RoomService meetings,
            server.rooms.RoomService catalog, FileTransferService transfers, String signalingUrl) {
        authentication = new Authentication(sessions);
        auth = new AuthController(handler);
        account = new AccountController(meetings);
        rooms = new RoomController(meetings, catalog, limits);
        files = new FileController(transfers);
        monitor = new MonitorController(meetings);
        this.signalingUrl = signalingUrl;
    }

    void route(HttpExchange exchange) throws Exception {
        String path = exchange.getRequestURI().getPath();
        String method = exchange.getRequestMethod();
        if (path.startsWith(MONITOR)) {
            monitor.record(exchange, path.substring(MONITOR.length()));
            return;
        }
        if (exchange.getRequestURI().getRawQuery() != null) throw new ApiError(400, "QUERY_NOT_SUPPORTED");
        if (path.equals("/api/v1/health") && method.equals("GET")) {
            reply(exchange, 200, Map.of("status", "ok", "protocolVersion", 1));
            return;
        }
        if (path.equals("/api/v1/config") && method.equals("GET")) {
            reply(exchange, 200, Map.of("signalingUrl", signalingUrl, "protocolVersion", 1,
                    "serverFiles", files.enabled(), "maxWebFileBytes", FileTransferService.webMaximum(),
                    "maxWebStoredFileBytes", files.storageMaximum(), "webUploadBatches", files.supportsResume()));
            return;
        }

        boolean authPath = path.equals("/api/v1/auth");
        limits.checkRequest(clients.resolve(exchange), authPath);
        if (authPath && method.equals("POST")) {
            auth.handle(exchange);
            return;
        }
        if (path.startsWith(AVATAR) && method.equals("POST")) {
            account.avatar(exchange, path.substring(AVATAR.length()));
            return;
        }

        String token = Authentication.bearer(exchange, true);
        SessionPrincipal principal = authentication.requireSession(token);
        switch (method + " " + path) {
            case "GET /api/v1/ice" -> rooms.ice(exchange, principal);
            case "GET /api/v1/rooms" -> rooms.list(exchange, token);
            case "POST /api/v1/rooms" -> rooms.createOrLookup(exchange, principal);
            case "POST /api/v1/room-control" -> rooms.control(exchange, token);
            case "POST /api/v1/transfers" -> files.transfer(exchange, token);
            default -> throw new ApiError(404, "NOT_FOUND");
        }
    }
}
