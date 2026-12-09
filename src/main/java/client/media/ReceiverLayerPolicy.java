package client.media;

/** A receiver changes layers slowly enough for a keyframe and recovery measurement to arrive. */
final class ReceiverLayerPolicy {
    private String layer = "high";
    private long changed, healthySince, promotedUntil;
    synchronized void reset() { layer = "high"; changed = healthySince = promotedUntil = 0; }
    synchronized void promote(long now) { reset(); promotedUntil = now + 3_000_000_000L; }
    synchronized String observe(NetworkStatsCalculator.CalculatedSample sample, long now) {
        if (now < promotedUntil) return "high";
        if (sample == null || sample.rttMs() == null && sample.lossPct() == null) return layer;
        boolean bad = sample.rttMs() != null && sample.rttMs() > 400 || sample.lossPct() != null && sample.lossPct() > 4;
        boolean severe = sample.rttMs() != null && sample.rttMs() > 800 || sample.lossPct() != null && sample.lossPct() > 10;
        boolean healthy = !bad && (sample.rttMs() == null || sample.rttMs() < 200)
                && (sample.lossPct() == null || sample.lossPct() < 2);
        if (!healthy) healthySince = 0;
        else if (healthySince == 0) healthySince = now;
        if (changed != 0 && now - changed < 5_000_000_000L) return layer;
        String next = severe ? "low" : bad ? "mid" :
                healthySince != 0 && now - healthySince >= 8_000_000_000L ? "high" : layer;
        if (!next.equals(layer)) { layer = next; changed = now; healthySince = 0; }
        return layer;
    }
}
