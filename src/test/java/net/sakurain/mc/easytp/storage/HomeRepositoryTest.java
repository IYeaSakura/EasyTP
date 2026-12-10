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
import java.util.UUID;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Tests for {@link HomeRepository} against a real SQLite file.
 *
 * <p>They cover the four properties the async refactor depends on: the stored values survive a
 * round trip, re-saving updates in place instead of duplicating, the row count is a truthful answer
 * to "did this exist", and the per-player limit is enforced inside a transaction so it cannot be
 * raced.</p>
 */
class HomeRepositoryTest {

    private static final Logger LOGGER = Logger.getLogger("EasyTPTest");

    private DatabaseManager databaseManager;
    private HomeRepository repository;

    @BeforeEach
    void setUp(@TempDir Path directory) {
        File databaseFile = directory.resolve("data.db").toFile();
        databaseManager = new DatabaseManager(databaseFile, LOGGER);
        databaseManager.initialize();
        repository = new HomeRepository(databaseManager);
    }

    @AfterEach
    void tearDown() {
        databaseManager.close();
    }

    @Test
    void savedHomeComesBackUnchanged() throws SQLException {
        UUID player = UUID.randomUUID();
        repository.save(home(player, "base", "world_nether", 12.5, 71.25, -30.75));

        HomeData loaded = repository.find(player, "base");

        assertNotNull(loaded);
        assertEquals(player, loaded.playerUuid());
        assertEquals("base", loaded.name());
        assertEquals("world_nether", loaded.worldName());
        assertEquals(12.5, loaded.x());
        assertEquals(71.25, loaded.y());
        assertEquals(-30.75, loaded.z());
        assertEquals(90.0f, loaded.yaw());
        assertEquals(12.0f, loaded.pitch());
    }

    @Test
    void findReturnsNullForAnUnknownName() throws SQLException {
        assertNull(repository.find(UUID.randomUUID(), "nope"));
    }

    @Test
    void findByPlayerIsScopedToThatPlayerAndSortedCaseInsensitively() throws SQLException {
        UUID player = UUID.randomUUID();
        UUID other = UUID.randomUUID();
        repository.save(home(player, "beta", "world", 0, 64, 0));
        repository.save(home(player, "Alpha", "world", 0, 64, 0));
        repository.save(home(player, "gamma", "world", 0, 64, 0));
        repository.save(home(other, "delta", "world", 0, 64, 0));

        assertEquals(List.of("Alpha", "beta", "gamma"), names(repository.findByPlayer(player)));
        assertEquals(List.of("delta"), names(repository.findByPlayer(other)));
        assertEquals(3, repository.countByPlayer(player));
        assertEquals(1, repository.countByPlayer(other));
    }

    @Test
    void resavingReplacesTheRowAndKeepsCreatedAt() throws SQLException {
        UUID player = UUID.randomUUID();
        repository.save(home(player, "base", "world", 1, 64, 1));
        long createdAt = timestamp(player, "base", "created_at");
        long updatedAtBefore = timestamp(player, "base", "updated_at");

        sleepBriefly();
        repository.save(home(player, "base", "world", 2, 65, 2));

        assertEquals(1, repository.countByPlayer(player), "re-saving must not duplicate the row");
        assertEquals(createdAt, timestamp(player, "base", "created_at"));
        assertTrue(timestamp(player, "base", "updated_at") > updatedAtBefore);
        HomeData reloaded = repository.find(player, "base");
        assertNotNull(reloaded);
        assertEquals(2.0, reloaded.x());
        assertEquals(65.0, reloaded.y());
    }

    @Test
    void deleteReportsHowManyRowsItRemoved() throws SQLException {
        UUID player = UUID.randomUUID();
        repository.save(home(player, "base", "world", 0, 64, 0));

        assertEquals(1, repository.delete(player, "base"));
        assertEquals(0, repository.delete(player, "base"));
    }

    @Test
    void renameReportsHowManyRowsItUpdated() throws SQLException {
        UUID player = UUID.randomUUID();
        repository.save(home(player, "old", "world", 0, 64, 0));

        assertEquals(1, repository.rename(player, "old", "new"));
        assertEquals(0, repository.rename(player, "old", "newer"));
        assertNull(repository.find(player, "old"));
        assertNotNull(repository.find(player, "new"));
    }

    @Test
    void renamingOntoAnExistingNameViolatesTheUniqueConstraint() throws SQLException {
        UUID player = UUID.randomUUID();
        repository.save(home(player, "one", "world", 0, 64, 0));
        repository.save(home(player, "two", "world", 0, 64, 0));

        // TeleportManager pre-checks this for a friendly message; the schema has to back it up for
        // the case where the check and the write are not in the same breath.
        assertThrows(SQLException.class, () -> repository.rename(player, "two", "one"));
        assertEquals(2, repository.countByPlayer(player));
    }

    @Test
    void updateLocationWritesEveryCoordinate() throws SQLException {
        UUID player = UUID.randomUUID();
        repository.save(home(player, "base", "world", 0, 64, 0));

        int updated = databaseManager.withConnection(connection -> repository.updateLocation(
                connection, player, "base", "world_the_end", -7.5, 40.0, 9.25, 180.0f, -30.0f));

        assertEquals(1, updated);
        HomeData reloaded = repository.find(player, "base");
        assertNotNull(reloaded);
        assertEquals("world_the_end", reloaded.worldName());
        assertEquals(-7.5, reloaded.x());
        assertEquals(40.0, reloaded.y());
        assertEquals(9.25, reloaded.z());
        assertEquals(180.0f, reloaded.yaw());
        assertEquals(-30.0f, reloaded.pitch());
    }

    @Test
    void updateLocationReportsZeroForAnUnknownHome() throws SQLException {
        int updated = databaseManager.withConnection(connection -> repository.updateLocation(
                connection, UUID.randomUUID(), "missing", "world", 0, 0, 0, 0f, 0f));
        assertEquals(0, updated);
    }

    @Test
    void updateLocationRejectsAnUnknownWorld() {
        UUID player = UUID.randomUUID();
        assertThrows(IllegalArgumentException.class, () -> databaseManager.withConnection(connection ->
                repository.updateLocation(connection, player, "base", null, 0, 0, 0, 0f, 0f)));
    }

    @Test
    void limitBlocksCreatingButNeverReSaving() throws SQLException {
        UUID player = UUID.randomUUID();

        assertEquals(HomeRepository.SaveOutcome.CREATED,
                repository.saveWithinLimit(player, "a", home(player, "a", "world", 1, 64, 1), 2));
        assertEquals(HomeRepository.SaveOutcome.CREATED,
                repository.saveWithinLimit(player, "b", home(player, "b", "world", 1, 64, 1), 2));
        assertEquals(HomeRepository.SaveOutcome.LIMIT_REACHED,
                repository.saveWithinLimit(player, "c", home(player, "c", "world", 1, 64, 1), 2));
        assertEquals(2, repository.countByPlayer(player));

        // Re-setting an existing home has to work even at the cap: this is /sethome updating a home,
        // not creating one.
        assertEquals(HomeRepository.SaveOutcome.UPDATED,
                repository.saveWithinLimit(player, "a", home(player, "a", "world", 9, 70, 9), 2));
        HomeData reloaded = repository.find(player, "a");
        assertNotNull(reloaded);
        assertEquals(9.0, reloaded.x());
        assertEquals(2, repository.countByPlayer(player));
    }

    @Test
    void negativeLimitMeansUnlimited() throws SQLException {
        UUID player = UUID.randomUUID();
        for (int i = 0; i < 5; i++) {
            String name = "home" + i;
            assertEquals(HomeRepository.SaveOutcome.CREATED,
                    repository.saveWithinLimit(player, name, home(player, name, "world", i, 64, 0), -1));
        }
        assertEquals(5, repository.countByPlayer(player));
    }

    @Test
    void limitIsPerPlayer() throws SQLException {
        UUID first = UUID.randomUUID();
        UUID second = UUID.randomUUID();
        repository.saveWithinLimit(first, "a", home(first, "a", "world", 0, 64, 0), 1);
        assertEquals(HomeRepository.SaveOutcome.CREATED,
                repository.saveWithinLimit(second, "a", home(second, "a", "world", 0, 64, 0), 1));
    }

    private static HomeData home(UUID player, String name, String world, double x, double y, double z) {
        return new HomeData(player, name, world, x, y, z, 90.0f, 12.0f);
    }

    private static List<String> names(List<HomeData> homes) {
        return homes.stream().map(HomeData::name).toList();
    }

    private long timestamp(UUID player, String name, String column) throws SQLException {
        return databaseManager.withConnection(connection -> {
            try (PreparedStatement statement = connection.prepareStatement(
                    "SELECT " + column + " FROM easytp_homes WHERE player_uuid = ? AND home_name = ?")) {
                statement.setString(1, player.toString());
                statement.setString(2, name);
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
