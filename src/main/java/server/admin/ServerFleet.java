package server.admin;

import com.google.gson.JsonObject;

import common.meeting.RoomType;

import server.meeting.RoomException;

import java.util.*;
import java.util.function.BooleanSupplier;

/** One backend owns the live routing table. Only room openings select an SFU. */
public final class ServerFleet {
    public static final List<String> IDS = List.of("backend", "sfu-01", "sfu-02", "stun");
    private final Map<String, Node> nodes = new LinkedHashMap<>();
    private final Map<String, Node> routes = new HashMap<>();
    private boolean configured;

    private static final class Node {
        final String id;
        boolean manual, automatic, local, ignoreLoad;
        int rooms, pending;
        double load;
        long last, revision;
        BooleanSupplier healthy;
        java.util.function.IntSupplier streams;

        Node(String id) {
            this.id = id;
        }

        boolean pausedByLoad() {
            return automatic && !ignoreLoad;
        }

        boolean available() {
            return !manual
                    && !pausedByLoad()
                    && (healthy == null
                            || healthy.getAsBoolean() && System.currentTimeMillis() - last < 20000);
        }

        boolean acceptsNewRooms() {
            return healthy != null && available() && (ignoreLoad || load < 80);
        }
    }

    public ServerFleet() {
        for (String id : IDS) nodes.put(id, new Node(id));
    }

    public synchronized void turnOnBackend() {
        nodes.get("stun").local = true;
    }

    public synchronized void register(String id, boolean local, BooleanSupplier healthy) {
        register(id, local, healthy, null);
    }

    public synchronized void register(String id, boolean local, BooleanSupplier healthy,
            java.util.function.IntSupplier streams) {
        Node node = nodes.get(id);
        node.healthy = healthy;
        node.streams = streams;
        node.local = local;
        configured = true;
        if (!local) configureLocalLoadBypass(false);
    }

    /** Opt in only after registering all engines. Never bypass a remote SFU or STUN. */
    public synchronized void configureLocalLoadBypass(boolean enabled) {
        boolean localOnly = enabled && configured
                && nodes.values().stream().noneMatch(n -> n.healthy != null && !n.local);
        for (Node node : nodes.values()) {
            node.ignoreLoad = localOnly && !node.id.equals("stun") && (node.local || node.id.equals("backend"));
        }
    }

    synchronized void manual(String id, boolean paused, long revision) {
        var node = nodes.get(id);
        node.manual = paused;
        node.revision = revision;
    }

    public synchronized boolean backendAllowed() {
        return nodes.get("backend").available();
    }

    public synchronized boolean iceAllowed() {
        return nodes.get("stun").available();
    }

    public synchronized void record(String id, JsonObject data) {
        if (!nodes.containsKey(id) || !data.has("cpu") || !data.has("ram") || !data.has("disk"))
            throw new IllegalArgumentException("INCOMPLETE_MONITOR");
        HostMonitor.record(id, data);
        sample(id, HostMonitor.hosts().getAsJsonObject(id));
    }

    synchronized void sample(String id, JsonObject data) {
        Node node = nodes.get(id);
        if (node == null
                || !data.has("time")
                || !data.has("cpu")
                || !data.has("ram")
                || !data.has("disk")) return;
        long time = data.get("time").getAsLong();
        if (time < node.last || time <= System.currentTimeMillis() - 20000) return;
        double peak =
                Math.max(
                        data.get("cpu").getAsDouble(),
                        Math.max(data.get("ram").getAsDouble(), data.get("disk").getAsDouble()));
        boolean complete = true;
        for (String direction : List.of("up", "down")) {
            if (!data.has(direction + "Limit") || data.get(direction + "Limit").getAsDouble() <= 0)
                continue;
            if (!data.has(direction)) {
                complete = false;
                continue;
            }
            peak =
                    Math.max(
                            peak,
                            100
                                    * data.get(direction).getAsDouble()
                                    / data.get(direction + "Limit").getAsDouble());
        }
        node.last = time;
        node.load = peak;
        if (peak >= 92) node.automatic = true;
        else if (complete && peak <= 80) node.automatic = false;
        if (id.equals("backend"))
            for (Node local : nodes.values()) if (local.local) sample(local.id, data);
    }

    public synchronized JsonObject status() {
        var out = HostMonitor.hosts();
        for (Node node : nodes.values()) {
            var s = out.getAsJsonObject(node.local ? "backend" : node.id);
            s = s == null ? new JsonObject() : s.deepCopy();
            if (node.id.equals("stun") && node.local) s.addProperty("sharedWithBackend", true);
            s.addProperty("manual", node.manual);
            s.addProperty("revision", node.revision);
            s.addProperty("automatic", node.pausedByLoad());
            s.addProperty(
                    "available",
                    node.available() && (!node.id.startsWith("sfu-") || node.healthy != null));
            s.addProperty("peak", node.load);
            if (node.id.startsWith("sfu-")) {
                s.addProperty("configured", node.healthy != null);
                s.addProperty("engine", node.healthy != null && node.healthy.getAsBoolean());
                s.addProperty("newRooms", node.acceptsNewRooms());
                s.addProperty("assigned", node.rooms);
                if (node.streams != null) {
                    int count = node.streams.getAsInt();
                    if (count >= 0) s.addProperty("streams", count);
                    else s.remove("streams");
                }
            }
            out.add(node.id, s);
        }
        return out;
    }

    public synchronized void requireJoin(String room) {
        if (!backendAllowed()) throw new RoomException("BACKEND_DRAINING");
        Node node = routes.get(room);
        if (node != null && !node.available()) throw new RoomException("SFU_DRAINING");
    }

    public synchronized String route(String room) {
        Node node = routes.get(room);
        return node == null ? null : node.id;
    }

    public synchronized void release(String room) {
        Node node = routes.remove(room);
        if (node != null) node.rooms--;
    }

    public Opening opening() {
        return new Opening();
    }

    /**
     * Count in-flight DB transactions so concurrent openings do not all pick the same idle node.
     */
    public final class Opening implements AutoCloseable {
        private Node selected;

        public String choose(RoomType type) {
            synchronized (ServerFleet.this) {
                if (selected != null) return selected.id;
                if (!backendAllowed()) throw new RoomException("BACKEND_DRAINING");
                if (type == RoomType.PERSONAL) return null;
                if (!configured) return null; // isolated RoomService without a media cluster
                selected =
                        nodes.values().stream()
                                .filter(Node::acceptsNewRooms)
                                .min(
                                        Comparator.comparingDouble((Node n) -> n.load)
                                                .thenComparingInt(n -> n.rooms + n.pending))
                                .orElseThrow(() -> new RoomException("SFU_UNAVAILABLE"));
                selected.pending++;
                return selected.id;
            }
        }

        // A concurrent retry must follow the allocation committed by the original transaction.
        public void restore(String id) {
            synchronized (ServerFleet.this) {
                close();
                selected = nodes.get(id);
                if (selected == null || selected.healthy == null)
                    throw new RoomException("SFU_UNAVAILABLE");
                selected.pending++;
            }
        }

        public void commit(String room) {
            synchronized (ServerFleet.this) {
                if (selected != null && routes.putIfAbsent(room, selected) == null)
                    selected.rooms++;
                close();
            }
        }

        @Override
        public void close() {
            synchronized (ServerFleet.this) {
                if (selected != null) {
                    selected.pending--;
                    selected = null;
                }
            }
        }
    }
}
