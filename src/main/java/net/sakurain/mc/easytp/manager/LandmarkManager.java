package net.sakurain.mc.easytp.manager;

import io.papermc.paper.threadedregions.scheduler.ScheduledTask;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import net.sakurain.mc.easytp.EasyTPPlugin;
import net.sakurain.mc.easytp.economy.EconomyBridge;
import net.sakurain.mc.easytp.gui.LandmarkBlacklistGui;
import net.sakurain.mc.easytp.gui.LandmarkEditGui;
import net.sakurain.mc.easytp.gui.LandmarkHelpGui;
import net.sakurain.mc.easytp.gui.LandmarkListGui;
import net.sakurain.mc.easytp.integration.ClaimGuard;
import net.sakurain.mc.easytp.storage.LandmarkBlacklistRepository;
import net.sakurain.mc.easytp.storage.LandmarkData;
import net.sakurain.mc.easytp.storage.LandmarkHeatRepository;
import net.sakurain.mc.easytp.storage.LandmarkRepository;
import net.sakurain.mc.easytp.storage.MetaRepository;
import net.sakurain.mc.easytp.util.ConsoleLog;
import net.sakurain.mc.easytp.util.DbExecutor;
import net.sakurain.mc.easytp.util.DebugLog;
import net.sakurain.mc.easytp.util.MessageUtil;
import net.sakurain.mc.easytp.util.NameValidator;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.time.LocalDate;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;

/**
 * World landmarks: player-owned teleport points that compete for visibility through a heat score.
 *
 * <p>The design goal is a self-limiting public transport network. Creating one costs money, so they
 * are not spammed; a teleport may charge a fee, so a well-placed landmark earns its owner something;
 * and heat — earned only by other players actually travelling there, capped per player per day, and
 * decayed daily — decides the order of the list. Nothing about that can be bought outright except a
 * modest amount of heat, and even that is a money sink rather than a way to jump the queue for free.</p>
 *
 * <p>Every database read happens on the database thread, and every message or inventory touch is
 * handed back to the player's own region thread through {@link TeleportManager#runOnPlayer}, because
 * on Folia those are different threads.</p>
 */
public class LandmarkManager {

    /** How many heat points one teleport grants to the destination. */
    private static final String META_DECAY_DAY = "landmark.decay.day";

    private final EasyTPPlugin plugin;
    private final LandmarkRepository repository;
    private final LandmarkHeatRepository heatRepository;
    private final MetaRepository metaRepository;
    private final DbExecutor dbExecutor;
    private final EconomyBridge economy;
    private final ClaimGuard claimGuard;
    private final TeleportManager teleportManager;
    private final LandmarkListGui listGui;
    private final LandmarkEditGui editGui;
    private final LandmarkHelpGui helpGui;
    private final LandmarkBlacklistRepository blacklistRepository;
    private final LandmarkBlacklistGui blacklistGui;

    /** Name snapshot for tab completion, refreshed after every mutation. */
    private volatile List<String> names = List.of();
    private volatile ScheduledTask decayTask;
    /** 地标黑名单缓存：landmarkId -> 玩家键（UUID 字符串或 name:小写玩家名）。 */
    private volatile java.util.Map<Long, Set<String>> blacklistKeysByLandmark = java.util.Map.of();

    public LandmarkManager(@NotNull EasyTPPlugin plugin, @NotNull LandmarkRepository repository,
                           @NotNull LandmarkHeatRepository heatRepository, @NotNull MetaRepository metaRepository,
                           @NotNull DbExecutor dbExecutor, @NotNull EconomyBridge economy,
                           @NotNull ClaimGuard claimGuard, @NotNull TeleportManager teleportManager,
                           @NotNull LandmarkListGui listGui, @NotNull LandmarkEditGui editGui,
                           @NotNull LandmarkHelpGui helpGui,
                           @NotNull LandmarkBlacklistRepository blacklistRepository,
                           @NotNull LandmarkBlacklistGui blacklistGui) {
        this.plugin = plugin;
        this.repository = repository;
        this.heatRepository = heatRepository;
        this.metaRepository = metaRepository;
        this.dbExecutor = dbExecutor;
        this.economy = economy;
        this.claimGuard = claimGuard;
        this.teleportManager = teleportManager;
        this.listGui = listGui;
        this.editGui = editGui;
        this.helpGui = helpGui;
        this.blacklistRepository = blacklistRepository;
        this.blacklistGui = blacklistGui;
    }

    // region Configuration

    private boolean enabled() {
        return plugin.getConfig().getBoolean("swarp.enabled", true);
    }

    private double createCost() {
        return nonNegativeDouble("swarp.create-cost", 20000);
    }

    private int maxPerPlayer() {
        return Math.max(1, plugin.getConfig().getInt("swarp.max-per-player", 5));
    }

    private int loreMaxLength() {
        return Math.max(1, plugin.getConfig().getInt("swarp.lore-max-length", 32));
    }

    private double buyPricePerHundred() {
        return nonNegativeDouble("swarp.heat.buy-price-per-100", 1000);
    }

    /**
     * 读取非负配置金额；NaN / Infinity 会让 {@code Math.max(0, v)} 仍返回 NaN 并让付费功能变免费，
     * 因此统一回退到默认值。
     */
    private double nonNegativeDouble(String path, double defaultValue) {
        double value = plugin.getConfig().getDouble(path, defaultValue);
        return Double.isFinite(value) ? Math.max(0, value) : defaultValue;
    }

    private int heatPerTeleport() {
        return Math.max(0, plugin.getConfig().getInt("swarp.heat.per-teleport", 10));
    }

    private int dailyHeatBudget() {
        return Math.max(0, plugin.getConfig().getInt("swarp.heat.daily-per-player", 100));
    }

    /**
     * Re-read the configuration, rebuild the name snapshot and re-arm the decay task.
     */
    public void reload() {
        refreshNames();
        refreshBlacklist();
        restartDecayTask();
        ConsoleLog.info("swarp.loaded", enabled() ? "on" : "off", createCost(),
                maxPerPlayer(), heatPerTeleport(), dailyHeatBudget());
    }

    // endregion

    // region Listing

    /**
     * Open the landmark list, hottest first, at the first page.
     *
     * @param player the player
     */
    public void openList(@NotNull Player player) {
        openList(player, 0);
    }

    /**
     * Open the landmark list at a page.
     *
     * @param player the player
     * @param page   zero-based page index
     */
    public void openList(@NotNull Player player, int page) {
        if (!enabled()) {
            MessageUtil.send(player, "feature-disabled");
            return;
        }
        dbExecutor.execute(() -> {
            List<LandmarkData> landmarks;
            try {
                landmarks = repository.findAllByHeat();
            } catch (Exception e) {
                ConsoleLog.warn("swarp.load-failed", e.getMessage());
                teleportManager.runOnPlayer(player, () -> MessageUtil.send(player, "database-error"));
                return;
            }
            publishNames(landmarks);
            teleportManager.runOnPlayer(player, () -> listGui.open(player, landmarks, page));
        });
    }

    /**
     * Open the explanation screen.
     *
     * <p>{@code /swarp help} used to print eight lines of command syntax. The menu answers the same
     * question without asking the player to read a command list, and it is the only way to discover
     * the right-click and shift-right-click rules from inside the inventory.</p>
     *
     * @param player the player
     */
    public void openHelp(@NotNull Player player) {
        if (!enabled()) {
            MessageUtil.send(player, "feature-disabled");
            return;
        }
        helpGui.open(player);
    }

    /**
     * Names for tab completion.
     *
     * @return the cached landmark names
     */
    @NotNull
    public List<String> names() {
        return names;
    }

    /**
     * Look up a landmark and hand it back on the player's thread.
     *
     * @param player    the player
     * @param name      the landmark name
     * @param onFound   what to do with it
     * @param onMissing what to do when it does not exist
     */
    public void load(@NotNull Player player, @NotNull String name,
                     @NotNull java.util.function.Consumer<LandmarkData> onFound, @NotNull Runnable onMissing) {
        dbExecutor.execute(() -> {
            LandmarkData landmark;
            try {
                landmark = repository.findByName(name);
            } catch (Exception e) {
                ConsoleLog.warn("swarp.load-failed", e.getMessage());
                teleportManager.runOnPlayer(player, () -> MessageUtil.send(player, "database-error"));
                return;
            }
            if (landmark == null) {
                teleportManager.runOnPlayer(player, onMissing);
                return;
            }
            teleportManager.runOnPlayer(player, () -> onFound.accept(landmark));
        });
    }

    // endregion

    // region Creation and deletion

    /**
     * Create a landmark at the player's current position.
     *
     * <p>The claim rule is stricter than everywhere else in this plugin: the player must
     * <em>own</em> the claim, not merely be trusted in it. A landmark is a permanent public
     * teleport point inside someone's base — being allowed to build there is not the same as being
     * allowed to invite the whole server.</p>
     *
     * @param player the creator
     * @param name   the landmark name
     */
    public void create(@NotNull Player player, @NotNull String name) {
        create(player, name, null);
    }

    /**
     * Create a landmark, then hand control back to the caller.
     *
     * <p>The {@code afterSuccess} hook exists for the GUI route: the player typed the name into
     * chat, and on success belongs back in the editor for the landmark they just paid for. It runs
     * on the player's thread after the row is written, which is also the only place an inventory may
     * be opened on Folia.</p>
     *
     * @param player       the creator
     * @param name         the landmark name
     * @param afterSuccess run on the player's thread once the row exists, or {@code null}
     */
    public void create(@NotNull Player player, @NotNull String name, @Nullable Runnable afterSuccess) {
        if (!enabled()) {
            MessageUtil.send(player, "feature-disabled");
            return;
        }
        if (!NameValidator.isValidLocationName(name)) {
            MessageUtil.send(player, "swarp-invalid-name");
            return;
        }
        if (!claimAllowsCreation(player)) {
            return;
        }

        double cost = createCost();
        boolean bypassCost = player.hasPermission("easytp.command.swarp.admin");
        if (cost > 0 && !bypassCost) {
            if (!economy.isActive()) {
                MessageUtil.send(player, "swarp-economy-unavailable");
                return;
            }
            double balance = economy.balance(player.getUniqueId());
            if (balance < cost) {
                MessageUtil.send(player, "swarp-insufficient",
                        Placeholder.component("price", MessageUtil.parseRaw(economy.format(cost))),
                        Placeholder.component("balance", MessageUtil.parseRaw(economy.format(balance))));
                return;
            }
        }

        Location location = player.getLocation().clone();
        UUID uuid = player.getUniqueId();
        String ownerName = player.getName();
        LandmarkData draft = new LandmarkData(0L, uuid, ownerName, name,
                location.getWorld() == null ? "world" : location.getWorld().getName(),
                location.getX(), location.getY(), location.getZ(), location.getYaw(), location.getPitch(),
                null, null, null, null, 0, 0, 0, 0);

        // Charged before the insert, refunded if the insert is refused. The alternative — insert
        // first and charge afterwards — would let a player create a landmark with no money whenever
        // the economy call fails.
        boolean needsCharge = cost > 0 && !bypassCost;
        boolean charged = needsCharge && economy.withdraw(uuid, cost, "create landmark " + name);
        if (needsCharge && !charged) {
            // 余额预检通过但实际扣款失败（外部经济插件报错/账户不可用）时必须中止创建，
            // 否则地标会被免费创建。
            MessageUtil.send(player, "swarp-withdraw-failed");
            return;
        }

        dbExecutor.execute(() -> {
            long id;
            try {
                id = repository.insert(draft, maxPerPlayer());
            } catch (java.sql.SQLIntegrityConstraintViolationException duplicate) {
                refund(player, uuid, cost, charged);
                teleportManager.runOnPlayer(player, () -> MessageUtil.send(player, "swarp-name-exists",
                        Placeholder.unparsed("name", name)));
                return;
            } catch (Exception e) {
                ConsoleLog.severe("swarp.create-failed", e.getMessage());
                refund(player, uuid, cost, charged);
                teleportManager.runOnPlayer(player, () -> MessageUtil.send(player, "database-error"));
                return;
            }
            if (id < 0) {
                refund(player, uuid, cost, charged);
                teleportManager.runOnPlayer(player, () -> MessageUtil.send(player, "swarp-limit-reached",
                        Placeholder.unparsed("max", String.valueOf(maxPerPlayer()))));
                return;
            }
            addName(name);
            teleportManager.runOnPlayer(player, () -> {
                MessageUtil.send(player, "swarp-created",
                        Placeholder.unparsed("name", name),
                        MessageUtil.coord("x", location.getX()),
                        MessageUtil.coord("y", location.getY()),
                        MessageUtil.coord("z", location.getZ()),
                        Placeholder.component("price", MessageUtil.parseRaw(economy.format(cost))));
                runIfPresent(afterSuccess);
            });
        });
    }

    /**
     * Check the claim rule and explain a refusal.
     *
     * @return {@code true} when creation may proceed
     */
    private boolean claimAllowsCreation(@NotNull Player player) {
        if (!plugin.getConfig().getBoolean("swarp.require-own-claim", true)) {
            return true;
        }
        if (!claimGuard.isActive() || player.hasPermission("easytp.command.swarp.admin")) {
            return true;
        }
        if (claimGuard.isClaimOwner(player, player.getLocation())) {
            return true;
        }
        ClaimGuard.ClaimRef claim = claimGuard.claimAt(player.getLocation());
        if (claim == null) {
            MessageUtil.send(player, "swarp-claim-required");
        } else {
            MessageUtil.send(player, "swarp-claim-not-owner",
                    Placeholder.component("owner", ownerComponent(claim)));
        }
        return false;
    }

    /**
     * Delete a landmark the player owns, or any landmark for an administrator.
     *
     * @param player the player
     * @param name   the landmark name
     */
    public void delete(@NotNull Player player, @NotNull String name) {
        if (!enabled()) {
            MessageUtil.send(player, "feature-disabled");
            return;
        }
        load(player, name, landmark -> {
            if (!mayManage(player, landmark)) {
                MessageUtil.send(player, "swarp-not-owner");
                return;
            }
            dbExecutor.execute(() -> {
                try {
                    repository.delete(landmark.id());
                    blacklistRepository.deleteByLandmark(landmark.id());
                    forgetLandmarkBlacklist(landmark.id());
                } catch (Exception e) {
                    ConsoleLog.severe("swarp.delete-failed", e.getMessage());
                    teleportManager.runOnPlayer(player, () -> MessageUtil.send(player, "database-error"));
                    return;
                }
                removeName(landmark.name());
                teleportManager.runOnPlayer(player, () -> MessageUtil.send(player, "swarp-deleted",
                        Placeholder.unparsed("name", landmark.name())));
            });
        }, () -> MessageUtil.send(player, "swarp-not-found", Placeholder.unparsed("name", name)));
    }

    // endregion

    // region Teleport

    /**
     * Teleport a player to a landmark.
     *
     * <p>The fee is taken on arrival, not when the countdown starts. A cancelled countdown (the
     * player moved, took damage, logged out) would otherwise charge for a trip that never happened,
     * and the countdown has no failure callback to hang a refund on.</p>
     *
     * @param player the traveller
     * @param name   the landmark name
     */
    public void teleport(@NotNull Player player, @NotNull String name) {
        if (!enabled()) {
            MessageUtil.send(player, "feature-disabled");
            return;
        }
        if (!teleportManager.checkDimension(player, "swarp")) {
            return;
        }
        load(player, name, landmark -> {
            if (!landmark.isOwnedBy(player.getUniqueId())
                    && isBlacklistedFor(player, landmark.id())) {
                MessageUtil.send(player, "swarp-blacklisted");
                return;
            }
            startTeleport(player, landmark);
        }, () -> MessageUtil.send(player, "swarp-not-found", Placeholder.unparsed("name", name)));
    }

    private void startTeleport(@NotNull Player player, @NotNull LandmarkData landmark) {
        Location destination = landmark.toLocation();
        if (destination == null) {
            MessageUtil.send(player, "swarp-world-unloaded");
            return;
        }
        if (!teleportManager.checkCrossDimension(player, player.getWorld(), destination.getWorld())) {
            return;
        }
        if (!teleportManager.checkCooldown(player, "swarp")) {
            return;
        }
        double price = landmark.price();
        boolean selfVisit = landmark.isOwnedBy(player.getUniqueId());
        if (price > 0 && !selfVisit) {
            if (!economy.isActive()) {
                MessageUtil.send(player, "swarp-economy-unavailable");
                return;
            }
            if (economy.balance(player.getUniqueId()) < price) {
                MessageUtil.send(player, "swarp-insufficient",
                        Placeholder.component("price", MessageUtil.parseRaw(economy.format(price))),
                        Placeholder.component("balance",
                                MessageUtil.parseRaw(economy.format(economy.balance(player.getUniqueId())))));
                return;
            }
            // Take the fee up front. Charging only after arrival let a player who spent the money
            // during the countdown arrive for free. If the trip is aborted (moved, damaged, quits
            // or teleport fails) the abort callback refunds it.
            if (!economy.withdraw(player.getUniqueId(), price, "landmark " + landmark.name())) {
                MessageUtil.send(player, "swarp-payment-failed");
                return;
            }
        }
        final boolean prepaid = price > 0 && !selfVisit;
        MessageUtil.send(player, "swarp-teleporting", Placeholder.unparsed("name", landmark.name()));
        teleportManager.startDelayedTeleport(player, destination, "swarp",
                () -> onArrived(player, landmark, prepaid),
                null,
                () -> {
                    if (prepaid) {
                        refundLandmark(player, price, "refund landmark " + landmark.name());
                    }
                });
    }

    /**
     * Charge the fee, announce the arrival and award heat.
     */
    private void onArrived(@NotNull Player player, @NotNull LandmarkData landmark, boolean prepaid) {
        teleportManager.setCooldown(player, "swarp");
        // The owner travelling to their own landmark pays nothing: a transfer to oneself is not a
        // transfer, and charging it would either fail or silently burn the fee.
        boolean selfVisit = landmark.isOwnedBy(player.getUniqueId());
        double price = landmark.price();
        if (prepaid && price > 0 && !selfVisit) {
            if (economy.isActive()) {
                double credited = economy.credit(landmark.ownerUuid(), price, "landmark visit " + landmark.name());
                double shortfall = Math.max(0.0, price - credited);
                if (credited > 0.000001) {
                    notifyOwner(landmark, player.getName(), credited);
                }
                if (shortfall > 0.000001) {
                    // 余额上限未入账的部分退回访客，避免部分金额蒸发
                    refundLandmark(player, shortfall, "refund landmark payment " + landmark.name());
                }
                if (credited <= 0.000001) {
                    MessageUtil.send(player, "swarp-payment-failed");
                }
            } else {
                refundLandmark(player, price, "refund landmark " + landmark.name());
            }
        }
        MessageUtil.send(player, "swarp-arrived", Placeholder.unparsed("name", landmark.name()));
        grantHeat(player, landmark);
    }

    /**
     * Refund a landmark fee without depending on the thread that cancelled the teleport.
     */
    private void refundLandmark(@NotNull Player player, double amount, @NotNull String reason) {
        if (amount <= 0) {
            return;
        }
        Runnable deliver = () -> {
            double credited = economy.credit(player.getUniqueId(), amount, reason);
            if (credited < amount - 0.000001) {
                ConsoleLog.warn("swarp.refund-failed", String.valueOf(amount - credited));
            }
        };
        player.getScheduler().run(plugin, scheduled -> deliver.run(), deliver::run);
    }

    private void notifyOwner(@NotNull LandmarkData landmark, @NotNull String visitor, double price) {
        Player owner = Bukkit.getPlayer(landmark.ownerUuid());
        if (owner == null || visitor.equals(owner.getName())) {
            return;
        }
        owner.getScheduler().run(plugin, task -> MessageUtil.send(owner, "swarp-payment-received",
                Placeholder.unparsed("player", visitor),
                Placeholder.unparsed("name", landmark.name()),
                Placeholder.component("amount", MessageUtil.parseRaw(economy.format(price)))), null);
    }

    /**
     * Award heat for a visit, within the visitor's daily budget.
     */
    private void grantHeat(@NotNull Player player, @NotNull LandmarkData landmark) {
        int perTeleport = heatPerTeleport();
        int budget = dailyHeatBudget();
        if (perTeleport <= 0 || budget <= 0) {
            return;
        }
        // The owner travelling to their own landmark must not be able to inflate it for free.
        if (!plugin.getConfig().getBoolean("swarp.heat.owner-contributes", false)
                && landmark.isOwnedBy(player.getUniqueId())) {
            return;
        }
        UUID uuid = player.getUniqueId();
        String day = LocalDate.now().toString();
        String name = landmark.name();
        dbExecutor.execute(() -> {
            int granted;
            try {
                granted = heatRepository.addWithinBudget(uuid, day, perTeleport, budget);
            } catch (Exception e) {
                ConsoleLog.warn("swarp.heat-failed", e.getMessage());
                return;
            }
            if (granted <= 0) {
                teleportManager.runOnPlayer(player, () -> MessageUtil.send(player, "swarp-heat-daily-capped",
                        Placeholder.unparsed("daily", String.valueOf(budget))));
                return;
            }
            try {
                repository.addHeat(landmark.id(), granted);
            } catch (Exception e) {
                ConsoleLog.warn("swarp.heat-failed", e.getMessage());
                return;
            }
            teleportManager.runOnPlayer(player, () -> MessageUtil.send(player, "swarp-heat-gained",
                    Placeholder.unparsed("heat", String.valueOf(granted)),
                    Placeholder.unparsed("name", name),
                    Placeholder.unparsed("daily", String.valueOf(budget))));
        });
    }

    // endregion

    // region Editing

    /**
     * Open the edit GUI for a landmark the player may manage.
     *
     * @param player the player
     * @param name   the landmark name
     */
    public void openEdit(@NotNull Player player, @NotNull String name) {
        load(player, name, landmark -> {
            if (!mayManage(player, landmark)) {
                MessageUtil.send(player, "swarp-not-owner");
                return;
            }
            editGui.open(player, landmark);
        }, () -> MessageUtil.send(player, "swarp-not-found", Placeholder.unparsed("name", name)));
    }

    /**
     * Open the icon picker for a landmark the player may manage.
     *
     * @param player the player
     * @param name   the landmark name
     */
    public void openIconPicker(@NotNull Player player, @NotNull String name) {
        load(player, name, landmark -> {
            if (!mayManage(player, landmark)) {
                MessageUtil.send(player, "swarp-not-owner");
                return;
            }
            LandmarkEditGui.IconPicker.open(plugin, player, landmark.name());
        }, () -> MessageUtil.send(player, "swarp-not-found", Placeholder.unparsed("name", name)));
    }

    /**
     * Set the icon material.
     *
     * @param player       the player
     * @param name         the landmark name
     * @param material     the material, or {@code null} to clear it
     * @param afterSuccess run on the player's thread once the write landed, or {@code null}
     */
    public void setIcon(@NotNull Player player, @NotNull String name, @Nullable Material material,
                        @Nullable Runnable afterSuccess) {
        String stored = material == null ? null : material.name();
        mutate(player, name,
                landmark -> repository.updateIcon(landmark.id(), stored),
                landmark -> {
                    MessageUtil.send(player, material == null ? "swarp-icon-cleared" : "swarp-icon-set",
                            Placeholder.unparsed("material", material == null ? "-" : material.name()));
                    runIfPresent(afterSuccess);
                });
    }

    /**
     * Set one of the three lore lines.
     *
     * @param player       the player
     * @param name         the landmark name
     * @param line         1, 2 or 3
     * @param text         the text, empty to clear
     * @param afterSuccess run on the player's thread once the write landed, or {@code null}
     */
    public void setLore(@NotNull Player player, @NotNull String name, int line, @NotNull String text,
                        @Nullable Runnable afterSuccess) {
        if (line < 1 || line > 3) {
            MessageUtil.send(player, "swarp-usage");
            return;
        }
        String trimmed = text.trim();
        int max = loreMaxLength();
        if (trimmed.length() > max) {
            MessageUtil.send(player, "swarp-lore-too-long", Placeholder.unparsed("max", String.valueOf(max)));
            return;
        }
        mutate(player, name,
                landmark -> repository.updateLore(landmark.id(), line, trimmed.isEmpty() ? null : trimmed),
                landmark -> {
                    MessageUtil.send(player, "swarp-lore-set",
                            Placeholder.unparsed("line", String.valueOf(line)),
                            Placeholder.unparsed("text", trimmed.isEmpty() ? "-" : trimmed));
                    runIfPresent(afterSuccess);
                });
    }

    /**
     * Set the per-teleport fee.
     *
     * @param player       the player
     * @param name         the landmark name
     * @param price        the fee, {@code 0} for free
     * @param afterSuccess run on the player's thread once the write landed, or {@code null}
     */
    public void setPrice(@NotNull Player player, @NotNull String name, double price,
                         @Nullable Runnable afterSuccess) {
        if (price < 0 || !Double.isFinite(price)) {
            MessageUtil.send(player, "swarp-price-invalid");
            return;
        }
        mutate(player, name,
                landmark -> repository.updatePrice(landmark.id(), price),
                landmark -> {
                    MessageUtil.send(player, "swarp-price-set",
                            Placeholder.component("price", MessageUtil.parseRaw(economy.format(price))));
                    runIfPresent(afterSuccess);
                });
    }

    private static void runIfPresent(@Nullable Runnable action) {
        if (action != null) {
            action.run();
        }
    }

    /**
     * Buy heat for a landmark.
     *
     * @param player       the buyer, who must own the landmark
     * @param name         the landmark name
     * @param heat         how much heat to buy, a positive multiple of 100
     * @param afterSuccess run on the player's thread once the write landed, or {@code null}
     */
    public void buyHeat(@NotNull Player player, @NotNull String name, int heat,
                        @Nullable Runnable afterSuccess) {
        if (heat <= 0 || heat % 100 != 0) {
            MessageUtil.send(player, "swarp-heat-min");
            return;
        }
        double perHundred = buyPricePerHundred();
        if (perHundred <= 0) {
            MessageUtil.send(player, "swarp-heat-disabled");
            return;
        }
        if (!economy.isActive()) {
            MessageUtil.send(player, "swarp-economy-unavailable");
            return;
        }
        load(player, name, landmark -> {
            if (!mayManage(player, landmark)) {
                MessageUtil.send(player, "swarp-not-owner");
                return;
            }
            double cost = perHundred * (heat / 100.0);
            double balance = economy.balance(player.getUniqueId());
            if (balance < cost) {
                MessageUtil.send(player, "swarp-insufficient",
                        Placeholder.component("price", MessageUtil.parseRaw(economy.format(cost))),
                        Placeholder.component("balance", MessageUtil.parseRaw(economy.format(balance))));
                return;
            }
            if (!economy.withdraw(player.getUniqueId(), cost, "buy heat " + name)) {
                MessageUtil.send(player, "swarp-withdraw-failed");
                return;
            }
            dbExecutor.execute(() -> {
                try {
                    repository.addHeat(landmark.id(), heat);
                } catch (Exception e) {
                    ConsoleLog.severe("swarp.heat-failed", e.getMessage());
                    refund(player, player.getUniqueId(), cost, true);
                    teleportManager.runOnPlayer(player, () -> MessageUtil.send(player, "database-error"));
                    return;
                }
                teleportManager.runOnPlayer(player, () -> {
                    MessageUtil.send(player, "swarp-heat-bought",
                            Placeholder.unparsed("heat", String.valueOf(heat)),
                            Placeholder.component("cost", MessageUtil.parseRaw(economy.format(cost))),
                            Placeholder.unparsed("name", landmark.name()));
                    runIfPresent(afterSuccess);
                });
            });
        }, () -> MessageUtil.send(player, "swarp-not-found", Placeholder.unparsed("name", name)));
    }

    /**
     * Load, authorise and run a mutation, reporting database failures uniformly.
     *
     * <p>{@code onSuccess} runs on the player's thread <em>after</em> the write landed, which is the
     * only place a message or an inventory may be touched. Sending it from inside the mutation would
     * be a Bukkit call on the database thread — legal on Paper, a hard error on Folia.</p>
     */
    private void mutate(@NotNull Player player, @NotNull String name,
                        @NotNull LandmarkMutation mutation,
                        @NotNull java.util.function.Consumer<LandmarkData> onSuccess) {
        if (!enabled()) {
            MessageUtil.send(player, "feature-disabled");
            return;
        }
        load(player, name, landmark -> {
            if (!mayManage(player, landmark)) {
                MessageUtil.send(player, "swarp-not-owner");
                return;
            }
            dbExecutor.execute(() -> {
                try {
                    mutation.run(landmark);
                } catch (Exception e) {
                    ConsoleLog.severe("swarp.update-failed", e.getMessage());
                    teleportManager.runOnPlayer(player, () -> MessageUtil.send(player, "database-error"));
                    return;
                }
                teleportManager.runOnPlayer(player, () -> onSuccess.accept(landmark));
            });
        }, () -> MessageUtil.send(player, "swarp-not-found", Placeholder.unparsed("name", name)));
    }

    /**
     * A database write performed after ownership has been checked.
     */
    @FunctionalInterface
    private interface LandmarkMutation {
        void run(@NotNull LandmarkData landmark) throws Exception;
    }

    /**
     * Whether the player may edit or delete this landmark.
     */
    private boolean mayManage(@NotNull Player player, @NotNull LandmarkData landmark) {
        return landmark.isOwnedBy(player.getUniqueId())
                || player.hasPermission("easytp.command.swarp.admin");
    }

    /**
     * 将地标坐标重置为玩家当前所在位置。只有地标所有者本人可以操作。
     */
    public void resetLocation(@NotNull Player player, @NotNull String name, @Nullable Runnable afterSuccess) {
        if (!enabled()) {
            MessageUtil.send(player, "feature-disabled");
            return;
        }
        load(player, name, landmark -> {
            if (!landmark.isOwnedBy(player.getUniqueId())) {
                MessageUtil.send(player, "swarp-not-owner");
                return;
            }
            if (!claimAllowsCreation(player)) {
                return;
            }
            Location location = player.getLocation().clone();
            org.bukkit.World world = location.getWorld();
            if (world == null) {
                MessageUtil.send(player, "swarp-world-unloaded");
                return;
            }
            final String worldName = world.getName();
            final double x = location.getX();
            final double y = location.getY();
            final double z = location.getZ();
            final float yaw = location.getYaw();
            final float pitch = location.getPitch();
            final String landmarkName = landmark.name();
            dbExecutor.execute(() -> {
                try {
                    repository.updateLocation(landmark.id(), worldName, x, y, z, yaw, pitch);
                } catch (Exception e) {
                    ConsoleLog.severe("swarp.update-failed", e.getMessage());
                    teleportManager.runOnPlayer(player, () -> MessageUtil.send(player, "database-error"));
                    return;
                }
                teleportManager.runOnPlayer(player, () -> {
                    MessageUtil.send(player, "swarp-coords-updated",
                            Placeholder.unparsed("name", landmarkName),
                            MessageUtil.coord("x", x),
                            MessageUtil.coord("y", y),
                            MessageUtil.coord("z", z));
                    runIfPresent(afterSuccess);
                });
            });
        }, () -> MessageUtil.send(player, "swarp-not-found", Placeholder.unparsed("name", name)));
    }

    /**
     * 转让地标给另一名在线玩家。只有地标所有者本人可以操作，
     * 且接收方地标数量达到上限时拒绝转让。
     */
    public void transfer(@NotNull Player player, @NotNull String name, @NotNull String targetName,
                         @Nullable Runnable afterSuccess) {
        if (!enabled()) {
            MessageUtil.send(player, "feature-disabled");
            return;
        }
        load(player, name, landmark -> {
            if (!landmark.isOwnedBy(player.getUniqueId())) {
                MessageUtil.send(player, "swarp-not-owner");
                return;
            }
            String query = targetName.trim();
            Player target = Bukkit.getPlayerExact(query);
            if (target == null) {
                MessageUtil.send(player, "swarp-transfer-target-offline",
                        Placeholder.unparsed("player", query));
                return;
            }
            if (target.getUniqueId().equals(player.getUniqueId())) {
                MessageUtil.send(player, "swarp-transfer-self");
                return;
            }
            final UUID fromUuid = player.getUniqueId();
            final UUID toUuid = target.getUniqueId();
            final String toName = target.getName();
            final String fromName = player.getName();
            final String landmarkName = landmark.name();
            final int max = maxPerPlayer();
            dbExecutor.execute(() -> {
                int outcome;
                try {
                    outcome = repository.transfer(landmark.id(), fromUuid, toUuid, toName, max);
                } catch (Exception e) {
                    ConsoleLog.severe("swarp.update-failed", e.getMessage());
                    teleportManager.runOnPlayer(player, () -> MessageUtil.send(player, "database-error"));
                    return;
                }
                if (outcome == -1) {
                    teleportManager.runOnPlayer(player, () -> MessageUtil.send(player, "swarp-transfer-limit",
                            Placeholder.unparsed("player", toName),
                            Placeholder.unparsed("max", String.valueOf(max))));
                    return;
                }
                if (outcome == 0) {
                    teleportManager.runOnPlayer(player, () -> MessageUtil.send(player, "swarp-transfer-failed"));
                    return;
                }
                teleportManager.runOnPlayer(player, () -> {
                    MessageUtil.send(player, "swarp-transferred",
                            Placeholder.unparsed("name", landmarkName),
                            Placeholder.unparsed("player", toName));
                    runIfPresent(afterSuccess);
                });
                target.getScheduler().run(plugin, task -> MessageUtil.send(target, "swarp-transfer-received",
                        Placeholder.unparsed("name", landmarkName),
                        Placeholder.unparsed("player", fromName)), null);
            });
        }, () -> MessageUtil.send(player, "swarp-not-found", Placeholder.unparsed("name", name)));
    }

    // endregion

    // region Landmark blacklist

    /**
     * 该玩家是否在该地标的黑名单中（按 UUID 与玩家名两种键匹配）。
     */
    public boolean isBlacklistedFor(@NotNull Player player, long landmarkId) {
        Set<String> keys = blacklistKeysByLandmark.get(landmarkId);
        if (keys == null || keys.isEmpty()) {
            return false;
        }
        return keys.contains(player.getUniqueId().toString())
                || keys.contains("name:" + player.getName().toLowerCase(Locale.ROOT));
    }

    /**
     * 打开指定地标的黑名单管理界面（地标所有者或管理员）。
     */
    public void openBlacklist(@NotNull Player player, @NotNull String name, int page) {
        if (!enabled()) {
            MessageUtil.send(player, "feature-disabled");
            return;
        }
        load(player, name, landmark -> {
            if (!mayManage(player, landmark)) {
                MessageUtil.send(player, "swarp-not-owner");
                return;
            }
            dbExecutor.execute(() -> {
                List<LandmarkBlacklistRepository.Entry> entries;
                try {
                    entries = blacklistRepository.findByLandmark(landmark.id());
                } catch (Exception e) {
                    ConsoleLog.warn("swarp.load-failed", e.getMessage());
                    teleportManager.runOnPlayer(player, () -> MessageUtil.send(player, "database-error"));
                    return;
                }
                publishLandmarkBlacklist(landmark.id(), entries);
                teleportManager.runOnPlayer(player, () ->
                        blacklistGui.open(player, landmark.name(), entries, page));
            });
        }, () -> MessageUtil.send(player, "swarp-not-found", Placeholder.unparsed("name", name)));
    }

    /**
     * 将玩家名或 UUID 加入指定地标的黑名单（仅地标所有者或管理员）。
     */
    public void addBlacklist(@NotNull Player player, @NotNull String name, @NotNull String input,
                             @Nullable Runnable afterSuccess) {
        if (!enabled()) {
            MessageUtil.send(player, "feature-disabled");
            return;
        }
        String text = input.trim();
        if (text.isEmpty()) {
            MessageUtil.send(player, "swarp-blacklist-invalid");
            runIfPresent(afterSuccess);
            return;
        }
        UUID resolved = null;
        try {
            resolved = UUID.fromString(text);
        } catch (IllegalArgumentException ignored) {
            Player online = Bukkit.getPlayerExact(text);
            if (online != null) {
                resolved = online.getUniqueId();
            }
        }
        final String key;
        final String display;
        if (resolved != null) {
            key = resolved.toString();
            Player online = Bukkit.getPlayer(resolved);
            display = online != null ? online.getName() : text;
        } else {
            key = "name:" + text.toLowerCase(Locale.ROOT);
            display = text;
        }
        final String displayName = display;
        load(player, name, landmark -> {
            if (!mayManage(player, landmark)) {
                MessageUtil.send(player, "swarp-not-owner");
                return;
            }
            dbExecutor.execute(() -> {
                boolean inserted;
                try {
                    inserted = blacklistRepository.insert(landmark.id(), key, displayName);
                } catch (Exception e) {
                    ConsoleLog.warn("swarp.load-failed", e.getMessage());
                    teleportManager.runOnPlayer(player, () -> MessageUtil.send(player, "database-error"));
                    return;
                }
                if (inserted) {
                    java.util.HashMap<Long, Set<String>> updated =
                            new java.util.HashMap<>(blacklistKeysByLandmark);
                    Set<String> keys = new java.util.HashSet<>(updated.getOrDefault(landmark.id(), Set.of()));
                    keys.add(key);
                    updated.put(landmark.id(), Set.copyOf(keys));
                    blacklistKeysByLandmark = java.util.Map.copyOf(updated);
                }
                teleportManager.runOnPlayer(player, () -> {
                    MessageUtil.send(player, inserted ? "swarp-blacklist-added" : "swarp-blacklist-already",
                            Placeholder.unparsed("player", displayName));
                    runIfPresent(afterSuccess);
                });
            });
        }, () -> MessageUtil.send(player, "swarp-not-found", Placeholder.unparsed("name", name)));
    }

    /**
     * 将一名玩家移出指定地标的黑名单（仅地标所有者或管理员）。
     */
    public void removeBlacklist(@NotNull Player player, @NotNull String name, @NotNull String key,
                                @Nullable Runnable afterSuccess) {
        if (!enabled()) {
            MessageUtil.send(player, "feature-disabled");
            return;
        }
        load(player, name, landmark -> {
            if (!mayManage(player, landmark)) {
                MessageUtil.send(player, "swarp-not-owner");
                return;
            }
            dbExecutor.execute(() -> {
                List<LandmarkBlacklistRepository.Entry> after;
                String removed;
                try {
                    List<LandmarkBlacklistRepository.Entry> before =
                            blacklistRepository.findByLandmark(landmark.id());
                    removed = before.stream()
                            .filter(entry -> entry.key().equals(key))
                            .map(LandmarkBlacklistRepository.Entry::displayName)
                            .findFirst()
                            .orElse(key);
                    blacklistRepository.delete(landmark.id(), key);
                    after = before.stream().filter(entry -> !entry.key().equals(key)).toList();
                } catch (Exception e) {
                    ConsoleLog.warn("swarp.load-failed", e.getMessage());
                    teleportManager.runOnPlayer(player, () -> MessageUtil.send(player, "database-error"));
                    return;
                }
                publishLandmarkBlacklist(landmark.id(), after);
                final String displayName = removed;
                teleportManager.runOnPlayer(player, () -> {
                    MessageUtil.send(player, "swarp-blacklist-removed",
                            Placeholder.unparsed("player", displayName));
                    runIfPresent(afterSuccess);
                });
            });
        }, () -> MessageUtil.send(player, "swarp-not-found", Placeholder.unparsed("name", name)));
    }

    /**
     * 清空指定地标的黑名单（仅地标所有者或管理员）。
     */
    public void clearBlacklist(@NotNull Player player, @NotNull String name, @Nullable Runnable afterSuccess) {
        if (!enabled()) {
            MessageUtil.send(player, "feature-disabled");
            return;
        }
        load(player, name, landmark -> {
            if (!mayManage(player, landmark)) {
                MessageUtil.send(player, "swarp-not-owner");
                return;
            }
            dbExecutor.execute(() -> {
                try {
                    blacklistRepository.clear(landmark.id());
                } catch (Exception e) {
                    ConsoleLog.warn("swarp.load-failed", e.getMessage());
                    teleportManager.runOnPlayer(player, () -> MessageUtil.send(player, "database-error"));
                    return;
                }
                publishLandmarkBlacklist(landmark.id(), List.of());
                teleportManager.runOnPlayer(player, () -> {
                    MessageUtil.send(player, "swarp-blacklist-cleared");
                    runIfPresent(afterSuccess);
                });
            });
        }, () -> MessageUtil.send(player, "swarp-not-found", Placeholder.unparsed("name", name)));
    }

    private void refreshBlacklist() {
        dbExecutor.execute(() -> {
            try {
                java.util.HashMap<Long, Set<String>> keysByLandmark = new java.util.HashMap<>();
                for (LandmarkBlacklistRepository.Entry entry : blacklistRepository.findAll()) {
                    keysByLandmark.computeIfAbsent(entry.landmarkId(), id -> new java.util.HashSet<>())
                            .add(entry.key());
                }
                publishAllBlacklist(keysByLandmark);
            } catch (Exception e) {
                ConsoleLog.warn("swarp.load-failed", e.getMessage());
            }
        });
    }

    private synchronized void publishAllBlacklist(@NotNull java.util.Map<Long, Set<String>> source) {
        java.util.HashMap<Long, Set<String>> copy = new java.util.HashMap<>(source.size() * 2 + 1);
        for (java.util.Map.Entry<Long, Set<String>> entry : source.entrySet()) {
            copy.put(entry.getKey(), Set.copyOf(entry.getValue()));
        }
        blacklistKeysByLandmark = java.util.Map.copyOf(copy);
    }

    private synchronized void publishLandmarkBlacklist(long landmarkId,
                                                       @NotNull List<LandmarkBlacklistRepository.Entry> entries) {
        java.util.HashMap<Long, Set<String>> updated = new java.util.HashMap<>(blacklistKeysByLandmark);
        if (entries.isEmpty()) {
            updated.remove(landmarkId);
        } else {
            Set<String> keys = new java.util.HashSet<>(entries.size() * 2 + 1);
            for (LandmarkBlacklistRepository.Entry entry : entries) {
                keys.add(entry.key());
            }
            updated.put(landmarkId, Set.copyOf(keys));
        }
        blacklistKeysByLandmark = java.util.Map.copyOf(updated);
    }

    private synchronized void forgetLandmarkBlacklist(long landmarkId) {
        if (!blacklistKeysByLandmark.containsKey(landmarkId)) {
            return;
        }
        java.util.HashMap<Long, Set<String>> updated = new java.util.HashMap<>(blacklistKeysByLandmark);
        updated.remove(landmarkId);
        blacklistKeysByLandmark = java.util.Map.copyOf(updated);
    }

    // endregion

    // region Housekeeping

    /**
     * Rebuild the name snapshot from the database.
     */
    private void refreshNames() {
        dbExecutor.execute(() -> {
            try {
                publishNames(repository.findAllByHeat());
            } catch (Exception e) {
                ConsoleLog.warn("swarp.load-failed", e.getMessage());
            }
        });
    }

    private void publishNames(@NotNull List<LandmarkData> landmarks) {
        names = landmarks.stream().map(LandmarkData::name).toList();
    }

    /**
     * 新建地标成功后增量更新名称快照，避免每次增删都全表查询。
     */
    private void addName(@NotNull String name) {
        List<String> current = names;
        if (current.contains(name)) {
            return;
        }
        List<String> updated = new ArrayList<>(current.size() + 1);
        updated.addAll(current);
        updated.add(name);
        names = List.copyOf(updated);
    }

    /**
     * 删除地标成功后增量更新名称快照。
     */
    private void removeName(@NotNull String name) {
        List<String> current = names;
        if (!current.contains(name)) {
            return;
        }
        List<String> updated = new ArrayList<>(current);
        updated.remove(name);
        names = List.copyOf(updated);
    }

    private void refund(@NotNull Player player, @NotNull UUID uuid, double amount, boolean charged) {
        if (!charged || amount <= 0) {
            return;
        }
        // 退款可能发生在数据库线程：交回玩家线程执行，玩家已离线时由 retired 回调兜底，
        // 避免从非主/非区域线程调用经济接口。
        Runnable deliver = () -> {
            double credited = economy.credit(uuid, amount, "refund landmark");
            if (credited < amount - 0.000001) {
                ConsoleLog.warn("swarp.refund-failed", String.valueOf(amount - credited));
            }
        };
        player.getScheduler().run(plugin, scheduled -> deliver.run(), deliver::run);
    }

    /**
     * Start the daily decay task.
     *
     * <p>It wakes every five minutes and asks "has today's decay run yet?", rather than scheduling
     * itself for the exact hour: a server that is off at 04:00 would otherwise skip the decay
     * entirely for that day, and a restart would not know whether it had run.</p>
     */
    private void restartDecayTask() {
        ScheduledTask previous = decayTask;
        if (previous != null) {
            previous.cancel();
        }
        if (!enabled()) {
            return;
        }
        decayTask = Bukkit.getGlobalRegionScheduler().runAtFixedRate(plugin,
                task -> maybeDecay(), 20L * 60, 20L * 300);
    }

    /**
     * Apply today's decay once, if it is due.
     */
    private void maybeDecay() {
        int hour = Math.max(0, Math.min(23, plugin.getConfig().getInt("swarp.heat.decay-hour", 4)));
        if (LocalTime.now().getHour() < hour) {
            return;
        }
        String today = LocalDate.now().toString();
        dbExecutor.execute(() -> {
            try {
                String last = metaRepository.get(META_DECAY_DAY);
                if (today.equals(last)) {
                    return;
                }
                if (last == null) {
                    // First run after installing the feature: record the day without touching any
                    // heat, so an upgrade never looks like a surprise loss.
                    metaRepository.set(META_DECAY_DAY, today);
                    return;
                }
                double percent = nonNegativeDouble("swarp.heat.decay-percent", 5);
                double keep = 1.0 - Math.max(0, Math.min(100, percent)) / 100.0;
                int affected = repository.decayAll(keep);
                metaRepository.set(META_DECAY_DAY, today);
                // Contribution rows are only needed for today and yesterday; older ones are dead
                // weight that would otherwise grow with the player count.
                heatRepository.purgeBefore(LocalDate.now().minusDays(2).toString());
                ConsoleLog.info("swarp.heat-decayed", affected, Math.round(percent));
                DebugLog.log("swarp", "debug.swarp-decayed", affected, keep);
            } catch (Exception e) {
                ConsoleLog.warn("swarp.decay-failed", e.getMessage());
            }
        });
    }

    /**
     * Stop the decay task.
     */
    public void shutdown() {
        ScheduledTask task = decayTask;
        if (task != null) {
            task.cancel();
            decayTask = null;
        }
    }

    @NotNull
    private static net.kyori.adventure.text.Component ownerComponent(@NotNull ClaimGuard.ClaimRef claim) {
        if (claim.adminClaim() || claim.ownerName() == null) {
            return MessageUtil.parseNoPrefix("claim-owner-admin");
        }
        return net.kyori.adventure.text.Component.text(claim.ownerName());
    }

    // endregion
}
