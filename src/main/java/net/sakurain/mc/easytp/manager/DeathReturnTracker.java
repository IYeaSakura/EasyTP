package net.sakurain.mc.easytp.manager;

import org.jetbrains.annotations.NotNull;

import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Tracks which players are owed a clickable way back to their death spot.
 *
 * <p>The rule is a pair of steps: a death arms the offer, the respawn consumes it. Without the
 * consume step the same line would be shown again on the next respawn; without the arm step a
 * player who never died would be offered a way back to a spot they have no memory of.</p>
 *
 * <p>Kept free of Bukkit types on purpose, so the rule can be tested without a running server —
 * the same reason {@link BackHistory} is a class of its own.</p>
 */
public class DeathReturnTracker {

    private final Set<UUID> armed = ConcurrentHashMap.newKeySet();

    /**
     * Arm the offer for a player who just died.
     *
     * @param playerId the player
     */
    public void arm(@NotNull UUID playerId) {
        armed.add(playerId);
    }

    /**
     * Take the offer, if there is one.
     *
     * <p>Consuming is what makes the offer happen once: the flag is gone whether the message was
     * sent or not, so a suppressed offer (feature switched off, no permission) does not come back
     * on the next respawn.</p>
     *
     * @param playerId the player
     * @return {@code true} when the player had an offer pending
     */
    public boolean consume(@NotNull UUID playerId) {
        return armed.remove(playerId);
    }

    /**
     * Drop the offer of a player who left the server.
     *
     * @param playerId the player
     */
    public void forget(@NotNull UUID playerId) {
        armed.remove(playerId);
    }

    /**
     * How many offers are pending. Used by the tests.
     *
     * @return the number of pending offers
     */
    public int pending() {
        return armed.size();
    }
}
