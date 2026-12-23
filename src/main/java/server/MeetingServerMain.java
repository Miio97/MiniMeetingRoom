package server;

import com.google.gson.Gson;

import common.auth.TlsSupport;

import server.auth.AuthService;
import server.auth.SessionValidator;
import server.config.MeetingSecrets;
import server.config.ServerConfig;
import server.meeting.RoomRepository;
import server.meeting.RoomService;
import server.signalingapi.MeetingHandler;
import server.signalingapi.SignalingServer;

import java.net.InetSocketAddress;
import java.nio.file.Path;
import java.time.Clock;
import java.util.concurrent.atomic.AtomicReference;

/** Combined auth + meeting control JVM. No implicit migrations. */
public final class MeetingServerMain {
    private MeetingServerMain() {}

    public static void main(String[] args) {
        try {
            MeetingSecrets secrets = MeetingSecrets.load();
            AtomicReference<SignalingServer> signalingReference = new AtomicReference<>();
            AtomicReference<server.media.MediaCluster> videoReference = new AtomicReference<>();
            AtomicReference<MeetingHandler> handlerReference = new AtomicReference<>();
            Gson json = new Gson();
            RoomRepository roomRepository = new RoomRepository();
            var transferConfig = server.filetransfer.TransferConfig.load();
            // A second backend must fail before rooms.start() reconciles the active server's rooms.
            try (var legacyFiles =
                         new server.filetransfer.LegacyFileCleanup(transferConfig, secrets.instanceId());
                    RoomService rooms =
                    new RoomService(
                            roomRepository,
                            Clock.systemUTC(),
                            secrets.instanceId(),
                            secrets.receiptKey(),
                            event -> {
                                SignalingServer server = signalingReference.get();
                                var video = videoReference.get();
                                if (video != null) video.roomEvent(event);
                                var handler = handlerReference.get();
                                if (handler != null && !"ADMISSION_CHANGED".equals(event.type())) handler.catalogChanged();
                                if (server != null)
                                    server.event(
                                            event.recipientConnectionId(),
                                            event.type(),
                                            event.roomId(),
                                            event.revision(),
                                            json.toJsonTree(event.body()).getAsJsonObject());
                            })) {
                rooms.start(); // Preflight/reconcile only; never creates tables.
                if (transferConfig.enabled()) {
                    try (var connection = server.database.DatabaseConnection.getConnection();
                            var statement = connection.createStatement()) {
                        statement
                                .executeQuery(
                                        "SELECT Transfer_Id, Ma_Tep, Ma_Tin_Nhan,"
                                                + " Duong_Dan_Luu_Tru FROM Tep_Dinh_Kem WHERE 1=0")
                                .close();
                        statement
                                .executeQuery(
                                        "SELECT Ma_Tin_Nhan, Ma_Phong, Ma_Nguoi_Gui,"
                                                + " Loai_Tin_Nhan, Ngay_Xoa FROM Tin_Nhan WHERE"
                                                + " 1=0")
                                .close();
                    }
                }
                char[] password =
                        ServerConfig.get("auth.keystorePassword", "changeit-local-only")
                                .toCharArray();
                javax.net.ssl.SSLContext tls;
                try {
                    tls =
                            TlsSupport.server(
                                    Path.of(
                                            ServerConfig.get(
                                                    "auth.keystore", "config/auth-dev.p12")),
                                    password);
                } finally {
                    java.util.Arrays.fill(password, '\0');
                }
                try (var video = new server.media.MediaCluster(rooms);
                        var meetingHandler = new MeetingHandler(rooms, video);
                        SignalingServer signaling =
                                new SignalingServer(
                                        tls,
                                        new InetSocketAddress(
                                                ServerConfig.get("signaling.bind", "127.0.0.1"),
                                                ServerConfig.getInt("signaling.port", 8444)),
                                        new SessionValidator(),
                                        meetingHandler,
                                        rooms.serverEpoch(),
                                        new SignalingServer.Options(
                                                ServerConfig.getInt(
                                                        "signaling.maxBytes",
                                                        common.signaling.SignalWire
                                                                .DEFAULT_MAX_BYTES),
                                                ServerConfig.getInt(
                                                        "signaling.requestsPerSecond", 50)))) {
                    signalingReference.set(signaling);
                    videoReference.set(video);
                    handlerReference.set(meetingHandler);
                    meetingHandler.startAdmin(signaling, ServerConfig.get("monitor.alert.email", ""));
                    AuthService auth =
                            new AuthService(
                                    hash -> {
                                        signaling.revokeSession(hash);
                                        rooms.revokeSession(hash);
                                    });
                    auth.accountFeatures(rooms.inbox(), rooms.avatars());
                    var authRooms = new server.rooms.RoomService(true);
                    authRooms.legacyOwner(secrets.instanceId());
                    try (var contentCleanup =
                                    new server.meeting.ImmediateRoomCleanup(
                                            rooms.connectionProvider(),
                                            secrets.instanceId(),
                                            legacyFiles::clean,
                                            legacyFiles::pending,
                                            meetingHandler::catalogChanged);
                            AuthServer authServer =
                                    new AuthServer(
                                            tls,
                                            new InetSocketAddress(
                                                    ServerConfig.get("auth.bind", "127.0.0.1"),
                                                    ServerConfig.getInt("auth.port", 8443)),
                                            new ApplicationService(auth, authRooms)::handle,
                                            rooms);
                            var web = server.web.WebGateway.create(tls, auth::handle, rooms,
                                    signaling, legacyFiles, transferConfig)) {
                        roomRepository.setReopenGuard(contentCleanup);
                        authRooms.setReopenGuard(contentCleanup);
                        meetingHandler.cleanupStatus(contentCleanup::isPending);
                        rooms.onRoomClosed(contentCleanup::request);
                        authRooms.onChanged(
                                () -> {
                                    contentCleanup.request(0);
                                    meetingHandler.catalogChanged();
                                });
                        contentCleanup.start();
                        Thread shutdown =
                                new Thread(
                                        () -> {
                                            if (web != null) web.close();
                                            try {
                                                signaling.close();
                                            } finally {
                                                try {
                                                    authServer.close();
                                                } catch (java.io.IOException failure) {
                                                } finally {
                                                    contentCleanup.close();
                                                    try {
                                                        rooms.close();
                                                    } finally {
                                                        legacyFiles.close();
                                                        video.close();
                                                        server.database.DatabaseConnection.close();
                                                    }
                                                }
                                            }
                                        },
                                        "meeting-shutdown");
                        Runtime.getRuntime().addShutdownHook(shutdown);
                        try {
                            authServer.start();
                            signaling.start();
                            if (web != null) web.start();
                            System.out.println("MMR_MEETING_SERVER_READY");
                            signaling.awaitTermination();
                        } finally {
                            try {
                                Runtime.getRuntime().removeShutdownHook(shutdown);
                            } catch (IllegalStateException stopping) {
                            }
                        }
                    }
                }
            }
        } catch (Exception failure) {
            if (failure instanceof common.filetransfer.TransferException transfer
                    && "STORAGE_IN_USE".equals(transfer.code())) {
                System.err.println(
                        "MMR_MEETING_STARTUP_FAILED: STORAGE_IN_USE. Thư mục lưu tệp đang được sử dụng."
                                + " Chỉ chạy một backend (BackendMain, server.Main hoặc AuthServer)."
                                + " Dừng backend cũ trước khi chạy lại. Không xóa tệp .lock.");
                throw new IllegalStateException("STORAGE_IN_USE", failure);
            }
            System.err.println(
                    "MMR_MEETING_STARTUP_FAILED: check reviewed schema, server configuration"
                            + " and ports.");
            failure.printStackTrace(System.err);
            throw new IllegalStateException("MEETING_STARTUP_FAILED");
        } finally {
            server.database.DatabaseConnection.close();
        }
    }
}
