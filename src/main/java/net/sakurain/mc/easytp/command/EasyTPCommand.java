package net.sakurain.mc.easytp.command;

import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import net.sakurain.mc.easytp.EasyTPPlugin;
import net.sakurain.mc.easytp.economy.EasyEconomyBridge;
import net.sakurain.mc.easytp.economy.EconomyBridge;
import net.sakurain.mc.easytp.economy.EconomyBridgeFactory;
import net.sakurain.mc.easytp.economy.VaultEconomyBridge;
import net.sakurain.mc.easytp.manager.EssentialsMigrationManager;
import net.sakurain.mc.easytp.util.MessageUtil;
import org.bukkit.Bukkit;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.plugin.Plugin;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.Locale;
import java.util.stream.Collectors;

/**
 * Administrative command: {@code /easytp reload} and {@code /easytp migrate-essentials}.
 *
 * <p>The command carries a command-level permission ({@code easytp.admin.access}) in
 * {@code plugin.yml}, so a player without it neither sees the command nor gets to run it. That node
 * grants nothing by itself: it is only the gate. What a sender may actually do is decided by the
 * two fine-grained nodes, so an administrator can be allowed to reload the configuration without
 * being allowed to import a data set — the import is the more dangerous of the two.</p>
 *
 * <p>The fine-grained nodes list the gate as a child, which is what lets them through the gate at
 * all. The gate is deliberately not a prefix of the fine-grained nodes: permission plugins treat a
 * dotted node as the parent of everything below it, and a gate named {@code easytp.admin} would
 * hand the whole administrator set to anyone who was granted a single sub-command.</p>
 */
public class EasyTPCommand implements CommandExecutor, TabCompleter {

    /** Permission that guards the command itself: without it {@code /easytp} is invisible. */
    private static final String ACCESS_PERMISSION = "easytp.admin.access";

    /** Permission for the full administrator set: both sub-commands. */
    private static final String ADMIN_PERMISSION = "easytp.admin";

    /** Permission for re-reading the configuration. */
    private static final String RELOAD_PERMISSION = "easytp.admin.reload";

    /** Permission for importing the homes of another plugin. */
    private static final String MIGRATE_PERMISSION = "easytp.admin.migrate";

    /** Permission for viewing diagnostics. */
    private static final String INFO_PERMISSION = "easytp.admin.info";

    private static final List<String> SUB_COMMANDS = List.of("info", "reload", "migrate-essentials");

    private final EasyTPPlugin plugin;
    private final EssentialsMigrationManager migrationManager;

    public EasyTPCommand(@NotNull EasyTPPlugin plugin, @NotNull EssentialsMigrationManager migrationManager) {
        this.plugin = plugin;
        this.migrationManager = migrationManager;
    }

    @Override
    public boolean onCommand(@NotNull CommandSender sender, @NotNull Command command, @NotNull String label, @NotNull String[] args) {
        // Bukkit already refuses the command when the sender lacks the command-level permission.
        // The check is repeated here so that a server owner who edits the gate out of plugin.yml
        // does not quietly turn the command into a public one.
        if (!sender.hasPermission(ACCESS_PERMISSION)) {
            MessageUtil.send(sender, "admin-no-permission",
                    Placeholder.unparsed("permission", ACCESS_PERMISSION));
            return true;
        }

        if (args.length == 0) {
            MessageUtil.send(sender, "admin-usage");
            return true;
        }

        switch (args[0].toLowerCase(Locale.ROOT)) {
            case "info" -> handleInfo(sender);
            case "reload" -> handleReload(sender, args);
            case "migrate-essentials" -> handleMigration(sender, args);
            default -> MessageUtil.send(sender, "admin-usage");
        }
        return true;
    }

    /**
     * {@code /easytp info}：输出经济挂钩、Vault/EasyEconomy 实际状态等诊断信息。
     */
    private void handleInfo(@NotNull CommandSender sender) {
        if (!mayInfo(sender)) {
            MessageUtil.send(sender, "admin-no-permission",
                    Placeholder.unparsed("permission", INFO_PERMISSION));
            return;
        }

        MessageUtil.send(sender, "admin-info-header");
        MessageUtil.send(sender, "admin-info-plugin",
                Placeholder.unparsed("version", plugin.getPluginMeta().getVersion()));
        MessageUtil.send(sender, "admin-info-server",
                Placeholder.unparsed("server", Bukkit.getName() + " " + Bukkit.getVersion()));

        String configured = plugin.getConfig().getString("economy.provider", EconomyBridgeFactory.MODE_AUTO);
        if (configured == null || configured.isBlank()) {
            configured = EconomyBridgeFactory.MODE_AUTO;
        }
        MessageUtil.send(sender, "admin-info-economy-mode",
                Placeholder.unparsed("configured", configured),
                Placeholder.unparsed("mode", EconomyBridgeFactory.normalizeMode(configured)));

        EconomyBridge backend = plugin.getEconomyDelegate();
        MessageUtil.send(sender, "admin-info-economy-backend",
                Placeholder.unparsed("backend", backend.describe()));
        MessageUtil.send(sender, "admin-info-economy-active",
                Placeholder.component("active", MessageUtil.parseNoPrefix(
                        backend.isActive() ? "admin-info-yes" : "admin-info-no")));
        MessageUtil.send(sender, "admin-info-economy-class",
                Placeholder.unparsed("class", backend.getClass().getName()));
        MessageUtil.send(sender, "admin-info-resolve",
                Placeholder.unparsed("count", String.valueOf(plugin.getEconomyResolutionCount())),
                Placeholder.unparsed("trigger", plugin.getEconomyResolutionTrigger()));

        Plugin vault = Bukkit.getPluginManager().getPlugin("Vault");
        if (vault == null) {
            MessageUtil.send(sender, "admin-info-vault-absent");
        } else {
            MessageUtil.send(sender, "admin-info-vault",
                    Placeholder.unparsed("version", vault.getPluginMeta().getVersion()));
            VaultEconomyBridge.Registration registration = VaultEconomyBridge.inspect();
            if (registration == null) {
                MessageUtil.send(sender, "admin-info-vault-none");
            } else {
                MessageUtil.send(sender, "admin-info-vault-service",
                        Placeholder.unparsed("provider", registration.providerName()),
                        Placeholder.unparsed("class", registration.providerClass()));
                if (registration.fallback()) {
                    MessageUtil.send(sender, "admin-info-vault-fallback");
                }
            }
        }

        Plugin easyEconomy = Bukkit.getPluginManager().getPlugin("EasyEconomy");
        if (easyEconomy == null) {
            MessageUtil.send(sender, "admin-info-easyeconomy-absent");
        } else {
            MessageUtil.send(sender, "admin-info-easyeconomy",
                    Placeholder.unparsed("version", easyEconomy.getPluginMeta().getVersion()));
            String providerName = EasyEconomyBridge.activeProviderName();
            MessageUtil.send(sender, "admin-info-easyeconomy-provider",
                    Placeholder.unparsed("provider", providerName == null ? "?" : providerName));
        }
        MessageUtil.send(sender, "admin-info-footer");
    }

    /**
     * {@code /easytp reload}
     */
    private void handleReload(@NotNull CommandSender sender, @NotNull String[] args) {
        if (args.length > 1) {
            MessageUtil.send(sender, "reload-usage");
            return;
        }
        if (!mayReload(sender)) {
            MessageUtil.send(sender, "admin-no-permission",
                    Placeholder.unparsed("permission", RELOAD_PERMISSION));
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
        if (!mayMigrate(sender)) {
            MessageUtil.send(sender, "admin-no-permission",
                    Placeholder.unparsed("permission", MIGRATE_PERMISSION));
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
                && mayMigrate(sender)) {
            return List.of("dry-run");
        }
        return List.of();
    }

    /**
     * Whether the sender may reload the configuration.
     *
     * @param sender the sender
     * @return true when the sender may run {@code /easytp reload}
     */
    private boolean mayReload(@NotNull CommandSender sender) {
        return has(sender, RELOAD_PERMISSION);
    }

    /**
     * Whether the sender may import the homes of another plugin.
     *
     * @param sender the sender
     * @return true when the sender may run {@code /easytp migrate-essentials}
     */
    private boolean mayMigrate(@NotNull CommandSender sender) {
        return has(sender, MIGRATE_PERMISSION);
    }

    private boolean mayInfo(@NotNull CommandSender sender) {
        return has(sender, INFO_PERMISSION);
    }

    /**
     * Whether the sender holds a permission, either directly or through the full administrator set.
     *
     * <p>The full administrator set is checked as well because a permission plugin is free to
     * ignore the {@code children} relations of {@code plugin.yml}; the administrator set is the
     * permission an operator grants on purpose, so it has to work everywhere.</p>
     *
     * @param sender     the sender
     * @param permission the permission to check
     * @return true when the sender holds the permission
     */
    private boolean has(@NotNull CommandSender sender, @NotNull String permission) {
        return sender.hasPermission(permission) || sender.hasPermission(ADMIN_PERMISSION);
    }

    private boolean mayUse(@NotNull CommandSender sender, @NotNull String subCommand) {
        return switch (subCommand) {
            case "info" -> mayInfo(sender);
            case "reload" -> mayReload(sender);
            case "migrate-essentials" -> mayMigrate(sender);
            default -> false;
        };
    }
}
