package server.api.controllers;

import com.sun.net.httpserver.HttpExchange;
import server.api.ApiError;
import server.api.middleware.Authentication;
import server.meeting.RoomService;

import java.io.IOException;
import java.sql.SQLException;

import static server.api.ApiJson.reply;

public final class AccountController {
    private final RoomService rooms;

    public AccountController(RoomService rooms) {
        this.rooms = rooms;
    }

    public void avatar(HttpExchange exchange, String operation) throws IOException, SQLException {
        String action = switch (operation) {
            case "get" -> "AVATAR_GET";
            case "upload" -> "AVATAR_UPLOAD";
            case "delete" -> "AVATAR_DELETE";
            default -> throw new ApiError(400, "INVALID_REQUEST");
        };
        var headers = exchange.getRequestHeaders();
        String target = headers.getFirst("X-Avatar-Target");
        // Uploads also accept a single-use avatar ticket issued during registration.
        String credential = Authentication.bearer(exchange, true);
        reply(exchange, 200, rooms.avatars().handle(action, credential,
                target == null ? 0 : Long.parseLong(target), headers.getFirst("X-Avatar-Version"),
                exchange.getRequestBody(), -1, rooms::avatarVisible));
    }
}
