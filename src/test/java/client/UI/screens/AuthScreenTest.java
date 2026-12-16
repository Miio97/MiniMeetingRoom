package client.UI.screens;

import client.UI.SceneManager;
import client.UI.ThemeManager;
import client.auth.AuthClient;
import client.auth.DeviceSessionStore;
import client.filetransfer.FileTransferClient;
import client.meeting.MeetingSession;
import javafx.application.Platform;
import javafx.scene.control.Button;
import javafx.scene.control.PasswordField;
import javafx.scene.control.TextField;
import javafx.stage.Stage;
import org.junit.jupiter.api.Test;
import support.FxTestSupport;

import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

class AuthScreenTest {
    @Test void revealingThenSwitchingFormsClearsBothPasswordFields() throws Exception {
        FxTestSupport.start();
        var check = new FutureTask<Void>(() -> {
            boolean light = ThemeManager.isLight();
            var manager = new SceneManager(new Stage(), new AuthClient(), new FileTransferClient(),
                    MeetingSession::new, DeviceSessionStore.noop());
            try {
                manager.auth();
                var root = manager.stage().getScene().getRoot();
                root.applyCss();
                root.layout();
                var password = (PasswordField) root.lookup("#auth-password");
                var plain = (TextField) root.lookup("#auth-password-visible");
                password.setText("temporary");
                ((Button) root.lookup("#auth-password-eye")).fire();
                assertTrue(plain.isVisible());
                assertFalse(password.isVisible());
                assertEquals(password.getText(), plain.getText());
                ((Button) root.lookup("#auth-switch")).fire();
                assertTrue(password.getText().isEmpty());
                assertTrue(plain.getText().isEmpty());
                assertNotNull(root.lookup("#auth-confirm-password"));
                ((Button) root.lookup("#auth-switch")).fire();
                assertTrue(root.lookup("#auth-password").isVisible());
                ((Button) root.lookup("#auth-forgot-password")).fire();
                assertNotNull(root.lookup("#auth-email"));
                assertNull(root.lookup("#auth-password"));
            } finally {
                manager.shutdown();
                ThemeManager.setLight(light);
            }
            return null;
        });
        Platform.runLater(check);
        check.get(12, TimeUnit.SECONDS);
    }
}
