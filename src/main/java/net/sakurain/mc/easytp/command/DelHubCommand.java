package net.sakurain.mc.easytp.command;

import net.sakurain.mc.easytp.manager.HubManager;
import net.sakurain.mc.easytp.util.MessageUtil;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.jetbrains.annotations.NotNull;

/**
 * /delhub [name] 删除主城，不带参数时删除配置里的默认名
 *
 * <p>与 /sethome 不同，控制台也能执行：删除主城不需要位置。
 */
public class DelHubCommand implements CommandExecutor {

    private final HubManager hubManager;

    public DelHubCommand(@NotNull HubManager hubManager) {
        this.hubManager = hubManager;
    }

    @Override
    public boolean onCommand(@NotNull CommandSender sender, @NotNull Command command, @NotNull String label, @NotNull String[] args) {
        String name = args.length == 0 ? hubManager.defaultName() : args[0];
        hubManager.deleteHub(sender, name);
        return true;
    }
}
