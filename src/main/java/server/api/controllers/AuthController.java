package server.api.controllers;

import com.google.gson.JsonObject;
import com.sun.net.httpserver.HttpExchange;
import common.auth.AuthRequest;
import common.auth.AuthResponse;
import server.AuthServer;
import server.api.middleware.Authentication;

import java.io.IOException;
import java.sql.SQLException;

import static server.api.ApiJson.*;

public final class AuthController {
    private final AuthServer.Handler auth;

    public AuthController(AuthServer.Handler auth) {
        this.auth = auth;
    }

    public void handle(HttpExchange exchange) throws IOException, SQLException {
        JsonObject body = body(exchange);
        body.remove("token");
        String token = Authentication.bearer(exchange, false);
        if (token != null) body.addProperty("token", token);
        AuthResponse result = auth.handle(JSON.fromJson(body, AuthRequest.class));
        reply(exchange, 200, result);
    }
}
