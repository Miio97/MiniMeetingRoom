package server.api.controllers;

import com.google.gson.JsonObject;
import com.sun.net.httpserver.HttpExchange;
import common.auth.AuthRequest;
import common.auth.AuthResponse;
import server.AuthServer;
import server.api.middleware.Authentication;

import java.io.IOException;
import java.sql.SQLException;
import java.util.concurrent.TimeUnit;

import static server.api.ApiJson.*;

public final class AuthController {
    private final AuthServer.Handler auth;

    public AuthController(AuthServer.Handler auth) {
        this.auth = auth;
    }

    public void handle(HttpExchange exchange) throws IOException, SQLException {
        long started = System.nanoTime();
        JsonObject body = body(exchange);
        body.remove("token");
        String token = Authentication.bearer(exchange, false);
        if (token != null) body.addProperty("token", token);
        AuthRequest request = JSON.fromJson(body, AuthRequest.class);
        boolean login = "LOGIN".equalsIgnoreCase(request.action());
        boolean resume = "RESUME_SESSION".equalsIgnoreCase(request.action());
        String outcome = "ERROR";
        long processing = System.nanoTime();
        long handled = 0;
        try {
            AuthResponse result = auth.handle(request);
            handled = System.nanoTime();
            outcome = result.success() ? "OK" : "LOGIN_BUSY".equals(result.code()) ? "BUSY" : "REJECTED";
            reply(exchange, 200, result);
        } catch (IOException failure) {
            outcome = "WRITE_ERROR";
            throw failure;
        } catch (SQLException failure) {
            outcome = "DB_ERROR";
            throw failure;
        } finally {
            // Only fixed labels and durations. Never log request bodies, user IDs or tokens.
            if (login || resume) {
                long end = System.nanoTime();
                System.out.println("MMR_WEB_AUTH action=" + (login ? "LOGIN" : "RESUME_SESSION")
                        + " result=" + outcome
                        + " service_ms=" + TimeUnit.NANOSECONDS.toMillis((handled == 0 ? end : handled) - processing)
                        + " total_ms=" + TimeUnit.NANOSECONDS.toMillis(end - started));
            }
        }
    }
}
