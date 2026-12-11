package net.sakurain.mc.easytp.integration;

import net.sakurain.mc.easytp.EasyTPPlugin;
import net.sakurain.mc.easytp.util.ConsoleLog;
import org.bukkit.Bukkit;
import org.jetbrains.annotations.NotNull;

/**
 * Decides which {@link ClaimGuard} the server gets.
 *
 * <p>The GriefPrevention branch is the only place in the plugin that names a GriefPrevention class,
 * and it is reached only after the plugin manager has confirmed the plugin is installed. That
 * ordering is what keeps this JAR loadable on a server that has never heard of GriefPrevention: the
 * JVM resolves {@link GriefPreventionClaimGuard}'s own references lazily, and nothing touches them
 * on the other path.</p>
 */
public final class ClaimGuardFactory {

    private ClaimGuardFactory() {
    }

    /**
     * Create the guard for this server.
     *
     * @param plugin the plugin
     * @return a bound guard, or the no-op guard when the integration is off, unavailable or broken
     */
    @NotNull
    public static ClaimGuard create(@NotNull EasyTPPlugin plugin) {
        if (!plugin.getConfig().getBoolean("griefprevention.enabled", true)) {
            ConsoleLog.info("claims.hook-disabled", "griefprevention.enabled = false");
            return NoopClaimGuard.INSTANCE;
        }
        if (!Bukkit.getPluginManager().isPluginEnabled("GriefPrevention")) {
            ConsoleLog.info("claims.hook-disabled", "GriefPrevention not installed");
            return NoopClaimGuard.INSTANCE;
        }
        try {
            GriefPreventionClaimGuard guard = GriefPreventionClaimGuard.bind(plugin);
            guard.start();
            ConsoleLog.info("claims.hook-enabled",
                    guard.claimCount(),
                    guard.indexedCells(),
                    plugin.getConfig().getInt("griefprevention.rtp.padding", 32));
            return guard;
        } catch (Throwable error) {
            // A missing field, a renamed method, an unsupported GriefPrevention build: none of these
            // are worth taking the server down for. The plugin simply behaves as if no claim plugin
            // were installed, and the operator gets one line explaining why.
            ConsoleLog.warn("claims.hook-disabled", String.valueOf(error));
            return NoopClaimGuard.INSTANCE;
        }
    }
}
