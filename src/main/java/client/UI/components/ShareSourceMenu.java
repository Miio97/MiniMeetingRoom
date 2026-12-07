package client.UI.components;

import client.media.CameraErrors;
import client.media.ScreenVideoInput;
import javafx.application.Platform;
import javafx.geometry.Side;
import javafx.scene.Node;
import javafx.scene.control.*;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.function.*;

/** Metadata-only source list anchored to the floating sharing toolbar. */
final class ShareSourceMenu extends ContextMenu implements AutoCloseable {
    private final Supplier<CompletableFuture<List<ScreenVideoInput.Choice>>> catalog;
    private final Supplier<ScreenVideoInput.Choice> current;
    private final Consumer<ScreenVideoInput.Choice> select;
    private long generation;
    private boolean closed;

    ShareSourceMenu(Supplier<CompletableFuture<List<ScreenVideoInput.Choice>>> catalog,
            Supplier<ScreenVideoInput.Choice> current, Consumer<ScreenVideoInput.Choice> select) {
        this.catalog = catalog; this.current = current; this.select = select;
        getStyleClass().addAll("share-menu", "share-source-menu");
        setId("share-source-menu"); setMaxHeight(440); setMaxWidth(480);
        setOnHidden(e -> generation++);
    }

    void toggle(Node anchor) {
        if (closed) return;
        if (isShowing()) { hide(); return; }
        getItems().setAll(message("Đang tải danh sách cửa sổ…"));
        show(anchor, Side.BOTTOM, 0, 8);
        refresh();
    }

    private void refresh() {
        long request = ++generation;
        getItems().setAll(message("Đang tải danh sách cửa sổ…"));
        CompletableFuture<List<ScreenVideoInput.Choice>> loading;
        try { loading = catalog.get(); }
        catch (RuntimeException failure) { loading = CompletableFuture.failedFuture(failure); }
        loading.whenComplete((sources, failure) -> Platform.runLater(() -> {
            if (closed || !isShowing() || request != generation) return;
            getItems().clear();
            if (failure != null) getItems().add(message(CameraErrors.screenMessage(failure)));
            else {
                var group = new ToggleGroup();
                addSources("Cửa sổ ứng dụng", sources, true, group);
                getItems().add(new SeparatorMenuItem());
                addSources("Toàn màn hình", sources, false, group);
            }
            // Refresh in place instead of dismissing the menu.
            var refreshButton = ShareUi.button("undo", "Làm mới danh sách", this::refresh);
            refreshButton.setMaxWidth(Double.MAX_VALUE); refreshButton.setId("share-source-refresh");
            var refreshItem = new CustomMenuItem(refreshButton, false);
            getItems().addAll(new SeparatorMenuItem(), refreshItem);
        }));
    }

    private void addSources(String heading, List<ScreenVideoInput.Choice> sources, boolean window, ToggleGroup group) {
        getItems().add(message(heading));
        var choices = sources.stream().filter(s -> s.window() == window).toList();
        if (choices.isEmpty()) { getItems().add(message(window ? "Không có cửa sổ ứng dụng." : "Không tìm thấy màn hình.")); return; }
        for (var choice : choices) {
            var label = new Label(choice.title()); label.setMaxWidth(350);
            label.setTextOverrun(OverrunStyle.ELLIPSIS); label.setTooltip(new Tooltip(choice.title()));
            var item = new RadioMenuItem("", ShareUi.row(ShareUi.icon(window ? "window" : "screen"), label));
            item.setId("share-source-" + (window ? "window-" : "screen-") + choice.id());
            item.setUserData(choice); item.setToggleGroup(group);
            item.setSelected(sameSource(choice, current.get()));
            item.setOnAction(e -> { hide(); if (!sameSource(choice, current.get())) select.accept(choice); });
            getItems().add(item);
        }
    }

    private static MenuItem message(String text) {
        var label = new Label(text); label.setMaxWidth(400); label.setWrapText(true);
        var item = new CustomMenuItem(label, false); item.setDisable(true); return item;
    }
    static boolean sameSource(ScreenVideoInput.Choice a, ScreenVideoInput.Choice b) {
        return a != null && b != null && a.id() == b.id() && a.window() == b.window();
    }
    @Override public void close() { closed = true; generation++; hide(); }
}
