package client.scan;

import client.UI.dialogs.ScreenScanDialog;
import com.google.zxing.BarcodeFormat;
import com.google.zxing.qrcode.QRCodeWriter;
import javafx.application.Platform;
import javafx.collections.ListChangeListener;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.TextArea;
import javafx.scene.image.ImageView;
import javafx.scene.image.WritableImage;
import javafx.scene.layout.StackPane;
import javafx.stage.Stage;
import javafx.stage.Window;
import org.junit.jupiter.api.Test;
import support.FxTestSupport;

import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import static org.junit.jupiter.api.Assertions.*;

class ScreenScanDialogTest {
    private static void fx(Runnable action) throws Exception {
        var task=new FutureTask<>(action,null);
        Platform.runLater(task);
        task.get(15,TimeUnit.SECONDS);
    }

    @Test void freezesBeforeModeAndClearsOnSourceChange() throws Exception {
        FxTestSupport.start();
        var valid=new AtomicBoolean(true);
        var result=new CompletableFuture<String>();
        var cleared=new CompletableFuture<Void>();
        var bits=new QRCodeWriter().encode("https://example.org/scan", BarcodeFormat.QR_CODE,400,400);
        var owner=new Stage[1];
        var photoRef=new ImageView[1];
        var textRef=new TextArea[1];
        try (var reader=new ScreenReader()) {
            fx(()->{
                var image=new WritableImage(400,400);
                for (int y=0;y<400;y++) for(int x=0;x<400;x++)
                    image.getPixelWriter().setArgb(x,y,bits.get(x,y)?0xff000000:0xffffffff);
                var parent=owner[0]=new Stage();
                parent.setOpacity(0);
                parent.setScene(new Scene(new StackPane(),1000,700));
                parent.show();
                var dialog=new ScreenScanDialog(parent,reader,()->image,valid::get,()->cleared.complete(null));
                ListChangeListener<Window> hide=change->{
                    while(change.next()) for (var window:change.getAddedSubList()) window.setOpacity(0);
                };
                Window.getWindows().addListener(hide);
                try { assertTrue(dialog.show()); }
                finally { Window.getWindows().removeListener(hide); }
                for(int y=0;y<400;y++) for(int x=0;x<400;x++) image.getPixelWriter().setArgb(x,y,0xffffffff);
                var root=Window.getWindows().stream().filter(w->w instanceof Stage s && s.getOwner()==parent)
                        .findFirst().orElseThrow().getScene().getRoot();
                root.applyCss();
                root.layout();
                var photo=photoRef[0]=(ImageView)root.lookup(".image-view");
                assertTrue(photo.getBoundsInParent().getWidth()>100);
                var text=textRef[0]=(TextArea)root.lookup(".text-area");
                assertEquals("",text.getText());
                text.textProperty().addListener((o,a,b)->{ if(!b.isEmpty()) result.complete(b); });
                root.lookupAll(".button").stream().filter(n->n instanceof Button b && b.getText().equals("Quét mã QR"))
                        .map(Button.class::cast).findFirst().orElseThrow().fire();
            });
            assertEquals("https://example.org/scan",result.get(10,TimeUnit.SECONDS));
            valid.set(false);
            cleared.get(5,TimeUnit.SECONDS);
            fx(()->{
                assertNull(photoRef[0].getImage());
                assertEquals("",textRef[0].getText());
            });
        } finally {
            fx(()->{ if(owner[0]!=null) owner[0].close(); });
        }
    }
}
