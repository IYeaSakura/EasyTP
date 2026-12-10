package net.sakurain.mc.easytp.manager;

import net.sakurain.mc.easytp.EasyTPPlugin;
import net.sakurain.mc.easytp.migration.EssentialsHomeReader;
import net.sakurain.mc.easytp.migration.EssentialsImporter;
import net.sakurain.mc.easytp.migration.ImportReport;
import net.sakurain.mc.easytp.migration.NameIndex;
import net.sakurain.mc.easytp.migration.WorldIndex;
import net.sakurain.mc.easytp.storage.HomeRepository;
import net.sakurain.mc.easytp.util.ConsoleLog;
import net.sakurain.mc.easytp.util.DbExecutor;
import net.sakurain.mc.easytp.util.MessageUtil;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.World;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Stream;

/**
 * Brings the homes of an EssentialsX installation over into EasyTP.
 *
 * <p>The work is split in two: the parts that need global server state — the list of loaded worlds
 * and the list of known players — are taken on the thread that owns that state, and everything else
 * (reading a few thousand files, writing the homes) runs on the database thread. The report travels
 * back to the thread of whoever asked for the import.</p>
 */
public class EssentialsMigrationManager {

    /** Folder names EssentialsX has used inside the plugins folder. */
    private static final List<String> KNOWN_FOLDERS = List.of("Essentials", "EssentialsX");

    private final EasyTPPlugin plugin;
    private final DbExecutor dbExecutor;
    private final HomeRepository repository;

    /**
     * @param plugin     the plugin instance
     * @param dbExecutor the thread that owns the database
     */
    public EssentialsMigrationManager(@NotNull EasyTPPlugin plugin, @NotNull DbExecutor dbExecutor) {
        this.plugin = plugin;
        this.dbExecutor = dbExecutor;
        this.repository = new HomeRepository(plugin.getDatabaseManager());
    }

    /**
     * Import the homes of an EssentialsX installation.
     *
     * @param sender the administrator who asked for the import
     * @param dryRun when true nothing is written, only counted
     */
    public void migrate(@NotNull CommandSender sender, boolean dryRun) {
        Path folder = findEssentialsFolder();
        if (folder == null) {
            ConsoleLog.warn("migration.folder-missing", String.join(", ", candidateFolders()));
            MessageUtil.send(sender, "migrate-not-found",
                    Placeholder.unparsed("folder", String.join(", ", candidateFolders())));
            return;
        }

        Path userData = folder.resolve(EssentialsHomeReader.USER_DATA_FOLDER);
        if (!Files.isDirectory(userData)) {
            ConsoleLog.warn("migration.folder-missing", userData.toString());
            MessageUtil.send(sender, "migrate-not-found", Placeholder.unparsed("folder", userData.toString()));
            return;
        }

        ConsoleLog.info("migration.folder-found", folder.toString());

        // Both snapshots need global server state, so they are taken here, on the thread that owns it.
        WorldIndex worlds = buildWorldIndex();
        NameIndex names = buildNameIndex(folder, needsPlayerNameLookup(userData));

        boolean overwrite = plugin.getConfig().getBoolean("migration.essentials.overwrite", false);
        int maxHomes = plugin.getConfig().getInt("home.max-homes", 5);

        MessageUtil.send(sender, "migrate-started", Placeholder.unparsed("folder", folder.toString()));

        dbExecutor.execute(() -> {
            try {
                ImportReport report = new EssentialsImporter(repository, worlds, names)
                        .importFrom(userData, overwrite, dryRun, maxHomes);
                ConsoleLog.info("migration.completed", report.summary());
                if (report.playersSkipped() > 0) {
                    ConsoleLog.info("migration.players-unmatched", report.playersSkipped(), unmatchedNames(report));
                }
                sendReport(sender, report, dryRun);
            } catch (RuntimeException e) {
                ConsoleLog.severe("migration.import-failed", String.valueOf(e.getMessage()));
                runOnSenderThread(sender, () -> MessageUtil.send(sender, "migrate-failed"));
            }
        });
    }

    /**
     * Find the EssentialsX data folder.
     *
     * <p>A configured path wins; otherwise the well known folder names are tried. A configured path
     * may point at the {@code userdata} folder itself, which is what an administrator who copied the
     * files somewhere else will expect.</p>
     *
     * @return the folder, or null when there is none
     */
    @Nullable
    private Path findEssentialsFolder() {
        String configured = plugin.getConfig().getString("migration.essentials.folder", "");
        if (configured != null && !configured.isBlank()) {
            Path path = Path.of(configured.trim());
            if (!path.isAbsolute()) {
                path = pluginsFolder().resolve(path);
            }
            if (Files.isDirectory(path.resolve(EssentialsHomeReader.USER_DATA_FOLDER))) {
                return path;
            }
            if (Files.isDirectory(path)) {
                return path;
            }
            return null;
        }

        for (String name : KNOWN_FOLDERS) {
            Path candidate = pluginsFolder().resolve(name);
            if (Files.isDirectory(candidate.resolve(EssentialsHomeReader.USER_DATA_FOLDER))) {
                return candidate;
            }
        }
        return null;
    }

    /**
     * The folders that were searched, for the error message.
     *
     * @return the candidate paths
     */
    @NotNull
    private List<String> candidateFolders() {
        List<String> candidates = new ArrayList<>();
        for (String name : KNOWN_FOLDERS) {
            candidates.add(pluginsFolder().resolve(name).toString());
        }
        return candidates;
    }

    /**
     * The plugins folder, which is the parent of this plugin's data folder.
     *
     * @return the plugins folder
     */
    @NotNull
    private Path pluginsFolder() {
        Path parent = plugin.getDataFolder().toPath().getParent();
        return parent != null ? parent : plugin.getDataFolder().toPath();
    }

    /**
     * Snapshot the loaded worlds.
     *
     * @return the world index
     */
    @NotNull
    private WorldIndex buildWorldIndex() {
        Map<UUID, String> byUuid = new HashMap<>();
        List<String> names = new ArrayList<>();
        for (World world : Bukkit.getWorlds()) {
            byUuid.put(world.getUID(), world.getName());
            names.add(world.getName());
        }
        return WorldIndex.of(byUuid, names);
    }

    /**
     * Whether at least one player file is named after a player instead of after their UUID.
     *
     * <p>Only the files of the EssentialsX releases before 2.20 look like that. When every file is
     * named after a UUID, no name has to be resolved at all — and the server does not have to list
     * its offline players, which is not free on a server with a long history.</p>
     *
     * @param userDataFolder the EssentialsX {@code userdata} folder
     * @return true when a name lookup is needed
     */
    private boolean needsPlayerNameLookup(@NotNull Path userDataFolder) {
        try (Stream<Path> stream = Files.list(userDataFolder)) {
            return stream
                    .map(path -> path.getFileName().toString())
                    .filter(name -> name.endsWith(".yml"))
                    .map(EssentialsHomeReader::baseName)
                    .anyMatch(name -> tryParseUuid(name) == null);
        } catch (IOException e) {
            // If the folder cannot be listed, assume the worst and look the names up.
            return true;
        }
    }

    /**
     * Snapshot the players the server knows.
     *
     * <p>Only the EssentialsX files of the versions before 2.20 need this: they are named after the
     * player, and the name has to be turned back into a UUID. The server's own player records
     * answer that without a network call, and the {@code usermap.csv} of the old EssentialsX
     * releases is read as a second source.</p>
     *
     * @param essentialsFolder the EssentialsX data folder
     * @param lookupNames       whether the offline players have to be listed at all
     * @return the name index
     */
    @NotNull
    private NameIndex buildNameIndex(@NotNull Path essentialsFolder, boolean lookupNames) {
        Map<String, UUID> byName = new HashMap<>();

        for (Player online : Bukkit.getOnlinePlayers()) {
            byName.put(online.getName(), online.getUniqueId());
        }

        if (lookupNames) {
            try {
                for (OfflinePlayer offline : Bukkit.getOfflinePlayers()) {
                    String name = offline.getName();
                    if (name != null) {
                        byName.putIfAbsent(name, offline.getUniqueId());
                    }
                }
            } catch (RuntimeException e) {
                // Some server implementations refuse to list the offline players. The import still
                // works for the files that carry their own UUID.
                ConsoleLog.warn("migration.offline-players-unavailable", String.valueOf(e.getMessage()));
            }
        }

        readUserMap(essentialsFolder.resolve("usermap.csv"), byName);
        return NameIndex.of(byName);
    }

    /**
     * Read the name to UUID mapping of the old EssentialsX releases.
     *
     * @param file   the {@code usermap.csv} file
     * @param byName the map to add the entries to
     */
    private void readUserMap(@NotNull Path file, @NotNull Map<String, UUID> byName) {
        if (!Files.isRegularFile(file)) {
            return;
        }
        try {
            for (String line : Files.readAllLines(file, StandardCharsets.UTF_8)) {
                String trimmed = line.trim();
                if (trimmed.isEmpty()) {
                    continue;
                }
                String[] parts = trimmed.split(",");
                if (parts.length < 2) {
                    continue;
                }
                String name = parts[0].trim();
                if (name.equalsIgnoreCase("name")) {
                    // The header row.
                    continue;
                }
                UUID uuid = tryParseUuid(parts[1].trim());
                if (uuid != null) {
                    byName.putIfAbsent(name, uuid);
                }
            }
        } catch (IOException | RuntimeException e) {
            ConsoleLog.warn("migration.usermap-unreadable", String.valueOf(e.getMessage()));
        }
    }

    /**
     * Send the result of the import back to whoever asked for it.
     *
     * <p>The report states how many of the players EssentialsX knew were actually synced. A player
     * that could not be matched to a UUID keeps their homes in EssentialsX only, and an
     * administrator who cannot see that list will believe the migration reached everyone.</p>
     */
    private void sendReport(@NotNull CommandSender sender, @NotNull ImportReport report, boolean dryRun) {
        runOnSenderThread(sender, () -> {
            MessageUtil.send(sender, "migrate-finished",
                    Placeholder.unparsed("players", String.valueOf(report.players())),
                    Placeholder.unparsed("found", String.valueOf(report.playersFound())),
                    Placeholder.unparsed("imported", String.valueOf(report.imported())),
                    Placeholder.unparsed("updated", String.valueOf(report.updated())),
                    Placeholder.unparsed("skipped", String.valueOf(report.skipped())),
                    Placeholder.unparsed("failed", String.valueOf(report.failed())));
            if (report.playersSkipped() > 0) {
                MessageUtil.send(sender, "migrate-unmatched",
                        Placeholder.unparsed("count", String.valueOf(report.playersSkipped())),
                        Placeholder.unparsed("names", unmatchedNames(report)));
            }
            if (dryRun) {
                MessageUtil.send(sender, "migrate-dry-run");
            }
            for (String note : report.notes()) {
                MessageUtil.send(sender, "migrate-detail", Placeholder.unparsed("detail", note));
            }
        });
    }

    /**
     * The names of the players that could not be matched to a UUID.
     *
     * @param report what the import did
     * @return the names, with a marker when the list was cut short
     */
    @NotNull
    private static String unmatchedNames(@NotNull ImportReport report) {
        String names = String.join(", ", report.unmatchedPlayers());
        return report.unmatchedPlayersTruncated() ? names + ", ..." : names;
    }

    /**
     * Run an action on the thread that owns the sender.
     *
     * <p>A player belongs to a region, so their messages have to be sent from there; the console
     * belongs to nobody in particular and is served by the global scheduler.</p>
     *
     * @param sender the receiver of the message
     * @param action the action to run
     */
    private void runOnSenderThread(@NotNull CommandSender sender, @NotNull Runnable action) {
        if (sender instanceof Player player) {
            player.getScheduler().run(plugin, scheduled -> action.run(), null);
        } else {
            plugin.getServer().getGlobalRegionScheduler().run(plugin, scheduled -> action.run());
        }
    }

    @Nullable
    private static UUID tryParseUuid(@NotNull String value) {
        try {
            return UUID.fromString(value);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }
}
