import java.nio.file.*;
import java.security.*;
import java.security.spec.PKCS8EncodedKeySpec;
import java.util.Base64;

/** Offline signing tool. Keep the private key outside the checkout and build artifacts. */
class SignDesktopUpdate {
    public static void main(String[] args) throws Exception {
        if (args.length == 2 && args[0].equals("check-public")) {
            var encoded = Files.readAllBytes(Path.of(args[1]));
            var key = KeyFactory.getInstance("Ed25519").generatePublic(
                    new java.security.spec.X509EncodedKeySpec(encoded));
            if (!java.util.Arrays.equals(key.getEncoded(), encoded))
                throw new IllegalArgumentException("Expected a public Ed25519 DER key");
            return;
        }
        if (args.length == 3 && args[0].equals("init")) {
            var pair = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
            var secret = Path.of(args[1]).toAbsolutePath().normalize();
            var key = Path.of(args[2]);
            if (secret.startsWith(Path.of("").toAbsolutePath())
                    || Files.exists(key)
                    || Files.exists(secret))
                throw new IllegalArgumentException(
                        "Use new key files and keep the private key outside the project");
            Files.write(secret, pair.getPrivate().getEncoded(), StandardOpenOption.CREATE_NEW);
            Files.write(key, pair.getPublic().getEncoded(), StandardOpenOption.CREATE_NEW);
            return;
        }
        if (args.length != 4
                || !args[0].equals("sign")
                || !args[2].matches("[0-9]{1,6}([.][0-9]{1,6}){2}"))
            throw new IllegalArgumentException(
                    "init <private> <public> or sign <private> <version> <installer>");
        var signer = Signature.getInstance("Ed25519");
        signer.initSign(
                KeyFactory.getInstance("Ed25519")
                        .generatePrivate(
                                new PKCS8EncodedKeySpec(Files.readAllBytes(Path.of(args[1])))));
        signer.update((args[2] + "\n").getBytes(java.nio.charset.StandardCharsets.UTF_8));
        var digest = MessageDigest.getInstance("SHA-256");
        try (var stream = Files.newInputStream(Path.of(args[3]))) {
            byte[] buffer = new byte[65536];
            for (int n; (n = stream.read(buffer)) != -1; ) digest.update(buffer, 0, n);
        }
        signer.update(digest.digest());
        System.out.println(Base64.getEncoder().encodeToString(signer.sign()));
    }
}
