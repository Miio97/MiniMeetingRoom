package client.UI.components;

import javafx.application.Platform;
import javafx.scene.Scene;
import javafx.scene.control.Dialog;
import javafx.scene.layout.StackPane;
import javafx.stage.Stage;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class AssistantLayoutTest {
    @Test void switchesAndColumns() throws Exception {
        support.FxTestSupport.start();
        var task = new FutureTask<Void>(() -> {
            var owner = new Stage();
            try {
                owner.setScene(new Scene(new StackPane(), 1100, 740));
                owner.show();
                for (boolean wide : new boolean[]{true, false}) {
                    var row = new Ui.SwitchRow("Nhắc khi chuyển phòng lúc đang chia sẻ", false);
                    var left = Ui.column(10, Ui.label("Thông báo", "settings-section-title"), row);
                    var right = Ui.column(10, new Ui.SwitchRow("Tắt camera khi không thấy mặt", true));
                    var dialog = new Dialog<Void>();
                    dialog.initOwner(owner);
                    Ui.meetingOptions(dialog, "Trợ lý thông minh", "assistant",
                            MeetingAssistant.columns(left, right, wide), wide ? 890 : 400);
                    dialog.show();
                    assertEquals(wide, right.getLayoutX() > left.getLayoutX());
                    assertEquals(44, row.toggle.getWidth(), 1);
                    assertFalse(row.toggle.isSelected());
                    row.toggle.fire();
                    assertTrue(row.toggle.isSelected());
                    support.FxTestSupport.snapshot(dialog.getDialogPane(), "target/assistant-" + wide + ".png");
                    dialog.close();
                }
            } finally { owner.close(); }
            return null;
        });
        Platform.runLater(task);
        task.get(12, TimeUnit.SECONDS);
    }
}
