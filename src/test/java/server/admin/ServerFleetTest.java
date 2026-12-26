package server.admin;

import static org.junit.jupiter.api.Assertions.*;

import com.google.gson.JsonObject;

import common.meeting.RoomType;

import org.junit.jupiter.api.Test;

import server.meeting.RoomException;

class ServerFleetTest {
    @Test
    void reclaimableLinuxCacheDoesNotStopRoomAdmission() {
        var memory = java.util.List.of(
                "MemTotal:        1951684 kB",
                "MemFree:           99788 kB",
                "MemAvailable:     803500 kB");
        long total = 1951684L * 1024;
        long free = 99788L * 1024;
        var data = new JsonObject();
        data.addProperty("time", System.currentTimeMillis());
        data.addProperty("cpu", 1);
        data.addProperty("disk", 32);
        data.addProperty("ram", HostMonitor.ramPercent(total, free, memory));
        assertEquals(58.83, data.get("ram").getAsDouble(), 0.01);
        fleet.sample("backend", data);
        assertTrue(fleet.backendAllowed());

        var pressure = java.util.List.of("MemTotal: 1951684 kB", "MemAvailable: 105000 kB");
        data.addProperty("ram", HostMonitor.ramPercent(total, free, pressure));
        fleet.sample("backend", data);
        assertFalse(fleet.backendAllowed());
    }

    @Test
    void usesJvmMemoryWhenLinuxDataIsMissingInvalidOrForAnotherMemoryLimit() {
        for (String available : new String[] {"", "invalid kB", "9999 kB", "-1 kB", "200 B"}) {
            assertEquals(75.0, HostMonitor.ramPercent(4096, 1024,
                    java.util.List.of("MemTotal: 4 kB", "MemAvailable: " + available)));
        }
        assertEquals(75.0, HostMonitor.ramPercent(4096, 1024, java.util.List.of()));
        assertEquals(75.0, HostMonitor.ramPercent(4096, 1024,
                java.util.List.of("MemTotal: 8 kB", "MemAvailable: 3 kB")));
        assertEquals(100.0, HostMonitor.ramPercent(4096, 1024,
                java.util.List.of("MemTotal: 4 kB", "MemAvailable: 0 kB")));
    }

    @Test
    void reportsLiveStreamsAndSumsTurnAllocationsWithoutInventingZeros() {
        fleet.register("sfu-01", false, () -> true, () -> 11);
        assertEquals(11, fleet.status().getAsJsonObject("sfu-01").get("streams").getAsInt());
        assertEquals(7, HostMonitor.allocations("""
                # TYPE turn_total_allocations gauge
                turn_total_allocations{type="TCP"} 3.0
                turn_total_allocations{type="UDP"} 4
                turn_total_allocations_old 88
                """));
        assertEquals(0, HostMonitor.allocations("turn_total_allocations 0"));
        assertEquals(-1, HostMonitor.allocations("turn_total_allocations NaN"));
        assertEquals(-1, HostMonitor.allocations("other 14"));
    }

    private final ServerFleet fleet = new ServerFleet();

    private void sample(String id, double load) {
        var s = new JsonObject();
        s.addProperty("time", System.currentTimeMillis());
        s.addProperty("ram", 30);
        s.addProperty("disk", 15);
        s.addProperty("cpu", load);
        fleet.sample(id, s);
    }

    @Test void singleSfuAndSharedTurnUseOnlyTwoHostSamples() {
        fleet.register("sfu-01", false, () -> true);
        fleet.turnOnBackend();
        sample("sfu-01", 15);
        sample("backend", 50);
        assertFalse(fleet.status().getAsJsonObject("sfu-02").get("configured").getAsBoolean());
        assertTrue(fleet.status().getAsJsonObject("stun").get("sharedWithBackend").getAsBoolean());
        try (var opening = fleet.opening()) {
            assertEquals("sfu-01", opening.choose(RoomType.MEETING));
        }
        sample("backend", 94);
        assertFalse(fleet.iceAllowed());
        sample("backend", 65);
        assertTrue(fleet.iceAllowed());
    }

    private void setup() {
        for (String id : new String[] {"sfu-01", "sfu-02"}) {
            fleet.register(id, false, () -> true);
            sample(id, 30);
        }
    }

    @Test
    void localTestKeepsRealMetricsAndRequiresAHealthyUnpausedEngine() {
        var running = new java.util.concurrent.atomic.AtomicBoolean(true);
        fleet.register("sfu-01", true, running::get);
        fleet.register("sfu-02", true, () -> false);
        var stats = new JsonObject();
        stats.addProperty("time", System.currentTimeMillis());
        stats.addProperty("cpu", 25);
        stats.addProperty("ram", 73);
        stats.addProperty("disk", 82.76);
        fleet.sample("backend", stats);
        try (var opening = fleet.opening()) {
            assertEquals("SFU_UNAVAILABLE", assertThrows(RoomException.class,
                    () -> opening.choose(RoomType.MEETING)).code());
        }
        fleet.configureLocalLoadBypass(true);
        var status = fleet.status().getAsJsonObject("sfu-01");
        assertTrue(status.get("newRooms").getAsBoolean());
        assertEquals(82.76, status.get("peak").getAsDouble());
        try (var opening = fleet.opening()) {
            assertEquals("sfu-01", opening.choose(RoomType.MEETING));
            opening.commit("local-room");
        }
        sample("backend", 98);
        assertTrue(fleet.backendAllowed());
        assertFalse(fleet.status().getAsJsonObject("backend").get("automatic").getAsBoolean());
        assertDoesNotThrow(() -> fleet.requireJoin("local-room"));
        fleet.manual("backend", true, 1);
        assertFalse(fleet.backendAllowed());
        fleet.manual("backend", false, 2);
        fleet.manual("sfu-01", true, 1);
        assertThrows(RoomException.class, () -> fleet.requireJoin("local-room"));
        fleet.manual("sfu-01", false, 2);
        running.set(false);
        try (var opening = fleet.opening()) {
            assertThrows(RoomException.class, () -> opening.choose(RoomType.MEETING));
        }
        fleet.configureLocalLoadBypass(false);
        assertFalse(fleet.backendAllowed());
    }

    @Test
    void localTestCannotBypassRemoteLimitsOrMissingHealthReports() {
        fleet.register("sfu-01", true, () -> true);
        fleet.configureLocalLoadBypass(true);
        try (var opening = fleet.opening()) {
            assertThrows(RoomException.class, () -> opening.choose(RoomType.MEETING));
        }
        sample("stun", 95);
        assertFalse(fleet.iceAllowed());
        fleet.register("sfu-02", false, () -> true);
        fleet.configureLocalLoadBypass(true);
        sample("backend", 85);
        sample("sfu-02", 85);
        try (var opening = fleet.opening()) {
            assertThrows(RoomException.class, () -> opening.choose(RoomType.MEETING));
        }
        sample("backend", 95);
        assertFalse(fleet.backendAllowed());
    }

    @Test
    void balancesReservationsAndKeepsAssignmentsUntilClose() {
        setup();
        try (var a = fleet.opening();
                var b = fleet.opening()) {
            assertEquals("sfu-01", a.choose(RoomType.MEETING));
            assertEquals("sfu-02", b.choose(RoomType.WEBINAR));
            a.commit("run-1");
        }
        sample("sfu-01", 90);
        sample("sfu-02", 80);
        assertEquals("sfu-01", fleet.route("run-1"));
        assertDoesNotThrow(() -> fleet.requireJoin("run-1"));
        try (var c = fleet.opening()) {
            assertThrows(RoomException.class, () -> c.choose(RoomType.SOCIAL));
            assertNull(c.choose(RoomType.PERSONAL));
        }
        fleet.release("run-1");
        assertNull(fleet.route("run-1"));
    }

    @Test
    void automaticRecoveryNeverUndoesManualDrain() {
        setup();
        try (var a = fleet.opening()) {
            a.choose(RoomType.MEETING);
            a.commit("run");
        }
        sample("sfu-01", 92);
        assertThrows(RoomException.class, () -> fleet.requireJoin("run"));
        sample("sfu-01", 81);
        assertThrows(RoomException.class, () -> fleet.requireJoin("run"));
        fleet.manual("sfu-01", true, 1);
        sample("sfu-01", 80);
        assertThrows(RoomException.class, () -> fleet.requireJoin("run"));
        fleet.manual("sfu-01", false, 1);
        assertDoesNotThrow(() -> fleet.requireJoin("run"));
        fleet.manual("backend", true, 1);
        assertThrows(RoomException.class, () -> fleet.requireJoin("personal"));
        fleet.manual("stun", true, 1);
        assertFalse(fleet.iceAllowed());
    }

    @Test
    void bandwidthTriggersDrainUntilAllMeasuredValuesRecover() {
        var sample = new JsonObject();
        sample.addProperty("time", System.currentTimeMillis());
        sample.addProperty("cpu", 3);
        sample.addProperty("ram", 40);
        sample.addProperty("disk", 15);
        sample.addProperty("downLimit", 1000);
        sample.addProperty("down", 920);
        sample.addProperty("upLimit", 100);
        sample.addProperty("up", 20);
        fleet.sample("stun", sample);
        assertFalse(fleet.iceAllowed());
        sample.addProperty("down", 800);
        sample.remove("up");
        fleet.sample("stun", sample);
        assertFalse(fleet.iceAllowed());
        sample.addProperty("up", 80);
        fleet.sample("stun", sample);
        assertTrue(fleet.iceAllowed());
        sample.addProperty("up", 92);
        fleet.sample("backend", sample);
        assertFalse(fleet.backendAllowed());
        assertThrows(RoomException.class, () -> fleet.opening().choose(RoomType.PERSONAL));
    }

    @Test
    void staleReportsDoNotResetAnAutomaticDrain() {
        sample("backend", 92);
        var old = new JsonObject();
        old.addProperty("time", System.currentTimeMillis() - 25_000);
        for (var metric : new String[] {"cpu", "ram", "disk"}) old.addProperty(metric, 20);
        fleet.sample("backend", old);
        assertFalse(fleet.backendAllowed());
        sample("backend", 80);
        assertTrue(fleet.backendAllowed());
    }

    @Test
    void manualBlockDoesNotMoveAnExistingRoomOrAcceptNewJoins() {
        setup();
        sample("sfu-01", 60);
        sample("sfu-02", 15);
        try (var opening = fleet.opening()) {
            assertEquals("sfu-02", opening.choose(RoomType.CLASSROOM));
            opening.commit("a");
        }
        fleet.manual("sfu-02", true, 1);
        assertThrows(RoomException.class, () -> fleet.requireJoin("a"));
        try (var opening = fleet.opening()) {
            assertEquals("sfu-01", opening.choose(RoomType.MEETING));
        }
        assertEquals("sfu-02", fleet.route("a"));
    }

    @Test
    void missingMetricsOrUnreachableEngineCannotTakeRooms() {
        fleet.register("sfu-01", false, () -> false);
        fleet.register("sfu-02", false, () -> true);
        sample("sfu-01", 10);
        try (var ticket = fleet.opening()) {
            assertThrows(RoomException.class, () -> ticket.choose(RoomType.CLASSROOM));
        }
    }
}
