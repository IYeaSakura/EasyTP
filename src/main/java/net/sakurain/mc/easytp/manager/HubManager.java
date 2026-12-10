package net.sakurain.mc.easytp.manager;

import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import net.sakurain.mc.easytp.EasyTPPlugin;
import net.sakurain.mc.easytp.storage.DatabaseManager;
import net.sakurain.mc.easytp.storage.HubData;
import net.sakurain.mc.easytp.storage.HubRepository;
import net.sakurain.mc.easytp.util.ConsoleLog;
import net.sakurain.mc.easytp.util.DbExecutor;
import net.sakurain.mc.easytp.util.DebugLog;
import net.sakurain.mc.easytp.util.MessageUtil;
import net.sakurain.mc.easytp.util.NameValidator;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Manages the server's main cities ("hubs"): shared destinations the server owner sets up and
 * everybody can travel to.
 *
 * <p>A main city is not a home. A home belongs to one player and is limited by
 * {@code home.max-homes}; a main city belongs to nobody, is managed with an operator permission
 * and is reachable by everyone. Both end up in SQLite, but in separate tables — a main city must
 * not disappear because a player deleted a home, and a player must not be able to overwrite the
 * server's spawn point by typing {@code /sethome spawn}.</p>
 *
 * <p>The main cities are cached in memory. The table is tiny — a handful of rows that only change
 * when an operator runs {@code /sethub} — so a lookup for a teleport does not need a database
 * round trip, and tab completion answers instantly. The cache is filled once at startup and
 * updated by every write, so it is always in step with the database.</p>
 *
 * <p>Threading follows the same rules as the rest of the plugin: the player's position is read on
 * the player's own region thread, the SQL runs on the database thread, and everything the player
 * sees is sent back on the player's thread.</p>
 */
public class HubManager {

    /** The main city used when the command is used without a name. */
    private static final String FALLBACK_DEFAULT_NAME = "main";

    private final EasyTPPlugin plugin;
    private final HubRepository repository;
    private final DbExecutor dbExecutor;
    private final TeleportManager teleportManager;
    /**
     * The known main cities, keyed by their lower-cased name.
     *
     * <p>Written by the database thread after a successful save and read by the region threads
     * that serve {@code /hub} and tab completion, so it has to be concurrent.</p>
     */
    private final Map<String, HubData> hubs = new ConcurrentHashMap<>();

    public HubManager(@NotNull EasyTPPlugin plugin, @NotNull DatabaseManager databaseManager,
                      @NotNull DbExecutor dbExecutor, @NotNull TeleportManager teleportManager) {
        this.plugin = plugin;
        this.repository = new HubRepository(databaseManager);
        this.dbExecutor = dbExecutor;
        this.teleportManager = teleportManager;
    }

    /**
     * Read the main cities from the database into the cache.
     *
     * <p>Called once while the plugin enables. The read is synchronous on purpose: the cache has to
     * be complete before the first player can type {@code /hub}, and an empty cache would answer
     * "there is no such main city" for a main city that does exist. The table holds a handful of
     * rows, so the read costs nothing.</p>
     */
    public void loadHubs() {
        try {
            List<HubData> loaded = repository.findAll();
            hubs.clear();
            for (HubData hub : loaded) {
                hubs.put(hub.key(), hub);
            }
            if (!loaded.isEmpty()) {
                ConsoleLog.info("hub.loaded", loaded.size());
            }
        } catch (Exception e) {
            ConsoleLog.warn("storage.hub-load-failed", e.getMessage());
        }
    }

    /**
     * The main city used when a command is given without a name.
     *
     * @return the configured default name, or {@code main} when the setting is missing or unusable
     */
    @NotNull
    public String defaultName() {
        String configured = plugin.getConfig().getString("hub.default-name", FALLBACK_DEFAULT_NAME);
        if (configured == null || !NameValidator.isValidLocationName(configured)) {
            return FALLBACK_DEFAULT_NAME;
        }
        return configured;
    }

    /**
     * Save the player's current position as a main city.
     *
     * <p>The position is read here, on the player's region thread, and handed to the database
     * thread as plain numbers — a {@link Location} may not be touched off-thread.</p>
     *
     * @param player the player whose position becomes the main city
     * @param name   the main city name
     */
    public void setHub(@NotNull Player player, @NotNull String name) {
        if (!NameValidator.isValidLocationName(name)) {
            MessageUtil.send(player, "hub-invalid-name");
            return;
        }
        if (!teleportManager.checkDimension(player, "sethub")) {
            return;
        }
        if (!teleportManager.checkCooldown(player, "sethub")) {
            return;
        }

        Location location = player.getLocation().clone();
        World world = location.getWorld();
        if (world == null) {
            MessageUtil.send(player, "hub-world-unloaded");
            return;
        }
        HubData hub = HubData.fromLocation(name, location);
        boolean existed = find(name) != null;

        dbExecutor.execute(() -> {
            try {
                repository.save(hub);
            } catch (Exception e) {
                ConsoleLog.severe("storage.hub-save-failed", e.getMessage());
                teleportManager.runOnPlayer(player, () -> MessageUtil.send(player, "database-error"));
                return;
            }
            hubs.put(hub.key(), hub);
            ConsoleLog.info("hub.set", hub.name(), player.getName(), describe(hub));
            teleportManager.runOnPlayer(player, () -> {
                MessageUtil.send(player, existed ? "hub-updated" : "hub-set",
                        MessageUtil.coord("x", hub.x()),
                        MessageUtil.coord("y", hub.y()),
                        MessageUtil.coord("z", hub.z()),
                        Placeholder.unparsed("name", hub.name()));
                teleportManager.setCooldown(player, "sethub");
            });
        });
    }

    /**
     * Delete a main city.
     *
     * @param sender who asked for the deletion
     * @param name   the main city name
     */
    public void deleteHub(@NotNull CommandSender sender, @NotNull String name) {
        if (!NameValidator.isValidLocationName(name)) {
            MessageUtil.send(sender, "hub-invalid-name");
            return;
        }
        HubData existing = find(name);
        if (existing == null) {
            MessageUtil.send(sender, "hub-not-set",
                    Placeholder.unparsed("name", name));
            return;
        }

        dbExecutor.execute(() -> {
            final int removed;
            try {
                removed = repository.delete(existing.name());
            } catch (Exception e) {
                ConsoleLog.severe("storage.hub-delete-failed", e.getMessage());
                runOnSender(sender, () -> MessageUtil.send(sender, "database-error"));
                return;
            }
            hubs.remove(existing.key());
            ConsoleLog.info("hub.deleted", existing.name(), sender.getName());
            runOnSender(sender, () -> {
                if (removed == 0) {
                    MessageUtil.send(sender, "hub-not-set",
                            Placeholder.unparsed("name", existing.name()));
                    return;
                }
                MessageUtil.send(sender, "hub-deleted",
                        Placeholder.unparsed("name", existing.name()));
            });
        });
    }

    /**
     * Send the player to a main city.
     *
     * @param player the player to move
     * @param name   the main city name
     */
    public void teleportToHub(@NotNull Player player, @NotNull String name) {
        HubData hub = find(name);
        if (hub == null) {
            MessageUtil.send(player, "hub-not-set",
                    Placeholder.unparsed("name", name));
            return;
        }
        if (!teleportManager.checkDimension(player, "hub")) {
            return;
        }
        if (!teleportManager.checkCooldown(player, "hub")) {
            return;
        }
        Location destination = hub.toLocation();
        if (destination == null) {
            MessageUtil.send(player, "hub-world-unloaded");
            return;
        }
        if (!teleportManager.checkCrossDimension(player, player.getWorld(), destination.getWorld())) {
            return;
        }

        DebugLog.log("hub", "debug.hub-teleport", player.getName(), hub.name());
        teleportManager.startDelayedTeleport(player, destination, "hub", () -> {
            teleportManager.setCooldown(player, "hub");
            MessageUtil.send(player, "hub-arrived",
                    Placeholder.unparsed("name", hub.name()));
        });
    }

    /**
     * Look a main city up by name, ignoring case.
     *
     * @param name the main city name
     * @return the main city, or null if there is none with that name
     */
    @Nullable
    public HubData find(@NotNull String name) {
        return hubs.get(name.toLowerCase(Locale.ROOT));
    }

    /**
     * All known main cities, sorted by name.
     *
     * @return the main cities
     */
    @NotNull
    public List<HubData> getHubs() {
        List<HubData> result = new ArrayList<>(hubs.values());
        result.sort((first, second) -> first.name().compareToIgnoreCase(second.name()));
        return result;
    }

    /**
     * The names of all known main cities, for tab completion.
     *
     * @return the main city names
     */
    @NotNull
    public List<String> getHubNames() {
        return getHubs().stream().map(HubData::name).toList();
    }

    /**
     * Run an action on the thread that owns the sender.
     *
     * <p>A player may only be touched from their own region thread; the console has no such
     * restriction, so the action runs where it was called.</p>
     *
     * @param sender the recipient
     * @param action what to run
     */
    private void runOnSender(@NotNull CommandSender sender, @NotNull Runnable action) {
        if (sender instanceof Player player) {
            teleportManager.runOnPlayer(player, action);
            return;
        }
        action.run();
    }

    /**
     * A short description of a main city, for the console log.
     *
     * @param hub the main city
     * @return the description
     */
    @NotNull
    private static String describe(@NotNull HubData hub) {
        return String.format(Locale.ROOT, "%s[%.0f, %.0f, %.0f]",
                hub.worldName(), hub.x(), hub.y(), hub.z());
    }
}
