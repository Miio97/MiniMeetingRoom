package client.auth;

import client.network.NetworkMonitor;

import common.auth.AuthRequest;
import common.auth.AuthResponse;
import common.auth.AuthWire;
import common.auth.TlsSupport;
import common.chat.*;
import common.meeting.RoomResponse;
import common.room.RoomInfo;
import common.room.RoomRequest;
import common.room.RoomValidation;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.Reader;
import java.net.ConnectException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.util.Properties;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLHandshakeException;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.SSLSocket;

/** Blocking network API. Call from a background task, never the JavaFX thread. */
public final class AuthClient {
    private final Settings fixedSettings;
    private final SSLContext fixedTls;
    private final AtomicReference<NetworkMonitor> networkMonitor = new AtomicReference<>();

    public NetworkMonitor startNetworkMonitoring() {
        NetworkMonitor next = new NetworkMonitor();
        NetworkMonitor previous = networkMonitor.getAndSet(next);
        if (previous != null) previous.close();
        return next;
    }

    public void stopNetworkMonitoring(NetworkMonitor monitor) {
        networkMonitor.compareAndSet(monitor, null);
        monitor.close();
    }

    public AuthClient() {
        fixedSettings = null;
        fixedTls = null;
    }

    public AuthClient(String host, int port, SSLContext tls, int timeoutMillis) {
        fixedSettings = new Settings(host, port, null, timeoutMillis, System.getenv().getOrDefault("MMR_WEB_PORT", "9443"));
        fixedTls = tls;
    }

    public String roomLink(String code) throws IOException {
        Settings settings = fixedSettings != null ? fixedSettings : Settings.load();
        int port = Integer.parseInt(settings.webPort());
        if (port < 1 || port > 65535) throw new IllegalArgumentException("Invalid web port");
        try {
            return new java.net.URI("https", null, settings.host(), port == 443 ? -1 : port,
                    "/", "room=" + code, null).toASCIIString();
        } catch (java.net.URISyntaxException ex) {
            throw new IOException(ex);
        }
    }

    public String cacheServer() throws IOException {
        Settings settings = fixedSettings != null ? fixedSettings : Settings.load();
        return settings.host() + ":" + settings.port();
    }

    public AuthResponse login(String username, String password) throws IOException {
        return login(username, password, null);
    }

    public AuthResponse login(String username, String password, String clientInfo)
            throws IOException {
        return send(AuthRequest.login(username, password, clientInfo));
    }

    public AuthResponse resumeSession(String token, String clientInfo) throws IOException {
        return send(AuthRequest.resumeSession(token, clientInfo));
    }

    public AuthResponse register(String username, String displayName, String email, String password)
            throws IOException {
        return send(new AuthRequest("REGISTER", username, password, displayName, email, null));
    }

    public AuthResponse logout(String token) throws IOException {
        return send(new AuthRequest("LOGOUT", null, null, null, null, token));
    }

    public AuthResponse verifyRegistration(String email, String otp) throws IOException {
        return verifyRegistration(email, otp, null);
    }

    public AuthResponse verifyRegistration(String email, String otp, String registrationChallenge)
            throws IOException {
        return send(
                new AuthRequest(
                        "VERIFY_REGISTRATION",
                        null,
                        null,
                        null,
                        email,
                        null,
                        null,
                        otp,
                        registrationChallenge));
    }

    public AuthResponse resendRegistrationOtp(String email) throws IOException {
        return resendRegistrationOtp(email, null);
    }

    public AuthResponse resendRegistrationOtp(String email, String registrationChallenge)
            throws IOException {
        return send(
                new AuthRequest(
                        "RESEND_REGISTRATION_OTP",
                        null,
                        null,
                        null,
                        email,
                        null,
                        null,
                        null,
                        registrationChallenge));
    }

    public AuthResponse requestPasswordReset(String email) throws IOException {
        return send(new AuthRequest("REQUEST_PASSWORD_RESET", null, null, null, email, null));
    }

    public AuthResponse resetPassword(String email, String otp, String newPassword)
            throws IOException {
        return send(
                new AuthRequest("RESET_PASSWORD", null, newPassword, null, email, null, null, otp));
    }

    public AuthResponse requestAccountPasswordReset(String token, String email) throws IOException {
        return send(
                new AuthRequest("REQUEST_ACCOUNT_PASSWORD_RESET", null, null, null, email, token));
    }

    public AuthResponse resetAccountPassword(
            String token, String email, String otp, String newPassword) throws IOException {
        return send(
                new AuthRequest(
                        "RESET_ACCOUNT_PASSWORD",
                        null,
                        newPassword,
                        null,
                        email,
                        token,
                        null,
                        otp));
    }

    public AuthResponse updateProfile(
            String token, String username, String displayName, String email) throws IOException {
        return send(new AuthRequest("UPDATE_PROFILE", username, null, displayName, email, token));
    }

    public AuthResponse changePassword(String token, String currentPassword, String newPassword)
            throws IOException {
        return send(
                new AuthRequest(
                        "CHANGE_PASSWORD",
                        null,
                        currentPassword,
                        null,
                        null,
                        token,
                        null,
                        null,
                        null,
                        newPassword));
    }

    public AuthResponse requestEmailVerification(String token, String email) throws IOException {
        return send(new AuthRequest("REQUEST_EMAIL_VERIFICATION", null, null, null, email, token));
    }

    public AuthResponse verifyEmail(String token, String email, String otp) throws IOException {
        return send(new AuthRequest("VERIFY_EMAIL", null, null, null, email, token, null, otp));
    }

    public AuthResponse createRoom(String token, String name, String pin, int capacity)
            throws IOException {
        return roomCommand("CREATE_ROOM", token, new RoomRequest(name, pin, null, capacity));
    }

    public AuthResponse joinRoom(String token, String identifier, String pin) throws IOException {
        return roomCommand("JOIN_ROOM", token, new RoomRequest(null, pin, identifier, 0));
    }

    public AuthResponse reopenRoom(String token, long roomId) throws IOException {
        return roomCommand(
                "REOPEN_ROOM", token, new RoomRequest(null, null, Long.toString(roomId), 0));
    }

    public AuthResponse listRooms(String token) throws IOException {
        return roomCommand("LIST_ROOMS", token, null);
    }

    public AuthResponse listRooms(String token, int offset, int limit) throws IOException {
        return roomCommand("LIST_ROOMS", token, RoomRequest.page(offset, limit));
    }

    public AuthResponse getRoom(String token, long roomId) throws IOException {
        return roomCommand(
                "GET_ROOM", token, new RoomRequest(null, null, Long.toString(roomId), 0));
    }

    public AuthResponse leaveRoom(String token, long roomId) throws IOException {
        return roomCommand(
                "LEAVE_ROOM", token, new RoomRequest(null, null, Long.toString(roomId), 0));
    }

    private AuthResponse roomCommand(String action, String token, RoomRequest parameters)
            throws IOException {
        return send(new AuthRequest(action, null, null, null, null, token, parameters));
    }

    public com.google.gson.JsonObject avatar(String action, String token, long target,
            String version, byte[] image) throws IOException {
        if (token == null || image != null && image.length > 5 * 1024 * 1024)
            throw new IOException("Ảnh đại diện không hợp lệ.");
        try (var socket = connect()) {
            var output = new DataOutputStream(socket.getOutputStream());
            var request = new com.google.gson.JsonObject();
            request.addProperty("action", action);
            request.addProperty("token", token);
            request.addProperty("target", target);
            request.addProperty("version", version);
            request.addProperty("length", image == null ? 0 : image.length);
            AuthWire.write(output, request);
            if (image != null) {
                output.write(image);
                output.flush();
            }
            var result = AuthWire.read(new DataInputStream(socket.getInputStream()), com.google.gson.JsonObject.class);
            if (!result.has("success") || !result.get("success").getAsBoolean())
                throw new IOException("Không thể cập nhật ảnh đại diện.");
            return result;
        }
    }

    private AuthResponse send(AuthRequest request) throws IOException {
        AuthResponse response = exchange(request, AuthResponse.class);
        if (response.code() == null
                || response.message() == null
                || ((request.action().equals("LOGIN") || request.action().equals("RESUME_SESSION"))
                        && response.success()
                        && (response.user() == null
                                || response.user().id() <= 0
                                || response.user().username() == null
                                || response.user().displayName() == null
                                || response.token() == null
                                || response.token().isBlank()
                                || response.expiresAt() == null))) {
            throw new IOException("Phản hồi từ máy chủ không hợp lệ.");
        }
        if (response.success()) {
            switch (request.action()) {
                case "UPDATE_PROFILE",
                        "CHANGE_PASSWORD",
                        "VERIFY_EMAIL",
                        "RESET_ACCOUNT_PASSWORD" -> {
                    if (response.user() == null
                            || response.user().id() <= 0
                            || response.user().username() == null
                            || response.user().displayName() == null)
                        throw new IOException("Thông tin tài khoản từ máy chủ không hợp lệ.");
                    if (Set.of("VERIFY_EMAIL", "RESET_ACCOUNT_PASSWORD").contains(request.action())
                            && (!response.user().emailVerified()
                                    || response.user().email() == null
                                    || request.email() == null
                                    || !response.user()
                                            .email()
                                            .strip()
                                            .toLowerCase(java.util.Locale.ROOT)
                                            .equals(
                                                    request.email()
                                                            .strip()
                                                            .toLowerCase(java.util.Locale.ROOT))))
                        throw new IOException("Phản hồi xác thực email từ máy chủ không hợp lệ.");
                }
                case "CREATE_ROOM", "REOPEN_ROOM", "JOIN_ROOM", "GET_ROOM", "LEAVE_ROOM" -> {
                    if (!validRoom(response.room()))
                        throw new IOException("Thông tin phòng từ máy chủ không hợp lệ.");
                }
                case "LIST_ROOMS" -> {
                    response = normalizeRoomPage(request, response);
                }
                default -> {}
            }
        }
        return response;
    }

    // Older servers return their whole recent list and omit pagination metadata.
    // Validate that bounded list before slicing it, rather than rejecting valid rooms.
    static AuthResponse normalizeRoomPage(AuthRequest request, AuthResponse response)
            throws IOException {
        int limit = request.room() == null ? 20 : request.room().limit();
        int offset = request.room() == null ? 0 : request.room().offset();
        boolean legacy = response.hasMoreRooms() == null;
        if (response.rooms().size() > (legacy ? 20 : limit)
                || response.rooms().stream().anyMatch(room -> !validRoom(room))) {
            throw new IOException("Danh sách phòng từ máy chủ không hợp lệ.");
        }
        if (!legacy) return response;
        int from = Math.min(offset, response.rooms().size());
        int to = Math.min(from + limit, response.rooms().size());
        return AuthResponse.roomsPage(
                response.rooms().subList(from, to), to < response.rooms().size());
    }

    public RoomResponse meeting(common.meeting.RoomRequest request) throws IOException {
        RoomResponse response = exchange(request, RoomResponse.class);
        if (response.code() == null || response.message() == null)
            throw new IOException("Phản hồi phòng không hợp lệ.");
        if (!response.success()) throw new RoomException(response.code(), response.message());
        if (!"ROOM_LEAVE".equals(request.action())
                && (response.room() == null
                        || (!response.room().closed()
                                && (response.ticket() == null || response.ticket().isBlank())))) {
            throw new IOException("Phản hồi phòng thiếu thông tin kết nối.");
        }
        return response;
    }

    private <T> T exchange(Object request, Class<T> responseType) throws IOException {
        NetworkMonitor monitor = networkMonitor.get();
        boolean poll =
                request instanceof common.meeting.RoomRequest room
                        && "ROOM_POLL".equals(room.action());
        T response;
        double responseMillis;
        try (SSLSocket socket = connect()) {
            // Email delivery has bounded SMTP work after TLS; keep the UI asynchronous while
            // allowing it to finish.
            if (request instanceof AuthRequest auth
                    && Set.of(
                                    "REGISTER",
                                    "RESEND_REGISTRATION_OTP",
                                    "REQUEST_PASSWORD_RESET",
                                    "REQUEST_EMAIL_VERIFICATION",
                                    "REQUEST_ACCOUNT_PASSWORD_RESET")
                            .contains(auth.action()))
                socket.setSoTimeout(Math.max(socket.getSoTimeout(), 60000));
            long responseAt = System.nanoTime();
            var output = socket.getOutputStream();
            var input = socket.getInputStream();
            if (monitor != null) {
                output = monitor.output(output);
                input = monitor.input(input);
            }
            AuthWire.write(new DataOutputStream(output), request);
            response = AuthWire.read(new DataInputStream(input), responseType);
            responseMillis = (System.nanoTime() - responseAt) / 1_000_000.0;
        } catch (SocketTimeoutException error) {
            if (monitor != null) monitor.exchange(poll, null);
            throw new IOException("Máy chủ phản hồi quá lâu. Vui lòng thử lại.", error);
        } catch (IOException error) {
            if (monitor != null) monitor.exchange(poll, null);
            throw error;
        }
        if (monitor != null) monitor.exchange(poll, responseMillis);
        return response;
    }

    public ChatResponse chat(ChatRequest request) throws IOException {
        ChatResponse response = exchange(request, ChatResponse.class);
        verifyChat(response, request.roomId());
        return response;
    }

    public ChatConnection listenChat(
            ChatRequest request, Consumer<ChatResponse> response, Consumer<Throwable> failure) {
        return new ChatConnection(this::connect, request, response, failure, networkMonitor.get());
    }

    static void verifyChat(ChatResponse response, long roomId) throws IOException {
        if (response.code() == null || response.message() == null)
            throw new IOException("Phản hồi chat không hợp lệ.");
        if (!response.success()) throw new ChatException(response.code(), response.message());
        for (ChatMessage message : response.messages()) {
            if (message.id() <= 0
                    || message.roomId() != roomId
                    || message.userId() <= 0
                    || message.name() == null
                    || message.text() == null
                    || message.sentAt() == null) {
                throw new IOException("Tin nhắn từ máy chủ không hợp lệ.");
            }
            try {
                java.time.Instant.parse(message.sentAt());
            } catch (java.time.format.DateTimeParseException error) {
                throw new IOException("Thời gian tin nhắn không hợp lệ.", error);
            }
        }
    }

    private SSLSocket connect() throws IOException {
        Settings settings = fixedSettings != null ? fixedSettings : Settings.load();
        SSLContext tls = fixedTls;
        if (tls == null) {
            if (!Files.isRegularFile(settings.certificate())) {
                throw new IOException(
                        "Chưa có chứng chỉ máy chủ. Hãy chạy scripts/start-server.ps1 trước.");
            }
            try {
                tls = TlsSupport.client(settings.certificate());
            } catch (GeneralSecurityException e) {
                throw new IOException(
                        "Không đọc được chứng chỉ máy chủ. Hãy kiểm tra cấu hình kết nối.", e);
            }
        }
        Socket connection = new Socket();
        SSLSocket socket = null;
        boolean ready = false;
        try {
            connection.setTcpNoDelay(true);
            connection.connect(
                    new InetSocketAddress(settings.host(), settings.port()),
                    Math.min(5000, settings.timeoutMillis()));
            socket =
                    (SSLSocket)
                            tls.getSocketFactory()
                                    .createSocket(
                                            connection, settings.host(), settings.port(), true);
            socket.setSoTimeout(settings.timeoutMillis());
            socket.setEnabledProtocols(new String[] {"TLSv1.3", "TLSv1.2"});
            SSLParameters parameters = socket.getSSLParameters();
            parameters.setEndpointIdentificationAlgorithm("HTTPS");
            socket.setSSLParameters(parameters);
            socket.startHandshake();
            ready = true;
            return socket;
        } catch (SSLHandshakeException e) {
            throw new IOException(
                    "Không xác minh được máy chủ. Kiểm tra tên máy chủ và chứng chỉ TLS.", e);
        } catch (ConnectException e) {
            throw new IOException(
                    "Không kết nối được máy chủ. Hãy khởi động server và kiểm tra địa chỉ/cổng.",
                    e);
        } catch (SocketTimeoutException e) {
            throw new IOException("Máy chủ phản hồi quá lâu. Vui lòng thử lại.", e);
        } finally {
            if (!ready) {
                if (socket != null)
                    try {
                        socket.close();
                    } catch (IOException ignored) {
                    }
                try {
                    connection.close();
                } catch (IOException ignored) {
                }
            }
        }
    }

    static boolean validRoom(RoomInfo room) {
        return room != null
                && room.id() > 0
                && room.hostId() > 0
                && room.name() != null
                && !room.name().isBlank()
                && room.code() != null
                && room.createdAt() != null
                && room.status() != null
                && Set.of("CHO", "DANG_HOAT_DONG", "DA_DONG").contains(room.status())
                && room.people() >= 0
                && room.participants().stream()
                        .allMatch(
                                person ->
                                        person.userId() > 0
                                                && person.displayName() != null
                                                && Set.of("CHU_PHONG", "THANH_VIEN")
                                                        .contains(person.role()));
    }

    private record Settings(String host, int port, Path certificate, int timeoutMillis, String webPort) {
        static Settings load() throws IOException {
            Properties properties = new Properties();
            Path path =
                    Path.of(
                            System.getProperty(
                                    "mmr.client.config", "config/auth-client.properties"));
            if (Files.isRegularFile(path)) {
                try (Reader reader = Files.newBufferedReader(path, StandardCharsets.UTF_8)) {
                    properties.load(reader);
                }
            }
            try {
                String host = value(properties, "auth.host", "MMR_AUTH_HOST", "localhost");
                int port =
                        Integer.parseInt(value(properties, "auth.port", "MMR_AUTH_PORT", "8443"));
                int timeout =
                        Integer.parseInt(
                                value(
                                        properties,
                                        "auth.timeoutMillis",
                                        "MMR_AUTH_TIMEOUT_MILLIS",
                                        "15000"));
                if (host.isBlank()
                        || port < 1
                        || port > 65535
                        || timeout < 1000
                        || timeout > 60000) {
                    throw new IllegalArgumentException("Invalid client settings");
                }
                return new Settings(
                        host,
                        port,
                        Path.of(
                                value(
                                        properties,
                                        "auth.certificate",
                                        "MMR_AUTH_CERTIFICATE",
                                        "config/auth-server.cer")),
                        timeout,
                        value(properties, "web.port", "MMR_WEB_PORT", "9443"));
            } catch (IllegalArgumentException e) {
                throw new IOException(
                        "Cấu hình máy chủ không hợp lệ. Kiểm tra config/auth-client.properties.",
                        e);
            }
        }

        private static String value(
                Properties properties, String key, String env, String fallback) {
            String override = System.getenv(env);
            return override != null ? override : properties.getProperty(key, fallback);
        }
    }
}
