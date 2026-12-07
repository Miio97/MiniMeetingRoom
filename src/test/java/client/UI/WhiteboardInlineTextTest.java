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
            double w = Math.min(canvas.getWidth(), canvas.getHeight() * 16 / 9);
            double h = w * 9 / 16;
            double x = (canvas.getWidth() - w) / 2 + nx * w;
            double y = (canvas.getHeight() - h) / 2 + ny * h;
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
                        "TEXT", false, "Nội dung cũ", "board", List.of(new double[] {.2, .3}));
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
                assertEquals(Cursor.DEFAULT, f.canvas.getCursor());
            }
        });
    }
}
