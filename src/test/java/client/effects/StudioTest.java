package client.effects;

import javafx.application.Platform;
import javafx.concurrent.Worker;
import javafx.scene.web.WebView;
import netscape.javascript.JSObject;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import support.FxTestSupport;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

@EnabledOnOs(OS.WINDOWS)
public class StudioTest {
    private JSObject window;
    private WebView view;
    private final CompletableFuture<String> saved = new CompletableFuture<>();

    public void request(String action, String value, int id) {
        Platform.runLater(() -> {
            window.call("respond", id, "", "");
            if ("save".equals(action)) saved.complete(value);
            if ("load".equals(action)) Platform.runLater(() -> {
                try {
                    view.getEngine().executeScript("document.querySelector('#gallery button:nth-child(2)').click();"
                            + "document.querySelector('#tabFilter').click();"
                            + "document.querySelector('#filterGallery button:nth-child(2)').click();"
                            + "const intensity = document.querySelector('#f-amount');"
                            + "intensity.value=72; intensity.dispatchEvent(new Event('input'));"
                            + "document.querySelector('#newScene').click();document.querySelector('#save').click()");
                } catch (Exception failure) {
                    saved.completeExceptionally(failure);
                }
            });
        });
    }

    @Test void localEditorLoadsAndSavesWithoutOpeningCamera() throws Exception {
        FxTestSupport.start();
        Platform.runLater(() -> {
            view = new WebView();
            var engine = view.getEngine();
            engine.getLoadWorker().stateProperty().addListener((obs, old, state) -> {
                if (state != Worker.State.SUCCEEDED) return;
                try {
                    assertEquals("", engine.getLocation());
                    assertEquals("function", engine.executeScript("typeof window.startStudio"));
                    assertEquals(1, engine.executeScript("document.styleSheets.length"));
                    window = (JSObject) engine.executeScript("window");
                    window.call("startStudio", this, false, true, true, common.meeting.EffectCatalog.defaults().toString());
                } catch (Throwable failure) {
                    saved.completeExceptionally(failure);
                }
            });
            engine.loadContent(client.UI.screens.ExploreScreen.editorHtml());
        });
        String json = saved.get(15, TimeUnit.SECONDS);
        assertTrue(json.contains("Victory"));
        assertTrue(json.contains("\"amount\":72"));
        assertTrue(json.contains("\"saturation\":-100"));
        assertTrue(json.contains("data:image/png;base64,"));
        assertTrue(json.contains("data:image/jpeg;base64,"));
        assertFalse(json.contains("stickersAllowed"));
    }
}
