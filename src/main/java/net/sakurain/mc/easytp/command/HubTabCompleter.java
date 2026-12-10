package net.sakurain.mc.easytp.command;

import net.sakurain.mc.easytp.manager.HubManager;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * /hub 的 Tab 补全：补全已有的主城名
 *
 * <p>主城是全服共享的，所以补全对任何玩家都给出同样的结果，不需要像家名那样按玩家过滤。
 */
public class HubTabCompleter implements TabCompleter {

    private final HubManager hubManager;

    public HubTabCompleter(@NotNull HubManager hubManager) {
        this.hubManager = hubManager;
    }

    @Override
    @Nullable
    public List<String> onTabComplete(@NotNull CommandSender sender, @NotNull Command command, @NotNull String alias, @NotNull String[] args) {
        if (args.length != 1) {
            return Collections.emptyList();
        }
        String prefix = args[0].toLowerCase();
        List<String> result = new ArrayList<>();
        for (String name : hubManager.getHubNames()) {
            if (name.toLowerCase().startsWith(prefix)) {
                result.add(name);
            }
        }
        return result;
    }
}
