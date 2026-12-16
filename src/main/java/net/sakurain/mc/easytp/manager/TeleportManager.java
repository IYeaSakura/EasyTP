package net.sakurain.mc.easytp.manager;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.event.HoverEvent;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;
import net.kyori.adventure.title.Title;
import net.sakurain.mc.easytp.EasyTPPlugin;
import net.sakurain.mc.easytp.integration.ClaimGuard;
import net.sakurain.mc.easytp.rtp.RtpEngine;
import net.sakurain.mc.easytp.rtp.RtpPerformanceReport;
import net.sakurain.mc.easytp.storage.DatabaseManager;
import net.sakurain.mc.easytp.storage.HomeData;
import net.sakurain.mc.easytp.storage.HomeRepository;
import net.sakurain.mc.easytp.util.ConsoleLog;
import net.sakurain.mc.easytp.util.DbExecutor;
import net.sakurain.mc.easytp.util.DebugLog;
import net.sakurain.mc.easytp.util.MessageUtil;
import net.sakurain.mc.easytp.util.NameValidator;
import net.sakurain.mc.easytp.util.ServerCompat;
import io.papermc.paper.threadedregions.scheduler.ScheduledTask;
import org.bukkit.*;
import org.bukkit.block.Block;
import org.bukkit.generator.structure.Structure;
import org.bukkit.generator.structure.StructureType;
import org.bukkit.util.StructureSearchResult;
import org.bukkit.configuration.file.FileConfiguration;

import org.bukkit.entity.Player;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.io.File;
import java.io.IOException;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;

/**
 * Manages random teleport, TPA requests, delayed teleports, and home persistence.
 */
public class TeleportManager {

    // These particle constants were renamed in 1.20.5. The plugin is compiled against 1.20.1 so a
    // direct reference would not compile, and the opposite name does not exist on 26.x, where the
    // plugin's other supported versions live - resolving them from the running server keeps one
    // JAR correct on both sides of the rename.
    private static final @Nullable Particle PARTICLE_ENCHANT =
            ServerCompat.particle("ENCHANT", "ENCHANTMENT_TABLE");
    private static final @Nullable Particle PARTICLE_SMOKE =
            ServerCompat.particle("SMOKE", "SMOKE_NORMAL");
    private static final @Nullable Particle PARTICLE_FIREWORK =
            ServerCompat.particle("FIREWORK", "FIREWORKS_SPARK");
    private static final @Nullable Particle PARTICLE_HAPPY_VILLAGER =
            ServerCompat.particle("HAPPY_VILLAGER", "VILLAGER_HAPPY");

    private final EasyTPPlugin plugin;
    private final DatabaseManager databaseManager;
    private final HomeRepository homeRepository;
    private final RtpEngine rtpEngine;
    private final DbExecutor dbExecutor;
    /**
     * Land-claim lookups. A no-op guard when no claim plugin is installed, so every call site below
     * stays free of {@code if (claimsInstalled)} branches.
     */
    private final ClaimGuard claimGuard;
    /**
     * How many homes a player may have. Reads a cache, never the database, because
     * {@code /sethome} asks on the region thread.
     */
    private final HomeSlotManager homeSlotManager;
    /**
     * Last known home names per player, serving tab completion without a query.
     *
     * <p>Tab completion runs on the region thread and must answer immediately, so it cannot wait for
     * SQLite. The cache is filled on join, refreshed after every write and rebuilt whenever the home
     * list GUI loads. A miss returns an empty list rather than blocking; the next request has it.</p>
     */
    private final Map<UUID, List<String>> homeNameCache = new ConcurrentHashMap<>();
    /**
     * All three are read and written from more than one thread, so they must not be {@link HashMap}.
     *
     * <ul>
     *   <li>{@code cooldowns}: written on the player's region thread, read from whichever region
     *       runs the command.</li>
     *   <li>{@code pendingRequests}: written on the target's region thread, removed by the global
     *       scheduler's expiry callback — a different thread on Folia by construction.</li>
     *   <li>{@code pendingTeleports}: touched by the entity scheduler, by the move/damage listeners
     *       and by {@link #shutdown()} on the main thread.</li>
     * </ul>
     *
     * <p>On Paper everything shares the main thread, which is why the bug was invisible there; on
     * Folia a concurrent resize of a plain {@code HashMap} can corrupt the table, not merely return
     * a stale value.</p>
     */
    private final Map<String, Long> cooldowns = new ConcurrentHashMap<>();
    private final Map<UUID, TeleportRequest> pendingRequests = new ConcurrentHashMap<>();
    private final Map<UUID, PendingTeleport> pendingTeleports = new ConcurrentHashMap<>();
    /**
     * Whitelist entries already reported as unrecognised, keyed by command and raw value, so a
     * typo produces one warning per config load instead of one per command use.
     */
    private final Set<String> warnedDimensions = ConcurrentHashMap.newKeySet();
    /** Resolved dimension whitelists, cleared on config reload. */
    private final Map<String, Set<World.Environment>> dimensionCache = new ConcurrentHashMap<>();

    /**
     * Where players stood before their last teleport, and where they last died. Backs {@code /back}.
     */
    private final BackHistory backHistory = new BackHistory();
    /**
     * Players whose death spot should be offered as a clickable way back.
     *
     * <p>Armed when the player dies, consumed when they respawn. The offer is sent on respawn
     * rather than on death: the death screen hides the chat, and a dead player cannot be
     * teleported, so a button sent at the moment of death would be either invisible or broken.</p>
     */
    private final DeathReturnTracker deathReturnTracker = new DeathReturnTracker();

    public TeleportManager(@NotNull EasyTPPlugin plugin, @NotNull DatabaseManager databaseManager,
                           @NotNull RtpEngine rtpEngine, @NotNull DbExecutor dbExecutor,
                           @NotNull ClaimGuard claimGuard, @NotNull HomeSlotManager homeSlotManager) {
        this.plugin = plugin;
        this.databaseManager = databaseManager;
        this.homeRepository = new HomeRepository(databaseManager);
        this.rtpEngine = rtpEngine;
        this.dbExecutor = dbExecutor;
        this.claimGuard = claimGuard;
        this.homeSlotManager = homeSlotManager;
    }

    public void shutdown() {
        for (PendingTeleport pt : pendingTeleports.values()) {
            pt.task().cancel();
            finishReport(pt, "cancelled");
        }
        pendingTeleports.clear();
        pendingRequests.clear();
        cooldowns.clear();
        homeNameCache.clear();
        rtpEngine.shutdown();
    }

    /**
     * Run something on the thread that owns the player's region.
     *
     * <p>Database results come back on the database thread, where touching a player is illegal on
     * Folia. Everything a player can see — a chat line, a title, an inventory — goes through here.
     * A player who logged out in the meantime is simply skipped; the scheduler returns null for a
     * retired entity.</p>
     *
     * <p>Public because the other managers hand their results back to the player the same way:
     * a hub lookup or a spawn lookup finishes on the database or the global thread, and only the
     * player's own thread may talk to the player.</p>
     *
     * @param player the player whose thread should run the action
     * @param action what to run
     */
    public void runOnPlayer(@NotNull Player player, @NotNull Runnable action) {
        if (!player.isOnline()) {
            return;
        }
        player.getScheduler().run(plugin, scheduled -> action.run(), null);
    }

    // region Homes

    /**
     * Save the player's current position as a home.
     *
     * <p>Only the permission, dimension and cooldown checks run on the region thread; the count, the
     * existence test and the insert all happen on the database thread inside one transaction, so a
     * full disk or a slow commit can never stall the tick that ran the command.</p>
     */
    public void setHome(@NotNull Player player, @NotNull String name) {
        if (!isValidHomeName(name)) {
            MessageUtil.send(player, "home-invalid-name");
            return;
        }
        if (!checkDimension(player, "sethome")) {
            return;
        }
        if (!checkCooldown(player, "sethome")) {
            return;
        }

        UUID uuid = player.getUniqueId();
        // Read everything player-bound here, while we still own the region.
        Location location = player.getLocation();
        // Refuse before the write, not after: a home that silently never appears is worse than one
        // that is refused with a reason.
        if (blockedByClaims(player, "home.block-untrusted", location, "claim-sethome-denied")) {
            return;
        }
        HomeData data = HomeData.fromLocation(uuid, name, location);
        int maxHomes = getMaxHomes(player);

        dbExecutor.execute(() -> {
            HomeRepository.SaveOutcome outcome;
            try {
                outcome = homeRepository.saveWithinLimit(uuid, name, data, maxHomes);
            } catch (Exception e) {
                ConsoleLog.severe("storage.save-failed", e.getMessage());
                runOnPlayer(player, () -> MessageUtil.send(player, "database-error"));
                return;
            }
            if (outcome == HomeRepository.SaveOutcome.LIMIT_REACHED) {
                runOnPlayer(player, () -> MessageUtil.send(player, "home-max-reached",
                        Placeholder.unparsed("max", String.valueOf(maxHomes))));
                return;
            }
            boolean isNew = outcome == HomeRepository.SaveOutcome.CREATED;
            invalidateHomeNames(uuid);
            runOnPlayer(player, () -> {
                MessageUtil.send(player, isNew ? "home-set" : "home-updated",
                        Placeholder.unparsed("name", name),
                        MessageUtil.coord("x", location.getX()),
                        MessageUtil.coord("y", location.getY()),
                        MessageUtil.coord("z", location.getZ()));
                setCooldown(player, "sethome");
            });
        });
    }

    public void teleportHome(@NotNull Player player, @NotNull String name) {
        UUID uuid = player.getUniqueId();
        dbExecutor.execute(() -> {
            HomeData home;
            try {
                home = homeRepository.find(uuid, name);
            } catch (Exception e) {
                ConsoleLog.severe("storage.load-failed", e.getMessage());
                runOnPlayer(player, () -> MessageUtil.send(player, "database-error"));
                return;
            }

            if (home == null) {
                runOnPlayer(player, () -> MessageUtil.send(player, "home-not-set",
                        Placeholder.unparsed("name", name)));
                return;
            }
            // Everything below needs the player and the world registry, so it goes back to the
            // region thread that owns them.
            runOnPlayer(player, () -> startHomeTeleport(player, home));
        });
    }

    private void startHomeTeleport(@NotNull Player player, @NotNull HomeData home) {
        Location location = home.toLocation();
        if (location == null) {
            MessageUtil.send(player, "home-world-unloaded");
            return;
        }

        if (!checkDimension(player, "home")) {
            return;
        }
        if (!checkCrossDimension(player, player.getWorld(), location.getWorld())) {
            return;
        }
        if (!checkCooldown(player, "home")) {
            return;
        }
        // Re-checked on every teleport, not only when the home was created: trust can be revoked
        // while the home still exists, and the row cannot know that.
        if (blockedByClaims(player, "home.block-untrusted", location, "claim-home-revoked",
                Placeholder.unparsed("name", home.name()))) {
            return;
        }
        startDelayedTeleport(player, location, "home", () -> {
            setCooldown(player, "home");
            MessageUtil.send(player, "teleport-success");
        });
    }

    public void deleteHome(@NotNull Player player, @NotNull String name) {
        if (!checkDimension(player, "delhome")) {
            return;
        }
        if (!checkCooldown(player, "delhome")) {
            return;
        }
        UUID uuid = player.getUniqueId();
        dbExecutor.execute(() -> {
            final int removed;
            try {
                // The row count replaces the existence lookup: one statement instead of two.
                removed = homeRepository.delete(uuid, name);
            } catch (Exception e) {
                ConsoleLog.severe("storage.delete-failed", e.getMessage());
                runOnPlayer(player, () -> MessageUtil.send(player, "database-error"));
                return;
            }
            invalidateHomeNames(uuid);
            runOnPlayer(player, () -> {
                if (removed == 0) {
                    MessageUtil.send(player, "home-not-set", Placeholder.unparsed("name", name));
                    return;
                }
                MessageUtil.send(player, "home-deleted", Placeholder.unparsed("name", name));
                setCooldown(player, "delhome");
            });
        });
    }

    /**
     * Home names for tab completion, served from cache.
     *
     * <p>A miss schedules a refresh and returns nothing this time. Blocking here would put a SQLite
     * read back on the region thread, which is exactly what this method exists to avoid.</p>
     */
    @NotNull
    public List<String> getHomeNames(@NotNull Player player) {
        List<String> cached = homeNameCache.get(player.getUniqueId());
        if (cached == null) {
            refreshHomeNames(player.getUniqueId());
            return Collections.emptyList();
        }
        return cached;
    }

    /**
     * Re-read a player's home names on the database thread and cache them.
     *
     * @param uuid the player
     */
    public void refreshHomeNames(@NotNull UUID uuid) {
        dbExecutor.execute(() -> {
            try {
                homeNameCache.put(uuid, nameList(homeRepository.findByPlayer(uuid)));
            } catch (Exception e) {
                ConsoleLog.warn("storage.refresh-names-failed", e.getMessage());
            }
        });
    }

    private void invalidateHomeNames(@NotNull UUID uuid) {
        homeNameCache.remove(uuid);
        refreshHomeNames(uuid);
    }

    /**
     * Drop the cached home names of a player who left, so the cache does not grow with the number of
     * distinct players the session has seen.
     *
     * @param uuid the player
     */
    public void forgetHomeNames(@NotNull UUID uuid) {
        homeNameCache.remove(uuid);
    }

    @NotNull
    private static List<String> nameList(@NotNull List<HomeData> homes) {
        return homes.stream().map(HomeData::name).sorted().toList();
    }

    /**
     * Load one home on the database thread and hand it back on the player's region thread.
     *
     * <p>Only one of the two callbacks runs: {@code onFound} with the home, {@code onMissing} when
     * the row disappeared underneath the player — for example when it was deleted from another
     * region in between the list being drawn and the icon being clicked.</p>
     *
     * @param player    the player
     * @param name      the home name
     * @param onFound   what to do with the home, on the player's thread
     * @param onMissing what to do when the home no longer exists, on the player's thread
     */
    public void loadHome(@NotNull Player player, @NotNull String name,
                         @NotNull Consumer<HomeData> onFound, @NotNull Runnable onMissing) {
        UUID uuid = player.getUniqueId();
        dbExecutor.execute(() -> {
            HomeData home;
            try {
                home = homeRepository.find(uuid, name);
            } catch (Exception e) {
                ConsoleLog.severe("storage.load-failed", e.getMessage());
                runOnPlayer(player, () -> MessageUtil.send(player, "database-error"));
                return;
            }
            if (home == null) {
                runOnPlayer(player, onMissing);
                return;
            }
            runOnPlayer(player, () -> onFound.accept(home));
        });
    }

    /**
     * Load every home of a player on the database thread and hand the list back on their region
     * thread. Also refreshes the tab-completion cache from the same read.
     *
     * @param player   the player
     * @param onLoaded what to do with the list, on the player's thread
     */
    public void loadHomes(@NotNull Player player, @NotNull Consumer<List<HomeData>> onLoaded) {
        UUID uuid = player.getUniqueId();
        dbExecutor.execute(() -> {
            List<HomeData> homes;
            try {
                homes = homeRepository.findByPlayer(uuid);
            } catch (Exception e) {
                ConsoleLog.severe("storage.load-many-failed", e.getMessage());
                runOnPlayer(player, () -> MessageUtil.send(player, "database-error"));
                return;
            }
            homeNameCache.put(uuid, nameList(homes));
            runOnPlayer(player, () -> onLoaded.accept(homes));
        });
    }

    /**
     * Move a home to the player's current position, as offered by the home edit GUI.
     *
     * <p>This is the GUI equivalent of setting a home, so it obeys {@code dimensions.sethome}:
     * with that whitelist excluding a dimension, a home cannot be relocated from there.</p>
     */
    public void updateHomeLocation(@NotNull Player player, @NotNull String name) {
        if (!checkDimension(player, "sethome")) {
            return;
        }
        UUID uuid = player.getUniqueId();
        Location location = player.getLocation().clone();
        // The GUI equivalent of /sethome, so it obeys the same claim rule: resetting a home into a
        // claim you have no rights in is exactly the move this is meant to stop.
        if (blockedByClaims(player, "home.block-untrusted", location, "claim-sethome-denied")) {
            return;
        }
        String worldName = location.getWorld() == null ? null : location.getWorld().getName();
        if (worldName == null) {
            MessageUtil.send(player, "home-world-unloaded");
            return;
        }
        // The coordinates are copied out here; the database thread never touches a Location.
        final double x = location.getX();
        final double y = location.getY();
        final double z = location.getZ();
        final float yaw = location.getYaw();
        final float pitch = location.getPitch();

        dbExecutor.execute(() -> {
            final int updated;
            try {
                updated = databaseManager.withConnection(connection ->
                        homeRepository.updateLocation(connection, uuid, name, worldName, x, y, z, yaw, pitch));
            } catch (Exception e) {
                ConsoleLog.severe("storage.relocate-failed", e.getMessage());
                runOnPlayer(player, () -> MessageUtil.send(player, "database-error"));
                return;
            }
            runOnPlayer(player, () -> {
                if (updated == 0) {
                    MessageUtil.send(player, "home-not-set", Placeholder.unparsed("name", name));
                    return;
                }
                MessageUtil.send(player, "home-gui-coords-updated", Placeholder.unparsed("name", name));
            });
        });
    }

    public void renameHome(@NotNull Player player, @NotNull String oldName, @NotNull String newName) {
        if (!isValidHomeName(newName)) {
            MessageUtil.send(player, "home-invalid-name");
            return;
        }
        if (oldName.equalsIgnoreCase(newName)) {
            MessageUtil.send(player, "home-gui-renamed", Placeholder.unparsed("name", newName));
            return;
        }

        UUID uuid = player.getUniqueId();
        dbExecutor.execute(() -> {
            RenameOutcome outcome;
            try {
                outcome = performRename(uuid, oldName, newName);
            } catch (Exception e) {
                ConsoleLog.severe("storage.rename-failed", e.getMessage());
                runOnPlayer(player, () -> MessageUtil.send(player, "database-error"));
                return;
            }
            if (outcome == RenameOutcome.RENAMED) {
                invalidateHomeNames(uuid);
            }
            runOnPlayer(player, () -> {
                switch (outcome) {
                    case RENAMED -> MessageUtil.send(player, "home-gui-renamed",
                            Placeholder.unparsed("name", newName));
                    case OLD_MISSING -> MessageUtil.send(player, "home-not-set",
                            Placeholder.unparsed("name", oldName));
                    case NAME_TAKEN -> MessageUtil.send(player, "home-name-exists",
                            Placeholder.unparsed("name", newName));
                }
            });
        });
    }

    /**
     * What {@link #performRename} decided.
     */
    private enum RenameOutcome {
        RENAMED,
        OLD_MISSING,
        NAME_TAKEN
    }

    private RenameOutcome performRename(@NotNull UUID uuid, @NotNull String oldName,
                                        @NotNull String newName) throws Exception {
        return databaseManager.inTransaction(connection -> {
            if (homeRepository.find(connection, uuid, oldName) == null) {
                return RenameOutcome.OLD_MISSING;
            }
            HomeData conflict = homeRepository.find(connection, uuid, newName);
            if (conflict != null && !conflict.name().equals(oldName)) {
                return RenameOutcome.NAME_TAKEN;
            }
            homeRepository.rename(connection, uuid, oldName, newName);
            return RenameOutcome.RENAMED;
        });
    }

    /**
     * The player's home limit: the configured base plus whatever they bought, capped.
     *
     * <p>Delegated rather than read from config, because {@code home.max-homes} is only the base now
     * and the purchased count lives in the database.</p>
     */
    private int getMaxHomes(@NotNull Player player) {
        return homeSlotManager.limitFor(player.getUniqueId());
    }

    private boolean isValidHomeName(@NotNull String name) {
        return NameValidator.isValidLocationName(name);
    }

    // endregion

    // region Cooldown

    public boolean checkCooldown(@NotNull Player player, @NotNull String commandKey) {
        if (player.hasPermission("easytp.admin.bypass-cooldown")) {
            return true;
        }
        int cooldownSeconds = readCommandCooldown(commandKey);
        if (cooldownSeconds <= 0) {
            return true;
        }
        long now = System.currentTimeMillis();
        Long last = cooldowns.get(cooldownKey(player.getUniqueId(), commandKey));
        if (last != null && now - last < cooldownSeconds * 1000L) {
            long remaining = (cooldownSeconds * 1000L - (now - last)) / 1000L + 1;
            DebugLog.log("cooldown", "debug.cooldown",
                    player.getName(), commandKey, remaining, cooldownSeconds);
            MessageUtil.send(player, "cooldown-active", (int) remaining);
            return false;
        }
        return true;
    }

    private int readCommandCooldown(@NotNull String commandKey) {
        FileConfiguration config = plugin.getConfig();
        int cooldown = config.getInt("commands." + commandKey + ".cooldown", -1);
        if (cooldown >= 0) {
            return cooldown;
        }

        // Legacy fallback keys
        return switch (commandKey) {
            case "rtp" -> config.getInt("rtp.cooldown", 0);
            case "home" -> config.getInt("home.cooldown", 0);
            case "tpa" -> config.getInt("tpa.cooldown", 0);
            case "tphere" -> config.getInt("tphere.cooldown", 0);
            // A server upgraded from an older jar has no commands.ctp section at all; without this
            // fallback the broadcast would be rate-limited at zero, i.e. unlimited.
            case "ctp" -> config.getInt("ctp.cooldown", 60);
            default -> 0;
        };
    }

    /**
     * Record the cooldown timestamp for one command.
     *
     * <p>Cooldowns are tracked per command, so using /rtp does not block /tpa or /tphere.</p>
     */
    public void setCooldown(@NotNull Player player, @NotNull String commandKey) {
        cooldowns.put(cooldownKey(player.getUniqueId(), commandKey), System.currentTimeMillis());
    }

    @NotNull
    private String cooldownKey(@NotNull UUID playerId, @NotNull String commandKey) {
        return playerId + ":" + commandKey;
    }

    // endregion

    // region Dimension policy

    /**
     * Read {@code dimensions.<command>} and resolve it to a set of environments.
     *
     * <p>An <b>empty</b> result means "no restriction". That covers both a missing or empty list
     * and a list whose entries were all unrecognised: locking a command out of every dimension
     * because of a typo would be a nasty surprise, so unknown entries are reported and ignored.
     * Callers must therefore treat an empty set as "allow", not as "deny everything".</p>
     */
    @NotNull
    private Set<World.Environment> readCommandDimensions(@NotNull String commandKey) {
        Set<World.Environment> cached = dimensionCache.get(commandKey);
        if (cached != null) {
            return cached;
        }
        List<String> configured = plugin.getConfig().getStringList("dimensions." + commandKey);
        EnumSet<World.Environment> allowed = EnumSet.noneOf(World.Environment.class);
        for (String raw : configured) {
            if (raw == null || raw.isBlank()) {
                continue;
            }
            World.Environment environment = parseDimension(raw);
            if (environment == null) {
                warnUnknownDimension(commandKey, raw);
            } else {
                allowed.add(environment);
            }
        }
        Set<World.Environment> resolved = java.util.Collections.unmodifiableSet(allowed);
        dimensionCache.put(commandKey, resolved);
        return resolved;
    }

    /**
     * Resolve one entry of a dimension whitelist.
     *
     * <p>{@code OVERWORLD} is accepted as the name of {@link World.Environment#NORMAL}. Bukkit's
     * enum calls that dimension NORMAL, but "OVERWORLD" is the word the language files, the
     * shipped config and every operator use — and {@code valueOf} rejected it, which silently
     * dropped the overworld out of every default whitelist and denied the command there. The
     * enum name still works, so existing configs keep behaving as before.</p>
     *
     * @return the environment, or {@code null} when the entry means nothing
     */
    @Nullable
    private static World.Environment parseDimension(@NotNull String raw) {
        String name = raw.trim().toUpperCase(Locale.ROOT);
        return switch (name) {
            case "OVERWORLD", "OVER_WORLD", "WORLD", "NORMAL" -> World.Environment.NORMAL;
            case "NETHER", "THE_NETHER" -> World.Environment.NETHER;
            case "END", "THE_END", "THEEND" -> World.Environment.THE_END;
            default -> {
                try {
                    yield World.Environment.valueOf(name);
                } catch (IllegalArgumentException e) {
                    yield null;
                }
            }
        };
    }

    /** Reports a bad whitelist entry once per config load rather than once per command use. */
    private void warnUnknownDimension(@NotNull String commandKey, @NotNull String raw) {
        if (warnedDimensions.add(commandKey + '\u0000' + raw)) {
            ConsoleLog.warn("config.unknown-dimension", raw, commandKey);
        }
    }

    /** Re-arms the unknown-dimension warnings, so {@code /easytp reload} reports a fixed config. */
    public void onConfigReload() {
        warnedDimensions.clear();
        dimensionCache.clear();
    }

    /**
     * Check that {@code commandKey} may be used from the dimension the player is standing in.
     *
     * @return {@code true} when the command may proceed
     */
    public boolean checkDimension(@NotNull Player player, @NotNull String commandKey) {
        World.Environment current = player.getWorld().getEnvironment();
        Set<World.Environment> allowed = readCommandDimensions(commandKey);
        if (allowed.isEmpty() || allowed.contains(current)) {
            return true;
        }
        DebugLog.log("dimension", "debug.dimension-denied",
                player.getName(), commandKey, current, allowed);
        MessageUtil.send(player, "dimension-not-allowed",
                Placeholder.component("dimension", MessageUtil.dimensionName(current)));
        return false;
    }

    /**
     * Check that a teleport may cross between two worlds, honouring
     * {@code teleport.allow-cross-dimension}.
     *
     * @param recipient who receives the denial message
     * @param from      the world being left, or null if unknown
     * @param to        the destination world, or null if unknown
     * @return {@code true} when the teleport may proceed
     */
    public boolean checkCrossDimension(@NotNull Player recipient, @Nullable World from, @Nullable World to) {
        if (plugin.getConfig().getBoolean("teleport.allow-cross-dimension", true)) {
            return true;
        }
        if (from == null || to == null || from.getUID().equals(to.getUID())) {
            return true;
        }
        DebugLog.log("dimension", "debug.cross-dimension-denied",
                recipient.getName(), from.getEnvironment(), to.getEnvironment());
        MessageUtil.send(recipient, "cross-dimension-denied",
                Placeholder.component("from", MessageUtil.dimensionName(from.getEnvironment())),
                Placeholder.component("to", MessageUtil.dimensionName(to.getEnvironment())));
        return false;
    }

    // endregion

    // region Claim policy

    /**
     * Decide whether land claims forbid an action here, and explain the refusal to the player.
     *
     * <p>One helper instead of four copies of the same five conditions. The order matters: the
     * permission bypass is checked before the claim plugin is consulted, so an administrator never
     * pays for a lookup that cannot change the outcome.</p>
     *
     * @param player             who would be refused
     * @param configPath         the switch under {@code griefprevention.}, e.g. {@code home.block-untrusted}
     * @param location           the place the action concerns
     * @param messageKey         the message to send when refusing
     * @param extraPlaceholders  additional placeholders the message needs
     * @return {@code true} when the caller must abort
     */
    private boolean blockedByClaims(@NotNull Player player, @NotNull String configPath,
                                    @NotNull Location location, @NotNull String messageKey,
                                    @NotNull TagResolver... extraPlaceholders) {
        return blockedByClaims(player, configPath, false, location, messageKey, extraPlaceholders);
    }

    /**
     * The same check with an explicit value for a missing switch.
     *
     * <p>An upgraded server keeps its old {@code config.yml}, so a newly added switch is simply
     * absent. The default then has to come from somewhere, and for a public feature it must be the
     * safe one — {@code /ctp} passes {@code true} so an upgrade does not silently open every claim
     * to anybody who clicks a broadcast.</p>
     */
    private boolean blockedByClaims(@NotNull Player player, @NotNull String configPath,
                                    boolean whenMissing, @NotNull Location location,
                                    @NotNull String messageKey,
                                    @NotNull TagResolver... extraPlaceholders) {
        if (!claimGuard.isActive()) {
            return false;
        }
        if (!plugin.getConfig().getBoolean("griefprevention." + configPath, whenMissing)) {
            return false;
        }
        if (player.hasPermission("easytp.admin.bypass-claims")) {
            return false;
        }
        if (claimGuard.mayBuild(player, location)) {
            return false;
        }

        TagResolver[] placeholders = new TagResolver[extraPlaceholders.length + 1];
        placeholders[0] = ownerPlaceholder(claimGuard.claimAt(location));
        System.arraycopy(extraPlaceholders, 0, placeholders, 1, extraPlaceholders.length);

        DebugLog.log("claims", "debug.claims-denied", player.getName(), messageKey, describe(location));
        MessageUtil.send(player, messageKey, placeholders);
        return true;
    }

    /**
     * Render the {@code <owner>} placeholder for a claim.
     *
     * @param claim the claim, or {@code null} when it could not be described
     * @return the placeholder
     */
    @NotNull
    private static TagResolver ownerPlaceholder(@Nullable ClaimGuard.ClaimRef claim) {
        if (claim == null) {
            // Component rather than unparsed text, so an operator who colours these two strings in
            // the language file gets the colour instead of the tags.
            return Placeholder.component("owner", MessageUtil.parseNoPrefix("claim-owner-unknown"));
        }
        if (claim.adminClaim() || claim.ownerName() == null) {
            return Placeholder.component("owner", MessageUtil.parseNoPrefix("claim-owner-admin"));
        }
        return Placeholder.component("owner", Component.text(claim.ownerName()));
    }

    // endregion

    // region Random Teleport

    public void randomTeleport(@NotNull Player player) {
        randomTeleportInternal(player, "rtp");
    }

    private void randomTeleportInternal(@NotNull Player player, @NotNull String cooldownKey) {
        if (!plugin.getConfig().getBoolean("rtp.enabled", true)) {
            MessageUtil.send(player, "feature-disabled");
            return;
        }
        if (!checkDimension(player, cooldownKey)) {
            return;
        }
        if (!checkCooldown(player, cooldownKey)) {
            return;
        }

        MessageUtil.send(player, "rtp-searching");

        // Performance reporting is on by default and costs nothing when switched off: with the
        // setting disabled no measurement object is created and no clock or MXBean is read.
        RtpPerformanceReport report = plugin.getConfig().getBoolean("rtp.performance-report.enabled", true)
                ? RtpPerformanceReport.start(plugin.getLogger(), player.getName(), player.getWorld().getName())
                : null;

        rtpEngine.randomTeleport(player,
                delivery -> {
                    if (report != null) {
                        report.locationFound();
                    }
                    Location safe = delivery.location();
                    startDelayedTeleport(player, safe, "rtp", () -> {
                        if (report != null) {
                            report.finish("success", delivery);
                        }
                        setCooldown(player, cooldownKey);
                        MessageUtil.send(player, "rtp-success",
                                MessageUtil.coord("x", safe.getX()),
                                MessageUtil.coord("y", safe.getY()),
                                MessageUtil.coord("z", safe.getZ()));
                    }, report);
                },
                () -> {
                    if (report != null) {
                        report.finish("failed", null);
                    }
                    // 失败回调也可能在玩家退服后的 retired 回调里执行：此时只收尾报告
                    if (player.isOnline()) {
                        MessageUtil.send(player, "rtp-failed");
                    }
                }
        );
    }

    /**
     * Whether the deprecated structure RTP mode is enabled. Defaults to {@code false}.
     */
    public boolean isStructureRtpEnabled() {
        return plugin.getConfig().getBoolean("rtp.structure.enabled", false);
    }

    /**
     * Teleport near the nearest instance of a structure.
     *
     * @deprecated Structure RTP is deprecated and disabled by default behind
     *             {@code rtp.structure.enabled}; it is a candidate for removal.
     */
    @Deprecated(forRemoval = true)
    public void randomTeleportNearStructure(@NotNull Player player, @NotNull String structureKey) {
        if (!isStructureRtpEnabled()) {
            MessageUtil.send(player, "structure-disabled");
            return;
        }
        if (!plugin.getConfig().getBoolean("rtp.enabled", true)) {
            MessageUtil.send(player, "feature-disabled");
            return;
        }
        if (!checkDimension(player, "rtp")) {
            return;
        }
        if (!checkCooldown(player, "rtp")) {
            return;
        }

        MessageUtil.send(player, "rtp-searching");
        Location origin = player.getLocation();
        World world = origin.getWorld();

        // Structure lookup touches world-generation state, so it must run on the thread that owns
        // the origin region — the global region scheduler on Paper, the player's region on Folia.
        Bukkit.getRegionScheduler().run(plugin, origin, scheduled -> {
            NamespacedKey key = structureKey.indexOf(':') >= 0
                    ? NamespacedKey.fromString(structureKey.toLowerCase(Locale.ROOT))
                    : NamespacedKey.minecraft(structureKey.toLowerCase(Locale.ROOT));
            if (key == null) {
                MessageUtil.send(player, "invalid-structure", Placeholder.unparsed("structure", structureKey));
                return;
            }

            Location targetStructure = locateStructure(world, origin, key);
            if (targetStructure == null) {
                MessageUtil.send(player, "structure-not-found");
                return;
            }
            int maxSafeDistance = plugin.getConfig().getInt("rtp.structure.max-safe-distance", 256);
            Location safe = findSafeLocationNear(world, targetStructure.getBlockX(), targetStructure.getBlockZ(), maxSafeDistance);
            if (safe == null) {
                MessageUtil.send(player, "rtp-failed");
                return;
            }

            double distanceToPlayer = origin.distance(targetStructure);
            double distanceToSafe = targetStructure.distance(safe);
            ConsoleLog.info("teleport.structure-arrived", player.getName(), structureKey,
                    targetStructure.getBlockX(), targetStructure.getBlockY(), targetStructure.getBlockZ(),
                    distanceToPlayer, distanceToSafe);

            startDelayedTeleport(player, safe, "rtp", () -> {
                setCooldown(player, "rtp");
                MessageUtil.send(player, "rtp-structure-success",
                        Placeholder.unparsed("structure", structureKey),
                        MessageUtil.coord("x", targetStructure.getX()),
                        MessageUtil.coord("y", targetStructure.getY()),
                        MessageUtil.coord("z", targetStructure.getZ()),
                        Placeholder.unparsed("distance", String.format("%.1f", distanceToPlayer)),
                        Placeholder.unparsed("safe-distance", String.format("%.1f", distanceToSafe)));
            });
        });
    }

    @Nullable
    private Location locateStructure(@NotNull World world, @NotNull Location origin, @NotNull NamespacedKey key) {
        try {
            // Registry.STRUCTURE exists on every supported version, unlike Paper's newer
            // io.papermc.paper.registry.RegistryAccess (1.21+ only). Structures added by datapacks
            // are registered here too, so they resolve as before.
            Registry<Structure> structureRegistry = Registry.STRUCTURE;
            Structure structure = structureRegistry.get(key);
            if (structure != null) {
                StructureSearchResult result = world.locateNearestStructure(origin, structure, 10000, false);
                return result == null ? null : result.getLocation();
            }
        } catch (IllegalArgumentException | NoSuchElementException | UnsupportedOperationException ignored) {
            // Unknown key, or this server does not expose the structure registry the legacy way:
            // fall back to the StructureType lookup below.
        }

        StructureType type = Registry.STRUCTURE_TYPE.get(key);
        if (type != null) {
            StructureSearchResult result = world.locateNearestStructure(origin, type, 10000, false);
            return result == null ? null : result.getLocation();
        }
        return null;
    }

    @Nullable
    private Location findSafeLocationNear(@NotNull World world, int sx, int sz, int maxDistance) {
        return rtpEngine.findSafeSpotNearSync(world, sx, sz, maxDistance);
    }

    // endregion

    // region TPA Requests

    public void sendRequest(@NotNull Player requester, @NotNull String targetName, boolean here) {
        if (!plugin.getConfig().getBoolean("tpa.enabled", true)) {
            MessageUtil.send(requester, "feature-disabled");
            return;
        }
        Player target = Bukkit.getPlayerExact(targetName);
        if (target == null) {
            MessageUtil.send(requester, "player-not-found", targetName);
            return;
        }
        if (requester.getUniqueId().equals(target.getUniqueId())) {
            MessageUtil.send(requester, "cannot-request-self");
            return;
        }
        String commandKey = here ? "tphere" : "tpa";
        if (!checkDimension(requester, commandKey)) {
            return;
        }
        // Whoever ends up moving must not cross into another dimension when that is disabled:
        // /tpa moves the requester to the target, /tphere moves the target to the requester.
        World origin = here ? target.getWorld() : requester.getWorld();
        World destination = here ? requester.getWorld() : target.getWorld();
        if (!checkCrossDimension(requester, origin, destination)) {
            return;
        }
        if (!checkCooldown(requester, commandKey)) {
            return;
        }
        // /tpa moves the requester to the target, so the destination that must be reachable is the
        // target's location. /tphere moves the target to the requester, so the destination is the
        // requester's own location instead. Checking the target's location for /tphere let a player
        // standing in somebody else's claim pull a player from unclaimed land into it.
        Location claimDestination = here ? requester.getLocation() : target.getLocation();
        if (blockedByClaims(requester,
                here ? "tphere.block-target-in-claim" : "tpa.block-target-in-claim",
                claimDestination,
                here ? "claim-tphere-denied" : "claim-tpa-denied",
                Placeholder.unparsed("player", target.getName()))) {
            return;
        }

        int timeout = plugin.getConfig().getInt("tpa.timeout", 30);
        TeleportRequest request = new TeleportRequest(requester.getUniqueId(), target.getUniqueId(), here,
                System.currentTimeMillis() + timeout * 1000L);
        // Test-then-put would let two requesters from two different regions both pass the check and
        // overwrite each other, silently orphaning the first request until its expiry callback fired
        // for the wrong sender.
        if (pendingRequests.putIfAbsent(target.getUniqueId(), request) != null) {
            MessageUtil.send(requester, "pending-request");
            return;
        }
        MessageUtil.send(requester, "request-sent", target.getName());
        sendRequestMessage(target, requester.getName(), here);
        setCooldown(requester, commandKey);

        // The bookkeeping runs globally; each notification is sent on its own player's region,
        // because on Folia only that thread may touch the player.
        Bukkit.getGlobalRegionScheduler().runDelayed(plugin, scheduled -> {
            TeleportRequest req = pendingRequests.remove(target.getUniqueId());
            if (req == null) {
                return;
            }
            Player stillTarget = Bukkit.getPlayer(target.getUniqueId());
            if (stillTarget != null) {
                stillTarget.getScheduler().run(plugin,
                        t -> MessageUtil.send(stillTarget, "request-expired"), null);
            }
            Player stillRequester = Bukkit.getPlayer(requester.getUniqueId());
            if (stillRequester != null) {
                stillRequester.getScheduler().run(plugin,
                        t -> MessageUtil.send(stillRequester, "request-expired"), null);
            }
        }, timeout * 20L);
    }

    private void sendRequestMessage(@NotNull Player target, @NotNull String requesterName, boolean here) {
        Component accept = MessageUtil.parseNoPrefix("tpa-button-accept")
                .clickEvent(ClickEvent.runCommand("/tpaccept"))
                .hoverEvent(HoverEvent.showText(MessageUtil.parseNoPrefix("tpa-button-accept-hover")));
        Component deny = MessageUtil.parseNoPrefix("tpa-button-deny")
                .clickEvent(ClickEvent.runCommand("/tpdeny"))
                .hoverEvent(HoverEvent.showText(MessageUtil.parseNoPrefix("tpa-button-deny-hover")));

        Component message = MessageUtil.parse(here ? "request-received-here" : "request-received",
                Placeholder.unparsed("player", requesterName),
                Placeholder.component("accept", accept),
                Placeholder.component("deny", deny));
        target.sendMessage(message);
    }

    public void acceptRequest(@NotNull Player target) {
        if (!checkDimension(target, "tpaccept")) {
            return;
        }
        // Both checks run before the request is consumed, otherwise a rejection would silently
        // discard the pending request.
        if (!checkCooldown(target, "tpaccept")) {
            return;
        }
        TeleportRequest request = pendingRequests.get(target.getUniqueId());
        if (request == null) {
            MessageUtil.send(target, "no-pending-request");
            return;
        }
        if (System.currentTimeMillis() > request.expiry()) {
            pendingRequests.remove(target.getUniqueId());
            MessageUtil.send(target, "request-expired");
            return;
        }

        Player requester = Bukkit.getPlayer(request.requesterId());
        if (requester == null) {
            pendingRequests.remove(target.getUniqueId());
            MessageUtil.send(target, "request-player-offline");
            return;
        }

        Player toTeleport = request.here() ? target : requester;
        Player destinationPlayer = request.here() ? requester : target;
        // Re-checked on accept as well: either player may have changed dimension since the request
        // was sent. The request is deliberately left pending so they can retry after moving.
        if (!checkCrossDimension(target, toTeleport.getWorld(), destinationPlayer.getWorld())) {
            return;
        }
        // Re-checked on accept: the target may have walked into a claim, or the requester may have
        // lost trust there, in the seconds between sending and accepting. The request is consumed
        // here rather than left pending — the condition will not resolve itself by waiting.
        // /tphere lands the target at the requester's position, so that is the place to check.
        Location claimDestination = request.here() ? requester.getLocation() : target.getLocation();
        if (blockedByClaims(requester,
                request.here() ? "tphere.block-target-in-claim" : "tpa.block-target-in-claim",
                claimDestination,
                request.here() ? "claim-tphere-denied" : "claim-tpa-denied",
                Placeholder.unparsed("player", target.getName()))) {
            pendingRequests.remove(target.getUniqueId());
            MessageUtil.send(target, "claim-accept-blocked");
            return;
        }

        pendingRequests.remove(target.getUniqueId());
        MessageUtil.send(target, "request-accepted", requester.getName());
        MessageUtil.send(requester, "request-accepted-notify", target.getName());

        String commandKey = request.here() ? "tphere" : "tpa";
        startDelayedTeleport(toTeleport, destinationPlayer.getLocation(), commandKey,
                () -> MessageUtil.send(toTeleport, "teleport-success"));
        setCooldown(target, "tpaccept");
    }

    /**
     * Move a player to a location snapshotted by somebody else's CTP broadcast.
     *
     * <p>The destination is where the broadcaster stood when they sent the message, not where they
     * are now: a broadcast lives for minutes, and "click to teleport to me" has to mean one fixed
     * place or it would chase a walking target.</p>
     *
     * <p>The claim check is evaluated against the <b>clicker</b>, because a public broadcast must
     * not turn into a back door into a claim. It is a separate config switch from
     * {@code tpa.block-target-in-claim} since a broadcast reaches strangers, not just the person
     * you invited.</p>
     *
     * @param player      who is travelling
     * @param destination the recorded location
     * @param senderName  the broadcaster, for the messages
     */
    public void teleportToSnapshot(@NotNull Player player, @NotNull Location destination,
                                   @NotNull String senderName) {
        if (!checkDimension(player, "ctp")) {
            return;
        }
        // No cooldown here on purpose: the sender paid for the broadcast, and clicking a button
        // that is already in chat costs nothing. A countdown still applies, and starting one
        // cancels the previous one, so repeated clicks cannot stack up.
        if (!checkCrossDimension(player, player.getWorld(), destination.getWorld())) {
            return;
        }
        if (blockedByClaims(player, "ctp.block-target-in-claim", true, destination,
                "claim-ctp-denied", Placeholder.unparsed("player", senderName))) {
            return;
        }

        startDelayedTeleport(player, destination, "ctp",
                () -> MessageUtil.send(player, "ctp-arrived", senderName));
    }

    public void denyRequest(@NotNull Player target) {
        if (!checkDimension(target, "tpdeny")) {
            return;
        }
        if (!checkCooldown(target, "tpdeny")) {
            return;
        }
        TeleportRequest request = pendingRequests.remove(target.getUniqueId());
        if (request == null) {
            MessageUtil.send(target, "no-pending-request");
            return;
        }
        Player requester = Bukkit.getPlayer(request.requesterId());
        if (requester == null) {
            MessageUtil.send(target, "request-player-offline");
            return;
        }
        MessageUtil.send(target, "request-denied", requester.getName());
        MessageUtil.send(requester, "request-denied-notify", target.getName());
        setCooldown(target, "tpdeny");
    }

    // endregion

    // region Delayed Teleport

    public void startDelayedTeleport(@NotNull Player player, @NotNull Location destination, @NotNull String commandKey, @Nullable Runnable onComplete) {
        startDelayedTeleport(player, destination, commandKey, onComplete, null, null);
    }

    /**
     * Start the countdown for a teleport, optionally carrying a performance report that is written
     * when the teleport completes or is cancelled.
     *
     * @param report the RTP measurement to finish on cancellation, or {@code null} for teleports
     *               that are not reported
     */
    public void startDelayedTeleport(@NotNull Player player, @NotNull Location destination, @NotNull String commandKey,
                                     @Nullable Runnable onComplete, @Nullable RtpPerformanceReport report) {
        startDelayedTeleport(player, destination, commandKey, onComplete, report, null);
    }

    /**
     * Start a delayed teleport with an explicit abort callback.
     *
     * <p>{@code onAbort} runs when the trip is cancelled mid-countdown (the player moved, took
     * damage or logged out) or when the final {@code teleportAsync} fails. Features that pre-charge
     * a fee use it to refund the player instead of silently keeping the money.</p>
     */
    public void startDelayedTeleport(@NotNull Player player, @NotNull Location destination, @NotNull String commandKey,
                                     @Nullable Runnable onComplete, @Nullable RtpPerformanceReport report,
                                     @Nullable Runnable onAbort) {
        // Cancel first: if another countdown for this player is pending, its abort callback has to
        // run before the new one replaces it.
        cancelPendingTeleport(player, false);
        int delaySeconds = readCommandDelay(commandKey);
        if (delaySeconds <= 0) {
            DebugLog.log("teleport", "debug.teleport-no-delay", player.getName(),
                    describe(destination), commandKey);
            beginTeleport(player, destination, onComplete, report, onAbort);
            return;
        }

        DebugLog.log("teleport", "debug.teleport-countdown", player.getName(),
                describe(destination), commandKey, delaySeconds);
        MessageUtil.send(player, "teleport-countdown", delaySeconds);
        Location origin = player.getLocation().clone();

        // The entity scheduler ticks on the thread that owns the player's region, and its
        // "retired" callback fires when the player is removed — which replaces the old
        // online check and is the correct signal on Folia too.
        DelayedTeleportTask task = new DelayedTeleportTask(player, destination, new int[]{delaySeconds}, onComplete, report, onAbort);
        ScheduledTask scheduled = player.getScheduler().runAtFixedRate(plugin,
                task::tick, task::abandon, 20L, 20L);
        if (scheduled == null) {
            DebugLog.log("teleport", "debug.teleport-left", player.getName());
            if (report != null) {
                report.finish("cancelled", null);
            }
            runAbort(onAbort);
            return;
        }
        pendingTeleports.put(player.getUniqueId(), new PendingTeleport(scheduled, origin, report, onAbort));
        showTitleCountdown(player, delaySeconds);
    }

    /**
     * Perform the actual move and make sure the request is closed out either way.
     *
     * <p>The previous version only handled the success path. A rejection from {@code teleportAsync}
     * — a plugin cancelling the event, a chunk that fails to load — therefore produced silence: the
     * countdown was already over, the pending entry was already dropped, no arrival message arrived
     * and, for {@code /rtp}, no performance line was ever written.</p>
     */
    private void beginTeleport(@NotNull Player player, @NotNull Location destination,
                               @Nullable Runnable onComplete, @Nullable RtpPerformanceReport report,
                               @Nullable Runnable onAbort) {
        // Remember where the player actually started for /back only at the moment the teleport
        // really begins. Recording it when the countdown starts let a cancelled countdown overwrite
        // the previous /back target with a trip that never happened.
        UUID playerId = player.getUniqueId();
        BackPoint previousOrigin = backHistory.originOf(playerId);
        BackPoint previousDeath = backHistory.deathOf(playerId);
        rememberOrigin(player);
        player.teleportAsync(destination).handle((success, throwable) -> {
            Throwable failure = throwable;
            if (failure == null && Boolean.TRUE.equals(success)) {
                try {
                    runOnArrival(player, destination, onComplete, onAbort, report);
                    return null;
                } catch (RuntimeException e) {
                    failure = e;
                }
            }
            // 传送没有真正发生：恢复 /back 起点与死亡返回点，避免失败的传送污染状态
            backHistory.restore(playerId, previousOrigin, previousDeath);
            String detail = failure != null ? String.valueOf(failure.getMessage()) : "rejected";
            ConsoleLog.warn("teleport.failed", player.getName(), describe(destination), detail);
            if (report != null) {
                report.finish("failed", null);
            }
            runAbort(onAbort);
            runOnPlayer(player, () -> MessageUtil.send(player, "teleport-failed"));
            return null;
        });
    }

    private void runAbort(@Nullable Runnable onAbort) {
        if (onAbort == null) {
            return;
        }
        try {
            onAbort.run();
        } catch (RuntimeException e) {
            ConsoleLog.warn("teleport.abort-callback-failed", String.valueOf(e));
        }
    }

    /**
     * Announce an arrival and run the completion callback.
     *
     * <p>The effects belong to the destination, the callback belongs to the arriving player, and on
     * Folia those are normally two different regions — so they are scheduled separately rather than
     * assumed to share a thread.</p>
     */
    private void runOnArrival(@NotNull Player player, @NotNull Location destination,
                              @Nullable Runnable onComplete, @Nullable Runnable onAbort,
                              @Nullable RtpPerformanceReport report) {
        Bukkit.getRegionScheduler().run(plugin, destination, scheduled -> {
            spawnArrivalParticles(destination);
            playTeleportSound(destination);
        });
        player.getScheduler().run(plugin, scheduled -> {
            DebugLog.log("teleport", "debug.teleport-arrived", player.getName(), describe(destination));
            if (onComplete != null) {
                onComplete.run();
            }
        }, () -> {
            // 传送已成功、但玩家在到达回调执行前退出：按中止处理（触发退款等），
            // 否则预扣的费用既不会给到目的地，也不会退回玩家。
            if (report != null) {
                report.finish("cancelled", null);
            }
            runAbort(onAbort);
        });
    }

    @NotNull
    private String describe(@NotNull Location location) {
        return String.format(Locale.ROOT, "%s[%.0f, %.0f, %.0f]",
                location.getWorld() == null ? "?" : location.getWorld().getName(),
                location.getX(), location.getY(), location.getZ());
    }

    private int readCommandDelay(@NotNull String commandKey) {
        FileConfiguration config = plugin.getConfig();
        int delay = config.getInt("commands." + commandKey + ".delay", -1);
        if (delay >= 0) {
            return delay;
        }
        return config.getInt("teleport.delay", 5);
    }

    private void spawnTeleportParticles(@NotNull Player player, int remaining) {
        if (!areEffectsEnabled()) {
            return;
        }
        Location base = player.getLocation().add(0, 1, 0);
        World world = player.getWorld();
        spawnParticleSafe(world, Particle.PORTAL, base, 80, 0.8, 1.2, 0.8, 0.1);
        spawnParticleSafe(world, PARTICLE_ENCHANT, base, 50, 0.8, 1.2, 0.8, 0.2);

        if (remaining <= 1) {
            spawnParticleSafe(world, Particle.FLAME, base, 40, 0.5, 1.0, 0.5, 0.1);
            spawnParticleSafe(world, Particle.LAVA, base, 20, 0.3, 0.5, 0.3, 0.05);
        }
    }

    private void spawnArrivalParticles(@NotNull Location destination) {
        if (!areEffectsEnabled()) {
            return;
        }
        Location loc = destination.clone().add(0, 0.1, 0);
        World world = destination.getWorld();
        spawnParticleSafe(world, Particle.END_ROD, loc, 100, 1.2, 0.3, 1.2, 0.03);
        spawnParticleSafe(world, PARTICLE_HAPPY_VILLAGER, loc, 60, 1.2, 0.3, 1.2, 0.05);
        spawnParticleSafe(world, PARTICLE_FIREWORK, loc, 40, 0.5, 0.2, 0.5, 0.05);
        spawnParticleSafe(world, Particle.SOUL_FIRE_FLAME, loc, 30, 0.8, 0.2, 0.8, 0.02);
    }

    private void spawnCancelParticles(@NotNull Player player) {
        if (!areEffectsEnabled()) {
            return;
        }
        Location loc = player.getLocation().add(0, 1, 0);
        World world = player.getWorld();
        spawnParticleSafe(world, PARTICLE_SMOKE, loc, 50, 0.5, 0.8, 0.5, 0.05);
        spawnParticleSafe(world, Particle.CLOUD, loc, 30, 0.5, 0.5, 0.5, 0.02);
    }

    private void spawnParticleSafe(@NotNull World world, @Nullable Particle particle, @NotNull Location location, int count, double offsetX, double offsetY, double offsetZ, double extra) {
        if (particle == null) {
            // The server knows neither the modern nor the historical name for this effect.
            return;
        }
        try {
            world.spawnParticle(particle, location, count, offsetX, offsetY, offsetZ, extra);
        } catch (IllegalArgumentException e) {
            ConsoleLog.warn("teleport.particle-unsupported", particle.name(), e.getMessage());
        }
    }

    private void playTeleportSound(@NotNull Location location) {
        if (!areEffectsEnabled()) {
            return;
        }
        World world = location.getWorld();
        if (world != null) {
            world.playSound(location, Sound.ENTITY_ENDERMAN_TELEPORT, 1.0f, 1.0f);
        }
    }

    private boolean areEffectsEnabled() {
        return plugin.getConfig().getBoolean("effects.enabled", true);
    }

    private void showTitleCountdown(@NotNull Player player, int seconds) {
        if (!plugin.getConfig().getBoolean("teleport.show-title", true)) {
            return;
        }
        Component title = MessageUtil.parseNoPrefix("teleport-title");
        Component subtitle = MessageUtil.parseNoPrefix("teleport-subtitle",
                Placeholder.unparsed("seconds", String.valueOf(seconds)));
        Title.Times times = Title.Times.times(Duration.ZERO, Duration.ofMillis(1100), Duration.ZERO);
        player.showTitle(Title.title(title, subtitle, times));
    }

    public void cancelPendingTeleport(@NotNull Player player, boolean sendMessage) {
        PendingTeleport pt = pendingTeleports.remove(player.getUniqueId());
        if (pt == null) {
            return;
        }
        pt.task().cancel();
        finishReport(pt, "cancelled");
        runAbort(pt.onAbort());
        spawnCancelParticles(player);
        if (sendMessage) {
            DebugLog.log("teleport", "debug.teleport-cancelled-move", player.getName());
            MessageUtil.send(player, "teleport-cancelled-move");
        }
    }

    public void cancelPendingTeleportOnDamage(@NotNull Player player) {
        PendingTeleport pt = pendingTeleports.remove(player.getUniqueId());
        if (pt == null) {
            return;
        }
        pt.task().cancel();
        finishReport(pt, "cancelled");
        runAbort(pt.onAbort());
        spawnCancelParticles(player);
        DebugLog.log("teleport", "debug.teleport-cancelled-damage", player.getName());
        MessageUtil.send(player, "teleport-cancelled-damage");
    }

    /**
     * Close out the performance report carried by a pending teleport, if it has one. Every path
     * that drops a pending teleport goes through here or through the on-arrival callback, so each
     * RTP request produces exactly one report.
     */
    private void finishReport(@NotNull PendingTeleport pt, @NotNull String result) {
        if (pt.report() != null) {
            pt.report().finish(result, null);
        }
    }

    public boolean hasPendingTeleport(@NotNull Player player) {
        return pendingTeleports.containsKey(player.getUniqueId());
    }

    // endregion

    // region Return trip (/back)

    /**
     * Send the player back to where they stood before the last teleport, or to where they died.
     *
     * <p>The death spot wins over the teleport origin, and using it consumes it: a player who
     * died and respawned goes back to where they died, and the next {@code /back} falls back to
     * the teleport origin. Teleporting afterwards clears the death spot, because once the player
     * has moved on it is no longer where they want to return to.</p>
     *
     * <p>Crossing dimensions is allowed here on purpose — a return trip may well end in another
     * world than it started in. Operators who disagree can still restrict the command with
     * {@code dimensions.back}.</p>
     */
    public void teleportBack(@NotNull Player player) {
        UUID uuid = player.getUniqueId();
        BackHistory.Target target = backHistory.resolve(uuid);
        if (target == null) {
            MessageUtil.send(player, "back-no-location");
            return;
        }
        Location destination = toLocation(target.point());
        if (destination == null) {
            MessageUtil.send(player, "back-world-unloaded");
            return;
        }
        if (!checkDimension(player, "back")) {
            return;
        }
        if (!checkCooldown(player, "back")) {
            return;
        }
        boolean fromDeath = target.fromDeath();
        startDelayedTeleport(player, destination, "back", () -> {
            setCooldown(player, "back");
            MessageUtil.send(player, fromDeath ? "back-returned-death" : "back-returned");
        });
    }

    /**
     * Remember where a player stood, so {@code /back} can undo the teleport that follows.
     *
     * <p>Called for every teleport, including {@code /back} itself: that is what makes a second
     * {@code /back} return to where the first one came from.</p>
     */
    private void rememberOrigin(@NotNull Player player) {
        Location location = player.getLocation().clone();
        World world = location.getWorld();
        if (world == null) {
            return;
        }
        backHistory.recordOrigin(player.getUniqueId(), new BackPoint(world.getName(),
                location.getX(), location.getY(), location.getZ(), location.getYaw(), location.getPitch()));
        // The player has moved on, so the spot they died at is no longer "back".
        backHistory.clearDeath(player.getUniqueId());
    }

    /**
     * Remember where a player died, so {@code /back} can take them there.
     *
     * @param player   the player who died
     * @param location where they died
     */
    public void recordDeath(@NotNull Player player, @NotNull Location location) {
        World world = location.getWorld();
        if (world == null) {
            return;
        }
        backHistory.recordDeath(player.getUniqueId(), new BackPoint(world.getName(),
                location.getX(), location.getY(), location.getZ(), location.getYaw(), location.getPitch()));
        // The player is about to respawn; that is when the way back to this spot is offered.
        deathReturnTracker.arm(player.getUniqueId());
    }

    /**
     * Offer the player a clickable way back to the spot they died at.
     *
     * <p>The message runs {@code /back} when clicked, so it inherits everything that command
     * already does: the death spot wins over the teleport origin, and using it consumes it. A
     * player without the {@code easytp.command.back} permission is not offered it, because the
     * click would only produce a permission error.</p>
     *
     * <p>The offer is sent once per death: the flag armed in {@link #recordDeath} is consumed
     * here, whether or not the message ends up being sent.</p>
     *
     * @param player the player who just respawned
     */
    public void offerDeathReturn(@NotNull Player player) {
        if (!deathReturnTracker.consume(player.getUniqueId())) {
            return;
        }
        if (!plugin.getConfig().getBoolean("death.clickable-return.enabled", true)) {
            return;
        }
        if (!player.hasPermission("easytp.command.back")) {
            return;
        }
        Component offer = MessageUtil.parse("death-return")
                .clickEvent(ClickEvent.runCommand("/back"))
                .hoverEvent(HoverEvent.showText(MessageUtil.parseNoPrefix("death-return-hover")));
        player.sendMessage(offer);
    }

    /**
     * Drop the return points of a player who left the server.
     *
     * @param uuid the player
     */
    public void forgetBackHistory(@NotNull UUID uuid) {
        backHistory.clear(uuid);
        deathReturnTracker.forget(uuid);
    }

    /**
     * Rebuild a location from a stored point.
     *
     * @param point the stored point
     * @return the location, or {@code null} when the world is not loaded
     */
    @Nullable
    private Location toLocation(@NotNull BackPoint point) {
        World world = Bukkit.getWorld(point.world());
        if (world == null) {
            return null;
        }
        return new Location(world, point.x(), point.y(), point.z(), point.yaw(), point.pitch());
    }

    // endregion

    /**
     * Delayed teleport countdown.
     *
     * <p>Driven by the player's entity scheduler, so every tick already runs on the thread that
     * owns the player's region. That is what makes the particles, the title and the chat countdown
     * legal on Folia as well as on Paper.</p>
     *
     * <p>Unlike the previous implementation this no longer spawns arrival particles at the
     * destination every tick. The destination is normally in another region — and usually another
     * dimension — so on Folia that meant forcing work onto a foreign region once a second to place
     * effects that no client was anywhere near. The arrival burst still plays in full, once, at the
     * moment the player actually arrives.</p>
     */
    private final class DelayedTeleportTask {
        private final Player player;
        private final Location destination;
        private final int[] remaining;
        private final Runnable onComplete;
        private final RtpPerformanceReport report;
        @Nullable
        private final Runnable onAbort;
        private boolean finished;

        DelayedTeleportTask(Player player, Location destination, int[] remaining,
                            Runnable onComplete, @Nullable RtpPerformanceReport report,
                            @Nullable Runnable onAbort) {
            this.player = player;
            this.destination = destination;
            this.remaining = remaining;
            this.onComplete = onComplete;
            this.report = report;
            this.onAbort = onAbort;
        }

        void tick(@NotNull ScheduledTask scheduled) {
            if (finished) {
                return;
            }
            spawnTeleportParticles(player, remaining[0]);
            remaining[0]--;
            if (remaining[0] <= 0) {
                finished = true;
                scheduled.cancel();
                pendingTeleports.remove(player.getUniqueId());
                beginTeleport(player, destination, onComplete, report, onAbort);
            } else {
                MessageUtil.send(player, "teleport-countdown", remaining[0]);
                showTitleCountdown(player, remaining[0]);
            }
        }

        /**
         * Called by the entity scheduler when the player is removed, replacing the old
         * "went offline during the countdown" check.
         */
        void abandon() {
            if (finished) {
                return;
            }
            finished = true;
            PendingTeleport pending = pendingTeleports.remove(player.getUniqueId());
            if (pending != null) {
                finishReport(pending, "cancelled");
                runAbort(pending.onAbort());
            }
            DebugLog.log("teleport", "debug.teleport-offline", player.getName());
        }
    }

    /**
     * TPA request record.
     */
    private record TeleportRequest(UUID requesterId, UUID targetId, boolean here, long expiry) {
    }

    /**
     * Pending teleport record.
     */
    private record PendingTeleport(ScheduledTask task, Location origin, @Nullable RtpPerformanceReport report,
                                   @Nullable Runnable onAbort) {
    }
}
