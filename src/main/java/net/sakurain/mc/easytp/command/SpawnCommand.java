package net.sakurain.mc.easytp.command;

import net.sakurain.mc.easytp.manager.SpawnManager;
import net.sakurain.mc.easytp.util.MessageUtil;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.NotNull;

/**
 * /spawn 传送到出生点
 *
 * <p>默认是玩家当前所在世界的出生点，与原版 /spawn 一致；可以在配置里用 commands.spawn.world
 * 把整个服的主世界固定下来。
 */
public class SpawnCommand implements CommandExecutor {

    private final SpawnManager spawnManager;

    public SpawnCommand(@NotNull SpawnManager spawnManager) {
        this.spawnManager = spawnManager;
    }

    @Override
    public boolean onCommand(@NotNull CommandSender sender, @NotNull Command command, @NotNull String label, @NotNull String[] args) {
        if (!(sender instanceof Player player)) {
            MessageUtil.send(sender, "player-only");
            return true;
        }
        spawnManager.teleportToSpawn(player);
        return true;
    }
}
