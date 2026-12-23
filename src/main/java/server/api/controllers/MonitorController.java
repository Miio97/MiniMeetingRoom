package server.api.controllers;

import com.google.gson.JsonParser;
import com.sun.net.httpserver.HttpExchange;
import server.admin.ServerFleet;
import server.config.ServerConfig;
import server.meeting.RoomService;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

/** SFU reports use a per-instance credential, separate from user sessions. */
public final class MonitorController {
    private final RoomService rooms;

    public MonitorController(RoomService rooms) {
        this.rooms = rooms;
    }

    public void record(HttpExchange exchange, String id) throws IOException {
        String key = ServerConfig.get("monitor.key." + id, "");
        String auth = exchange.getRequestHeaders().getFirst("Authorization");
        if (!"POST".equals(exchange.getRequestMethod()) || !ServerFleet.IDS.contains(id)
                || id.equals("backend") || key.length() < 32 || auth == null
                || !MessageDigest.isEqual(("Bearer " + key).getBytes(StandardCharsets.UTF_8),
                        auth.getBytes(StandardCharsets.UTF_8))) {
            exchange.sendResponseHeaders(403, -1);
            return;
        }
        byte[] bytes = exchange.getRequestBody().readNBytes(2049);
        if (bytes.length > 2048) { exchange.sendResponseHeaders(413, -1); return; }
        try {
            rooms.fleet().record(id, JsonParser.parseString(
                    new String(bytes, StandardCharsets.UTF_8)).getAsJsonObject());
        } catch (RuntimeException invalid) { exchange.sendResponseHeaders(400, -1); return; }
        exchange.sendResponseHeaders(204, -1);
    }
}
