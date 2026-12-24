package server.signalingapi;

import org.junit.jupiter.api.Test;
import common.signaling.SignalException;
import static org.junit.jupiter.api.Assertions.*;

class RecordingPermissionsTest {
    @Test void catchUpGrantIsRoomScopedAndRevocationSurvivesResync() throws Exception {
        var state = new RecordingPermissions();
        assertFalse(state.snapshot("a").get("catchUp").getAsBoolean());
        assertThrows(SignalException.class, () ->
                state.apply("a", "g", "guest", false, "RECORDING_CATCHUP", null, true));
        var first = state.apply("a", "h", "host", true, "RECORDING_CATCHUP", null, true);
        assertTrue(first.get("catchUp").getAsBoolean());
        assertFalse(state.snapshot("b").get("catchUp").getAsBoolean());
        assertThrows(SignalException.class, () ->
                state.apply("a", "g", "guest", false, "RECORDING_START", null, false));
        state.connectionRemoved("a", "h", null);
        assertTrue(state.snapshot("a").get("catchUp").getAsBoolean());
        state.apply("a", "g", "guest", true, "RECORDING_CATCHUP", null, false);
        var again = state.apply("a", "g", "guest", true, "RECORDING_CATCHUP", null, true);
        assertNotEquals(first.get("catchUpEpoch"), again.get("catchUpEpoch"));
        state.removeRoom("a");
        assertFalse(state.snapshot("a").get("catchUp").getAsBoolean());
    }

    @Test void pauseResumeAndRevocationWhilePaused() throws Exception {
        var state = new RecordingPermissions();
        state.apply("r", "g", "guest", false, "RECORDING_REQUEST", null, false);
        state.apply("r", "h", "host", true, "RECORDING_PERMISSION", "guest", true);
        state.apply("r", "g", "guest", false, "RECORDING_START", null, false);
        var paused = state.apply("r", "g", "guest", false, "RECORDING_PAUSE", null, false);
        assertTrue(paused.getAsJsonArray("active").isEmpty());
        assertEquals("guest", paused.getAsJsonArray("paused").get(0).getAsString());
        var resumed = state.apply("r", "g", "guest", false, "RECORDING_RESUME", null, false);
        assertEquals(1, resumed.getAsJsonArray("active").size());
        assertTrue(resumed.getAsJsonArray("paused").isEmpty());
        state.apply("r", "g", "guest", false, "RECORDING_PAUSE", null, false);
        var revoked = state.apply("r", "h", "host", true, "RECORDING_PERMISSION", "guest", false);
        assertTrue(revoked.getAsJsonArray("paused").isEmpty());
        assertThrows(SignalException.class, () -> state.apply("r", "g", "guest", false, "RECORDING_RESUME", null, false));
    }

    @Test void grantsRevocationIndependentRecordersAndReconnect() throws Exception {
        var state = new RecordingPermissions();
        state.apply("r", "guest", "p", false, "RECORDING_REQUEST", null, false);
        assertThrows(SignalException.class, () -> state.apply("r", "guest", "p", false, "RECORDING_START", null, false));
        assertThrows(SignalException.class, () -> state.apply("r", "guest", "p", false, "RECORDING_PERMISSION", "p", true));
        state.apply("r", "host", "h", true, "RECORDING_PERMISSION", "p", true);
        state.apply("r", "guest", "p", false, "RECORDING_START", null, false);
        var both = state.apply("r", "host", "h", true, "RECORDING_START", null, false);
        assertEquals(2, both.getAsJsonArray("active").size());
        assertEquals(2, state.snapshot("r").getAsJsonArray("active").size(), "Late join snapshot");
        var revoked = state.apply("r", "host", "h", true, "RECORDING_PERMISSION", "p", false);
        assertEquals(1, revoked.getAsJsonArray("active").size());
        assertEquals(0, revoked.getAsJsonArray("allowed").size());
        state.connectionRemoved("r", "guest", null);
        assertThrows(SignalException.class, () -> state.apply("r", "new-connection", "p", false, "RECORDING_START", null, false));
        assertThrows(SignalException.class, () -> state.apply("another-room", "host", "h", true, "RECORDING_PERMISSION", "p", true));
        state.removeRoom("r");
        assertEquals(0, state.snapshot("r").getAsJsonArray("active").size());
    }
    @Test void disconnectClearsGrantRequestAndActiveState() throws Exception {
        var state = new RecordingPermissions();
        state.apply("r", "g", "guest", false, "RECORDING_REQUEST", null, false);
        state.apply("r", "h", "host", true, "RECORDING_PERMISSION", "guest", true);
        state.apply("r", "g", "guest", false, "RECORDING_START", null, false);
        assertTrue(state.connectionRemoved("r", "g", null));
        for (String field : java.util.List.of("requested", "allowed", "active", "paused")) assertTrue(state.snapshot("r").getAsJsonArray(field).isEmpty());
    }

    @Test void onlyReservedSessionRetainsGrantAndRevocationEndsTheOldRecording() throws Exception {
        var state = new RecordingPermissions();
        state.apply("r", "g", "guest", false, "RECORDING_SYNC", null, false);
        state.apply("r", "h", "host", true, "RECORDING_PERMISSION", "guest", true);
        state.apply("r", "g", "guest", false, "RECORDING_START", null, false);
        assertTrue(state.connectionRemoved("r", "g", "g"));
        var waiting = state.snapshot("r");
        assertTrue(waiting.getAsJsonArray("active").isEmpty());
        assertEquals(waiting.get("allowed"), waiting.get("paused"));
        state.connectionRemoved("r", "g", "new");
        var back = state.apply("r", "new", "guest", false, "RECORDING_RESUME", null, false);
        assertEquals("guest", back.getAsJsonArray("active").get(0).getAsString());
        state.connectionRemoved("r", "new", "new");
        state.apply("r", "h", "host", true, "RECORDING_PERMISSION", "guest", false);
        state.connectionRemoved("r", "new", "again");
        assertThrows(SignalException.class, () -> state.apply("r", "again", "guest", false, "RECORDING_RESUME", null, false));
        state.apply("r", "h", "host", true, "RECORDING_PERMISSION", "guest", true);
        assertThrows(SignalException.class, () -> state.apply("r", "again", "guest", false, "RECORDING_RESUME", null, false));
        state.connectionRemoved("r", "again", null);
        assertThrows(SignalException.class, () -> state.apply("r", "device", "guest", false, "RECORDING_START", null, false));
    }
}
