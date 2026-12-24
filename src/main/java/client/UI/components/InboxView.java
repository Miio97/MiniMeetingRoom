package client.UI.components;

import client.UI.SceneManager;
import client.UI.screens.Workspace;
import client.meeting.MeetingSession;
import com.google.gson.JsonObject;
import javafx.application.Platform;
import javafx.beans.binding.Bindings;
import javafx.beans.value.ChangeListener;
import javafx.scene.control.*;
import javafx.scene.layout.*;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;

public final class InboxView {
    private InboxView() {}

    public static Button bell(SceneManager manager) {
        var session = manager.sfuSession();
        Button button = Ui.button("", "secondary", () -> open(manager, false));
        button.setGraphic(Icons.icon("bell", 19));
        button.setAccessibleText("Thông báo");
        button.setTooltip(new Tooltip("Thông báo"));
        button.textProperty().bind(Bindings.createStringBinding(() -> {
            var data = session.inboxProperty().get();
            int count = data.has("unread") ? data.get("unread").getAsInt() : 0;
            return count > 0 ? String.valueOf(count) : "";
        }, session.inboxProperty()));
        return button;
    }

    public static Button dropdown(SceneManager manager, StackPane host) {
        return dropdown(manager, host, open -> {});
    }

    public static Button dropdown(SceneManager manager, StackPane host, java.util.function.Consumer<Boolean> visibility) {
        var button = bell(manager);
        button.getStyleClass().add("inbox-bell");
        button.setOnAction(e -> {
            visibility.accept(true);
            showInbox(manager, host, button, false, () -> visibility.accept(false));
        });
        return button;
    }

    private static void showInbox(SceneManager manager, StackPane host, javafx.scene.Node source,
                                  boolean manage, Runnable onHidden) {
        var read = Ui.button("Đánh dấu đã đọc tất cả", "text-button",
                () -> update(manager, manager.sfuSession(), 0, false));
        var title = Ui.label(manage ? "Quản lý thông báo" : "Thông báo", "subtitle");
        var card = Ui.column(12, Ui.row(8, title, Ui.spacer(), read));
        card.getStyleClass().addAll("sheet", "inbox");
        card.setMaxWidth(manage ? 620 : 420);
        card.setPrefWidth(manage ? 620 : 420);
        card.setMaxHeight(Region.USE_PREF_SIZE);
        var dismiss = host instanceof Workspace workspace
                ? workspace.overlay(card, source, !manage, onHidden)
                : GlassOverlay.show(host, card, source, null, onHidden);
        populate(manager, manage, card, dismiss);
        read.requestFocus();
    }

    public static void open(SceneManager manager, boolean manage) {
        var scene = manager.stage().getScene();
        if (scene != null && manager.currentView() instanceof Workspace workspace) {
            var source = manage ? scene.getFocusOwner() : workspace.lookup(".inbox-bell");
            showInbox(manager, workspace, source == null ? workspace : source, manage, () -> {});
            return;
        }
        Dialog<Void> dialog = new Dialog<>();
        dialog.initOwner(manager.stage());
        dialog.setTitle(manage ? "Quản lý thông báo" : "Thông báo");
        Ui.style(dialog);
        var pane = dialog.getDialogPane();
        pane.getButtonTypes().add(ButtonType.CLOSE);
        var card = new VBox(12);
        pane.setContent(card);
        dialog.setOnHidden(e -> pane.setContent(null));
        populate(manager, manage, card, dialog::close);
        dialog.show();
    }

    private static void populate(SceneManager manager, boolean manage, VBox card, Runnable dismiss) {
        var session = manager.sfuSession();
        VBox list = Ui.column(10);
        ScrollPane scroll = Ui.scroll(list);
        VBox.setVgrow(scroll, Priority.ALWAYS);
        scroll.setMinSize(0, 70);
        scroll.setFitToWidth(true);
        scroll.setPrefViewportWidth(480);
        if (manage) scroll.setPrefViewportHeight(350);
        else scroll.prefViewportHeightProperty().bind(Bindings.createDoubleBinding(
                () -> Math.clamp(list.getChildren().size() * 94.0, 78, 310), list.getChildren()));
        HBox actions = Ui.row(8);
        if (manage) actions.getChildren().add(Ui.button("Xóa tất cả", "secondary", () -> {
            var confirm = new Alert(Alert.AlertType.CONFIRMATION, "Xóa toàn bộ thông báo?");
            confirm.initOwner(card.getScene().getWindow());
            Ui.style(confirm);
            if (confirm.showAndWait().orElse(ButtonType.CANCEL) == ButtonType.OK)
                update(manager, session, 0, true);
        }));
        if (manage) card.getChildren().add(actions);
        card.getChildren().add(scroll);
        ChangeListener<JsonObject> refresh = (o, old, data) -> {
            list.getChildren().clear();
            if (data.has("failed")) list.getChildren().add(Ui.button("Tải lại", "secondary", () -> session.syncInbox(0)));
            if (!data.has("items")) {
                if (!data.has("failed")) list.getChildren().add(Ui.label("Đang tải thông báo…", "muted"));
                return;
            }
            var items = data.getAsJsonArray("items");
            if (items.isEmpty() && !data.has("failed")) list.getChildren().add(Ui.label("Chưa có thông báo", "caption"));
            for (var element : items) {
                var item = element.getAsJsonObject();
                long id = item.get("id").getAsLong();
                String date = DateTimeFormatter.ofPattern("HH:mm dd/MM/yyyy").withZone(ZoneId.systemDefault())
                        .format(Instant.ofEpochMilli(item.get("created").getAsLong()));
                var detail = Ui.label(item.get("detail").getAsString(), item.get("read").getAsBoolean() ? "muted" : "strong");
                detail.setWrapText(true);
                var row = Ui.row(8, Ui.label(date, "caption"), Ui.spacer());
                detail.setMinWidth(0);
                detail.setMaxWidth(manage ? 534 : 346);
                if (item.has("invitationId")) row.getChildren().add(Ui.button("Xem trước", "primary", () -> {
                    update(manager, session, id, false);
                    dismiss.run();
                    manager.previewInvitation(item.get("joinCode").getAsString(), item.get("invitationId").getAsString());
                }));
                if (!item.get("read").getAsBoolean()) row.getChildren().add(Ui.button("Đã đọc", "secondary",
                        () -> update(manager, session, id, false)));
                if (manage) row.getChildren().add(Ui.button("Xóa", "secondary", () -> update(manager, session, id, true)));
                var entry = Ui.column(4, detail, row);
                entry.getStyleClass().add(item.get("read").getAsBoolean() ? "read-entry" : "unread-entry");
                list.getChildren().add(entry);
            }
            if (!items.isEmpty() && data.has("more") && data.get("more").getAsBoolean()) {
                long lastId = items.get(items.size() - 1).getAsJsonObject().get("id").getAsLong();
                list.getChildren().add(Ui.button("Xem thêm", "secondary", () -> session.syncInbox(lastId)));
            }
        };
        session.inboxProperty().addListener(refresh);
        refresh.changed(null, null, session.inboxProperty().get());
        card.sceneProperty().addListener((o, before, after) -> {
            if (after == null) session.inboxProperty().removeListener(refresh);
        });
        session.syncInbox(0);
    }

    private static void update(SceneManager manager, MeetingSession session, long id, boolean delete) {
        session.updateInbox(id, delete).whenComplete((ok, error) -> {
            if (error != null) Platform.runLater(() -> manager.notices().error(SceneManager.connectionError(error)));
        });
    }

    public static TextArea emailField() {
        var emails = new TextArea();
        emails.setPromptText("Mời qua email (tùy chọn) · Tối đa 100 email, cách bằng dấu phẩy hoặc xuống dòng");
        emails.setWrapText(true);
        emails.setPrefRowCount(2);
        return emails;
    }

    public static void compose(SceneManager manager) {
        var dialog = new Dialog<Void>();
        dialog.initOwner(manager.stage());
        dialog.setTitle("Mời thành viên");
        dialog.setHeaderText("Mời thành viên");
        Ui.style(dialog);
        var emails = emailField();
        dialog.getDialogPane().setContent(emails);
        var send = new ButtonType("Gửi lời mời", ButtonBar.ButtonData.OK_DONE);
        dialog.getDialogPane().getButtonTypes().addAll(ButtonType.CANCEL, send);
        dialog.setResultConverter(type -> {
            if (type == send && !emails.getText().isBlank()) invite(manager, emails.getText());
            return null;
        });
        dialog.show();
    }

    public static void invite(SceneManager manager, String emails) {
        String token = manager.sessionToken();
        manager.sfuSession().invite(emails).whenComplete((summary, error) -> Platform.runLater(() -> {
            if (!token.equals(manager.sessionToken())) return;
            if (error != null) manager.notices().error("Không gửi được lời mời. Kiểm tra danh sách email và thử lại.");
            else manager.notices().success("Lời mời", summary);
        }));
    }

    public static void incoming(SceneManager manager, String detail) {
        if (detail == null || manager.stage().getScene() == null) return;
        manager.notices().show("Thông báo", detail, () -> open(manager, false));
        systemNotice(manager, detail, () -> open(manager, false));
    }

    public static void systemNotice(SceneManager manager, String detail, Runnable action) {
        if ((manager.stage().isFocused() && !manager.stage().isIconified()) || !java.awt.SystemTray.isSupported()) return;
        java.awt.EventQueue.invokeLater(() -> {
            try {
                var tray = java.awt.SystemTray.getSystemTray();
                var image = new java.awt.image.BufferedImage(32, 32, java.awt.image.BufferedImage.TYPE_INT_ARGB);
                var g = image.createGraphics();
                g.setColor(new java.awt.Color(22, 115, 91));
                g.fillOval(0, 0, 32, 32);
                g.setColor(java.awt.Color.WHITE);
                g.drawString("M", 11, 21);
                g.dispose();
                var icon = new java.awt.TrayIcon(image, "Mini Meeting Room");
                icon.setImageAutoSize(true);
                icon.addActionListener(e -> javafx.application.Platform.runLater(() -> {
                    manager.stage().setIconified(false);
                    manager.stage().toFront();
                    action.run();
                }));
                tray.add(icon);
                icon.displayMessage("Mini Meeting Room", detail, java.awt.TrayIcon.MessageType.INFO);
                java.util.concurrent.CompletableFuture.delayedExecutor(10, java.util.concurrent.TimeUnit.SECONDS)
                        .execute(() -> java.awt.EventQueue.invokeLater(() -> tray.remove(icon)));
            } catch (java.awt.AWTException | UnsupportedOperationException unavailable) {
                // The bell and in-app notice remain available without a notification area.
            }
        });
    }
}
