package client.UI.components;

import client.UI.SceneManager;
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

    public static void open(SceneManager manager, boolean manage) {
        var session = manager.sfuSession();
        Dialog<Void> dialog = new Dialog<>();
        dialog.initOwner(manager.stage());
        dialog.setTitle(manage ? "Quản lý thông báo" : "Thông báo");
        Ui.style(dialog);
        var pane = dialog.getDialogPane();
        pane.getButtonTypes().add(ButtonType.CLOSE);
        VBox list = Ui.column(10);
        ScrollPane scroll = new ScrollPane(list);
        scroll.setFitToWidth(true);
        scroll.setPrefViewportWidth(480);
        scroll.setPrefViewportHeight(360);
        HBox actions = Ui.row(8, Ui.button("Đọc tất cả", "secondary", () -> update(manager, session, 0, false)));
        if (manage) actions.getChildren().add(Ui.button("Xóa tất cả", "secondary", () -> {
            var confirm = new Alert(Alert.AlertType.CONFIRMATION, "Xóa toàn bộ thông báo?");
            confirm.initOwner(pane.getScene().getWindow());
            if (confirm.showAndWait().orElse(ButtonType.CANCEL) == ButtonType.OK)
                update(manager, session, 0, true);
        }));
        pane.setContent(Ui.column(12, actions, scroll));
        ChangeListener<JsonObject> refresh = (o, old, data) -> {
            list.getChildren().clear();
            if (data.has("failed")) list.getChildren().add(Ui.button("Tải lại", "secondary", () -> session.syncInbox(0)));
            if (!data.has("items")) return;
            var items = data.getAsJsonArray("items");
            if (items.isEmpty()) list.getChildren().add(Ui.label("Chưa có thông báo", "caption"));
            for (var element : items) {
                var item = element.getAsJsonObject();
                long id = item.get("id").getAsLong();
                String date = DateTimeFormatter.ofPattern("HH:mm dd/MM/yyyy").withZone(ZoneId.systemDefault())
                        .format(Instant.ofEpochMilli(item.get("created").getAsLong()));
                var detail = Ui.label(item.get("detail").getAsString(), item.get("read").getAsBoolean() ? "muted" : "strong");
                detail.setWrapText(true);
                detail.setMaxWidth(425);
                var row = Ui.row(8, Ui.label(date, "caption"), Ui.spacer());
                if (item.has("invitationId")) row.getChildren().add(Ui.button("Xem trước", "primary", () -> {
                    update(manager, session, id, false);
                    dialog.close();
                    manager.previewInvitation(item.get("joinCode").getAsString(), item.get("invitationId").getAsString());
                }));
                if (!item.get("read").getAsBoolean()) row.getChildren().add(Ui.button("Đã đọc", "secondary",
                        () -> update(manager, session, id, false)));
                if (manage) row.getChildren().add(Ui.button("Xóa", "secondary", () -> update(manager, session, id, true)));
                list.getChildren().addAll(detail, row, new Separator());
            }
            if (data.has("more")) list.getChildren().add(Ui.button("Xem thêm", "secondary",
                    () -> session.syncInbox(items.get(items.size() - 1).getAsJsonObject().get("id").getAsLong())));
        };
        session.inboxProperty().addListener(refresh);
        refresh.changed(null, null, session.inboxProperty().get());
        dialog.setOnHidden(e -> session.inboxProperty().removeListener(refresh));
        session.syncInbox(0);
        dialog.show();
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
        if (manager.stage().isFocused() || !java.awt.SystemTray.isSupported()) return;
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
