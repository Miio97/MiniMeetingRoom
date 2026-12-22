package client.UI.admin;

import com.google.gson.JsonArray;

import javafx.scene.canvas.Canvas;
import javafx.scene.canvas.GraphicsContext;
import javafx.scene.control.Tooltip;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import javafx.scene.paint.*;

/** Daily signups (line) or appointments by start date (bars). */
final class MiniChart extends Region {
    private final Canvas canvas = new Canvas();
    private final boolean bars;
    private int[] values = {};
    private int max;

    MiniChart(boolean bars) {
        this.bars = bars;
        getChildren().add(canvas);
        setMinSize(0, 22);
        setPrefHeight(34);
        VBox.setVgrow(this, Priority.ALWAYS);
        Tooltip.install(this, new Tooltip(bars
                ? "Lịch hẹn theo ngày bắt đầu, từ 7 ngày trước đến 6 ngày tới"
                : "Lượt đăng ký trong 8 ngày gần nhất"));
    }

    void update(JsonArray days) {
        values = new int[days == null ? 0 : days.size()];
        max = 1;
        for (int i = 0; i < values.length; i++) {
            var point = days.get(i);
            values[i] = bars ? point.getAsInt() : Glass.num(point.getAsJsonObject(), "count");
            max = Math.max(max, values[i]);
        }
        requestLayout();
    }

    @Override
    protected void layoutChildren() {
        double w = getWidth(), h = getHeight();
        canvas.setWidth(w);
        canvas.setHeight(h);
        var g = canvas.getGraphicsContext2D();
        g.clearRect(0, 0, w, h);
        if (values.length < 2 || w < 12 || h < 12) return;
        boolean light = getScene() != null && getScene().getRoot().getStyleClass().contains("light-mode");
        var green = Color.web(light ? "#20876d" : "#6adeb1");
        if (bars) {
            double step = w / values.length;
            for (int i = 0; i < values.length; i++) {
                double height = Math.max(3, values[i] * (h - 2) / max);
                g.setFill(values[i] == 0 ? Color.web(light ? "#dce6df" : "#406255") : green);
                g.fillRoundRect((i + .14) * step, h - height, step * .72, height, 5, 5);
            }
        } else line(g, w, h, green);
    }

    private void line(GraphicsContext g, double w, double h, Color green) {
        double step = (w - 10) / (values.length - 1);
        double y = h - 5 - (h - 10) * values[0] / max;
        g.beginPath();
        g.moveTo(5, y);
        for (int i = 1; i < values.length; i++) {
            double x = 5 + i * step, mid = x - step / 2;
            double next = h - 5 - (h - 10) * values[i] / max;
            g.bezierCurveTo(mid, y, mid, next, x, next);
            y = next;
        }
        g.setStroke(green);
        g.setLineWidth(2.4);
        g.stroke();
        g.lineTo(w - 5, h);
        g.lineTo(5, h);
        g.closePath();
        g.setFill(new LinearGradient(0, 0, 0, h, false, CycleMethod.NO_CYCLE,
                new Stop(0, Color.web("#26987c", .35)), new Stop(1, Color.TRANSPARENT)));
        g.fill();
        g.setFill(Color.WHITE);
        g.fillOval(w - 10, y - 5, 10, 10);
        g.setFill(green);
        g.fillOval(w - 8, y - 3, 6, 6);
    }
}
