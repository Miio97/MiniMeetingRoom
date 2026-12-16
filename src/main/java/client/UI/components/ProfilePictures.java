package client.UI.components;

import client.UI.SceneManager;
import client.auth.LobbyCache;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.*;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.HashMap;
import javafx.application.Platform;
import javafx.beans.property.SimpleObjectProperty;
import javafx.scene.image.Image;
import javafx.scene.layout.StackPane;
import javafx.scene.paint.ImagePattern;
import javafx.scene.shape.Circle;
import javafx.stage.FileChooser;

/** One image per identity and signed-in client. Network and disk work stays off the FX thread. */
public final class ProfilePictures {
    private static final int LIMIT = 5 * 1024 * 1024;
    private final SceneManager manager;
    private final LobbyCache cache;
    private final String token;
    private final long self;
    private volatile String selfVersion;
    private final HashMap<Long, SimpleObjectProperty<Image>> images = new HashMap<>();
    private static final java.util.concurrent.ExecutorService worker =
            java.util.concurrent.Executors.newFixedThreadPool(3, Thread.ofPlatform().daemon().name("avatar-", 1).factory());

    public ProfilePictures(SceneManager manager, LobbyCache cache) {
        this.manager = manager;
        this.cache = cache;
        token = manager.sessionToken();
        self = manager.authenticatedUser() == null ? -1 : manager.authenticatedUser().id();
    }

    public StackPane self(double size) {
        return manager.authenticatedUser() == null ? Ui.avatar(manager.user(), size)
                : avatar(manager.authenticatedUser().id(), manager.user(), size);
    }

    public StackPane avatar(long id, String name, double size) {
        var pane = Ui.avatar(name, size);
        attach(pane, id);
        return pane;
    }

    public void attach(StackPane pane, long id) {
        if (token == null || !manager.usesSignalingRooms()) return;
        var value = images.computeIfAbsent(id, user -> {
            var property = new SimpleObjectProperty<Image>();
            worker.execute(() -> load(user, property, user == self ? selfVersion : null));
            return property;
        });
        Circle portrait = new Circle();
        portrait.radiusProperty().bind(((Circle) pane.getChildren().getFirst()).radiusProperty());
        portrait.visibleProperty().bind(value.isNotNull());
        portrait.fillProperty().bind(value.map(ImagePattern::new));
        pane.getChildren().add(portrait);
    }

    public void syncSelf(String version) {
        if (version.equals(selfVersion)) return;
        selfVersion = version;
        var value = images.computeIfAbsent(self, ignored -> new SimpleObjectProperty<>());
        worker.execute(() -> load(self, value, version));
    }

    private void load(long id, SimpleObjectProperty<Image> value, String expected) {
        Path path = cache == null ? null : cache.avatarFile(id);
        String version = "";
        try {
            if (path != null && Files.isRegularFile(path) && Files.size(path) < 256 * 1024) {
                var saved = JsonParser.parseString(Files.readString(path)).getAsJsonObject();
                version = saved.get("version").getAsString();
                if (id != self || java.util.Objects.equals(expected, selfVersion)
                        && (expected == null || version.equals(expected))) display(saved, value);
            }
        } catch (IOException | RuntimeException ignored) { /* Use server copy. */ }
        if (id == self) {
            if (expected == null || !expected.equals(selfVersion)) return;
            if (expected.isEmpty()) {
                Platform.runLater(() -> {
                    if (expected.equals(selfVersion)) save(id, value, new JsonObject());
                });
                return;
            }
            if (expected.equals(version)) return;
        }
        try {
            var data = manager.authClient().avatar("AVATAR_GET", token, id, version, null);
            if (!version.equals(data.get("version").getAsString())) {
                Platform.runLater(() -> {
                    if (images.get(id) == value && (id != self || expected.equals(selfVersion))) save(id, value, data);
                });
            }
        } catch (IOException ignored) { /* Initials or last cached picture remain visible. */ }
    }

    private static void display(JsonObject data, SimpleObjectProperty<Image> property) {
        Image image = data.has("image") ? new Image(new ByteArrayInputStream(
                Base64.getDecoder().decode(data.get("image").getAsString()))) : null;
        Platform.runLater(() -> property.set(image));
    }

    private void save(long id, SimpleObjectProperty<Image> property, JsonObject data) {
        display(data, property);
        Path path = cache == null ? null : cache.avatarFile(id);
        if (path == null) return;
        worker.execute(() -> {
            try {
                if (!data.has("image")) Files.deleteIfExists(path);
                else {
                    Files.createDirectories(path.getParent());
                    Files.writeString(path, data.toString());
                }
            } catch (IOException ignored) { /* A missing cache is recoverable. */ }
        });
    }

    public static File pick(SceneManager manager) {
        var chooser = new FileChooser();
        chooser.setTitle("Chọn ảnh đại diện");
        chooser.getExtensionFilters().add(new FileChooser.ExtensionFilter("JPEG, PNG", "*.jpg", "*.jpeg", "*.png"));
        var file = chooser.showOpenDialog(manager.stage());
        if (file != null && file.length() > LIMIT) {
            manager.notices().error("Ảnh đại diện tối đa 5 MB.");
            return null;
        }
        return file;
    }

    public static byte[] read(File file) throws IOException {
        try (var stream = Files.newInputStream(file.toPath())) {
            var bytes = stream.readNBytes(LIMIT + 1);
            if (bytes.length > LIMIT) throw new IOException();
            return bytes;
        }
    }

    public void choose() {
        File file = pick(manager);
        if (file != null) update(file);
    }

    private boolean pending;
    public void update(File file) {
        if (pending) return;
        pending = true;
        long id = manager.authenticatedUser().id();
        worker.execute(() -> {
            try {
                var result = manager.authClient().avatar(file == null ? "AVATAR_DELETE" : "AVATAR_UPLOAD",
                        token, id, "", file == null ? null : read(file));
                Platform.runLater(() -> {
                    if (!token.equals(manager.sessionToken())) return;
                    selfVersion = result.get("version").getAsString();
                    save(id, images.computeIfAbsent(id, ignored -> new SimpleObjectProperty<>()), result);
                });
            } catch (IOException failure) {
                Platform.runLater(() -> {
                    if (token.equals(manager.sessionToken()))
                        manager.notices().error("Kiểm tra kết nối và chọn ảnh PNG hoặc JPEG hợp lệ, tối đa 5 MB.");
                });
            } finally {
                Platform.runLater(() -> pending = false);
            }
        });
    }
}
