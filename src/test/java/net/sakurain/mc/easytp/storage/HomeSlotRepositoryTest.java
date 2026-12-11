package net.sakurain.mc.easytp.storage;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.nio.file.Path;
import java.sql.SQLException;
import java.util.UUID;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Tests for the home-slot purchase counter.
 *
 * <p>The property that matters is the cap: a player must never end up with more purchased slots than
 * the ladder allows, no matter how many purchases arrive at once. {@code addWithinCap} answers how
 * many it actually granted so the caller can refund the rest, which is why it is tested rather than
 * a plain increment.</p>
 */
class HomeSlotRepositoryTest {

    private static final Logger LOGGER = Logger.getLogger("EasyTPTest");

    private DatabaseManager databaseManager;
    private HomeSlotRepository repository;

    @BeforeEach
    void setUp(@TempDir Path directory) {
        File databaseFile = directory.resolve("data.db").toFile();
        databaseManager = new DatabaseManager(databaseFile, LOGGER);
        databaseManager.initialize();
        repository = new HomeSlotRepository(databaseManager);
    }

    @AfterEach
    void tearDown() {
        databaseManager.close();
    }

    @Test
    void unknownPlayerHasNothing() throws SQLException {
        assertEquals(0, repository.purchased(UUID.randomUUID()));
    }

    @Test
    void purchasesAccumulate() throws SQLException {
        UUID player = UUID.randomUUID();

        assertEquals(1, repository.addWithinCap(player, 1, 10));
        assertEquals(3, repository.addWithinCap(player, 3, 10));
        assertEquals(4, repository.purchased(player));
    }

    @Test
    void capIsEnforcedAndTheGrantIsReported() throws SQLException {
        UUID player = UUID.randomUUID();

        assertEquals(2, repository.addWithinCap(player, 2, 3));
        // Only one slot is left, so the caller learns it got 1 and can refund the other one.
        assertEquals(1, repository.addWithinCap(player, 2, 3));
        assertEquals(0, repository.addWithinCap(player, 1, 3));
        assertEquals(3, repository.purchased(player));
    }

    @Test
    void resetDropsEverything() throws SQLException {
        UUID player = UUID.randomUUID();
        repository.addWithinCap(player, 4, 10);

        assertEquals(1, repository.reset(player));
        assertEquals(0, repository.purchased(player));
    }
}
