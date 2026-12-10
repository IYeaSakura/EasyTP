package net.sakurain.mc.easytp.manager;

/**
 * A single return point for {@code /back}.
 *
 * <p>Deliberately free of Bukkit types: the point is plain data, so the history can be unit
 * tested without a server, and persisting it later would not change its shape.</p>
 *
 * @param world the name of the world the point is in
 * @param x     the x coordinate
 * @param y     the y coordinate
 * @param z     the z coordinate
 * @param yaw   the yaw in degrees
 * @param pitch the pitch in degrees
 */
public record BackPoint(String world, double x, double y, double z, float yaw, float pitch) {
}
