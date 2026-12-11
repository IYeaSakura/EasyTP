package net.sakurain.mc.easytp.command;

import net.sakurain.mc.easytp.manager.HomeSlotManager;
import net.sakurain.mc.easytp.util.MessageUtil;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.NotNull;

/**
 * {@code /buyhome [count]} — buy extra home slots with the server currency.
 *
 * <p>No argument shows the current limit, the next price and how many slots are left to buy, which
 * is the question a player actually has when they type the command. Passing a count buys that many
 * at once, priced as a ladder.</p>
 */
public class BuyHomeCommand implements CommandExecutor {

    private final HomeSlotManager homeSlotManager;

    public BuyHomeCommand(@NotNull HomeSlotManager homeSlotManager) {
        this.homeSlotManager = homeSlotManager;
    }

    @Override
    public boolean onCommand(@NotNull CommandSender sender, @NotNull Command command,
                             @NotNull String label, @NotNull String[] args) {
        if (!(sender instanceof Player player)) {
            MessageUtil.send(sender, "player-only");
            return true;
        }
        if (!homeSlotManager.isEnabled()) {
            MessageUtil.send(player, "home-slot-disabled");
            return true;
        }
        if (args.length == 0) {
            homeSlotManager.sendStatus(player);
            return true;
        }
        int count;
        try {
            count = Integer.parseInt(args[0]);
        } catch (NumberFormatException e) {
            MessageUtil.send(player, "home-slot-usage");
            return true;
        }
        if (count <= 0) {
            MessageUtil.send(player, "home-slot-usage");
            return true;
        }
        homeSlotManager.purchase(player, count);
        return true;
    }
}
