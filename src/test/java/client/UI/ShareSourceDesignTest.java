package client.UI;

import client.UI.dialogs.ScreenSourceDialog;
import client.media.*;
import javafx.application.Platform;
import javafx.scene.control.*;
import org.junit.jupiter.api.*;
import java.util.List;
import java.util.concurrent.*;
import static org.junit.jupiter.api.Assertions.*;

class ShareSourceDesignTest {
    @BeforeAll static void toolkit() throws Exception { support.FxTestSupport.start(); }
    private static void fx(Runnable action) throws Exception { var task=new FutureTask<>(action,null); Platform.runLater(task); task.get(15,TimeUnit.SECONDS); }
    @Test void pickerSeparatesMonitorsAndWindowsAndRequiresExplicitSelection() throws Exception {
        var dialog=new ScreenSourceDialog[1];
        var controller=new ScreenCallController((type,body,id)->CompletableFuture.failedFuture(new AssertionError("No signaling")),
                ()->null,()->"self",()->List.of(new ScreenVideoInput.Choice("Màn hình 1 (1920 × 1080)",0,false),new ScreenVideoInput.Choice("Ứng dụng kiểm thử",123,true)));
        try {
            fx(()->{ dialog[0]=new ScreenSourceDialog(null,controller,"self"); dialog[0].show(); });
            Thread.sleep(150);
            fx(()->{
                var pane=dialog[0].getDialogPane();
                var choices=(ComboBox<?>)pane.lookup("#screen-source-choice");
                assertEquals(1,choices.getItems().size()); assertFalse(((ScreenVideoInput.Choice)choices.getItems().getFirst()).window());
                assertNull(choices.getValue()); assertTrue(pane.lookup("#screen-source-confirm").isDisabled());
                pane.applyCss(); pane.layout(); support.FxTestSupport.snapshot(pane,"target/share-source-dialog.png");
                ((ToggleButton)pane.lookup("#screen-mode-windows")).fire();
                assertEquals(1,choices.getItems().size()); assertTrue(((ScreenVideoInput.Choice)choices.getItems().getFirst()).window());
                assertNull(choices.getValue()); assertTrue(pane.lookup("#screen-source-confirm").isDisabled());
            });
        } finally { fx(()->{ if(dialog[0]!=null)dialog[0].close(); controller.close(); }); }
    }
}
