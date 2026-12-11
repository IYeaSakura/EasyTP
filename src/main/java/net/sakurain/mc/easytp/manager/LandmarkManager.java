package net.sakurain.mc.easytp.manager;

import io.papermc.paper.threadedregions.scheduler.ScheduledTask;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import net.sakurain.mc.easytp.EasyTPPlugin;
import net.sakurain.mc.easytp.economy.EconomyBridge;
import net.sakurain.mc.easytp.gui.LandmarkEditGui;
import net.sakurain.mc.easytp.gui.LandmarkListGui;
import net.sakurain.mc.easytp.integration.ClaimGuard;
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
import java.util.List;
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

    /** Name snapshot for tab completion, refreshed after every mutation. */
    private volatile List<String> names = List.of();
    private volatile ScheduledTask decayTask;

    public LandmarkManager(@NotNull EasyTPPlugin plugin, @NotNull LandmarkRepository repository,
                           @NotNull LandmarkHeatRepository heatRepository, @NotNull MetaRepository metaRepository,
                           @NotNull DbExecutor dbExecutor, @NotNull EconomyBridge economy,
                           @NotNull ClaimGuard claimGuard, @NotNull TeleportManager teleportManager,
                           @NotNull LandmarkListGui listGui, @NotNull LandmarkEditGui editGui) {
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
    }

    // region Configuration

    private boolean enabled() {
        return plugin.getConfig().getBoolean("swarp.enabled", true);
    }

    private double createCost() {
        return Math.max(0, plugin.getConfig().getDouble("swarp.create-cost", 20000));
    }

    private int maxPerPlayer() {
        return Math.max(1, plugin.getConfig().getInt("swarp.max-per-player", 5));
    }

    private int loreMaxLength() {
        return Math.max(1, plugin.getConfig().getInt("swarp.lore-max-length", 32));
    }

    private double buyPricePerHundred() {
        return Math.max(0, plugin.getConfig().getDouble("swarp.heat.buy-price-per-100", 1000));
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
                        Placeholder.component("balance", MessageUtil.parseRaw(economy.format(balance))),
                        Placeholder.unparsed("currency", economy.currencyName()));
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
        boolean charged = cost > 0 && !bypassCost
                && economy.withdraw(uuid, cost, "create landmark " + name);

        dbExecutor.execute(() -> {
            long id;
            try {
                id = repository.insert(draft, maxPerPlayer());
            } catch (java.sql.SQLIntegrityConstraintViolationException duplicate) {
                refund(uuid, cost, charged);
                teleportManager.runOnPlayer(player, () -> MessageUtil.send(player, "swarp-name-exists",
                        Placeholder.unparsed("name", name)));
                return;
            } catch (Exception e) {
                ConsoleLog.severe("swarp.create-failed", e.getMessage());
                refund(uuid, cost, charged);
                teleportManager.runOnPlayer(player, () -> MessageUtil.send(player, "database-error"));
                return;
            }
            if (id < 0) {
                refund(uuid, cost, charged);
                teleportManager.runOnPlayer(player, () -> MessageUtil.send(player, "swarp-limit-reached",
                        Placeholder.unparsed("max", String.valueOf(maxPerPlayer()))));
                return;
            }
            refreshNames();
            teleportManager.runOnPlayer(player, () -> MessageUtil.send(player, "swarp-created",
                    Placeholder.unparsed("name", name),
                    MessageUtil.coord("x", location.getX()),
                    MessageUtil.coord("y", location.getY()),
                    MessageUtil.coord("z", location.getZ()),
                    Placeholder.component("price", MessageUtil.parseRaw(economy.format(cost))),
                    Placeholder.unparsed("currency", economy.currencyName())));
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
                } catch (Exception e) {
                    ConsoleLog.severe("swarp.delete-failed", e.getMessage());
                    teleportManager.runOnPlayer(player, () -> MessageUtil.send(player, "database-error"));
                    return;
                }
                refreshNames();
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
        load(player, name, landmark -> startTeleport(player, landmark),
                () -> MessageUtil.send(player, "swarp-not-found", Placeholder.unparsed("name", name)));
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
                                MessageUtil.parseRaw(economy.format(economy.balance(player.getUniqueId())))),
                        Placeholder.unparsed("currency", economy.currencyName()));
                return;
            }
        }
        MessageUtil.send(player, "swarp-teleporting", Placeholder.unparsed("name", landmark.name()));
        teleportManager.startDelayedTeleport(player, destination, "swarp",
                () -> onArrived(player, landmark));
    }

    /**
     * Charge the fee, announce the arrival and award heat.
     */
    private void onArrived(@NotNull Player player, @NotNull LandmarkData landmark) {
        teleportManager.setCooldown(player, "swarp");
        // The owner travelling to their own landmark pays nothing: a transfer to oneself is not a
        // transfer, and charging it would either fail or silently burn the fee.
        boolean selfVisit = landmark.isOwnedBy(player.getUniqueId());
        double price = landmark.price();
        if (price > 0 && !selfVisit && economy.isActive()) {
            if (economy.transfer(player.getUniqueId(), landmark.ownerUuid(), price,
                    "landmark " + landmark.name())) {
                notifyOwner(landmark, player.getName(), price);
            } else {
                // The balance was there when the countdown started but is gone now. The player is
                // already standing at the destination; failing the trip at this point would be
                // worse than eating the fee.
                MessageUtil.send(player, "swarp-payment-failed");
            }
        }
        MessageUtil.send(player, "swarp-arrived", Placeholder.unparsed("name", landmark.name()));
        grantHeat(player, landmark);
    }

    private void notifyOwner(@NotNull LandmarkData landmark, @NotNull String visitor, double price) {
        Player owner = Bukkit.getPlayer(landmark.ownerUuid());
        if (owner == null || visitor.equals(owner.getName())) {
            return;
        }
        owner.getScheduler().run(plugin, task -> MessageUtil.send(owner, "swarp-payment-received",
                Placeholder.unparsed("player", visitor),
                Placeholder.unparsed("name", landmark.name()),
                Placeholder.component("amount", MessageUtil.parseRaw(economy.format(price))),
                Placeholder.unparsed("currency", economy.currencyName())), null);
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
            refreshNames();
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
                            Placeholder.component("price", MessageUtil.parseRaw(economy.format(price))),
                            Placeholder.unparsed("currency", economy.currencyName()));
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
                        Placeholder.component("balance", MessageUtil.parseRaw(economy.format(balance))),
                        Placeholder.unparsed("currency", economy.currencyName()));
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
                    economy.deposit(player.getUniqueId(), cost, "refund heat " + name);
                    teleportManager.runOnPlayer(player, () -> MessageUtil.send(player, "database-error"));
                    return;
                }
                refreshNames();
                teleportManager.runOnPlayer(player, () -> {
                    MessageUtil.send(player, "swarp-heat-bought",
                            Placeholder.unparsed("heat", String.valueOf(heat)),
                            Placeholder.component("cost", MessageUtil.parseRaw(economy.format(cost))),
                            Placeholder.unparsed("name", landmark.name()),
                            Placeholder.unparsed("currency", economy.currencyName()));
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
                refreshNames();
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

    private void refund(@NotNull UUID uuid, double amount, boolean charged) {
        if (!charged || amount <= 0) {
            return;
        }
        if (!economy.deposit(uuid, amount, "refund landmark")) {
            ConsoleLog.warn("swarp.refund-failed", String.valueOf(amount));
        }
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
                double percent = plugin.getConfig().getDouble("swarp.heat.decay-percent", 5);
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
