package client.assistant;

import common.chat.ChatMessage;
import java.text.Normalizer;
import java.util.*;
import java.util.prefs.Preferences;
import java.util.regex.Pattern;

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

    // Voice rules are mirrored in meeting_assistant.dart. Chat keeps exact matching.
    private static final Pattern ADDRESS = Pattern.compile("^(a|nhe|ha|nay|giup|mo|bat|noi|tra|gui|trinh|xem|kiem|nghe|vui|share|chia)$");
    public static boolean spokenName(String text, String aliases) {
        String line = words(text);
        String[] tokens = line.split(" ");
        for (String alias : aliases.split("[,;]")) {
            String name = words(alias.replaceAll("([a-z])([A-Z])", "$1 $2"));
            if (name.length() < 2) continue;
            if (name.contains(" ") && ((" " + line + " ").contains(" " + name + " ")
                    || (" " + line + " ").contains(" " + words(alias) + " "))) return true;
            // A given name alone can also be a common word (Minh/mình, An/ăn).
            String given = name.substring(name.lastIndexOf(' ') + 1);
            if (given.length() < 2) continue;
            for (int i = 0; i < tokens.length; i++) {
                String after = i + 1 < tokens.length ? tokens[i + 1] : "";
                boolean call = after.equals("oi") || (i > 0 && tokens[i - 1].equals("moi"))
                        || (i > 1 && tokens[i - 2].equals("moi") && tokens[i - 1].matches("ban|anh|chi|em"));
                if (given.equals(tokens[i])) {
                    if (call || (given.length() >= 4 && !given.equals("minh") && i == 0 &&
                            (tokens.length == 1 || ADDRESS.matcher(after).matches()))) return true;
                } else if (call && nearName(given, tokens[i])) return true;
            }
        }
        return false;
    }

    private static String sound(String word) {
        return word.replaceFirst("^(gi|r)", "d").replaceFirst("^tr", "ch").replaceFirst("^x", "s");
    }

    private static boolean nearName(String name, String heard) {
        if (name.length() < 3 || heard.length() < 3) return false;
        if (sound(name).equals(sound(heard))) return true;
        if (name.length() < 4 || name.charAt(0) != heard.charAt(0)
                || Math.abs(name.length() - heard.length()) > 1) return false;
        // Bounded Levenshtein: at most one insertion, deletion or substitution.
        int i = 0, n = Math.min(name.length(), heard.length());
        while (i < n && name.charAt(i) == heard.charAt(i)) i++;
        return i == n || name.substring(i + (name.length() >= heard.length() ? 1 : 0))
                .equals(heard.substring(i + (heard.length() >= name.length() ? 1 : 0)));
    }

    private static final Pattern SCREEN = Pattern.compile("\\b(mang? (hinh|hin|hihn)|screen)\\b");
    private static final Pattern CANCEL = Pattern.compile("\\b(khong can|khoi|(dung|ngung) nhin|(dung|ngung|khong( muon| nen)?)( bat| mo)? (chia se|share)|tat (chia se|share)|(thay|xem duoc) (man hinh )?roi)\\b");
    private static final Pattern PRESENT = Pattern.compile("\\b(nhin (len |vao )?man hinh|(thay|xem duoc) man hinh.* (khong|chua)|(toi|minh|em) (se )?(share|chia se) man hinh)\\b");
    private static final Pattern MISSING = Pattern.compile("\\b((chua|khong) (nhin )?(thay|xem) (duoc )?man hinh|chua (bat |mo )?(share|chia se))\\b");
    private static final Pattern REQUEST = Pattern.compile("(^|\\b(ban|anh|chi|em|oi|nho|giup|vui long) )(share|chia se) man hinh\\b|\\b(share|chia se) man hinh (di|voi|nhe|giup|lai)\\b|\\b(bat|mo) (chia se|share)\\b");
    private static final Pattern STATEMENT = Pattern.compile("\\b(da|dang|se|vua) (bat |mo )?(share|chia se)\\b");

    public static boolean spokenShare(String text, boolean own) {
        String line = SCREEN.matcher(words(text)).replaceAll("man hinh");
        if (CANCEL.matcher(line).find()) return false;
        if (own) return PRESENT.matcher(line).find();
        return MISSING.matcher(line).find()
                || (!STATEMENT.matcher(line).find() && REQUEST.matcher(line).find());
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
