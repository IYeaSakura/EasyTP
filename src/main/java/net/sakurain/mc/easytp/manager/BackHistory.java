package net.sakurain.mc.easytp.manager;

import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The return points behind {@code /back}: where a player stood before the last teleport, and
 * where they last died.
 *
 * <p>Both maps are written on the player's own region thread and read from the thread that runs
 * the command, so both are concurrent. The state lives in memory only and is lost when the server
 * stops — see the {@code /back} section of the README.</p>
 *
 * <p>This class deliberately knows nothing about Bukkit: it is plain data in, plain data out, so
 * the rules below are unit tested without a server.</p>
 */
public class BackHistory {

    /** Where the player stood before the last teleport. */
    private final Map<UUID, BackPoint> origins = new ConcurrentHashMap<>();

    /** Where the player last died. A later teleport makes it irrelevant. */
    private final Map<UUID, BackPoint> deaths = new ConcurrentHashMap<>();

    /**
     * A resolved return point.
     *
     * @param point     where to go
     * @param fromDeath whether the point is the death spot rather than a teleport origin
     */
    public record Target(@NotNull BackPoint point, boolean fromDeath) {
    }

    /**
     * Remember where the player stood before a teleport.
     *
     * @param player the player
     * @param point  the position
     */
    public void recordOrigin(@NotNull UUID player, @NotNull BackPoint point) {
        origins.put(player, point);
    }

    /**
     * Current teleport origin, used to restore state when a teleport never actually happens.
     */
    @Nullable
    public BackPoint originOf(@NotNull UUID player) {
        return origins.get(player);
    }

    /**
     * Current death return point, used to restore state when a teleport is rejected.
     */
    @Nullable
    public BackPoint deathOf(@NotNull UUID player) {
        return deaths.get(player);
    }

    /**
     * Restore both return points to a previously captured snapshot.
     */
    public void restore(@NotNull UUID player, @Nullable BackPoint origin, @Nullable BackPoint death) {
        if (origin == null) {
            origins.remove(player);
        } else {
            origins.put(player, origin);
        }
        if (death == null) {
            deaths.remove(player);
        } else {
            deaths.put(player, death);
        }
    }

    /**
     * Remember where the player died.
     *
     * @param player the player
     * @param point  the position
     */
    public void recordDeath(@NotNull UUID player, @NotNull BackPoint point) {
        deaths.put(player, point);
    }

    /**
     * Forget the death spot.
     *
     * <p>Called when the player teleports: once they have moved on, the spot they died at is no
     * longer where they want to go "back" to.</p>
     *
     * @param player the player
     */
    public void clearDeath(@NotNull UUID player) {
        deaths.remove(player);
    }

    /**
     * Resolve the position {@code /back} should return to.
     *
     * <p>The death spot wins over the teleport origin: a player who died and respawned wants to
     * go back to where they died, not to where they happened to stand before the teleport that
     * preceded the death.</p>
     *
     * @param player the player
     * @return the target, or {@code null} when there is nothing to go back to
     */
    @Nullable
    public Target resolve(@NotNull UUID player) {
        BackPoint death = deaths.get(player);
        if (death != null) {
            return new Target(death, true);
        }
        BackPoint origin = origins.get(player);
        return origin == null ? null : new Target(origin, false);
    }

    /**
     * Drop everything known about a player, used when they leave the server.
     *
     * @param player the player
     */
    public void clear(@NotNull UUID player) {
        origins.remove(player);
        deaths.remove(player);
    }
}
