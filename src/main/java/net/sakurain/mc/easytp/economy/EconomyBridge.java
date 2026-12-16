package net.sakurain.mc.easytp.economy;

import org.bukkit.entity.Player;
import org.jetbrains.annotations.NotNull;

import java.util.UUID;

/**
 * The money side of EasyTP, reduced to the handful of operations the paid features need.
 *
 * <p>Two backends are supported and both are reached through reflection, for the same reason the
 * claim integration is: neither Vault nor EasyEconomy may become a compile-time dependency, or the
 * plugin would stop loading on a server that runs neither.</p>
 *
 * <ul>
 *   <li>{@link VaultEconomyBridge} — whatever economy plugin registered itself with Vault
 *       (XConomy, EssentialsX, CMI, …).</li>
 *   <li>{@link EasyEconomyBridge} — EasyEconomy's own balance table, bypassing Vault entirely. That
 *       is the fallback when Vault has no real economy plugin behind it.</li>
 * </ul>
 *
 * <p>Every method is safe to call from the thread that owns the player. None of them touch the
 * database: EasyEconomy keeps its balances in memory and Vault delegates to the economy plugin.</p>
 */
public interface EconomyBridge {

    /**
     * Whether this bridge can actually move money.
     *
     * <p>Callers must check this before offering a paid feature. An inactive bridge answers zero
     * balance and fails every withdrawal, but a feature that silently does nothing is worse than one
     * that explains why it is unavailable.</p>
     *
     * @return {@code true} when balances and withdrawals work
     */
    boolean isActive();

    /**
     * A short description for the console and for player-facing errors, e.g.
     * {@code VAULT:XConomy} or {@code EASYECONOMY}.
     *
     * @return the backend description
     */
    @NotNull
    String describe();

    /**
     * The player's balance.
     *
     * @param uuid the player
     * @return the balance, or {@code 0} when it cannot be read
     */
    double balance(@NotNull UUID uuid);

    /**
     * Whether the player can afford {@code amount}.
     *
     * @param uuid   the player
     * @param amount the amount
     * @return {@code true} when the balance covers it
     */
    boolean has(@NotNull UUID uuid, double amount);

    /**
     * Take money from a player.
     *
     * @param uuid   the player
     * @param amount the amount, must be positive
     * @param reason a reason recorded by the backend where it supports one
     * @return {@code true} when the money was taken
     */
    boolean withdraw(@NotNull UUID uuid, double amount, @NotNull String reason);

    /**
     * Give money to a player.
     *
     * @param uuid   the player
     * @param amount the amount, must be positive
     * @param reason a reason recorded by the backend where it supports one
     * @return {@code true} when the money arrived
     */
    boolean deposit(@NotNull UUID uuid, double amount, @NotNull String reason);

    /**
     * 存入尽可能多的金额，返回实际入账金额（可能因余额上限小于 {@code amount}）。
     */
    default double depositAmount(@NotNull UUID uuid, double amount, @NotNull String reason) {
        return deposit(uuid, amount, reason) ? amount : 0;
    }

    /**
     * 入账，余额上限导致的剩余部分尽可能转入信箱；返回已入账或已转入信箱的总金额。
     * 调用方可用 {@code amount - credit(...)} 得到确实未入账、需要退回/记录的部分。
     */
    default double credit(@NotNull UUID uuid, double amount, @NotNull String reason) {
        return depositAmount(uuid, amount, reason);
    }

    /**
     * Move money between two players, rolling back the withdrawal when the deposit fails.
     *
     * <p>The default implementation is what both backends use: neither exposes a native transfer, so
     * "withdraw then deposit, refund on failure" is the only correct sequence. It is not atomic
     * against a crash between the two steps, which is why the refund is attempted even when the
     * deposit throws.</p>
     *
     * @param from   the payer
     * @param to     the payee
     * @param amount the amount
     * @param reason the reason
     * @return {@code true} when the money arrived
     */
    default boolean transfer(@NotNull UUID from, @NotNull UUID to, double amount, @NotNull String reason) {
        if (amount <= 0 || from.equals(to)) {
            return false;
        }
        if (!withdraw(from, amount, reason)) {
            return false;
        }
        if (!deposit(to, amount, reason)) {
            deposit(from, amount, "refund: " + reason);
            return false;
        }
        return true;
    }

    /**
     * Format an amount the way the backend does, so prices read like the player's own balance.
     *
     * <p>The result already carries whatever marker the backend uses for its currency - a symbol, a
     * code, or a name - so a message must not append a second one. Templates therefore use only
     * {@code <price>} and never a companion {@code <currency>}; doing both produced strings such as
     * {@code 100.00 $ coins}.</p>
     *
     * @param amount the amount
     * @return the formatted amount
     */
    @NotNull
    String format(double amount);

    /**
     * Convenience overload that resolves the UUID for the caller.
     *
     * @param player the player
     * @return the balance
     */
    default double balance(@NotNull Player player) {
        return balance(player.getUniqueId());
    }
}
