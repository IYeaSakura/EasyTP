package net.sakurain.mc.easytp.migration;

import net.sakurain.mc.easytp.storage.HomeData;
import net.sakurain.mc.easytp.storage.HomeRepository;
import net.sakurain.mc.easytp.util.NameValidator;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.nio.file.Path;
import java.sql.SQLException;
import java.util.HashSet;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * Imports the homes of an EssentialsX installation into EasyTP's own table.
 *
 * <p>The import is read-only towards EssentialsX: nothing is written back and no file is moved or
 * deleted, so the administrator can keep EssentialsX around for a while and compare the two. That
 * also makes the import repeatable — running it twice does not duplicate anything.</p>
 *
 * <p>Everything in this class is free of Bukkit state. The world and player lookups it needs arrive
 * as snapshots ({@link WorldIndex}, {@link NameIndex}) that were taken on the server thread, which
 * is what allows the import itself to run on the database thread.</p>
 */
public final class EssentialsImporter {

    private final HomeRepository repository;
    private final WorldIndex worlds;
    private final NameIndex names;

    /**
     * @param repository where the homes are written to
     * @param worlds     the worlds that are currently loaded
     * @param names      the players the server knows
     */
    public EssentialsImporter(@NotNull HomeRepository repository,
                              @NotNull WorldIndex worlds,
                              @NotNull NameIndex names) {
        this.repository = repository;
        this.worlds = worlds;
        this.names = names;
    }

    /**
     * Import every home stored in an EssentialsX {@code userdata} folder.
     *
     * @param userDataFolder the folder holding the EssentialsX player files
     * @param overwrite      whether a home that already exists in EasyTP may be replaced
     * @param dryRun         when true nothing is written, only counted
     * @param maxHomes       the configured per-player limit, or a negative value for no limit
     * @return what the import did
     */
    @NotNull
    public ImportReport importFrom(@NotNull Path userDataFolder, boolean overwrite, boolean dryRun, int maxHomes) {
        ImportReport report = new ImportReport();
        EssentialsHomeReader.Scan scan = new EssentialsHomeReader().read(userDataFolder);
        report.filesScanned(scan.players().size() + scan.unreadableFiles().size());
        report.playersFound(scan.players().size());

        for (String failure : scan.unreadableFiles()) {
            report.addNote("could not read " + failure);
        }

        for (EssentialsPlayerData player : scan.players()) {
            UUID uuid = resolvePlayer(player);
            if (uuid == null) {
                report.playersSkipped(report.playersSkipped() + 1);
                report.addUnmatchedPlayer(describe(player));
                report.addNote("unknown player '" + describe(player) + "'; their homes were skipped");
                continue;
            }
            report.players(report.players() + 1);
            importHomes(player, uuid, overwrite, dryRun, report);
            reportOverLimit(uuid, maxHomes, report);
        }

        return report;
    }

    /**
     * Import the homes of a single player.
     */
    private void importHomes(@NotNull EssentialsPlayerData player, @NotNull UUID uuid,
                             boolean overwrite, boolean dryRun, @NotNull ImportReport report) {
        Set<String> importedNames = new HashSet<>();

        for (EssentialsHome home : player.homes()) {
            report.homesFound(report.homesFound() + 1);

            Optional<String> world = worlds.resolve(home.worldRefs());
            if (world.isEmpty()) {
                report.skippedUnknownWorld(report.skippedUnknownWorld() + 1);
                report.addNote("home '" + home.name() + "' of " + describe(player)
                        + " points at the world '" + home.worldRefs().get(0) + "', which is not loaded");
                continue;
            }

            String name = NameValidator.sanitizeLocationName(home.name());
            if (!name.equals(home.name())) {
                report.renamed(report.renamed() + 1);
                report.addNote("home '" + home.name() + "' of " + describe(player)
                        + " was imported as '" + name + "'");
            }

            if (!importedNames.add(name)) {
                report.skippedDuplicate(report.skippedDuplicate() + 1);
                report.addNote("home '" + name + "' of " + describe(player)
                        + " was skipped because another home of the same player used that name");
                continue;
            }

            HomeData data = new HomeData(uuid, name, world.get(), home.x(), home.y(), home.z(),
                    home.yaw(), home.pitch());

            boolean exists;
            try {
                exists = repository.find(uuid, name) != null;
            } catch (SQLException e) {
                report.failed(report.failed() + 1);
                report.addNote("could not read the home '" + name + "' of " + describe(player)
                        + ": " + e.getMessage());
                continue;
            }

            if (exists && !overwrite) {
                report.skippedExisting(report.skippedExisting() + 1);
                report.addNote("home '" + name + "' of " + describe(player)
                        + " already exists in EasyTP and was left untouched");
                continue;
            }

            if (dryRun) {
                if (exists) {
                    report.updated(report.updated() + 1);
                } else {
                    report.imported(report.imported() + 1);
                }
                continue;
            }

            try {
                repository.save(data);
            } catch (SQLException e) {
                report.failed(report.failed() + 1);
                report.addNote("could not save the home '" + name + "' of " + describe(player)
                        + ": " + e.getMessage());
                continue;
            }

            if (exists) {
                report.updated(report.updated() + 1);
            } else {
                report.imported(report.imported() + 1);
            }
        }
    }

    /**
     * Report a player who ended up with more homes than the limit allows.
     *
     * <p>The homes are imported anyway: dropping them would take something away from the player that
     * they had before the migration. The player simply cannot add another home until they delete
     * one.</p>
     */
    private void reportOverLimit(@NotNull UUID uuid, int maxHomes, @NotNull ImportReport report) {
        if (maxHomes < 0) {
            return;
        }
        try {
            int count = repository.countByPlayer(uuid);
            if (count > maxHomes) {
                report.playersOverLimit(report.playersOverLimit() + 1);
                report.addNote("a player has " + count + " homes, more than the limit of " + maxHomes
                        + "; they were imported anyway");
            }
        } catch (SQLException e) {
            report.failed(report.failed() + 1);
            report.addNote("could not count the homes of a player: " + e.getMessage());
        }
    }

    /**
     * Find the UUID of the player a file belongs to.
     *
     * <p>The file name is authoritative: from 2.20 on it is the UUID. For the older files that were
     * named after the player, the name is looked up in the index the server provided.</p>
     *
     * @param player the parsed player file
     * @return the UUID, or null when the player cannot be identified
     */
    @Nullable
    private UUID resolvePlayer(@NotNull EssentialsPlayerData player) {
        if (player.uuid() != null) {
            return player.uuid();
        }
        return names.lookup(player.name()).orElse(null);
    }

    /**
     * A readable description of a player, for the notes.
     */
    @NotNull
    private static String describe(@NotNull EssentialsPlayerData player) {
        if (player.name() != null && !player.name().isBlank()) {
            return player.name();
        }
        return player.uuid() != null ? player.uuid().toString() : "unknown";
    }
}
