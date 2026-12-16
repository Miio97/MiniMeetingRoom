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

    private final CompletableFuture<String> refreshed = new CompletableFuture<>();
    private int applied;
    private final CompletableFuture<Double> previewWidth = new CompletableFuture<>();
    private final CompletableFuture<Double> resizedWidth = new CompletableFuture<>();
    public void positionPreview(double x, double y, double width, double height) {
        if (width <= 0 || height <= 0) return;
        if (!previewWidth.complete(width) && width < previewWidth.join() - 50)
            resizedWidth.complete(width);
    }

    public void request(String action, String value, int id) {
        Platform.runLater(() -> {
            window.call("respond", id, "", "");
            if ("save".equals(action)) saved.complete(value);
            if ("apply".equals(action)) {
                if (++applied == 1) Platform.runLater(() -> {
                    try {
                        view.getEngine().executeScript(
                                "intensity.value=47; intensity.dispatchEvent(new Event('input'));"
                                + "intensity.value=53; intensity.dispatchEvent(new Event('input'));");
                    } catch (Throwable failure) {
                        refreshed.completeExceptionally(failure);
                    }
                });
                else refreshed.complete(value);
            }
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
            var stage = new javafx.stage.Stage();
            stage.setOpacity(0);
            stage.setScene(new javafx.scene.Scene(new javafx.scene.layout.StackPane(view), 1200, 720));
            stage.show();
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
        assertEquals(0, applied);
        var palette = CompletableFuture.supplyAsync(() -> view.getEngine().executeScript("""
                (() => {
                    const body = document.body;
                    const original = body.className;
                    if (!body.classList.contains('explore')) return 'missing explore mode';
                    const sample = () => [
                        getComputedStyle(body).backgroundColor,
                        getComputedStyle(document.querySelector('section')).backgroundColor,
                        getComputedStyle(document.querySelector('#gallery button[aria-pressed=false]')).color
                    ].join('/');
                    try {
                        const colors = [];
                        for (const mode of ['desktop', '', 'desktop dark', 'dark']) {
                            body.className = 'explore ' + mode;
                            colors.push(sample());
                        }
                        return colors.join('|');
                    } finally { body.className = original; }
                })()
                """), Platform::runLater);
        String light = "rgba(0, 0, 0, 0)/rgba(255, 255, 255, 0.74)/rgb(24, 46, 41)";
        String dark = "rgba(0, 0, 0, 0)/rgba(27, 52, 45, 0.8)/rgb(240, 250, 246)";
        assertEquals(String.join("|", light, light, dark, dark), palette.get(5, TimeUnit.SECONDS));
        // Simulate a user starting the private preview through the mock camera bridge.
        Platform.runLater(() -> view.getEngine().executeScript("document.querySelector('#apply').click()"));
        assertTrue(refreshed.get(10, TimeUnit.SECONDS).contains("\"amount\":53"));
        assertEquals(2, applied);
        var width = previewWidth.get(5, TimeUnit.SECONDS);
        assertTrue(width > 300, "preview width " + width);
        Platform.runLater(() -> view.getScene().getWindow().setWidth(880));
        assertTrue(resizedWidth.get(5, TimeUnit.SECONDS) < width);
    }

    @org.junit.jupiter.api.AfterEach void closePreview() {
        Platform.runLater(() -> {
            if (view == null || view.getScene() == null) return;
            view.getScene().getWindow().hide();
            view.getEngine().load(null);
        });
    }
}
