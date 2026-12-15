package common.meeting;

import java.util.List;

/** One immutable round. A positive session identifies the open game across replays. */
public record MiniGame(int revision, int session, String kind, List<Player> players,
                       int seconds, long startsAt, int winner) {
    public record Player(String participantId, String name) {}

    public static MiniGame idle(int revision, boolean open) {
        return new MiniGame(revision, open ? revision : 0, null, List.of(), 0, 0, -1);
    }

    public boolean open() { return session != 0; }

    public boolean running(long now) { return kind != null && now < startsAt + seconds * 1000L; }

    public double progress(long now) {
        return kind == null ? 0 : Math.clamp((now - startsAt) / (seconds * 1000.0), 0, 1);
    }
}
