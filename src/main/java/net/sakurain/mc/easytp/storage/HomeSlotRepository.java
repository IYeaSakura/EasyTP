package net.sakurain.mc.easytp.storage;

import org.jetbrains.annotations.NotNull;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.UUID;

/**
 * Storage for purchased home slots.
 *
 * <p>Only the <em>purchases</em> are stored, never the resulting limit: the limit is
 * {@code base + purchased}, capped by configuration. Storing the limit instead would freeze the
 * numbers the moment an operator changes the base, and would make "we lowered the cap" leave players
 * above it with no way to reconcile.</p>
 */
public class HomeSlotRepository {

    private final DatabaseManager databaseManager;

    public HomeSlotRepository(@NotNull DatabaseManager databaseManager) {
        this.databaseManager = databaseManager;
    }

    /**
     * How many slots a player has bought.
     *
     * @param playerUuid the player
     * @return the purchased count, {@code 0} when the player never bought one
     * @throws SQLException if a database error occurs
     */
    public int purchased(@NotNull UUID playerUuid) throws SQLException {
        return databaseManager.withConnection(connection -> purchased(connection, playerUuid));
    }

    /**
     * How many slots a player has bought, on a caller-held connection.
     *
     * @param connection the connection to use
     * @param playerUuid the player
     * @return the purchased count
     * @throws SQLException if a database error occurs
     */
    public int purchased(@NotNull Connection connection, @NotNull UUID playerUuid) throws SQLException {
        String sql = "SELECT purchased FROM easytp_home_slots WHERE player_uuid = ?";
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setString(1, playerUuid.toString());
            try (ResultSet result = statement.executeQuery()) {
                return result.next() ? result.getInt(1) : 0;
            }
        }
    }

    /**
     * Add purchases while refusing to pass {@code cap}.
     *
     * <p>The read and the write share one transaction, and the whole plugin funnels its writes
     * through a single database thread, so two purchases arriving together cannot both see the same
     * count and end up one slot over the cap.</p>
     *
     * @param playerUuid the player
     * @param count      how many slots to add, must be positive
     * @param cap        the maximum number of purchases allowed in total
     * @return how many slots were actually added; {@code 0} when the cap is already reached
     * @throws SQLException if a database error occurs
     */
    public int addWithinCap(@NotNull UUID playerUuid, int count, int cap) throws SQLException {
        if (count <= 0) {
            return 0;
        }
        return databaseManager.inTransaction(connection -> {
            int current = purchased(connection, playerUuid);
            int allowed = Math.min(count, cap - current);
            if (allowed <= 0) {
                return 0;
            }
            int next = current + allowed;
            long now = System.currentTimeMillis();
            String sql = """
                    INSERT INTO easytp_home_slots (player_uuid, purchased, updated_at)
                    VALUES (?, ?, ?)
                    ON CONFLICT(player_uuid) DO UPDATE SET purchased = ?, updated_at = ?
                    """;
            try (PreparedStatement statement = connection.prepareStatement(sql)) {
                statement.setString(1, playerUuid.toString());
                statement.setInt(2, next);
                statement.setLong(3, now);
                statement.setInt(4, next);
                statement.setLong(5, now);
                statement.executeUpdate();
            }
            return allowed;
        });
    }

    /**
     * Drop a player's purchases, so the limit falls back to the configured base.
     *
     * @param playerUuid the player
     * @return the number of deleted rows
     * @throws SQLException if a database error occurs
     */
    public int reset(@NotNull UUID playerUuid) throws SQLException {
        String sql = "DELETE FROM easytp_home_slots WHERE player_uuid = ?";
        return databaseManager.withConnection(connection -> {
            try (PreparedStatement statement = connection.prepareStatement(sql)) {
                statement.setString(1, playerUuid.toString());
                return statement.executeUpdate();
            }
        });
    }
}
