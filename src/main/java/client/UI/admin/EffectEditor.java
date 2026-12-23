package client.UI.admin;

import client.UI.screens.ExploreScreen;
import com.google.gson.JsonObject;
import java.util.concurrent.CompletableFuture;

/** Only the authenticated admin screen supplies this bridge to the bundled studio. */
final class EffectEditor implements ExploreScreen.SystemEditor {
    private final AdminScreen screen;

    EffectEditor(AdminScreen screen) {
        this.screen = screen;
    }

    @Override
    public CompletableFuture<JsonObject> request(String method, JsonObject input) {
        String action = switch (method) {
            case "page" -> "ADMIN_EFFECT_LIST";
            case "image" -> "ADMIN_EFFECT_IMAGE";
            case "chunk" -> "ADMIN_EFFECT_CHUNK";
            case "change" -> "ADMIN_EFFECT_CHANGE";
            default -> throw new IllegalArgumentException(method);
        };
        if ("change".equals(method) && "DELETE".equals(Glass.str(input, "op"))
                && !Glass.confirm(screen, "Xóa mẫu khỏi bản nháp?",
                    "Không thể hoàn tác. Người dùng sẽ thấy thay đổi sau khi đồng bộ.")) {
            var cancelled = new JsonObject();
            cancelled.addProperty("cancelled", true);
            return CompletableFuture.completedFuture(cancelled);
        }
        var result = new CompletableFuture<JsonObject>();
        screen.load(action, input, result::complete,
                () -> result.completeExceptionally(new IllegalStateException(action)));
        return result;
    }
}
