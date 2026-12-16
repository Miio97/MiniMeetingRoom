package client.UI.admin;

import static client.UI.admin.Glass.*;

import static common.admin.EffectOptions.*;

import com.google.gson.JsonObject;

import common.admin.EffectOptions;

import javafx.scene.control.*;
import javafx.scene.layout.*;
import javafx.scene.paint.Color;
import javafx.stage.FileChooser;

import java.nio.file.Path;
import java.util.List;

final class EffectForm {
    private static final List<String> GESTURES =
            List.of(
                    "Thủ công",
                    "Nắm tay",
                    "Xòe bàn tay",
                    "Chỉ tay lên",
                    "Ngón cái xuống",
                    "Ngón cái lên",
                    "Chữ V",
                    "I love you",
                    "Nháy mắt trái",
                    "Nháy mắt phải",
                    "Cười",
                    "Cười lệch miệng",
                    "Há miệng",
                    "Chu môi",
                    "Cau mày",
                    "Nhướng mày",
                    "Nhắm cả hai mắt",
                    "Nghiêng đầu trái",
                    "Nghiêng đầu phải",
                    "Gật đầu",
                    "Lắc đầu");
    final VBox fields = new VBox(12);
    final CheckBox visible = new CheckBox("Hiển thị");
    private final TextField name;
    private final JsonObject values = new JsonObject();
    private final JsonObject original;
    Path image;

    EffectForm(String kind, JsonObject item) {
        original = item.has("options") ? item.getAsJsonObject("options") : new JsonObject();
        visible.setSelected(!item.has("id") || yes(item, "visible"));
        name = field(str(item, "name"), "Tên hiệu ứng");
        fields.getChildren().add(new VBox(5, label("Tên mẫu", "strong"), name));
        if (!kind.equals("FILTER")) filePicker(item, kind.equals("STICKER"));
        switch (kind) {
            case "STICKER" -> {
                var anchor =
                        choice(
                                "anchor",
                                "Vị trí",
                                ANCHORS,
                                List.of("Ngang mắt", "Trên đầu", "Giữa mặt"));
                var trigger = choice("trigger", "Kích hoạt", TRIGGERS, GESTURES);
                fields.getChildren()
                        .addAll(
                                row(grow(anchor), grow(trigger)),
                                slider("scale", "Tỉ lệ", 40, 200, 100, 100));
            }
            case "FILTER" -> {
                fields.getChildren()
                        .add(
                                choice(
                                        "accessory",
                                        "Phụ kiện",
                                        ACCESSORIES,
                                        List.of("Không", "Tai mèo", "Mũi cún", "Dạ hội")));
                controls(FILTER);
            }
            case "BACKGROUND" -> {
                var text = field(str(original, "text"), "Chữ trên phông nền");
                values.addProperty("text", text.getText());
                text.textProperty().addListener((o, a, b) -> values.addProperty("text", b));
                fields.getChildren()
                        .addAll(
                                row(
                                        grow(new VBox(5, label("Nội dung", "strong"), text)),
                                        color("color", "Màu nền", "#385a89"),
                                        color("ink", "Màu chữ", "#ffffff")),
                                slider("zoom", "Thu phóng ảnh", 25, 300, 100, 100));
                controls(BACKGROUND);
            }
        }
    }

    private void filePicker(JsonObject item, boolean sticker) {
        String current =
                num(item, "bytes") > 0
                        ? num(item, "width")
                                + " × "
                                + num(item, "height")
                                + "  ·  "
                                + ((num(item, "bytes") + 1023) / 1024)
                                + " KB"
                        : original.has("art")
                                ? "Hình đi kèm ứng dụng"
                                : sticker ? "PNG hoặc JPEG, tối đa 4 MB" : "Dùng màu nền";
        var description = label(current, "muted");
        description.setMinWidth(0);
        var undo =
                button(
                        "Bỏ chọn",
                        "small",
                        () -> {
                            image = null;
                            description.setText(current);
                        });
        undo.setDisable(true);
        undo.addEventHandler(javafx.event.ActionEvent.ACTION, e -> undo.setDisable(true));
        var pick =
                button(
                        "Chọn ảnh",
                        "small",
                        () -> {
                            var dialog = new FileChooser();
                            dialog.setTitle("Chọn ảnh hiệu ứng");
                            dialog.getExtensionFilters()
                                    .add(
                                            new FileChooser.ExtensionFilter(
                                                    "Ảnh PNG hoặc JPEG",
                                                    "*.png",
                                                    "*.jpg",
                                                    "*.jpeg",
                                                    "*.PNG",
                                                    "*.JPG",
                                                    "*.JPEG"));
                            var file = dialog.showOpenDialog(fields.getScene().getWindow());
                            if (file != null) {
                                image = file.toPath();
                                description.setText(file.getName());
                                undo.setDisable(false);
                            }
                        });
        fields.getChildren().add(row(pick, grow(description), undo));
    }

    private VBox choice(String key, String title, List<String> keys, List<String> names) {
        var combo = new ComboBox<String>();
        combo.setMaxWidth(Double.MAX_VALUE);
        combo.getItems().setAll(names);
        int index = Math.max(0, keys.indexOf(str(original, key)));
        combo.getSelectionModel().select(index);
        values.addProperty(key, keys.get(index));
        combo.setOnAction(
                e ->
                        values.addProperty(
                                key, keys.get(combo.getSelectionModel().getSelectedIndex())));
        return new VBox(5, label(title, "strong"), combo);
    }

    private VBox color(String key, String title, String fallback) {
        String hex = original.has(key) ? str(original, key) : fallback;
        var picker = new ColorPicker(Color.web(hex));
        values.addProperty(key, hex);
        picker.setOnAction(
                e -> values.addProperty(key, "#" + picker.getValue().toString().substring(2, 8)));
        return new VBox(5, label(title, "strong"), picker);
    }

    private void controls(List<EffectOptions.Control> controls) {
        var grid = new GridPane();
        grid.setHgap(22);
        grid.setVgap(10);
        for (int i = 0; i < 2; i++) {
            var col = new ColumnConstraints();
            col.setPercentWidth(50);
            grid.getColumnConstraints().add(col);
        }
        for (int i = 0; i < controls.size(); i++) {
            var c = controls.get(i);
            grid.add(slider(c.key(), c.title(), c.min(), c.max(), c.initial(), 1), i % 2, i / 2);
        }
        fields.getChildren().add(grid);
    }

    private VBox slider(String key, String title, int min, int max, int initial, int unit) {
        double start = original.has(key) ? original.get(key).getAsDouble() * unit : initial;
        var slider = new Slider(min, max, start);
        slider.setBlockIncrement(1);
        slider.setAccessibleText(title);
        var amount = label("", "muted");
        Runnable sync =
                () -> {
                    int n = (int) Math.round(slider.getValue());
                    if (unit == 1) values.addProperty(key, n);
                    else values.addProperty(key, (double) n / unit);
                    amount.setText(n + (unit == 1 ? "" : "%"));
                };
        sync.run();
        slider.valueProperty().addListener((o, a, b) -> sync.run());
        return new VBox(3, row(label(title, "strong"), gap(), amount), slider);
    }

    void fill(JsonObject request) {
        String title = name.getText().strip();
        if (title.isEmpty() || title.length() > 45)
            throw new IllegalArgumentException("Tên mẫu cần từ 1 đến 45 ký tự.");
        if (str(values, "text").length() > 70)
            throw new IllegalArgumentException("Chữ trên phông nền tối đa 70 ký tự.");
        if (str(request, "id").isBlank() && str(request, "kind").equals("STICKER") && image == null)
            throw new IllegalArgumentException("Hãy chọn ảnh cho sticker.");
        request.addProperty("name", title);
        request.addProperty("visible", visible.isSelected());
        request.add("options", values.deepCopy());
    }
}
