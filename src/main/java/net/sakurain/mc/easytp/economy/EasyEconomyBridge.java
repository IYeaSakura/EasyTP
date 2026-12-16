package net.sakurain.mc.easytp.economy;

import net.sakurain.mc.easytp.util.ConsoleLog;
import org.bukkit.Bukkit;
import org.bukkit.plugin.Plugin;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.lang.reflect.Method;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * {@link EconomyBridge} backed by EasyEconomy's own balance table.
 *
 * <p>EasyEconomy has two faces: when it finds a Vault economy it delegates to it, otherwise it keeps
 * balances in its own database. This bridge deliberately reaches for the second one — {@code
 * EconomyService.internal()} — because that is what "use EasyEconomy's built-in economy" means, and
 * because it keeps working on a server where Vault is installed but no real economy plugin is.</p>
 *
 * <p>Reflection again: EasyTP must load on a server without EasyEconomy, so no compile-time
 * dependency. The four methods used ({@code getBalance}, {@code has}, {@code withdraw}, {@code
 * deposit}) are the ones EasyEconomy's own shop calls, so they are as stable as its public API
 * gets.</p>
 */
public final class EasyEconomyBridge implements EconomyBridge {

    private final Object internal;
    private final boolean easyEconomyDelegatesToVault;

    private final Method getBalance;
    private final Method has;
    private final Method withdraw;
    private final Method deposit;
    @Nullable
    private final Method depositWithMailbox;
    private final Method format;

    private final AtomicBoolean failureReported = new AtomicBoolean();

    private EasyEconomyBridge(@NotNull Object internal, boolean delegatesToVault,
                              @NotNull Method getBalance, @NotNull Method has,
                              @NotNull Method withdraw, @NotNull Method deposit,
                              @Nullable Method depositWithMailbox,
                              @NotNull Method format) {
        this.internal = internal;
        this.easyEconomyDelegatesToVault = delegatesToVault;
        this.getBalance = getBalance;
        this.has = has;
        this.withdraw = withdraw;
        this.deposit = deposit;
        this.depositWithMailbox = depositWithMailbox;
        this.format = format;
    }

    /**
     * Bind to EasyEconomy's internal economy.
     *
     * @return the bridge, or {@code null} when EasyEconomy is absent or its API does not match
     */
    @Nullable
    public static EasyEconomyBridge tryHook() {
        Plugin easyEconomy = Bukkit.getPluginManager().getPlugin("EasyEconomy");
        if (easyEconomy == null) {
            return null;
        }
        try {
            Object service = easyEconomy.getClass().getMethod("getEconomy").invoke(easyEconomy);
            if (service == null) {
                return null;
            }
            // isInternal() tells us whether EasyEconomy itself is running on its own balances. When
            // it is not, its internal provider is unused and its numbers are stale, which the
            // factory reports instead of silently charging against a dead table.
            boolean delegates = false;
            try {
                Object internal = service.getClass().getMethod("isInternal").invoke(service);
                delegates = !Boolean.TRUE.equals(internal);
            } catch (NoSuchMethodException ignored) {
                // Older build without isInternal(): assume it owns its balances.
            }

            Object provider = service.getClass().getMethod("internal").invoke(service);
            if (provider == null) {
                return null;
            }
            Class<?> type = provider.getClass();
            Method withMailbox = null;
            try {
                withMailbox = resolve(type, "depositWithMailbox", UUID.class, double.class, String.class);
            } catch (NoSuchMethodException ignored) {
                // 旧版 EasyEconomy 没有信箱入账 API：退回普通 depositAmount
            }
            return new EasyEconomyBridge(provider, delegates,
                    resolve(type, "getBalance", UUID.class),
                    resolve(type, "has", UUID.class, double.class),
                    resolve(type, "withdraw", UUID.class, double.class, String.class),
                    resolve(type, "deposit", UUID.class, double.class, String.class),
                    withMailbox,
                    resolve(type, "format", double.class));
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            ConsoleLog.warn("economy.easyeconomy-hook-failed", String.valueOf(e));
            return null;
        }
    }

    /**
     * 仅用于诊断：读取 EasyEconomy 当前实际使用的经济来源名称。
     *
     * @return 例如 {@code VAULT:EssentialsX Economy} 或 {@code INTERNAL (...)}；未安装 EasyEconomy 时返回 {@code null}
     */
    @Nullable
    public static String activeProviderName() {
        Plugin easyEconomy = Bukkit.getPluginManager().getPlugin("EasyEconomy");
        if (easyEconomy == null) {
            return null;
        }
        try {
            Object service = easyEconomy.getClass().getMethod("getEconomy").invoke(easyEconomy);
            if (service == null) {
                return null;
            }
            Object provider = service.getClass().getMethod("provider").invoke(service);
            if (provider == null) {
                return null;
            }
            Object name = provider.getClass().getMethod("name").invoke(provider);
            if (name instanceof String text && !text.isBlank()) {
                return text;
            }
            return provider.getClass().getSimpleName();
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            return null;
        }
    }

    private static Method resolve(@NotNull Class<?> owner, @NotNull String name, Class<?>... parameterTypes)
            throws NoSuchMethodException {
        Method method = owner.getMethod(name, parameterTypes);
        method.setAccessible(true);
        return method;
    }

    /**
     * Whether EasyEconomy is itself delegating to Vault, which means its internal balances are not
     * the ones players actually spend.
     *
     * @return {@code true} when EasyEconomy's internal table is inactive
     */
    public boolean easyEconomyDelegatesToVault() {
        return easyEconomyDelegatesToVault;
    }

    @Override
    public boolean isActive() {
        return true;
    }

    @NotNull
    @Override
    public String describe() {
        return "EASYECONOMY";
    }

    @Override
    public double balance(@NotNull UUID uuid) {
        try {
            Object value = getBalance.invoke(internal, uuid);
            return value instanceof Number number ? number.doubleValue() : 0;
        } catch (ReflectiveOperationException | RuntimeException e) {
            reportFailure(e);
            return 0;
        }
    }

    @Override
    public boolean has(@NotNull UUID uuid, double amount) {
        try {
            return Boolean.TRUE.equals(has.invoke(internal, uuid, amount));
        } catch (ReflectiveOperationException | RuntimeException e) {
            reportFailure(e);
            return false;
        }
    }

    @Override
    public boolean withdraw(@NotNull UUID uuid, double amount, @NotNull String reason) {
        if (amount <= 0) {
            return false;
        }
        try {
            return Boolean.TRUE.equals(withdraw.invoke(internal, uuid, amount, reason));
        } catch (ReflectiveOperationException | RuntimeException e) {
            reportFailure(e);
            return false;
        }
    }

    @Override
    public boolean deposit(@NotNull UUID uuid, double amount, @NotNull String reason) {
        return depositAmount(uuid, amount, reason) > 0;
    }

    @Override
    public double depositAmount(@NotNull UUID uuid, double amount, @NotNull String reason) {
        if (amount <= 0) {
            return 0;
        }
        try {
            // EasyEconomy returns the amount actually deposited, not a boolean.
            Object value = deposit.invoke(internal, uuid, amount, reason);
            if (value instanceof Number number) {
                return Math.max(0, Math.min(amount, number.doubleValue()));
            }
        } catch (ReflectiveOperationException | RuntimeException e) {
            reportFailure(e);
        }
        return 0;
    }

    @Override
    public double credit(@NotNull UUID uuid, double amount, @NotNull String reason) {
        if (amount <= 0) {
            return 0;
        }
        if (depositWithMailbox != null) {
            try {
                Object value = depositWithMailbox.invoke(internal, uuid, amount, reason);
                if (value instanceof Number number) {
                    return Math.max(0, Math.min(amount, number.doubleValue()));
                }
                return 0;
            } catch (ReflectiveOperationException | RuntimeException e) {
                reportFailure(e);
                return 0;
            }
        }
        return depositAmount(uuid, amount, reason);
    }

    @NotNull
    @Override
    public String format(double amount) {
        try {
            Object formatted = format.invoke(internal, amount);
            if (formatted instanceof String text && !text.isBlank()) {
                return text;
            }
        } catch (ReflectiveOperationException | RuntimeException e) {
            reportFailure(e);
        }
        return String.valueOf(Math.round(amount));
    }


    private void reportFailure(@NotNull Throwable error) {
        if (failureReported.compareAndSet(false, true)) {
            ConsoleLog.warn("economy.easyeconomy-call-failed", String.valueOf(error));
        }
    }
}
