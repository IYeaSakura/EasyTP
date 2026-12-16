package net.sakurain.mc.easytp.command;

import net.sakurain.mc.easytp.manager.LandmarkManager;
import net.sakurain.mc.easytp.util.MessageUtil;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.NotNull;

import java.util.Arrays;
import java.util.List;
import java.util.Locale;

/**
 * {@code /swarp} — the world landmark command family.
 *
 * <p>The subcommand set is intentionally flat. Landmark names share the first argument with the
 * subcommands, so a landmark literally named {@code create} cannot be reached by name; that is the
 * price of a short command, and the owner can still reach it through the list GUI.</p>
 */
public class SwarpCommand implements CommandExecutor {

    private static final List<String> SUBCOMMANDS =
            List.of("help", "create", "delete", "edit", "icon", "lore", "price", "buyheat", "blacklist");

    private final LandmarkManager landmarkManager;

    public SwarpCommand(@NotNull LandmarkManager landmarkManager) {
        this.landmarkManager = landmarkManager;
    }

    @Override
    public boolean onCommand(@NotNull CommandSender sender, @NotNull Command command,
                             @NotNull String label, @NotNull String[] args) {
        if (!(sender instanceof Player player)) {
            MessageUtil.send(sender, "player-only");
            return true;
        }
        if (args.length == 0) {
            landmarkManager.openList(player);
            return true;
        }

        String sub = args[0].toLowerCase(Locale.ROOT);
        switch (sub) {
            case "help" -> {
                // Printed command syntax never mentioned that right-click edits and
                // shift-right-click deletes; the in-menu explanation does.
                landmarkManager.openHelp(player);
                return true;
            }
            case "create" -> {
                if (args.length < 2) {
                    MessageUtil.send(player, "swarp-usage");
                    return true;
                }
                landmarkManager.create(player, args[1]);
                return true;
            }
            case "delete" -> {
                if (args.length < 2) {
                    MessageUtil.send(player, "swarp-usage");
                    return true;
                }
                landmarkManager.delete(player, args[1]);
                return true;
            }
            case "edit" -> {
                if (args.length < 2) {
                    MessageUtil.send(player, "swarp-usage");
                    return true;
                }
                landmarkManager.openEdit(player, args[1]);
                return true;
            }
            case "icon" -> {
                if (args.length < 2) {
                    MessageUtil.send(player, "swarp-usage");
                    return true;
                }
                landmarkManager.openIconPicker(player, args[1]);
                return true;
            }
            case "lore" -> {
                if (args.length < 4) {
                    MessageUtil.send(player, "swarp-usage");
                    return true;
                }
                int line;
                try {
                    line = Integer.parseInt(args[2]);
                } catch (NumberFormatException e) {
                    MessageUtil.send(player, "swarp-usage");
                    return true;
                }
                // The remaining arguments are one sentence; joining them keeps a lore line with
                // spaces reachable without quoting the whole thing.
                landmarkManager.setLore(player, args[1], line,
                        String.join(" ", Arrays.copyOfRange(args, 3, args.length)), null);
                return true;
            }
            case "price" -> {
                if (args.length < 3) {
                    MessageUtil.send(player, "swarp-usage");
                    return true;
                }
                Double price = parse(args[2]);
                if (price == null) {
                    MessageUtil.send(player, "swarp-price-invalid");
                    return true;
                }
                landmarkManager.setPrice(player, args[1], price, null);
                return true;
            }
            case "buyheat" -> {
                if (args.length < 3) {
                    MessageUtil.send(player, "swarp-usage");
                    return true;
                }
                Double heat = parse(args[2]);
                if (heat == null) {
                    MessageUtil.send(player, "swarp-heat-min");
                    return true;
                }
                landmarkManager.buyHeat(player, args[1], (int) Math.round(heat), null);
                return true;
            }
            case "blacklist" -> {
                if (args.length < 2) {
                    MessageUtil.send(player, "swarp-usage");
                    return true;
                }
                landmarkManager.openBlacklist(player, args[1], 0);
                return true;
            }
            default -> {
                // Not a subcommand: treat the argument as a landmark name.
                landmarkManager.teleport(player, args[0]);
                return true;
            }
        }
    }

    private static Double parse(@NotNull String text) {
        try {
            double value = Double.parseDouble(text);
            return Double.isFinite(value) && value >= 0 ? value : null;
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /**
     * The subcommand names, for tab completion.
     *
     * @return the subcommand names
     */
    @NotNull
    public static List<String> subcommands() {
        return SUBCOMMANDS;
    }
}
