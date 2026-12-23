package server.api.middleware;

import com.sun.net.httpserver.HttpExchange;
import server.api.ApiError;
import server.auth.SessionPrincipal;
import server.auth.SessionValidator;

import java.sql.SQLException;

public final class Authentication {
    private final SessionValidator sessions;

    public Authentication(SessionValidator sessions) {
        this.sessions = sessions;
    }

    public SessionPrincipal requireSession(String token) throws SQLException {
        return sessions.validate(token).orElseThrow(() -> new ApiError(401, "SESSION_INVALID"));
    }

    public static String bearer(HttpExchange exchange, boolean required) {
        String value = exchange.getRequestHeaders().getFirst("Authorization");
        if (value == null && !required) return null;
        if (value == null || !value.matches("Bearer [A-Za-z0-9_-]{43}"))
            throw new ApiError(401, "AUTH_REQUIRED");
        return value.substring(7);
    }
}
