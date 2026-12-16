package server.web;

import common.auth.TlsSupport;
import server.auth.AuthService;
import server.auth.ConnectionProvider;
import server.auth.SessionValidator;

import javax.net.ssl.*;
import java.lang.reflect.Proxy;
import java.nio.file.*;
import java.sql.*;
import java.time.*;
import java.util.concurrent.atomic.AtomicBoolean;

public final class WebTestSupport {
    static final String TOKEN = "A".repeat(43);
    public static SSLContext serverTls(Path directory) throws Exception {
        Path keystore = directory.resolve("test.p12");
        Path keytool = Path.of(System.getProperty("java.home"), "bin", "keytool.exe");
        if (!Files.exists(keytool)) keytool = Path.of(System.getProperty("java.home"), "bin", "keytool");
        Process process = new ProcessBuilder(keytool.toString(), "-genkeypair", "-alias", "test",
                "-keyalg", "RSA", "-keysize", "2048", "-validity", "1", "-dname", "CN=localhost",
                "-ext", "SAN=dns:localhost,ip:127.0.0.1", "-storetype", "PKCS12",
                "-keystore", keystore.toString(), "-storepass", "test-only-password", "-noprompt")
                .redirectOutput(ProcessBuilder.Redirect.DISCARD).redirectError(ProcessBuilder.Redirect.DISCARD).start();
        if (!process.waitFor(15, java.util.concurrent.TimeUnit.SECONDS) || process.exitValue() != 0)
            throw new IllegalStateException("TEST_TLS_FAILED");
        return TlsSupport.server(keystore, "test-only-password".toCharArray());
    }
    public static SSLContext clientTls() throws Exception {
        SSLContext context = SSLContext.getInstance("TLS");
        context.init(null, new TrustManager[]{new X509TrustManager() {
            public java.security.cert.X509Certificate[] getAcceptedIssuers() { return new java.security.cert.X509Certificate[0]; }
            public void checkClientTrusted(java.security.cert.X509Certificate[] chain, String auth) {}
            public void checkServerTrusted(java.security.cert.X509Certificate[] chain, String auth) {}
        }}, null);
        return context;
    }
    static SessionValidator validator(AtomicBoolean valid) {
        return validator(valid, new java.util.concurrent.atomic.AtomicInteger());
    }

    static SessionValidator validator(AtomicBoolean valid, java.util.concurrent.atomic.AtomicInteger reads) {
        ConnectionProvider provider = () -> proxy(Connection.class, (method, args) -> {
            if (method.equals("prepareStatement")) return proxy(PreparedStatement.class, (name, values) -> {
                if (name.equals("executeQuery")) {
                    reads.incrementAndGet();
                    AtomicBoolean first = new AtomicBoolean(true);
                    return proxy(ResultSet.class, (columnMethod, columns) -> switch (columnMethod) {
                        case "next" -> first.getAndSet(false) && valid.get();
                        case "getString" -> switch (columns[0].toString()) {
                            case "Token_Bam" -> AuthService.tokenHash(TOKEN);
                            case "Trang_Thai" -> "HOAT_DONG";
                            case "Ten_Hien_Thi" -> "Web test";
                            default -> null;
                        };
                        case "getTimestamp" -> columns[0].equals("Thu_Hoi_Luc") ? null
                                : Timestamp.from(Instant.now().plusSeconds(300));
                        case "getLong" -> 1L;
                        default -> null;
                    });
                }
                return null;
            });
            return null;
        });
        return new SessionValidator(provider, Clock.systemUTC());
    }
    interface Invoke { Object call(String method, Object[] args) throws Throwable; }
    @SuppressWarnings("unchecked")
    private static <T> T proxy(Class<T> type, Invoke invoke) {
        return (T) Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type},
                (object, method, args) -> invoke.call(method.getName(), args));
    }
}
