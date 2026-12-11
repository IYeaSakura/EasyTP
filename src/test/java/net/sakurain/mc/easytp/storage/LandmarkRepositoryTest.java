package net.sakurain.mc.easytp.storage;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.nio.file.Path;
import java.sql.SQLException;
import java.util.List;
import java.util.UUID;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Tests for landmark storage against a real SQLite file.
 *
 * <p>They cover what the feature relies on: the per-owner limit is enforced inside the insert
 * transaction, names are unique regardless of case, the ranking really is by heat, and the daily
 * decay never pushes heat below zero.</p>
 */
class LandmarkRepositoryTest {

    private static final Logger LOGGER = Logger.getLogger("EasyTPTest");

    private DatabaseManager databaseManager;
    private LandmarkRepository repository;
    private LandmarkHeatRepository heatRepository;

    @BeforeEach
    void setUp(@TempDir Path directory) {
        File databaseFile = directory.resolve("data.db").toFile();
        databaseManager = new DatabaseManager(databaseFile, LOGGER);
        databaseManager.initialize();
        repository = new LandmarkRepository(databaseManager);
        heatRepository = new LandmarkHeatRepository(databaseManager);
    }

    @AfterEach
    void tearDown() {
        databaseManager.close();
    }

    @Test
    void createdLandmarkComesBackUnchanged() throws SQLException {
        UUID owner = UUID.randomUUID();
        long id = repository.insert(landmark(owner, "Spawn Hub", 0, 0), 5);
        assertTrue(id > 0);

        LandmarkData loaded = repository.findByName("Spawn Hub");
        assertNotNull(loaded);
        assertEquals(id, loaded.id());
        assertEquals(owner, loaded.ownerUuid());
        assertEquals("world", loaded.worldName());
        assertEquals(12.5, loaded.x());
    }

    @Test
    void nameLookupIgnoresCase() throws SQLException {
        repository.insert(landmark(UUID.randomUUID(), "Harbour", 0, 0), 5);

        assertNotNull(repository.findByName("harbour"));
        assertNotNull(repository.findByName("HARBOUR"));
    }

    @Test
    void duplicateNamesAreRefused() throws SQLException {
        repository.insert(landmark(UUID.randomUUID(), "Market", 0, 0), 5);

        assertThrows(SQLException.class,
                () -> repository.insert(landmark(UUID.randomUUID(), "market", 0, 0), 5));
    }

    @Test
    void perOwnerLimitIsEnforced() throws SQLException {
        UUID owner = UUID.randomUUID();

        assertEquals(true, repository.insert(landmark(owner, "One", 0, 0), 1) > 0);
        assertEquals(-1L, repository.insert(landmark(owner, "Two", 0, 0), 1),
                "the second landmark must be refused by the same transaction that counts");
        assertEquals(1, repository.countByOwner(owner));
    }

    @Test
    void rankingIsByHeat() throws SQLException {
        long cold = repository.insert(landmark(UUID.randomUUID(), "Cold", 0, 0), 5);
        long hot = repository.insert(landmark(UUID.randomUUID(), "Hot", 0, 0), 5);
        repository.addHeat(hot, 50);

        List<LandmarkData> ranked = repository.findAllByHeat();
        assertEquals(2, ranked.size());
        assertEquals("Hot", ranked.get(0).name());
        assertEquals("Cold", ranked.get(1).name());
        assertEquals(0, repository.findByName("Cold").heat());
        assertTrue(repository.findByName("Hot").heat() > cold);
    }

    @Test
    void heatNeverDropsBelowZero() throws SQLException {
        long id = repository.insert(landmark(UUID.randomUUID(), "Fading", 0, 0), 5);
        repository.addHeat(id, 10);
        repository.addHeat(id, -50);

        assertEquals(0, repository.findByName("Fading").heat());
    }

    @Test
    void decayScalesEveryLandmark() throws SQLException {
        long id = repository.insert(landmark(UUID.randomUUID(), "Busy", 0, 0), 5);
        repository.addHeat(id, 100);

        repository.decayAll(0.95);

        assertEquals(95.0, repository.findByName("Busy").heat(), 0.0001);
    }

    @Test
    void deletionRemovesTheRow() throws SQLException {
        long id = repository.insert(landmark(UUID.randomUUID(), "Gone", 0, 0), 5);

        assertEquals(1, repository.delete(id));
        assertNull(repository.findByName("Gone"));
    }

    @Test
    void dailyBudgetStopsAtTheCap() throws SQLException {
        UUID player = UUID.randomUUID();
        String day = "2026-12-11";

        assertEquals(10, heatRepository.addWithinBudget(player, day, 10, 25));
        assertEquals(10, heatRepository.addWithinBudget(player, day, 10, 25));
        assertEquals(5, heatRepository.addWithinBudget(player, day, 10, 25));
        assertEquals(0, heatRepository.addWithinBudget(player, day, 10, 25));
        assertEquals(25, heatRepository.contributed(player, day));
    }

    @Test
    void budgetResetsOnANewDay() throws SQLException {
        UUID player = UUID.randomUUID();
        heatRepository.addWithinBudget(player, "2026-12-11", 100, 100);

        assertEquals(10, heatRepository.addWithinBudget(player, "2026-12-12", 10, 100));
        assertEquals(100, heatRepository.contributed(player, "2026-12-11"));
    }

    private static LandmarkData landmark(UUID owner, String name, double heat, long ignored) {
        long now = System.currentTimeMillis();
        return new LandmarkData(0, owner, "Owner", name, "world",
                12.5, 64.0, -8.5, 90f, 0f,
                null, null, null, null, 0, heat, now, now);
    }
}
