package net.sakurain.mc.easytp.manager;

import net.sakurain.mc.easytp.EasyTPPlugin;
import net.sakurain.mc.easytp.util.DebugLog;
import net.sakurain.mc.easytp.util.MessageUtil;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.NotNull;

/**
 * Sends a player to the spawn point of a world.
 *
 * <p>Unlike a home or a main city, the spawn point is not stored by this plugin: the server
 * already owns it, and {@code /setworldspawn} is the server's own command. This manager only reads
 * it and turns it into a teleport.</p>
 *
 * <p>Which world the spawn point belongs to is configurable. By default it is the world the player
 * is standing in, which is what vanilla {@code /spawn} does; a server with one main world can pin
 * it with {@code commands.spawn.world}.</p>
 *
 * <p>Threading: the world registry and the world's spawn point are global state, so they are read
 * on the global region scheduler — on Folia that is the only thread allowed to touch them. The
 * teleport itself is then started on the player's own region thread, like every other teleport
 * this plugin performs.</p>
 */
public class SpawnManager {

    private final EasyTPPlugin plugin;
    private final TeleportManager teleportManager;

    public SpawnManager(@NotNull EasyTPPlugin plugin, @NotNull TeleportManager teleportManager) {
        this.plugin = plugin;
        this.teleportManager = teleportManager;
    }

    /**
     * Teleport the player to the spawn point.
     *
     * @param player the player to move
     */
    public void teleportToSpawn(@NotNull Player player) {
        if (!teleportManager.checkDimension(player, "spawn")) {
            return;
        }
        if (!teleportManager.checkCooldown(player, "spawn")) {
            return;
        }

        String worldName = resolveWorldName(player);
        // The world lookup and the spawn point read are global state: they belong to the global
        // region thread, not to whichever region the player happens to stand in.
        Bukkit.getGlobalRegionScheduler().run(plugin, scheduled -> {
            World world = Bukkit.getWorld(worldName);
            if (world == null) {
                teleportManager.runOnPlayer(player, () -> MessageUtil.send(player, "spawn-world-unloaded"));
                return;
            }
            Location spawn = world.getSpawnLocation();
            teleportManager.runOnPlayer(player, () -> startSpawnTeleport(player, spawn, world));
        });
    }

    /**
     * The world whose spawn point the player should be sent to.
     *
     * @param player the player
     * @return the world name; the player's current world unless the configuration pins one
     */
    @NotNull
    private String resolveWorldName(@NotNull Player player) {
        String configured = plugin.getConfig().getString("commands.spawn.world", "");
        if (configured == null || configured.isBlank()) {
            return player.getWorld().getName();
        }
        return configured.trim();
    }

    /**
     * Start the teleport to the spawn point, on the player's thread.
     *
     * @param player the player to move
     * @param spawn  the spawn point
     * @param world  the world the spawn point belongs to
     */
    private void startSpawnTeleport(@NotNull Player player, @NotNull Location spawn, @NotNull World world) {
        if (!teleportManager.checkCrossDimension(player, player.getWorld(), world)) {
            return;
        }
        DebugLog.log("spawn", "debug.spawn-teleport", player.getName(), world.getName());
        teleportManager.startDelayedTeleport(player, spawn, "spawn", () -> {
            teleportManager.setCooldown(player, "spawn");
            MessageUtil.send(player, "spawn-arrived");
        });
    }
}
