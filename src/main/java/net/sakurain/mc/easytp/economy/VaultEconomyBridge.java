package net.sakurain.mc.easytp.economy;

import net.sakurain.mc.easytp.util.ConsoleLog;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.plugin.RegisteredServiceProvider;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * {@link EconomyBridge} backed by whatever economy plugin registered itself with Vault.
 *
 * <p>Reflection, not a compile-time dependency: Vault is optional, and pulling {@code VaultAPI} into
 * the build would put a second copy of the {@code net.milkbowl} classes on the compile classpath for
 * a plugin that must also load without it.</p>
 *
 * <p>The methods used — {@code getBalance}, {@code has}, {@code withdrawPlayer}, {@code depositPlayer},
 * {@code format} — are the stable core of the Vault API and have not
 * changed since 1.5. A provider that fails to answer one of them degrades that single operation
 * rather than breaking the integration.</p>
 */
public final class VaultEconomyBridge implements EconomyBridge {

    private final Object economy;
    private final String providerName;
    private final boolean vaultFallback;

    private final Method getBalance;
    private final Method has;
    private final Method withdrawPlayer;
    private final Method depositPlayer;
    private final Method format;
    private final Method isEnabled;

    private final AtomicBoolean failureReported = new AtomicBoolean();

    private VaultEconomyBridge(@NotNull Object economy, @NotNull String providerName, boolean vaultFallback,
                               @NotNull Method getBalance, @NotNull Method has,
                               @NotNull Method withdrawPlayer, @NotNull Method depositPlayer,
                               @NotNull Method format, @NotNull Method isEnabled) {
        this.economy = economy;
        this.providerName = providerName;
        this.vaultFallback = vaultFallback;
        this.getBalance = getBalance;
        this.has = has;
        this.withdrawPlayer = withdrawPlayer;
        this.depositPlayer = depositPlayer;
        this.format = format;
        this.isEnabled = isEnabled;
    }

    /**
     * Bind to the economy service registered with Vault.
     *
     * @return the bridge, or {@code null} when Vault is absent or no economy plugin registered
     */
    @Nullable
    public static VaultEconomyBridge tryHook() {
        if (Bukkit.getPluginManager().getPlugin("Vault") == null) {
            return null;
        }
        try {
            Class<?> economyClass = Class.forName("net.milkbowl.vault.economy.Economy");
            RegisteredServiceProvider<?> registration =
                    Bukkit.getServicesManager().getRegistration(economyClass);
            if (registration == null || registration.getProvider() == null) {
                return null;
            }
            Object provider = registration.getProvider();
            Class<?> providerClass = economyClass;
            String name = readProviderName(provider, economyClass);
            // Vault 2.x registers a built-in economy when no real economy plugin is installed. It is
            // usable, but it is not the same balance store as EasyEconomy's own table, so the caller
            // needs to know it is looking at a fallback rather than at a real economy plugin.
            boolean fallback = provider.getClass().getSimpleName().toLowerCase(java.util.Locale.ROOT)
                    .contains("vault");

            return new VaultEconomyBridge(provider, name, fallback,
                    resolve(providerClass, "getBalance", OfflinePlayer.class),
                    resolve(providerClass, "has", OfflinePlayer.class, double.class),
                    resolve(providerClass, "withdrawPlayer", OfflinePlayer.class, double.class),
                    resolve(providerClass, "depositPlayer", OfflinePlayer.class, double.class),
                    resolve(providerClass, "format", double.class),
                    resolve(providerClass, "isEnabled"));
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            ConsoleLog.warn("economy.vault-hook-failed", String.valueOf(e));
            return null;
        }
    }

    /**
     * 仅用于诊断：查看当前 Vault 的 Economy 服务注册了哪个实现。
     *
     * @return 服务注册信息；未安装 Vault 或 Economy 服务尚未注册时返回 {@code null}
     */
    @Nullable
    public static Registration inspect() {
        if (Bukkit.getPluginManager().getPlugin("Vault") == null) {
            return null;
        }
        try {
            Class<?> economyClass = Class.forName("net.milkbowl.vault.economy.Economy");
            RegisteredServiceProvider<?> registration =
                    Bukkit.getServicesManager().getRegistration(economyClass);
            if (registration == null || registration.getProvider() == null) {
                return null;
            }
            Object provider = registration.getProvider();
            String name = readProviderName(provider, economyClass);
            boolean fallback = provider.getClass().getSimpleName().toLowerCase(java.util.Locale.ROOT)
                    .contains("vault");
            return new Registration(name, provider.getClass().getName(), fallback);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            return null;
        }
    }

    /**
     * 诊断用：Vault Economy 服务当前注册的实现。
     *
     * @param providerName  经济插件通过 {@code getName()} 报告的名字
     * @param providerClass 实现类的全限定名
     * @param fallback      是否是 Vault 自带的兜底经济
     */
    public record Registration(@NotNull String providerName, @NotNull String providerClass, boolean fallback) {
    }

    @NotNull
    private static String readProviderName(@NotNull Object provider, @NotNull Class<?> economyClass) {
        try {
            Object name = resolve(economyClass, "getName").invoke(provider);
            if (name instanceof String text && !text.isBlank()) {
                return text;
            }
        } catch (ReflectiveOperationException | RuntimeException ignored) {
            // A provider without getName() is unusual but harmless: fall back to the class name.
        }
        return provider.getClass().getSimpleName();
    }

    private static Method resolve(@NotNull Class<?> owner, @NotNull String name, Class<?>... parameterTypes)
            throws NoSuchMethodException {
        Method method = owner.getMethod(name, parameterTypes);
        method.setAccessible(true);
        return method;
    }

    /**
     * Whether this bridge points at Vault's own built-in economy rather than at a real economy
     * plugin. Used by the factory to prefer a persistent balance store when one exists.
     *
     * @return {@code true} for Vault's fallback economy
     */
    public boolean isVaultFallback() {
        return vaultFallback;
    }

    @Override
    public boolean isActive() {
        try {
            return Boolean.TRUE.equals(isEnabled.invoke(economy));
        } catch (ReflectiveOperationException | RuntimeException e) {
            reportFailure(e);
            return false;
        }
    }

    @NotNull
    @Override
    public String describe() {
        return "VAULT:" + providerName;
    }

    @Override
    public double balance(@NotNull UUID uuid) {
        try {
            Object value = getBalance.invoke(economy, Bukkit.getOfflinePlayer(uuid));
            return value instanceof Number number ? number.doubleValue() : 0;
        } catch (ReflectiveOperationException | RuntimeException e) {
            reportFailure(e);
            return 0;
        }
    }

    @Override
    public boolean has(@NotNull UUID uuid, double amount) {
        try {
            return Boolean.TRUE.equals(has.invoke(economy, Bukkit.getOfflinePlayer(uuid), amount));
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
            Object response = withdrawPlayer.invoke(economy, Bukkit.getOfflinePlayer(uuid), amount);
            return succeeded(response);
        } catch (ReflectiveOperationException | RuntimeException e) {
            reportFailure(e);
            return false;
        }
    }

    @Override
    public boolean deposit(@NotNull UUID uuid, double amount, @NotNull String reason) {
        if (amount <= 0) {
            return false;
        }
        try {
            Object response = depositPlayer.invoke(economy, Bukkit.getOfflinePlayer(uuid), amount);
            return succeeded(response);
        } catch (ReflectiveOperationException | RuntimeException e) {
            reportFailure(e);
            return false;
        }
    }

    /**
     * Read {@code EconomyResponse.transactionSuccess()}.
     *
     * <p>Some forks return {@code null} from a failed call instead of a response object, and a few
     * older providers only expose the public {@code amount} field. Both are handled here so the
     * caller only ever sees a boolean.</p>
     */
    private static boolean succeeded(@Nullable Object response) {
        if (response == null) {
            return false;
        }
        try {
            Method success = response.getClass().getMethod("transactionSuccess");
            return Boolean.TRUE.equals(success.invoke(response));
        } catch (ReflectiveOperationException | RuntimeException ignored) {
            try {
                Field amount = response.getClass().getField("amount");
                Object value = amount.get(response);
                return value instanceof Number number && number.doubleValue() > 0;
            } catch (ReflectiveOperationException | RuntimeException e) {
                return false;
            }
        }
    }

    @NotNull
    @Override
    public String format(double amount) {
        try {
            Object formatted = format.invoke(economy, amount);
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
            ConsoleLog.warn("economy.vault-call-failed", describe(), String.valueOf(error));
        }
    }
}
