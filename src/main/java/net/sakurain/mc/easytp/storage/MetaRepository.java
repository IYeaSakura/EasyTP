package net.sakurain.mc.easytp.storage;

import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;

/**
 * A tiny key/value table for state that must survive a restart but does not deserve a schema of its
 * own — currently just the last day the landmark heat was decayed.
 *
 * <p>Keeping it in the database rather than in a file matters: the decay marker and the heat it
 * applies to must move together, and a restart between the two would either skip a day or apply one
 * twice.</p>
 */
public class MetaRepository {

    private final DatabaseManager databaseManager;

    public MetaRepository(@NotNull DatabaseManager databaseManager) {
        this.databaseManager = databaseManager;
    }

    /**
     * Read a value.
     *
     * @param key the key
     * @return the value, or {@code null} when unset
     * @throws SQLException if a database error occurs
     */
    @Nullable
    public String get(@NotNull String key) throws SQLException {
        String sql = "SELECT meta_value FROM easytp_meta WHERE meta_key = ?";
        return databaseManager.withConnection(connection -> {
            try (PreparedStatement statement = connection.prepareStatement(sql)) {
                statement.setString(1, key);
                try (ResultSet result = statement.executeQuery()) {
                    return result.next() ? result.getString(1) : null;
                }
            }
        });
    }

    /**
     * Write a value.
     *
     * @param key   the key
     * @param value the value
     * @throws SQLException if a database error occurs
     */
    public void set(@NotNull String key, @NotNull String value) throws SQLException {
        String sql = """
                INSERT INTO easytp_meta (meta_key, meta_value) VALUES (?, ?)
                ON CONFLICT(meta_key) DO UPDATE SET meta_value = ?
                """;
        databaseManager.runWithConnection(connection -> {
            try (PreparedStatement statement = connection.prepareStatement(sql)) {
                statement.setString(1, key);
                statement.setString(2, value);
                statement.setString(3, value);
                statement.executeUpdate();
            }
        });
    }
}
