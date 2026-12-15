package server.signalingapi;

import org.junit.jupiter.api.Test;
import common.signaling.SignalException;
import static org.junit.jupiter.api.Assertions.*;

class RecordingPermissionsTest {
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
        state.disconnect("guest");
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
        assertEquals(java.util.List.of("r"), state.disconnect("g"));
        for (String field : java.util.List.of("requested", "allowed", "active")) assertTrue(state.snapshot("r").getAsJsonArray(field).isEmpty());
    }
}
