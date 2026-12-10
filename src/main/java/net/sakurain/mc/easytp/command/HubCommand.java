package net.sakurain.mc.easytp.command;

import net.sakurain.mc.easytp.manager.HubManager;
import net.sakurain.mc.easytp.util.MessageUtil;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.NotNull;

/**
 * /hub [name] 传送到主城，不带参数时使用配置里的默认名
 */
public class HubCommand implements CommandExecutor {

    private final HubManager hubManager;

    public HubCommand(@NotNull HubManager hubManager) {
        this.hubManager = hubManager;
    }

    @Override
    public boolean onCommand(@NotNull CommandSender sender, @NotNull Command command, @NotNull String label, @NotNull String[] args) {
        if (!(sender instanceof Player player)) {
            MessageUtil.send(sender, "player-only");
            return true;
        }
        String name = args.length == 0 ? hubManager.defaultName() : args[0];
        hubManager.teleportToHub(player, name);
        return true;
    }
}
