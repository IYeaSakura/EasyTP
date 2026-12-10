package net.sakurain.mc.easytp.migration;

import org.jetbrains.annotations.NotNull;

import java.util.List;

/**
 * One home, exactly as EssentialsX stored it.
 *
 * <p>The record keeps the world reference unresolved on purpose. EssentialsX changed what it writes
 * there over the years: up to 2.19 it was the world <em>name</em>, from 2.20 on it is the world
 * <em>UUID</em> plus the name in a second key. Resolving a reference therefore needs the list of
 * loaded worlds, which lives on the server thread — so the parser hands over every candidate it
 * found and {@link WorldIndex} picks the one that matches.</p>
 *
 * @param name      the home name as EssentialsX knows it
 * @param worldRefs the world references found in the file, most authoritative first
 * @param x         the x coordinate
 * @param y         the y coordinate
 * @param z         the z coordinate
 * @param yaw       the yaw
 * @param pitch     the pitch
 */
public record EssentialsHome(
        @NotNull String name,
        @NotNull List<String> worldRefs,
        double x,
        double y,
        double z,
        float yaw,
        float pitch
) {
}
