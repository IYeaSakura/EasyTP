package net.sakurain.mc.easytp.storage;

import org.jetbrains.annotations.NotNull;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.UUID;

/**
 * The daily heat budget of each player.
 *
 * <p>Heat is earned by teleporting to a landmark, and the budget is per <em>player</em>, not per
 * landmark: a player may spread their 100 points over any number of landmarks, or pour all of them
 * into one. Tracking it here rather than on the landmark is what makes both possible with one
 * counter.</p>
 *
 * <p>The day is a local ISO date string ({@code 2026-12-11}). Storing it as text keeps the reset
 * boundary obvious in a {@code sqlite3} shell and needs no timezone column.</p>
 */
public class LandmarkHeatRepository {

    private final DatabaseManager databaseManager;

    public LandmarkHeatRepository(@NotNull DatabaseManager databaseManager) {
        this.databaseManager = databaseManager;
    }

    /**
     * How much heat a player has already contributed today.
     *
     * @param playerUuid the player
     * @param day        the ISO date
     * @return the contributed amount, {@code 0} when the player contributed nothing
     * @throws SQLException if a database error occurs
     */
    public int contributed(@NotNull UUID playerUuid, @NotNull String day) throws SQLException {
        String sql = "SELECT contributed FROM easytp_landmark_heat WHERE player_uuid = ? AND day = ?";
        return databaseManager.withConnection(connection -> {
            try (PreparedStatement statement = connection.prepareStatement(sql)) {
                statement.setString(1, playerUuid.toString());
                statement.setString(2, day);
                try (ResultSet result = statement.executeQuery()) {
                    return result.next() ? result.getInt(1) : 0;
                }
            }
        });
    }

    /**
     * Add to today's contribution, stopping at the daily cap.
     *
     * <p>Read and write share a transaction, so two teleports that land in the same tick cannot both
     * spend the last of the budget.</p>
     *
     * @param playerUuid the player
     * @param day        the ISO date
     * @param amount     how much the player wants to contribute
     * @param cap        the daily maximum
     * @return how much was actually added; {@code 0} when the budget is spent
     * @throws SQLException if a database error occurs
     */
    public int addWithinBudget(@NotNull UUID playerUuid, @NotNull String day, int amount, int cap)
            throws SQLException {
        if (amount <= 0 || cap <= 0) {
            return 0;
        }
        return databaseManager.inTransaction(connection -> {
            int current = contributed(connection, playerUuid, day);
            int granted = Math.min(amount, cap - current);
            if (granted <= 0) {
                return 0;
            }
            int next = current + granted;
            String sql = """
                    INSERT INTO easytp_landmark_heat (player_uuid, day, contributed)
                    VALUES (?, ?, ?)
                    ON CONFLICT(player_uuid, day) DO UPDATE SET contributed = ?
                    """;
            try (PreparedStatement statement = connection.prepareStatement(sql)) {
                statement.setString(1, playerUuid.toString());
                statement.setString(2, day);
                statement.setInt(3, next);
                statement.setInt(4, next);
                statement.executeUpdate();
            }
            return granted;
        });
    }

    private int contributed(@NotNull Connection connection, @NotNull UUID playerUuid, @NotNull String day)
            throws SQLException {
        String sql = "SELECT contributed FROM easytp_landmark_heat WHERE player_uuid = ? AND day = ?";
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setString(1, playerUuid.toString());
            statement.setString(2, day);
            try (ResultSet result = statement.executeQuery()) {
                return result.next() ? result.getInt(1) : 0;
            }
        }
    }

    /**
     * Delete contribution rows older than a given day.
     *
     * <p>ISO dates sort lexicographically, so a plain string comparison is the right filter.</p>
     *
     * @param keepFrom the oldest day to keep
     * @return the number of deleted rows
     * @throws SQLException if a database error occurs
     */
    public int purgeBefore(@NotNull String keepFrom) throws SQLException {
        String sql = "DELETE FROM easytp_landmark_heat WHERE day < ?";
        return databaseManager.withConnection(connection -> {
            try (PreparedStatement statement = connection.prepareStatement(sql)) {
                statement.setString(1, keepFrom);
                return statement.executeUpdate();
            }
        });
    }
}
