package client.UI.admin;

import static client.UI.admin.Glass.*;

import client.meeting.MeetingSession;

import com.google.gson.*;

import common.signaling.SignalException;

import javafx.animation.*;
import javafx.application.Platform;
import javafx.geometry.*;
import javafx.scene.*;
import javafx.scene.control.*;
import javafx.scene.image.*;
import javafx.scene.layout.*;
import javafx.util.Duration;

import java.util.*;
import java.util.function.Consumer;

public final class AdminScreen extends HBox {
    private static final String[] PAGES = {
        "Dashboard", "Cấu hình và cập nhật", "Khám phá", "Trợ giúp và phản hồi", "Thùng rác", "Máy chủ"
    };
    private final Api api;
    private final String name;
    private int ticks;
    private final VBox sheet = new VBox(16);
    private final ScrollPane scroll = new ScrollPane(sheet);
    private final Timeline timer;
    private final Button[] tabs = new Button[PAGES.length];
    private final Label status = label("Đang kết nối…", "fog"), message = wrap("", "warn");
    private final TextField search = field("", "Tìm mục quản trị, máy chủ, giới hạn…");
    private final Label online = label("—", "section"),
            meeting = label("—", "section"),
            active = label("—", "section");
    private int totalUsers;
    private final Label occupancy = label("Đang tải…", "muted");
    private final Charts gauge = new Charts(null, "");
    private final ServerPanel serverPanel = new ServerPanel(this::admission);
    private final Button alert = button("", "danger", () -> navigate(5));
    private final VBox servers = new VBox(6);
    private final VBox metrics = new VBox(7);
    private final Label brand = label("", "white");
    private final StackPane mark = new StackPane();
    private final Label initial = label("", "white");
    private final PauseTransition dismiss = new PauseTransition(Duration.seconds(6));
    private JsonObject profile, nodes = new JsonObject();
    private String period = "DAY";
    private int page, generation, settingsTab;
    private boolean closed, livePending;
    private String host = "backend";

    public AdminScreen(MeetingSession session, JsonObject profile, String name, Runnable logout) {
        this(session::applicationRequest, profile, name, logout);
    }

    AdminScreen(Api api, JsonObject profile, String name, Runnable logout) {
        this.api = api;
        this.profile = profile;
        this.name = name;
        getStyleClass().add("admin");
        getStylesheets()
                .add(
                        Objects.requireNonNull(getClass().getResource("/styles/admin.css"))
                                .toExternalForm());
        setSpacing(18);
        var rail = new VBox(7);
        rail.getStyleClass().add("rail");
        rail.setMinWidth(238);
        rail.setPrefWidth(238);
        refreshBrand();
        mark.setMinSize(40, 40);
        mark.setStyle(
                "-fx-background-color:#32846d;-fx-background-radius:13;-fx-border-color:#96cabc;-fx-border-radius:13;");

        brand.setMaxWidth(131);
        rail.getChildren()
                .addAll(
                        row(mark, new VBox(1, brand, label("Quản trị hệ thống", "fog"))),
                        spacer(17),
                        label("   KHÔNG GIAN LÀM VIỆC", "fog"));
        String[] icons = {"dashboard", "settings", "explore", "help", "trash", "server"};
        for (int i = 0; i < PAGES.length; i++) {
            int j = i;
            var b = button(PAGES[i], "nav", () -> navigate(j));
            b.setWrapText(true);
            b.setMinWidth(0);
            b.setMaxWidth(Double.MAX_VALUE);
            b.setGraphic(icon(icons[i], "#e3fcf3"));
            rail.getChildren().add(tabs[i] = b);
        }
        var fill = new Region();
        VBox.setVgrow(fill, Priority.ALWAYS);
        var exit = button("Đăng xuất", "nav", logout);
        exit.setGraphic(icon("exit", "white"));
        exit.setMaxWidth(Double.MAX_VALUE);
        initial.setText(name.isBlank() ? "A" : name.substring(0, 1).toUpperCase(Locale.ROOT));
        initial.setAlignment(Pos.CENTER);
        initial.setMinSize(38, 38);
        initial.setStyle(
                "-fx-background-radius:22;-fx-background-color:linear-gradient(to bottom"
                    + " right,#56a48f,#236952);-fx-border-radius:22;-fx-border-color:#96cabc;");
        var who = label(name, "white");
        who.setMaxWidth(115);
        rail.getChildren()
                .addAll(
                        fill,
                        status,
                        row(initial, new VBox(who, label("Quản trị viên", "fog"))),
                        exit);
        search.getStyleClass().add("search");
        search.setMaxWidth(460);
        search.setOnAction(e -> find());
        alert.setVisible(false);
        alert.managedProperty().bind(alert.visibleProperty());
        var bar =
                row(
                        round("search", "Tìm kiếm", this::find),
                        search,
                        gap(),
                        alert,
                        round("reload", "Tải lại", () -> navigate(page)),
                        round("bell", "Thông báo bảo trì", () -> settings(2)),
                        round("settings", "Cấu hình", () -> settings(0)));
        bar.getStyleClass().add("bar");
        message.setManaged(false);
        message.setVisible(false);
        dismiss.setOnFinished(
                e -> {
                    message.setVisible(false);
                    message.setManaged(false);
                });
        sheet.getStyleClass().add("sheet");
        scroll.setFitToWidth(true);
        scroll.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
        VBox.setVgrow(scroll, Priority.ALWAYS);
        var main = new VBox(14, bar, message, scroll);
        main.setMinWidth(0);
        getChildren().addAll(rail, grow(main));
        timer = new Timeline(new KeyFrame(Duration.seconds(5), e -> live()));
        timer.setCycleCount(Animation.INDEFINITE);
        navigate(0);
    }

    private static Region spacer(int height) {
        var r = new Region();
        r.setMinHeight(height);
        return r;
    }

    void notifyUser(String msg) {
        message.setText(msg);
        message.setManaged(true);
        message.setVisible(true);
        dismiss.playFromStart();
    }

    private void find() {
        String q =
                java.text.Normalizer.normalize(
                                search.getText().strip().toLowerCase(Locale.ROOT),
                                java.text.Normalizer.Form.NFD)
                        .replaceAll("\\p{M}", "")
                        .replace('đ', 'd');
        if (q.isEmpty()) {
            search.requestFocus();
            return;
        }
        if (q.contains("rac") || q.contains("xoa")) navigate(4);
        else if (q.contains("tro giup") || q.contains("phan hoi") || q.contains("faq")) navigate(3);
        else if (q.contains("kham pha") || q.contains("hieu ung") || q.contains("sticker")
                || q.contains("filter") || q.contains("phong nen")) navigate(2);
        else if (q.contains("bao tri")) settings(2);
        else if (q.contains("gioi han")) settings(1);
        else if (q.contains("phien ban") || q.contains("cap nhat")) settings(3);
        else if (q.contains("nhat ky")) settings(4);
        else if (q.contains("cau hinh") || q.contains("logo") || q.contains("giao dien"))
            settings(0);
        else if (q.contains("sfu") || q.contains("may chu") || q.contains("vps")) {
            navigate(5);
        } else if (q.contains("dashboard") || q.contains("tai khoan") || q.contains("tong quan"))
            navigate(0);
        else notifyUser("Không tìm thấy mục phù hợp.");
    }

    private void settings(int tab) {
        settingsTab = tab;
        navigate(1);
    }

    void scrollTop() {
        scroll.setVvalue(0);
    }

    private void navigate(int index) {
        page = index;
        generation++;
        timer.playFromStart();
        if (index == 5) serverPanel.completed();
        livePending = false;
        refreshOverview = null;
        for (int i = 0; i < PAGES.length; i++) {
            tabs[i].getStyleClass().remove("chosen");
            if (i == page) tabs[i].getStyleClass().add("chosen");
        }
        scrollTop();
        sheet.getChildren().clear();
        if (page == 0) {
            overview();
            return;
        }
        if (page == 5) {
            sheet.getChildren().addAll(row(label("Quản lý máy chủ", "head"), gap(),
                    label("Cập nhật mỗi 5 giây", "muted")), serverPanel);
            serverPanel.update(new JsonObject());
            live();
            return;
        }
        sheet.getChildren().add(label(PAGES[page], "head"));
        if (page == 1) {
            var menu = new FlowPane(5, 6);
            var titles = List.of("Ứng dụng", "Giới hạn", "Bảo trì", "Bản cập nhật", "Nhật ký");
            for (int i = 0; i < titles.size(); i++) {
                int tab = i;
                menu.getChildren()
                        .add(
                                button(
                                        titles.get(i),
                                        tab == settingsTab ? "ink small" : "small",
                                        () -> settings(tab)));
            }
            sheet.getChildren().add(menu);
        }
        var body = new VBox(12);
        sheet.getChildren().add(body);
        if (page == 2) {
            new EffectEditor(this, body).show();
            return;
        }
        var editor = new AdminEditor(this, body);
        if (page == 4) editor.list("ADMIN_TRASH", 0);
        else if (page == 3) editor.support();
        else if (settingsTab == 4) editor.list("ADMIN_LOG", 0);
        else
            load(
                    "APP_PROFILE",
                    new JsonObject(),
                    p -> {
                        profile = p;
                        editor.settings(settingsTab, p);
                    });
    }

    void load(String type, JsonObject body, Consumer<JsonObject> done) {
        load(type, body, done, () -> {});
    }

    void load(String type, JsonObject body, Consumer<JsonObject> done, Runnable failed) {
        int g = generation;
        api.call(type, body)
                .whenComplete(
                        (result, error) ->
                                Platform.runLater(
                                        () -> {
                                            if (closed || g != generation) return;
                                            if (type.equals("ADMIN_LIVE")) livePending = false;
                                            if (error != null) {
                                                failed.run();
                                                Throwable cause = error;
                                                while (cause.getCause() != null)
                                                    cause = cause.getCause();
                                                String code =
                                                        cause instanceof SignalException se
                                                                ? se.code()
                                                                : "";
                                                if (code.equals("ADMIN_REQUIRED")) {
                                                    timer.stop();
                                                    sheet.getChildren()
                                                            .setAll(
                                                                    label(
                                                                            "Tài khoản không còn"
                                                                                + " quyền quản"
                                                                                + " trị.",
                                                                            "section"));
                                                }
                                                status.setText("●  Chưa đồng bộ");
                                                notifyUser(
                                                        switch (code) {
                                                            case "STALE_EFFECT" ->
                                                                    "Danh mục đã thay đổi. Hãy tải lại trước khi sửa.";
                                                            case "EFFECT_DUPLICATE" ->
                                                                    "Tên này đã có trong danh mục.";
                                                            case "EFFECT_SCHEMA_REQUIRED" ->
                                                                    "Máy chủ chưa khởi tạo kho hiệu ứng.";
                                                            case "EFFECT_STORAGE" ->
                                                                    "Không lưu được ảnh trên máy chủ.";
                                                            case "EFFECT_IMAGE_REQUIRED" ->
                                                                    "Hãy chọn ảnh cho sticker.";
                                                            case "EFFECT_UPLOAD_EXPIRED" ->
                                                                    "Phiên tải ảnh đã hết hạn. Hãy lưu lại.";
                                                            case "SERVER_BUSY" ->
                                                                    "Máy chủ đang bận. Vui lòng thử lại.";
                                                            case "STALE_SETTINGS" ->
                                                                    "Cấu hình đã thay đổi. Hãy tải"
                                                                        + " lại trước khi lưu.";
                                                            case "INVALID_IMAGE" ->
                                                                    type.startsWith("ADMIN_EFFECT_")
                                                                            ? "Chọn ảnh PNG hoặc JPEG tối đa 4 MB, 16 triệu điểm ảnh và 8192 px mỗi chiều."
                                                                            : "Vui lòng kiểm tra ảnh đã chọn.";
                                                            case "INVALID_REQUEST" ->
                                                                    "Vui lòng kiểm tra dữ liệu"
                                                                        + " nhập, ảnh và thời"
                                                                        + " gian.";
                                                            case "TRASH_BUSY" ->
                                                                    "Dữ liệu đã thay đổi hoặc đang"
                                                                        + " được sử dụng. Chưa xóa"
                                                                        + " mục nào.";
                                                            default ->
                                                                    "Không thể hoàn tất yêu cầu. "
                                                                            + code;
                                                        });
                                            } else {
                                                status.setText(
                                                        "●  Cập nhật lúc "
                                                                + java.time.LocalTime.now()
                                                                        .format(
                                                                                java.time.format
                                                                                        .DateTimeFormatter
                                                                                        .ofPattern(
                                                                                                "HH:mm:ss")));
                                                done.accept(result);
                                            }
                                        }));
    }

    void saved() {
        notifyUser("Đã lưu thay đổi.");
        navigate(page);
    }

    private VBox mini(String title, Label value) {
        var box = new VBox(3, label(title, "muted"), value);
        box.getStyleClass().add("thin");
        box.setPrefWidth(1);
        return grow(box);
    }

    private void overview() {
        var hello = label("Xin chào, " + name, "head");
        hello.setMinWidth(0);
        var date =
                java.time.LocalDate.now()
                        .format(
                                java.time.format.DateTimeFormatter.ofPattern(
                                        "EEEE, dd MMMM yyyy", Locale.forLanguageTag("vi-VN")));
        var intro =
                new VBox(
                        5,
                        label(
                                yes(profile, "maintenance")
                                        ? "●  Đang bảo trì"
                                        : "●  Theo dõi trực tiếp",
                                yes(profile, "maintenance") ? "warn" : "tag"),
                        hello,
                        label(date, "muted"));
        intro.setMinWidth(0);
        sheet.getChildren()
                .add(
                        row(
                                grow(intro),
                                button("Máy chủ", "soft", () -> scroll.setVvalue(1)),
                                button("Cấu hình", "ink", () -> settings(0))));
        var chart = card();
        chart.setMinWidth(0);
        var meter =
                card(
                        row(label("Tải cao nhất", "section"), gap(), icon("live", "#1c795b")),
                        occupancy,
                        gauge,
                        row(mini("Trực tuyến", online), mini("Đang họp", meeting)));
        meter.setMinWidth(236);
        meter.prefWidthProperty().bind(sheet.widthProperty().multiply(.285));
        var kpis = new GridPane();
        kpis.setHgap(12);
        kpis.setVgap(12);
        for (int i = 0; i < 2; i++) {
            var c = new ColumnConstraints();
            c.setPercentWidth(50);
            kpis.getColumnConstraints().add(c);
        }
        var serverCard =
                card(
                        row(
                                label("Hạ tầng máy chủ", "section"),
                                gap(),
                                button("Máy chủ", "small", () -> navigate(5)),
                                button("Phân bổ phòng", "small", this::allocations)),
                        servers,
                        metrics);
        sheet.getChildren().addAll(row(grow(chart), meter), kpis, serverCard);
        var menu = row();
        menu.setSpacing(3);
        for (String unit : List.of("DAY", "WEEK", "MONTH", "YEAR")) {
            String title =
                    switch (unit) {
                        case "DAY" -> "Ngày";
                        case "WEEK" -> "Tuần";
                        case "MONTH" -> "Tháng";
                        default -> "Năm";
                    };
            menu.getChildren()
                    .add(
                            button(
                                    title,
                                    unit.equals(period) ? "small ink" : "small",
                                    () -> {
                                        period = unit;
                                        navigate(0);
                                    }));
        }
        chart.getChildren()
                .addAll(
                        label("Tăng trưởng người dùng", "section"),
                        menu,
                        label("Đang tải…", "muted"));
        ticks = 0;
        refreshOverview =
                () -> {
                    var b = new JsonObject();
                    b.addProperty("unit", period);
                    load(
                            "ADMIN_OVERVIEW",
                            b,
                            d -> {
                                totalUsers = num(d, "users");
                                var growth = d.getAsJsonArray("growth");
                                int now = num(growth.get(7).getAsJsonObject(), "count"),
                                        prev = num(growth.get(6).getAsJsonObject(), "count");
                                var trend =
                                        label(
                                                prev == 0
                                                        ? (now == 0
                                                                ? "Không đổi"
                                                                : "Kỳ trước chưa có đăng ký")
                                                        : String.format(
                                                                Locale.ROOT,
                                                                "%+.1f%% so với kỳ trước",
                                                                100.0 * (now - prev) / prev),
                                                now < prev ? "warn" : "tag");
                                chart.getChildren().remove(2, chart.getChildren().size());
                                kpis.getChildren().clear();
                                var graph = new Charts(growth, period);
                                VBox.setVgrow(graph, Priority.ALWAYS);
                                chart.getChildren()
                                        .addAll(
                                                graph,
                                                row(
                                                        label(now + " tài khoản mới", "strong"),
                                                        gap(),
                                                        trend));
                                kpis.add(
                                        stat(
                                                "user",
                                                "Tài khoản",
                                                str(d, "users"),
                                                "Đã đăng ký",
                                                "Tổng số người dùng"),
                                        0,
                                        0);
                                kpis.add(
                                        stat(
                                                "video",
                                                "Phòng đang mở",
                                                "",
                                                str(d, "rooms") + " phòng đã tạo",
                                                "Bao gồm lịch sử"),
                                        1,
                                        0);
                                kpis.add(
                                        stat(
                                                "calendar",
                                                "Lịch hẹn",
                                                str(d, "schedules"),
                                                "Đã tạo",
                                                "Tất cả thời gian"),
                                        0,
                                        1);
                                kpis.add(
                                        stat(
                                                "history",
                                                "Không hoạt động",
                                                str(d, "idleUsers") + " / " + str(d, "users"),
                                                "Tài khoản trên 30 ngày",
                                                str(d, "idleRooms")
                                                        + " / "
                                                        + str(d, "storedRooms")
                                                        + " phòng đã đóng trên 30 ngày"),
                                        1,
                                        1);
                                tabs[2].setText(
                                        PAGES[2]
                                                + (num(d, "feedback") > 0
                                                        ? " · " + num(d, "feedback")
                                                        : ""));
                                tabs[3].setText(
                                        PAGES[3]
                                                + (num(d, "trash") > 0
                                                        ? "  · " + num(d, "trash")
                                                        : ""));
                                update(d);
                            });
                    load(
                            "ADMIN_SFU_LIST",
                            new JsonObject(),
                            r -> {
                                nodes = r;
                            });
                };
        refreshOverview.run();
        timer.playFromStart();
    }

    private Runnable refreshOverview;

    private VBox stat(String icon, String title, String value, String caption, String detail) {
        var number = icon.equals("video") ? active : label(value, "section");
        number.setStyle("-fx-font-size:23px;");
        return card(
                row(Glass.icon(icon, "#1d755c"), label(title, "strong"), gap()),
                row(number, gap(), label(caption, "muted")),
                wrap(detail, "muted"));
    }

    private void admission(JsonObject body) {
        load("ADMIN_ADMISSION", body, data -> {
            serverPanel.completed();
            serverPanel.update(data);
            report(data);
            notifyUser((yes(body, "paused") ? "Đã ngừng nhận mới trên " : "Đã gỡ lệnh ngừng nhận mới trên ")
                    + str(body, "id") + ".");
        }, () -> {
            serverPanel.completed();
            live();
        });
    }

    private void report(JsonObject data) {
        JsonObject samples = data.getAsJsonObject("hosts");
        if (samples == null) return;
        String name = "";
        double peak = -1;
        for (var entry : samples.entrySet()) {
            var sample = entry.getValue().getAsJsonObject();
            if (!yes(sample, "online") || !sample.has("peak")) continue;
            double load = sample.get("peak").getAsDouble();
            if (load > peak) {
                peak = load;
                name = entry.getKey();
            }
        }
        alert.setVisible(peak >= 90);
        alert.setText("Cảnh báo  ·  " + name + "  " + Math.round(peak) + "%");
        occupancy.setText(peak < 0 ? "Đang chờ số liệu" : name);
        gauge.update((int) Math.max(0, Math.round(peak)), peak < 0 ? 0 : 100);
    }

    private void live() {
        if (livePending || closed) return;
        if (page != 0) {
            livePending = true;
            load("ADMIN_LIVE", new JsonObject(), data -> {
                report(data);
                if (page == 5) serverPanel.update(data);
            }, () -> {
                if (page == 5) serverPanel.update(new JsonObject());
            });
            return;
        }
        if (++ticks == 60) {
            ticks = 0;
            refreshOverview.run();
            return;
        }
        livePending = true;
        load("ADMIN_LIVE", new JsonObject(), this::update);
    }

    private void update(JsonObject d) {
        int count = num(d, "meeting");
        online.setText(str(d, "online") + " / " + totalUsers);
        meeting.setText("" + count);
        active.setText(str(d, "activeRooms"));
        report(d);
        var hosts = d.getAsJsonObject("hosts");
        servers.getChildren().clear();
        var ids = new LinkedHashMap<String, String>();
        ids.put("backend", "Backend + MySQL");
        if (nodes.has("items"))
            for (var e : nodes.getAsJsonArray("items")) {
                var node = e.getAsJsonObject();
                ids.put(
                        str(node, "sfuId"),
                        str(node, "name") + "  ·  " + num(node, "activeRooms") + " phòng");
            }
        ids.put("stun", "STUN / TURN");
        for (var id : hosts.keySet()) ids.putIfAbsent(id, id);
        var grid = new FlowPane(8, 8);
        servers.getChildren().add(grid);
        ids.forEach(
                (id, title) -> {
                    var b =
                            button(
                                    title,
                                    host.equals(id) ? "ink" : "soft",
                                    () -> {
                                        host = id;
                                        update(d);
                                    });
                    grid.getChildren().add(b);
                });
        metrics.getChildren().clear();
        if (!hosts.has(host) || !yes(hosts.getAsJsonObject(host), "online")) {
            metrics.getChildren()
                    .add(
                            label(
                                    hosts.has(host)
                                            ? "Mất kết nối"
                                            : host.equals("backend")
                                                    ? "Đang đo tài nguyên…"
                                                    : "Chưa nhận dữ liệu từ máy chủ",
                                    "muted"));
            return;
        }
        var data = hosts.getAsJsonObject(host);
        for (String k : List.of("cpu", "ram", "disk")) {
            if (!data.has(k)) continue;
            var value = data.get(k).getAsDouble();
            var bar = grow(new ProgressBar(value / 100));
            var caption = label(k.equals("disk") ? "Ổ đĩa" : k.toUpperCase(Locale.ROOT), "strong");
            caption.setMinWidth(62);
            metrics.getChildren()
                    .add(row(caption, bar, label(String.format("%.1f%%", value), "strong")));
        }
        metrics.getChildren()
                .add(
                        label(
                                data.has("up") && data.has("down")
                                        ? String.format(
                                                "↑  %.2f Mbps gửi      ↓  %.2f Mbps nhận",
                                                data.get("up").getAsDouble(),
                                                data.get("down").getAsDouble())
                                        : "Đang lấy mẫu lưu lượng…",
                                "strong"));
    }

    private void allocations() {
        var dialog = new Dialog<Void>();
        dialog.initOwner(getScene().getWindow());
        dialog.setTitle("Phân bổ phòng trên SFU");
        var list = new ListView<String>();
        list.setPrefSize(590, 370);
        var activeOnly = new CheckBox("Chỉ phòng đang mở");
        activeOnly.setSelected(true);
        var next = new Button("Xem thêm");
        var filter = new ComboBox<String>();
        filter.getItems().add("Tất cả SFU");
        if (nodes.has("items"))
            for (var v : nodes.getAsJsonArray("items"))
                filter.getItems().add(str(v.getAsJsonObject(), "sfuId"));
        filter.getSelectionModel().selectFirst();
        var cursor = new JsonObject();
        Runnable fetch =
                () -> {
                    next.setDisable(true);
                    filter.setDisable(true);
                    activeOnly.setDisable(true);
                    cursor.addProperty("activeOnly", activeOnly.isSelected());
                    if (filter.getSelectionModel().getSelectedIndex() > 0)
                        cursor.addProperty("sfuId", filter.getValue());
                    load(
                            "ADMIN_SFU_ALLOCATIONS",
                            cursor.deepCopy(),
                            r -> {
                                for (var v : r.getAsJsonArray("items")) {
                                    var a = v.getAsJsonObject();
                                    list.getItems()
                                            .add(
                                                    str(a, "sfuId")
                                                            + "   ·   "
                                                            + str(a, "roomName")
                                                            + "   ·   "
                                                            + str(a, "startedAt")
                                                            + "   "
                                                            + str(a, "endedAt"));
                                    cursor.add("before", a.get("allocationId"));
                                }
                                next.setDisable(!yes(r, "hasMore"));
                                filter.setDisable(false);
                                activeOnly.setDisable(false);
                            });
                };
        Runnable reset =
                () -> {
                    list.getItems().clear();
                    cursor.remove("before");
                    cursor.remove("sfuId");
                    fetch.run();
                };
        filter.setOnAction(e -> reset.run());
        activeOnly.setOnAction(e -> reset.run());
        next.setOnAction(e -> fetch.run());
        list.setPlaceholder(label("Chưa có phân bổ", "muted"));
        dialog.getDialogPane().setContent(new VBox(12, row(filter, activeOnly, gap(), next), list));
        dialog.getDialogPane().getButtonTypes().add(ButtonType.CLOSE);
        dialog.show();
        fetch.run();
    }

    private void refreshBrand() {
        brand.setText(str(profile, "name").isBlank() ? "MiniMeeting" : str(profile, "name"));
        if (str(profile, "logo").isBlank()) {
            mark.getChildren().setAll(icon("video", "white"));
        } else {
            var logo = new ImageView(AdminEditor.image(str(profile, "logo")));
            logo.setFitHeight(32);
            logo.setFitWidth(32);
            logo.setPreserveRatio(true);
            mark.getChildren().setAll(logo);
        }
    }

    public void settingsChanged(JsonObject update) {
        profile = update;
        refreshBrand();
        if (page == 0) navigate(0);
    }

    public void dispose() {
        closed = true;
        timer.stop();
        dismiss.stop();
    }
}
