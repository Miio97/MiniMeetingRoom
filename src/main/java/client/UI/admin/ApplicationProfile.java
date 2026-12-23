package client.UI.admin;

import static client.UI.admin.Glass.*;

import client.UI.ThemeManager;

import com.google.gson.JsonObject;

import javafx.stage.Stage;

import java.net.*;
import java.net.http.*;
import java.nio.file.*;
import java.security.*;
import java.time.Duration;
import java.util.*;

/** Application display defaults and limits supplied by the authenticated backend. */
public final class ApplicationProfile {
    private ApplicationProfile() {}

    public static volatile int kbps = 2500, fps = 30, height = 720;
    private static String lastNotice = "";

    public static void clear() {
        kbps = 2500;
        fps = 30;
        height = 720;
        lastNotice = "";
    }

    public static void apply(JsonObject p, Stage stage, boolean inMeeting) {
        stage.setTitle(str(p, "name").isBlank() ? "Mini Meeting Room" : str(p, "name"));
        if (!inMeeting) {
            if (!str(p, "theme").isBlank() && !str(p, "theme").equals("SYSTEM"))
                ThemeManager.setLight(str(p, "theme").equals("LIGHT"));
            kbps = p.has("KBPS") ? num(p, "KBPS") : 2500;
            fps = p.has("FPS") ? num(p, "FPS") : 30;
            height = p.has("HEIGHT") ? num(p, "HEIGHT") : 720;
        }
        String notice = yes(p, "maintenance") ? "Bảo trì · " + str(p, "notice") : "";
        if (!inMeeting && available(p) && canVerify())
            notice += "  Đã có phiên bản " + str(p, "version") + " trong Cài đặt → Trợ giúp.";
        if (!notice.isBlank() && !notice.equals(lastNotice)) {
            var dialog =
                    new javafx.scene.control.Alert(
                            javafx.scene.control.Alert.AlertType.INFORMATION, notice);
            dialog.initOwner(stage);
            dialog.setHeaderText(stage.getTitle());
            dialog.setTitle("Thông báo");
            dialog.initModality(javafx.stage.Modality.NONE);
            dialog.show();
        }
        lastNotice = notice;
    }

    static boolean available(JsonObject p) {
        String version = str(p, "version");
        if (!version.matches("[0-9]{1,6}([.][0-9]{1,6}){2}")) return false;
        String current = System.getProperty("mmr.app.version", "1.0.0");
        if (!current.matches("[0-9]{1,6}([.][0-9]{1,6}){2}")) current = "1.0.0";
        return Arrays.compare(
                        Arrays.stream(version.split("[.]")).mapToInt(Integer::parseInt).toArray(),
                        Arrays.stream(current.split("[.]")).mapToInt(Integer::parseInt).toArray())
                > 0;
    }

    static boolean canVerify() {
        return ApplicationProfile.class.getResource("/update-public.der") != null;
    }

    static Path download(JsonObject p) throws Exception {
        String version = str(p, "version");
        URI uri = URI.create(str(p, "url"));
        if (!available(p) || !"https".equals(uri.getScheme())) throw new SecurityException();
        byte[] key;
        try (var stream = ApplicationProfile.class.getResourceAsStream("/update-public.der")) {
            if (stream == null)
                throw new IllegalStateException("Bản cài đặt chưa có khóa xác minh cập nhật.");
            key = stream.readAllBytes();
        }
        var verifier = Signature.getInstance("Ed25519");
        verifier.initVerify(
                KeyFactory.getInstance("Ed25519")
                        .generatePublic(new java.security.spec.X509EncodedKeySpec(key)));
        verifier.update((version + "\n").getBytes(java.nio.charset.StandardCharsets.UTF_8));
        var digest = MessageDigest.getInstance("SHA-256");
        Path dir = Files.createDirectories(Path.of(System.getProperty("user.home"), "Downloads"));
        Path temp = Files.createTempFile(dir, "mmr-", ".part");
        try (var client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build()) {
            var response =
                    client.send(
                            HttpRequest.newBuilder(uri)
                                    .timeout(Duration.ofMinutes(5))
                                    .GET()
                                    .build(),
                            HttpResponse.BodyHandlers.ofInputStream());
            try (var in = response.body();
                    var out = Files.newOutputStream(temp)) {
                if (response.statusCode() != 200) throw new java.io.IOException();
                byte[] buf = new byte[65536];
                long total = 0;
                for (int n; (n = in.read(buf)) != -1; ) {
                    if ((total += n) > 1024L * 1024 * 1024) throw new java.io.IOException();
                    digest.update(buf, 0, n);
                    out.write(buf, 0, n);
                }
            }
            verifier.update(digest.digest());
            if (!verifier.verify(Base64.getDecoder().decode(str(p, "signature"))))
                throw new SecurityException();
            return Files.move(temp, dir.resolve("MiniMeetingRoom-" + version + ".exe"));
        } finally {
            Files.deleteIfExists(temp);
        }
    }
}
