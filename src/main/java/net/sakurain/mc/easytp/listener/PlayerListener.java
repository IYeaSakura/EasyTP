package net.sakurain.mc.easytp.listener;

import net.sakurain.mc.easytp.manager.HomeSlotManager;
import net.sakurain.mc.easytp.manager.TeleportManager;
import org.bukkit.Location;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerRespawnEvent;
import org.jetbrains.annotations.NotNull;

/**
 * 玩家事件监听：移动或受到伤害取消延迟传送，死亡记录返回点，退出清理
 */
public class PlayerListener implements Listener {

    private final TeleportManager teleportManager;
    private final HomeSlotManager homeSlotManager;

    public PlayerListener(@NotNull TeleportManager teleportManager, @NotNull HomeSlotManager homeSlotManager) {
        this.teleportManager = teleportManager;
        this.homeSlotManager = homeSlotManager;
    }

    /**
     * Warm the home-name cache so tab completion has something to offer on the first /home.
     *
     * <p>Runs off the join thread: the query goes to the database worker, and the join itself is never
     * delayed by it.</p>
     */
    @EventHandler
    public void onPlayerJoin(@NotNull PlayerJoinEvent event) {
        teleportManager.refreshHomeNames(event.getPlayer().getUniqueId());
        // Same reason: /sethome asks for the home limit on the region thread, and a cache miss would
        // make the first attempt after a join see the base limit instead of the purchased one.
        homeSlotManager.load(event.getPlayer().getUniqueId());
    }

    @EventHandler(ignoreCancelled = true)
    public void onPlayerMove(@NotNull PlayerMoveEvent event) {
        if (!teleportManager.hasPendingTeleport(event.getPlayer())) {
            return;
        }
        Location from = event.getFrom();
        Location to = event.getTo();
        if (to == null) {
            return;
        }
        if (from.getBlockX() != to.getBlockX() || from.getBlockY() != to.getBlockY() || from.getBlockZ() != to.getBlockZ()) {
            teleportManager.cancelPendingTeleport(event.getPlayer(), true);
        }
    }

    @EventHandler(ignoreCancelled = true)
    public void onEntityDamage(@NotNull EntityDamageEvent event) {
        if (!(event.getEntity() instanceof org.bukkit.entity.Player player)) {
            return;
        }
        if (teleportManager.hasPendingTeleport(player)) {
            teleportManager.cancelPendingTeleportOnDamage(player);
        }
    }

    /**
     * Remember where the player died, so {@code /back} can bring them back to the spot.
     *
     * <p>The death event carries the position the player actually died at, which is not the
     * position they respawn at.</p>
     */
    @EventHandler
    public void onPlayerDeath(@NotNull PlayerDeathEvent event) {
        teleportManager.recordDeath(event.getPlayer(), event.getEntity().getLocation());
    }

    /**
     * Offer the clickable way back to the death spot once the player is alive again.
     *
     * <p>Sent on respawn rather than on death: the death screen covers the chat, and a dead
     * player cannot be teleported, so a button shown at the moment of death would either be
     * invisible or would do nothing.</p>
     */
    @EventHandler
    public void onPlayerRespawn(@NotNull PlayerRespawnEvent event) {
        Player player = event.getPlayer();
        teleportManager.runOnPlayer(player, () -> teleportManager.offerDeathReturn(player));
    }

    @EventHandler
    public void onPlayerQuit(@NotNull PlayerQuitEvent event) {
        teleportManager.cancelPendingTeleport(event.getPlayer(), false);
        teleportManager.forgetHomeNames(event.getPlayer().getUniqueId());
        teleportManager.forgetBackHistory(event.getPlayer().getUniqueId());
        homeSlotManager.forget(event.getPlayer().getUniqueId());
    }
}
