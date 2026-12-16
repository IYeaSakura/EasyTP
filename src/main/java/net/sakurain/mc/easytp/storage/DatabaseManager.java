package net.sakurain.mc.easytp.storage;

import net.sakurain.mc.easytp.EasyTPPlugin;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.configuration.file.YamlConfiguration;
import net.sakurain.mc.easytp.util.ConsoleLog;
import org.jetbrains.annotations.NotNull;

import java.io.File;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.UUID;
import java.util.concurrent.locks.ReentrantLock;
import java.util.logging.Logger;

/**
 * Manages the SQLite database connection, schema, and migration from legacy homes.yml.
 *
 * <p>The plugin keeps a single long-lived JDBC connection. Callers must never close it;
 * every statement goes through {@link #withConnection(SqlAction)},
 * {@link #runWithConnection(SqlCommand)} or {@link #inTransaction(SqlAction)}, which serialise
 * access with a reentrant lock. This keeps the database worker, the RTP storage writer thread and
 * the few remaining direct callers from interleaving statements on the same connection.</p>
 *
 * <p>The connection is opened in WAL mode with {@code synchronous=NORMAL} and a 5 second
 * {@code busy_timeout}. WAL is what lets a read finish while a write is in progress, so a
 * {@code /home} does not have to wait for the RTP writer to commit. {@code integrity_check} runs
 * once at boot when the file already exists; a failure is logged loudly but is not fatal.</p>
 */
public class DatabaseManager {

    /**
     * A statement body that produces a value while holding the shared connection lock.
     */
    @FunctionalInterface
    public interface SqlAction<T> {
        T run(@NotNull Connection connection) throws SQLException;
    }

    /**
     * A statement body that produces no value while holding the shared connection lock.
     */
    @FunctionalInterface
    public interface SqlCommand {
        void run(@NotNull Connection connection) throws SQLException;
    }

    private final File databaseFile;
    private final File dataFolder;
    private final Logger logger;
    private final ReentrantLock lock = new ReentrantLock();
    private Connection connection;

    /**
     * Production constructor: resolves {@code database.file} against the plugin data folder.
     *
     * @param plugin the plugin instance
     */
    public DatabaseManager(@NotNull EasyTPPlugin plugin) {
        this(new File(plugin.getDataFolder(), plugin.getConfig().getString("database.file", "data.db")),
                plugin.getLogger());
    }

    /**
     * Constructor without any Bukkit dependency, so the storage layer can be exercised by plain unit
     * tests. The legacy {@code homes.yml} is looked for next to the database file.
     *
     * @param databaseFile the SQLite file
     * @param logger       where to report problems
     */
    public DatabaseManager(@NotNull File databaseFile, @NotNull Logger logger) {
        this.databaseFile = databaseFile.getAbsoluteFile();
        this.dataFolder = this.databaseFile.getParentFile();
        this.logger = logger;
    }

    /**
     * Initialize the database connection, create tables, and migrate legacy data if needed.
     */
    public void initialize() {
        lock.lock();
        try {
            Class.forName("org.sqlite.JDBC");
            // Check the file before the first write: a corrupt database is worth one loud log line
            // at boot rather than a mystery SQLException on a player's /home an hour later.
            boolean existing = databaseFile.isFile() && databaseFile.length() > 0;
            this.connection = openConnection();
            if (existing) {
                verifyIntegrity();
            }
            createTables();
            migrateLegacyHomes();
        } catch (ClassNotFoundException e) {
            logger.severe(ConsoleLog.format("storage.db-driver-missing", e.getMessage()));
        } catch (SQLException e) {
            logger.severe(ConsoleLog.format("storage.db-open-failed", e.getMessage()));
        } finally {
            lock.unlock();
        }
    }

    /**
     * Run a statement body against the shared connection while holding its lock.
     *
     * <p>The lock is reentrant, so nested calls from the same thread are safe.</p>
     *
     * @param action the statement body
     * @param <T>    the produced value type
     * @return the value produced by the action
     * @throws SQLException if a database error occurs
     */
    public <T> T withConnection(@NotNull SqlAction<T> action) throws SQLException {
        lock.lock();
        try {
            return action.run(ensureConnection());
        } finally {
            lock.unlock();
        }
    }

    /**
     * Run a statement body against the shared connection while holding its lock.
     *
     * @param command the statement body
     * @throws SQLException if a database error occurs
     */
    public void runWithConnection(@NotNull SqlCommand command) throws SQLException {
        lock.lock();
        try {
            command.run(ensureConnection());
        } finally {
            lock.unlock();
        }
    }

    /**
     * Run several statements as one transaction on the shared connection.
     *
     * <p>Home writes are compound by nature — deciding whether a home may be created needs a count
     * and an existence check before the insert. Splitting those into separate autocommits let a
     * second request slip between them, so the whole read-decide-write sequence runs inside one
     * transaction instead.</p>
     *
     * @param action the statement body
     * @param <T>    the produced value type
     * @return the value produced by the action
     * @throws SQLException if a database error occurs; the transaction is rolled back
     */
    public <T> T inTransaction(@NotNull SqlAction<T> action) throws SQLException {
        lock.lock();
        try {
            Connection connection = ensureConnection();
            boolean previousAutoCommit = connection.getAutoCommit();
            connection.setAutoCommit(false);
            try {
                T result = action.run(connection);
                connection.commit();
                return result;
            } catch (SQLException | RuntimeException e) {
                connection.rollback();
                throw e;
            } finally {
                connection.setAutoCommit(previousAutoCommit);
            }
        } finally {
            lock.unlock();
        }
    }

    /**
     * Return the plugin logger, for collaborators that persist data on background threads.
     *
     * @return the plugin logger
     */
    @NotNull
    public Logger getLogger() {
        return logger;
    }

    /**
     * Close the database connection.
     */
    public void close() {
        lock.lock();
        try {
            if (connection != null) {
                try {
                    connection.close();
                } catch (SQLException e) {
                    logger.warning(ConsoleLog.format("storage.db-close-failed", e.getMessage()));
                } finally {
                    connection = null;
                }
            }
        } finally {
            lock.unlock();
        }
    }

    /**
     * Return an open shared connection. Must be called while holding {@link #lock}.
     */
    @NotNull
    private Connection ensureConnection() throws SQLException {
        if (connection == null || connection.isClosed()) {
            connection = openConnection();
        }
        return connection;
    }

    @NotNull
    private Connection openConnection() throws SQLException {
        Connection opened = DriverManager.getConnection("jdbc:sqlite:" + databaseFile.getAbsolutePath());
        try (Statement statement = opened.createStatement()) {
            // WAL is the whole point of this method. In the default rollback journal a writer takes
            // an exclusive lock for the duration of its commit, so every home read queues behind the
            // RTP writer's flush. With WAL a read sees a consistent snapshot and never waits.
            String journalMode = readPragma(statement, "PRAGMA journal_mode=WAL");
            if (!"wal".equalsIgnoreCase(journalMode)) {
                // WAL needs a local filesystem; a network share can refuse it. Say so instead of
                // silently keeping the behaviour this change was meant to remove.
                logger.warning(ConsoleLog.format("storage.wal-refused", journalMode));
            }
            // NORMAL is the documented pairing for WAL: no fsync per commit, but the database file
            // cannot be corrupted by a crash — at worst the last few transactions are lost, which for
            // home coordinates means at worst one /sethome has to be repeated.
            statement.execute("PRAGMA synchronous=NORMAL");
            // Fail with a bounded wait instead of an immediate SQLITE_BUSY when something outside
            // this JVM (a backup script, a read-only shell) is holding the write lock.
            statement.execute("PRAGMA busy_timeout=5000");
            statement.execute("PRAGMA foreign_keys=ON");
        }
        return opened;
    }

    /**
     * Run a PRAGMA and return its first column, or an empty string when it returns no rows.
     */
    @NotNull
    private static String readPragma(@NotNull Statement statement, @NotNull String sql) throws SQLException {
        try (java.sql.ResultSet rows = statement.executeQuery(sql)) {
            return rows.next() ? String.valueOf(rows.getString(1)) : "";
        }
    }

    /**
     * Run {@code PRAGMA integrity_check} once at boot and log the verdict.
     *
     * <p>It is deliberately not fatal: refusing to start would replace a partial outage with a total
     * one, and SQLite is usually still readable. The operator gets a severe line naming the file and
     * the damage report instead.</p>
     */
    private void verifyIntegrity() {
        try {
            String result = withConnection(connection -> {
                try (Statement statement = connection.createStatement();
                     java.sql.ResultSet rows = statement.executeQuery("PRAGMA integrity_check")) {
                    return rows.next() ? rows.getString(1) : "";
                }
            });
            if ("ok".equalsIgnoreCase(result)) {
                logger.info(ConsoleLog.format("storage.integrity-ok", databaseFile.getName()));
            } else {
                logger.severe(ConsoleLog.format("storage.integrity-failed", databaseFile.getName(), result));
            }
        } catch (SQLException e) {
            logger.warning(ConsoleLog.format("storage.integrity-error", e.getMessage()));
        }
    }

    private void createTables() throws SQLException {
        runWithConnection(connection -> {
            try (Statement statement = connection.createStatement()) {
                statement.execute("""
                        CREATE TABLE IF NOT EXISTS easytp_homes (
                            id INTEGER PRIMARY KEY AUTOINCREMENT,
                            player_uuid TEXT NOT NULL,
                            home_name TEXT NOT NULL,
                            world TEXT NOT NULL,
                            x REAL NOT NULL,
                            y REAL NOT NULL,
                            z REAL NOT NULL,
                            yaw REAL NOT NULL,
                            pitch REAL NOT NULL,
                            created_at INTEGER NOT NULL,
                            updated_at INTEGER NOT NULL,
                            UNIQUE(player_uuid, home_name)
                        )
                        """);
                statement.execute("CREATE INDEX IF NOT EXISTS idx_homes_player ON easytp_homes(player_uuid)");

                // The main cities are shared by the whole server rather than owned by a player, so
                // they get their own table keyed by name. COLLATE NOCASE makes "Main" and "main"
                // the same row instead of two main cities that differ only in spelling.
                statement.execute("""
                        CREATE TABLE IF NOT EXISTS easytp_hubs (
                            id INTEGER PRIMARY KEY AUTOINCREMENT,
                            hub_name TEXT NOT NULL COLLATE NOCASE UNIQUE,
                            world TEXT NOT NULL,
                            x REAL NOT NULL,
                            y REAL NOT NULL,
                            z REAL NOT NULL,
                            yaw REAL NOT NULL,
                            pitch REAL NOT NULL,
                            created_at INTEGER NOT NULL,
                            updated_at INTEGER NOT NULL
                        )
                        """);

                // Purchased home slots. Only the purchases are stored; the effective limit is
                // base + purchased, capped by configuration, so changing the base in config.yml
                // takes effect for everyone instead of freezing today's numbers in the table.
                statement.execute("""
                        CREATE TABLE IF NOT EXISTS easytp_home_slots (
                            player_uuid TEXT PRIMARY KEY,
                            purchased INTEGER NOT NULL DEFAULT 0,
                            updated_at INTEGER NOT NULL
                        )
                        """);

                // World landmarks. The name is unique server-wide (COLLATE NOCASE) because
                // /swarp <name> resolves without asking whose landmark is meant.
                statement.execute("""
                        CREATE TABLE IF NOT EXISTS easytp_landmarks (
                            id INTEGER PRIMARY KEY AUTOINCREMENT,
                            owner_uuid TEXT NOT NULL,
                            owner_name TEXT,
                            name TEXT NOT NULL COLLATE NOCASE UNIQUE,
                            world TEXT NOT NULL,
                            x REAL NOT NULL,
                            y REAL NOT NULL,
                            z REAL NOT NULL,
                            yaw REAL NOT NULL DEFAULT 0,
                            pitch REAL NOT NULL DEFAULT 0,
                            icon TEXT,
                            lore1 TEXT,
                            lore2 TEXT,
                            lore3 TEXT,
                            price REAL NOT NULL DEFAULT 0,
                            heat REAL NOT NULL DEFAULT 0,
                            created_at INTEGER NOT NULL,
                            updated_at INTEGER NOT NULL
                        )
                        """);
                statement.execute("CREATE INDEX IF NOT EXISTS idx_landmarks_owner ON easytp_landmarks(owner_uuid)");
                statement.execute("CREATE INDEX IF NOT EXISTS idx_landmarks_heat ON easytp_landmarks(heat DESC)");

                // Per-player daily heat budget. Keyed by player and day, so a player may spend the
                // 100 points on one landmark or spread them over several.
                statement.execute("""
                        CREATE TABLE IF NOT EXISTS easytp_landmark_heat (
                            player_uuid TEXT NOT NULL,
                            day TEXT NOT NULL,
                            contributed INTEGER NOT NULL DEFAULT 0,
                            PRIMARY KEY (player_uuid, day)
                        )
                        """);

                // 地标黑名单：每个地标独立维护，由地标所有者设置禁止使用该地标的玩家。
                // player_key 优先存 UUID 字符串；无法解析时退回 "name:<小写玩家名>"。
                // 旧版本是全局黑名单（无 landmark_id 列），列不一致时直接丢弃旧表重建。
                boolean legacyBlacklist = false;
                try (java.sql.ResultSet columns = statement.executeQuery(
                        "PRAGMA table_info(easytp_landmark_blacklist)")) {
                    boolean hasRows = false;
                    boolean hasLandmarkId = false;
                    while (columns.next()) {
                        hasRows = true;
                        if ("landmark_id".equalsIgnoreCase(columns.getString("name"))) {
                            hasLandmarkId = true;
                        }
                    }
                    legacyBlacklist = hasRows && !hasLandmarkId;
                }
                if (legacyBlacklist) {
                    statement.execute("DROP TABLE easytp_landmark_blacklist");
                }
                statement.execute("""
                        CREATE TABLE IF NOT EXISTS easytp_landmark_blacklist (
                            landmark_id INTEGER NOT NULL,
                            player_key TEXT NOT NULL,
                            display_name TEXT NOT NULL,
                            created_at INTEGER NOT NULL,
                            PRIMARY KEY (landmark_id, player_key),
                            FOREIGN KEY (landmark_id) REFERENCES easytp_landmarks(id) ON DELETE CASCADE
                        )
                        """);

                // Small key/value store: currently only the last day the heat decay was applied.
                statement.execute("""
                        CREATE TABLE IF NOT EXISTS easytp_meta (
                            meta_key TEXT PRIMARY KEY,
                            meta_value TEXT NOT NULL
                        )
                        """);
            }
        });
    }

    private void migrateLegacyHomes() {
        File legacyFile = new File(dataFolder, "homes.yml");
        if (!legacyFile.exists()) {
            return;
        }

        FileConfiguration legacy = YamlConfiguration.loadConfiguration(legacyFile);
        if (legacy.getKeys(false).isEmpty()) {
            return;
        }

        HomeRepository repository = new HomeRepository(this);
        long now = System.currentTimeMillis();
        int count = 0;

        for (String uuidString : legacy.getKeys(false)) {
            UUID uuid;
            try {
                uuid = UUID.fromString(uuidString);
            } catch (IllegalArgumentException e) {
                logger.warning(ConsoleLog.format("storage.legacy-invalid-uuid", uuidString));
                continue;
            }

            ConfigurationSection playerSection = legacy.getConfigurationSection(uuidString);
            if (playerSection == null) {
                continue;
            }

            for (String homeName : playerSection.getKeys(false)) {
                ConfigurationSection homeSection = playerSection.getConfigurationSection(homeName);
                if (homeSection == null) {
                    continue;
                }

                String world = homeSection.getString("world");
                double x = homeSection.getDouble("x");
                double y = homeSection.getDouble("y");
                double z = homeSection.getDouble("z");
                float yaw = (float) homeSection.getDouble("yaw");
                float pitch = (float) homeSection.getDouble("pitch");

                if (world == null) {
                    continue;
                }

                HomeData data = new HomeData(uuid, homeName, world, x, y, z, yaw, pitch);
                try {
                    repository.save(data);
                    count++;
                } catch (SQLException e) {
                    logger.warning(ConsoleLog.format("storage.legacy-migrate-failed", homeName, uuid, e.getMessage()));
                }
            }
        }

        logger.info(ConsoleLog.format("storage.legacy-migrated", count));

        File migratedFile = new File(dataFolder, "homes.yml.migrated");
        if (migratedFile.exists()) {
            migratedFile.delete();
        }
        if (!legacyFile.renameTo(migratedFile)) {
            logger.warning(ConsoleLog.format("storage.legacy-rename-failed"));
            legacyFile.delete();
        }
    }
}
