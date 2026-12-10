package net.sakurain.mc.easytp.storage;

import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;

/**
 * Repository for the server-wide main cities ("hubs"), backed by SQLite.
 *
 * <p>A main city is a shared location rather than a player's home, so it gets its own table with a
 * name as the primary identity. The name column is declared {@code COLLATE NOCASE}: SQLite would
 * otherwise treat {@code Main} and {@code main} as two different main cities, which is exactly the
 * kind of surprise an operator hits the first time a player types the name in a different case.</p>
 *
 * <p>Like {@link HomeRepository}, every method exists in two forms: one that borrows the shared
 * connection and one that runs on a connection the caller already holds. None of them touch
 * Bukkit state, so they are safe to call from the database thread.</p>
 */
public class HubRepository {

    private static final String SAVE_SQL = """
            INSERT OR REPLACE INTO easytp_hubs
            (hub_name, world, x, y, z, yaw, pitch, created_at, updated_at)
            VALUES (?, ?, ?, ?, ?, ?, ?, COALESCE((SELECT created_at FROM easytp_hubs WHERE hub_name = ?), ?), ?)
            """;

    private final DatabaseManager databaseManager;

    public HubRepository(@NotNull DatabaseManager databaseManager) {
        this.databaseManager = databaseManager;
    }

    /**
     * Save or replace a main city on the shared connection.
     *
     * @param hub the main city to persist
     * @throws SQLException if a database error occurs
     */
    public void save(@NotNull HubData hub) throws SQLException {
        databaseManager.runWithConnection(connection -> save(connection, hub));
    }

    /**
     * Save or replace a main city on a caller-held connection.
     *
     * <p>Uses {@code INSERT OR REPLACE} but preserves {@code created_at}, so re-setting a main city
     * updates it rather than making it look new — the same rule the home repository follows.</p>
     *
     * @param connection the connection to use
     * @param hub        the main city to persist
     * @throws SQLException if a database error occurs
     */
    public void save(@NotNull Connection connection, @NotNull HubData hub) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(SAVE_SQL)) {
            long now = System.currentTimeMillis();
            statement.setString(1, hub.name());
            statement.setString(2, hub.worldName());
            statement.setDouble(3, hub.x());
            statement.setDouble(4, hub.y());
            statement.setDouble(5, hub.z());
            statement.setFloat(6, hub.yaw());
            statement.setFloat(7, hub.pitch());
            statement.setString(8, hub.name());
            statement.setLong(9, now);
            statement.setLong(10, now);
            statement.executeUpdate();
        }
    }

    /**
     * Find a single main city by name on the shared connection.
     *
     * @param name the main city name; the comparison ignores case
     * @return the main city, or null if not found
     * @throws SQLException if a database error occurs
     */
    @Nullable
    public HubData find(@NotNull String name) throws SQLException {
        return databaseManager.withConnection(connection -> find(connection, name));
    }

    /**
     * Find a single main city by name on a caller-held connection.
     *
     * @param connection the connection to use
     * @param name       the main city name; the comparison ignores case
     * @return the main city, or null if not found
     * @throws SQLException if a database error occurs
     */
    @Nullable
    public HubData find(@NotNull Connection connection, @NotNull String name) throws SQLException {
        String sql = "SELECT hub_name, world, x, y, z, yaw, pitch FROM easytp_hubs WHERE hub_name = ?";
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setString(1, name);
            try (ResultSet result = statement.executeQuery()) {
                if (result.next()) {
                    return read(result);
                }
            }
            return null;
        }
    }

    /**
     * List all main cities on the shared connection.
     *
     * @return the main cities, sorted by name
     * @throws SQLException if a database error occurs
     */
    @NotNull
    public List<HubData> findAll() throws SQLException {
        return databaseManager.withConnection(this::findAll);
    }

    /**
     * List all main cities on a caller-held connection.
     *
     * @param connection the connection to use
     * @return the main cities, sorted by name
     * @throws SQLException if a database error occurs
     */
    @NotNull
    public List<HubData> findAll(@NotNull Connection connection) throws SQLException {
        String sql = "SELECT hub_name, world, x, y, z, yaw, pitch FROM easytp_hubs ORDER BY hub_name COLLATE NOCASE";
        List<HubData> hubs = new ArrayList<>();
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            try (ResultSet result = statement.executeQuery()) {
                while (result.next()) {
                    hubs.add(read(result));
                }
            }
        }
        return hubs;
    }

    /**
     * Delete a main city on the shared connection.
     *
     * @param name the main city name
     * @return the number of deleted rows
     * @throws SQLException if a database error occurs
     */
    public int delete(@NotNull String name) throws SQLException {
        return databaseManager.withConnection(connection -> delete(connection, name));
    }

    /**
     * Delete a main city on a caller-held connection.
     *
     * @param connection the connection to use
     * @param name       the main city name
     * @return the number of deleted rows, so a missing main city needs no separate lookup
     * @throws SQLException if a database error occurs
     */
    public int delete(@NotNull Connection connection, @NotNull String name) throws SQLException {
        String sql = "DELETE FROM easytp_hubs WHERE hub_name = ?";
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setString(1, name);
            return statement.executeUpdate();
        }
    }

    /**
     * Count the main cities on the shared connection.
     *
     * @return the number of main cities
     * @throws SQLException if a database error occurs
     */
    public int count() throws SQLException {
        return databaseManager.withConnection(connection -> {
            try (PreparedStatement statement = connection.prepareStatement("SELECT COUNT(*) FROM easytp_hubs");
                 ResultSet result = statement.executeQuery()) {
                return result.next() ? result.getInt(1) : 0;
            }
        });
    }

    /**
     * Read one row into a {@link HubData}.
     *
     * @param result the result set, positioned on a row
     * @return the main city
     * @throws SQLException if a database error occurs
     */
    @NotNull
    private static HubData read(@NotNull ResultSet result) throws SQLException {
        return new HubData(
                result.getString("hub_name"),
                result.getString("world"),
                result.getDouble("x"),
                result.getDouble("y"),
                result.getDouble("z"),
                result.getFloat("yaw"),
                result.getFloat("pitch")
        );
    }
}
