package net.sakurain.mc.easytp.storage;

import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.UUID;

/**
 * One world landmark: a player-owned teleport hub with a heat score.
 *
 * <p>{@code icon} and the three lore lines are free text rather than parsed objects, because they
 * come from player input and have to survive a rename of the material enum. They are validated at
 * the edge (a {@link Material} lookup, a length check) and stored as typed-out strings.</p>
 */
public record LandmarkData(
        long id,
        @NotNull UUID ownerUuid,
        @Nullable String ownerName,
        @NotNull String name,
        @NotNull String worldName,
        double x,
        double y,
        double z,
        float yaw,
        float pitch,
        @Nullable String icon,
        @Nullable String lore1,
        @Nullable String lore2,
        @Nullable String lore3,
        double price,
        double heat,
        long createdAt,
        long updatedAt
) {

    /**
     * The stored icon as a material, or {@code null} when it is unset or no longer exists.
     *
     * @return the icon material, or {@code null}
     */
    @Nullable
    public Material iconMaterial() {
        if (icon == null || icon.isBlank()) {
            return null;
        }
        Material material = Material.matchMaterial(icon);
        return material == null || material.isAir() ? null : material;
    }

    /**
     * The lore lines that are actually set, in order.
     *
     * @return the non-blank lines, never {@code null}
     */
    @NotNull
    public java.util.List<String> loreLines() {
        java.util.List<String> lines = new java.util.ArrayList<>(3);
        for (String line : new String[]{lore1, lore2, lore3}) {
            if (line != null && !line.isBlank()) {
                lines.add(line);
            }
        }
        return lines;
    }

    /**
     * Convert this landmark to a Bukkit location.
     *
     * @return the location, or {@code null} when its world is not loaded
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
     * Whether a player owns this landmark.
     *
     * @param uuid the player
     * @return {@code true} when the player is the owner
     */
    public boolean isOwnedBy(@NotNull UUID uuid) {
        return ownerUuid.equals(uuid);
    }

    /**
     * A copy with a different heat, for the in-memory ranking after a teleport.
     *
     * @param newHeat the new heat
     * @return the updated copy
     */
    @NotNull
    public LandmarkData withHeat(double newHeat) {
        return new LandmarkData(id, ownerUuid, ownerName, name, worldName, x, y, z, yaw, pitch,
                icon, lore1, lore2, lore3, price, newHeat, createdAt, updatedAt);
    }
}
