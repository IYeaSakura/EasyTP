package net.sakurain.mc.easytp.manager;

import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import net.sakurain.mc.easytp.EasyTPPlugin;
import net.sakurain.mc.easytp.economy.EconomyBridge;
import net.sakurain.mc.easytp.economy.PriceFormula;
import net.sakurain.mc.easytp.storage.HomeSlotRepository;
import net.sakurain.mc.easytp.util.ConsoleLog;
import net.sakurain.mc.easytp.util.DbExecutor;
import net.sakurain.mc.easytp.util.MessageUtil;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.NotNull;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Home slots: the base limit every player has, plus the ones they bought.
 *
 * <p>The purchased count is cached per player because {@link #limitFor} is called from
 * {@code /sethome} on the region thread, where a SQLite read would stall the tick. A cache miss
 * returns the base limit and schedules a load; the cache is warmed on join, so a player only sees
 * the base value for the fraction of a second before their join task runs.</p>
 *
 * <p>Purchases are the one operation that must be exactly right, so they are not decided from the
 * cache: the amount actually added is decided by the database transaction, and anything the player
 * paid for but did not receive is refunded.</p>
 */
public class HomeSlotManager {

    /** Guard against a typo turning one command into a thousand withdrawals. */
    private static final int MAX_PER_PURCHASE = 10;

    private final EasyTPPlugin plugin;
    private final HomeSlotRepository repository;
    private final DbExecutor dbExecutor;
    private final EconomyBridge economy;
    private final Map<UUID, Integer> purchased = new ConcurrentHashMap<>();
    /** 加载失败后已安排延迟重试的玩家，避免重复排队 */
    private final java.util.Set<UUID> loadRetryScheduled = ConcurrentHashMap.newKeySet();
    /** Guards against rapid repeat clicks: two purchases in flight would both price from the same
     *  cached step and enjoy the cheaper tier twice. */
    private final java.util.Set<UUID> purchasing = ConcurrentHashMap.newKeySet();

    private volatile boolean enabled = true;
    private volatile int base = 5;
    private volatile int max = 60;
    private volatile long firstPrice = 100;
    private volatile PriceFormula formula = PriceFormula.parse("x");

    public HomeSlotManager(@NotNull EasyTPPlugin plugin, @NotNull HomeSlotRepository repository,
                           @NotNull DbExecutor dbExecutor, @NotNull EconomyBridge economy) {
        this.plugin = plugin;
        this.repository = repository;
        this.dbExecutor = dbExecutor;
        this.economy = economy;
    }

    /**
     * Re-read {@code home.slots.*}. Called on enable and on every {@code /easytp reload}.
     */
    public void reload() {
        enabled = plugin.getConfig().getBoolean("home.slots.enabled", true);
        int legacyLimit = plugin.getConfig().getInt("home.max-homes", 5);
        base = Math.max(0, plugin.getConfig().getInt("home.slots.base", legacyLimit));
        max = Math.max(base, plugin.getConfig().getInt("home.slots.max", 60));
        firstPrice = Math.max(0, plugin.getConfig().getLong("home.slots.first-price", 100));

        String raw = plugin.getConfig().getString("home.slots.formula", "x");
        try {
            formula = PriceFormula.parse(raw == null || raw.isBlank() ? "x" : raw);
        } catch (IllegalArgumentException e) {
            ConsoleLog.warn("home-slots.invalid-formula", String.valueOf(raw), e.getMessage());
            formula = PriceFormula.parse("x");
        }
        ConsoleLog.info("home-slots.loaded", enabled ? "on" : "off", base, max,
                firstPrice, formula.raw());
    }

    /**
     * The effective home limit of a player.
     *
     * <p>Called from the region thread, so it only reads memory.</p>
     *
     * @param uuid the player
     * @return the number of homes the player may have
     */
    public int limitFor(@NotNull UUID uuid) {
        if (!enabled) {
            return plugin.getConfig().getInt("home.max-homes", 5);
        }
        Integer bought = purchased.get(uuid);
        if (bought == null) {
            // Not loaded yet: answer with the base limit and fetch the real number in the
            // background. /sethome will simply succeed once the cache is warm.
            load(uuid);
            return Math.min(max, base);
        }
        return Math.min(max, base + bought);
    }

    /**
     * Whether the purchase feature is on.
     *
     * @return {@code true} when players may buy slots
     */
    public boolean isEnabled() {
        return enabled;
    }

    /**
     * How many more slots a player may buy, from the cache.
     *
     * @param uuid the player
     * @return the remaining purchases, or {@code 0} when unknown or at the cap
     */
    public int remaining(@NotNull UUID uuid) {
        Integer bought = purchased.get(uuid);
        if (bought == null) {
            load(uuid);
            return max - base;
        }
        return Math.max(0, (max - base) - bought);
    }

    /**
     * The price of the player's next slot, from the cache.
     *
     * @param uuid the player
     * @return the price, or {@code -1} when the cache is not warm yet
     */
    public long nextPrice(@NotNull UUID uuid) {
        Integer bought = purchased.get(uuid);
        if (bought == null) {
            load(uuid);
            return -1;
        }
        if (bought >= max - base) {
            return -1;
        }
        return formula.priceAt(firstPrice, bought);
    }

    /**
     * Load a player's purchase count into the cache.
     *
     * @param uuid the player
     */
    public void load(@NotNull UUID uuid) {
        dbExecutor.execute(() -> {
            try {
                purchased.put(uuid, repository.purchased(uuid));
                loadRetryScheduled.remove(uuid);
            } catch (Exception e) {
                ConsoleLog.warn("home-slots.load-failed", e.getMessage());
                // 数据库短暂故障时安排延迟重试；玩家主动再触发也会重新加载
                if (loadRetryScheduled.add(uuid) && plugin.isEnabled()) {
                    plugin.getServer().getGlobalRegionScheduler().runDelayed(plugin, task -> {
                        loadRetryScheduled.remove(uuid);
                        if (plugin.isEnabled() && !purchased.containsKey(uuid)) {
                            load(uuid);
                        }
                    }, 100L);
                }
            }
        });
    }

    /**
     * Drop a player's cached count on quit.
     *
     * @param uuid the player
     */
    public void forget(@NotNull UUID uuid) {
        purchased.remove(uuid);
        loadRetryScheduled.remove(uuid);
    }

    /**
     * Tell a player where they stand and what the next slot costs.
     *
     * @param player the player
     */
    public void sendStatus(@NotNull Player player) {
        if (!enabled) {
            MessageUtil.send(player, "home-slot-disabled");
            return;
        }
        UUID uuid = player.getUniqueId();
        Integer bought = purchased.get(uuid);
        if (bought == null) {
            load(uuid);
            MessageUtil.send(player, "home-slot-not-ready");
            return;
        }
        int limit = Math.min(max, base + bought);
        int remaining = Math.max(0, (max - base) - bought);
        if (remaining == 0) {
            MessageUtil.send(player, "home-slot-status-maxed",
                    Placeholder.unparsed("current", String.valueOf(limit)),
                    Placeholder.unparsed("max", String.valueOf(max)),
                    Placeholder.unparsed("bought", String.valueOf(bought)));
            return;
        }
        long price = formula.priceAt(firstPrice, bought);
        MessageUtil.send(player, "home-slot-status",
                Placeholder.unparsed("current", String.valueOf(limit)),
                Placeholder.unparsed("max", String.valueOf(max)),
                Placeholder.unparsed("bought", String.valueOf(bought)),
                Placeholder.unparsed("remaining", String.valueOf(remaining)),
                Placeholder.component("price", MessageUtil.parseRaw(economy.format(price))));
    }

    /**
     * Buy one or more slots.
     *
     * <p>Order matters and is deliberate:</p>
     * <ol>
     *   <li>The price is computed from the cached count, so the player is charged what they were
     *       shown.</li>
     *   <li>Money is taken first. Taking it afterwards would let a player spend it during the
     *       database round-trip and end up with a free slot.</li>
     *   <li>The database decides how many slots are actually granted, because only it can enforce
     *       the cap atomically. Anything not granted is refunded.</li>
     * </ol>
     *
     * @param player the buyer
     * @param count  how many slots to buy
     */
    public void purchase(@NotNull Player player, int count) {
        if (!enabled) {
            MessageUtil.send(player, "home-slot-disabled");
            return;
        }
        if (!economy.isActive()) {
            MessageUtil.send(player, "home-slot-economy-unavailable");
            return;
        }
        int wanted = Math.max(1, Math.min(MAX_PER_PURCHASE, count));
        UUID uuid = player.getUniqueId();

        Integer bought = purchased.get(uuid);
        if (bought == null) {
            load(uuid);
            MessageUtil.send(player, "home-slot-not-ready");
            return;
        }
        int remaining = (max - base) - bought;
        if (remaining <= 0) {
            MessageUtil.send(player, "home-slot-status-maxed",
                    Placeholder.unparsed("current", String.valueOf(Math.min(max, base + bought))),
                    Placeholder.unparsed("max", String.valueOf(max)),
                    Placeholder.unparsed("bought", String.valueOf(bought)));
            return;
        }
        int actual = Math.min(wanted, remaining);
        if (!purchasing.add(uuid)) {
            MessageUtil.send(player, "home-slot-not-ready");
            return;
        }

        try {
        long total = 0;
        for (int i = 0; i < actual; i++) {
            total += formula.priceAt(firstPrice, bought + i);
        }
        double totalPaid = total;
        double balance = economy.balance(uuid);
        if (totalPaid > 0 && balance < totalPaid) {
            purchasing.remove(uuid);
            MessageUtil.send(player, "home-slot-insufficient",
                    Placeholder.component("price", MessageUtil.parseRaw(economy.format(totalPaid))),
                    Placeholder.component("balance", MessageUtil.parseRaw(economy.format(balance))));
            return;
        }
        if (totalPaid > 0 && !economy.withdraw(uuid, totalPaid, "buy home slots")) {
            purchasing.remove(uuid);
            MessageUtil.send(player, "home-slot-withdraw-failed");
            return;
        }

        final int requested = actual;
        dbExecutor.execute(() -> {
            try {
                int granted;
                try {
                    granted = repository.addWithinCap(uuid, requested, max - base);
                } catch (Exception e) {
                    ConsoleLog.severe("home-slots.save-failed", e.getMessage());
                    refund(player, uuid, bought, requested, totalPaid);
                    player.getScheduler().run(plugin, task -> MessageUtil.send(player, "database-error"), null);
                    return;
                }
                if (granted <= 0) {
                    refund(player, uuid, bought, requested, totalPaid);
                    player.getScheduler().run(plugin, task -> MessageUtil.send(player, "home-slot-status-maxed",
                            Placeholder.unparsed("current", String.valueOf(Math.min(max, base + bought))),
                            Placeholder.unparsed("max", String.valueOf(max)),
                            Placeholder.unparsed("bought", String.valueOf(bought))), null);
                    return;
                }
                if (granted < requested) {
                    refund(player, uuid, bought + granted, requested - granted, totalPaid);
                }
                purchased.put(uuid, bought + granted);
                int newLimit = Math.min(max, base + bought + granted);
                int grantedFinal = granted;
                player.getScheduler().run(plugin, task -> {
                    MessageUtil.send(player, "home-slot-bought",
                            Placeholder.unparsed("count", String.valueOf(grantedFinal)),
                            Placeholder.unparsed("current", String.valueOf(newLimit)),
                            Placeholder.unparsed("max", String.valueOf(max)));
                    sendStatus(player);
                }, null);
            } finally {
                // 无论成功、失败还是意外异常都要释放防连点标记
                purchasing.remove(uuid);
            }
        });
        } catch (RuntimeException e) {
            // 调度或报价过程中出现意外异常时同样释放防连点标记
            purchasing.remove(uuid);
            throw e;
        }
    }

    /**
     * Give back money for slots that were not granted.
     *
     * <p>Runs on the database thread, so the actual economy call is handed to the player's own
     * region scheduler (with the retired callback as a fallback when the player is offline).
     * This keeps the call out of the DB worker and avoids touching player-bound economy state
     * from a foreign Folia region thread.</p>
     */
    private void refund(@NotNull Player player, @NotNull UUID uuid, int fromStep, int count, double fallbackTotal) {
        long amount = 0;
        for (int i = 0; i < count; i++) {
            amount += formula.priceAt(firstPrice, fromStep + i);
        }
        double refund = amount > 0 ? amount : fallbackTotal;
        if (refund <= 0) {
            return;
        }
        final double amountToRefund = refund;
        Runnable deliver = () -> {
            double credited = economy.credit(uuid, amountToRefund, "refund home slots");
            if (credited < amountToRefund - 0.000001) {
                ConsoleLog.warn("home-slots.refund-failed", String.valueOf(amountToRefund - credited));
            }
        };
        player.getScheduler().run(plugin, scheduled -> deliver.run(), deliver::run);
    }
}
