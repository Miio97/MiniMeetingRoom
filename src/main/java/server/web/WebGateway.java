package server.web;

import common.signaling.SignalWire;
import server.AuthServer;
import server.api.ApiRouter;
import server.api.ApiServer;
import server.api.middleware.WebOrigins;
import server.api.websocket.WebSignalServer;
import server.auth.SessionValidator;
import server.config.ServerConfig;
import server.filetransfer.*;
import server.meeting.RoomService;
import server.signalingapi.SignalingServer;

import javax.net.ssl.SSLContext;
import java.net.InetSocketAddress;
import java.nio.file.Path;

/** Starts the shared HTTPS and WSS endpoints alongside the desktop file transport. */
public final class WebGateway implements AutoCloseable {
    private final ApiServer api;
    private final WebSignalServer socket;
    private final FileTransferServer files;
    private final java.util.concurrent.atomic.AtomicBoolean closed = new java.util.concurrent.atomic.AtomicBoolean();
    private WebGateway(ApiServer api, WebSignalServer socket, FileTransferServer files) {
        this.api = api; this.socket = socket; this.files = files;
    }
    public static WebGateway create(SSLContext tls, AuthServer.Handler authentication,
            RoomService rooms, SignalingServer signaling, LegacyFileCleanup storage,
            TransferConfig transfers) throws Exception {
        if (!Boolean.parseBoolean(ServerConfig.get("web.enabled", "true"))) return null;
        SSLContext webTls = tls;
        String webKeystore = ServerConfig.get("web.keystore", "");
        if (!webKeystore.isBlank()) {
            char[] password = ServerConfig.get("web.keystore.password", "changeit-web-local-only").toCharArray();
            try { webTls = common.auth.TlsSupport.server(Path.of(webKeystore), password); }
            finally { java.util.Arrays.fill(password, '\0'); }
        }
        var origins = new WebOrigins(ServerConfig.get("web.origins", "https://localhost:9443,http://localhost:8080"));
        String bind = ServerConfig.get("web.bind", "127.0.0.1");
        int wsPort = ServerConfig.getInt("web.ws.port", 9444);
        FileTransferServer files = null;
        ApiServer api = null;
        WebSignalServer socket = null;
        try {
            if (storage.service() != null) {
                storage.repository().roomSessionGate(rooms::isCurrentRoomSession);
                rooms.fileListing((user, room) -> {
                    var result = new java.util.ArrayList<common.filetransfer.FileMetadata>();
                    long after = 0;
                    while (true) {
                        var page = storage.repository().list(user, room, after);
                        if (page.isEmpty()) return java.util.List.copyOf(result);
                        result.addAll(page);
                        after = page.getLast().id();
                    }
                });
                storage.service().onChanged(rooms::filesChanged);
                files = new FileTransferServer(tls, transfers, storage.repository(), storage.storage(), storage.service());
            }
            socket = new WebSignalServer(webTls, new InetSocketAddress(bind, wsPort), signaling, origins,
                    ServerConfig.getInt("signaling.maxBytes", SignalWire.DEFAULT_MAX_BYTES));
            var router = new ApiRouter(authentication, new SessionValidator(), rooms, new server.rooms.RoomService(),
                    storage.service(), ServerConfig.get("web.signaling.url", "wss://localhost:" + wsPort + "/signaling"));
            var assets = new StaticFileHandler(Path.of(ServerConfig.get("web.static.root", "web_client/build/web")));
            api = new ApiServer(webTls, new InetSocketAddress(bind, ServerConfig.getInt("web.port", 9443)),
                    origins, router, assets);
            return new WebGateway(api, socket, files);
        } catch (Exception failure) {
            if (api != null) api.close();
            if (socket != null) socket.close();
            if (files != null) files.close();
            throw failure;
        }
    }
    public void start() throws Exception {
        socket.startAndAwait();
        if (files != null) files.start();
        api.start();
        System.out.println("MMR_WEB_READY https=" + api.port() + " wss=" + socket.getPort());
    }
    @Override public void close() {
        if (!closed.compareAndSet(false, true)) return;
        api.close(); socket.close();
        if (files != null) {
            try { files.close(); } catch (java.io.IOException ignored) {}
        }
    }
}
