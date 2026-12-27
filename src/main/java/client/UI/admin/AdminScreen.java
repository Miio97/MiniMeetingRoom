package client.UI.admin;

import static client.UI.admin.Glass.*;

import client.meeting.MeetingSession;

import com.google.gson.*;

import common.signaling.SignalException;

import javafx.animation.*;
import javafx.beans.binding.Bindings;
import javafx.css.PseudoClass;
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
    private final AdminReadCache reads;
    private final String name;
    private int ticks;
    private final VBox sheet = new VBox(16);
    private final ScrollPane scroll = new ScrollPane(sheet);
    private final Timeline timer;
    private final Button[] tabs = new Button[PAGES.length];
    private final javafx.beans.property.StringProperty status =
            new javafx.beans.property.SimpleStringProperty("Đang kết nối…");
    private final Label message = wrap("", "warn");
    private final TextField search = field("", "Tìm mục quản trị, máy chủ, giới hạn…");
    private final OverviewStats stats = new OverviewStats();
    private final Label occupancy = label("Đang tải…", "muted");
    private final Charts gauge = new Charts(null, "");
    private final ServerPanel serverPanel = new ServerPanel(this::admission);
    private final Button alert = button("", "danger", () -> navigate(5));
    private final GridPane servers = new GridPane(14, 12);
    private final Label comparison = wrap("Đang chờ số liệu…", "muted");
    private final Button markLoad = button("Lấy mốc", "small", this::markLoad);
    private JsonObject baseline;
    private int meeting = -1;
    private String sampleAt;
    private final Label brand = label("", "rail-name");
    private final Button sync = button("Đồng bộ", "ink", this::publish);
    private final Label monitoring = label("", "tag");
    private final StackPane mark = new StackPane();
    private final Label initial = label("", "white");
    private final PauseTransition dismiss = new PauseTransition(Duration.seconds(6));
    private JsonObject profile, nodes = new JsonObject();
    // Before migration 018, ADMIN_SAVE publishes immediately. Stage edits in this window
    // until the administrator confirms synchronization, even on that backend.
    private JsonObject localChanges;
    private String period = "DAY";
    private int page, generation, settingsTab;
    private boolean closed, livePending;
    private JsonObject hosts;
    private client.UI.screens.ExploreScreen studio;

    public AdminScreen(MeetingSession session, JsonObject profile, String name, Runnable logout) {
        this(session::adminRequest, profile, name, logout);
    }

    AdminScreen(Api api, JsonObject profile, String name, Runnable logout) {
        this(api, profile, name, logout, System::nanoTime);
    }

    AdminScreen(Api api, JsonObject profile, String name, Runnable logout, java.util.function.LongSupplier clock) {
        reads = new AdminReadCache(api, clock);
        this.profile = profile;
        this.name = name;
        getStyleClass().add("admin");
        getStylesheets().addAll(
                getClass().getResource("/styles/workspace.css").toExternalForm(),
                getClass().getResource("/styles/admin.css").toExternalForm());
        // Canvas pixels need a redraw when the shared theme changes.
        getStyleClass().addListener((javafx.beans.InvalidationListener) ignored ->
                lookupAll(".overview Canvas").forEach(canvas -> canvas.getParent().requestLayout()));
        setSpacing(18);
        var rail = sidebar(logout);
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
                        sync,
                        round("reload", "Tải lại", this::reload),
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
        var compact = PseudoClass.getPseudoClass("compact");
        heightProperty().addListener((o, old, h) -> sheet.pseudoClassStateChanged(compact, h.doubleValue() < 800));
        gauge.prefHeightProperty().bind(Bindings.max(124, Bindings.min(250, heightProperty().subtract(680))));
        servers.getStyleClass().add("host-metrics");
        markLoad.setDisable(true);
        markLoad.setTooltip(new Tooltip("So với mẫu hiện tại. Mốc tự đổi khi số người đang họp thay đổi."));
        for (double width : new double[] {22, 17, 17, 17, 13.5, 13.5}) {
            var column = new ColumnConstraints();
            column.setPercentWidth(width);
            servers.getColumnConstraints().add(column);
        }
        scroll.setFitToWidth(true);
        scroll.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
        VBox.setVgrow(scroll, Priority.ALWAYS);
        var main = new VBox(14, bar, message, scroll);
        main.setMinWidth(0);
        getChildren().addAll(rail, grow(main));
        timer = new Timeline(new KeyFrame(Duration.seconds(5), e -> {
            reads.expireLive();
            live();
        }));
        timer.setCycleCount(Animation.INDEFINITE);
        navigate(0);
    }

    private VBox sidebar(Runnable logout) {
        var rail = new VBox(7);
        rail.getStyleClass().add("rail");
        rail.setMinWidth(USE_PREF_SIZE);
        rail.setMaxWidth(USE_PREF_SIZE);
        refreshBrand();
        mark.setMinSize(40, 40);
        mark.setStyle(
                "-fx-background-color:#32846d;-fx-background-radius:13;-fx-border-color:#96cabc;-fx-border-radius:13;");
        var branding = grow(row(mark, new VBox(1, brand, label("Quản trị hệ thống", "fog"))));
        branding.setMinWidth(0);
        var toggle = new ToggleButton("", icon("collapse", "white"));
        toggle.getStyleClass().add("rail-toggle");
        toggle.accessibleTextProperty().bind(Bindings.when(toggle.selectedProperty())
                .then("Mở rộng thanh bên").otherwise("Thu gọn thanh bên"));
        var hint = new Tooltip();
        hint.textProperty().bind(toggle.accessibleTextProperty());
        toggle.setTooltip(hint);
        var header = row(branding, toggle);
        header.setAlignment(Pos.CENTER);
        var heading = label("   KHÔNG GIAN LÀM VIỆC", "fog");
        VBox.setMargin(heading, new Insets(24, 0, 0, 0));
        rail.getChildren().addAll(header, heading);
        String[] icons = {"dashboard", "settings", "explore", "help", "trash", "server"};
        for (int i = 0; i < PAGES.length; i++) {
            int j = i;
            tabs[i] = navButton(PAGES[i], icons[i], () -> navigate(j), toggle);
            rail.getChildren().add(tabs[i]);
        }
        var fill = new Region();
        VBox.setVgrow(fill, Priority.ALWAYS);
        initial.setText(name.isBlank() ? "A" : name.substring(0, 1).toUpperCase(Locale.ROOT));
        initial.setAlignment(Pos.CENTER);
        initial.setMinSize(38, 38);
        initial.setStyle(
                "-fx-background-radius:22;-fx-background-color:linear-gradient(to bottom"
                    + " right,#56a48f,#236952);-fx-border-radius:22;-fx-border-color:#96cabc;");
        var accountHint = new Tooltip();
        accountHint.textProperty().bind(Bindings.concat(name, "\n", status));
        initial.setTooltip(accountHint);
        var identity = grow(new VBox(label(name, "rail-name"), label("Quản trị viên", "fog")));
        identity.setMinWidth(0);
        var account = row(initial, identity);
        account.setAlignment(Pos.CENTER);
        var signOut = navButton("Đăng xuất", "exit", logout, toggle);
        signOut.getStyleClass().add("sign-out");
        rail.getChildren().addAll(fill, account, signOut);

        var expanded = toggle.selectedProperty().not();
        for (Node node : List.of(branding, heading, identity)) {
            node.visibleProperty().bind(expanded);
            node.managedProperty().bind(expanded);
        }
        toggle.selectedProperty().addListener((o, old, collapsed) -> {
            rail.pseudoClassStateChanged(PseudoClass.getPseudoClass("collapsed"), collapsed);
            toggle.setGraphic(icon(collapsed ? "expand" : "collapse", "white"));
        });
        return rail;
    }

    private static Button navButton(String title, String symbol, Runnable action, ToggleButton toggle) {
        var b = button(title, "nav", action);
        b.setWrapText(true);
        b.setMinWidth(0);
        b.setMaxWidth(Double.MAX_VALUE);
        b.setGraphic(icon(symbol, "#e3fcf3"));
        b.accessibleTextProperty().bind(b.textProperty());
        var tip = new Tooltip();
        tip.textProperty().bind(b.textProperty());
        b.tooltipProperty().bind(Bindings.when(toggle.selectedProperty()).then(tip).otherwise((Tooltip) null));
        return b;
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

    private void publish() {
        sync.setDisable(true);
        load("ADMIN_SYNC_PREVIEW", new JsonObject(), preview -> {
            sync.setDisable(false);
            boolean local = yes(preview, "local");
            var changes = new LinkedHashSet<String>();
            for (var key : preview.getAsJsonArray("changes")) {
                changes.add(switch (key.getAsString()) {
                    case "STICKER" -> "Sticker hệ thống";
                    case "FILTER" -> "Filter hệ thống";
                    case "BACKGROUND" -> "Phông nền hệ thống";
                    case "name" -> "Tên ứng dụng · " + str(preview, "name");
                    case "theme" -> "Giao diện mặc định · " + switch (str(preview, "theme")) {
                        case "LIGHT" -> "Sáng";
                        case "DARK" -> "Tối";
                        default -> "Theo người dùng";
                    };
                    case "logo" -> "Logo ứng dụng";
                    case "faq" -> "Hướng dẫn và câu hỏi thường gặp";
                    case "mode", "start", "end", "notice" -> "Bảo trì · " + switch (str(preview, "mode")) {
                        case "BLOCK" -> "Chặn tạo, mở và vào phòng mới";
                        case "NOTICE" -> "Chỉ thông báo";
                        default -> "Tắt";
                    };
                    case "version", "url", "signature" -> "Bản Desktop · " + str(preview, "version");
                    case "webVersion" -> "Bản Web · " + str(preview, "webVersion");
                    case "notes" -> "Nội dung cập nhật";
                    default -> Arrays.stream(common.admin.Limit.values())
                            .filter(limit -> limit.name().equals(key.getAsString()))
                            .map(limit -> limit.title + " · " + num(preview, limit.name()))
                            .findFirst().orElse("Cấu hình hệ thống");
                });
            }
            if (changes.isEmpty()) {
                notifyUser(local ? "Chưa có cấu hình đã lưu. Đồng bộ Khám phá cần nâng cấp máy chủ và chạy bản 018."
                        : "Chưa có thay đổi đã lưu cần đồng bộ.");
                return;
            }
            String scope = local
                    ? "Máy chủ cũ chỉ nhận cấu hình đã lưu trong cửa sổ này. Khám phá cần bản 018."
                    : "Mọi thay đổi đã lưu của các quản trị viên sẽ được áp dụng cùng lúc.";
            if (!confirm(this, "Đồng bộ với Desktop và Web?",
                    scope + " Các ô chưa lưu sẽ không được gửi.\n\n• " + String.join("\n• ", changes))) return;
            publishConfirmed(preview);
        }, () -> sync.setDisable(false));
    }

    void publishConfirmed(JsonObject preview) {
        boolean local = yes(preview, "local");
        if (local && !Objects.equals(localChanges, preview.get("ticket"))) {
            notifyUser("Bản nháp đã thay đổi. Bấm Đồng bộ để xem lại.");
            return;
        }
        sync.setDisable(true);
        var request = new JsonObject();
        request.add("ticket", preview.get("ticket"));
        load(local ? "ADMIN_SAVE" : "ADMIN_SYNC", local ? preview.getAsJsonObject("ticket") : request, done -> {
            sync.setDisable(false);
            if (local) {
                localChanges = new JsonObject();
                localChanges.add("revision", profile.get("revision"));
                if (page == 1 || page == 3) navigate(page);
            }
            notifyUser("Đã đồng bộ. Thiết bị ngoại tuyến sẽ nhận thay đổi khi kết nối lại.");
        }, () -> sync.setDisable(false));
    }

    boolean localDraft() {
        return localChanges != null;
    }

    void saveDraft(JsonObject patch) {
        if (!localDraft()) {
            load("ADMIN_SAVE", patch.deepCopy(), r -> saved());
            return;
        }
        if (sync.isDisabled()) {
            notifyUser("Vui lòng đợi đồng bộ xong rồi lưu.");
            return;
        }
        if (!Objects.equals(profile.get("revision"), patch.get("revision"))
                || !Objects.equals(profile.get("revision"), localChanges.get("revision"))) {
            notifyUser("Cấu hình đã thay đổi. Hãy tải lại trước khi lưu.");
            return;
        }
        patch.entrySet().forEach(e -> localChanges.add(e.getKey(), e.getValue()));
        saved();
    }

    private void legacySettings(String type, Consumer<JsonObject> done) {
        if (!profile.has("revision")) {
            notifyUser("Không đọc được phiên bản cấu hình. Hãy đăng nhập lại.");
            return;
        }
        if (localDraft() && !profile.get("revision").equals(localChanges.get("revision"))) {
            notifyUser("Cấu hình trên máy chủ đã đổi. Hãy kiểm tra lại bản mới trước khi chỉnh sửa.");
            if (type.equals("ADMIN_SYNC_PREVIEW")) return;
            localChanges = null;
        }
        if (!localDraft()) {
            localChanges = new JsonObject();
            localChanges.add("revision", profile.get("revision"));
        }
        var draft = profile.deepCopy();
        var changed = new JsonArray();
        for (var entry : localChanges.entrySet()) {
            String key = entry.getKey();
            if (!entry.getValue().equals(profile.get(key))) changed.add(key);
            draft.add(key, entry.getValue());
        }
        if (type.equals("ADMIN_SYNC_PREVIEW")) {
            draft.addProperty("local", true);
            draft.add("ticket", localChanges.deepCopy());
            draft.add("changes", changed);
        }
        done.accept(draft);
    }

    void scrollTop() {
        scroll.setVvalue(0);
    }

    void reload() {
        reads.clear();
        navigate(page);
    }

    private void navigate(int index) {
        if (closed) return;
        if (studio != null) {
            studio.dispose();
            studio = null;
        }
        page = index;
        generation++;
        timer.play();
        if (index == 5) serverPanel.completed();
        livePending = false;
        refreshOverview = null;
        for (int i = 0; i < PAGES.length; i++) {
            tabs[i].getStyleClass().remove("chosen");
            if (i == page) tabs[i].getStyleClass().add("chosen");
        }
        scrollTop();
        sheet.getChildren().clear();
        sheet.getStyleClass().remove("overview");
        if (page == 0) {
            sheet.getStyleClass().add("overview");
            overview();
            return;
        }
        if (page == 5) {
            sheet.getChildren().addAll(row(label("Quản lý máy chủ", "head"), gap(),
                    label("Cập nhật mỗi 5 giây", "muted")), serverPanel);
            if (reads.recentLive() == null) serverPanel.update(new JsonObject());
            live();
            return;
        }
        if (page == 2) {
            studio = client.UI.screens.ExploreScreen.system(new EffectEditor(this));
            studio.setMinHeight(480);
            studio.prefHeightProperty().bind(scroll.heightProperty().subtract(56));
            sheet.getChildren().add(studio);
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
        var editor = new AdminEditor(this, body);
        if (page == 4) editor.list("ADMIN_TRASH", 0);
        else if (page == 3) editor.support();
        else if (settingsTab == 4) editor.list("ADMIN_LOG", 0);
        else
            load(
                    "ADMIN_DRAFT",
                    new JsonObject(),
                    p -> editor.settings(settingsTab, p));
    }

    void load(String type, JsonObject body, Consumer<JsonObject> done) {
        load(type, body, done, () -> {});
    }

    void load(String type, JsonObject body, Consumer<JsonObject> done, Runnable failed) {
        if (closed) return;
        int g = generation;
        reads.request(type, body, page == 1 && settingsTab == 2, (result, error) -> {
            if (closed) return;
            Throwable cause = error;
            while (cause != null && cause.getCause() != null) cause = cause.getCause();
            String code = cause instanceof SignalException se ? se.code() : "";
            // A reply to an earlier tab can still revoke access to this window.
            if (Set.of("ADMIN_REQUIRED", "SESSION_INVALID", "SESSION_REVOKED", "SESSION_EXPIRED").contains(code)) {
                revoke();
                return;
            }
            if (g != generation && !type.startsWith("ADMIN_SYNC")
                    && !(type.equals("ADMIN_SAVE") && localDraft())) return;
            if (error instanceof AdminReadCache.Superseded) {
                // A write invalidated this read while the same tab was still visible.
                load(type, body, done, failed);
                return;
            }
            if (type.equals("ADMIN_LIVE")) livePending = false;
            if (error != null) {
                failed.run();
                if (code.equals("UNKNOWN_OPERATION")
                        && (type.equals("ADMIN_DRAFT") || type.equals("ADMIN_SYNC_PREVIEW"))) {
                    legacySettings(type, done);
                    return;
                }
                status.set("●  Chưa đồng bộ");
                notifyUser(
                        switch (code) {
                            case "UNKNOWN_OPERATION" ->
                                    "Máy chủ chưa hỗ trợ chức năng này. Hãy nâng cấp backend và chạy bản 018.";
                            case "PUBLISH_SCHEMA_REQUIRED" ->
                                    "Máy chủ cần chạy scripts/018-publish-admin.sql.";
                            case "NOTHING_TO_SYNC" ->
                                    "Chưa có thay đổi cần đồng bộ.";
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
                                    type.equals("ADMIN_SYNC")
                                            ? "Bản nháp đã thay đổi. Bấm Đồng bộ để xem lại."
                                            : "Cấu hình đã thay đổi. Hãy tải lại trước khi lưu.";
                            case "INVALID_IMAGE" ->
                                    type.startsWith("ADMIN_EFFECT_")
                                            ? "Chọn ảnh PNG hoặc JPEG tối đa 4 MB, 16 triệu điểm ảnh và 8192 px mỗi chiều."
                                            : localDraft() && body.has("logo")
                                            ? "Máy chủ cũ từ chối logo. Hãy cập nhật backend và chạy bản 018."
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
                status.set(
                        "●  Hiển thị lúc "
                                + java.time.LocalTime.now()
                                        .format(
                                                java.time.format
                                                        .DateTimeFormatter
                                                        .ofPattern(
                                                                "HH:mm:ss")));
                if (type.equals("ADMIN_DRAFT")) localChanges = null;
                done.accept(result);
            }
        });
    }

    void saved() {
        notifyUser(localDraft() ? "Đã lưu tạm trong cửa sổ này. Bấm Đồng bộ trước khi đăng xuất."
                : "Đã lưu bản nháp. Bấm Đồng bộ để áp dụng cho người dùng.");
        navigate(page);
    }

    private void overview() {
        var hello = label("Xin chào, " + name, "head");
        hello.setMinWidth(0);
        var date =
                java.time.LocalDate.now()
                        .format(
                                java.time.format.DateTimeFormatter.ofPattern(
                                        "EEEE, dd MMMM yyyy", Locale.forLanguageTag("vi-VN")));
        var intro = new VBox(3, hello, row(monitoring, label(date, "overview-date")));
        intro.setMinWidth(0);
        sheet.getChildren()
                .add(
                        row(
                                grow(intro),
                                button("Máy chủ", "soft", () -> navigate(5)),
                                button("Cấu hình", "ink", () -> settings(0))));
        var chart = card();
        chart.setMinWidth(0);
        VBox.setVgrow(gauge, Priority.ALWAYS);
        var meter =
                card(
                        row(label("Tải cao nhất", "section"), gap(), occupancy),
                        gauge);
        meter.setMinWidth(250);
        meter.prefWidthProperty().bind(sheet.widthProperty().multiply(.30));
        var serverCard =
                card(
                        row(
                                label("Hạ tầng máy chủ", "section"),
                                grow(comparison),
                                markLoad,
                                button("Phân bổ phòng", "small", this::allocations)),
                        servers);
        sheet.getChildren().addAll(stats, row(grow(chart), meter), serverCard);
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
        var chartHeader = row(grow(wrap("Tăng trưởng người dùng", "section")), menu);
        chart.getChildren().addAll(chartHeader, label("Đang tải…", "muted"));
        ticks = 0;
        refreshOverview =
                () -> {
                    var b = new JsonObject();
                    b.addProperty("unit", period);
                    load(
                            "ADMIN_OVERVIEW",
                            b,
                            d -> {
                                stats.overview(d, period);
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
                                var graph = new Charts(growth, period);
                                VBox.setVgrow(graph, Priority.ALWAYS);
                                chart.getChildren()
                                        .setAll(
                                                chartHeader,
                                                graph,
                                                row(
                                                        label(now + " tài khoản mới", "strong"),
                                                        gap(),
                                                        trend));
                                updateBadges(d);
                                var sample = reads.recentLive();
                                if (sample != null) update(sample);
                                else live();
                            });
                    load(
                            "ADMIN_SFU_LIST",
                            new JsonObject(),
                            r -> {
                                nodes = r;
                                if (hosts != null) updateServers();
                            });
                };
        refreshOverview.run();
    }

    private Runnable refreshOverview;

    void refreshBadges() {
        var request = new JsonObject();
        request.addProperty("unit", period);
        load("ADMIN_OVERVIEW", request, this::updateBadges);
    }

    private void updateBadges(JsonObject data) {
        badge(3, num(data, "feedback"));
        badge(4, num(data, "trash"));
    }

    void badge(int index, int count) {
        tabs[index].setText(PAGES[index] + (count > 0 ? " · " + count : ""));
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
                trackLoad(data);
                if (page == 5) serverPanel.update(data);
            }, () -> {
                lostSample();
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
        load("ADMIN_LIVE", new JsonObject(), this::update, this::lostSample);
    }

    private void lostSample() {
        baseline = hosts = null;
        meeting = -1;
        servers.getChildren().clear();
        markLoad.setDisable(true);
        comparison.setText("Gián đoạn cập nhật · Đang chờ mẫu mới");
    }

    private void markLoad() {
        baseline = hosts.deepCopy();
        comparison.setText("Toàn hệ thống · " + meeting + " người · Mốc " + sampleAt);
        updateServers();
    }

    void update(JsonObject d) {
        stats.live(d);
        report(d);
        trackLoad(d);
        if (hosts != null) updateServers();
    }

    private void trackLoad(JsonObject d) {
        var next = d.getAsJsonObject("hosts");
        if (next == null || !d.has("meeting")) {
            lostSample();
            return;
        }
        int count = num(d, "meeting");
        if (meeting < 0) {
            comparison.setText("Toàn hệ thống · " + count + " người đang họp");
        } else if (count != meeting) {
            // Keep the last sample before the change while media streams settle.
            baseline = hosts.deepCopy();
            comparison.setText(String.format("Toàn hệ thống · %d → %d người (%+d) · Mốc %s",
                    meeting, count, count - meeting, sampleAt));
        }
        meeting = count;
        sampleAt = java.time.LocalTime.now().format(java.time.format.DateTimeFormatter.ofPattern("HH:mm:ss"));
        hosts = next;
        markLoad.setDisable(false);
        if (baseline != null) {
            baseline.entrySet().removeIf(e -> !next.has(e.getKey()) || !yes(next.getAsJsonObject(e.getKey()), "online"));
        }
    }

    private void updateServers() {
        servers.getChildren().clear();
        servers.addRow(0, label("Máy chủ", "muted"), label("CPU", "muted"),
                label("RAM", "muted"), label("Ổ đĩa", "muted"),
                label("Gửi (Mbps)", "muted"), label("Nhận (Mbps)", "muted"));
        var ids = new LinkedHashMap<String, String>();
        ids.put("backend", "Backend + MySQL");
        if (nodes.has("items"))
            for (var e : nodes.getAsJsonArray("items")) {
                var node = e.getAsJsonObject();
                String id = str(node, "sfuId");
                var sample = hosts.getAsJsonObject(id);
                int assigned = sample != null && sample.has("assigned")
                        ? num(sample, "assigned") : num(node, "activeRooms");
                ids.put(id, str(node, "name") + "  ·  " + assigned + " phòng");
            }
        ids.put("stun", "STUN / TURN");
        for (var id : hosts.keySet()) ids.putIfAbsent(id, id);
        int index = 0;
        for (var entry : ids.entrySet()) {
            String id = entry.getKey();
            var data = hosts.getAsJsonObject(id);
            servers.add(wrap(entry.getValue(), "strong"), 0, ++index);
            if (data == null || !yes(data, "online")) {
                String state = data != null ? "Mất kết nối"
                        : id.equals("backend") ? "Đang đo tài nguyên…" : "Chưa nhận dữ liệu từ máy chủ";
                servers.add(label(state, "muted"), 1, index, 5, 1);
                continue;
            }
            var before = baseline == null ? null : baseline.getAsJsonObject(id);
            int column = 1;
            for (String key : List.of("cpu", "ram", "disk", "up", "down")) {
                var current = column < 4 ? resource(data, key) : traffic(data, key);
                String change = delta(before, data, key);
                if (change != null) {
                    String style = change.startsWith("+") ? "load-rise" : change.startsWith("-") ? "load-fall" : "muted";
                    current = new VBox(1, current, label(change, style));
                }
                servers.add(current, column++, index);
            }
        }
    }

    private static String delta(JsonObject before, JsonObject now, String key) {
        if (before == null || !yes(before, "online") || !before.has(key) || !now.has(key)) return null;
        if (before.has("time") && now.has("time") && now.get("time").getAsLong() <= before.get("time").getAsLong())
            return "Chờ mẫu mới";
        double diff = now.get(key).getAsDouble() - before.get(key).getAsDouble();
        String unit = " điểm %";
        if (key.equals("up") || key.equals("down")) unit = " Mbps";
        if (key.equals("ram") && now.has("ramGb") && now.get("ramGb").getAsDouble() > 0
                && now.get("ramGb").equals(before.get("ramGb"))) {
            diff *= now.get("ramGb").getAsDouble() * 1024 / 100;
            unit = " MiB";
        }
        return Math.abs(diff) < .005 ? "Không đổi" : String.format(Locale.ROOT, "%+.2f", diff) + unit;
    }

    private static Node resource(JsonObject data, String key) {
        if (!data.has(key)) return label("—", "muted");
        double value = data.get(key).getAsDouble();
        var amount = label(String.format("%.1f%%", value), "strong");
        amount.setMinWidth(50);
        var bar = grow(new ProgressBar(value / 100));
        bar.setMinWidth(0);
        return row(amount, bar);
    }

    private static Label traffic(JsonObject data, String key) {
        return label(data.has(key) ? String.format("%.2f", data.get(key).getAsDouble()) : "—", "strong");
    }

    private void allocations() {
        var dialog = new Dialog<Void>();
        styleDialog(dialog);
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
                                next.setText("Xem thêm");
                            }, () -> {
                                next.setText("Thử lại");
                                next.setDisable(false);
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
        boolean maintenance = yes(profile, "maintenance");
        monitoring.setText(maintenance ? "●  Đang bảo trì" : "●  Theo dõi trực tiếp");
        monitoring.getStyleClass().removeAll("warn", "tag");
        monitoring.getStyleClass().add(maintenance ? "warn" : "tag");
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

    private void revoke() {
        dispose();
        sync.setDisable(true);
        localChanges = null;
        profile = new JsonObject();
        nodes = new JsonObject();
        hosts = null;
        serverPanel.update(new JsonObject());
        sheet.getChildren().setAll(label("Phiên đã hết hạn hoặc tài khoản không còn quyền quản trị. Hãy đăng xuất.", "section"));
    }

    public void settingsChanged(JsonObject update) {
        if (closed) return;
        if (update.has("admin") && !yes(update, "admin")) {
            revoke();
            return;
        }
        reads.settingsChanged();
        profile = update;
        refreshBrand();
    }

    public void dispose() {
        if (closed) return;
        closed = true;
        reads.clear();
        if (studio != null) studio.dispose();
        timer.stop();
        dismiss.stop();
    }
}
