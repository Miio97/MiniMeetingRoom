package client.assistant;

import common.chat.ChatMessage;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static client.assistant.Assistant.Action.*;

class AssistantTest {
    @Test void voiceExamples() throws Exception {
        var cases = java.nio.file.Files.readAllLines(java.nio.file.Path.of("web_client/test/voice_cases.txt"));
        int missed = 0, falseAlerts = 0;
        for (var row : cases) {
            var fields = row.split("[|]");
            boolean actual = fields[0].equals("name")
                    ? Assistant.spokenName(fields[3], fields[2])
                    : Assistant.spokenShare(fields[3], fields[0].equals("own"));
            if (actual != fields[1].equals("1")) {
                if (actual) falseAlerts++;
                else missed++;
                System.out.println("Mismatch: " + row);
            }
        }
        assertEquals(0, missed + falseAlerts, "missed=" + missed + " falseAlerts=" + falseAlerts);
    }

    private final Assistant state = new Assistant();
    private Assistant.Action frame(int t, boolean palm, boolean raised) {
        return state.update(new Assistant.Frame(t, true, palm), true, 10, true, raised);
    }

    @Test void vietnameseRulesAndBoundaries() {
        assertTrue(Assistant.named("@KHOA ơi", "An, Khóa"));
        assertFalse(Assistant.named("khoang hành lý", "khoa,an"));
        assertTrue(Assistant.question("Khi nào họp lại"));
        assertTrue(Assistant.question("Xong chưa?"));
        assertFalse(Assistant.question("https://example.org/?x=2"));
        assertTrue(Assistant.shareCue("Mọi người nhìn lên màn hình", true));
        assertTrue(Assistant.shareCue("Các bạn có thấy màn hình của mình không", true));
        assertTrue(Assistant.shareCue("Chưa thấy màn hình", false));
        assertFalse(Assistant.shareCue("Mình đang chia sẻ màn hình", false));
        assertFalse(Assistant.shareCue("Mọi người nhìn lên màn hình", false));
    }

    @Test void noReplayAndBoundedQuestions() {
        for (int id = 1; id <= 1200; id++) {
            var m = new ChatMessage(id, 1, 2, "An", "?", "");
            assertTrue(state.receive(m, true));
            assertFalse(state.receive(m, true));
        }
        assertEquals(50, state.pending.size());
        var m = state.pending.remove(1200L);
        assertFalse(state.receive(m, true));
        assertEquals(49, state.pending.size());
    }

    @Test void automaticHandNeedsFiveContinuousSeconds() {
        assertEquals(NONE, frame(0, true, false));
        assertEquals(RAISE, frame(1000, true, false));
        for (int i = 2; i <= 6; i++) assertEquals(NONE, frame(i*1000, false, true));
        assertEquals(NONE, frame(6500, true, true));
        for (int i = 7; i <= 11; i++) assertEquals(NONE, frame(i*1000, false, true));
        assertEquals(LOWER, frame(12000, false, true));
    }

    @Test void moderatorAndManualHandWin() {
        frame(0,true,false);
        assertEquals(RAISE, frame(1000,true,false));
        for (int i=2; i<=8; i++) assertEquals(NONE, frame(i*1000,true,false));
        state.manual();
        for (int i=9; i<=16; i++) assertEquals(NONE, frame(i*1000,false,true));
    }

    @Test void noStopOnMissingFramesOrKeep() {
        for (int i : new int[]{0,1,2,12,13,14,15,16,17}) {
            assertEquals(NONE, state.update(new Assistant.Frame(i*1000, false,false), true,10,false,false));
        }
        assertEquals(5, state.countdown(17000, 10));
        state.keep();
        for (int i=18;i<28;i++) assertEquals(NONE,
                state.update(new Assistant.Frame(i*1000,false,false),true,10,false,false));
        assertEquals(STOP, state.update(new Assistant.Frame(28000,false,false),true,10,false,false));
    }
}
