package net.sakurain.mc.easytp.command;

import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import net.sakurain.mc.easytp.manager.HubManager;
import net.sakurain.mc.easytp.storage.HubData;
import net.sakurain.mc.easytp.util.MessageUtil;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.jetbrains.annotations.NotNull;

/**
 * /hubs 列出全服所有主城
 *
 * <p>主城是全服共享的，玩家只能从名字里猜有哪些主城，所以这里把它们连同坐标一起列出来。
 */
public class HubsCommand implements CommandExecutor {

    private final HubManager hubManager;

    public HubsCommand(@NotNull HubManager hubManager) {
        this.hubManager = hubManager;
    }

    @Override
    public boolean onCommand(@NotNull CommandSender sender, @NotNull Command command, @NotNull String label, @NotNull String[] args) {
        if (args.length > 0) {
            MessageUtil.send(sender, "hub-list-usage");
            return true;
        }
        var hubs = hubManager.getHubs();
        if (hubs.isEmpty()) {
            MessageUtil.send(sender, "hub-list-empty");
            return true;
        }
        MessageUtil.send(sender, "hub-list-header");
        for (HubData hub : hubs) {
            MessageUtil.send(sender, "hub-list-entry",
                    Placeholder.unparsed("name", hub.name()),
                    Placeholder.unparsed("world", hub.worldName()),
                    MessageUtil.coord("x", hub.x()),
                    MessageUtil.coord("y", hub.y()),
                    MessageUtil.coord("z", hub.z()));
        }
        return true;
    }
}
