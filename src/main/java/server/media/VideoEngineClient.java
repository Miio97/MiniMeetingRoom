package server.media;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import common.signaling.SignalException;

import java.net.URI;
import java.net.http.*;
import java.time.Duration;
import javax.net.ssl.SSLContext;

/** Local or private HTTPS control. No login token, PIN or DB credential crosses this boundary. */
public final class VideoEngineClient implements AutoCloseable {
    private final HttpClient client;
    private final URI base;
    private final String secret;
    private volatile String instance;
    private long processId;

    private static HttpClient httpClient(SSLContext tls) {
        var builder = HttpClient.newBuilder()
                    .connectTimeout(Duration.ofSeconds(3))
                    .proxy(
                            new java.net.ProxySelector() {
                                public java.util.List<java.net.Proxy> select(URI uri) {
                                    return java.util.List.of(java.net.Proxy.NO_PROXY);
                                }

                                public void connectFailed(
                                        URI uri,
                                        java.net.SocketAddress address,
                                        java.io.IOException error) {}
                            });
        if (tls != null) builder.sslContext(tls);
        return builder.build();
    }

    public VideoEngineClient(int port, String secret) throws Exception {
        this(URI.create("http://127.0.0.1:" + port), secret);
        try {
            ensureConnected();
        } catch (Exception failure) {
            client.close();
            throw failure;
        }
    }

    public VideoEngineClient(URI base, String secret) {
        this(base, secret, null);
    }

    VideoEngineClient(URI base, String secret, SSLContext tls) {
        if (base.getHost() == null
                || base.getUserInfo() != null
                || base.getQuery() != null
                || base.getFragment() != null
                || !base.getPath().matches("/?")
                || !("https".equals(base.getScheme())
                        || ("http".equals(base.getScheme()) && "127.0.0.1".equals(base.getHost())))
                || !secret.matches("[A-Za-z0-9_-]{43,128}"))
            throw new IllegalArgumentException("INVALID_MEDIA_ENDPOINT");
        this.client = httpClient(tls);
        this.base = base;
        this.secret = secret;
    }

    private synchronized String ensureConnected() throws Exception {
        if (instance == null) {
            JsonObject health = request("GET", "/health", null);
            String id = health.get("instance").getAsString();
            if (!id.matches("[a-f0-9]{32}")) throw new SignalException("ENGINE_UNAVAILABLE");
            processId = health.get("pid").getAsLong();
            instance = id;
        }
        return instance;
    }

    boolean local() { return "127.0.0.1".equals(base.getHost()); }

    public long processId() {
        return processId;
    }

    boolean ownsProcess(long pid) throws Exception {
        ensureConnected();
        return processId == pid;
    }

    /** One Java adapter long poll, independent of client count and session SQL. */
    public JsonObject sources(long afterRevision) throws Exception {
        String expected = ensureConnected();
        JsonObject result = request("GET", "/v1/sources?after=" + Math.max(0, afterRevision), null);
        if (!expected.equals(result.get("instance").getAsString())) {
            instance = null;
            throw new SignalException("ENGINE_CHANGED");
        }
        return result;
    }

    public JsonObject control(JsonObject body) throws Exception {
        body = body.deepCopy();
        body.addProperty("instance", ensureConnected());
        return request("POST", "/v1/control", body);
    }

    private JsonObject request(String method, String path, JsonObject body) throws Exception {
        HttpRequest request =
                HttpRequest.newBuilder(base.resolve(path))
                        .timeout(Duration.ofSeconds(12))
                        .header("X-MMR-Media-Key", secret)
                        .header("Content-Type", "application/json")
                        .method(
                                method,
                                body == null
                                        ? HttpRequest.BodyPublishers.noBody()
                                        : HttpRequest.BodyPublishers.ofString(body.toString()))
                        .build();
        var reply = client.send(request, HttpResponse.BodyHandlers.ofInputStream());
        try (var input = reply.body()) {
            // Full instance source snapshots cover many rooms; SDP/control replies keep the tighter
            // cap.
            int maximum = path.startsWith("/v1/sources?") ? 2 * 1024 * 1024 : 128 * 1024;
            byte[] bytes = input.readNBytes(maximum + 1);
            if (bytes.length > maximum) throw new SignalException("MEDIA_CONTROL_LIMIT");
            JsonObject result =
                    JsonParser.parseString(
                                    new String(bytes, java.nio.charset.StandardCharsets.UTF_8))
                            .getAsJsonObject();
            if (reply.statusCode() != 200) {
                String code =
                        result.has("code")
                                ? result.get("code").getAsString()
                                : "MEDIA_CONTROL_FAILED";
                if (!java.util.Set.of(
                                "MEDIA_BUSY",
                                "VIDEO_VIEWPORT_LIMIT",
                                "ENGINE_CHANGED",
                                "LEASE_EXPIRED",
                                "ALREADY_PUBLISHING",
                                "ALREADY_SUBSCRIBED",
                                "SHARE_IN_USE",
                                "INVALID_MEDIA_KIND",
                                "SOURCE_UNAVAILABLE",
                                "REQUEST_CONFLICT",
                                "OFFER_REJECTED",
                                "ICE_TIMEOUT",
                                "MEDIA_CLOSED",
                                "MEDIA_REUSE_EXPIRED")
                        .contains(code)) code = "MEDIA_CONTROL_FAILED";
                if ("ENGINE_CHANGED".equals(code)) instance = null;
                throw new SignalException(code);
            }
            return result;
        }
    }

    @Override
    public void close() {
        client.close();
    }

    public void shutdown() {
        try {
            request("POST", "/shutdown", new JsonObject());
        } catch (Exception ignored) {
        }
    }

    @Override
    public String toString() {
        return "VideoEngineClient[redacted]";
    }
}
