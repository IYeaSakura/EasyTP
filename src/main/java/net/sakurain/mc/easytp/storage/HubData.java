package net.sakurain.mc.easytp.storage;

import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.Locale;

/**
 * Immutable record representing one server-wide main city ("hub").
 *
 * <p>Unlike a home, a main city does not belong to a player: it is shared by everybody and is
 * managed by the server owner. The record therefore carries no owner UUID — the name is the
 * identity.</p>
 *
 * <p>The name is stored as given but compared case-insensitively, because the database column is
 * declared {@code COLLATE NOCASE}: {@code /hub Main} and {@code /hub main} must reach the same
 * place, and two of them must not become two rows.</p>
 */
public record HubData(
        @NotNull String name,
        @NotNull String worldName,
        double x,
        double y,
        double z,
        float yaw,
        float pitch
) {

    /**
     * The key this hub is cached under. Lower-cased, so the cache and the database agree on what
     * "the same hub" means.
     *
     * @return the lower-cased name
     */
    @NotNull
    public String key() {
        return name.toLowerCase(Locale.ROOT);
    }

    /**
     * Convert this main city to a Bukkit Location.
     *
     * @return the location, or null if the world is not loaded
     */
    @Nullable
    public Location toLocation() {
        World world = Bukkit.getWorld(worldName);
        if (world == null) {
            return null;
        }
        return new Location(world, x, y, z, yaw, pitch);
    }

    /**
     * Create a HubData from a player location.
     *
     * @param name     the main city name
     * @param location the location to store
     * @return a new HubData instance
     */
    @NotNull
    public static HubData fromLocation(@NotNull String name, @NotNull Location location) {
        World world = location.getWorld();
        if (world == null) {
            throw new IllegalArgumentException("Location must have a world");
        }
        return new HubData(
                name,
                world.getName(),
                location.getX(),
                location.getY(),
                location.getZ(),
                location.getYaw(),
                location.getPitch()
        );
    }
}
