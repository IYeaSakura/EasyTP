package net.sakurain.mc.easytp.command;

import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import net.sakurain.mc.easytp.EasyTPPlugin;
import net.sakurain.mc.easytp.manager.EssentialsMigrationManager;
import net.sakurain.mc.easytp.util.MessageUtil;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.Locale;
import java.util.stream.Collectors;

/**
 * Administrative command: {@code /easytp reload} and {@code /easytp migrate-essentials}.
 *
 * <p>The command itself carries no permission in {@code plugin.yml}; every sub-command checks its
 * own. A single command-level permission cannot express "may reload the configuration but may not
 * import a data set", and the import is the more dangerous of the two.</p>
 */
public class EasyTPCommand implements CommandExecutor, TabCompleter {

    /** Permission for re-reading the configuration. */
    private static final String RELOAD_PERMISSION = "easytp.admin.reload";

    /** Permission for importing the homes of another plugin. */
    private static final String MIGRATE_PERMISSION = "easytp.admin.migrate";

    private static final List<String> SUB_COMMANDS = List.of("reload", "migrate-essentials");

    private final EasyTPPlugin plugin;
    private final EssentialsMigrationManager migrationManager;

    public EasyTPCommand(@NotNull EasyTPPlugin plugin, @NotNull EssentialsMigrationManager migrationManager) {
        this.plugin = plugin;
        this.migrationManager = migrationManager;
    }

    @Override
    public boolean onCommand(@NotNull CommandSender sender, @NotNull Command command, @NotNull String label, @NotNull String[] args) {
        if (args.length == 0) {
            MessageUtil.send(sender, "admin-usage");
            return true;
        }

        switch (args[0].toLowerCase(Locale.ROOT)) {
            case "reload" -> handleReload(sender, args);
            case "migrate-essentials" -> handleMigration(sender, args);
            default -> MessageUtil.send(sender, "admin-usage");
        }
        return true;
    }

    /**
     * {@code /easytp reload}
     */
    private void handleReload(@NotNull CommandSender sender, @NotNull String[] args) {
        if (args.length > 1) {
            MessageUtil.send(sender, "reload-usage");
            return;
        }
        if (!sender.hasPermission(RELOAD_PERMISSION)) {
            MessageUtil.send(sender, "admin-no-permission");
            return;
        }

        EasyTPPlugin.ReloadResult result = plugin.reloadConfiguration();
        if (!result.applied()) {
            MessageUtil.send(sender, "reload-failed");
            return;
        }

        MessageUtil.send(sender, "reload-success");
        for (String setting : result.restartRequired()) {
            MessageUtil.send(sender, "reload-restart-required",
                    Placeholder.unparsed("setting", setting));
        }
    }

    /**
     * {@code /easytp migrate-essentials [dry-run]}
     */
    private void handleMigration(@NotNull CommandSender sender, @NotNull String[] args) {
        if (!sender.hasPermission(MIGRATE_PERMISSION)) {
            MessageUtil.send(sender, "admin-no-permission");
            return;
        }

        boolean dryRun = false;
        for (int i = 1; i < args.length; i++) {
            if (!args[i].equalsIgnoreCase("dry-run")) {
                MessageUtil.send(sender, "migrate-usage");
                return;
            }
            dryRun = true;
        }

        migrationManager.migrate(sender, dryRun);
    }

    /**
     * Tab completion is not permission-gated by Bukkit, so the checks are repeated here. Only the
     * sub-commands the sender may actually run are offered.
     */
    @Override
    public @Nullable List<String> onTabComplete(@NotNull CommandSender sender, @NotNull Command command, @NotNull String label, @NotNull String[] args) {
        if (args.length == 1) {
            String partial = args[0].toLowerCase(Locale.ROOT);
            return SUB_COMMANDS.stream()
                    .filter(sub -> sub.startsWith(partial))
                    .filter(sub -> mayUse(sender, sub))
                    .collect(Collectors.toList());
        }
        if (args.length == 2 && args[0].equalsIgnoreCase("migrate-essentials")
                && sender.hasPermission(MIGRATE_PERMISSION)) {
            return List.of("dry-run");
        }
        return List.of();
    }

    private boolean mayUse(@NotNull CommandSender sender, @NotNull String subCommand) {
        return switch (subCommand) {
            case "reload" -> sender.hasPermission(RELOAD_PERMISSION);
            case "migrate-essentials" -> sender.hasPermission(MIGRATE_PERMISSION);
            default -> false;
        };
    }
}
