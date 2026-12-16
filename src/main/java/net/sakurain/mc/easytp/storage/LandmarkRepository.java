package net.sakurain.mc.easytp.storage;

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
 * Storage for world landmarks.
 *
 * <p>Names are unique across the whole server rather than per owner: {@code /swarp <name>} has to
 * resolve without asking whose landmark is meant, and two landmarks sharing a name would make the
 * list GUI ambiguous. The unique index is {@code COLLATE NOCASE}, so "Home" and "home" collide the
 * way a player expects.</p>
 */
public class LandmarkRepository {

    private static final String COLUMNS =
            "id, owner_uuid, owner_name, name, world, x, y, z, yaw, pitch, "
                    + "icon, lore1, lore2, lore3, price, heat, created_at, updated_at";

    private final DatabaseManager databaseManager;

    public LandmarkRepository(@NotNull DatabaseManager databaseManager) {
        this.databaseManager = databaseManager;
    }

    /**
     * Every landmark, hottest first.
     *
     * @return the landmarks, sorted by heat descending then by name
     * @throws SQLException if a database error occurs
     */
    @NotNull
    public List<LandmarkData> findAllByHeat() throws SQLException {
        String sql = "SELECT " + COLUMNS + " FROM easytp_landmarks ORDER BY heat DESC, name COLLATE NOCASE";
        return databaseManager.withConnection(connection -> query(connection, sql, null));
    }

    /**
     * Landmarks owned by one player.
     *
     * @param ownerUuid the owner
     * @return the landmarks
     * @throws SQLException if a database error occurs
     */
    @NotNull
    public List<LandmarkData> findByOwner(@NotNull UUID ownerUuid) throws SQLException {
        String sql = "SELECT " + COLUMNS + " FROM easytp_landmarks WHERE owner_uuid = ? ORDER BY name COLLATE NOCASE";
        return databaseManager.withConnection(connection -> query(connection, sql, ownerUuid));
    }

    /**
     * Find one landmark by name, case-insensitively.
     *
     * @param name the landmark name
     * @return the landmark, or {@code null}
     * @throws SQLException if a database error occurs
     */
    @Nullable
    public LandmarkData findByName(@NotNull String name) throws SQLException {
        return databaseManager.withConnection(connection -> findByName(connection, name));
    }

    /**
     * Find one landmark by name on a caller-held connection.
     *
     * @param connection the connection to use
     * @param name       the landmark name
     * @return the landmark, or {@code null}
     * @throws SQLException if a database error occurs
     */
    @Nullable
    public LandmarkData findByName(@NotNull Connection connection, @NotNull String name) throws SQLException {
        String sql = "SELECT " + COLUMNS + " FROM easytp_landmarks WHERE name = ? COLLATE NOCASE";
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setString(1, name);
            try (ResultSet result = statement.executeQuery()) {
                return result.next() ? map(result) : null;
            }
        }
    }

    /**
     * Count how many landmarks a player owns.
     *
     * @param ownerUuid the owner
     * @return the count
     * @throws SQLException if a database error occurs
     */
    public int countByOwner(@NotNull UUID ownerUuid) throws SQLException {
        String sql = "SELECT COUNT(*) FROM easytp_landmarks WHERE owner_uuid = ?";
        return databaseManager.withConnection(connection -> {
            try (PreparedStatement statement = connection.prepareStatement(sql)) {
                statement.setString(1, ownerUuid.toString());
                try (ResultSet result = statement.executeQuery()) {
                    return result.next() ? result.getInt(1) : 0;
                }
            }
        });
    }

    /**
     * Insert a landmark, enforcing both the per-owner limit and the unique name in one transaction.
     *
     * @param data         the landmark to insert; its {@code id} is ignored
     * @param maxPerPlayer the maximum number of landmarks one player may own
     * @return the new row id, or {@code -1} when the owner is at the limit
     * @throws SQLException if a database error occurs; a duplicate name surfaces as a
     *                      {@link java.sql.SQLIntegrityConstraintViolationException}
     */
    public long insert(@NotNull LandmarkData data, int maxPerPlayer) throws SQLException {
        return databaseManager.inTransaction(connection -> {
            String countSql = "SELECT COUNT(*) FROM easytp_landmarks WHERE owner_uuid = ?";
            try (PreparedStatement statement = connection.prepareStatement(countSql)) {
                statement.setString(1, data.ownerUuid().toString());
                try (ResultSet result = statement.executeQuery()) {
                    if (result.next() && maxPerPlayer > 0 && result.getInt(1) >= maxPerPlayer) {
                        return -1L;
                    }
                }
            }

            String sql = """
                    INSERT INTO easytp_landmarks
                    (owner_uuid, owner_name, name, world, x, y, z, yaw, pitch,
                     icon, lore1, lore2, lore3, price, heat, created_at, updated_at)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                    """;
            try (PreparedStatement statement = connection.prepareStatement(sql, PreparedStatement.RETURN_GENERATED_KEYS)) {
                long now = System.currentTimeMillis();
                statement.setString(1, data.ownerUuid().toString());
                statement.setString(2, data.ownerName());
                statement.setString(3, data.name());
                statement.setString(4, data.worldName());
                statement.setDouble(5, data.x());
                statement.setDouble(6, data.y());
                statement.setDouble(7, data.z());
                statement.setFloat(8, data.yaw());
                statement.setFloat(9, data.pitch());
                statement.setString(10, data.icon());
                statement.setString(11, data.lore1());
                statement.setString(12, data.lore2());
                statement.setString(13, data.lore3());
                statement.setDouble(14, data.price());
                statement.setDouble(15, data.heat());
                statement.setLong(16, now);
                statement.setLong(17, now);
                statement.executeUpdate();
                try (ResultSet keys = statement.getGeneratedKeys()) {
                    return keys.next() ? keys.getLong(1) : -1L;
                }
            }
        });
    }

    /**
     * Delete a landmark by id.
     *
     * @param id the row id
     * @return the number of deleted rows
     * @throws SQLException if a database error occurs
     */
    public int delete(long id) throws SQLException {
        String sql = "DELETE FROM easytp_landmarks WHERE id = ?";
        return databaseManager.withConnection(connection -> {
            try (PreparedStatement statement = connection.prepareStatement(sql)) {
                statement.setLong(1, id);
                return statement.executeUpdate();
            }
        });
    }

    /**
     * 更新地标坐标（仅所有者可在管理器校验后调用）。
     */
    public int updateLocation(long id, @NotNull String worldName, double x, double y, double z,
                              float yaw, float pitch) throws SQLException {
        String sql = "UPDATE easytp_landmarks SET world = ?, x = ?, y = ?, z = ?, yaw = ?, pitch = ?, "
                + "updated_at = ? WHERE id = ?";
        return databaseManager.withConnection(connection -> {
            try (PreparedStatement statement = connection.prepareStatement(sql)) {
                statement.setString(1, worldName);
                statement.setDouble(2, x);
                statement.setDouble(3, y);
                statement.setDouble(4, z);
                statement.setFloat(5, yaw);
                statement.setFloat(6, pitch);
                statement.setLong(7, System.currentTimeMillis());
                statement.setLong(8, id);
                return statement.executeUpdate();
            }
        });
    }

    /**
     * 转让地标，并在同一事务内检查接收方的地标数量上限。
     *
     * @return 1 成功；-1 接收方达到上限；0 地标不存在或已不属于转出方
     */
    public int transfer(long id, @NotNull UUID fromOwner, @NotNull UUID toOwner,
                        @Nullable String toName, int maxPerPlayer) throws SQLException {
        return databaseManager.inTransaction(connection -> {
            try (PreparedStatement check = connection.prepareStatement(
                    "SELECT owner_uuid FROM easytp_landmarks WHERE id = ?")) {
                check.setLong(1, id);
                try (ResultSet result = check.executeQuery()) {
                    if (!result.next() || !fromOwner.toString().equals(result.getString("owner_uuid"))) {
                        return 0;
                    }
                }
            }
            if (maxPerPlayer > 0) {
                try (PreparedStatement count = connection.prepareStatement(
                        "SELECT COUNT(*) FROM easytp_landmarks WHERE owner_uuid = ?")) {
                    count.setString(1, toOwner.toString());
                    try (ResultSet result = count.executeQuery()) {
                        if (result.next() && result.getInt(1) >= maxPerPlayer) {
                            return -1;
                        }
                    }
                }
            }
            String sql = "UPDATE easytp_landmarks SET owner_uuid = ?, owner_name = ?, updated_at = ? "
                    + "WHERE id = ? AND owner_uuid = ?";
            try (PreparedStatement statement = connection.prepareStatement(sql)) {
                statement.setString(1, toOwner.toString());
                statement.setString(2, toName);
                statement.setLong(3, System.currentTimeMillis());
                statement.setLong(4, id);
                statement.setString(5, fromOwner.toString());
                return statement.executeUpdate() > 0 ? 1 : 0;
            }
        });
    }

    /**
     * Set the icon material name.
     *
     * @param id   the row id
     * @param icon the material name, or {@code null} to clear it
     * @return the number of updated rows
     * @throws SQLException if a database error occurs
     */
    public int updateIcon(long id, @Nullable String icon) throws SQLException {
        return update(id, "icon", icon == null ? null : statement -> statement.setString(1, icon));
    }

    /**
     * Set one lore line.
     *
     * @param id   the row id
     * @param line 1, 2 or 3
     * @param text the text, or {@code null} to clear it
     * @return the number of updated rows
     * @throws SQLException if a database error occurs
     */
    public int updateLore(long id, int line, @Nullable String text) throws SQLException {
        String column = switch (line) {
            case 1 -> "lore1";
            case 2 -> "lore2";
            case 3 -> "lore3";
            default -> throw new IllegalArgumentException("lore line must be 1-3, got " + line);
        };
        return update(id, column, statement -> statement.setString(1, text));
    }

    /**
     * Set the per-teleport price.
     *
     * @param id    the row id
     * @param price the price, {@code 0} for free
     * @return the number of updated rows
     * @throws SQLException if a database error occurs
     */
    public int updatePrice(long id, double price) throws SQLException {
        return update(id, "price", statement -> statement.setDouble(1, price));
    }

    /**
     * Add (or subtract) heat, never letting it fall below zero.
     *
     * @param id    the row id
     * @param delta the change
     * @return the number of updated rows
     * @throws SQLException if a database error occurs
     */
    public int addHeat(long id, double delta) throws SQLException {
        String sql = "UPDATE easytp_landmarks SET heat = MAX(0, heat + ?), updated_at = ? WHERE id = ?";
        return databaseManager.withConnection(connection -> {
            try (PreparedStatement statement = connection.prepareStatement(sql)) {
                statement.setDouble(1, delta);
                statement.setLong(2, System.currentTimeMillis());
                statement.setLong(3, id);
                return statement.executeUpdate();
            }
        });
    }

    /**
     * Apply the daily decay to every landmark.
     *
     * <p>One statement rather than a row-by-row loop: the decay runs once a day and must not hold
     * the database worker for a second while the server is busy.</p>
     *
     * @param keepFraction the fraction of heat kept, e.g. {@code 0.95} for a 5% loss
     * @return the number of affected rows
     * @throws SQLException if a database error occurs
     */
    public int decayAll(double keepFraction) throws SQLException {
        String sql = "UPDATE easytp_landmarks SET heat = MAX(0, heat * ?), updated_at = ? WHERE heat > 0";
        return databaseManager.withConnection(connection -> {
            try (PreparedStatement statement = connection.prepareStatement(sql)) {
                statement.setDouble(1, keepFraction);
                statement.setLong(2, System.currentTimeMillis());
                return statement.executeUpdate();
            }
        });
    }

    /**
     * A statement body that binds the value of a single-column update.
     */
    @FunctionalInterface
    private interface Binder {
        void bind(@NotNull PreparedStatement statement) throws SQLException;
    }

    private int update(long id, @NotNull String column, @NotNull Binder binder) throws SQLException {
        String sql = "UPDATE easytp_landmarks SET " + column + " = ?, updated_at = ? WHERE id = ?";
        return databaseManager.withConnection(connection -> {
            try (PreparedStatement statement = connection.prepareStatement(sql)) {
                binder.bind(statement);
                statement.setLong(2, System.currentTimeMillis());
                statement.setLong(3, id);
                return statement.executeUpdate();
            }
        });
    }

    @NotNull
    private List<LandmarkData> query(@NotNull Connection connection, @NotNull String sql,
                                     @Nullable UUID ownerUuid) throws SQLException {
        List<LandmarkData> landmarks = new ArrayList<>();
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            if (ownerUuid != null) {
                statement.setString(1, ownerUuid.toString());
            }
            try (ResultSet result = statement.executeQuery()) {
                while (result.next()) {
                    landmarks.add(map(result));
                }
            }
        }
        return landmarks;
    }

    @NotNull
    private static LandmarkData map(@NotNull ResultSet result) throws SQLException {
        return new LandmarkData(
                result.getLong("id"),
                UUID.fromString(result.getString("owner_uuid")),
                result.getString("owner_name"),
                result.getString("name"),
                result.getString("world"),
                result.getDouble("x"),
                result.getDouble("y"),
                result.getDouble("z"),
                result.getFloat("yaw"),
                result.getFloat("pitch"),
                result.getString("icon"),
                result.getString("lore1"),
                result.getString("lore2"),
                result.getString("lore3"),
                result.getDouble("price"),
                result.getDouble("heat"),
                result.getLong("created_at"),
                result.getLong("updated_at"));
    }
}
