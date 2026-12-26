package client.UI.admin;

import static client.UI.admin.Glass.*;

import com.google.gson.JsonObject;

import javafx.geometry.Pos;
import javafx.scene.control.*;
import javafx.scene.layout.*;
import javafx.scene.paint.Color;
import javafx.scene.shape.*;

import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.Locale;

/** A host sample describes the VPS. It cannot prove that an individual service is healthy. */
final class ServerPanel extends VBox {
    private final GridPane grid = new GridPane();
    private final Host[] hosts = {
        new Host("backend", "Backend + MySQL", "Ứng dụng và cơ sở dữ liệu"),
        new Host("sfu-01", "SFU 01", "Phân phối âm thanh và video"),
        new Host("sfu-02", "SFU 02", "Phân phối âm thanh và video"),
        new Host("stun", "STUN / TURN", "Kết nối và chuyển tiếp P2P")
    };
    private final VBox details = card();
    private final Label title = label("", "section");
    private final Label sampleTime = label("", "muted");
    private final FlowPane figures = new FlowPane(12, 8);
    private Host selected;

    private final java.util.function.Consumer<JsonObject> command;
    private final Button pause = button("Ngừng nhận mới", "danger", () -> change(true));
    private final Button resume = button("Mở nhận lại", "soft", () -> change(false));
    private final Label explanation = wrap("", "muted");
    private boolean busy;

    ServerPanel(java.util.function.Consumer<JsonObject> command) {
        super(14);
        grid.setHgap(12);
        grid.setVgap(12);
        layoutCards(4);
        widthProperty()
                .addListener(
                        (o, old, value) -> {
                            int columns =
                                    value.doubleValue() >= 850
                                            ? 4
                                            : value.doubleValue() >= 420 ? 2 : 1;
                            if (columns != grid.getColumnCount()) layoutCards(columns);
                        });
        var controls = new FlowPane(8, 6, pause, resume);
        this.command = command;
        details.setId("server-details");
        details.getChildren()
                .addAll(
                        row(title, gap(), sampleTime),
                        figures,
                        controls,
                        explanation);
        getChildren().addAll(grid, details);
        select(hosts[0]);
    }

    private void change(boolean paused) {
        var host = selected;
        var stats = host.stats;
        if (busy || stats == null || !stats.has("revision")) return;
        if (!confirm(this, (paused ? "Ngừng nhận mới · " : "Mở nhận lại · ") + host.name,
                explanation.getText())) return;
        var body = new JsonObject();
        body.addProperty("id", host.id);
        body.addProperty("paused", paused);
        body.add("revision", stats.get("revision"));
        busy = true;
        showDetails();
        command.accept(body);
    }

    void completed() {
        busy = false;
        showDetails();
    }

    private void layoutCards(int count) {
        grid.getChildren().clear();
        grid.getColumnConstraints().clear();
        for (int i = 0; i < count; i++) {
            var column = new ColumnConstraints();
            column.setPercentWidth(100.0 / count);
            grid.getColumnConstraints().add(column);
        }
        for (int i = 0; i < hosts.length; i++) grid.add(hosts[i].box, i % count, i / count);
    }

    void update(JsonObject live) {
        JsonObject samples = live.getAsJsonObject("hosts");
        for (Host host : hosts)
            host.update(samples == null ? null : samples.getAsJsonObject(host.id));
        showDetails();
    }

    private void select(Host next) {
        if (selected != null) {
            selected.box.getStyleClass().remove("selected-server");
            selected.action.setText("Xem chi tiết  →");
        }
        selected = next;
        next.box.getStyleClass().add("selected-server");
        next.action.setText("Đang xem  ↓");
        showDetails();
    }

    private static String amount(JsonObject sample, String key, String unit) {
        return sample != null && sample.has(key)
                ? String.format(Locale.ROOT, "%.1f", sample.get(key).getAsDouble()) + " " + unit
                : "—";
    }

    private void showDetails() {
        title.setText("Chi tiết  ·  " + selected.name);
        JsonObject s = selected.stats;
        boolean enabled = !busy && s != null && s.has("revision")
                && (!s.has("configured") || yes(s, "configured"));
        pause.setDisable(!enabled || yes(s, "manual"));
        resume.setDisable(!enabled || !yes(s, "manual"));
        String scope = switch (selected.id) {
            case "backend" -> "Áp dụng cho việc tạo, mở và tham gia phòng. Phiên hiện tại và quyền quản trị vẫn hoạt động.";
            case "stun" -> "Áp dụng cho việc cấp cấu hình STUN/TURN mới. Thông tin đã cấp còn hiệu lực đến khi hết hạn.";
            default -> "Áp dụng cho phòng mới và người vào thêm. Cuộc họp hiện có tiếp tục trên cùng SFU.";
        };
        explanation.setText(scope + (s != null && yes(s, "automatic")
                ? " Hệ thống vẫn tạm ngừng đến khi mọi chỉ số giảm còn 80% hoặc thấp hơn." : ""));
        sampleTime.setText(
                s == null || !s.has("time")
                        ? ""
                        : "Mẫu gần nhất  "
                                + Instant.ofEpochMilli(s.get("time").getAsLong())
                                        .atZone(ZoneId.systemDefault())
                                        .format(DateTimeFormatter.ofPattern("HH:mm:ss")));
        figures.getChildren().clear();
        if (s != null && s.has("configured") && !yes(s, "configured")) {
            figures.getChildren().add(wrap("SFU này chưa được cấu hình cho cụm đang chạy.", "muted"));
            return;
        }
        if (s == null || !yes(s, "online")) {
            figures.getChildren()
                    .add(
                            wrap(
                                    s == null || !s.has("time")
                                            ? "Chưa nhận được số liệu từ máy chủ này."
                                            : "Đã quá 20 giây kể từ lần nhận số liệu gần nhất. Kiểm"
                                                  + " tra kết nối giám sát.",
                                    "muted"));
            return;
        }
        if (yes(s, "sharedWithBackend"))
            figures.getChildren().add(wrap("Dùng chung VPS với backend. Số liệu là của cả máy.", "muted"));
        if (s.has("assigned")) figure("Phòng được phân bổ", str(s, "assigned"));
        figure("Tổng RAM", amount(s, "ramGb", "GiB"));
        figure("Mạng nhận", amount(s, "down", "Mbps"));
        figure("Mạng gửi", amount(s, "up", "Mbps"));
        if (s.has("downLimit")) figure("Tốc độ nhận tối đa", amount(s, "downLimit", "Mbps"));
        figure("Tốc độ gửi tối đa", amount(s, "upLimit", "Mbps"));
        if (selected.id.startsWith("sfu-")) figure("Luồng media", s.has("streams") ? str(s, "streams") : "—");
        if (selected.id.equals("stun")) figure("Phiên TURN", s.has("relays") ? "" + num(s, "relays") : "—");
        if (!s.has("upLimit"))
            figures.getChildren().add(wrap("Chưa cấu hình tốc độ gửi tối đa để tính %.", "muted"));
    }

    private void figure(String name, String value) {
        var box = new VBox(3, label(name, "muted"), label(value, "strong"));
        box.getStyleClass().add("thin");
        box.setMinWidth(129);
        figures.getChildren().add(box);
    }

    private final class Host {
        final String id, name;
        final VBox box;
        final Button action;
        final Label state = label("", "probe");
        final Gauge ram = new Gauge("RAM"),
                cpu = new Gauge("CPU"),
                disk = new Gauge("SSD"),
                sent = new Gauge("Mạng gửi");
        JsonObject stats;

        Host(String id, String name, String description) {
            this.id = id;
            this.name = name;
            action = button("Xem chi tiết  →", "small", () -> select(this));
            action.setId("details-" + id);
            var caption = wrap(description, "muted");
            caption.setMinHeight(34);
            box =
                    card(
                            row(icon("server", "#196950"), label(name, "section")),
                            state,
                            caption,
                            row(grow(ram), grow(cpu)),
                            row(grow(disk), grow(sent)),
                            row(gap(), action));
            box.getStyleClass().add("server-card");
            box.setMinWidth(0);
            box.setSpacing(8);
            box.setOnMouseClicked(e -> select(this));
        }

        void update(JsonObject data) {
            if (data != null && stats != null && data.has("revision") && stats.has("revision")
                    && data.get("revision").getAsLong() < stats.get("revision").getAsLong()) return;
            stats = data;
            boolean live = data != null && yes(data, "online");
            boolean manual = data != null && yes(data, "manual");
            boolean automatic = data != null && yes(data, "automatic");
            boolean unavailable = live && data.has("engine") && !yes(data, "engine");
            boolean full = live && data.has("newRooms") && !yes(data, "newRooms");
            String status = data != null && data.has("configured") && !yes(data, "configured") ? "Chưa cấu hình"
                    : manual ? "Admin tạm ngừng" : automatic ? "Tự ngừng nhận mới"
                    : !live ? data != null && data.has("online") ? "Mất tín hiệu" : "Chưa có dữ liệu"
                    : yes(data, "sharedWithBackend") ? "Cùng VPS backend"
                    : unavailable ? "SFU không phản hồi" : full ? "Ngừng mở phòng" : "Đang gửi số liệu";
            state.setText("●  " + status);
            state.getStyleClass().removeAll("connected", "stale");
            state.getStyleClass().add(live && !manual && !automatic && !full ? "connected" : "stale");
            if (!live) data = null;
            ram.set(data, "ram");
            cpu.set(data, "cpu");
            disk.set(data, "disk");
            sent.set(data, "up");
        }
    }

    private static final class Gauge extends VBox {
        private final Arc arc = new Arc(0, 0, 29, 29, 90, 0);
        private final Label number = label("—", "strong");

        Gauge(String name) {
            super(4);
            setAlignment(Pos.CENTER);
            setPrefWidth(1);
            var base = new Circle(29, Color.TRANSPARENT);
            base.setStroke(Color.web("#1a66501f"));
            base.setStrokeWidth(7);
            arc.setFill(Color.TRANSPARENT);
            arc.setStrokeWidth(7);
            arc.setStrokeLineCap(StrokeLineCap.ROUND);
            // Center the complete circle, independent of the arc's variable bounding box.
            var graph = new Pane(base, arc);
            base.setLayoutX(36);
            base.setLayoutY(36);
            arc.setLayoutX(36);
            arc.setLayoutY(36);
            graph.setMinSize(72, 72);
            graph.setMaxSize(72, 72);
            getChildren().addAll(new StackPane(graph, number), label(name, "muted"));
        }

        void set(JsonObject data, String key) {
            double value = data != null && data.has(key) ? data.get(key).getAsDouble() : -1;
            if ("up".equals(key) && value >= 0) {
                value =
                        data.has("upLimit") && data.get("upLimit").getAsDouble() > 0
                                ? 100 * value / data.get("upLimit").getAsDouble()
                                : -1;
            }
            arc.setVisible(value > 0);
            arc.setLength(-3.6 * Math.max(0, Math.min(value, 100)));
            arc.setStroke(
                    Color.web(
                            value >= 90
                                    ? "#bb3151"
                                    : value >= 80
                                            ? "#c76423"
                                            : value >= 60 ? "#c98828" : "#16977e"));
            number.setText(value < 0 ? "—" : Math.round(value) + "%");
        }
    }
}
