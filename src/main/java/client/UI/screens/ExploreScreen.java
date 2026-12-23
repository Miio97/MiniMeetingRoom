package client.UI.screens;

import client.UI.SceneManager;
import client.effects.*;
import client.media.*;
import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.onvoid.webrtc.media.MediaDevices;
import javafx.animation.*;
import javafx.application.Platform;
import javafx.concurrent.Worker;
import javafx.scene.Scene;
import javafx.scene.control.*;
import javafx.scene.image.ImageView;
import javafx.scene.layout.*;
import javafx.scene.web.WebView;
import javafx.stage.Modality;
import javafx.stage.Stage;
import javafx.util.Duration;
import netscape.javascript.JSObject;

import java.io.IOException;
import java.util.Objects;
import java.util.concurrent.*;

/** Shared local editor. Only the standalone screen may open an independent camera. */
public final class ExploreScreen extends BorderPane {
    private final WebView editor = new WebView();
    private final VideoCallController meeting;
    private final CameraEffects effects;
    private final EffectLibrary library;
    private final ExecutorService tasks = Executors.newSingleThreadExecutor(
            Thread.ofPlatform().daemon().name("effects-library").factory());
    private final VideoFrameMailbox frames = new VideoFrameMailbox();
    private final StackPane cameraSlot = new StackPane();
    private final CameraConsentStore consent = CameraConsentStore.local();
    private final Timeline permissions = new Timeline();
    private final Bridge bridge = new Bridge();
    private NativeVideoSession session;
    private VideoInput camera;
    private NativeVideoSession.Preview preview;
    private JSObject window;
    private volatile boolean disposed;
    private final client.meeting.MeetingSession connection;
    private final SystemEditor system;
    private final javafx.beans.InvalidationListener refresh = ignored -> {
        if (window != null && !disposed) window.call("refreshEffects");
    };
    private final javafx.beans.value.ChangeListener<Boolean> themeChanged =
            (ignored, before, light) -> {
                if (window != null && !disposed) editor.getEngine().executeScript(
                        "document.body.classList.toggle('dark', " + !light + ")");
            };

    @FunctionalInterface
    public interface SystemEditor {
        CompletableFuture<JsonObject> request(String method, JsonObject input);
    }

    public static ExploreScreen system(SystemEditor system) {
        return new ExploreScreen(null, null, Objects.requireNonNull(system));
    }

    public ExploreScreen(SceneManager manager, VideoCallController meeting) {
        this(manager, meeting, null);
    }

    private ExploreScreen(SceneManager manager, VideoCallController meeting, SystemEditor system) {
        this.meeting = meeting;
        this.system = system;
        connection = system == null ? manager.sfuSession() : null;
        if (connection != null) {
            connection.effectRevisionProperty().addListener(refresh);
            client.UI.ThemeManager.lightProperty().addListener(themeChanged);
        }
        effects = meeting == null ? new CameraEffects() : meeting.effects();
        library = system == null ? EffectLibrary.local(manager.effectsAccount()) : null;
        if (meeting == null) {
            var view = new ImageView();
            view.imageProperty().bind(frames.imageProperty());
            view.setPreserveRatio(true);
            view.fitWidthProperty().bind(cameraSlot.widthProperty());
            view.fitHeightProperty().bind(cameraSlot.heightProperty());
            cameraSlot.getChildren().add(view);
            cameraSlot.setManaged(false);
            cameraSlot.setMouseTransparent(true);
            cameraSlot.setVisible(false);
            var clip = new javafx.scene.shape.Rectangle();
            clip.widthProperty().bind(cameraSlot.widthProperty());
            clip.heightProperty().bind(cameraSlot.heightProperty());
            clip.setArcWidth(24);
            clip.setArcHeight(24);
            cameraSlot.setClip(clip);
        }
        editor.setId("effects-studio");
        editor.setContextMenuEnabled(false);
        if (meeting == null) editor.setPageFill(javafx.scene.paint.Color.TRANSPARENT);
        editor.setMinWidth(0);
        setCenter(meeting == null ? new StackPane(editor, cameraSlot) : editor);
        var engine = editor.getEngine();
        engine.setCreatePopupHandler(config -> null);
        engine.getLoadWorker().stateProperty().addListener((observable, before, state) -> {
            if (disposed || window != null || state != Worker.State.SUCCEEDED || !engine.getLocation().isEmpty()) return;
            window = (JSObject) engine.executeScript("window");
            if (system == null && !client.UI.ThemeManager.isLight()) engine.executeScript("document.body.classList.add('dark')");
            window.call("startStudio", bridge, meeting != null, allowed(), true,
                    system == null ? connection.effectCatalog() : "{}", system == null ? "member" : "admin");
            if (meeting != null) {
                permissions.getKeyFrames().add(new KeyFrame(Duration.millis(300),
                        event -> window.call("setPermission", allowed())));
                permissions.setCycleCount(Animation.INDEFINITE);
                permissions.play();
            }
        });
        engine.loadContent(editorHtml(system != null));
    }

    // WebKit does not resolve sibling scripts reliably inside a packaged JAR.
    public static String editorHtml() {
        return editorHtml(false);
    }

    private static String editorHtml(boolean admin) {
        String nonce = java.util.UUID.randomUUID().toString();
        return resource("html").replace("'self'", "'nonce-" + nonce + "'")
                .replace("<script src=\"studio.sync.js\"></script>", "")
                .replace("<link rel=\"stylesheet\" href=\"studio.css\">",
                        "<style nonce=\"" + nonce + "\">" + resource("css") + "</style>")
                .replace("<script src=\"studio.filters.js\"></script>",
                        "<script nonce=\"" + nonce + "\">" + resource("filters.js") + "</script>")
                .replace("<script src=\"studio.js\"></script>",
                        "<script nonce=\"" + nonce + "\">" + resource("js")
                        + "\n" + resource("sync.js") + (admin ? "\n" + resource("admin.js") : "") + "</script>");
    }

    private static String resource(String extension) {
        try (var in = Objects.requireNonNull(ExploreScreen.class.getResourceAsStream("/effects/studio." + extension))) {
            return new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
        } catch (IOException failure) {
            throw new java.io.UncheckedIOException(failure);
        }
    }

    public static void open(SceneManager manager, VideoCallController video) {
        Stage dialog = new Stage();
        dialog.initOwner(manager.stage());
        dialog.initModality(Modality.WINDOW_MODAL);
        dialog.setTitle("Hiệu ứng camera");
        var page = new ExploreScreen(manager, video);
        dialog.setScene(new Scene(page, 680, 690));
        dialog.setOnHidden(e -> page.dispose());
        dialog.show();
    }

    private boolean allowed() {
        return meeting == null || meeting.canUseStickers();
    }

    public final class Bridge {
        public void positionPreview(double x, double y, double width, double height) {
            if (disposed || meeting != null) return;
            cameraSlot.setVisible(width > 0 && height > 0);
            cameraSlot.resizeRelocate(x, y, width, height);
        }

        public void request(String method, String value, int id) {
            if (disposed) return;
            if (method.equals("page") || method.equals("image") || method.equals("change") || method.equals("chunk")) {
                var input = JsonParser.parseString(value).getAsJsonObject();
                CompletableFuture<JsonObject> response;
                if (system != null) response = system.request(method, input);
                else if (method.equals("page") || method.equals("image"))
                    response = connection.applicationRequest(method.equals("page") ? "EFFECT_PAGE" : "EFFECT_IMAGE", input);
                else {
                    respond(id, "", "Không có quyền chỉnh sửa hệ thống.");
                    return;
                }
                response.whenComplete((data, error) -> respond(id, error == null ? data.toString() : "",
                        error == null ? "" : "Không thể đồng bộ hiệu ứng. Hãy thử tải lại."));
                return;
            }
            if (system != null && (method.equals("load") || method.equals("save"))) {
                respond(id, "", "Thư viện hệ thống được lưu trên máy chủ.");
                return;
            }
            if ("export".equals(method)) {
                var chooser = new javafx.stage.FileChooser();
                chooser.setTitle("Xuất filter");
                chooser.setInitialFileName("MiniMeeting-filter.json");
                chooser.getExtensionFilters().add(new javafx.stage.FileChooser.ExtensionFilter("JSON", "*.json"));
                var destination = chooser.showSaveDialog(getScene().getWindow());
                if (destination == null) {
                    respond(id, "", "");
                    return;
                }
                tasks.execute(() -> {
                    try {
                        java.nio.file.Files.writeString(destination.toPath(), value);
                        respond(id, "saved", "");
                    } catch (IOException failure) {
                        respond(id, "", "Không ghi được tệp filter.");
                    }
                });
                return;
            }
            if (method.equals("apply") && meeting == null && camera == null) {
                try {
                    if (consent.read().access() != CameraConsentStore.Access.ALLOWED) {
                        var ask = new Alert(Alert.AlertType.CONFIRMATION,
                                "Cho phép Mini Meeting dùng camera để thử hiệu ứng trên máy này?",
                                ButtonType.YES, ButtonType.NO);
                        ask.initOwner(getScene().getWindow());
                        if (ask.showAndWait().orElse(ButtonType.NO) != ButtonType.YES) {
                            window.call("respond", id, "", "Bạn chưa cấp quyền camera.");
                            return;
                        }
                        consent.access(true);
                    }
                } catch (IOException failure) {
                    window.call("respond", id, "", "Không đọc được quyền camera.");
                    return;
                }
            }
            tasks.execute(() -> {
                try {
                    String answer = switch (method) {
                        case "load" -> library.load();
                        case "save" -> { library.save(value); yield ""; }
                        case "sample" -> sample(value);
                        case "apply" -> {
                            effects.apply(value);
                            if (meeting == null && camera == null && !disposed) startCamera();
                            yield "";
                        }
                        case "stop" -> { stopCamera(); yield ""; }
                        default -> throw new IllegalArgumentException(method);
                    };
                    respond(id, answer, "");
                } catch (Exception | LinkageError failure) {
                    if (method.equals("apply")) stopCamera();
                    String message = switch (method) {
                        case "apply" -> "Không mở được camera hoặc ảnh hiệu ứng. Kiểm tra thiết bị và thử lại.";
                        case "sample" -> "Không đọc được mẫu tư thế. Kiểm tra ảnh và MediaPipe.";
                        default -> "Không thể truy cập thư viện trên máy này.";
                    };
                    respond(id, "", message);
                }
            });
        }

        private void respond(int id, String value, String error) {
            Platform.runLater(() -> { if (!disposed) window.call("respond", id, value, error); });
        }
    }

    private static String sample(String data) throws IOException {
        var image = CameraEffects.decode(data);
        int w = image.getWidth(), h = image.getHeight();
        byte[] pixels = new byte[w * h * 4];
        int i = 0;
        for (int y = 0; y < h; y++) for (int x = 0; x < w; x++) {
            int rgb = image.getRGB(x, y);
            pixels[i++] = (byte) (rgb >> 16);
            pixels[i++] = (byte) (rgb >> 8);
            pixels[i++] = (byte) rgb;
            pixels[i++] = -1;
        }
        try (var model = new MediaPipe(false)) {
            return new Gson().toJson(CameraEffects.features(model.detect(pixels, w, h, true)));
        }
    }

    private void startCamera() throws Exception {
        var device = CameraSelection.choose(CameraSelection.physicalDevices(MediaDevices.getVideoCaptureDevices()),
                consent.read().preferredDevice());
        if (device == null) throw new IOException("CAMERA_UNAVAILABLE");
        var formats = CameraFormats.read(device);
        if (disposed) return;
        session = new NativeVideoSession();
        camera = session.withEffects(new CameraVideoInput(device, formats), effects, () -> true);
        preview = session.preview(camera, frames);
        camera.start();
    }

    private void stopCamera() {
        if (preview != null) preview.close();
        if (camera != null) camera.close();
        if (session != null) session.close();
        preview = null;
        camera = null;
        session = null;
    }

    public void dispose() {
        if (disposed) return;
        disposed = true;
        if (connection != null) {
            connection.effectRevisionProperty().removeListener(refresh);
            client.UI.ThemeManager.lightProperty().removeListener(themeChanged);
        }
        permissions.stop();
        tasks.execute(this::stopCamera);
        tasks.shutdown();
        frames.close();
        editor.getEngine().load(null);
    }
}
