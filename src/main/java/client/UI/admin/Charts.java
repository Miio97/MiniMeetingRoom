package client.UI.admin;

import com.google.gson.JsonArray;

import javafx.scene.canvas.*;
import javafx.scene.layout.Region;
import javafx.scene.paint.*;
import javafx.scene.shape.*;
import javafx.scene.text.*;

import java.time.LocalDate;
import java.time.format.DateTimeFormatter;

final class Charts extends Region {
    private final Canvas canvas = new Canvas();
    private final JsonArray data;
    private final String unit;
    private int used, limit;

    Charts(JsonArray data, String unit) {
        this.data = data;
        this.unit = unit;
        getChildren().add(canvas);
        if (data != null) getStyleClass().add("growth-chart");
        setMinSize(100, data == null ? 115 : 82);
        setPrefHeight(145);
    }

    void update(int count, int capacity) {
        used = count;
        limit = capacity;
        requestLayout();
    }

    @Override
    protected void layoutChildren() {
        double w = getWidth(), h = getHeight();
        canvas.setWidth(w);
        canvas.setHeight(h);
        var g = canvas.getGraphicsContext2D();
        g.clearRect(0, 0, w, h);
        g.setTextAlign(TextAlignment.CENTER);
        g.setFont(Font.font("Segoe UI", 12));
        boolean light = getScene() != null && getScene().getRoot().getStyleClass().contains("light-mode");
        if (data == null) gauge(g, w, h, light);
        else if (data.size() > 1) growth(g, w, h, light);
    }

    private void growth(GraphicsContext g, double w, double h, boolean light) {
        double top = 20, bottom = h - 25;
        int max = 1;
        for (var e : data) max = Math.max(max, e.getAsJsonObject().get("count").getAsInt());
        int intervals = Math.min(4, max);
        max = (int) Math.ceil((double) max / intervals) * intervals;
        g.setLineWidth(1);
        g.setLineDashes(3, 5);
        g.setStroke(Color.web(light ? "#5f756c" : "#bad0c7", .27));
        g.setFill(Color.web(light ? "#405950" : "#bad0c7"));
        for (int i = 0; i <= intervals; i++) {
            double y = bottom - (bottom - top) * i / intervals;
            g.strokeLine(39, y, w - 18, y);
            int v = i * (max / intervals);
            g.fillText(v >= 10000 ? v / 1000 + "k" : "" + v, 16, y + 4);
        }
        g.setLineDashes();
        double dx = (w - 60) / (data.size() - 1);
        double[] yy = new double[data.size()];
        for (int i = 0; i < data.size(); i++) {
            var p = data.get(i).getAsJsonObject();
            double x = 39 + dx * i;
            yy[i] = bottom - (bottom - top) * p.get("count").getAsDouble() / max;
            String format =
                    switch (unit) {
                        case "YEAR" -> "yyyy";
                        case "MONTH" -> "MM/yy";
                        default -> "dd/MM";
                    };
            if (dx > 42 || i % 2 == 1)
                g.fillText(
                        LocalDate.parse(p.get("date").getAsString())
                                .format(DateTimeFormatter.ofPattern(format)),
                        x,
                        h - 7);
        }
        g.beginPath();
        g.moveTo(39, yy[0]);
        for (int i = 1; i < yy.length; i++) {
            double x = 39 + dx * i;
            g.bezierCurveTo(x - dx * .53, yy[i - 1], x - dx * .47, yy[i], x, yy[i]);
        }
        g.setStroke(Color.web(light ? "#168367" : "#6adeb1"));
        g.setLineWidth(2.8);
        g.stroke();
        g.lineTo(w - 21, bottom);
        g.lineTo(39, bottom);
        g.closePath();
        g.setFill(
                new LinearGradient(
                        0,
                        top,
                        0,
                        bottom,
                        false,
                        CycleMethod.NO_CYCLE,
                        new Stop(0, Color.web("#109876", .37)),
                        new Stop(1, Color.web("#139778", .03))));
        g.fill();
        for (int i = 0; i < yy.length; i++) {
            double x = 39 + dx * i;
            g.setFill(Color.WHITE);
            g.fillOval(x - 5, yy[i] - 5, 10, 10);
            g.setFill(Color.web("#18735f"));
            g.fillOval(x - 3, yy[i] - 3, 6, 6);
            g.setFill(Color.web(light ? "#18735f" : "#99eabe"));
            if (yy[i] < bottom)
                g.fillText(data.get(i).getAsJsonObject().get("count").getAsString(), x, yy[i] - 9);
        }
    }

    private void gauge(GraphicsContext g, double w, double h, boolean light) {
        boolean small = h < 155;
        double r = Math.min(w / 2 - 24, h - (small ? 58 : 74)), x = w / 2, y = (h + r - (small ? 18 : 26)) / 2;
        double ratio = limit > 0 ? Math.min(1, (double) used / limit) : 0;
        g.setStroke(Color.web(light ? "#49635a" : "#bad0c7", .65));
        g.setLineWidth(1.2);
        for (int i = 0; i <= 20; i++) {
            double a = Math.PI * i / 20,
                    dx = Math.cos(a),
                    dy = -Math.sin(a),
                    len = (i % 5 == 0 ? 21 : 16) - (small ? 4 : 0);
            g.strokeLine(
                    x + dx * (r + 9), y + dy * (r + 9), x + dx * (r + len), y + dy * (r + len));
        }
        g.setLineCap(StrokeLineCap.ROUND);
        g.setLineWidth(small ? 11 : 15);
        g.setStroke(Color.web(light ? "#dfeae5" : "#426459"));
        g.strokeArc(x - r, y - r, r * 2, r * 2, 0, 180, ArcType.OPEN);
        g.setStroke(
                new LinearGradient(
                        0,
                        0,
                        1,
                        0,
                        true,
                        CycleMethod.NO_CYCLE,
                        new Stop(0, Color.web("#398597")),
                        new Stop(.65, Color.web("#2b9567")),
                        new Stop(1, Color.web("#e09756"))));
        if (ratio > 0) g.strokeArc(x - r, y - r, r * 2, r * 2, 180, -180 * ratio, ArcType.OPEN);
        g.setFill(Color.web(light ? "#121c1a" : "#f0faf6"));
        g.save();
        g.translate(x, y);
        g.rotate(ratio * 180 - 90);
        g.fillPolygon(new double[] {-5, 0, 5}, new double[] {0, -r * .82, 0}, 3);
        g.restore();
        g.setLineWidth(3);
        g.setStroke(Color.web(light ? "#ffffff" : "#1b342d"));
        g.fillOval(x - 9, y - 9, 18, 18);
        g.strokeOval(x - 9, y - 9, 18, 18);
        g.setFont(Font.font("Segoe UI", FontWeight.BOLD, small ? 22 : 28));
        g.fillText(limit == 0 ? "—" : Math.round(ratio * 100) + "%", x, y + (small ? 32 : 41));
    }
}
