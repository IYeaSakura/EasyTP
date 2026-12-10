package net.sakurain.mc.easytp.migration;

import net.sakurain.mc.easytp.storage.DatabaseManager;
import net.sakurain.mc.easytp.storage.HomeData;
import net.sakurain.mc.easytp.storage.HomeRepository;
import net.sakurain.mc.easytp.util.ConsoleLog;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Tests for the import of EssentialsX homes into EasyTP's own table.
 *
 * <p>The import writes to a real SQLite file, because the questions worth asking about it — does a
 * home end up with the right coordinates, is an existing home left alone, does a dry run really
 * write nothing — are questions about the database, not about the parser.</p>
 */
class EssentialsImporterTest {

    private static final Logger LOGGER = Logger.getLogger("EasyTPTest");

    private static final UUID NOTCH = UUID.fromString("069a79f4-44e9-4726-a5be-fca90e38aaf5");
    private static final UUID JEB = UUID.fromString("853c80ef-3c37-49fd-aa49-938b674adae6");
    private static final UUID WORLD_UUID = UUID.fromString("3f6a1f0d-1e0d-4b8e-9d2e-7f5f0d3a1b2c");

    private DatabaseManager databaseManager;
    private HomeRepository repository;
    private Path userData;

    @BeforeEach
    void setUp(@TempDir Path directory) throws Exception {
        ConsoleLog.load(EssentialsImporterTest.class.getClassLoader(), LOGGER, "en");
        File databaseFile = directory.resolve("data.db").toFile();
        databaseManager = new DatabaseManager(databaseFile, LOGGER);
        databaseManager.initialize();
        repository = new HomeRepository(databaseManager);

        userData = directory.resolve("userdata");
        Files.createDirectories(userData);
    }

    @AfterEach
    void tearDown() {
        databaseManager.close();
    }

    @Test
    void importsTheHomesOfEveryPlayer() throws Exception {
        write(NOTCH + ".yml", """
                last-account-name: Notch
                homes:
                  default:
                    world: 3f6a1f0d-1e0d-4b8e-9d2e-7f5f0d3a1b2c
                    world-name: world
                    x: 12.5
                    y: 64.0
                    z: -30.25
                    yaw: 90.0
                    pitch: 0.0
                """);
        // The old layout: the file is named after the player, so the name has to be resolved.
        write("Jeb.yml", """
                homes:
                  tower:
                    world: world
                    x: 1.0
                    y: 2.0
                    z: 3.0
                """);

        ImportReport report = importAll(false, false, 5);

        assertEquals(2, report.imported());
        assertEquals(0, report.skipped());
        assertEquals(0, report.failed());

        HomeData notchHome = repository.find(NOTCH, "default");
        assertNotNull(notchHome);
        assertEquals("world", notchHome.worldName());
        assertEquals(12.5, notchHome.x());
        assertEquals(-30.25, notchHome.z());

        HomeData jebHome = repository.find(JEB, "tower");
        assertNotNull(jebHome);
        assertEquals("world", jebHome.worldName());
    }

    @Test
    void skipsAHomeInAWorldThatIsNotLoaded() throws Exception {
        write(NOTCH + ".yml", """
                homes:
                  default:
                    world: world
                    x: 1.0
                    y: 2.0
                    z: 3.0
                  lost:
                    world: world_the_end
                    x: 4.0
                    y: 5.0
                    z: 6.0
                """);

        ImportReport report = importAll(false, false, 5);

        assertEquals(1, report.imported());
        assertEquals(1, report.skippedUnknownWorld());
        assertNull(repository.find(NOTCH, "lost"));
    }

    @Test
    void leavesAnExistingHomeAloneUnlessOverwritingIsAllowed() throws Exception {
        repository.save(new HomeData(NOTCH, "default", "world", 100.0, 70.0, 100.0, 0f, 0f));
        write(NOTCH + ".yml", """
                homes:
                  default:
                    world: world
                    x: 1.0
                    y: 2.0
                    z: 3.0
                """);

        ImportReport report = importAll(false, false, 5);

        assertEquals(0, report.imported());
        assertEquals(1, report.skippedExisting());
        assertEquals(100.0, repository.find(NOTCH, "default").x());
    }

    @Test
    void replacesAnExistingHomeWhenOverwritingIsAllowed() throws Exception {
        repository.save(new HomeData(NOTCH, "default", "world", 100.0, 70.0, 100.0, 0f, 0f));
        write(NOTCH + ".yml", """
                homes:
                  default:
                    world: world
                    x: 1.0
                    y: 2.0
                    z: 3.0
                """);

        ImportReport report = importAll(true, false, 5);

        assertEquals(1, report.updated());
        assertEquals(0, report.skippedExisting());
        assertEquals(1.0, repository.find(NOTCH, "default").x());
    }

    @Test
    void writesNothingInADryRun() throws Exception {
        write(NOTCH + ".yml", """
                homes:
                  default:
                    world: world
                    x: 1.0
                    y: 2.0
                    z: 3.0
                """);

        ImportReport report = importAll(false, true, 5);

        assertEquals(1, report.imported());
        assertNull(repository.find(NOTCH, "default"), "a dry run must not write anything");
    }

    @Test
    void renamesAHomeThatEasyTPWouldNotAccept() throws Exception {
        write(NOTCH + ".yml", """
                homes:
                  base/room:
                    world: world
                    x: 1.0
                    y: 2.0
                    z: 3.0
                """);

        ImportReport report = importAll(false, false, 5);

        assertEquals(1, report.renamed());
        assertNotNull(repository.find(NOTCH, "base_room"));
        assertNull(repository.find(NOTCH, "base/room"));
    }

    @Test
    void skipsAPlayerWhoseNameCannotBeResolved() throws Exception {
        write("Nobody.yml", """
                homes:
                  default:
                    world: world
                    x: 1.0
                    y: 2.0
                    z: 3.0
                """);

        ImportReport report = importAll(false, false, 5);

        assertEquals(1, report.playersSkipped());
        assertEquals(0, report.imported());
        assertEquals(0, report.players(), "a player that could not be identified is not synced");
        assertEquals(1, report.playersFound(), "the player file still has to be counted");
        assertEquals(List.of("Nobody"), report.unmatchedPlayers());
    }

    @Test
    void reportsHowManyPlayersWereSynced() throws Exception {
        write(NOTCH + ".yml", """
                homes:
                  default:
                    world: world
                    x: 1.0
                    y: 2.0
                    z: 3.0
                """);
        write("Nobody.yml", """
                homes:
                  default:
                    world: world
                    x: 4.0
                    y: 5.0
                    z: 6.0
                """);

        ImportReport report = importAll(false, false, 5);

        assertEquals(2, report.playersFound(), "every player file has to be counted");
        assertEquals(1, report.players(), "only the identified player is synced");
        assertEquals(1, report.playersSkipped());
        assertEquals(1, report.imported());

        assertTrue(report.summary().contains("playersFound=2"), report.summary());
        assertTrue(report.summary().contains("unmatched=1"), report.summary());
    }

    @Test
    void importsMoreHomesThanTheLimitAndReportsIt() throws Exception {
        write(NOTCH + ".yml", """
                homes:
                  one:
                    world: world
                    x: 1.0
                    y: 2.0
                    z: 3.0
                  two:
                    world: world
                    x: 4.0
                    y: 5.0
                    z: 6.0
                """);

        ImportReport report = importAll(false, false, 1);

        assertEquals(2, report.imported(), "a home the player already had must not be dropped");
        assertEquals(1, report.playersOverLimit());
        assertEquals(2, repository.findByPlayer(NOTCH).size());
    }

    @Test
    void countsTheHomesItFound() throws Exception {
        write(NOTCH + ".yml", """
                homes:
                  one:
                    world: world
                    x: 1.0
                    y: 2.0
                    z: 3.0
                  two:
                    world: world
                    x: 4.0
                    y: 5.0
                    z: 6.0
                """);

        ImportReport report = importAll(false, false, 5);

        assertEquals(2, report.homesFound());
        assertEquals(1, report.players());
        assertEquals(1, report.filesScanned());
        assertTrue(report.summary().contains("imported=2"));
    }

    private ImportReport importAll(boolean overwrite, boolean dryRun, int maxHomes) {
        Map<UUID, String> byUuid = new HashMap<>();
        byUuid.put(WORLD_UUID, "world");
        WorldIndex worlds = WorldIndex.of(byUuid, List.of("world"));

        Map<String, UUID> byName = new HashMap<>();
        byName.put("Jeb", JEB);
        NameIndex names = NameIndex.of(byName);

        return new EssentialsImporter(repository, worlds, names)
                .importFrom(userData, overwrite, dryRun, maxHomes);
    }

    private void write(String fileName, String content) throws Exception {
        Files.writeString(userData.resolve(fileName), content, StandardCharsets.UTF_8);
    }
}
