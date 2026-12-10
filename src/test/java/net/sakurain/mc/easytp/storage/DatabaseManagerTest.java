package net.sakurain.mc.easytp.storage;

import net.sakurain.mc.easytp.util.ConsoleLog;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Locale;
import java.util.UUID;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Tests for the connection, schema and transaction contract of {@link DatabaseManager}.
 *
 * <p>These run against a real SQLite file in a temporary directory, not a stub: WAL is a property
 * of the engine and of the filesystem, so an in-memory substitute would prove nothing.</p>
 */
class DatabaseManagerTest {

    private static final Logger LOGGER = Logger.getLogger("EasyTPTest");

    private File databaseFile;
    private DatabaseManager databaseManager;

    @BeforeEach
    void setUp(@TempDir Path directory) {
        // The storage layer reports through ConsoleLog now; without this the lines would render as
        // their template keys and every missing-key guard would fire.
        ConsoleLog.load(DatabaseManagerTest.class.getClassLoader(), LOGGER, "en");
        databaseFile = directory.resolve("data.db").toFile();
        databaseManager = new DatabaseManager(databaseFile, LOGGER);
        databaseManager.initialize();
    }

    @AfterEach
    void tearDown() {
        databaseManager.close();
    }

    @Test
    void createsHomeTableAndPlayerIndex() throws SQLException {
        assertTrue(schemaObjectExists("table", "easytp_homes"));
        assertTrue(schemaObjectExists("index", "idx_homes_player"));
    }

    @Test
    void opensInWalJournalMode() throws SQLException {
        String journalMode = databaseManager.withConnection(connection -> {
            try (Statement statement = connection.createStatement();
                 ResultSet rows = statement.executeQuery("PRAGMA journal_mode")) {
                return rows.next() ? rows.getString(1) : "";
            }
        });
        assertEquals("wal", journalMode.toLowerCase(Locale.ROOT),
                "without WAL a read still queues behind the RTP writer's commit");
    }

    @Test
    void transactionCommitsOnSuccess() throws SQLException {
        UUID player = UUID.randomUUID();
        databaseManager.inTransaction(connection -> {
            insertHome(connection, player, "home");
            return null;
        });
        assertEquals(1, countHomes(player));
    }

    @Test
    void transactionRollsBackWhenTheBodyThrowsSqlException() {
        UUID player = UUID.randomUUID();
        assertThrows(SQLException.class, () -> databaseManager.inTransaction(connection -> {
            insertHome(connection, player, "home");
            throw new SQLException("simulated failure");
        }));
        assertEquals(0, countHomesUnchecked(player));
    }

    @Test
    void transactionRollsBackWhenTheBodyThrowsRuntimeException() {
        UUID player = UUID.randomUUID();
        assertThrows(IllegalStateException.class, () -> databaseManager.inTransaction(connection -> {
            insertHome(connection, player, "home");
            throw new IllegalStateException("simulated failure");
        }));
        assertEquals(0, countHomesUnchecked(player));
    }

    @Test
    void autoCommitIsRestoredAfterATransaction() throws SQLException {
        databaseManager.inTransaction(connection -> null);
        assertTrue(databaseManager.withConnection(Connection::getAutoCommit),
                "a transaction must not leave the shared connection in manual-commit mode");
    }

    @Test
    void reopeningAnExistingFileKeepsTheDataAndRunsTheIntegrityCheck() throws SQLException {
        UUID player = UUID.randomUUID();
        insertHome(player, "home");
        databaseManager.close();

        DatabaseManager reopened = new DatabaseManager(databaseFile, LOGGER);
        try {
            // A second initialize() sees an existing, non-empty file and therefore integrity-checks it.
            reopened.initialize();
            int homes = reopened.withConnection(connection -> {
                try (PreparedStatement statement = connection.prepareStatement(
                        "SELECT COUNT(*) FROM easytp_homes WHERE player_uuid = ?")) {
                    statement.setString(1, player.toString());
                    try (ResultSet rows = statement.executeQuery()) {
                        return rows.next() ? rows.getInt(1) : -1;
                    }
                }
            });
            assertEquals(1, homes);
        } finally {
            reopened.close();
        }
    }

    private boolean schemaObjectExists(String type, String name) throws SQLException {
        return databaseManager.withConnection(connection -> {
            try (PreparedStatement statement = connection.prepareStatement(
                    "SELECT name FROM sqlite_master WHERE type = ? AND name = ?")) {
                statement.setString(1, type);
                statement.setString(2, name);
                try (ResultSet rows = statement.executeQuery()) {
                    return rows.next();
                }
            }
        });
    }

    private void insertHome(UUID player, String name) throws SQLException {
        databaseManager.runWithConnection(connection -> insertHome(connection, player, name));
    }

    private static void insertHome(Connection connection, UUID player, String name) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                "INSERT INTO easytp_homes"
                        + " (player_uuid, home_name, world, x, y, z, yaw, pitch, created_at, updated_at)"
                        + " VALUES (?, ?, 'world', 0, 64, 0, 0, 0, 1, 1)")) {
            statement.setString(1, player.toString());
            statement.setString(2, name);
            statement.executeUpdate();
        }
    }

    private int countHomes(UUID player) throws SQLException {
        return countHomes(databaseManager, player);
    }

    private static int countHomes(DatabaseManager manager, UUID player) throws SQLException {
        return manager.withConnection(connection -> {
            try (PreparedStatement statement = connection.prepareStatement(
                    "SELECT COUNT(*) FROM easytp_homes WHERE player_uuid = ?")) {
                statement.setString(1, player.toString());
                try (ResultSet rows = statement.executeQuery()) {
                    return rows.next() ? rows.getInt(1) : -1;
                }
            }
        });
    }

    private int countHomesUnchecked(UUID player) {
        try {
            return countHomes(player);
        } catch (SQLException e) {
            throw new AssertionError("could not count homes", e);
        }
    }
}
