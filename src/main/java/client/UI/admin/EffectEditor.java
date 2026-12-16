package client.UI.admin;

import static client.UI.admin.Glass.*;

import static common.admin.EffectOptions.*;

import com.google.gson.*;

import javafx.animation.PauseTransition;
import javafx.application.Platform;
import javafx.scene.control.*;
import javafx.scene.layout.*;
import javafx.util.Duration;

import java.io.IOException;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.CompletableFuture;

/** Only edits the server catalog. Nothing here changes installed effects or opens a camera. */
final class EffectEditor {
    private static final List<String> TITLES = List.of("Sticker", "Filter", "Phông nền");
    private final AdminScreen screen;
    private final VBox body;
    private final TextField search = field("", "Tìm theo tên");
    private final VBox results = new VBox(8);
    private final Label progress = label("", "muted");
    private final PauseTransition debounce = new PauseTransition(Duration.millis(280));
    private int tab, offset, request, chunkSize;
    private long revision;

    EffectEditor(AdminScreen screen, VBox body) {
        this.screen = screen;
        this.body = body;
        search.setTextFormatter(
                new TextFormatter<>(c -> c.getControlNewText().length() <= 45 ? c : null));
        debounce.setOnFinished(e -> fetch(0));
        search.setOnAction(e -> fetch(0));
        search.textProperty()
                .addListener(
                        (o, a, b) -> {
                            request++;
                            results.setDisable(true);
                            debounce.playFromStart();
                        });
    }

    void show() {
        screen.scrollTop();
        var tabs = new FlowPane(6, 6);
        for (int i = 0; i < KINDS.size(); i++) {
            int index = i;
            tabs.getChildren()
                    .add(
                            button(
                                    TITLES.get(i),
                                    i == tab ? "ink small" : "small",
                                    () -> {
                                        tab = index;
                                        search.clear();
                                        offset = 0;
                                        show();
                                    }));
        }
        body.getChildren()
                .setAll(tabs, card(row(search, button("Tìm", "small", () -> fetch(0))), results));
        fetch(offset);
    }

    private void fetch(int start) {
        debounce.stop();
        if (body.getParent() == null) return;
        int current = ++request;
        results.setDisable(true);
        var query = new JsonObject();
        query.addProperty("kind", KINDS.get(tab));
        query.addProperty("search", search.getText().strip());
        query.addProperty("offset", start);
        screen.load(
                "ADMIN_EFFECT_LIST",
                query,
                page -> {
                    if (current != request) return;
                    var items = page.getAsJsonArray("items");
                    if (items.isEmpty() && start > 0) {
                        fetch(0);
                        return;
                    }
                    offset = start;
                    revision = page.get("revision").getAsLong();
                    chunkSize = num(page, "chunkBytes");
                    results.setDisable(false);
                    boolean more = yes(page, "more");
                    var add =
                            button("+ Thêm " + title(), "ink small", () -> edit(new JsonObject()));
                    results.getChildren()
                            .setAll(
                                    row(
                                            label(TITLES.get(tab) + " mặc định", "section"),
                                            gap(),
                                            add));
                    boolean filtered = !search.getText().isBlank();
                    if (items.isEmpty())
                        results.getChildren()
                                .add(
                                        label(
                                                filtered
                                                        ? "Không tìm thấy mẫu phù hợp."
                                                        : "Chưa có " + title() + ".",
                                                "muted"));
                    for (int i = 0; i < items.size(); i++) {
                        var item = items.get(i).getAsJsonObject();
                        results.getChildren()
                                .add(
                                        entry(
                                                item,
                                                filtered || offset + i == 0,
                                                filtered || (!more && i == items.size() - 1)));
                    }
                    if (more || start > 0) {
                        var prev = button("Trước", "small", () -> fetch(offset - PAGE_SIZE));
                        var next = button("Sau", "small", () -> fetch(offset + PAGE_SIZE));
                        prev.setDisable(start == 0);
                        next.setDisable(!more);
                        results.getChildren()
                                .add(
                                        row(
                                                prev,
                                                gap(),
                                                label("Trang " + (offset / PAGE_SIZE + 1), "muted"),
                                                gap(),
                                                next));
                    }
                },
                () -> {
                    if (current == request) {
                        results.setDisable(false);
                        results.getChildren()
                                .setAll(button("Thử lại", "small", () -> fetch(start)));
                    }
                });
    }

    private String title() {
        return TITLES.get(tab).toLowerCase(Locale.ROOT);
    }

    private HBox entry(JsonObject item, boolean first, boolean last) {
        String name = str(item, "name");
        boolean visible = yes(item, "visible");
        var title = label(name, "strong");
        title.setMinWidth(0);
        title.setTooltip(new Tooltip(name));
        var state = label(visible ? "Đang hiện" : "Đã ẩn", visible ? "tag" : "warn");
        state.setMinWidth(Region.USE_PREF_SIZE);
        var up = button("↑", "small", () -> submit(command("UP", item)));
        var down = button("↓", "small", () -> submit(command("DOWN", item)));
        up.setDisable(first);
        down.setDisable(last);
        up.setAccessibleText("Đưa " + name + " lên");
        down.setAccessibleText("Đưa " + name + " xuống");
        var toggle =
                button(
                        visible ? "Ẩn" : "Hiện",
                        "small",
                        () -> {
                            var b = command("VISIBLE", item);
                            b.addProperty("visible", !visible);
                            submit(b);
                        });
        var remove =
                button(
                        "Xóa",
                        "danger small",
                        () -> {
                            if (confirm(
                                    body,
                                    "Xóa vĩnh viễn “" + name + "”?",
                                    "Mẫu và ảnh riêng của mẫu sẽ bị xóa khỏi kho máy chủ. Không thể"
                                        + " khôi phục từ thùng rác."))
                                submit(command("DELETE", item));
                        });
        var line =
                row(
                        grow(title),
                        state,
                        up,
                        down,
                        toggle,
                        button("Sửa", "small", () -> edit(item)),
                        remove);
        line.getStyleClass().add("line");
        return line;
    }

    private JsonObject command(String op, JsonObject item) {
        var b = new JsonObject();
        b.addProperty("op", op);
        b.addProperty("kind", KINDS.get(tab));
        b.addProperty("id", str(item, "id"));
        b.addProperty("revision", revision);
        return b;
    }

    private void submit(JsonObject change) {
        body.setDisable(true);
        progress.setText(change.has("upload") ? "Đang lưu ảnh…" : "");
        screen.load(
                "ADMIN_EFFECT_CHANGE",
                change,
                done -> {
                    progress.setText("");
                    body.setDisable(false);
                    if (yes(done, "cleanupPending"))
                        screen.notifyUser("Đã cập nhật danh mục. Máy chủ sẽ thử dọn lại ảnh cũ.");
                    if (str(change, "op").equals("SAVE") && str(change, "id").isEmpty()) {
                        search.clear();
                        offset = 0;
                    }
                    show();
                },
                this::failed);
    }

    private void failed() {
        body.setDisable(false);
        progress.setText("");
    }

    private void edit(JsonObject item) {
        screen.scrollTop();
        debounce.stop();
        request++;
        var form = new EffectForm(KINDS.get(tab), item);
        var heading = label((item.has("id") ? "Sửa " : "Thêm ") + title(), "section");
        var save =
                button(
                        "Lưu",
                        "ink",
                        () -> {
                            var change = command("SAVE", item);
                            try {
                                form.fill(change);
                            } catch (IllegalArgumentException invalid) {
                                screen.notifyUser(invalid.getMessage());
                                return;
                            }
                            if (form.image == null) {
                                submit(change);
                                return;
                            }
                            if (chunkSize < 1) {
                                screen.notifyUser("Máy chủ chưa hỗ trợ tải ảnh.");
                                return;
                            }
                            body.setDisable(true);
                            var file = form.image;
                            CompletableFuture.supplyAsync(() -> readImage(file))
                                    .whenComplete(
                                            (data, error) ->
                                                    Platform.runLater(
                                                            () -> {
                                                                if (body.getParent() == null)
                                                                    return;
                                                                if (error != null || data == null) {
                                                                    body.setDisable(false);
                                                                    screen.notifyUser(
                                                                            "Không đọc được ảnh."
                                                                                + " Hãy chọn ảnh"
                                                                                + " PNG hoặc JPEG"
                                                                                + " tối đa 4 MB.");
                                                                    return;
                                                                }
                                                                send(change, data, 0, "");
                                                            }));
                        });
        body.getChildren()
                .setAll(
                        card(
                                row(heading, gap(), form.visible),
                                form.fields,
                                row(progress, gap(), button("Hủy", "small", this::show), save)));
    }

    private static byte[] readImage(Path path) {
        try (var input = Files.newInputStream(path)) {
            var data = input.readNBytes(MAX_IMAGE + 1);
            return data.length > 0 && data.length <= MAX_IMAGE ? data : null;
        } catch (IOException failure) {
            return null;
        }
    }

    private void send(JsonObject change, byte[] data, int start, String token) {
        if (body.getParent() == null) return;
        if (start == data.length) {
            change.addProperty("upload", token);
            change.addProperty("length", data.length);
            submit(change);
            return;
        }
        progress.setText("Tải ảnh lên  " + (100 * start / data.length) + "%");
        int end = Math.min(start + chunkSize, data.length);
        var b = new JsonObject();
        b.addProperty("upload", token);
        b.addProperty("offset", start);
        b.addProperty(
                "data", Base64.getEncoder().encodeToString(Arrays.copyOfRange(data, start, end)));
        screen.load(
                "ADMIN_EFFECT_CHUNK",
                b,
                ack -> {
                    // Pace large transfers under the existing signaling rate limit.
                    if (data.length > chunkSize * 30 && end < data.length) {
                        var next = new PauseTransition(Duration.millis(28));
                        next.setOnFinished(e -> send(change, data, end, str(ack, "upload")));
                        next.play();
                    } else send(change, data, end, str(ack, "upload"));
                },
                this::failed);
    }
}
