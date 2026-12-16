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
 *
 * <p>The factory only decides which bridge is best <em>right now</em>. The plugin wraps the result
 * in a {@link SwappableEconomyBridge} and calls {@link #resolve(EasyTPPlugin)} again when a Vault
 * economy service registers late or re-registers after a reload.</p>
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
     * Build the bridge described by the configuration and report the outcome to the console.
     *
     * @param plugin the plugin
     * @return the bridge, never {@code null}
     */
    @NotNull
    public static EconomyBridge create(@NotNull EasyTPPlugin plugin) {
        String mode = normalize(plugin.getConfig().getString("economy.provider", MODE_AUTO), true);
        EconomyBridge bridge = switch (mode) {
            case MODE_NONE -> new NoopEconomyBridge();
            case MODE_VAULT -> forceVault();
            case MODE_EASYECONOMY -> forceEasyEconomy();
            default -> auto();
        };
        report(mode, bridge);
        return bridge;
    }

    /**
     * Resolve the bridge the current configuration asks for without writing to the console.
     *
     * <p>Used for re-resolution at runtime; callers log the outcome themselves, and only when the
     * backend actually changed, so a retry loop does not repeat the same warning four times.</p>
     *
     * @param plugin the plugin
     * @return the best bridge for the current state, never {@code null}
     */
    @NotNull
    public static EconomyBridge resolve(@NotNull EasyTPPlugin plugin) {
        String mode = normalizeMode(plugin.getConfig().getString("economy.provider", MODE_AUTO));
        return switch (mode) {
            case MODE_NONE -> new NoopEconomyBridge();
            case MODE_VAULT -> forceVault();
            case MODE_EASYECONOMY -> forceEasyEconomy();
            default -> auto();
        };
    }

    /**
     * 读取配置中的经济模式并规范化：去空白、转大写，未知取值退回 {@code AUTO}。
     *
     * @param configured 配置中的原始取值
     * @return 规范化后的模式，不会为 {@code null}
     */
    @NotNull
    public static String normalizeMode(@Nullable String configured) {
        return normalize(configured, false);
    }

    @NotNull
    private static String normalize(@Nullable String configured, boolean warn) {
        String mode = configured == null ? MODE_AUTO : configured.trim().toUpperCase(Locale.ROOT);
        if (!MODE_AUTO.equals(mode) && !MODE_VAULT.equals(mode)
                && !MODE_EASYECONOMY.equals(mode) && !MODE_NONE.equals(mode)) {
            if (warn) {
                ConsoleLog.warn("economy.unknown-mode", configured, MODE_AUTO);
            }
            return MODE_AUTO;
        }
        return mode;
    }

    /**
     * 把解析结果写入控制台：生效时报告后端描述，未生效时说明当前模式。
     *
     * @param mode   规范化后的配置模式
     * @param bridge 解析出来的后端
     */
    public static void report(@NotNull String mode, @NotNull EconomyBridge bridge) {
        if (bridge.isActive()) {
            ConsoleLog.info("economy.hooked", bridge.describe());
            if (bridge instanceof VaultEconomyBridge vault && vault.isVaultFallback()) {
                ConsoleLog.warn("economy.vault-fallback", vault.describe());
            }
            if (bridge instanceof EasyEconomyBridge easy && easy.easyEconomyDelegatesToVault()) {
                ConsoleLog.warn("economy.easyeconomy-delegating");
            }
        } else {
            ConsoleLog.warn("economy.inactive", mode);
        }
    }

    @NotNull
    private static EconomyBridge forceVault() {
        VaultEconomyBridge vault = VaultEconomyBridge.tryHook();
        return vault == null ? new NoopEconomyBridge() : vault;
    }

    @NotNull
    private static EconomyBridge forceEasyEconomy() {
        EasyEconomyBridge easy = EasyEconomyBridge.tryHook();
        return easy == null ? new NoopEconomyBridge() : easy;
    }

    /**
     * The {@code AUTO} decision, in the documented order.
     */
    @NotNull
    private static EconomyBridge auto() {
        VaultEconomyBridge vault = VaultEconomyBridge.tryHook();
        EasyEconomyBridge easy = EasyEconomyBridge.tryHook();
        String easyProvider = EasyEconomyBridge.activeProviderName();
        boolean easyInternalActive = easy != null
                && (easyProvider != null
                        ? "INTERNAL".equalsIgnoreCase(easyProvider.trim())
                        : !easy.easyEconomyDelegatesToVault());

        // 0. EasyEconomy 明确配置为内置货币时以它为准：即使服务器装了 Vault，
        //    也不能让 EasyTP 扣 Vault 的钱、EasyEconomy 商店扣内置的钱，形成两套账本。
        if (easyInternalActive) {
            return easy;
        }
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
            return vault;
        }
        // 4. EasyEconomy in Vault mode with no Vault economy: its table is the only thing left.
        if (easy != null) {
            return easy;
        }
        return new NoopEconomyBridge();
    }
}
