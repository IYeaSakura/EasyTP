package net.sakurain.mc.easytp.migration;

import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import java.util.stream.Stream;

/**
 * Reads the home locations out of an EssentialsX data folder.
 *
 * <p>EssentialsX keeps one YAML file per player in {@code plugins/Essentials/userdata}. Since 2.20
 * the file is named after the player's UUID and contains a {@code homes} section; older versions
 * named the file after the player. A home looks the same in both:</p>
 *
 * <pre>
 * homes:
 *   default:
 *     world: world              # the world name up to 2.19, the world UUID from 2.20 on
 *     world-name: world         # only present from 2.20 on
 *     x: 12.5
 *     y: 64.0
 *     z: -30.25
 *     yaw: 90.0
 *     pitch: 0.0
 * </pre>
 *
 * <p>Nothing here touches the server: the reader only reads files and produces plain records, so
 * it can run on the database thread and be tested without a running server.</p>
 */
public final class EssentialsHomeReader {

    /** The folder inside the EssentialsX data folder that holds the player files. */
    public static final String USER_DATA_FOLDER = "userdata";

    /** Keys under which EssentialsX has stored the world of a home, oldest convention first. */
    private static final List<String> WORLD_KEYS = List.of(
            "world", "world-name", "worldName", "world_name", "world-id", "worldId");

    /** Keys under which EssentialsX has stored the player name. */
    private static final List<String> NAME_KEYS = List.of(
            "last-account-name", "lastAccountName", "name", "username");

    /**
     * The result of a scan: the players that could be read, and the files that could not.
     *
     * @param players          the player files that were read
     * @param unreadableFiles  the files that could not be parsed, with the reason
     */
    public record Scan(@NotNull List<EssentialsPlayerData> players, @NotNull List<String> unreadableFiles) {
    }

    /**
     * Read every player file in a {@code userdata} folder.
     *
     * <p>The files are read in name order so that a repeated import produces the same result and
     * the same log lines every time.</p>
     *
     * @param userDataFolder the EssentialsX {@code userdata} folder
     * @return what was found, including the files that failed to parse
     */
    @NotNull
    public Scan read(@NotNull Path userDataFolder) {
        List<EssentialsPlayerData> players = new ArrayList<>();
        List<String> unreadable = new ArrayList<>();

        if (!Files.isDirectory(userDataFolder)) {
            return new Scan(players, unreadable);
        }

        List<Path> files;
        try (Stream<Path> stream = Files.list(userDataFolder)) {
            files = stream
                    .filter(Files::isRegularFile)
                    .filter(path -> path.getFileName().toString().endsWith(".yml"))
                    .sorted(Comparator.comparing(path -> path.getFileName().toString()))
                    .toList();
        } catch (IOException e) {
            unreadable.add(userDataFolder + ": " + e.getMessage());
            return new Scan(players, unreadable);
        }

        for (Path file : files) {
            try {
                players.add(readFile(file));
            } catch (IOException | InvalidConfigurationException e) {
                unreadable.add(file.getFileName() + ": " + e.getMessage());
            }
        }
        return new Scan(players, unreadable);
    }

    /**
     * Read a single player file.
     *
     * @param file the file to read
     * @return the homes it contains
     * @throws IOException            if the file cannot be read
     * @throws InvalidConfigurationException if the file is not valid YAML
     */
    @NotNull
    public EssentialsPlayerData readFile(@NotNull Path file) throws IOException, InvalidConfigurationException {
        // Read the bytes ourselves: EssentialsX writes UTF-8, and the platform default charset is
        // not necessarily UTF-8 on the server that runs the import.
        String text = Files.readString(file, StandardCharsets.UTF_8);
        YamlConfiguration config = new YamlConfiguration();
        config.loadFromString(text);
        return parse(file.getFileName().toString(), config);
    }

    /**
     * Turn a parsed player file into a record.
     *
     * @param fileName the name of the file the configuration came from
     * @param root     the parsed configuration
     * @return the homes the file contains
     */
    @NotNull
    public EssentialsPlayerData parse(@NotNull String fileName, @NotNull ConfigurationSection root) {
        String base = baseName(fileName);

        // From 2.20 on the file is named after the UUID; before that it was named after the player.
        UUID uuid = parseUuid(base);
        String name = uuid == null ? base : null;

        // Some forks and older layouts also write the UUID into the file itself.
        UUID fromFile = parseUuid(root.getString("uuid"));
        if (fromFile != null) {
            uuid = fromFile;
        }

        for (String key : NAME_KEYS) {
            String value = root.getString(key);
            if (value != null && !value.isBlank()) {
                name = value.trim();
                break;
            }
        }

        return new EssentialsPlayerData(uuid, name, parseHomes(root.getConfigurationSection("homes")));
    }

    /**
     * Read the {@code homes} section of a player file.
     *
     * @param homesSection the section, or null when the player has no homes
     * @return the homes it contains
     */
    @NotNull
    private List<EssentialsHome> parseHomes(@Nullable ConfigurationSection homesSection) {
        if (homesSection == null) {
            return List.of();
        }

        List<EssentialsHome> homes = new ArrayList<>();
        for (String homeName : homesSection.getKeys(false)) {
            ConfigurationSection home = homesSection.getConfigurationSection(homeName);
            if (home == null) {
                continue;
            }

            List<String> worldRefs = new ArrayList<>();
            for (String key : WORLD_KEYS) {
                String value = home.getString(key);
                if (value != null && !value.isBlank()) {
                    worldRefs.add(value.trim());
                }
            }
            if (worldRefs.isEmpty()) {
                // Without a world the home cannot be teleported to, so there is nothing to import.
                continue;
            }

            homes.add(new EssentialsHome(
                    homeName,
                    List.copyOf(worldRefs),
                    home.getDouble("x"),
                    home.getDouble("y"),
                    home.getDouble("z"),
                    (float) home.getDouble("yaw"),
                    (float) home.getDouble("pitch")
            ));
        }
        return homes;
    }

    /**
     * The name a player file carries without its extension.
     *
     * @param fileName the file name
     * @return the base name
     */
    @NotNull
    public static String baseName(@NotNull String fileName) {
        return fileName.endsWith(".yml")
                ? fileName.substring(0, fileName.length() - ".yml".length())
                : fileName;
    }

    /**
     * Parse a UUID, returning null instead of throwing when the text is not one.
     *
     * @param value the text to parse
     * @return the UUID, or null
     */
    @Nullable
    private static UUID parseUuid(@Nullable String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return UUID.fromString(value.trim());
        } catch (IllegalArgumentException e) {
            return null;
        }
    }
}
