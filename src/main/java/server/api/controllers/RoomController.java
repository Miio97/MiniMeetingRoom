package server.api.controllers;

import com.google.gson.JsonObject;
import com.sun.net.httpserver.HttpExchange;
import common.auth.AuthRequest;
import common.meeting.CreateRoomParams;
import common.meeting.RoomRequest;
import server.api.ApiError;
import server.api.middleware.RateLimiter;
import server.auth.SessionPrincipal;
import server.media.IceServers;
import server.meeting.RoomService;

import java.io.IOException;
import java.sql.SQLException;
import java.util.Map;
import java.util.UUID;

import static server.api.ApiJson.*;

public final class RoomController {
    private final RoomService rooms;
    private final server.rooms.RoomService catalog;
    private final RateLimiter limits;

    public RoomController(RoomService rooms, server.rooms.RoomService catalog, RateLimiter limits) {
        this.rooms = rooms;
        this.catalog = catalog;
        this.limits = limits;
    }

    public void ice(HttpExchange exchange, SessionPrincipal principal) throws Exception {
        reply(exchange, 200, IceServers.forUser(principal.userId(), rooms.fleet().iceAllowed()));
    }

    public void list(HttpExchange exchange, String token) throws IOException, SQLException {
        reply(exchange, 200, catalog.handle(new AuthRequest("LIST_ROOMS", null, null, null, null, token)));
    }

    public void createOrLookup(HttpExchange exchange, SessionPrincipal principal) throws IOException, SQLException {
        JsonObject input = body(exchange);
        limits.checkRoomPin(principal.tokenHash());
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
    }

    public void control(HttpExchange exchange, String token) throws IOException, SQLException {
        JsonObject input = body(exchange);
        input.addProperty("token", token);
        reply(exchange, 200, rooms.handle(JSON.fromJson(input, RoomRequest.class)));
    }
}
