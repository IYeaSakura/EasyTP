package net.sakurain.mc.easytp.manager;

import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Tests for {@link DeathReturnTracker}.
 *
 * <p>The offer has to happen exactly once per death: not twice after a single death, and not
 * after a respawn that was not preceded by a death of that player.</p>
 */
class DeathReturnTrackerTest {

    @Test
    void aDeathArmsTheOfferAndARespawnConsumesIt() {
        DeathReturnTracker tracker = new DeathReturnTracker();
        UUID player = UUID.randomUUID();

        tracker.arm(player);
        assertTrue(tracker.consume(player), "the offer armed by the death must be there");
        assertFalse(tracker.consume(player), "the offer must not survive its own use");
    }

    @Test
    void aRespawnWithoutADeadOfferHasNothingToGive() {
        DeathReturnTracker tracker = new DeathReturnTracker();

        assertFalse(tracker.consume(UUID.randomUUID()));
        assertEquals(0, tracker.pending());
    }

    @Test
    void everyDeathArmsItsOwnOffer() {
        DeathReturnTracker tracker = new DeathReturnTracker();
        UUID first = UUID.randomUUID();
        UUID second = UUID.randomUUID();

        tracker.arm(first);
        tracker.arm(second);
        assertEquals(2, tracker.pending());

        assertTrue(tracker.consume(first));
        assertEquals(1, tracker.pending());
        assertTrue(tracker.consume(second));
        assertEquals(0, tracker.pending());
    }

    @Test
    void aPlayerWhoLeavesDoesNotKeepAPendingOffer() {
        DeathReturnTracker tracker = new DeathReturnTracker();
        UUID player = UUID.randomUUID();

        tracker.arm(player);
        tracker.forget(player);

        assertEquals(0, tracker.pending());
        assertFalse(tracker.consume(player));
    }
}
