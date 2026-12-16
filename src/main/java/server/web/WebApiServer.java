package server.web;

import com.google.gson.*;
import com.sun.net.httpserver.*;
import common.auth.*;
import common.filetransfer.TransferException;
import common.filetransfer.TransferProtocol;
import common.meeting.CreateRoomParams;
import server.auth.SessionPrincipal;
import server.AuthServer;
import server.auth.SessionValidator;
import server.config.ServerConfig;
import server.filetransfer.FileTransferService;
import server.meeting.RoomException;
import server.meeting.RoomService;

import javax.net.ssl.SSLContext;
import java.io.*;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.FileTime;
import java.sql.SQLException;
import java.util.*;
import java.util.concurrent.*;

/** Thin HTTPS adapter. Database writes and authorization stay in the existing services. */
public final class WebApiServer implements AutoCloseable {
    private static final Gson JSON = new Gson();
    private static final int MAX_JSON = 16 * 1024;
    private static final Set<TransferProtocol.Type> FILE_COMMANDS = Set.of(
            TransferProtocol.Type.UPLOAD_INIT, TransferProtocol.Type.DOWNLOAD_REQUEST,
            TransferProtocol.Type.FILE_LIST, TransferProtocol.Type.TRANSFER_STATUS,
            TransferProtocol.Type.TRANSFER_CANCEL);
    private final HttpsServer http;
    private final ExecutorService workers = Executors.newVirtualThreadPerTaskExecutor();
    private final Semaphore slots = new Semaphore(32);
    private final ScheduledExecutorService deadlines = Executors.newSingleThreadScheduledExecutor(
            Thread.ofPlatform().daemon().name("web-request-deadline").factory());
    private final ConcurrentHashMap<String, Window> rates = new ConcurrentHashMap<>();
    private final AuthServer.Handler auth;
    private final SessionValidator sessions;
    private final RoomService rooms;
    private final server.rooms.RoomService catalog;
    private final FileTransferService files;
    private final WebOrigins origins;
    private final String signalingUrl;
    private final Path staticRoot;
    private static final class Window { long start = System.nanoTime(); int count; }

    public WebApiServer(SSLContext tls, InetSocketAddress address, AuthServer.Handler auth,
            SessionValidator sessions, RoomService rooms, server.rooms.RoomService catalog,
            FileTransferService files, WebOrigins origins, String signalingUrl, Path staticRoot)
            throws IOException {
        this.auth = auth; this.sessions = sessions; this.rooms = rooms; this.catalog = catalog;
        this.files = files; this.origins = origins; this.signalingUrl = signalingUrl;
        this.staticRoot = staticRoot.toAbsolutePath().normalize();
        http = HttpsServer.create(address, 32);
        http.setHttpsConfigurator(new HttpsConfigurator(tls));
        http.setExecutor(workers);
        http.createContext("/", this::handle);
    }
    public int port() { return http.getAddress().getPort(); }
    public void start() { http.start(); }

    private void handle(HttpExchange exchange) throws IOException {
        var deadline = deadlines.schedule(exchange::close, 180, TimeUnit.SECONDS);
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
                route(exchange);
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

    private void route(HttpExchange exchange) throws Exception {
        String path = exchange.getRequestURI().getPath();
        if (path.startsWith("/api/monitor/")) {
            String id = path.substring("/api/monitor/".length());
            String key = server.config.ServerConfig.get("monitor.key." + id, "");
            String auth = exchange.getRequestHeaders().getFirst("Authorization");
            if (!"POST".equals(exchange.getRequestMethod()) || !server.admin.ServerFleet.IDS.contains(id)
                    || id.equals("backend") || key.length() < 32 || auth == null
                    || !java.security.MessageDigest.isEqual(("Bearer " + key).getBytes(java.nio.charset.StandardCharsets.UTF_8),
                            auth.getBytes(java.nio.charset.StandardCharsets.UTF_8))) {
                exchange.sendResponseHeaders(403, -1);
                return;
            }
            byte[] bytes = exchange.getRequestBody().readNBytes(2049);
            if (bytes.length > 2048) { exchange.sendResponseHeaders(413, -1); return; }
            try {
                rooms.fleet().record(id, com.google.gson.JsonParser.parseString(
                        new String(bytes, java.nio.charset.StandardCharsets.UTF_8)).getAsJsonObject());
            } catch (RuntimeException invalid) { exchange.sendResponseHeaders(400, -1); return; }
            exchange.sendResponseHeaders(204, -1);
            return;
        }
        String method = exchange.getRequestMethod();
        if (exchange.getRequestURI().getRawQuery() != null && path.startsWith("/api/"))
            throw new ApiError(400, "QUERY_NOT_SUPPORTED");
        if (path.equals("/api/v1/health") && method.equals("GET")) {
            reply(exchange, 200, Map.of("status", "ok", "protocolVersion", 1)); return;
        }
        if (path.equals("/api/v1/config") && method.equals("GET")) {
            reply(exchange, 200, Map.of("signalingUrl", signalingUrl, "protocolVersion", 1,
                    "serverFiles", files != null, "maxWebFileBytes", 64 * 1024 * 1024)); return;
        }
        if (!path.startsWith("/api/")) { staticFile(exchange); return; }
        if (!allow(exchange.getRemoteAddress().getAddress().getHostAddress(),
                path.equals("/api/v1/auth") ? 30 : 180, path.equals("/api/v1/auth") ? "auth" : "api"))
            throw new ApiError(429, "RATE_LIMIT");
        if (path.startsWith("/api/v1/avatar/") && method.equals("POST")) {
            String action = switch (path.substring("/api/v1/avatar/".length())) {
                case "get" -> "AVATAR_GET";
                case "upload" -> "AVATAR_UPLOAD";
                case "delete" -> "AVATAR_DELETE";
                default -> throw new ApiError(400, "INVALID_REQUEST");
            };
            var headers = exchange.getRequestHeaders();
            String target = headers.getFirst("X-Avatar-Target");
            reply(exchange, 200, rooms.avatars().handle(action, bearer(exchange, true),
                    target == null ? 0 : Long.parseLong(target), headers.getFirst("X-Avatar-Version"),
                    exchange.getRequestBody(), -1, rooms::avatarVisible));
            return;
        }
        if (path.equals("/api/v1/auth") && method.equals("POST")) {
            JsonObject body = body(exchange);
            body.remove("token");
            String bearer = bearer(exchange, false);
            if (bearer != null) body.addProperty("token", bearer);
            AuthResponse result = auth.handle(JSON.fromJson(body, AuthRequest.class));
            reply(exchange, 200, result); return;
        }
        SessionPrincipal principal = sessions.validate(bearer(exchange, true))
                .orElseThrow(() -> new ApiError(401, "SESSION_INVALID"));
        if (path.equals("/api/v1/ice") && method.equals("GET")) {
            exchange.getResponseHeaders().set("Cache-Control", "no-store");
            reply(exchange, 200, server.media.IceServers.forUser(principal.userId(), rooms.fleet().iceAllowed())); return;
        }
        if (path.equals("/api/v1/rooms") && method.equals("GET")) {
            reply(exchange, 200, catalog.handle(new AuthRequest("LIST_ROOMS", null, null,
                    null, null, bearer(exchange, true)))); return;
        }
        if (path.equals("/api/v1/rooms") && method.equals("POST")) {
            JsonObject input = body(exchange);
            if (!allow(principal.tokenHash(), 5, "room-pin")) throw new ApiError(429, "PIN_RATE_LIMIT");
            String action = input.has("action") ? input.get("action").getAsString() : "CREATE_ROOM";
            if (action.equals("LOOKUP_ROOM")) {
                reply(exchange, 200, Map.of("preview", rooms.lookup(principal,
                        text(input, "joinCode"), text(input, "pin"),
                        input.has("invitationId") ? text(input, "invitationId") : null)));
            } else if (action.equals("CREATE_ROOM")) {
                String requestId = exchange.getRequestHeaders().getFirst("Idempotency-Key");
                if (requestId == null) requestId = UUID.randomUUID().toString();
                reply(exchange, 200, Map.of("room", rooms.create(principal, requestId,
                        JSON.fromJson(input, CreateRoomParams.class))));
            } else throw new ApiError(400, "INVALID_REQUEST");
            return;
        }
        if (path.equals("/api/v1/room-control") && method.equals("POST")) {
            JsonObject input = body(exchange);
            input.addProperty("token", bearer(exchange, true));
            reply(exchange, 200, rooms.handle(JSON.fromJson(input, common.meeting.RoomRequest.class)));
            return;
        }
        if (path.equals("/api/v1/transfers") && method.equals("POST")) {
            if (files == null) throw new ApiError(503, "FILES_DISABLED");
            if (!"application/vnd.minimeeting.transfer".equals(
                    exchange.getRequestHeaders().getFirst("Content-Type")))
                throw new ApiError(415, "TRANSFER_CONTENT_TYPE");
            transfer(exchange); return;
        }
        throw new ApiError(404, "NOT_FOUND");
    }

    private void transfer(HttpExchange exchange) throws IOException, SQLException {
        DataInputStream input = new DataInputStream(exchange.getRequestBody());
        var initial = TransferProtocol.read(input);
        if (!FILE_COMMANDS.contains(initial.type())) throw new ApiError(400, "INVALID_REQUEST");
        JsonObject header = initial.header().deepCopy();
        header.addProperty("token", bearer(exchange, true));
        var request = new TransferProtocol.Frame(initial.type(), initial.transferId(), header, initial.payload());
        exchange.getResponseHeaders().set("Content-Type", "application/vnd.minimeeting.transfer");
        exchange.sendResponseHeaders(200, 0);
        DataOutputStream output = new DataOutputStream(exchange.getResponseBody());
        try {
            files.handle(request, input, output, () -> {});
        } catch (TransferException failure) {
            TransferProtocol.write(output, new TransferProtocol.Frame(TransferProtocol.Type.ERROR,
                    request.transferId(), TransferProtocol.json(Map.of("code", failure.code(),
                            "message", failure.getMessage())), new byte[0]));
        } catch (SQLException failure) {
            TransferProtocol.write(output, new TransferProtocol.Frame(TransferProtocol.Type.ERROR,
                    request.transferId(), TransferProtocol.json(Map.of("code", "DATABASE_UNAVAILABLE")), new byte[0]));
        }
    }

    private boolean allow(String identity, int limit, String bucket) {
        long now = System.nanoTime();
        rates.entrySet().removeIf(entry -> now - entry.getValue().start > TimeUnit.MINUTES.toNanos(2));
        String key = bucket + ":" + identity;
        if (rates.size() >= 4096 && !rates.containsKey(key)) return false;
        Window window = rates.computeIfAbsent(key, ignored -> new Window());
        synchronized (window) {
            if (now - window.start >= TimeUnit.MINUTES.toNanos(1)) { window.start = now; window.count = 0; }
            return ++window.count <= limit;
        }
    }

    private static JsonObject body(HttpExchange exchange) throws IOException {
        if (!Optional.ofNullable(exchange.getRequestHeaders().getFirst("Content-Type"))
                .orElse("").split(";")[0].strip().equals("application/json"))
            throw new ApiError(415, "JSON_REQUIRED");
        byte[] bytes = exchange.getRequestBody().readNBytes(MAX_JSON + 1);
        if (bytes.length > MAX_JSON) throw new ApiError(413, "REQUEST_TOO_LARGE");
        String text = new String(bytes, StandardCharsets.UTF_8);
        int depth = 0; boolean quoted = false, escaped = false;
        for (char value : text.toCharArray()) {
            if (quoted) {
                if (escaped) escaped = false;
                else if (value == '\\') escaped = true;
                else if (value == '"') quoted = false;
            } else if (value == '"') quoted = true;
            else if ((value == '{' || value == '[') && ++depth > 32) throw new ApiError(400, "JSON_DEPTH");
            else if (value == '}' || value == ']') depth--;
        }
        var reader = new com.google.gson.stream.JsonReader(new StringReader(text));
        reader.setStrictness(Strictness.STRICT);
        JsonElement value = JsonParser.parseReader(reader);
        if (reader.peek() != com.google.gson.stream.JsonToken.END_DOCUMENT)
            throw new ApiError(400, "INVALID_REQUEST");
        if (!value.isJsonObject()) throw new ApiError(400, "INVALID_REQUEST");
        if (value.getAsJsonObject().has("action")) text(value.getAsJsonObject(), "action");
        return value.getAsJsonObject();
    }
    private static String text(JsonObject object, String name) {
        var value = object.get(name);
        if (value == null || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isString())
            throw new ApiError(400, "INVALID_REQUEST");
        return value.getAsString();
    }
    private static String bearer(HttpExchange exchange, boolean required) {
        String value = exchange.getRequestHeaders().getFirst("Authorization");
        if (value == null && !required) return null;
        if (value == null || !value.matches("Bearer [A-Za-z0-9_-]{43}"))
            throw new ApiError(401, "AUTH_REQUIRED");
        return value.substring(7);
    }
    private record AssetStamp(Path path, long size, FileTime modified) {}
    private List<AssetStamp> webAssets = List.of();
    private String webBuild;
    private synchronized String webBuild(boolean openingPage) throws IOException {
        // A Flutter build may be replaced while meetings are running. Check
        // the file list on navigation only, never rehash the SDK per request.
        if (webBuild != null && !openingPage) return webBuild;
        var assets = new ArrayList<AssetStamp>();
        try (var paths = Files.walk(staticRoot)) {
            for (var path : paths.sorted().toList()) {
                var attrs = Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
                if (attrs.isRegularFile()) assets.add(new AssetStamp(path, attrs.size(), attrs.lastModifiedTime()));
            }
        }
        if (webBuild != null && webAssets.equals(assets)) return webBuild;
        try {
            var digest = java.security.MessageDigest.getInstance("SHA-256");
            byte[] buffer = new byte[65536];
            for (var asset : assets) {
                digest.update(staticRoot.relativize(asset.path()).toString().getBytes(StandardCharsets.UTF_8));
                try (var stream = Files.newInputStream(asset.path())) {
                    int count;
                    while ((count = stream.read(buffer)) >= 0) digest.update(buffer, 0, count);
                }
            }
            webAssets = assets;
            return webBuild = java.util.HexFormat.of().formatHex(digest.digest()).substring(0, 24);
        } catch (java.security.NoSuchAlgorithmException impossible) { throw new IllegalStateException(impossible); }
    }

    private void staticFile(HttpExchange exchange) throws IOException {
        if (!exchange.getRequestMethod().equals("GET")) throw new ApiError(405, "METHOD_NOT_ALLOWED");
        String relative = exchange.getRequestURI().getPath();
        String build = webBuild(relative.equals("/") || relative.equals("/index.html"));
        boolean versioned = relative.startsWith("/_build/" + build + "/");
        if (versioned) relative = relative.substring(("/_build/" + build).length());
        else if (relative.startsWith("/_build/")) throw new ApiError(404, "BUILD_EXPIRED");
        Path file = staticRoot.resolve(relative.equals("/") ? "index.html" : relative.substring(1)).normalize();
        if (!file.startsWith(staticRoot) || !Files.isRegularFile(file)
                || !file.toRealPath().startsWith(staticRoot.toRealPath()))
            throw new ApiError(404, "NOT_FOUND");
        String name = file.getFileName().toString();
        String type = name.endsWith(".html") ? "text/html; charset=utf-8"
                : name.endsWith(".js") || name.endsWith(".mjs") ? "application/javascript"
                : name.endsWith(".wasm") ? "application/wasm"
                : name.endsWith(".json") ? "application/json"
                : name.endsWith(".css") ? "text/css"
                : name.endsWith(".png") ? "image/png"
                : name.endsWith(".svg") ? "image/svg+xml"
                : name.endsWith(".ico") ? "image/x-icon" : "application/octet-stream";
        exchange.getResponseHeaders().set("Content-Type", type);
        boolean startup = name.equals("index.html") || name.equals("flutter_bootstrap.js") || name.equals("version.json") || name.equals("flutter_service_worker.js");
        exchange.getResponseHeaders().set("Cache-Control", versioned && !startup ?
                "public, max-age=31536000, immutable" : "no-cache");
        String etag = "\"" + build + "-" + Files.size(file) + "\"";
        exchange.getResponseHeaders().set("ETag", etag);
        if (etag.equals(exchange.getRequestHeaders().getFirst("If-None-Match"))) {
            exchange.sendResponseHeaders(304, -1); return;
        }
        if (name.equals("index.html")) {
            String base = "<base href=\"/_build/" + build + "/\">";
            byte[] html = Files.readString(file).replace("<base href=\"/\" data-versioned>", base)
                    .replace("<base href=\"/\">", base)
                    .getBytes(java.nio.charset.StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, html.length);
            exchange.getResponseBody().write(html);
        } else {
            exchange.sendResponseHeaders(200, Files.size(file));
            Files.copy(file, exchange.getResponseBody());
        }
    }
    private static Map<String, Object> error(String code) {
        return Map.of("success", false, "code", code, "message", "Không thể xử lý yêu cầu (" + code + ").");
    }
    private static void reply(HttpExchange exchange, int status, Object value) throws IOException {
        byte[] bytes = JSON.toJson(value).getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
        exchange.sendResponseHeaders(status, bytes.length);
        exchange.getResponseBody().write(bytes);
    }
    private static final class ApiError extends RuntimeException {
        final int status; final String code;
        ApiError(int status, String code) { this.status = status; this.code = code; }
    }
    @Override public void close() {
        http.stop(1); deadlines.shutdownNow(); workers.shutdownNow();
        try { workers.awaitTermination(5, TimeUnit.SECONDS); }
        catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); }
    }
}
