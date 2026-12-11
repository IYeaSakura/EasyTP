package net.sakurain.mc.easytp.economy;

import net.sakurain.mc.easytp.EasyTPPlugin;
import net.sakurain.mc.easytp.util.ConsoleLog;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.Locale;

/**
 * Picks the economy backend from {@code economy.provider}.
 *
 * <p>Modes:</p>
 * <ul>
 *   <li>{@code AUTO} — Vault when a real economy plugin answers, otherwise EasyEconomy's own
 *       balances, otherwise Vault's built-in fallback, otherwise nothing.</li>
 *   <li>{@code VAULT} — Vault only.</li>
 *   <li>{@code EASYECONOMY} — EasyEconomy's own balances only, even when Vault would work.</li>
 *   <li>{@code NONE} — no economy; every paid feature is disabled.</li>
 * </ul>
 *
 * <p>{@code AUTO} deliberately skips Vault's built-in economy while EasyEconomy has a usable table.
 * Vault 2.x registers that fallback even with no economy plugin installed, and it is a different
 * balance store from EasyEconomy's database — charging a player from one while their shop spends
 * from the other is exactly the split the operator notices a week later.</p>
 */
public final class EconomyBridgeFactory {

    public static final String MODE_AUTO = "AUTO";
    public static final String MODE_VAULT = "VAULT";
    public static final String MODE_EASYECONOMY = "EASYECONOMY";
    public static final String MODE_NONE = "NONE";

    private EconomyBridgeFactory() {
        // utility class
    }

    /**
     * Build the bridge described by the configuration.
     *
     * @param plugin the plugin
     * @return the bridge, never {@code null}
     */
    @NotNull
    public static EconomyBridge create(@NotNull EasyTPPlugin plugin) {
        String configured = plugin.getConfig().getString("economy.provider", MODE_AUTO);
        String mode = configured == null ? MODE_AUTO : configured.trim().toUpperCase(Locale.ROOT);
        if (!MODE_AUTO.equals(mode) && !MODE_VAULT.equals(mode)
                && !MODE_EASYECONOMY.equals(mode) && !MODE_NONE.equals(mode)) {
            ConsoleLog.warn("economy.unknown-mode", configured, MODE_AUTO);
            mode = MODE_AUTO;
        }

        EconomyBridge bridge = switch (mode) {
            case MODE_NONE -> new NoopEconomyBridge();
            case MODE_VAULT -> forceVault();
            case MODE_EASYECONOMY -> forceEasyEconomy();
            default -> auto();
        };

        if (bridge.isActive()) {
            ConsoleLog.info("economy.hooked", bridge.describe());
        } else {
            ConsoleLog.warn("economy.inactive", mode);
        }
        return bridge;
    }

    @NotNull
    private static EconomyBridge forceVault() {
        VaultEconomyBridge vault = VaultEconomyBridge.tryHook();
        if (vault == null) {
            return new NoopEconomyBridge();
        }
        if (vault.isVaultFallback()) {
            ConsoleLog.warn("economy.vault-fallback", vault.describe());
        }
        return vault;
    }

    @NotNull
    private static EconomyBridge forceEasyEconomy() {
        EasyEconomyBridge easy = EasyEconomyBridge.tryHook();
        if (easy == null) {
            return new NoopEconomyBridge();
        }
        warnIfDelegating(easy);
        return easy;
    }

    /**
     * The {@code AUTO} decision, in the documented order.
     */
    @NotNull
    private static EconomyBridge auto() {
        VaultEconomyBridge vault = VaultEconomyBridge.tryHook();
        EasyEconomyBridge easy = EasyEconomyBridge.tryHook();

        // 1. A real economy plugin behind Vault is the best answer: other plugins see the same money.
        if (vault != null && !vault.isVaultFallback()) {
            return vault;
        }
        // 2. EasyEconomy's own table, but only when EasyEconomy itself is not delegating to Vault —
        //    otherwise its table is stale and the numbers would not match what players spend.
        if (easy != null && !easy.easyEconomyDelegatesToVault()) {
            return easy;
        }
        // 3. Vault's built-in fallback: usable, but not shared with anything else.
        if (vault != null) {
            ConsoleLog.warn("economy.vault-fallback", vault.describe());
            return vault;
        }
        // 4. EasyEconomy in Vault mode with no Vault economy: its table is the only thing left.
        if (easy != null) {
            warnIfDelegating(easy);
            return easy;
        }
        return new NoopEconomyBridge();
    }

    private static void warnIfDelegating(@Nullable EasyEconomyBridge easy) {
        if (easy != null && easy.easyEconomyDelegatesToVault()) {
            ConsoleLog.warn("economy.easyeconomy-delegating");
        }
    }
}
