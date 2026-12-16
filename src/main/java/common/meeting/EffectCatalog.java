package common.meeting;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.Objects;

/** Small, public presets shared by the signaling server and offline desktop client. */
public final class EffectCatalog {
    private static final JsonObject DEFAULTS = load();

    private EffectCatalog() {}

    private static JsonObject load() {
        try (var stream = Objects.requireNonNull(EffectCatalog.class.getResourceAsStream("/effects/studio.json"));
             var reader = new InputStreamReader(stream, StandardCharsets.UTF_8)) {
            return JsonParser.parseReader(reader).getAsJsonObject();
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
    }

    public static JsonObject defaults() {
        return DEFAULTS.deepCopy();
    }
}
