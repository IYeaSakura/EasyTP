package net.sakurain.mc.easytp.command;

import net.sakurain.mc.easytp.manager.LandmarkManager;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.jetbrains.annotations.NotNull;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Tab completion for {@code /swarp}.
 *
 * <p>Served from the name snapshot the manager keeps in memory: completion runs on the region thread
 * and cannot wait for SQLite. A miss returns only the subcommands, and the next command has the
 * refreshed list.</p>
 */
public class SwarpTabCompleter implements TabCompleter {

    private final LandmarkManager landmarkManager;

    public SwarpTabCompleter(@NotNull LandmarkManager landmarkManager) {
        this.landmarkManager = landmarkManager;
    }

    @Override
    public List<String> onTabComplete(@NotNull CommandSender sender, @NotNull Command command,
                                      @NotNull String alias, @NotNull String[] args) {
        if (args.length == 1) {
            String prefix = args[0].toLowerCase(Locale.ROOT);
            List<String> options = new ArrayList<>(SwarpCommand.subcommands());
            options.addAll(landmarkManager.names());
            return options.stream()
                    .filter(option -> option.toLowerCase(Locale.ROOT).startsWith(prefix))
                    .distinct()
                    .sorted()
                    .toList();
        }
        if (args.length == 2) {
            String prefix = args[1].toLowerCase(Locale.ROOT);
            return landmarkManager.names().stream()
                    .filter(name -> name.toLowerCase(Locale.ROOT).startsWith(prefix))
                    .toList();
        }
        if (args.length == 3 && "lore".equalsIgnoreCase(args[0])) {
            return List.of("1", "2", "3");
        }
        return List.of();
    }
}
