package client.UI;

import client.UI.components.*;
import client.meeting.MeetingSession;
import common.meeting.*;
import javafx.application.Platform;
import javafx.beans.property.SimpleObjectProperty;
import javafx.geometry.Insets;
import javafx.scene.Scene;
import javafx.scene.control.*;
import javafx.scene.image.Image;
import javafx.scene.layout.*;
import org.junit.jupiter.api.*;

import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;

import static org.junit.jupiter.api.Assertions.*;

class MeetingLayoutTest {
    @BeforeAll static void toolkit() throws Exception { support.FxTestSupport.start(); }
    private static void fx(Runnable action) throws Exception {
        var task = new FutureTask<>(action, null); Platform.runLater(task); task.get(15, TimeUnit.SECONDS);
    }

    private static final class Fixture implements AutoCloseable {
        final MeetingSession session = new MeetingSession("test", Instant.now().plusSeconds(60),
                listener -> { throw new java.io.IOException("No network in layout tests"); }, ignored -> null);
        final BorderPane root = new BorderPane();
        final TabPane tabs = new TabPane(new Tab("Thành viên", Ui.label("Thành viên trong phòng", "strong")),
                new Tab("Chat", new TextArea()), new Tab("Tệp", new VBox()));
        final MeetingSidePanel panel = new MeetingSidePanel(tabs);
        final ControlBar controls;
        final MeetingToolbar footer;
        final StackPane gallery = new StackPane();
        final HBox body;
        final WhiteboardPane board = new WhiteboardPane(session, () -> {});
        final List<VideoTile> tiles = new ArrayList<>();
        final int[] calls = new int[5];

        Fixture() {
            controls = new ControlBar(false, false, () -> calls[0]++, () -> calls[1]++, () -> {},
                    panel::toggle, () -> panel.toggle(0), () -> calls[2]++, () -> {});
            controls.compact();
            controls.addExtra("smile", "Cảm xúc", () -> calls[3]++).setId("meeting-reaction");
            controls.addExtra("hand", "Giơ tay", () -> calls[4]++).setId("meeting-hand");
            var openBoard = new IconButton("pen", "Bảng trắng"); openBoard.setId("meeting-whiteboard");
            openBoard.setOnAction(e -> workspace());
            var document = new IconButton("file", "Tài liệu");
            var error = Ui.label("", "error-text"); error.setManaged(false); error.setVisible(false);
            footer = new MeetingToolbar(controls, error, openBoard, document);
            panel.expandedProperty().addListener((o, a, b) -> controls.chat.active(b));
            tabs.setTabClosingPolicy(TabPane.TabClosingPolicy.UNAVAILABLE);
            root.getStyleClass().add("meeting-screen");
            var brand = new StackPane(IconButton.icon("camera")); brand.getStyleClass().add("meeting-brand");
            var header = Ui.row(12, brand, Ui.column(4, Ui.label("Design sync · Nhóm sản phẩm", "meeting-title"),
                    Ui.label("MMR-20481920  ·  Phòng đang mở", "caption")), new IconButton("copy", "Sao chép mã phòng"),
                    Ui.spacer(), Ui.label("4/10 người", "caption"), Ui.label("00:24:10", "meeting-time"), new NetworkSignalWidget());
            header.getStyleClass().add("meeting-top"); root.setTop(header);
            for (String name : List.of("Hiếu Học", "Trúc Ngọc", "Mỹ Toàn", "Văn Khoa")) {
                var participant = new ParticipantView(name, name, tiles.isEmpty() ? RoomRole.HOST : RoomRole.MEMBER,
                        new MediaState(false, false, false, false, false, false));
                tiles.add(new VideoTile(participant, tiles.isEmpty(), new SimpleObjectProperty<Image>()));
            }
            gallery.getChildren().add(new BalancedVideoGrid(tiles)); gallery.setPadding(new Insets(16));
            gallery.setMinSize(0, 0); HBox.setHgrow(gallery, Priority.ALWAYS);
            body = new HBox(gallery, panel); body.setMinSize(0, 0); root.setCenter(body); root.setBottom(footer);
            var scene = new Scene(root, 1440, 900);
            scene.getStylesheets().addAll(getClass().getResource("/styles/app.css").toExternalForm(),
                    getClass().getResource("/styles/meeting.css").toExternalForm());
            ThemeManager.setLight(true); ThemeManager.attach(root); layout(1440, 900);
        }
        void layout(int width, int height) { root.resize(width, height); root.applyCss(); root.layout(); }
        void workspace() {
            gallery.getChildren().clear();
            tiles.forEach(t -> { if (t.getParent() instanceof Pane p) p.getChildren().remove(t); t.setMinHeight(108); t.setPrefHeight(108); t.setMaxHeight(108); });
            var strip = new VBox(8); strip.getChildren().addAll(tiles);
            strip.setMinWidth(164); strip.setPrefWidth(164); strip.setMaxWidth(164);
            var row = new HBox(12, board, strip); HBox.setHgrow(board, Priority.ALWAYS);
            gallery.getChildren().add(row); footer.activity("Bảng trắng");
        }
        @Override public void close() { panel.close(); tiles.forEach(VideoTile::dispose); board.close(); session.close(); root.setBottom(null); }
    }

    @Test void floatingTileStaysInsideVideoAndAboveFooter() throws Exception {
        fx(() -> {
            try (var f = new Fixture()) {
                var main = f.tiles.getFirst();
                var small = f.tiles.get(1);
                f.gallery.getChildren().setAll(new FloatingVideoLayout(
                        new BalancedVideoGrid(List.of(main)), small));
                for (int width : List.of(1920, 850, 1440)) {
                    f.layout(width, 1000);
                    var video = main.localToScene(main.getLayoutBounds());
                    var pip = small.localToScene(small.getLayoutBounds());
                    var footer = main.lookup(".tile-footer");
                    assertTrue(pip.getWidth() > 0 && video.contains(pip));
                    assertTrue(pip.getMaxY() < footer.localToScene(footer.getLayoutBounds()).getMinY());
                    if (width == 1920) support.FxTestSupport.snapshot(f.root, "target/meeting-floating.png");
                }
            }
        });
    }

    @Test void enteringShowsGalleryOnlyAndChatButtonOpensAndClosesPanel() throws Exception {
        var ref = new Fixture[1];
        try {
            fx(() -> {
                var f = new Fixture(); ref[0] = f;
                assertFalse(f.panel.isExpanded()); assertFalse(f.panel.isManaged()); assertFalse(f.panel.isVisible());
                assertEquals(f.body.getWidth(), f.gallery.getWidth(), .5);
                assertTrue(f.gallery.getChildren().getFirst() instanceof BalancedVideoGrid);
                support.FxTestSupport.snapshot(f.root, "target/meeting-v2-gallery.png");
                assertTrue(f.controls.chat.localToScene(f.controls.chat.getBoundsInLocal()).getMinX() > f.root.getWidth() / 2);
                assertNull(f.root.lookup("#meeting-participants-toggle"));
                assertNull(f.controls.users.getParent());
                f.controls.chat.fire();
                assertTrue(f.panel.isExpanded()); assertEquals(0, f.tabs.getSelectionModel().getSelectedIndex());
                f.tabs.getSelectionModel().select(1);
            });
            Thread.sleep(300);
            fx(() -> {
                var f = ref[0]; f.layout(1440, 900);
                assertEquals(336, f.panel.getWidth(), .5);
                support.FxTestSupport.snapshot(f.root, "target/meeting-v2-chat.png");
                ((Button) f.root.lookup("#close-meeting-panel")).fire();
                assertFalse(f.panel.isExpanded());
            });
            Thread.sleep(300);
            fx(() -> {
                var f = ref[0]; f.layout(1440, 900);
                assertFalse(f.panel.isManaged()); assertFalse(f.panel.isVisible());
                assertEquals(f.body.getWidth(), f.gallery.getWidth(), .5);
                f.controls.chat.fire(); assertTrue(f.panel.isExpanded()); assertEquals(1, f.tabs.getSelectionModel().getSelectedIndex());
                f.tabs.getSelectionModel().select(0);
                f.controls.chat.fire(); assertFalse(f.panel.isExpanded());
                f.controls.chat.fire(); assertTrue(f.panel.isExpanded()); assertEquals(0, f.tabs.getSelectionModel().getSelectedIndex());
                f.controls.chat.fire(); assertFalse(f.panel.isExpanded());
            });
        } finally { fx(() -> { if (ref[0] != null) ref[0].close(); }); }
    }

    @Test void compactControlsKeepCallbacksAndFooterFitsNarrowWindows() throws Exception {
        fx(() -> {
            try (var f = new Fixture()) {
                f.controls.mic.fire(); f.controls.camera.fire();
                ((Button) f.root.lookup("#meeting-audio-devices")).fire();
                ((Button) f.root.lookup("#meeting-camera-devices")).fire();
                ((Button) f.root.lookup("#meeting-reaction")).fire();
                ((Button) f.root.lookup("#meeting-hand")).fire();
                assertArrayEquals(new int[] {1, 1, 2, 1, 1}, f.calls,
                        "Reaction and hand controls must invoke their meeting actions");
                ((Button) f.root.lookup("#toggle-meeting-toolbar")).fire();
                assertFalse(f.footer.isManaged()); assertTrue(f.footer.revealControl().isVisible());
                f.footer.revealControl().fire();
                assertTrue(f.footer.isManaged()); assertFalse(f.footer.revealControl().isVisible());
                for (int w : new int[] {1440, 1000, 720}) {
                    f.layout(w, 800);
                    for (var button : f.footer.lookupAll(".icon-button")) {
                        var bounds = button.localToScene(button.getBoundsInLocal());
                        assertTrue(bounds.getMinX() >= -.5, "Left-clipped control at " + w);
                        assertTrue(bounds.getMaxX() <= w + .5, "Right-clipped control at " + w);
                        assertTrue(bounds.getMaxY() <= 800.5, "Bottom-clipped control at " + w);
                    }
                }
                support.FxTestSupport.snapshot(f.root, "target/meeting-v2-narrow.png");
                f.layout(1440, 900); f.workspace(); f.layout(1440, 900);
                support.FxTestSupport.snapshot(f.root, "target/meeting-v2-whiteboard.png");
                ThemeManager.setLight(false); f.layout(1440, 900);
                support.FxTestSupport.snapshot(f.root, "target/meeting-v2-dark.png");
                ThemeManager.setLight(true);
            }
        });
    }
}
