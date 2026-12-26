package client.UI.admin;

import static client.UI.admin.Glass.*;

import com.google.gson.*;

import common.admin.Limit;

import javafx.application.Platform;
import javafx.scene.control.*;
import javafx.scene.image.*;
import javafx.scene.layout.*;
import javafx.stage.FileChooser;

import java.time.*;
import java.util.*;
import java.util.concurrent.CompletableFuture;

final class AdminEditor {
    private final AdminScreen screen;
    private final VBox body;
    private final JsonObject filter = new JsonObject();
    private final Set<Long> selected = new TreeSet<>();
    private final VBox rows = new VBox(6);
    private final Button next = button("Xem thêm", "soft", () -> {});
    private final Button delete = button("Xóa vĩnh viễn", "danger", this::purge);
    private int queryId;
    private boolean editingSettings, editingReply;
    private TitledPane guide;
    private final CheckBox all = new CheckBox("Chọn toàn bộ trang");

    AdminEditor(AdminScreen screen, VBox body) {
        this.screen = screen;
        this.body = body;
    }

    void settings(int tab, JsonObject p) {
        if (editingSettings) {
            screen.notifyUser("Bản nháp đã thay đổi. Đang giữ nội dung bạn nhập. Bấm Tải lại để lấy bản mới.");
            return;
        }
        var fields = card();
        var patch = new JsonObject();
        patch.add("revision", p.get("revision"));
        var readers = new ArrayList<Runnable>();
        var save =
                button(
                        "Lưu bản nháp",
                        "ink",
                        () -> {
                            try {
                                readers.forEach(Runnable::run);
                                screen.saveDraft(patch);
                            } catch (RuntimeException invalid) {
                                screen.notifyUser(
                                        "Giá trị không hợp lệ. Kiểm tra giới hạn và định dạng thời"
                                            + " gian.");
                            }
                        });
        switch (tab) {
            case 0 -> {
                var title = field(str(p, "name"), "Mini Meeting Room");
                title.textProperty().addListener(o -> editingSettings = true);
                var theme = new ComboBox<String>();
                theme.getItems().addAll("Theo người dùng", "Sáng", "Tối");
                var keys = List.of("SYSTEM", "LIGHT", "DARK");
                theme.getSelectionModel().select(Math.max(0, keys.indexOf(str(p, "theme"))));
                theme.valueProperty().addListener(o -> editingSettings = true);
                var logo = new ImageView();
                logo.setFitWidth(64);
                logo.setFitHeight(64);
                logo.setPreserveRatio(true);
                String hint = "PNG hoặc JPEG · tối đa " + LogoImage.MAX_KB
                        + " KB · cạnh dài nhất 1.600 px · tự tối ưu khi cần";
                var logoInfo = wrap(hint, "muted");
                if (!str(p, "logo").isEmpty()) logo.setImage(image(str(p, "logo")));
                logo.imageProperty().addListener(o -> editingSettings = true);
                fields.getChildren()
                        .addAll(
                                label("Nhận diện ứng dụng", "section"),
                                label("Tên hiển thị", "strong"),
                                title,
                                label("Giao diện mặc định", "strong"),
                                theme,
                                row(
                                        logo,
                                        button("Chọn logo", "soft", () -> chooseLogo(fields, logoInfo, logo, patch)),
                                        button(
                                                "Bỏ logo",
                                                "soft",
                                                () -> {
                                                    patch.addProperty("logo", "");
                                                    logo.setImage(null);
                                                })),
                                logoInfo);
                readers.add(
                        () -> {
                            String chosenTheme = keys.get(theme.getSelectionModel().getSelectedIndex());
                            if (p.has("name") || !title.getText().isBlank())
                                patch.addProperty("name", title.getText().strip());
                            if (p.has("theme") || !chosenTheme.equals("SYSTEM"))
                                patch.addProperty("theme", chosenTheme);
                        });
            }
            case 1 -> {
                fields.getChildren()
                        .addAll(
                                label("Giới hạn hệ thống", "section"),
                                wrap(
                                        "Hệ thống chọn SFU theo tải khi mở phòng. Phòng Cá nhân luôn dành cho hai người.",
                                        "muted"));
                var grid = new GridPane();
                grid.setHgap(18);
                grid.setVgap(10);
                var reset = new ArrayList<Runnable>();
                int i = 0;
                for (var k : Limit.values()) {
                    int def = k.initial;
                    var f = field(p.has(k.name()) ? str(p, k.name()) : "" + def, "");
                    f.textProperty().addListener(o -> editingSettings = true);
                    f.setPrefColumnCount(6);
                    var title = wrap(k.title, "strong");
                    title.setMinHeight(36);
                    grid.add(
                            new VBox(4, title, row(f, label(k.min + " – " + k.max, "muted"))),
                            i % 2,
                            i / 2);
                    reset.add(() -> f.setText("" + def));
                    readers.add(
                            () -> {
                                int v = Integer.parseInt(f.getText().strip());
                                if (v < k.min || v > k.max) {
                                    f.requestFocus();
                                    throw new IllegalArgumentException();
                                }
                                patch.addProperty(k.name(), v);
                            });
                    i++;
                }
                for (int j = 0; j < 2; j++) {
                    var c = new ColumnConstraints();
                    c.setPercentWidth(50);
                    grid.getColumnConstraints().add(c);
                }
                fields.getChildren()
                        .addAll(
                                grid,
                                button(
                                        "Đặt lại mặc định",
                                        "soft",
                                        () -> reset.forEach(Runnable::run)));
            }
            case 2 -> {
                var mode = new ComboBox<String>();
                mode.getItems().addAll("Tắt", "Chỉ thông báo", "Thông báo và chặn vào phòng mới");
                var keys = List.of("OFF", "NOTICE", "BLOCK");
                mode.getSelectionModel().select(Math.max(0, keys.indexOf(str(p, "mode"))));
                var msg = new TextArea(str(p, "notice"));
                msg.setWrapText(true);
                msg.setPrefRowCount(3);
                var start = field(local(str(p, "start")), "Bắt đầu ngay");
                var end = field(local(str(p, "end")), "Đến khi tắt");
                mode.valueProperty().addListener(o -> editingSettings = true);
                for (TextInputControl input : List.of(msg, start, end))
                    input.textProperty().addListener(o -> editingSettings = true);
                fields.getChildren()
                        .addAll(
                                label("Thông báo bảo trì", "section"),
                                mode,
                                label("Nội dung · tối đa 500 ký tự", "strong"),
                                msg,
                                wrap(
                                        "Giờ Việt Nam · nhập theo dạng 2026-12-20 22:30 hoặc để"
                                            + " trống.",
                                        "muted"),
                                row(
                                        grow(new VBox(6, label("Bắt đầu", "strong"), start)),
                                        grow(new VBox(6, label("Kết thúc", "strong"), end))));
                readers.add(
                        () -> {
                            patch.addProperty(
                                    "mode", keys.get(mode.getSelectionModel().getSelectedIndex()));
                            patch.addProperty("notice", msg.getText().strip());
                            patch.addProperty("start", instant(start));
                            patch.addProperty("end", instant(end));
                        });
            }
            case 3 -> {
                fields.getChildren()
                        .addAll(
                                label("Phát hành phiên bản", "section"),
                                wrap(
                                        "Chỉ công bố sau khi triển khai Web hoặc tải bộ cài Desktop"
                                            + " đã ký lên HTTPS. Để trống phiên bản để dừng thông"
                                            + " báo.",
                                        "muted"));
                String[] names = {
                    "Desktop · phiên bản x.y.z",
                    "Đường dẫn HTTPS đến bộ cài",
                    "Chữ ký Ed25519 (Base64)",
                    "Web · phiên bản x.y.z",
                    "Nội dung cập nhật"
                };
                int i = 0;
                for (String key : List.of("version", "url", "signature", "webVersion", "notes")) {
                    var input = field(str(p, key), names[i]);
                    input.textProperty().addListener(o -> editingSettings = true);
                    fields.getChildren().addAll(label(names[i++], "strong"), input);
                    readers.add(() -> patch.addProperty(key, input.getText().strip()));
                }
            }
        }
        String saveHint = screen.localDraft()
                ? "Máy chủ cũ · Bản nháp chỉ giữ trong cửa sổ này. Bấm Đồng bộ trước khi đăng xuất."
                : "Lưu bản nháp rồi bấm Đồng bộ để áp dụng trên Desktop và Web.";
        fields.getChildren().add(row(grow(wrap(saveHint, "muted")), save));
        body.getChildren().setAll(fields);
    }

    private static String local(String iso) {
        return iso.isBlank()
                ? ""
                : Instant.parse(iso)
                        .atOffset(ZoneOffset.ofHours(7))
                        .toLocalDateTime()
                        .toString()
                        .substring(0, 16)
                        .replace('T', ' ');
    }

    private static String instant(TextField field) {
        return field.getText().isBlank()
                ? ""
                : LocalDateTime.parse(field.getText().strip().replace(' ', 'T'))
                        .toInstant(ZoneOffset.ofHours(7))
                        .toString();
    }

    static Image image(String s) {
        return new Image(new java.io.ByteArrayInputStream(Base64.getDecoder().decode(s)));
    }

    private void chooseLogo(VBox fields, Label info, ImageView logo, JsonObject patch) {
        var file = chooseImageFile(screen);
        if (file == null) return;
        var hint = info.getText();
        fields.setDisable(true);
        info.setText("Đang xử lý logo…");
        CompletableFuture.supplyAsync(() -> LogoImage.prepare(file.toPath()))
                .whenComplete((data, error) -> Platform.runLater(() -> {
                    fields.setDisable(false);
                    info.setText(hint);
                    if (fields.getScene() == null) return;
                    if (error != null) {
                        var cause = error.getCause();
                        screen.notifyUser(cause instanceof IllegalArgumentException
                                ? cause.getMessage() : "Không đọc được logo.");
                        return;
                    }
                    var preview = image(data);
                    if (preview.isError()) {
                        screen.notifyUser("Không đọc được logo đã chọn.");
                        return;
                    }
                    patch.addProperty("logo", data);
                    logo.setImage(preview);
                }));
    }

    private static java.io.File chooseImageFile(javafx.scene.Node owner) {
        var chooser = new FileChooser();
        chooser.getExtensionFilters()
                .add(new FileChooser.ExtensionFilter("PNG / JPEG", "*.png", "*.jpg", "*.jpeg"));
        return chooser.showOpenDialog(owner.getScene().getWindow());
    }

    static String choose(javafx.scene.Node owner, int max) throws Exception {
        var file = chooseImageFile(owner);
        if (file == null) return null;
        if (file.length() > max)
            throw new IllegalArgumentException("Ảnh vượt quá " + max / 1000 + " KB.");
        String data =
                Base64.getEncoder().encodeToString(java.nio.file.Files.readAllBytes(file.toPath()));
        if (image(data).isError()) throw new IllegalArgumentException("Ảnh không hợp lệ.");
        return data;
    }

    void support() {
        var keyword = field("", "Tìm tên hoặc nội dung");
        var state = new ComboBox<String>();
        state.getItems().addAll("Mọi trạng thái", "Chưa xử lý", "Đang xử lý", "Đã giải quyết");
        state.getSelectionModel().selectFirst();
        var type = new ComboBox<String>();
        type.getItems().addAll("Mọi loại", "Báo lỗi", "Đề xuất", "Trợ giúp");
        type.getSelectionModel().selectFirst();
        Runnable find =
                () -> {
                    filter.addProperty("search", keyword.getText());
                    filter.addProperty(
                            "state",
                            List.of("", "OPEN", "WORKING", "DONE")
                                    .get(state.getSelectionModel().getSelectedIndex()));
                    filter.addProperty(
                            "kind",
                            List.of("", "BUG", "IDEA", "HELP")
                                    .get(type.getSelectionModel().getSelectedIndex()));
                    list("ADMIN_FEEDBACK", 0);
                };
        keyword.setOnAction(e -> find.run());
        var filters = row(keyword, type, state, button("Lọc", "ink", find));
        filters.getStyleClass().add("feedback-filters");
        body.getChildren().addAll(card(filters), rows, next);
        list("ADMIN_FEEDBACK", 0);
        screen.load(
                "ADMIN_DRAFT",
                new JsonObject(),
                p -> {
                    if (guide != null && (guide.isExpanded() || editingSettings)) {
                        screen.notifyUser("Hướng dẫn đã thay đổi. Bấm Tải lại để lấy bản mới.");
                        return;
                    }
                    var faq = new TextArea(str(p, "faq"));
                    faq.textProperty().addListener(o -> editingSettings = true);
                    faq.setPromptText("Nội dung hướng dẫn · tối đa 4.000 ký tự");
                    faq.setTextFormatter(new TextFormatter<>(c -> c.getControlNewText().length() <= 4000 ? c : null));
                    faq.setWrapText(true);
                    faq.setPrefRowCount(4);
                    var box =
                            new TitledPane(
                                    "Hướng dẫn và câu hỏi thường gặp",
                                    card(
                                            faq,
                                            button(
                                                    "Lưu bản nháp hướng dẫn",
                                                    "ink",
                                                    () -> {
                                                        var b = new JsonObject();
                                                        b.add("revision", p.get("revision"));
                                                        b.addProperty("faq", faq.getText());
                                                        screen.saveDraft(b);
                                                    })));
                    box.setExpanded(false);
                    if (guide != null) body.getChildren().remove(guide);
                    guide = box;
                    body.getChildren().add(0, guide);
                });
    }

    void list(String type, long cursor) {
        int current = ++queryId;
        if (cursor == 0) {
            editingReply = false;
            rows.getChildren().clear();
            selected.clear();
            delete.setDisable(true);
            if (type.equals("ADMIN_TRASH")) {
                delete.setText("Xóa vĩnh viễn");
                all.setSelected(false);
                all.setOnAction(
                        e -> {
                            boolean checked = all.isSelected();
                            for (var node : rows.getChildren()) {
                                if (node instanceof HBox line && line.getChildren().get(0) instanceof CheckBox box)
                                    box.setSelected(checked);
                            }
                        });
                body.getChildren()
                        .setAll(
                                card(
                                        wrap(
                                                "Chỉ xóa vĩnh viễn. Lịch hẹn và phòng liên kết sẽ"
                                                    + " bị xóa cùng nhau. Không thể khôi phục.",
                                                "strong"),
                                        row(all, gap(), delete),
                                        rows,
                                        next));
            } else if (type.equals("ADMIN_LOG"))
                body.getChildren().setAll(card(label("Nhật ký quản trị", "section"), rows, next));
        }
        filter.addProperty("before", cursor == 0 ? Long.MAX_VALUE : cursor);
        next.setVisible(false);
        next.setManaged(false);
        int firstRow = rows.getChildren().size();
        screen.load(
                type,
                filter.deepCopy(),
                r -> {
                    if (current != queryId) return;
                    // A background refresh replaces just this page, never unsaved replies or selections.
                    if (rows.getChildren().size() > firstRow) {
                        if (editingReply || !selected.isEmpty()) {
                            screen.notifyUser("Danh sách đã thay đổi. Bấm Tải lại để lấy bản mới.");
                            return;
                        }
                        rows.getChildren().remove(firstRow, rows.getChildren().size());
                        next.setVisible(false);
                        next.setManaged(false);
                    }
                    var items = r.getAsJsonArray("items");
                    if (items.isEmpty()) rows.getChildren().add(label("Chưa có dữ liệu.", "muted"));
                    for (var item : items) {
                        var v = item.getAsJsonObject();
                        if (type.equals("ADMIN_FEEDBACK")) {
                            feedback(v);
                            continue;
                        }
                        boolean trash = type.equals("ADMIN_TRASH");
                        var title = str(v, "title");
                        String info =
                                trash
                                        ? (str(v, "detail").isEmpty()
                                                ? "Phòng"
                                                : "Phòng và lịch hẹn #" + str(v, "detail"))
                                        : str(v, "detail");
                        var line =
                                row(
                                        grow(
                                                new VBox(
                                                        4,
                                                        wrap(title, "strong"),
                                                        wrap(
                                                                info + "  ·  " + str(v, "owner"),
                                                                "muted"))),
                                        label(str(v, "date"), "muted"));
                        if (trash) {
                            var mark = new CheckBox();
                            long id = v.get("id").getAsLong();
                            mark.selectedProperty()
                                    .addListener(
                                            (o, a, b) -> {
                                                if (b) selected.add(id);
                                                else selected.remove(id);
                                                all.setSelected(selected.size() == rows.getChildren().size());
                                                delete.setDisable(selected.isEmpty());
                                                delete.setText(
                                                        "Xóa vĩnh viễn (" + selected.size() + ")");
                                            });
                            line.getChildren().add(0, mark);
                        }
                        line.getStyleClass().add("line");
                        rows.getChildren().add(line);
                    }
                    if (yes(r, "more")) {
                        next.setText(type.equals("ADMIN_TRASH") ? "Trang sau" : "Xem thêm");
                        next.setVisible(true);
                        next.setManaged(true);
                        next.setOnAction(
                                e -> {
                                    if (type.equals("ADMIN_TRASH")) {
                                        all.setSelected(false);
                                        selected.clear();
                                        rows.getChildren().clear();
                                        delete.setText("Xóa vĩnh viễn");
                                        delete.setDisable(true);
                                    }
                                    list(
                                            type,
                                            items.get(items.size() - 1)
                                                    .getAsJsonObject()
                                                    .get("id")
                                                    .getAsLong());
                                });
                    }
                });
    }

    private void purge() {
        if (selected.isEmpty()
                || !confirm(
                        screen,
                        "Xóa vĩnh viễn " + selected.size() + " mục?",
                        "Dữ liệu phòng và lịch liên kết sẽ bị xóa. Không thể hoàn tác.")) return;
        var request = new JsonObject();
        request.add("ids", new Gson().toJsonTree(selected));
        screen.load(
                "ADMIN_PURGE",
                request,
                r -> {
                    screen.notifyUser("Đã xóa các mục đã chọn.");
                    screen.refreshBadges();
                    list("ADMIN_TRASH", 0);
                });
    }

    static String kind(String v) {
        return switch (v) {
            case "BUG" -> "Báo lỗi";
            case "IDEA" -> "Đề xuất";
            default -> "Trợ giúp";
        };
    }

    static String state(String v) {
        return switch (v) {
            case "DONE" -> "Đã giải quyết";
            case "WORKING" -> "Đang xử lý";
            default -> "Chưa xử lý";
        };
    }

    private void feedback(JsonObject item) {
        var status = new ComboBox<String>();
        status.getItems().addAll("Chưa xử lý", "Đang xử lý", "Đã giải quyết");
        status.setValue(state(str(item, "state")));
        var answer = field(str(item, "reply"), "Trả lời người dùng");
        status.valueProperty().addListener(o -> editingReply = true);
        answer.textProperty().addListener(o -> editingReply = true);
        answer.setPromptText("Trả lời người dùng · tối đa 600 ký tự");
        answer.setTextFormatter(new TextFormatter<>(c -> c.getControlNewText().length() <= 600 ? c : null));
        var id = new JsonObject();
        id.add("id", item.get("id"));
        var top =
                row(
                        label(kind(str(item, "title")), "tag"),
                        label(str(item, "owner"), "strong"),
                        gap(),
                        label(str(item, "date"), "muted"));
        if (yes(item, "image"))
            top.getChildren()
                    .add(
                            button(
                                    "Xem ảnh",
                                    "small",
                                    () ->
                                            screen.load(
                                                    "ADMIN_IMAGE",
                                                    id,
                                                    r -> {
                                                        var dialog = new Dialog<Void>();
                                                        styleDialog(dialog);
                                                        dialog.initOwner(
                                                                screen.getScene().getWindow());
                                                        dialog.setTitle("Ảnh đính kèm");
                                                        var img =
                                                                new ImageView(
                                                                        image(str(r, "image")));
                                                        img.setPreserveRatio(true);
                                                        img.setFitWidth(650);
                                                        img.setFitHeight(450);
                                                        dialog.getDialogPane().setContent(img);
                                                        dialog.getDialogPane()
                                                                .getButtonTypes()
                                                                .add(ButtonType.CLOSE);
                                                        dialog.show();
                                                    })));
        rows.getChildren()
                .add(
                        card(
                                top,
                                wrap(str(item, "detail"), "normal"),
                                row(
                                        status,
                                        answer,
                                        button(
                                                "Lưu và gửi",
                                                "ink",
                                                () -> {
                                                    var q = id.deepCopy();
                                                    q.addProperty(
                                                            "state",
                                                            List.of("OPEN", "WORKING", "DONE")
                                                                    .get(
                                                                            status.getSelectionModel()
                                                                                    .getSelectedIndex()));
                                                    q.addProperty("reply", answer.getText());
                                                    screen.load(
                                                            "ADMIN_REPLY",
                                                            q,
                                                            r -> {
                                                                screen.notifyUser(
                                                                        "Đã cập nhật phản hồi.");
                                                                screen.refreshBadges();
                                                                list("ADMIN_FEEDBACK", 0);
                                                            });
                                                }))));
    }
}
