package server.api;

import com.google.gson.*;
import com.sun.net.httpserver.HttpExchange;

import java.io.IOException;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.util.Optional;

public final class ApiJson {
    public static final Gson JSON = new Gson();
    private static final int MAX_JSON = 16 * 1024;

    private ApiJson() {}

    public static JsonObject body(HttpExchange exchange) throws IOException {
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

    public static String text(JsonObject object, String name) {
        var value = object.get(name);
        if (value == null || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isString())
            throw new ApiError(400, "INVALID_REQUEST");
        return value.getAsString();
    }

    public static void reply(HttpExchange exchange, int status, Object value) throws IOException {
        byte[] bytes = JSON.toJson(value).getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
        exchange.sendResponseHeaders(status, bytes.length);
        exchange.getResponseBody().write(bytes);
    }
}
