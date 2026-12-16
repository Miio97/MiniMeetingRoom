package server.media;

import com.google.gson.*;

import server.config.ServerConfig;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Base64;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/** One-hour TURN REST credentials. Only the backend and coturn hold the shared key. */
public final class IceServers {
    private IceServers() {}

    public static JsonObject forUser(long user, boolean allowed) throws Exception {
        if (!allowed) return issue(user, 0, "[]", "", "", "");
        return issue(
                user,
                Instant.now().getEpochSecond(),
                ServerConfig.get("web.ice.servers", "[]"),
                ServerConfig.get("stun.urls", ""),
                ServerConfig.get("turn.urls", ""),
                ServerConfig.get("turn.secret", ""));
    }

    static JsonObject issue(
            long user, long now, String legacy, String stun, String turn, String secret)
            throws Exception {
        JsonArray servers = JsonParser.parseString(legacy).getAsJsonArray();
        if (!stun.isBlank()) servers.add(server(stun, "stun"));
        if (!turn.isBlank()) {
            if (secret.length() < 32) throw new IllegalStateException("INVALID_TURN_SECRET");
            var relay = server(turn, "turn");
            String name = (now + 3600) + ":" + user;
            var mac = Mac.getInstance("HmacSHA1");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA1"));
            relay.addProperty("username", name);
            relay.addProperty(
                    "credential",
                    Base64.getEncoder()
                            .encodeToString(mac.doFinal(name.getBytes(StandardCharsets.UTF_8))));
            servers.add(relay);
        }
        var result = new JsonObject();
        result.add("iceServers", servers);
        result.addProperty("ttlSeconds", 3600);
        return result;
    }

    private static JsonObject server(String values, String scheme) {
        var urls = new JsonArray();
        for (String url : values.split(",")) {
            String value = url.strip();
            if (!value.matches(scheme + "s?:[^\\s@]+"))
                throw new IllegalArgumentException("ICE_URL");
            urls.add(value);
        }
        var result = new JsonObject();
        result.add("urls", urls);
        return result;
    }
}
