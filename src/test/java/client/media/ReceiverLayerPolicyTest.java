package client.media;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ReceiverLayerPolicyTest {
    @Test void newMainStartsHighAndDiscardsPreviousMainNetworkPenalty() {
        var policy = new ReceiverLayerPolicy();
        var poor = new NetworkStatsCalculator.CalculatedSample(900.0, null, 15.0, null, null, null, null);
        assertEquals("low", policy.observe(poor, 1_000_000_000L));
        policy.promote(2_000_000_000L);
        assertEquals("high", policy.observe(poor, 2_100_000_000L));
        assertEquals("low", policy.observe(poor, 5_100_000_000L));
    }
}
