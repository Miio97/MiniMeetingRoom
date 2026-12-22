package client.UI.admin;

import static client.UI.admin.Glass.*;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.Label;
import javafx.scene.control.ProgressBar;
import javafx.scene.control.Tooltip;
import javafx.scene.layout.*;

import java.util.Locale;

final class OverviewStats extends GridPane {
    private final Label users = value(), today = label("—", "tag"), presence = detail(), registered = detail();
    private final Label open = value(), state = pill(), created = detail(), participants = detail(), peak = detail();
    private final Label schedules = value(), breakdown = detail(), scheduleTotal = detail();
    private final Label idle = value(), share = detail(), idleUsers = pill(), idleRooms = pill(), activity = detail();
    private final ProgressBar roomBar = bar(), idleBar = bar();
    private final MiniChart signups = new MiniChart(false), calendar = new MiniChart(true);
    private int totalUsers;

    OverviewStats() {
        super(10, 10);
        today.setTooltip(new Tooltip("Tài khoản đăng ký hôm nay và tỷ lệ trên tổng số tài khoản"));
        roomBar.setTooltip(new Tooltip("Số phòng đang mở so với mức cao nhất hôm nay"));
        peak.setTooltip(new Tooltip("Số phòng mở đồng thời cao nhất hôm nay kể từ khi máy chủ khởi động"));
        var counts = new FlowPane(5, 3, idleUsers, idleRooms);
        getChildren().addAll(
                stat("Tài khoản", users, today, registered, signups, presence),
                stat("Phòng đang mở", open, state, peak, created, roomBar, participants),
                stat("Lịch hẹn", schedules, label("Tổng số lịch đã tạo", "stat-pill"),
                        scheduleTotal, breakdown, calendar),
                stat("Offline", idle, label("tài khoản", "muted"),
                        activity, share, idleBar, counts));
        layoutStats();
        widthProperty().addListener(o -> layoutStats());
    }

    private void layoutStats() {
        int columns = getWidth() >= 920 ? 4 : getWidth() >= 460 ? 2 : 1;
        if (getColumnConstraints().size() == columns) return;
        getColumnConstraints().clear();
        for (int i = 0; i < columns; i++) {
            var column = new ColumnConstraints();
            column.setPercentWidth(100.0 / columns);
            getColumnConstraints().add(column);
        }
        for (int i = 0; i < getChildren().size(); i++)
            GridPane.setConstraints(getChildren().get(i), i % columns, i / columns);
    }

    private static Label value() { return label("—", "stat-value"); }
    private static Label detail() { return label("—", "stat-detail"); }
    private static Label pill() { return label("—", "stat-pill"); }

    private static ProgressBar bar() {
        var bar = new ProgressBar(0);
        bar.setMaxWidth(Double.MAX_VALUE);
        return bar;
    }

    private static VBox stat(String title, Label number, Label badge, Label footer, Node... content) {
        var summary = row(number, badge);
        summary.setSpacing(7);
        number.setMinWidth(USE_PREF_SIZE);
        var body = new VBox(7, content);
        body.getStyleClass().add("stat-body");
        body.setAlignment(Pos.BOTTOM_LEFT);
        VBox.setVgrow(body, Priority.ALWAYS);
        footer.setMaxWidth(Double.MAX_VALUE);
        footer.getStyleClass().add("stat-footer");
        var box = card(wrap(title, "strong"), summary, body, footer);
        box.getStyleClass().add("stat");
        box.setMinWidth(0);
        return box;
    }

    void overview(JsonObject data, String period) {
        totalUsers = num(data, "users");
        users.setText(str(data, "users"));
        registered.setText(totalUsers + " người dùng đã đăng ký");
        JsonArray days = data.getAsJsonArray("signupDays");
        if (days == null && period.equals("DAY")) days = data.getAsJsonArray("growth");
        signups.update(days);
        if (days != null && !days.isEmpty()) {
            int added = num(days.get(days.size() - 1).getAsJsonObject(), "count");
            today.setText("+" + added + " hôm nay" + (totalUsers > 0 ? "  ·  " + percent(added) : ""));
        } else today.setText("Chưa có số liệu ngày");
        created.setText(str(data, "rooms") + " phòng đã tạo");
        schedules.setText(str(data, "schedules"));
        scheduleTotal.setText("Tổng cộng " + str(data, "schedules") + " lịch hẹn");
        breakdown.setText("Sắp tới " + count(data, "upcomingSchedules")
                + "   ·   Hoàn thành " + count(data, "completedSchedules"));
        calendar.update(data.getAsJsonArray("scheduleDays"));

        int inactive = num(data, "idleUsers");
        String ratio = inactive + " / " + totalUsers;
        idle.setText(ratio);
        share.setText(totalUsers > 0 ? percent(inactive) + " không hoạt động" : "Chưa có tài khoản");
        idleBar.setProgress(totalUsers > 0 ? (double) inactive / totalUsers : 0);
        idleUsers.setText("Tài khoản " + inactive + "/" + totalUsers);
        idleRooms.setText("Phòng đóng " + str(data, "idleRooms") + "/" + str(data, "storedRooms"));
        activity.setText(totalUsers > 0 ? percent(totalUsers - inactive) + " tài khoản hoạt động" : "—");
    }

    void live(JsonObject data) {
        int online = num(data, "online"), active = num(data, "activeRooms");
        presence.setText(online + " trực tuyến   ·   " + Math.max(0, totalUsers - online) + " ngoại tuyến");
        open.setText(str(data, "activeRooms"));
        state.setText(active > 0 ? "Đang hoạt động" : "Không hoạt động");
        participants.setText("Đang họp " + count(data, "meeting") + "   ·   Chờ " + count(data, "waiting"));
        int highest = num(data, "peakRooms");
        peak.setText("Cao nhất hôm nay " + count(data, "peakRooms") + " phòng");
        roomBar.setProgress(highest > 0 ? (double) active / highest : 0);
    }

    private static String count(JsonObject data, String key) {
        return data.has(key) ? str(data, key) : "—";
    }

    private String percent(int count) {
        double p = 100.0 * count / totalUsers;
        return String.format(Locale.forLanguageTag("vi-VN"), p == Math.rint(p) ? "%.0f%%" : "%.1f%%", p);
    }
}
