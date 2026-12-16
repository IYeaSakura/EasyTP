package net.sakurain.mc.easytp.integration;

import io.papermc.paper.threadedregions.scheduler.ScheduledTask;
import net.sakurain.mc.easytp.EasyTPPlugin;
import net.sakurain.mc.easytp.util.ConsoleLog;
import net.sakurain.mc.easytp.util.DebugLog;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Collection;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * {@link ClaimGuard} backed by GriefPrevention, reached entirely through reflection.
 *
 * <p>Reflection rather than a compile-time dependency, for three reasons:</p>
 * <ul>
 *   <li>GriefPrevention is optional. A hard dependency would make this class unloadable on a server
 *       without it, and the plugin would fail to enable.</li>
 *   <li>GriefPrevention's own jar is compiled against a much newer Bukkit than the 1.20.1 API this
 *       plugin targets. Adding it to the build would drag a second, conflicting {@code org.bukkit}
 *       onto the compile classpath.</li>
 *   <li>The API surface used here — {@code getClaimAt}, {@code getClaims}, {@code allowBuild},
 *       {@code getOwnerName} — has been stable for years, and reflection lets a rename degrade the
 *       integration instead of breaking the plugin.</li>
 * </ul>
 *
 * <p>Every failure path is fail-open: if a lookup throws, the guard reports "not claimed" and
 * "allowed" and logs once. Blocking teleports because a claim plugin changed an internal name would
 * be far worse than missing a claim check.</p>
 */
public final class GriefPreventionClaimGuard implements ClaimGuard {

    /**
     * Edge length of one index cell, in blocks.
     *
     * <p>32 keeps the over-exclusion from cell quantisation comparable to the padding itself, while
     * still collapsing a normal 283×283 claim into about 80 cells.</p>
     */
    private static final int CELL_SIZE = 32;

    private final EasyTPPlugin plugin;
    private final Object dataStore;
    private final Method getClaimAt;
    private final Method getClaims;
    private final Method allowBuild;
    private final Method getOwnerName;
    private final Method isAdminClaim;
    private final Method getLesserCorner;
    private final Method getGreaterCorner;
    private final OwnerReader ownerReader;

    private final AtomicBoolean lookupFailureReported = new AtomicBoolean();

    private volatile ClaimCellIndex index = ClaimCellIndex.empty(CELL_SIZE);
    private volatile boolean skipClaims = true;
    private volatile int padding = 32;
    private volatile int refreshSeconds = 30;
    private volatile ScheduledTask refreshTask;

    private GriefPreventionClaimGuard(@NotNull EasyTPPlugin plugin, @NotNull Object dataStore,
                                      @NotNull Method getClaimAt, @NotNull Method getClaims,
                                      @NotNull Method allowBuild, @NotNull Method getOwnerName,
                                      @NotNull Method isAdminClaim, @NotNull Method getLesserCorner,
                                      @NotNull Method getGreaterCorner, @NotNull OwnerReader ownerReader) {
        this.plugin = plugin;
        this.dataStore = dataStore;
        this.getClaimAt = getClaimAt;
        this.getClaims = getClaims;
        this.allowBuild = allowBuild;
        this.getOwnerName = getOwnerName;
        this.isAdminClaim = isAdminClaim;
        this.getLesserCorner = getLesserCorner;
        this.getGreaterCorner = getGreaterCorner;
        this.ownerReader = ownerReader;
    }

    /**
     * Bind to the running GriefPrevention instance.
     *
     * @param plugin the plugin
     * @return the guard
     * @throws ReflectiveOperationException when GriefPrevention is absent or its API does not match
     */
    @NotNull
    static GriefPreventionClaimGuard bind(@NotNull EasyTPPlugin plugin) throws ReflectiveOperationException {
        Class<?> gpClass = Class.forName("me.ryanhamshire.GriefPrevention.GriefPrevention");
        Object instance = gpClass.getField("instance").get(null);
        if (instance == null) {
            throw new IllegalStateException("GriefPrevention.instance is still null");
        }
        Object dataStore = readDataStore(gpClass, instance);
        Class<?> dataStoreClass = dataStore.getClass();
        Class<?> claimClass = Class.forName("me.ryanhamshire.GriefPrevention.Claim");

        return new GriefPreventionClaimGuard(
                plugin,
                dataStore,
                resolve(dataStoreClass, "getClaimAt", Location.class, boolean.class, claimClass),
                resolve(dataStoreClass, "getClaims"),
                resolve(claimClass, "allowBuild", Player.class, Material.class),
                resolve(claimClass, "getOwnerName"),
                resolve(claimClass, "isAdminClaim"),
                resolve(claimClass, "getLesserBoundaryCorner"),
                resolve(claimClass, "getGreaterBoundaryCorner"),
                OwnerReader.create(claimClass));
    }

    /**
     * Reads the owner UUID of a claim, however the installed GriefPrevention exposes it.
     *
     * <p>Older builds publish a public {@code ownerID} field; newer ones added a getter. Both are
     * tried at bind time, so the lookup itself stays allocation-free and cannot fail per call.</p>
     */
    @FunctionalInterface
    private interface OwnerReader {
        @Nullable
        UUID read(@NotNull Object claim) throws ReflectiveOperationException;

        @NotNull
        static OwnerReader create(@NotNull Class<?> claimClass) {
            try {
                Method getter = claimClass.getMethod("getOwnerID");
                getter.setAccessible(true);
                return claim -> (UUID) getter.invoke(claim);
            } catch (NoSuchMethodException ignored) {
                // Fall through to the field.
            }
            try {
                Field field = claimClass.getField("ownerID");
                return claim -> (UUID) field.get(claim);
            } catch (NoSuchFieldException ignored) {
                // Unknown shape: report every call as "not the owner" rather than guessing.
                return claim -> null;
            }
        }
    }

    private static Object readDataStore(@NotNull Class<?> gpClass, @NotNull Object instance)
            throws ReflectiveOperationException {
        try {
            Field field = gpClass.getField("dataStore");
            return field.get(instance);
        } catch (NoSuchFieldException e) {
            Method getter = gpClass.getMethod("getDataStore");
            return getter.invoke(instance);
        }
    }

    private static Method resolve(@NotNull Class<?> owner, @NotNull String name, Class<?>... parameterTypes)
            throws NoSuchMethodException {
        Method method = owner.getMethod(name, parameterTypes);
        method.setAccessible(true);
        return method;
    }

    @Override
    public boolean isActive() {
        return true;
    }

    @Override
    public boolean isClaimedAt(@NotNull World world, int x, int z) {
        return skipClaims && index.contains(world.getName(), x, z);
    }

    @Override
    public boolean isClaimedExactly(@NotNull World world, int x, int z) {
        if (!skipClaims) {
            return false;
        }
        return invokeClaimAt(new Location(world, x + 0.5, 64.0, z + 0.5)) != null;
    }

    @Override
    public boolean mayBuild(@NotNull Player player, @NotNull Location location) {
        Object claim = invokeClaimAt(location);
        if (claim == null) {
            return true;
        }
        try {
            // null means "allowed"; anything else is the denial reason GriefPrevention would show.
            // STONE is a neutral probe: this asks the generic build question, not a
            // material-specific one.
            return allowBuild.invoke(claim, player, Material.STONE) == null;
        } catch (ReflectiveOperationException | RuntimeException e) {
            reportLookupFailure(e);
            return true;
        }
    }

    @Override
    public boolean isClaimOwner(@NotNull Player player, @NotNull Location location) {
        Object claim = invokeClaimAt(location);
        if (claim == null) {
            // Unclaimed land: there is no claim to own. Landmarks therefore need a claim first.
            return false;
        }
        try {
            if (Boolean.TRUE.equals(isAdminClaim.invoke(claim))) {
                return false;
            }
            UUID owner = ownerReader.read(claim);
            return owner != null && owner.equals(player.getUniqueId());
        } catch (ReflectiveOperationException | RuntimeException e) {
            // Fail closed here: reporting "owner" on a broken lookup would let every player manage
            // (and delete) every landmark in a loaded claim. A broken reflection path blocks new
            // management operations rather than opening a permission bypass.
            reportLookupFailure(e);
            return false;
        }
    }

    @Override
    @Nullable
    public ClaimRef claimAt(@NotNull Location location) {        Object claim = invokeClaimAt(location);
        if (claim == null) {
            return null;
        }
        try {
            boolean admin = Boolean.TRUE.equals(isAdminClaim.invoke(claim));
            String owner = admin ? null : (String) getOwnerName.invoke(claim);
            return new ClaimRef(owner, admin);
        } catch (ReflectiveOperationException | RuntimeException e) {
            reportLookupFailure(e);
            return new ClaimRef(null, false);
        }
    }

    /**
     * Ask GriefPrevention which claim covers a location.
     *
     * <p>{@code ignoreHeight=true} on purpose: a claim covering that column counts even if the
     * player would stand above or below it. For deciding whether a teleport lands in someone's
     * build, the conservative answer is the correct one.</p>
     */
    @Nullable
    private Object invokeClaimAt(@NotNull Location location) {
        try {
            return getClaimAt.invoke(dataStore, location, true, null);
        } catch (ReflectiveOperationException | RuntimeException e) {
            reportLookupFailure(e);
            return null;
        }
    }

    /**
     * Log the first lookup failure, then stay quiet.
     *
     * <p>A broken reflection path would otherwise print a stack trace for every teleport on the
     * server.</p>
     */
    private void reportLookupFailure(@NotNull Throwable error) {
        if (lookupFailureReported.compareAndSet(false, true)) {
            ConsoleLog.warn("claims.lookup-failed", String.valueOf(error));
        }
    }

    @Override
    public void reload() {
        skipClaims = plugin.getConfig().getBoolean("griefprevention.rtp.skip-claims", true);
        padding = Math.max(0, plugin.getConfig().getInt("griefprevention.rtp.padding", 32));
        int configured = plugin.getConfig().getInt("griefprevention.rtp.refresh-seconds", 30);
        refreshSeconds = Math.max(5, configured);
        rebuildIndex();
        restartRefreshTask();
    }

    /**
     * Rasterise every claim into a fresh index and publish it.
     *
     * <p>Runs on the global region thread. GriefPrevention's store is a plain collection, so
     * walking it from an asynchronous thread while a player creates a claim is a data race that
     * would show up as an intermittent {@code ConcurrentModificationException} in someone else's
     * stack trace.</p>
     */
    private void rebuildIndex() {
        if (!skipClaims) {
            index = ClaimCellIndex.empty(CELL_SIZE);
            return;
        }
        try {
            Object raw = getClaims.invoke(dataStore);
            if (!(raw instanceof Collection<?> claims)) {
                return;
            }
            ClaimCellIndex.Builder builder = ClaimCellIndex.builder(CELL_SIZE);
            for (Object claim : claims) {
                Location lesser = (Location) getLesserCorner.invoke(claim);
                Location greater = (Location) getGreaterCorner.invoke(claim);
                if (lesser == null || greater == null || lesser.getWorld() == null) {
                    continue;
                }
                builder.add(lesser.getWorld().getName(),
                        lesser.getBlockX(), lesser.getBlockZ(),
                        greater.getBlockX(), greater.getBlockZ(),
                        padding);
            }
            index = builder.build();
            if (builder.skippedClaims() > 0) {
                ConsoleLog.warn("claims.index-skipped", builder.skippedClaims());
            }
            DebugLog.log("claims", "debug.claims-index",
                    claims.size(), index.cellCount(), padding, refreshSeconds);
        } catch (ReflectiveOperationException | RuntimeException e) {
            reportLookupFailure(e);
        }
    }

    private void restartRefreshTask() {
        ScheduledTask previous = refreshTask;
        if (previous != null) {
            previous.cancel();
        }
        // One second in, then every refreshSeconds. The delayed first run lets GriefPrevention finish
        // its own startup even when load order is unusual.
        refreshTask = Bukkit.getGlobalRegionScheduler().runAtFixedRate(plugin,
                task -> rebuildIndex(), 20L, Math.max(5, refreshSeconds) * 20L);
    }

    /**
     * Publish the first index and start the periodic refresh. Called once, right after binding.
     */
    void start() {
        reload();
    }

    @Override
    public void shutdown() {
        ScheduledTask task = refreshTask;
        if (task != null) {
            task.cancel();
            refreshTask = null;
        }
    }

    /**
     * Claim count of the current index, for the startup log line.
     *
     * @return the number of occupied cells
     */
    int indexedCells() {
        return index.cellCount();
    }

    /**
     * The claims currently known to GriefPrevention, for the startup log line.
     *
     * @return the claim count, or {@code -1} when it could not be read
     */
    int claimCount() {
        try {
            Object raw = getClaims.invoke(dataStore);
            return raw instanceof List<?> list ? list.size() : -1;
        } catch (ReflectiveOperationException | RuntimeException e) {
            return -1;
        }
    }
}
