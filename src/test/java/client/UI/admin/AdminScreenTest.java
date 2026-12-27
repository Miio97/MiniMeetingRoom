package client.UI.admin;

import static org.junit.jupiter.api.Assertions.*;

import com.google.gson.*;

import javafx.application.Platform;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.CheckBox;
import javafx.scene.control.ContentDisplay;
import javafx.scene.control.Label;
import javafx.scene.control.ProgressBar;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.TextField;
import javafx.scene.control.ToggleButton;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.Region;
import javafx.scene.paint.Color;
import javafx.scene.web.WebView;

import org.junit.jupiter.api.Test;

import support.FxTestSupport;

import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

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

    private static TextField nameField(AdminScreen screen) {
        return screen.lookupAll(".text-field").stream().map(TextField.class::cast)
                .filter(f -> "Mini Meeting Room".equals(f.getPromptText())).findFirst().orElseThrow();
    }

    @Test
    void switchingSettingsSharesPendingReadsAndDoesNotReplaceAnEdit() throws Exception {
        FxTestSupport.start();
        var time = new AtomicLong();
        var count = new AtomicInteger();
        var initial = new CompletableFuture<JsonObject>();
        var refresh = new CompletableFuture<JsonObject>();
        var view = fx(() -> {
            var screen = new AdminScreen((action, body) -> {
                if (!action.equals("ADMIN_DRAFT")) return new CompletableFuture<>();
                return count.incrementAndGet() == 1 ? initial : refresh;
            }, new JsonObject(), "Admin", () -> {}, time::get);
            new Scene(screen, 1280, 800);
            screen.applyCss();
            screen.layout();
            button(screen, "Cấu hình và cập nhật").fire();
            button(screen, "Giới hạn").fire();
            button(screen, "Ứng dụng").fire();
            return screen;
        });
        try {
            assertEquals(1, count.get());
            initial.complete(JsonParser.parseString("{\"name\":\"Initial\",\"revision\":1}").getAsJsonObject());
            fx(() -> {
                button(view, "Giới hạn").fire();
                button(view, "Ứng dụng").fire();
                assertEquals("Initial", nameField(view).getText());
                assertEquals(1, count.get());
                time.set(TimeUnit.SECONDS.toNanos(301));
                button(view, "Ứng dụng").fire();
                assertEquals(2, count.get());
                assertEquals("Initial", nameField(view).getText());
                nameField(view).setText("Editing");
                return null;
            });
            refresh.complete(JsonParser.parseString("{\"name\":\"Remote\",\"revision\":2}").getAsJsonObject());
            fx(() -> {
                assertEquals("Editing", nameField(view).getText());
                button(view, "Ứng dụng").fire();
                assertEquals("Remote", nameField(view).getText());
                assertEquals(2, count.get());
                view.reload();
                assertEquals(3, count.get());
                return null;
            });
        } finally {
            fx(() -> { view.dispose(); return null; });
        }
    }

    @Test
    void listsSeparateFiltersAndPagesAndDiscardCachedCopiesOnWrite() throws Exception {
        FxTestSupport.start();
        var calls = new AtomicInteger();
        var cache = new AdminReadCache((action, body) -> {
            calls.incrementAndGet();
            var page = new JsonObject();
            page.add("items", new JsonArray());
            return CompletableFuture.completedFuture(page);
        }, System::nanoTime);
        var query = new JsonObject();
        query.addProperty("before", 20);
        fx(() -> {
            cache.request("ADMIN_FEEDBACK", query, false,
                    (data, error) -> data.getAsJsonArray("items").add("local edit"));
            return null;
        });
        fx(() -> {
            var copy = new CompletableFuture<JsonObject>();
            cache.request("ADMIN_FEEDBACK", query, false, (data, error) -> copy.complete(data));
            assertTrue(copy.isDone());
            assertTrue(copy.join().getAsJsonArray("items").isEmpty());
            assertEquals(1, calls.get());
            var filter = query.deepCopy();
            filter.addProperty("state", "DONE");
            cache.request("ADMIN_FEEDBACK", filter, false, (data, error) -> {});
            filter.addProperty("before", 10);
            cache.request("ADMIN_FEEDBACK", filter, false, (data, error) -> {});
            assertEquals(3, calls.get());
            cache.request("ADMIN_REPLY", new JsonObject(), false, (data, error) -> {});
            cache.request("ADMIN_REPLY", new JsonObject(), false, (data, error) -> {});
            return null;
        });
        fx(() -> {
            cache.request("ADMIN_FEEDBACK", query, false, (data, error) -> {});
            assertEquals(6, calls.get());
            return null;
        });
    }

    @Test
    void freshServerSamplesExpireAndImageChunksAreScopedToContentAndOffset() throws Exception {
        FxTestSupport.start();
        var time = new AtomicLong();
        var calls = new AtomicInteger();
        var cache = new AdminReadCache((action, body) -> {
            calls.incrementAndGet();
            return CompletableFuture.completedFuture(new JsonObject());
        }, time::get);
        var image = JsonParser.parseString("{\"id\":1,\"hash\":\"first\",\"offset\":0}").getAsJsonObject();
        fx(() -> {
            cache.request("ADMIN_EFFECT_IMAGE", image, false, (data, error) -> {});
            cache.request("ADMIN_LIVE", new JsonObject(), false, (data, error) -> {});
            return null;
        });
        fx(() -> {
            assertNotNull(cache.recentLive());
            time.set(TimeUnit.SECONDS.toNanos(5));
            assertNull(cache.recentLive());
            cache.request("ADMIN_EFFECT_IMAGE", image, false, (data, error) -> {});
            assertEquals(2, calls.get());
            var next = image.deepCopy();
            next.addProperty("offset", 73728);
            cache.request("ADMIN_EFFECT_IMAGE", next, false, (data, error) -> {});
            var changed = image.deepCopy();
            changed.addProperty("hash", "second");
            cache.request("ADMIN_EFFECT_IMAGE", changed, false, (data, error) -> {});
            assertEquals(4, calls.get());
            cache.clear();
            cache.request("ADMIN_EFFECT_IMAGE", image, false, (data, error) -> {});
            assertEquals(5, calls.get());
            return null;
        });
    }

    @Test
    void oldReadCannotReplaceDataFetchedAfterSave() throws Exception {
        FxTestSupport.start();
        var old = new CompletableFuture<JsonObject>();
        var calls = new AtomicInteger();
        var latest = new JsonObject();
        latest.addProperty("revision", 2);
        var cache = new AdminReadCache((action, body) ->
                calls.incrementAndGet() == 1 ? old : CompletableFuture.completedFuture(latest), System::nanoTime);
        var shown = new java.util.ArrayList<JsonObject>();
        fx(() -> {
            cache.request("ADMIN_DRAFT", new JsonObject(), false, (data, error) -> {
                if (error == null) shown.add(data);
            });
            cache.request("ADMIN_SAVE", new JsonObject(), false, (data, error) -> {});
            cache.request("ADMIN_DRAFT", new JsonObject(), false, (data, error) -> shown.add(data));
            return null;
        });
        old.complete(new JsonObject());
        fx(() -> {
            cache.request("ADMIN_DRAFT", new JsonObject(), false, (data, error) -> shown.add(data));
            assertEquals(java.util.List.of(latest, latest), shown);
            assertEquals(3, calls.get());
            return null;
        });
    }

    @Test
    void lateDenialOnPreviousTabAlsoLocksCachedPages() throws Exception {
        FxTestSupport.start();
        var denial = new CompletableFuture<JsonObject>();
        var view = fx(() -> {
            var screen = new AdminScreen((action, body) -> switch (action) {
                case "ADMIN_DRAFT" -> CompletableFuture.completedFuture(new JsonObject());
                case "ADMIN_OVERVIEW" -> denial;
                default -> new CompletableFuture<>();
            }, new JsonObject(), "Admin", () -> {});
            new Scene(screen, 1280, 800);
            screen.applyCss();
            screen.layout();
            button(screen, "Cấu hình và cập nhật").fire();
            return screen;
        });
        fx(() -> { assertNotNull(nameField(view)); return null; });
        denial.completeExceptionally(new common.signaling.SignalException("ADMIN_REQUIRED"));
        fx(() -> {
            button(view, "Cấu hình và cập nhật").fire();
            assertTrue(button(view, "Đồng bộ").isDisabled());
            assertTrue(view.lookupAll(".label").stream().map(Label.class::cast)
                    .anyMatch(l -> l.getText().contains("không còn quyền quản trị")));
            assertTrue(view.lookupAll(".text-field").stream().map(TextField.class::cast)
                    .noneMatch(f -> "Mini Meeting Room".equals(f.getPromptText())));
            view.dispose();
            return null;
        });
    }

    @Test
    void liveLoadComparesAgainstTheLastSampleBeforeJoiningOrLeaving() throws Exception {
        FxTestSupport.start();
        fx(() -> {
            var screen = new AdminScreen((action, body) -> new CompletableFuture<>(),
                    new JsonObject(), "Admin", () -> {});
            var scene = new Scene(screen, 1280, 800);
            scene.getStylesheets().add(getClass().getResource("/styles/app.css").toExternalForm());
            screen.getStyleClass().add("light-mode");
            screen.applyCss();
            screen.layout();
            try {
                var sample = JsonParser.parseString("""
                    {"meeting":1,"hosts":{"sfu-01":{"online":true,"time":1000,"cpu":12,"ram":50,
                    "ramGb":2,"disk":30,"up":1,"down":2}}}
                    """).getAsJsonObject();
                var sfu = sample.getAsJsonObject("hosts").getAsJsonObject("sfu-01");
                java.util.function.Predicate<String> shows = text -> screen.lookupAll(".label").stream()
                        .anyMatch(n -> n instanceof Label l && l.getText().contains(text));
                screen.update(sample.deepCopy());
                assertFalse(shows.test("điểm %"));
                sample.addProperty("meeting", 2);
                screen.update(sample.deepCopy());
                assertTrue(shows.test("1 → 2 người (+1)"));
                assertTrue(shows.test("Chờ mẫu mới"));
                sfu.addProperty("time", 6000);
                sfu.addProperty("cpu", 16);
                sfu.addProperty("ram", 51);
                sfu.addProperty("up", 3.5);
                screen.update(sample.deepCopy());
                assertTrue(shows.test("+4.00 điểm %"));
                assertTrue(shows.test("+20.48 MiB"));
                assertTrue(shows.test("+2.50 Mbps"));
                assertTrue(shows.test("Không đổi"));
                sfu.addProperty("time", 11000);
                sfu.addProperty("up", 4);
                screen.update(sample.deepCopy());
                assertTrue(shows.test("+3.00 Mbps"));
                sample.addProperty("meeting", 1);
                sfu.addProperty("time", 16000);
                sfu.addProperty("up", 1.5);
                screen.update(sample.deepCopy());
                assertTrue(shows.test("2 → 1 người (-1)"));
                assertTrue(shows.test("-2.50 Mbps"));
                button(screen, "Lấy mốc").fire();
                assertTrue(shows.test("Chờ mẫu mới"));
                sfu.addProperty("online", false);
                screen.update(sample.deepCopy());
                sfu.addProperty("online", true);
                sfu.addProperty("time", 41000);
                screen.update(sample);
                assertFalse(shows.test("điểm %"));
            } finally {
                screen.dispose();
            }
            return null;
        });
    }

    @Test
    void overviewFitsFourStatsOnDesktopAndReflowsOnResize() throws Exception {
        FxTestSupport.start();
        var overview = JsonParser.parseString("""
                {"users":13,"rooms":24,"schedules":11,"idleUsers":0,"idleRooms":0,"storedRooms":24,
                 "online":1,"meeting":0,"activeRooms":0,"peakRooms":2,"waiting":0,"feedback":3,"trash":5,
                 "upcomingSchedules":2,"completedSchedules":9,
                 "scheduleDays":[0,0,1,0,0,2,1,3,0,0,0,1,0,1],
                 "hosts":{"backend":{"online":true,"peak":84,"ram":84,"cpu":27.9,"disk":40,"up":1.25,"down":3.4},
                          "sfu-01":{"online":true,"peak":73,"ram":73,"cpu":14.1,"disk":32,"up":30,"down":26},
                          "sfu-02":{"online":true,"ram":39,"cpu":9.8,"disk":25,"up":12,"down":7},
                          "stun":{"online":false,"ram":99}}}
                """).getAsJsonObject();
        var nodes = JsonParser.parseString("""
                {"items":[{"sfuId":"sfu-01","name":"SFU 01","activeRooms":0},
                          {"sfuId":"sfu-02","name":"SFU 02","activeRooms":0}]}
                """).getAsJsonObject();
        var growth = new JsonArray();
        int[] dailyCounts = {0, 1, 0, 2, 1, 0, 0, 1};
        for (int i = 0; i < 8; i++) {
            var day = new JsonObject();
            day.addProperty("date", "2026-12-" + (14 + i));
            day.addProperty("count", dailyCounts[i]);
            growth.add(day);
        }
        overview.add("growth", growth);
        var screen = fx(() -> {
            var view = new AdminScreen((action, body) -> CompletableFuture.completedFuture(
                    action.equals("ADMIN_SFU_LIST") ? nodes : overview),
                    new JsonObject(), "MiniMeeting Admin", () -> {});
            var scene = new Scene(view, 1915, 1010);
            scene.getStylesheets().add(getClass().getResource("/styles/app.css").toExternalForm());
            view.getStyleClass().add("light-mode");
            return view;
        });
        fx(() -> {
            try {
                for (int[] size : new int[][] {{1915, 1010}, {1000, 650}, {1280, 720}, {1380, 860}}) {
                    screen.resize(size[0], size[1]);
                    screen.applyCss();
                    screen.layout();
                    // The grid switches columns once the scroll pane assigns its content width.
                    screen.layout();
                    assertEquals(Color.web("#E9EFEA"), screen.getBackground().getFills().getFirst().getFill());
                    var stats = screen.lookupAll(".stat");
                    assertEquals(4, stats.size());
                    assertTrue(screen.lookupAll(".overview .pane-glass SVGPath").isEmpty());
                    var grid = (GridPane) stats.iterator().next().getParent();
                    assertEquals(size[0] >= 1280 ? 4 : 2, grid.getColumnCount());
                    assertEquals(9, screen.lookupAll(".host-metrics .progress-bar").size());
                    assertEquals(2, screen.lookupAll(".stat .progress-bar").size());
                    assertEquals(2, screen.lookupAll(".stat Canvas").size());
                    for (var stat : stats) {
                        assertTrue(((Region) stat).getHeight() <= 205);
                        assertTrue(stat.getBoundsInParent().getMaxX() <= grid.getWidth());
                        for (var item : stat.lookupAll(".stat-pill")) {
                            var badge = (Region) item;
                            assertTrue(badge.getWidth() >= badge.prefWidth(-1) - 1);
                        }
                    }
                    var scroll = (ScrollPane) screen.lookup(".scroll-pane");
                    if (Boolean.getBoolean("mmr.snapshot")) {
                        FxTestSupport.snapshot(screen, "target/admin-overview-" + size[0] + ".png");
                        if (size[0] == 1000) {
                            scroll.setVvalue(1);
                            FxTestSupport.snapshot(screen, "target/admin-overview-servers.png");
                            scroll.setVvalue(0);
                        }
                    }
                    if (size[0] >= 1280) {
                        double content = scroll.getContent().getLayoutBounds().getHeight();
                        double viewport = scroll.getViewportBounds().getHeight();
                        assertTrue(content <= viewport, size[0] + "px: " + content + " > " + viewport);
                    }
                    if (size[0] == 1280 && Boolean.getBoolean("mmr.snapshot")) {
                        var toggle = (ToggleButton) screen.lookup(".rail-toggle");
                        toggle.fire();
                        FxTestSupport.snapshot(screen, "target/admin-overview-collapsed.png");
                        toggle.fire();
                    }
                }
                if (Boolean.getBoolean("mmr.snapshot")) {
                    var joined = overview.deepCopy();
                    joined.addProperty("meeting", 1);
                    joined.addProperty("activeRooms", 1);
                    var host = joined.getAsJsonObject("hosts").getAsJsonObject("sfu-01");
                    host.addProperty("assigned", 1);
                    host.addProperty("cpu", 18.2);
                    host.addProperty("up", 37.8);
                    host.addProperty("down", 24.5);
                    screen.update(joined);
                    screen.resize(1440, 960);
                    screen.applyCss();
                    screen.layout();
                    FxTestSupport.snapshot(screen, "target/admin-load-change.png");
                }
                screen.getStyleClass().remove("light-mode");
                screen.applyCss();
                screen.layout();
                assertEquals("Khám phá", button(screen, "Khám phá").getText());
                assertEquals("Trợ giúp và phản hồi · 3", button(screen, "Trợ giúp và phản hồi").getText());
                assertEquals("Thùng rác · 5", button(screen, "Thùng rác").getText());
                assertEquals(Color.web("#0D1C17"), screen.getBackground().getFills().getFirst().getFill());
                if (Boolean.getBoolean("mmr.snapshot"))
                    FxTestSupport.snapshot(screen, "target/admin-overview-dark.png");
            } finally {
                screen.dispose();
            }
            return null;
        });
    }

    @Test
    void cardsUseDailyRegistrationsAndKeepTotalsWhenLiveCountsRefresh() throws Exception {
        FxTestSupport.start();
        fx(() -> {
            var stats = new OverviewStats();
            stats.overview(JsonParser.parseString("""
                    {"users":20,"rooms":31,"storedRooms":28,"idleRooms":2,"idleUsers":5,
                     "schedules":10,"upcomingSchedules":4,"completedSchedules":6,
                     "signupDays":[{"count":0},{"count":1}],"growth":[{"count":2},{"count":7}]}
                    """).getAsJsonObject(), "MONTH");
            stats.live(JsonParser.parseString("""
                    {"online":8,"activeRooms":2,"peakRooms":4,"meeting":5,"waiting":1}
                    """).getAsJsonObject());
            var labels = stats.lookupAll(".label").stream().map(n -> ((Label) n).getText()).toList();
            assertTrue(labels.contains("+1 hôm nay  ·  5%"));
            assertTrue(labels.contains("8 trực tuyến   ·   12 ngoại tuyến"));
            assertTrue(labels.contains("Đang họp 5   ·   Chờ 1"));
            assertTrue(labels.contains("75% tài khoản hoạt động"));
            var progress = stats.lookupAll(".progress-bar").stream()
                    .map(n -> ((ProgressBar) n).getProgress()).sorted().toList();
            assertEquals(java.util.List.of(.25, .5), progress);
            return null;
        });
    }

    private static void assertControlHeights(AdminScreen screen) {
        screen.applyCss();
        screen.layout();
        for (var selector : java.util.List.of(".text-field", ".combo-box", ".color-picker",
                ".sheet .button", ".button.round", ".rail-toggle", ".sign-out")) {
            for (var node : screen.lookupAll(selector)) {
                if (!(node instanceof Region control) || !control.isManaged() || !control.isVisible()) continue;
                assertEquals(36, control.getHeight(), 0.01, control::toString);
                if (control.getStyleClass().contains("round"))
                    assertEquals(36, control.getWidth(), 0.01);
            }
        }
    }

    @Test
    void adminPagesShareSingleLineControlSizes() throws Exception {
        FxTestSupport.start();
        var screen = fx(() -> {
            var view = new AdminScreen((action, body) -> action.equals("ADMIN_DRAFT")
                    ? CompletableFuture.completedFuture(new JsonObject()) : new CompletableFuture<>(),
                    new JsonObject(), "Quản trị", () -> {});
            var scene = new Scene(view, 1230, 800);
            scene.getStylesheets().add(getClass().getResource("/styles/app.css").toExternalForm());
            assertControlHeights(view);
            button(view, "Cấu hình và cập nhật").fire();
            return view;
        });
        try {
            for (var page : java.util.List.of("Ứng dụng", "Giới hạn", "Bảo trì", "Bản cập nhật",
                    "Nhật ký", "Khám phá", "Thùng rác", "Máy chủ")) {
                fx(() -> { button(screen, page).fire(); return null; });
                fx(() -> {
                    assertControlHeights(screen);
                    if (page.equals("Bảo trì")) {
                        assertNotNull(screen.lookup(".combo-box"));
                        assertTrue(((Region) screen.lookup(".text-area")).getHeight() > 36);
                    }
                    return null;
                });
            }
        } finally {
            fx(() -> { screen.dispose(); return null; });
        }
    }

    @Test
    void olderServerStagesLogoLocallyUntilConfirmation(@org.junit.jupiter.api.io.TempDir java.nio.file.Path dir)
            throws Exception {
        FxTestSupport.start();
        var encoded = LogoImageTest.preparedLogo(dir);
        var sent = new CompletableFuture<JsonObject>();
        var profile = JsonParser.parseString("{\"revision\":4,\"name\":\"MiniMeeting\",\"admin\":true}")
                .getAsJsonObject();
        var screen = fx(() -> {
            var root = new AdminScreen((type, body) -> switch (type) {
                case "ADMIN_DRAFT", "ADMIN_SYNC_PREVIEW" ->
                        CompletableFuture.failedFuture(new common.signaling.SignalException("UNKNOWN_OPERATION"));
                case "ADMIN_SAVE" -> {
                    sent.complete(body);
                    yield CompletableFuture.completedFuture(new JsonObject());
                }
                default -> new CompletableFuture<>();
            }, profile, "Quản trị viên", () -> {});
            new Scene(root, 1380, 860);
            root.applyCss();
            root.layout();
            button(root, "Cấu hình và cập nhật").fire();
            return root;
        });
        try {
            fx(() -> {
                screen.applyCss();
                screen.layout();
                assertTrue(screen.localDraft());
                assertFalse(button(screen, "Chọn logo").isDisabled());
                assertTrue(screen.lookupAll(".label").stream().anyMatch(n ->
                        n instanceof javafx.scene.control.Label l && l.getText().contains("200 KB")));
                if (Boolean.getBoolean("mmr.snapshot")) FxTestSupport.snapshot(screen, "target/admin-logo.png");
                var patch = new JsonObject();
                patch.addProperty("revision", 4);
                patch.addProperty("logo", encoded);
                screen.saveDraft(patch);
                return null;
            });
            var preview = new CompletableFuture<JsonObject>();
            fx(() -> {
                assertFalse(sent.isDone());
                screen.load("ADMIN_SYNC_PREVIEW", new JsonObject(), preview::complete);
                return null;
            });
            var confirmed = preview.get(5, TimeUnit.SECONDS);
            assertFalse(sent.isDone());
            assertEquals("[\"logo\"]", confirmed.get("changes").toString());
            fx(() -> { screen.publishConfirmed(confirmed); return null; });
            var patch = sent.get(5, TimeUnit.SECONDS);
            assertEquals(encoded, patch.get("logo").getAsString());
            assertEquals(4, patch.get("revision").getAsInt());
            assertFalse(patch.has("admin"));
        } finally {
            fx(() -> { screen.dispose(); return null; });
        }
    }

    @Test
    void feedbackFiltersHaveEqualHeights() throws Exception {
        FxTestSupport.start();
        fx(() -> {
            var screen = new AdminScreen((action, body) -> new CompletableFuture<>(),
                    new JsonObject(), "Quản trị", () -> {});
            try {
                var scene = new Scene(screen, 1152, 760);
                scene.getStylesheets().add(getClass().getResource("/styles/app.css").toExternalForm());
                button(screen, "Trợ giúp và phản hồi").fire();
                screen.applyCss();
                screen.layout();
                var filters = (Region) screen.lookup(".feedback-filters");
                assertEquals(4, filters.getChildrenUnmodifiable().size());
                for (var control : filters.getChildrenUnmodifiable()) {
                    assertEquals(36, ((Region) control).getHeight(), 0.01);
                }
            } finally {
                screen.dispose();
            }
            return null;
        });
    }

    @Test
    void collapsedSidebarKeepsNavigationAndRestoresTheActivePage() throws Exception {
        FxTestSupport.start();
        fx(() -> {
            var screen = new AdminScreen((action, body) -> new CompletableFuture<>(),
                    new JsonObject(), "Quản trị", () -> {});
            try {
                var scene = new Scene(screen, 1152, 760);
                scene.getStylesheets().add(getClass().getResource("/styles/app.css").toExternalForm());
                screen.getStyleClass().add("light-mode");
                screen.applyCss();
                screen.layout();
                var rail = (Region) screen.lookup(".rail");
                var toggle = (ToggleButton) rail.lookup(".rail-toggle");
                var scroll = (ScrollPane) screen.lookup(".scroll-pane");
                var signOut = button(screen, "Đăng xuất");
                assertSame(signOut, rail.lookup(".sign-out"));
                assertEquals(javafx.geometry.Pos.CENTER, signOut.getAlignment());
                assertTrue(rail.lookupAll(".label").stream()
                        .noneMatch(node -> ((Label) node).getText().contains("Cập nhật lúc")));
                double expanded = rail.getWidth();
                double before = scroll.getWidth();
                toggle.fire();
                screen.applyCss();
                screen.layout();
                assertTrue(rail.getWidth() < expanded);
                assertTrue(scroll.getWidth() > before);
                var arrow = (javafx.scene.shape.SVGPath) toggle.lookup("SVGPath");
                assertNotEquals(toggle.getBackground().getFills().getFirst().getFill(), arrow.getStroke());
                assertEquals("Mở rộng thanh bên", toggle.getAccessibleText());
                for (var item : rail.lookupAll(".nav")) {
                    var b = (Button) item;
                    assertEquals(ContentDisplay.GRAPHIC_ONLY, b.getContentDisplay());
                    assertEquals(b.getText(), b.getTooltip().getText());
                    assertNotNull(b.getGraphic());
                }
                var servers = button(screen, "Máy chủ");
                servers.fire();
                assertTrue(toggle.isSelected());
                var details = screen.lookup("#server-details");
                assertNotNull(details);
                toggle.fire();
                screen.applyCss();
                screen.layout();
                assertEquals(expanded, rail.getWidth());
                assertEquals(ContentDisplay.LEFT, servers.getContentDisplay());
                assertSame(servers, rail.lookup(".chosen"));
                assertSame(details, screen.lookup("#server-details"));
            } finally {
                screen.dispose();
            }
            return null;
        });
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
        var opened = new CompletableFuture<Void>();
        var filters = new CompletableFuture<Void>();
        var saved = new CompletableFuture<JsonObject>();
        var view = fx(() -> {
            var screen = new AdminScreen((action, body) -> {
                if (action.equals("ADMIN_EFFECT_LIST")) {
                    if (body.get("kind").getAsString().equals("STICKER")) {
                        opened.complete(null);
                        return delayed;
                    }
                    filters.complete(null);
                    return CompletableFuture.completedFuture(JsonParser.parseString(
                            "{\"items\":[],\"revision\":9,\"chunkBytes\":73728}").getAsJsonObject());
                }
                if (action.equals("ADMIN_EFFECT_CHANGE")) saved.complete(body);
                return new CompletableFuture<>();
            }, new JsonObject(), "Hà", () -> {});
            var stage = new javafx.stage.Stage();
            stage.setOpacity(0);
            stage.setScene(new Scene(screen, 1320, 850));
            stage.show();
            screen.applyCss();
            screen.layout();
            button(screen, "Khám phá").fire();
            return screen;
        });
        try {
            opened.get(12, TimeUnit.SECONDS);
            var engine = fx(() -> ((WebView) view.lookup("#effects-studio")).getEngine());
            fx(() -> engine.executeScript("document.querySelector('#tabFilter').click()"));
            filters.get(8, TimeUnit.SECONDS);
            delayed.complete(JsonParser.parseString(
                    "{\"items\":[],\"revision\":2,\"chunkBytes\":73728}").getAsJsonObject());
            for (int i = 0; i < 100 && fx(() -> (Boolean) engine.executeScript("el('contents').disabled")); i++)
                Thread.sleep(25);
            fx(() -> {
                assertControlHeights(view);
                assertEquals("FILTER", engine.executeScript("adminKind"));
                assertEquals(13, engine.executeScript("document.querySelectorAll('#adjustments input').length"));
                engine.executeScript("""
                        el('newFilter').click();
                        el('filterName').value = 'Nắng nhẹ';
                        el('filterName').dispatchEvent(new Event('input'));
                        el('save').click();
                        """);
                return null;
            });
            var request = saved.get(2, TimeUnit.SECONDS);
            assertEquals(9, request.get("revision").getAsInt());
            assertEquals("FILTER", request.get("kind").getAsString());
            assertEquals("Nắng nhẹ", request.get("name").getAsString());
            assertEquals(100, request.getAsJsonObject("options").get("amount").getAsInt());
        } finally {
            fx(() -> { view.dispose(); view.getScene().getWindow().hide(); return null; });
        }
    }

    @Test
    void systemGalleryUsesDraftStickerAndCanChangeItsVisibility() throws Exception {
        FxTestSupport.start();
        var ready = new CompletableFuture<Void>();
        var saved = new CompletableFuture<JsonObject>();
        var screen = fx(() -> {
            var root = new AdminScreen((action, body) -> {
                if (action.equals("ADMIN_EFFECT_LIST")) {
                    ready.complete(null);
                    return CompletableFuture.completedFuture(JsonParser.parseString("""
                            {"revision":8,"chunkBytes":73728,"items":[
                              {"id":"glasses","name":"Kính ngầu","visible":true,
                               "options":{"art":"glasses","scale":1,"anchor":"eyes","trigger":"Victory"}},
                              {"id":"crown","name":"Vương miện","visible":true,
                               "options":{"art":"crown","scale":1,"anchor":"top","trigger":"Thumb_Up"}},
                              {"id":"heart","name":"Mắt tim","visible":true,
                               "options":{"art":"heart","scale":1,"anchor":"eyes","trigger":"ILoveYou"}}]}
                            """).getAsJsonObject());
                }
                if (action.equals("ADMIN_EFFECT_CHANGE")) saved.complete(body);
                return new CompletableFuture<>();
            }, new JsonObject(), "Quản trị viên", () -> {});
            var stage = new javafx.stage.Stage();
            stage.setOpacity(0);
            stage.setScene(new Scene(root, 1380, 860));
            stage.show();
            root.applyCss();
            root.layout();
            button(root, "Khám phá").fire();
            return root;
        });
        try {
            ready.get(12, TimeUnit.SECONDS);
            var engine = fx(() -> ((WebView) screen.lookup("#effects-studio")).getEngine());
            for (int i = 0; i < 150 && fx(() -> (Boolean) engine.executeScript("el('contents').disabled")); i++)
                Thread.sleep(25);
            fx(() -> engine.executeScript("el('gallery').children[1].click()"));
            if (Boolean.getBoolean("mmr.snapshot")) {
                Thread.sleep(400);
                fx(() -> { FxTestSupport.snapshot(screen, "target/admin-studio.png"); return null; });
            }
            fx(() -> engine.executeScript("el('visible').click(); el('save').click()"));
            var change = saved.get(5, TimeUnit.SECONDS);
            assertEquals(8, change.get("revision").getAsInt());
            assertEquals("glasses", change.get("id").getAsString());
            assertFalse(change.get("visible").getAsBoolean());
            assertEquals("Victory", change.getAsJsonObject("options").get("trigger").getAsString());
            assertFalse(change.has("upload"));
        } finally {
            fx(() -> { screen.dispose(); screen.getScene().getWindow().hide(); return null; });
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
