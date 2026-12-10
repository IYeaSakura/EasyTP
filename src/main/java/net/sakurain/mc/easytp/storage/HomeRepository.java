package net.sakurain.mc.easytp.storage;

import org.bukkit.Location;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * Repository for player home CRUD operations backed by SQLite.
 *
 * <p>Every method exists in two forms: one that borrows the shared connection through
 * {@link DatabaseManager}, and one that runs on a connection the caller already holds. The second
 * form is what makes compound operations atomic — {@code /sethome} has to count, test and insert,
 * and those three statements must not be interleaved with another player's write.</p>
 *
 * <p>None of these methods touch Bukkit state. They are meant to be called from the database
 * thread; building a {@link Location} from the returned data is the caller's business, on the
 * caller's thread.</p>
 */
public class HomeRepository {

    private static final String SAVE_SQL = """
            INSERT OR REPLACE INTO easytp_homes
            (player_uuid, home_name, world, x, y, z, yaw, pitch, created_at, updated_at)
            VALUES (?, ?, ?, ?, ?, ?, ?, ?, COALESCE((SELECT created_at FROM easytp_homes WHERE player_uuid = ? AND home_name = ?), ?), ?)
            """;

    private final DatabaseManager databaseManager;

    public HomeRepository(@NotNull DatabaseManager databaseManager) {
        this.databaseManager = databaseManager;
    }

    /**
     * What {@link #saveWithinLimit} did.
     */
    public enum SaveOutcome {
        /** The home did not exist and was inserted. */
        CREATED,
        /** The home already existed and its coordinates were replaced. */
        UPDATED,
        /** The player is at the limit and this would have been a new home. */
        LIMIT_REACHED
    }

    /**
     * Save a home while enforcing a per-player limit, as a single transaction.
     *
     * <p>The limit constrains <em>creation</em> only: re-setting a home that already exists must
     * always work, even when the player is at the cap. Existence check, count and insert share one
     * transaction, so two {@code /sethome} calls arriving at the boundary cannot both pass the
     * check and leave the player one home over the limit.</p>
     *
     * @param playerUuid the owning player
     * @param name       the home name
     * @param home       the home to persist
     * @param maxHomes   the per-player cap, or a negative value for no cap
     * @return what happened
     * @throws SQLException if a database error occurs
     */
    @NotNull
    public SaveOutcome saveWithinLimit(@NotNull UUID playerUuid, @NotNull String name,
                                       @NotNull HomeData home, int maxHomes) throws SQLException {
        return databaseManager.inTransaction(connection -> {
            boolean existed = find(connection, playerUuid, name) != null;
            if (!existed && maxHomes >= 0 && countByPlayer(connection, playerUuid) >= maxHomes) {
                return SaveOutcome.LIMIT_REACHED;
            }
            save(connection, home);
            return existed ? SaveOutcome.UPDATED : SaveOutcome.CREATED;
        });
    }

    /**
     * Save or replace a home on the shared connection.
     *
     * @param home the home data to persist
     * @throws SQLException if a database error occurs
     */
    public void save(@NotNull HomeData home) throws SQLException {
        databaseManager.runWithConnection(connection -> save(connection, home));
    }

    /**
     * Save or replace a home on a caller-held connection.
     *
     * <p>Uses {@code INSERT OR REPLACE} but preserves {@code created_at}, so re-setting a home
     * updates it rather than making it look new.</p>
     *
     * @param connection the connection to use
     * @param home       the home data to persist
     * @throws SQLException if a database error occurs
     */
    public void save(@NotNull Connection connection, @NotNull HomeData home) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(SAVE_SQL)) {
            long now = System.currentTimeMillis();
            statement.setString(1, home.playerUuid().toString());
            statement.setString(2, home.name());
            statement.setString(3, home.worldName());
            statement.setDouble(4, home.x());
            statement.setDouble(5, home.y());
            statement.setDouble(6, home.z());
            statement.setFloat(7, home.yaw());
            statement.setFloat(8, home.pitch());
            statement.setString(9, home.playerUuid().toString());
            statement.setString(10, home.name());
            statement.setLong(11, now);
            statement.setLong(12, now);
            statement.executeUpdate();
        }
    }

    /**
     * Delete a home on the shared connection.
     *
     * @param playerUuid the owning player
     * @param name       the home name
     * @return the number of deleted rows
     * @throws SQLException if a database error occurs
     */
    public int delete(@NotNull UUID playerUuid, @NotNull String name) throws SQLException {
        return databaseManager.withConnection(connection -> delete(connection, playerUuid, name));
    }

    /**
     * Delete a home on a caller-held connection.
     *
     * @param connection the connection to use
     * @param playerUuid the owning player
     * @param name       the home name
     * @return the number of deleted rows, so a missing home needs no separate lookup
     * @throws SQLException if a database error occurs
     */
    public int delete(@NotNull Connection connection, @NotNull UUID playerUuid, @NotNull String name) throws SQLException {
        String sql = "DELETE FROM easytp_homes WHERE player_uuid = ? AND home_name = ?";
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setString(1, playerUuid.toString());
            statement.setString(2, name);
            return statement.executeUpdate();
        }
    }

    /**
     * Find a single home on the shared connection.
     *
     * @param playerUuid the owning player
     * @param name       the home name
     * @return the home data, or null if not found
     * @throws SQLException if a database error occurs
     */
    @Nullable
    public HomeData find(@NotNull UUID playerUuid, @NotNull String name) throws SQLException {
        return databaseManager.withConnection(connection -> find(connection, playerUuid, name));
    }

    /**
     * Find a single home on a caller-held connection.
     *
     * @param connection the connection to use
     * @param playerUuid the owning player
     * @param name       the home name
     * @return the home data, or null if not found
     * @throws SQLException if a database error occurs
     */
    @Nullable
    public HomeData find(@NotNull Connection connection, @NotNull UUID playerUuid, @NotNull String name) throws SQLException {
        String sql = "SELECT world, x, y, z, yaw, pitch FROM easytp_homes WHERE player_uuid = ? AND home_name = ?";
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setString(1, playerUuid.toString());
            statement.setString(2, name);
            try (ResultSet result = statement.executeQuery()) {
                if (result.next()) {
                    return new HomeData(
                            playerUuid,
                            name,
                            result.getString("world"),
                            result.getDouble("x"),
                            result.getDouble("y"),
                            result.getDouble("z"),
                            result.getFloat("yaw"),
                            result.getFloat("pitch")
                    );
                }
            }
            return null;
        }
    }

    /**
     * List all homes for a player on the shared connection.
     *
     * @param playerUuid the owning player
     * @return a list of home data, sorted alphabetically
     * @throws SQLException if a database error occurs
     */
    @NotNull
    public List<HomeData> findByPlayer(@NotNull UUID playerUuid) throws SQLException {
        return databaseManager.withConnection(connection -> findByPlayer(connection, playerUuid));
    }

    /**
     * List all homes for a player on a caller-held connection.
     *
     * @param connection the connection to use
     * @param playerUuid the owning player
     * @return a list of home data, sorted alphabetically
     * @throws SQLException if a database error occurs
     */
    @NotNull
    public List<HomeData> findByPlayer(@NotNull Connection connection, @NotNull UUID playerUuid) throws SQLException {
        String sql = "SELECT home_name, world, x, y, z, yaw, pitch FROM easytp_homes WHERE player_uuid = ? ORDER BY home_name COLLATE NOCASE";
        List<HomeData> homes = new ArrayList<>();
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setString(1, playerUuid.toString());
            try (ResultSet result = statement.executeQuery()) {
                while (result.next()) {
                    homes.add(new HomeData(
                            playerUuid,
                            result.getString("home_name"),
                            result.getString("world"),
                            result.getDouble("x"),
                            result.getDouble("y"),
                            result.getDouble("z"),
                            result.getFloat("yaw"),
                            result.getFloat("pitch")
                    ));
                }
            }
        }
        return homes;
    }

    /**
     * Count how many homes a player has on the shared connection.
     *
     * @param playerUuid the owning player
     * @return the number of homes
     * @throws SQLException if a database error occurs
     */
    public int countByPlayer(@NotNull UUID playerUuid) throws SQLException {
        return databaseManager.withConnection(connection -> countByPlayer(connection, playerUuid));
    }

    /**
     * Count how many homes a player has on a caller-held connection.
     *
     * @param connection the connection to use
     * @param playerUuid the owning player
     * @return the number of homes
     * @throws SQLException if a database error occurs
     */
    public int countByPlayer(@NotNull Connection connection, @NotNull UUID playerUuid) throws SQLException {
        String sql = "SELECT COUNT(*) FROM easytp_homes WHERE player_uuid = ?";
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setString(1, playerUuid.toString());
            try (ResultSet result = statement.executeQuery()) {
                return result.next() ? result.getInt(1) : 0;
            }
        }
    }

    /**
     * Rename a home on the shared connection.
     *
     * @param playerUuid the owning player
     * @param oldName    the current name
     * @param newName    the desired name
     * @return the number of updated rows
     * @throws SQLException if a database error occurs
     */
    public int rename(@NotNull UUID playerUuid, @NotNull String oldName, @NotNull String newName) throws SQLException {
        return databaseManager.withConnection(connection -> rename(connection, playerUuid, oldName, newName));
    }

    /**
     * Rename a home on a caller-held connection.
     *
     * @param connection the connection to use
     * @param playerUuid the owning player
     * @param oldName    the current name
     * @param newName    the desired name
     * @return the number of updated rows
     * @throws SQLException if a database error occurs
     */
    public int rename(@NotNull Connection connection, @NotNull UUID playerUuid,
                      @NotNull String oldName, @NotNull String newName) throws SQLException {
        String sql = "UPDATE easytp_homes SET home_name = ?, updated_at = ? WHERE player_uuid = ? AND home_name = ?";
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setString(1, newName);
            statement.setLong(2, System.currentTimeMillis());
            statement.setString(3, playerUuid.toString());
            statement.setString(4, oldName);
            return statement.executeUpdate();
        }
    }

    /**
     * Update a home's location on the shared connection.
     *
     * @param playerUuid the owning player
     * @param name       the home name
     * @param location   the new location
     * @throws SQLException if a database error occurs
     */
    public void updateLocation(@NotNull UUID playerUuid, @NotNull String name, @NotNull Location location) throws SQLException {
        databaseManager.runWithConnection(connection -> updateLocation(connection, playerUuid, name,
                location.getWorld() == null ? null : location.getWorld().getName(),
                location.getX(), location.getY(), location.getZ(), location.getYaw(), location.getPitch()));
    }

    /**
     * Update a home's location on a caller-held connection, from plain coordinates.
     *
     * <p>Taking the values rather than a {@link Location} keeps this callable from the database
     * thread: reading {@code location.getWorld()} there would be a Bukkit access off-thread.</p>
     *
     * @param connection the connection to use
     * @param playerUuid the owning player
     * @param name       the home name
     * @param worldName  the destination world name
     * @param x          the x coordinate
     * @param y          the y coordinate
     * @param z          the z coordinate
     * @param yaw        the yaw
     * @param pitch      the pitch
     * @return the number of updated rows
     * @throws SQLException if a database error occurs
     */
    public int updateLocation(@NotNull Connection connection, @NotNull UUID playerUuid, @NotNull String name,
                              @Nullable String worldName, double x, double y, double z,
                              float yaw, float pitch) throws SQLException {
        if (worldName == null) {
            throw new IllegalArgumentException("Location must have a world");
        }
        String sql = "UPDATE easytp_homes SET world = ?, x = ?, y = ?, z = ?, yaw = ?, pitch = ?, updated_at = ? WHERE player_uuid = ? AND home_name = ?";
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setString(1, worldName);
            statement.setDouble(2, x);
            statement.setDouble(3, y);
            statement.setDouble(4, z);
            statement.setFloat(5, yaw);
            statement.setFloat(6, pitch);
            statement.setLong(7, System.currentTimeMillis());
            statement.setString(8, playerUuid.toString());
            statement.setString(9, name);
            return statement.executeUpdate();
        }
    }
}
