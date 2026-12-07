package client.UI.components;

import client.media.ScreenVideoInput.Choice;
import javafx.application.Platform;
import javafx.scene.Scene;
import javafx.scene.control.*;
import javafx.stage.Stage;
import org.junit.jupiter.api.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import static org.junit.jupiter.api.Assertions.*;

class ShareSourceMenuTest {
    @BeforeAll static void toolkit() throws Exception { support.FxTestSupport.start(); }
    private static void fx(Runnable action) throws Exception {
        var task=new FutureTask<>(action,null); Platform.runLater(task); task.get(10,TimeUnit.SECONDS);
    }

    @Test void listsWindowsBelowToolbarMarksCurrentAndSelectsWithoutOpeningMeeting() throws Exception {
        var window=new Stage[1]; var menu=new ShareSourceMenu[1]; var anchor=new Button[1];
        var current=new AtomicReference<>(new Choice("Tên cũ",12,true));
        var selected=new AtomicReference<Choice>(); var loads=new AtomicInteger();
        try {
            fx(() -> {
                window[0]=new Stage(); anchor[0]=ShareUi.button("screen","Đổi nguồn ▾",() -> {});
                var root=ShareUi.row(anchor[0]); var scene=new Scene(root); ShareUi.style(scene);
                window[0].setScene(scene); window[0].setX(180);window[0].setY(120);window[0].show();
                menu[0]=new ShareSourceMenu(() -> {loads.incrementAndGet();return CompletableFuture.completedFuture(List.of(
                        new Choice("Màn hình 1",0,false),new Choice("Trình soạn thảo",12,true),new Choice("Cửa sổ trình duyệt",24,true)));},current::get,selected::set);
                menu[0].toggle(anchor[0]);
            });
            fx(() -> {
                var sources=menu[0].getItems().stream().filter(RadioMenuItem.class::isInstance).map(RadioMenuItem.class::cast).toList();
                assertEquals(3,sources.size()); assertTrue(((Choice)sources.getFirst().getUserData()).window());
                assertTrue(sources.getFirst().isSelected(),"Selection follows source ID even when its title changes");
                assertTrue(menu[0].isShowing()); assertEquals(window[0],menu[0].getOwnerWindow());
                assertTrue(menu[0].getY() >= anchor[0].localToScreen(anchor[0].getBoundsInLocal()).getMaxY());
                assertNull(selected.get(),"Listing alone must not change the capture");
                var root=menu[0].getScene().getRoot();root.applyCss();root.layout();
                support.FxTestSupport.snapshot(root,"target/share-source-dropdown.png");
                sources.getFirst().fire();assertNull(selected.get(),"Choosing current source is a no-op");
                menu[0].toggle(anchor[0]);
            });
            fx(() -> {
                var choice=menu[0].getItems().stream().filter(i -> i.getUserData() instanceof Choice c && c.id()==24).findFirst().orElseThrow();
                choice.fire(); assertEquals(24,selected.get().id());assertFalse(menu[0].isShowing());assertEquals(2,loads.get());
            });
        } finally {fx(() -> {if(menu[0]!=null)menu[0].close();if(window[0]!=null)window[0].close();});}
    }

    @Test void refreshesWindowListInPlaceAndIgnoresResultsAfterDismissal() throws Exception {
        var window=new Stage[1];var menu=new ShareSourceMenu[1];var button=new Button[1];
        var request=new AtomicReference<>(CompletableFuture.completedFuture(List.of(new Choice("Cửa sổ A",1,true))));
        try {
            fx(() -> {
                window[0]=new Stage();button[0]=new Button("Đổi nguồn");window[0].setScene(new Scene(button[0]));window[0].show();
                menu[0]=new ShareSourceMenu(request::get,() -> null,c -> fail("Unexpected selection"));menu[0].toggle(button[0]);
            });
            fx(() -> {
                request.set(CompletableFuture.completedFuture(List.of(new Choice("Cửa sổ B",2,true))));
                ((Button)menu[0].getScene().lookup("#share-source-refresh")).fire();
            });
            fx(() -> {
                assertTrue(menu[0].isShowing());
                assertTrue(menu[0].getItems().stream().anyMatch(i -> i.getUserData() instanceof Choice c && c.id()==2));
                menu[0].hide();request.set(new CompletableFuture<>());menu[0].toggle(button[0]);menu[0].hide();
                request.get().complete(List.of(new Choice("Late result",3,true)));
            });
            fx(() -> assertFalse(menu[0].isShowing()));
        } finally {fx(() -> {if(menu[0]!=null)menu[0].close();if(window[0]!=null)window[0].close();});}
    }
}
