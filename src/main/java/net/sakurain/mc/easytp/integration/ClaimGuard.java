package net.sakurain.mc.easytp.integration;

import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

/**
 * Read-only view of whichever land-claim plugin the server runs.
 *
 * <p>Implemented by {@link GriefPreventionClaimGuard} when GriefPrevention is present and by
 * {@link NoopClaimGuard} otherwise, so every caller can stay free of null checks: an inactive guard
 * answers "not claimed" and "allowed" to everything.</p>
 *
 * <p>Two lookups are offered on purpose:</p>
 * <ul>
 *   <li>{@link #isClaimedAt} answers from an in-memory cell index. It allocates nothing, is safe
 *       from any thread and is what the random-teleport pipeline calls once per candidate.</li>
 *   <li>{@link #claimAt} and {@link #mayBuild} ask the claim plugin itself. They allocate and touch
 *       its data structures, so they are used once per command or once per delivery — never in a
 *       loop over candidates.</li>
 * </ul>
 */
public interface ClaimGuard {

    /**
     * Whether a claim plugin is installed, enabled and configured.
     *
     * @return {@code true} when the other methods can return meaningful answers
     */
    boolean isActive();

    /**
     * Whether the block column at {@code x,z} falls inside any claim, answered from the cached cell
     * index.
     *
     * <p>Deliberately coarse: a column within {@code padding} blocks of a claim also answers
     * {@code true}, and the index may lag a newly created claim by the configured refresh interval.
     * Callers that must be exact should follow up with {@link #isClaimedExactly}.</p>
     *
     * @param world the world
     * @param x     block x
     * @param z     block z
     * @return {@code true} when the column is claimed or close enough to one to be avoided
     */
    boolean isClaimedAt(@NotNull World world, int x, int z);

    /**
     * Whether the block column at {@code x,z} falls inside a claim, asked of the claim plugin
     * directly.
     *
     * <p>Height is ignored: a claim covering that column counts even if the player would stand
     * above or below its vertical extent. That is the conservative answer, and the one that matters
     * when deciding whether a random teleport would drop someone into another player's build.</p>
     *
     * @param world the world
     * @param x     block x
     * @param z     block z
     * @return {@code true} when the column is claimed
     */
    boolean isClaimedExactly(@NotNull World world, int x, int z);

    /**
     * Whether {@code player} may build at {@code location} according to the claim plugin.
     *
     * <p>Unclaimed land always answers {@code true}. A claim the player owns, manages or is trusted
     * in also answers {@code true}.</p>
     *
     * @param player   the player
     * @param location where they want to build
     * @return {@code true} when nothing blocks them
     */
    boolean mayBuild(@NotNull Player player, @NotNull Location location);

    /**
     * Whether {@code player} <em>owns</em> the claim covering {@code location}.
     *
     * <p>Stricter than {@link #mayBuild} on purpose: being trusted in a claim, or holding a build
     * permission there, is enough to place a block but not enough to plant a public teleport point
     * inside somebody else's base. Only the owner answers {@code true}.</p>
     *
     * <p>Unclaimed land answers {@code false} — there is no claim to own. An inactive guard answers
     * {@code true}, because with no claim plugin installed there is no ownership concept to violate
     * and the feature would otherwise be unusable.</p>
     *
     * @param player   the player
     * @param location the location
     * @return {@code true} when the player owns the claim covering that location
     */
    boolean isClaimOwner(@NotNull Player player, @NotNull Location location);

    /**
     * Describe the claim covering {@code location}, for messages.
     *
     * @param location the location
     * @return the claim, or {@code null} when the location is unclaimed or no claim plugin is active
     */
    @Nullable
    ClaimRef claimAt(@NotNull Location location);

    /**
     * Re-read the settings and rebuild the cell index.
     */
    void reload();

    /**
     * Cancel the refresh task.
     */
    void shutdown();

    /**
     * A claim, reduced to what a message needs.
     *
     * @param ownerName  the owner's name, or {@code null} for an administrative claim
     * @param adminClaim whether the claim belongs to the server rather than to a player
     */
    record ClaimRef(@Nullable String ownerName, boolean adminClaim) {
    }
}
