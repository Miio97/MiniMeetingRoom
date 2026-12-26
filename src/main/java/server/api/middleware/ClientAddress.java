package server.api.middleware;

import com.sun.net.httpserver.HttpExchange;
import org.bouncycastle.util.IPAddress;
import server.config.ServerConfig;

import java.net.InetAddress;

/** One local reverse proxy that replaces X-Forwarded-For with the client IP. */
public record ClientAddress(boolean trustLoopbackProxy) {
    public static ClientAddress configured() {
        return new ClientAddress(Boolean.parseBoolean(ServerConfig.get("web.trust-loopback-proxy", "false")));
    }

    public String resolve(HttpExchange exchange) {
        var values = exchange.getRequestHeaders().get("X-Forwarded-For");
        return resolve(exchange.getRemoteAddress().getAddress(),
                values != null && values.size() == 1 ? values.getFirst() : null);
    }

    public String resolve(InetAddress peer, String forwarded) {
        if (trustLoopbackProxy && peer.isLoopbackAddress() && forwarded != null
                && forwarded.length() <= 45 && IPAddress.isValid(forwarded)) {
            return forwarded;
        }
        return peer.getHostAddress();
    }
}
