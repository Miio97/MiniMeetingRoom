package client.UI.admin;

import static org.junit.jupiter.api.Assertions.*;

import com.google.gson.*;

import javafx.application.Platform;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.CheckBox;
import javafx.scene.control.TextField;

import org.junit.jupiter.api.Test;

import support.FxTestSupport;

import java.util.concurrent.*;

class AdminScreenTest {
    private static <T> T fx(Callable<T> task) throws Exception {
        var future = new FutureTask<>(task);
        Platform.runLater(future);
        return future.get(10, TimeUnit.SECONDS);
    }

    private static Button button(AdminScreen screen, String prefix) {
        return screen.lookupAll(".button").stream()
                .filter(Button.class::isInstance)
                .map(Button.class::cast)
                .filter(b -> b.getText().startsWith(prefix))
                .findFirst()
                .orElseThrow();
    }

    @Test
    void serverCardsShowLiveDataAndOnlyAdmissionControls() throws Exception {
        FxTestSupport.start();
        var live = JsonParser.parseString("""
            {"hosts":{
               "backend":{"online":true,"ram":36,"cpu":22,"disk":40,"up":12,"upLimit":100},
               "sfu-01":{"online":true,"revision":2,"peak":93,"automatic":true,"ram":93,"ramGb":8,"cpu":69,"disk":50,"up":50,"down":21,"upLimit":100},
               "sfu-02":{"online":true,"ram":48,"ramGb":8,"cpu":30,"disk":15,"up":20},
               "stun":{"online":false,"ram":99}}}
            """).getAsJsonObject();
        var screen = fx(() -> {
            var view = new AdminScreen((action, body) -> action.equals("ADMIN_LIVE")
                    ? CompletableFuture.completedFuture(live) : new CompletableFuture<>(),
                    new JsonObject(), "Quản trị", () -> {});
            new Scene(view, 1380, 860);
            view.applyCss();
            view.layout();
            button(view, "Máy chủ").fire();
            return view;
        });
        fx(() -> {
            try {
                screen.applyCss();
                screen.layout();
                assertEquals(4, screen.lookupAll(".server-card").size());
                ((Button) screen.lookup("#details-sfu-01")).fire();
                screen.applyCss();
                screen.layout();
                assertEquals(1, screen.lookupAll(".selected-server").size());
                assertFalse(button(screen, "Ngừng nhận mới").isDisabled());
                assertTrue(button(screen, "Mở nhận lại").isDisabled());
                assertTrue(button(screen, "Cảnh báo").isVisible());
                var text = screen.lookupAll(".label").stream().map(n -> ((javafx.scene.control.Label)n).getText()).toList();
                assertTrue(text.contains("93%"));
                assertTrue(text.contains("50.0 Mbps"));
                assertFalse(text.contains("99%"));
                assertTrue(text.contains("Chi tiết  ·  SFU 01"));
                if (Boolean.getBoolean("mmr.snapshot")) FxTestSupport.snapshot(screen, "target/vps-admin.png");
                var panel = (ServerPanel) screen.lookup("#server-details").getParent();
                panel.resize(610, 810);
                panel.layout();
                assertEquals(2, ((javafx.scene.layout.GridPane) panel.getChildren().getFirst()).getColumnCount());
                panel.update(new JsonObject());
                assertFalse(screen.lookupAll(".label").stream().anyMatch(n -> "93%".equals(((javafx.scene.control.Label)n).getText())));
            } finally {
                screen.dispose();
            }
            return null;
        });
    }

    @Test
    void exploreKeepsCategoryAndRevisionAndIgnoresLateReplies() throws Exception {
        FxTestSupport.start();
        var delayed = new CompletableFuture<JsonObject>();
        var saved = new CompletableFuture<JsonObject>();
        var view = fx(() -> {
            var screen = new AdminScreen((action, body) -> {
                if (action.equals("ADMIN_EFFECT_LIST")) {
                    if (body.get("kind").getAsString().equals("STICKER")) return delayed;
                    return CompletableFuture.completedFuture(JsonParser.parseString(
                            "{\"items\":[],\"revision\":9,\"chunkBytes\":73728}").getAsJsonObject());
                }
                if (action.equals("ADMIN_EFFECT_CHANGE")) saved.complete(body);
                return new CompletableFuture<>();
            }, new JsonObject(), "Hà", () -> {});
            new Scene(screen, 1050, 710);
            screen.applyCss();
            screen.layout();
            button(screen, "Khám phá").fire();
            button(screen, "Filter").fire();
            return screen;
        });
        try {
            delayed.complete(JsonParser.parseString(
                    "{\"items\":[],\"revision\":2,\"chunkBytes\":73728}").getAsJsonObject());
            fx(() -> {
                button(view, "+ Thêm filter").fire();
                view.applyCss();
                view.layout();
                assertEquals(13, view.lookupAll(".slider").size());
                var name = view.lookupAll(".text-field").stream()
                        .filter(n -> n instanceof TextField f && "Tên hiệu ứng".equals(f.getPromptText()))
                        .map(TextField.class::cast).findFirst().orElseThrow();
                name.setText("Nắng nhẹ");
                button(view, "Lưu").fire();
                return null;
            });
            var request = saved.get(2, TimeUnit.SECONDS);
            assertEquals(9, request.get("revision").getAsInt());
            assertEquals("FILTER", request.get("kind").getAsString());
            assertEquals("Nắng nhẹ", request.get("name").getAsString());
            assertEquals(100, request.getAsJsonObject("options").get("amount").getAsInt());
        } finally {
            fx(() -> { view.dispose(); return null; });
        }
    }

    @Test
    void trashRequiresAnExplicitSelectionAndDoesNotOfferRestore() throws Exception {
        FxTestSupport.start();
        var commands = new java.util.ArrayList<String>();
        var screen =
                fx(
                        () -> {
                            var view =
                                    new AdminScreen(
                                            (action, body) -> {
                                                commands.add(action);
                                                if (action.equals("ADMIN_TRASH"))
                                                    return CompletableFuture.completedFuture(
                                                            JsonParser.parseString(
                                                                            """
{"items":[{"id":53,"title":"Họp lớp","detail":"11","owner":"Hà","date":"2026-12-01"}]}
""")
                                                                    .getAsJsonObject());
                                                return new CompletableFuture<>();
                                            },
                                            new JsonObject(),
                                            "Hà",
                                            () -> {});
                            new Scene(view, 1200, 780);
                            view.applyCss();
                            view.layout();
                            button(view, "Thùng rác").fire();
                            return view;
                        });
        fx(
                () -> {
                    try {
                        screen.applyCss();
                        screen.layout();
                        var remove = button(screen, "Xóa vĩnh viễn");
                        assertTrue(remove.isDisabled());
                        var all =
                                screen.lookupAll(".check-box").stream()
                                        .filter(CheckBox.class::isInstance)
                                        .map(CheckBox.class::cast)
                                        .filter(b -> "Chọn toàn bộ trang".equals(b.getText()))
                                        .findFirst()
                                        .orElseThrow();
                        all.fire();
                        assertFalse(remove.isDisabled());
                        assertTrue(remove.getText().contains("(1)"));
                        all.fire();
                        assertTrue(remove.isDisabled());
                        assertTrue(
                                screen.lookupAll(".button").stream()
                                        .noneMatch(
                                                n ->
                                                        n instanceof Button b
                                                                && b.getText()
                                                                        .contains("Khôi phục")));
                        assertFalse(commands.contains("ADMIN_PURGE"));
                    } finally {
                        screen.dispose();
                    }
                    return null;
                });
    }
}
