package net.sakurain.mc.easytp.storage;

import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;

/**
 * Storage for per-landmark blacklists.
 *
 * <p>Each landmark keeps its own list, managed by the landmark's owner. An entry is keyed by the
 * player's UUID string when it can be resolved, and by {@code name:<lower-case name>} otherwise so
 * an owner can blacklist a name that is not online at the moment. Both forms are checked when a
 * player tries to use that landmark.</p>
 */
public class LandmarkBlacklistRepository {

    /** One blacklist entry for a landmark. */
    public record Entry(long landmarkId, @NotNull String key, @NotNull String displayName, long createdAt) {
    }

    private final DatabaseManager databaseManager;

    public LandmarkBlacklistRepository(@NotNull DatabaseManager databaseManager) {
        this.databaseManager = databaseManager;
    }

    /**
     * Every entry of one landmark, oldest first.
     */
    @NotNull
    public List<Entry> findByLandmark(long landmarkId) throws SQLException {
        String sql = "SELECT landmark_id, player_key, display_name, created_at FROM easytp_landmark_blacklist "
                + "WHERE landmark_id = ? ORDER BY created_at ASC, player_key ASC";
        return databaseManager.withConnection(connection -> {
            List<Entry> entries = new ArrayList<>();
            try (PreparedStatement statement = connection.prepareStatement(sql)) {
                statement.setLong(1, landmarkId);
                try (ResultSet result = statement.executeQuery()) {
                    while (result.next()) {
                        entries.add(new Entry(
                                result.getLong("landmark_id"),
                                result.getString("player_key"),
                                result.getString("display_name"),
                                result.getLong("created_at")));
                    }
                }
            }
            return entries;
        });
    }

    /**
     * Every blacklist entry across all landmarks, oldest first. Used to rebuild the in-memory cache.
     */
    @NotNull
    public List<Entry> findAll() throws SQLException {
        String sql = "SELECT landmark_id, player_key, display_name, created_at FROM easytp_landmark_blacklist "
                + "ORDER BY created_at ASC, player_key ASC";
        return databaseManager.withConnection(connection -> {
            List<Entry> entries = new ArrayList<>();
            try (PreparedStatement statement = connection.prepareStatement(sql);
                 ResultSet result = statement.executeQuery()) {
                while (result.next()) {
                    entries.add(new Entry(
                            result.getLong("landmark_id"),
                            result.getString("player_key"),
                            result.getString("display_name"),
                            result.getLong("created_at")));
                }
            }
            return entries;
        });
    }

    /**
     * Add an entry to a landmark's blacklist.
     *
     * @return {@code true} when inserted, {@code false} when the key already exists for that landmark
     */
    public boolean insert(long landmarkId, @NotNull String key, @NotNull String displayName) throws SQLException {
        String sql = "INSERT OR IGNORE INTO easytp_landmark_blacklist "
                + "(landmark_id, player_key, display_name, created_at) VALUES (?, ?, ?, ?)";
        return databaseManager.withConnection(connection -> {
            try (PreparedStatement statement = connection.prepareStatement(sql)) {
                statement.setLong(1, landmarkId);
                statement.setString(2, key);
                statement.setString(3, displayName);
                statement.setLong(4, System.currentTimeMillis());
                return statement.executeUpdate() > 0;
            }
        });
    }

    /**
     * Remove one entry from a landmark's blacklist.
     *
     * @return {@code true} when a row was deleted
     */
    public boolean delete(long landmarkId, @NotNull String key) throws SQLException {
        String sql = "DELETE FROM easytp_landmark_blacklist WHERE landmark_id = ? AND player_key = ?";
        return databaseManager.withConnection(connection -> {
            try (PreparedStatement statement = connection.prepareStatement(sql)) {
                statement.setLong(1, landmarkId);
                statement.setString(2, key);
                return statement.executeUpdate() > 0;
            }
        });
    }

    /**
     * Clear one landmark's blacklist.
     *
     * @return the number of deleted rows
     */
    public int clear(long landmarkId) throws SQLException {
        String sql = "DELETE FROM easytp_landmark_blacklist WHERE landmark_id = ?";
        return databaseManager.withConnection(connection -> {
            try (PreparedStatement statement = connection.prepareStatement(sql)) {
                statement.setLong(1, landmarkId);
                return statement.executeUpdate();
            }
        });
    }

    /**
     * Remove every blacklist entry belonging to a deleted landmark. The foreign key cascade also
     * covers this, but deleting explicitly keeps the table clean even if a database was opened
     * without foreign key enforcement.
     *
     * @return the number of deleted rows
     */
    public int deleteByLandmark(long landmarkId) throws SQLException {
        return clear(landmarkId);
    }
}
