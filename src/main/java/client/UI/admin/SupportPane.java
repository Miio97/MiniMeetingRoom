package client.UI.admin;

import static client.UI.admin.Glass.*;

import client.UI.SceneManager;

import com.google.gson.JsonObject;

import javafx.application.Platform;
import javafx.scene.control.*;
import javafx.scene.layout.VBox;

public final class SupportPane extends VBox {
    private final SceneManager manager;
    private final VBox information = new VBox(12);
    private final javafx.beans.InvalidationListener profileChanged = ignored -> updateInformation();
    private final VBox history = new VBox(10);
    private final Label status = new Label();
    private String attachment = "";

    private void updateInformation() {
        var content = information.getChildren();
        content.clear();
        var profile = manager.appProfile().get();
        if (!str(profile, "faq").isBlank()) content.add(wrap(str(profile, "faq"), "normal"));
        if (ApplicationProfile.available(profile) && !ApplicationProfile.canVerify()) {
            content.add(wrap("Đã có phiên bản " + str(profile, "version")
                    + ". Bản cài hiện tại thiếu khóa xác minh. Hãy nhận bộ cài từ quản trị viên.", "normal"));
        } else if (ApplicationProfile.available(profile)) {
            var download =
                    button("Tải bản cập nhật " + str(profile, "version"), "secondary", () -> {});
            download.setOnAction(
                    e -> {
                        if (manager.sfuSession().snapshot() != null) {
                            status.setText("Hãy kết thúc cuộc họp trước khi cập nhật.");
                            return;
                        }
                        download.setDisable(true);
                        status.setText("Đang tải và xác minh chữ ký…");
                        java.util.concurrent.CompletableFuture.supplyAsync(
                                        () -> {
                                            try {
                                                return "Đã xác minh. Mở bộ cài sau khi đóng ứng"
                                                           + " dụng tại "
                                                        + ApplicationProfile.download(profile);
                                            } catch (IllegalStateException err) {
                                                return err.getMessage();
                                            } catch (Exception err) {
                                                return "Không tải được bản cập nhật hoặc chữ ký"
                                                           + " không hợp lệ.";
                                            }
                                        })
                                .thenAccept(
                                        msg ->
                                                Platform.runLater(
                                                        () -> {
                                                            status.setText(msg);
                                                            download.setDisable(false);
                                                        }));
                    });
            content.addAll(wrap(str(profile, "notes"), "normal"), download);
        }
        information.setManaged(!content.isEmpty());
        information.setVisible(!content.isEmpty());
    }

    public SupportPane(SceneManager manager) {
        super(12);
        this.manager = manager;
        manager.appProfile().addListener(new javafx.beans.WeakInvalidationListener(profileChanged));
        updateInformation();
        var kinds = new ComboBox<String>();
        kinds.getItems().addAll("Báo lỗi", "Đề xuất", "Trợ giúp");
        kinds.getSelectionModel().selectFirst();
        var text = new TextArea();
        text.setPrefRowCount(4);
        text.setWrapText(true);
        text.setPromptText("Nội dung phản hồi · tối đa 1.500 ký tự");
        var attach = button("Ảnh ≤ 60 KB", "secondary", () -> {});
        attach.setOnAction(
                e -> {
                    if (!attachment.isEmpty()) {
                        attachment = "";
                        attach.setText("Ảnh ≤ 60 KB");
                        return;
                    }
                    try {
                        var value = AdminEditor.choose(this, 60000);
                        if (value != null) {
                            attachment = value;
                            attach.setText("Gỡ ảnh");
                        }
                    } catch (Exception invalid) {
                        status.setText(invalid.getMessage());
                    }
                });
        var send = button("Gửi phản hồi", "primary", () -> {});
        send.setOnAction(
                e -> {
                    if (text.getText().isBlank() || text.getLength() > 1500) {
                        status.setText("Vui lòng nhập từ 1 đến 1.500 ký tự.");
                        return;
                    }
                    var b = new JsonObject();
                    b.addProperty(
                            "kind",
                            java.util.List.of("BUG", "IDEA", "HELP")
                                    .get(kinds.getSelectionModel().getSelectedIndex()));
                    b.addProperty("detail", text.getText());
                    b.addProperty("image", attachment);
                    send.setDisable(true);
                    manager.sfuSession()
                            .applicationRequest("FEEDBACK_NEW", b)
                            .whenComplete(
                                    (r, err) ->
                                            Platform.runLater(
                                                    () -> {
                                                        send.setDisable(false);
                                                        if (err != null) {
                                                            status.setText(
                                                                    "Gửi thất bại. Kiểm tra ảnh và"
                                                                        + " kết nối.");
                                                            return;
                                                        }
                                                        text.clear();
                                                        attachment = "";
                                                        attach.setText("Ảnh ≤ 60 KB");
                                                        status.setText("Đã gửi phản hồi.");
                                                        load(0);
                                                    }));
                });
        status.setWrapText(true);
        getChildren()
                .addAll(
                        information,
                        text,
                        row(kinds, attach, send),
                        status,
                        label("Phản hồi của bạn", "subtitle"),
                        history);
        load(0);
    }

    private void load(long cursor) {
        var b = new JsonObject();
        if (cursor > 0) b.addProperty("before", cursor);
        manager.sfuSession()
                .applicationRequest("MY_FEEDBACK", b)
                .whenComplete(
                        (r, err) ->
                                Platform.runLater(
                                        () -> {
                                            if (err != null) {
                                                status.setText("Không tải được phản hồi.");
                                                return;
                                            }
                                            if (cursor == 0) history.getChildren().clear();
                                            var items = r.getAsJsonArray("items");
                                            for (var e : items) {
                                                var i = e.getAsJsonObject();
                                                history.getChildren()
                                                        .addAll(
                                                                label(
                                                                        str(i, "date")
                                                                                + " · "
                                                                                + AdminEditor.state(
                                                                                        str(
                                                                                                i,
                                                                                                "state")),
                                                                        "strong"),
                                                                wrap(str(i, "detail"), "normal"));
                                                if (!str(i, "reply").isEmpty())
                                                    history.getChildren()
                                                            .add(
                                                                    wrap(
                                                                            "Quản trị viên · "
                                                                                    + str(
                                                                                            i,
                                                                                            "reply"),
                                                                            "normal"));
                                            }
                                            if (yes(r, "more")) {
                                                var more =
                                                        button("Xem thêm", "secondary", () -> {});
                                                more.setOnAction(
                                                        e -> {
                                                            history.getChildren().remove(more);
                                                            load(
                                                                    items.get(items.size() - 1)
                                                                            .getAsJsonObject()
                                                                            .get("id")
                                                                            .getAsLong());
                                                        });
                                                history.getChildren().add(more);
                                            }
                                        }));
    }
}
