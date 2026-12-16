import java.io.IOException;
import java.net.URI;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.zip.ZipFile;

/** Run with the build JDK. End users get the models inside the application. */
class PrepareEffects {
    private static final Path MODELS = Path.of("web_client/web/effects/models");
    private static final Path CACHE = Path.of(".tools/effects");

    public static void main(String[] args) throws Exception {
        Files.createDirectories(MODELS);
        Files.createDirectories(CACHE);
        String models = "https://storage.googleapis.com/mediapipe-models/";
        fetch(models + "face_landmarker/face_landmarker/float16/1/face_landmarker.task",
                MODELS.resolve("face_landmarker.task"),
                "64184E229B263107BC2B804C6625DB1341FF2BB731874B0BCC2FE6544E0BC9FF");
        fetch(models + "gesture_recognizer/gesture_recognizer/float16/1/gesture_recognizer.task",
                MODELS.resolve("gesture_recognizer.task"),
                "97952348CF6A6A4915C2EA1496B4B37EBABC50CBBF80571435643C455F2B0482");
        fetch(models + "pose_landmarker/pose_landmarker_lite/float16/1/pose_landmarker_lite.task",
                MODELS.resolve("pose_landmarker_lite.task"),
                "59929E1D1EE95287735DDD833B19CF4AC46D29BC7AFDDBBF6753C459690D574A");
        if (args.length > 0 && args[0].equals("web")) {
            Path archive = CACHE.resolve("vision-0.10.35.tgz");
            fetch("https://registry.npmjs.org/@mediapipe/tasks-vision/-/tasks-vision-0.10.35.tgz", archive,
                    "84597A25E13D123B5F4CBE768BB72E97A2C28C7A465F0ACE287D8CBE5246BFF0");
            int status = new ProcessBuilder("tar", "-xzf", archive.toString(), "-C", MODELS.toString(),
                    "--strip-components", "1", "package/vision_bundle.mjs", "package/wasm")
                    .inheritIO().start().waitFor();
            if (status != 0) throw new IOException("Cannot extract MediaPipe browser runtime");
            return;
        }
        // The Windows distribution contains the standalone C API. Python is not required.
        Path wheel = CACHE.resolve("mediapipe-0.10.35.zip");
        fetch("https://files.pythonhosted.org/packages/5b/f6/763477e9aeed98accc984ed6ee3f11a21a0c5fd1d1c6586b8d07067748ff/mediapipe-0.10.35-py3-none-win_amd64.whl",
                wheel, "B08F001CF3C3CD0D88D9ED68F3368DC8A4913F568281A93117F083115AA672BA");
        Path output = Files.createDirectories(Path.of("target/classes/win32-x86-64"));
        try (var zip = new ZipFile(wheel.toFile())) {
            for (String entry : new String[]{"mediapipe/tasks/c/libmediapipe.dll",
                    "mediapipe-0.10.35.dist-info/licenses/LICENSE"}) {
                try (var stream = zip.getInputStream(zip.getEntry(entry))) {
                    Path target = output.resolve(Path.of(entry).getFileName());
                    byte[] bytes = stream.readAllBytes();
                    // Windows locks a loaded DLL. An identical library needs no replacement.
                    if (!Files.isRegularFile(target) || !java.util.Arrays.equals(bytes, Files.readAllBytes(target)))
                        Files.write(target, bytes);
                }
            }
        }
    }

    private static void fetch(String url, Path destination, String hash) throws Exception {
        if (Files.isRegularFile(destination) && matches(destination, hash)) return;
        Path temp = Files.createTempFile(destination.getParent(), "vision-", ".part");
        try {
            var connection = URI.create(url).toURL().openConnection();
            connection.setConnectTimeout(15000);
            connection.setReadTimeout(60000);
            try (var in = connection.getInputStream()) {
                Files.copy(in, temp, StandardCopyOption.REPLACE_EXISTING);
            }
            if (!matches(temp, hash)) throw new IOException("Invalid checksum for " + destination);
            Files.move(temp, destination, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(temp);
        }
    }

    private static boolean matches(Path file, String hash) throws Exception {
        var sha = MessageDigest.getInstance("SHA-256");
        return HexFormat.of().formatHex(sha.digest(Files.readAllBytes(file))).equalsIgnoreCase(hash);
    }
}
