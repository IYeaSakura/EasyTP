package net.sakurain.mc.easytp.economy;

import org.bukkit.Bukkit;
import org.bukkit.plugin.Plugin;
import org.jetbrains.annotations.NotNull;

import java.util.Objects;
import java.util.UUID;

/**
 * 可热替换的经济桥接器。
 *
 * <p>EasyTP 的各个管理器在构造时拿到的是这个包装器，而不是某一次解析出来的具体桥接实例，
 * 因此底层后端可以在运行期被替换（例如 Vault 2.x 的经济服务晚于本插件注册，或经济插件重载后
 * 换了一个新的 provider 实例），所有已持有引用的调用点都会立即使用新后端，不需要重启。</p>
 *
 * <p>读路径通过 {@code volatile} 委托字段发布，写操作与调用方之间不额外加锁：具体桥接本身
 * 的线程安全由它自己负责。</p>
 */
public final class SwappableEconomyBridge implements EconomyBridge {

    private volatile EconomyBridge delegate;

    public SwappableEconomyBridge(@NotNull EconomyBridge initial) {
        this.delegate = Objects.requireNonNull(initial, "initial");
    }

    /**
     * 当前实际生效的后端。
     *
     * @return the active delegate, never {@code null}
     */
    @NotNull
    public EconomyBridge delegate() {
        return delegate;
    }

    /**
     * 尝试替换底层后端。
     *
     * <p>非强制模式下，如果新旧后端的描述与可用状态完全一致就当作没有变化，避免每轮重试都
     * 创建并替换实例（也会重置各桥接内部的失败提示标记）。强制模式用于 Vault 服务重新注册：
     * 此时描述可能相同，但旧 provider 实例已经失效，必须换新。</p>
     *
     * @param next  新解析出来的后端
     * @param force 是否无条件替换
     * @return 是否发生了替换
     */
    public synchronized boolean swap(@NotNull EconomyBridge next, boolean force) {
        EconomyBridge current = delegate;
        if (!force && current.getClass() == next.getClass()
                && current.describe().equals(next.describe())
                && current.isActive() == next.isActive()) {
            return false;
        }
        if (current == next) {
            return false;
        }
        delegate = next;
        return true;
    }

    @Override
    public boolean isActive() {
        return delegate.isActive();
    }

    @NotNull
    @Override
    public String describe() {
        return delegate.describe();
    }

    @Override
    public double balance(@NotNull UUID uuid) {
        return delegate.balance(uuid);
    }

    @Override
    public boolean has(@NotNull UUID uuid, double amount) {
        return delegate.has(uuid, amount);
    }

    @Override
    public boolean withdraw(@NotNull UUID uuid, double amount, @NotNull String reason) {
        boolean success = delegate.withdraw(uuid, amount, reason);
        if (success) {
            notifyEasyEconomySnapshot(uuid);
        }
        return success;
    }

    @Override
    public boolean deposit(@NotNull UUID uuid, double amount, @NotNull String reason) {
        boolean success = delegate.deposit(uuid, amount, reason);
        if (success) {
            notifyEasyEconomySnapshot(uuid);
        }
        return success;
    }

    @Override
    public double depositAmount(@NotNull UUID uuid, double amount, @NotNull String reason) {
        double deposited = delegate.depositAmount(uuid, amount, reason);
        if (deposited > 0) {
            notifyEasyEconomySnapshot(uuid);
        }
        return deposited;
    }

    @Override
    public double credit(@NotNull UUID uuid, double amount, @NotNull String reason) {
        double credited = delegate.credit(uuid, amount, reason);
        if (credited > 0) {
            notifyEasyEconomySnapshot(uuid);
        }
        return credited;
    }

    @Override
    public boolean transfer(@NotNull UUID from, @NotNull UUID to, double amount, @NotNull String reason) {
        boolean success = delegate.transfer(from, to, amount, reason);
        if (success) {
            notifyEasyEconomySnapshot(from);
            notifyEasyEconomySnapshot(to);
        }
        return success;
    }

    /**
     * EasyTP 直接走 EasyEconomy 内置 provider 或 Vault 扣费/入账时，不会经过 EasyEconomy
     * 的 {@code EconomyService}，因此这里通知 EasyEconomy 刷新余额排行榜快照。
     * 反射调用以保证 EasyTP 不依赖 EasyEconomy 编译期类；未安装时直接跳过。
     */
    private static void notifyEasyEconomySnapshot(@NotNull UUID uuid) {
        Plugin plugin = Bukkit.getPluginManager().getPlugin("EasyEconomy");
        if (plugin == null) {
            return;
        }
        try {
            Object service = plugin.getClass().getMethod("getEconomy").invoke(plugin);
            if (service == null) {
                return;
            }
            service.getClass().getMethod("syncSnapshot", UUID.class).invoke(service, uuid);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError ignored) {
            // EasyEconomy 版本不匹配或未启用：不影响 EasyTP 的扣费结果
        }
    }

    @NotNull
    @Override
    public String format(double amount) {
        return delegate.format(amount);
    }
}
