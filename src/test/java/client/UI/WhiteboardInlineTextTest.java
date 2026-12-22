package client.UI;

import client.UI.components.WhiteboardPane;
import client.meeting.MeetingSession;
import com.google.gson.JsonParser;
import javafx.application.Platform;
import javafx.scene.Cursor;
import javafx.scene.Scene;
import javafx.scene.canvas.Canvas;
import javafx.scene.control.*;
import javafx.scene.input.*;
import javafx.scene.layout.*;
import org.junit.jupiter.api.*;

import java.time.Instant;
import java.util.List;
import java.util.concurrent.*;

import static org.junit.jupiter.api.Assertions.*;

class WhiteboardInlineTextTest {
    @BeforeAll static void toolkit() throws Exception { support.FxTestSupport.start(); }

    private static void fx(Runnable action) throws Exception {
        var task = new FutureTask<>(action, null);
        Platform.runLater(task);
        task.get(15, TimeUnit.SECONDS);
    }

    private static final class Fixture implements AutoCloseable {
        final MeetingSession session = new MeetingSession("test", Instant.now().plusSeconds(60),
                listener -> { throw new java.io.IOException("No network in UI tests"); }, ignored -> null);
        final WhiteboardPane board = new WhiteboardPane(session, () -> {});
        final StackPane root = new StackPane(board);
        final Canvas canvas;

        Fixture() {
            var scene = new Scene(root, 1000, 620);
            scene.getStylesheets().add(WhiteboardInlineTextTest.class.getResource("/styles/app.css").toExternalForm());
            root.resize(1000, 620); root.applyCss(); root.layout();
            canvas = (Canvas) ((Pane) board.getCenter()).getChildren().getFirst();
        }

        void tool(String label) {
            board.lookupAll(".toggle-button").stream()
                    .filter(ToggleButton.class::isInstance).map(ToggleButton.class::cast)
                    .filter(b -> label.equals(b.getText())).findFirst().orElseThrow().fire();
        }

        void click(double nx, double ny) {
            double x = nx * canvas.getWidth();
            double y = ny * canvas.getHeight();
            canvas.fireEvent(new MouseEvent(canvas, canvas, MouseEvent.MOUSE_PRESSED,
                    x, y, x, y, MouseButton.PRIMARY, 1, false, false, false, false,
                    true, false, false, false, false, true,
                    new PickResult(canvas, new javafx.geometry.Point3D(x, y, 0), 0)));
        }

        TextArea editor() { return (TextArea) board.lookup("#whiteboard-text-editor"); }

        @Override public void close() { board.close(); session.close(); }
    }

    @Test void textToolCreatesInlineMultilineEditorAndCommitsWithoutADialog() throws Exception {
        fx(() -> {
            try (var f = new Fixture()) {
                f.tool("Chữ");
                assertEquals(Cursor.TEXT, f.canvas.getCursor());
                f.click(.2, .2);
                var editor = f.editor();
                assertNotNull(editor);
                assertSame(f.board.getCenter(), editor.getParent());
                editor.setText("Ghi chú trực tiếp\nDòng thứ hai");
                f.root.applyCss(); f.root.layout();
                support.FxTestSupport.snapshot(f.root, "target/whiteboard-inline-text.png");
                editor.fireEvent(new KeyEvent(KeyEvent.KEY_PRESSED, "", "", KeyCode.ENTER, false, true, false, false));
                assertNull(f.editor());
                assertEquals(1, f.session.interaction().strokes().size());
                var text = f.session.interaction().strokes().getFirst();
                assertEquals("TEXT", text.kind);
                assertEquals(24, text.width);
                assertEquals("#000000", text.color);
                assertEquals("Ghi chú trực tiếp\nDòng thứ hai", text.text);
                assertEquals(1, text.points.size());
                f.tool("Bút");
                assertEquals(Cursor.DEFAULT, f.canvas.getCursor());
            }
        });
    }

    @Test void existingTextEditsInPlaceAndEscapePreservesOriginal() throws Exception {
        fx(() -> {
            try (var f = new Fixture()) {
                f.session.interaction().append("note", null, "#1F2430", 36, false,
                        "TEXT", false, "Nội dung cũ", "board", List.of(new double[] {.35, .4}));
                f.tool("Chữ"); f.click(.21, .29);
                assertNotNull(f.editor());
                assertEquals("Nội dung cũ", f.editor().getText());
                f.editor().setText("Không lưu thay đổi này");
                f.editor().fireEvent(new KeyEvent(KeyEvent.KEY_PRESSED, "", "", KeyCode.ESCAPE, false, false, false, false));
                assertNull(f.editor());
                assertEquals("Nội dung cũ", f.session.interaction().strokes().getFirst().text);
                assertEquals(1, f.session.interaction().strokes().size());
            }
        });
    }

    @Test void clickingElsewhereCommitsOnceAndStartsANewTextBox() throws Exception {
        fx(() -> {
            try (var f = new Fixture()) {
                f.tool("Chữ"); f.click(.2, .2);
                var firstEditor = f.editor();
                firstEditor.setText("Lưu khi bấm ra ngoài");
                f.click(.7, .7);
                assertEquals(1, f.session.interaction().strokes().size());
                assertEquals("Lưu khi bấm ra ngoài", f.session.interaction().strokes().getFirst().text);
                assertNotSame(firstEditor, f.editor());
                assertEquals("", f.editor().getText());
                f.editor().fireEvent(new KeyEvent(KeyEvent.KEY_PRESSED, "", "", KeyCode.ESCAPE, false, false, false, false));
                assertNull(f.editor());
                assertEquals(1, f.session.interaction().strokes().size());
            }
        });
    }

    @Test void clickingAnotherToolSavesDraftAndEditorStaysInsideBoardAtEdge() throws Exception {
        fx(() -> {
            try (var f = new Fixture()) {
                f.tool("Chữ"); f.click(.99, .99);
                var editor = f.editor();
                editor.setText("Ghi chú ở góc bảng");
                assertTrue(editor.getLayoutX() >= 0);
                assertTrue(editor.getLayoutY() >= 0);
                assertTrue(editor.getBoundsInParent().getMaxX() <= f.canvas.getWidth() + .5);
                assertTrue(editor.getBoundsInParent().getMaxY() <= f.canvas.getHeight() + .5);
                editor.appendText("x".repeat(201));
                assertEquals("Ghi chú ở góc bảng", editor.getText());
                f.tool("Chọn");
                assertNull(f.editor());
                assertEquals("Ghi chú ở góc bảng", f.session.interaction().strokes().getFirst().text);
            }
        });
    }

    @Test void revokedPermissionCancelsUnsentDraft() throws Exception {
        var fixture = new Fixture[1];
        fx(() -> {
            var f = new Fixture(); fixture[0] = f;
            f.tool("Chữ"); f.click(.3, .3); f.editor().setText("Chưa gửi");
            f.session.interaction().onEvent("WB_PERMISSION", JsonParser.parseString("{\"open\":false,\"editors\":[]}").getAsJsonObject());
        });
        fx(() -> {
            try (var f = fixture[0]) {
                assertNull(f.editor());
                assertTrue(f.session.interaction().strokes().isEmpty());
                assertEquals(Cursor.OPEN_HAND, f.canvas.getCursor());
                assertTrue(f.board.lookupAll(".toggle-button").stream()
                        .filter(javafx.scene.Node::isVisible).allMatch(n -> "Di chuyển".equals(n.getAccessibleText())));
            }
        });
    }
    @Test void zoomedOutBoardAcceptsInputNearEveryCorner() throws Exception {
        fx(() -> {
            try (var f = new Fixture()) {
                f.root.resize(1600, 620);
                f.root.layout();
                var minus = (Button) f.board.lookupAll(".button").stream()
                        .filter(n -> "Thu nhỏ".equals(n.getAccessibleText())).findFirst().orElseThrow();
                f.tool("Chữ");
                for (int step = 0; step <= 4; step++) {
                    for (double x : List.of(.01, .99)) for (double y : List.of(.01, .99)) {
                        f.click(x, y);
                        assertNotNull(f.editor());
                        assertTrue(f.editor().getBoundsInParent().getMaxX() <= f.canvas.getWidth() + .5);
                        assertTrue(f.editor().getBoundsInParent().getMaxY() <= f.canvas.getHeight() + .5);
                    }
                    if (step < 4) minus.fire();
                }
                f.tool("Bút");
                for (double x : List.of(.01, .99)) for (double y : List.of(.01, .99)) {
                    f.click(x, y);
                    var point = f.session.interaction().strokes().getLast().points.getFirst();
                    assertEquals(x, point[0], .001);
                    assertEquals(y, point[1], .001);
                }
            }
        });
    }

    @Test void spacePansWithoutDrawingAndFitFindsOffscreenObjects() throws Exception {
        fx(() -> {
            try (var f = new Fixture()) {
                f.canvas.fireEvent(new KeyEvent(KeyEvent.KEY_PRESSED, " ", " ", KeyCode.SPACE, false, false, false, false));
                assertEquals(Cursor.OPEN_HAND, f.canvas.getCursor());
                f.click(.2, .2);
                assertTrue(f.session.interaction().strokes().isEmpty());
                f.canvas.fireEvent(new KeyEvent(KeyEvent.KEY_RELEASED, " ", " ", KeyCode.SPACE, false, false, false, false));
                assertEquals(Cursor.DEFAULT, f.canvas.getCursor());
                f.board.foreground(false);
                f.session.interaction().append("hidden", "peer", "#12664f", 3, false,
                        List.of(new double[]{0, 0}, new double[]{1, 1}));
                f.board.foreground(true);
                var fit = f.board.lookupAll(".button").stream()
                        .filter(n -> "Vừa nội dung".equals(n.getAccessibleText())).findFirst().orElseThrow();
                ((Button)fit).fire();
                assertTrue(f.board.lookupAll(".button").stream().anyMatch(n -> n instanceof Button b && "50%".equals(b.getText())));
            }
        });
    }

    @Test void eraserDoesNotOpenPalette() throws Exception {
        fx(() -> {
            try (var f = new Fixture()) {
                var options = f.board.lookup(".board-properties");
                var size = (Button) f.board.lookupAll(".button").stream()
                        .filter(n -> "Độ dày nét".equals(n.getAccessibleText())).findFirst().orElseThrow();
                var color = (Button) f.board.lookupAll(".button").stream()
                        .filter(n -> "Màu nét".equals(n.getAccessibleText())).findFirst().orElseThrow();
                f.tool("Chữ nhật");
                assertFalse(options.isVisible());
                color.fire();
                assertEquals(5, options.lookupAll(".board-swatch").size());
                assertNotNull(options.lookup(".check-box"));
                assertNull(options.lookup(".combo-box"));
                size.fire();
                assertNotNull(options.lookup(".combo-box"));
                assertNull(options.lookup(".check-box"));
                assertTrue(options.lookupAll(".board-swatch").isEmpty());
                assertTrue(options.isVisible());
                f.tool("Tẩy");
                assertFalse(options.isVisible());
                size.fire();
                assertTrue(options.isVisible());
                assertTrue(options.lookupAll(".board-swatch").stream().noneMatch(javafx.scene.Node::isVisible));
            }
        });
    }

    @Test void floatingToolbarAndZoom() throws Exception {
        fx(() -> {
            try (var f = new Fixture()) {
                var rail = (ScrollPane) f.board.lookup(".scroll-pane");
                assertTrue(rail.getHeight() > rail.getWidth());
                f.tool("Di chuyển");
                assertEquals(Cursor.OPEN_HAND, f.canvas.getCursor());
                var zoom = f.board.lookupAll(".button").stream().filter(n -> "Phóng to".equals(n.getAccessibleText())).findFirst().orElseThrow();
                ((Button) zoom).fire();
                assertTrue(f.board.lookupAll(".button").stream().anyMatch(n -> n instanceof Button b && "125%".equals(b.getText())));
                f.tool("Bút");
                if (Boolean.getBoolean("board.preview")) {
                    var snap=f.root.snapshot(null,null);
                    var out=new java.awt.image.BufferedImage(1000,620,java.awt.image.BufferedImage.TYPE_INT_RGB);
                    for(int y=0;y<620;y++)for(int x=0;x<1000;x++)out.setRGB(x,y,snap.getPixelReader().getArgb(x,y));
                    try {javax.imageio.ImageIO.write(out,"png",new java.io.File("target/board.png"));}
                    catch(java.io.IOException e){throw new java.io.UncheckedIOException(e);}
                }
            }
        });
    }
}
