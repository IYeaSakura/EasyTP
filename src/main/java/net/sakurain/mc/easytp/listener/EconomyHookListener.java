package net.sakurain.mc.easytp.listener;

import net.sakurain.mc.easytp.EasyTPPlugin;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.server.ServiceRegisterEvent;
import org.bukkit.event.server.ServiceUnregisterEvent;
import org.bukkit.plugin.RegisteredServiceProvider;
import org.jetbrains.annotations.NotNull;

/**
 * 监听 Vault Economy 服务的注册与注销，让 EasyTP 的经济后端能跟上运行期的变化。
 *
 * <p>Vault 2.x 下 Economy 服务由实际经济插件（EssentialsX 等）在自己的启用流程后段才注册，
 * 而 EasyTP 的 {@code onEnable} 可能更早执行；只在启动时解析一次会让 AUTO 模式误选到
 * EasyEconomy 内置余额或 Vault 兜底经济，并且之后永不改变。经济插件重载时新旧实现交替也会
 * 触发同样的问题，因此这里同时处理注册与注销。</p>
 */
public class EconomyHookListener implements Listener {

    private static final String VAULT_ECONOMY_CLASS = "net.milkbowl.vault.economy.Economy";

    private final EasyTPPlugin plugin;

    public EconomyHookListener(@NotNull EasyTPPlugin plugin) {
        this.plugin = plugin;
    }

    @EventHandler
    public void onServiceRegister(@NotNull ServiceRegisterEvent event) {
        if (!isVaultEconomy(event.getProvider())) {
            return;
        }
        // 新实现已经可用：强制换用新解析出的后端实例（旧实例可能来自已被替换的 provider）。
        plugin.refreshEconomy("service-register", true);
    }

    @EventHandler
    public void onServiceUnregister(@NotNull ServiceUnregisterEvent event) {
        if (!isVaultEconomy(event.getProvider())) {
            return;
        }
        // 注销通常发生在经济插件重载、紧接着会重新注册的瞬间：稍等片刻再评估，
        // 避免在空窗期把经济后端切到并不合适的兜底再切回来。
        plugin.scheduleEconomyRecheck(20L, "service-unregister");
    }

    private static boolean isVaultEconomy(@NotNull RegisteredServiceProvider<?> provider) {
        return provider.getService() != null
                && VAULT_ECONOMY_CLASS.equals(provider.getService().getName());
    }
}
