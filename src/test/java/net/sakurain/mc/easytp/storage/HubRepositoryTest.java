package net.sakurain.mc.easytp.storage;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.nio.file.Path;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Tests for {@link HubRepository} against a real SQLite file.
 *
 * <p>The main cities are shared by the whole server, so the properties that matter are different
 * from the home ones: the name is the identity, it must not depend on how it was capitalised, and
 * one main city must never end up as two rows.</p>
 */
class HubRepositoryTest {

    private static final Logger LOGGER = Logger.getLogger("EasyTPTest");

    private DatabaseManager databaseManager;
    private HubRepository repository;

    @BeforeEach
    void setUp(@TempDir Path directory) {
        File databaseFile = directory.resolve("data.db").toFile();
        databaseManager = new DatabaseManager(databaseFile, LOGGER);
        databaseManager.initialize();
        repository = new HubRepository(databaseManager);
    }

    @AfterEach
    void tearDown() {
        databaseManager.close();
    }

    @Test
    void savedHubComesBackUnchanged() throws SQLException {
        repository.save(hub("main", "world", 12.5, 71.25, -30.75));

        HubData loaded = repository.find("main");

        assertNotNull(loaded);
        assertEquals("main", loaded.name());
        assertEquals("world", loaded.worldName());
        assertEquals(12.5, loaded.x());
        assertEquals(71.25, loaded.y());
        assertEquals(-30.75, loaded.z());
        assertEquals(90.0f, loaded.yaw());
        assertEquals(12.0f, loaded.pitch());
    }

    @Test
    void findReturnsNullForAnUnknownName() throws SQLException {
        assertNull(repository.find("nope"));
    }

    @Test
    void theNameIsMatchedWithoutRegardToCase() throws SQLException {
        repository.save(hub("Main", "world", 0, 64, 0));

        // The column is COLLATE NOCASE, so this finds the row that was stored as "Main".
        assertNotNull(repository.find("main"));
        assertNotNull(repository.find("MAIN"));
    }

    @Test
    void savingTheSameNameInAnotherCaseUpdatesInsteadOfDuplicating() throws SQLException {
        repository.save(hub("Main", "world", 1, 64, 1));
        repository.save(hub("main", "world", 2, 65, 2));

        assertEquals(1, repository.count());
        HubData reloaded = repository.find("MAIN");
        assertNotNull(reloaded);
        assertEquals(2.0, reloaded.x());
        assertEquals(65.0, reloaded.y());
    }

    @Test
    void findAllIsSortedByNameAndComplete() throws SQLException {
        repository.save(hub("town", "world", 0, 64, 0));
        repository.save(hub("Alpha", "world", 0, 64, 0));
        repository.save(hub("market", "world", 0, 64, 0));

        assertEquals(List.of("Alpha", "market", "town"), names(repository.findAll()));
    }

    @Test
    void resavingKeepsCreatedAtAndMovesUpdatedAt() throws SQLException {
        repository.save(hub("main", "world", 1, 64, 1));
        long createdAt = timestamp("main", "created_at");
        long updatedAtBefore = timestamp("main", "updated_at");

        sleepBriefly();
        repository.save(hub("main", "world", 2, 65, 2));

        assertEquals(1, repository.count(), "re-saving must not duplicate the row");
        assertEquals(createdAt, timestamp("main", "created_at"));
        assertTrue(timestamp("main", "updated_at") > updatedAtBefore);
    }

    @Test
    void deleteReportsHowManyRowsItRemoved() throws SQLException {
        repository.save(hub("main", "world", 0, 64, 0));

        assertEquals(1, repository.delete("main"));
        assertEquals(0, repository.delete("main"));
        assertEquals(0, repository.count());
    }

    @Test
    void deleteAlsoIgnoresTheCaseOfTheName() throws SQLException {
        repository.save(hub("Main", "world", 0, 64, 0));

        assertEquals(1, repository.delete("main"));
        assertEquals(0, repository.count());
    }

    @Test
    void countReportsTheNumberOfHubs() throws SQLException {
        assertEquals(0, repository.count());
        repository.save(hub("main", "world", 0, 64, 0));
        repository.save(hub("town", "world", 0, 64, 0));
        assertEquals(2, repository.count());
    }

    private static HubData hub(String name, String world, double x, double y, double z) {
        return new HubData(name, world, x, y, z, 90.0f, 12.0f);
    }

    private static List<String> names(List<HubData> hubs) {
        return hubs.stream().map(HubData::name).toList();
    }

    private long timestamp(String name, String column) throws SQLException {
        return databaseManager.withConnection(connection -> {
            try (PreparedStatement statement = connection.prepareStatement(
                    "SELECT " + column + " FROM easytp_hubs WHERE hub_name = ?")) {
                statement.setString(1, name);
                try (ResultSet rows = statement.executeQuery()) {
                    return rows.next() ? rows.getLong(1) : -1L;
                }
            }
        });
    }

    private static void sleepBriefly() {
        try {
            // updated_at has millisecond resolution; the two saves must be distinguishable.
            Thread.sleep(5L);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
