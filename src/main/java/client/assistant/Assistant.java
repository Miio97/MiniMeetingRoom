package client.assistant;

import common.chat.ChatMessage;
import java.text.Normalizer;
import java.util.*;
import java.util.prefs.Preferences;

/** One per joined room. No transcript or question is written to disk. */
public final class Assistant {
    public static Preferences settings(long id) {
        return Preferences.userNodeForPackage(Assistant.class).node("user-" + id);
    }

    public static String words(String s) {
        return Normalizer.normalize(Objects.toString(s, "").toLowerCase(Locale.ROOT), Normalizer.Form.NFD)
                .replaceAll("\\p{M}+", "").replace('đ', 'd').replaceAll("[^a-z0-9]+", " ").trim();
    }

    public static boolean named(String text, String aliases) {
        String line = " " + words(text) + " ";
        for (String alias : aliases.split("[,;]")) {
            String key = words(alias);
            if (key.length() >= 2 && line.contains(" " + key + " ")) return true;
        }
        return false;
    }

    public static boolean question(String text) {
        String clean = text.replaceAll("https?://\\S+", "");
        return clean.contains("?") || clean.contains("？") || words(clean).matches(
                "((cho (minh|em|toi) hoi|tai sao|vi sao|lam sao|bao gio|khi nao|ai biet|co ai)( .*)?|.* (khong|chua|duoc khong|the nao|bao nhieu|o dau|la gi|nao nhi|la ai)( a| vay| nhi)?)");
    }

    public static boolean shareCue(String text, boolean own) {
        String line = words(text);
        if (!own && line.matches(".*(da|dang) (share|chia se) (screen|man hinh).*")) return false;
        return own ? line.matches(".*(nhin (len |vao )?man hinh|thay man hinh.*(khong|chua)|toi (se )?(share|chia se) man hinh|minh (se )?(share|chia se) man hinh).*")
                : line.matches(".*((chua|khong) (nhin )?thay (duoc )?man hinh|chua (bat )?(share|chia se)|((share|chia se) (screen|man hinh)|bat chia se)( (di|voi|nhe|giup|lai))?).*");
    }

    private final Set<Long> seen = new LinkedHashSet<>();
    public final Map<Long, ChatMessage> pending = new LinkedHashMap<>();
    public long quietUntil;
    public boolean receive(ChatMessage m, boolean questions) {
        if (m.userId() <= 0 || m.id() <= 0 || m.text() == null || !seen.add(m.id())) return false;
        if (seen.size() > 1024) seen.remove(seen.iterator().next());
        if (questions && question(m.text())) {
            pending.put(m.id(), m);
            if (pending.size() > 50) pending.remove(pending.keySet().iterator().next());
        }
        return true;
    }

    public record Frame(long time, boolean face, boolean palm) {}
    public enum Action { NONE, RAISE, LOWER, STOP }
    private long last = -1, absent = -1, raised = -1, lowered = -1;
    private boolean automatic, blocked;

    public void keep() { absent = -1; }
    public void manual() { automatic = false; blocked = true; }
    public void reset() {
        last = absent = raised = lowered = -1;
        blocked = automatic = false;
    }
    public int countdown(long now, int seconds) {
        if (absent < 0 || now - last > 1000) return 0;
        long remaining = absent + seconds * 1000L - now;
        return remaining <= 5000 ? Math.max(1, (int) Math.ceil(remaining / 1000.0)) : 0;
    }
    // Only new successful observations advance the timers. A stalled detector is not an empty room.
    public Action update(Frame frame, boolean privacy, int seconds, boolean gestures, boolean hand) {
        long t = frame.time();
        if (t <= last) return Action.NONE;
        if (t - last > 1000) absent = raised = lowered = -1;
        last = t;
        if (!privacy || frame.face()) absent = -1;
        else if (absent < 0) absent = t;
        else if (t - absent >= seconds * 1000L) {
            reset();
            return Action.STOP;
        }
        if (!gestures) { manual(); raised = lowered = -1; return Action.NONE; }
        if (automatic && !hand) manual();
        if (frame.palm()) {
            lowered = -1;
            if (raised < 0) raised = t;
            if (!hand && !blocked && t - raised >= 1000) {
                automatic = blocked = true;
                return Action.RAISE;
            }
        } else {
            raised = -1;
            if (lowered < 0) lowered = t;
            if (t - lowered >= 500) blocked = false;
            if (automatic && hand && t - lowered >= 5000) {
                automatic = false;
                return Action.LOWER;
            }
        }
        return Action.NONE;
    }
}
