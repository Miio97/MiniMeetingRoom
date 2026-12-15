package client.UI.components;

import common.meeting.MiniGame;
import javafx.geometry.VPos;
import javafx.scene.canvas.Canvas;
import javafx.scene.canvas.GraphicsContext;
import javafx.scene.layout.Region;
import javafx.scene.paint.Color;
import javafx.scene.shape.ArcType;
import javafx.scene.text.Font;
import javafx.scene.text.FontWeight;
import javafx.scene.text.TextAlignment;

import java.util.List;

/** The same normalized timeline as Flutter. Drawing never drives the result. */
final class MiniGameCanvas extends Region {
    private static final Color INK = Color.web("#182e29"), BACK = Color.web("#203831");
    private static final Color[] PALETTE = {Color.web("#d6ed96"), Color.web("#87d6c5"),
            Color.web("#f9cd80"), Color.web("#b6cbef")};
    private static final Font SMALL = Font.font("Segoe UI", FontWeight.BOLD, 13);
    private static final Font LARGE = Font.font("Segoe UI", FontWeight.BOLD, 17);
    private final Canvas canvas = new Canvas();
    private List<MiniGame.Player> players = List.of();
    private String kind;
    private int winner;
    private double progress;

    MiniGameCanvas() {
        getChildren().add(canvas);
        setPrefSize(0, 0);
        setMinSize(0, 0);
    }

    void show(String kind, List<MiniGame.Player> players, int winner) {
        this.kind = kind;
        this.players = players;
        this.winner = winner;
        setMinHeight("DUCKS".equals(kind) ? players.size() * 42 + 32 : 0);
        draw(0);
    }

    @Override protected void layoutChildren() {
        canvas.setWidth(getWidth());
        canvas.setHeight(getHeight());
        draw(progress);
    }

    void draw(double t) {
        progress = t;
        double w = canvas.getWidth(), h = canvas.getHeight();
        if (Math.min(w, h) < 40) return;
        var g = canvas.getGraphicsContext2D();
        g.clearRect(0, 0, w, h);
        g.setFill(BACK);
        g.fillRoundRect(0, 0, w, h, 36, 36);
        g.setTextAlign(TextAlignment.CENTER);
        g.setTextBaseline(VPos.CENTER);
        g.setFont(LARGE);
        g.save();
        if (players.size() < 2) {
            g.setFill(Color.WHITE);
            g.fillText("Chọn người chơi để xem trước", w / 2, h / 2, w - 24);
        } else if ("DUCKS".equals(kind)) {
            ducks(g, w, h, t);
        } else {
            g.translate(w / 2, h / 2);
            double ease = 1 - Math.pow(1 - t, 3);
            if ("ROULETTE".equals(kind)) roulette(g, w, ease);
            else wheel(g, Math.min(w, h) * .407, ease);
        }
        g.restore();
    }

    private static void pointer(GraphicsContext g, double y) {
        g.setFill(Color.WHITE);
        g.fillPolygon(new double[] {-13, 13, 0}, new double[] {y, y, y + 23}, 3);
    }

    private void wheel(GraphicsContext g, double r, double ease) {
        int n = players.size();
        double step = 360.0 / n;
        double rotation = -90 + (1800 - Math.max(0, winner) * step) * ease;
        g.setFill(Color.web("#416359"));
        g.fillOval(-r - 9, -r - 9, r * 2 + 18, r * 2 + 18);
        g.setStroke(BACK);
        g.setFont(Font.font("Segoe UI", FontWeight.BOLD, Math.clamp(3 * r / n, 9, 17)));
        g.save();
        g.rotate(rotation);
        for (int i = 0; i < n; i++) {
            g.setFill(PALETTE[i % 4]);
            g.fillArc(-r, -r, 2 * r, 2 * r, -step / 2, step, ArcType.ROUND);
            g.strokeLine(0, 0, r * Math.cos(Math.PI / n), -r * Math.sin(Math.PI / n));
            g.save();
            g.translate(.64 * r, 0);
            if (n <= 6) g.rotate(-rotation - i * step);
            else if (Math.cos(Math.toRadians(rotation + i * step)) < 0) g.rotate(180);
            g.setFill(INK);
            g.fillText(n > 18 ? "#" + (i + 1) : players.get(i).name(), 0, 0, r * .63);
            g.restore();
            g.rotate(step);
        }
        g.restore();
        g.setFill(BACK);
        g.fillOval(-r * .19, -r * .19, r * .38, r * .38);
        g.setFill(PALETTE[0]);
        g.fillOval(-r * .09, -r * .09, r * .18, r * .18);
        pointer(g, -r - 16);
    }

    private void roulette(GraphicsContext g, double w, double ease) {
        int n = players.size();
        double step = Math.min(w * .57, 186);
        double position = (Math.max(12 / n, 1) * n + Math.max(0, winner)) * ease;
        int side = (int) Math.ceil(w / step / 2) + 1;
        for (int j = (int) position - side; j <= (int) position + side; j++) {
            int i = Math.floorMod(j, n);
            double x = (j - position) * step;
            boolean center = j == Math.round(position);
            double height = center ? 122 : 96;
            g.setFill(center ? PALETTE[0] : Color.web("#386256"));
            g.fillRoundRect(x - step / 2 + 5, -height / 2, step - 10, height, 32, 32);
            g.setFill(center ? INK : Color.WHITE);
            g.setFont(SMALL);
            g.fillText("#" + (i + 1), x, -15, step - 20);
            g.setFont(LARGE);
            g.fillText(players.get(i).name(), x, 12, step - 24);
        }
        pointer(g, -78);
    }

    private void ducks(GraphicsContext g, double w, double h, double t) {
        double lane = (h - 32) / players.size(), names = Math.min(145, w * .27), finish = w - 32;
        g.setFont(SMALL);
        for (int i = 0; i < players.size(); i++) {
            double y = 16 + lane * (i + .5);
            g.setFill(Color.web(i % 2 == 0 ? "#175968" : "#196473"));
            g.fillRect(0, y - lane / 2, w, lane);
            g.setFill(Color.WHITE);
            g.fillText("#" + (i + 1) + "  " + players.get(i).name(), names / 2, y, names - 10);
            g.setFill(Color.web("#74d3e4", .25));
            for (int j = 0; j < 5; j++) {
                double x = names + (w - names) * ((j * .2 + i * .13 - t * 1.6 + 2) % 1);
                g.fillRoundRect(x, y + 11, 16, 2, 2, 2);
            }
            double phase = i * 2.4 + Math.max(0, winner);
            double distance = t * (1 - (i == winner ? 0 : .09 + (i % 5) * .027) * t * t)
                    + .061 * Math.sin(phase + 12 * t) * Math.sin(Math.PI * t);
            double x = names + 22 + (finish - names - 40) * distance;
            g.save();
            g.translate(x, y + 2 * Math.sin(phase + 26 * t));
            g.setFill(Color.web("#ffd472"));
            g.fillOval(-18, -3.5, 28, 17);
            g.fillOval(-3, -13, 18, 18);
            g.setFill(Color.web("#ff8d48"));
            g.fillOval(12, -5.5, 8, 5);
            g.setFill(INK);
            g.fillOval(7.2, -7.8, 3.6, 3.6);
            g.setFill(PALETTE[i % 4]);
            g.fillOval(-13.5, .5, 15, 9);
            g.restore();
        }
        g.setFill(Color.WHITE);
        for (int i = 0; i < (h - 32) / 8; i++)
            g.fillRect(finish + 3 + (i % 2) * 7, 16 + i * 8, 7, 8);
    }
}
