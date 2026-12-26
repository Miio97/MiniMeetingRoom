package server.media;

import com.google.gson.JsonObject;

import common.meeting.RoomEvent;
import common.signaling.*;

import server.config.ServerConfig;
import server.meeting.RoomService;
import server.signalingapi.SignalingServer;

import java.util.*;

/** Each SFU has its own source revision, participants and renewable leases. */
public final class MediaCluster implements MediaControl, AutoCloseable {
    private final RoomService rooms;
    private final Map<String, VideoCoordinator> nodes = new LinkedHashMap<>();
    private final List<VideoServiceProcess> services = new ArrayList<>();
    private boolean closed;

    public MediaCluster(RoomService rooms) throws Exception {
        this(rooms, ServerConfig::get);
    }

    public MediaCluster(
            RoomService rooms, java.util.function.BiFunction<String, String, String> config)
            throws Exception {
        this.rooms = rooms;
        try {
            String mode =
                    config.apply("media.mode", System.getProperty("mmr.media.mode", "embedded"));
            if ("embedded".equals(mode)) {
                add("sfu-01", VideoServiceProcess.embedded());
            } else if ("external".equals(mode)) {
                String singleUrl = config.apply("media.control.url", "");
                if (!singleUrl.isBlank() && config.apply("media.sfu-01.url", "").isBlank()) {
                    String primary = config.apply("media.primary", "sfu-01");
                    add(
                            primary,
                            VideoServiceProcess.external(
                                    primary, singleUrl, config.apply("media.control.secret", ""),
                                    config.apply("media.control.certificate", "")));
                } else {
                    for (String id : List.of("sfu-01", "sfu-02")) {
                        String prefix = "media." + id;
                        String url =
                                config.apply(
                                        prefix + ".url",
                                        "http://127.0.0.1:" + (id.endsWith("1") ? 8767 : 8768));
                        add(
                                id,
                                VideoServiceProcess.external(
                                        id, url, config.apply(prefix + ".secret", ""),
                                        config.apply(prefix + ".certificate", "")));
                    }
                }
            } else throw new IllegalArgumentException("INVALID_MEDIA_MODE");
            if (Boolean.parseBoolean(config.apply("monitor.turn.local", "false")))
                rooms.fleet().turnOnBackend();
            rooms.fleet().configureLocalLoadBypass(
                    Boolean.parseBoolean(config.apply("media.ignore.local.load", "false").strip()));
        } catch (Exception failure) {
            close();
            throw failure;
        }
    }

    private void add(String id, VideoServiceProcess process) {
        services.add(process);
        var node = new VideoCoordinator(rooms, process.client());
        nodes.put(id, node);
        rooms.fleet().register(id, process.client().local(), node::healthy, node::activeStreams);
    }

    public JsonObject handle(SignalingServer.Connection connection, SignalMessage request)
            throws Exception {
        var node = nodes.get(rooms.fleet().route(request.roomId()));
        if (node == null) throw new SignalException("SFU_UNAVAILABLE");
        return node.handle(connection, request);
    }

    // Only the coordinator owning a connection sends control messages to its engine.
    public void validated(SignalingServer.Connection c) {
        nodes.values().forEach(n -> n.validated(c));
    }

    public void revoke(String id) {
        nodes.values().forEach(n -> n.revoke(id));
    }

    public void roomEvent(RoomEvent event) {
        nodes.values().forEach(n -> n.roomEvent(event));
    }

    public void stopParticipant(String roomId, String participant, String kind) {
        var node = nodes.get(rooms.fleet().route(roomId));
        if (node != null) node.stopParticipant(roomId, participant, kind);
    }

    public synchronized void close() {
        if (closed) return;
        closed = true;
        nodes.values().forEach(VideoCoordinator::close);
        services.forEach(VideoServiceProcess::close);
    }
}
