package net.sakurain.mc.easytp.integration;

import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

/**
 * The guard used when no claim plugin is installed.
 *
 * <p>Every question answers the permissive way, which is what lets the rest of the plugin call the
 * guard unconditionally instead of threading {@code if (claimsInstalled)} through five commands.</p>
 */
public final class NoopClaimGuard implements ClaimGuard {

    public static final NoopClaimGuard INSTANCE = new NoopClaimGuard();

    private NoopClaimGuard() {
    }

    @Override
    public boolean isActive() {
        return false;
    }

    @Override
    public boolean isClaimedAt(@NotNull World world, int x, int z) {
        return false;
    }

    @Override
    public boolean isClaimedExactly(@NotNull World world, int x, int z) {
        return false;
    }

    @Override
    public boolean mayBuild(@NotNull Player player, @NotNull Location location) {
        return true;
    }

    /**
     * Permissive by design: with no claim plugin there is no ownership to check, and answering
     * {@code false} would silently disable every feature that requires owning a claim.
     */
    @Override
    public boolean isClaimOwner(@NotNull Player player, @NotNull Location location) {
        return true;
    }

    @Override
    @Nullable
    public ClaimRef claimAt(@NotNull Location location) {
        return null;
    }

    @Override
    public void reload() {
    }

    @Override
    public void shutdown() {
    }
}
