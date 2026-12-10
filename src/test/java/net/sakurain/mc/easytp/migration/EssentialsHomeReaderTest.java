package net.sakurain.mc.easytp.migration;

import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Tests for reading the two layouts EssentialsX has used.
 *
 * <p>From 2.20 on the player file is named after the UUID and the world is stored as its UUID
 * plus its name; before that the file was named after the player and the world was stored as its
 * name. An import that only understands one of them silently loses half of the homes, so both are
 * pinned here.</p>
 */
class EssentialsHomeReaderTest {

    private static final String WORLD_UUID = "069a79f4-44e9-4726-a5be-fca90e38aaf5";

    @Test
    void readsTheModernLayoutWithAWorldUuidAndAName() throws Exception {
        String yaml = """
                last-account-name: Notch
                homes:
                  default:
                    world: 069a79f4-44e9-4726-a5be-fca90e38aaf5
                    world-name: world
                    x: 12.5
                    y: 64.0
                    z: -30.25
                    yaw: 90.0
                    pitch: 12.5
                """;

        EssentialsPlayerData data = new EssentialsHomeReader()
                .parse(WORLD_UUID + ".yml", config(yaml));

        assertEquals(UUID.fromString(WORLD_UUID), data.uuid());
        assertEquals("Notch", data.name());
        assertEquals(1, data.homes().size());

        EssentialsHome home = data.homes().get(0);
        assertEquals("default", home.name());
        assertEquals(List.of(WORLD_UUID, "world"), home.worldRefs());
        assertEquals(12.5, home.x());
        assertEquals(64.0, home.y());
        assertEquals(-30.25, home.z());
        assertEquals(90.0f, home.yaw());
        assertEquals(12.5f, home.pitch());
    }

    @Test
    void readsTheLegacyLayoutThatIsNamedAfterThePlayer() throws Exception {
        String yaml = """
                homes:
                  base:
                    world: world
                    x: 1.0
                    y: 2.0
                    z: 3.0
                    yaw: 0.0
                    pitch: 0.0
                """;

        EssentialsPlayerData data = new EssentialsHomeReader().parse("Notch.yml", config(yaml));

        assertNull(data.uuid(), "a file named after the player carries no UUID");
        assertEquals("Notch", data.name());
        assertEquals(1, data.homes().size());
        assertEquals(List.of("world"), data.homes().get(0).worldRefs());
    }

    @Test
    void prefersTheUuidInsideTheFileOverTheOneInTheFileName() throws Exception {
        String yaml = """
                uuid: 11111111-2222-3333-4444-555555555555
                homes: {}
                """;

        EssentialsPlayerData data = new EssentialsHomeReader()
                .parse("00000000-0000-0000-0000-000000000000.yml", config(yaml));

        assertEquals(UUID.fromString("11111111-2222-3333-4444-555555555555"), data.uuid());
    }

    @Test
    void readsEveryHomeOfAPlayer() throws Exception {
        String yaml = """
                homes:
                  default:
                    world: world
                    x: 1.0
                    y: 2.0
                    z: 3.0
                  mine:
                    world: nether
                    x: 4.0
                    y: 5.0
                    z: 6.0
                """;

        EssentialsPlayerData data = new EssentialsHomeReader().parse("Notch.yml", config(yaml));

        assertEquals(2, data.homes().size());
        assertEquals("default", data.homes().get(0).name());
        assertEquals("mine", data.homes().get(1).name());
    }

    @Test
    void skipsAHomeWithoutAWorldBecauseItCannotBeTeleportedTo() throws Exception {
        String yaml = """
                homes:
                  broken:
                    x: 1.0
                    y: 2.0
                    z: 3.0
                """;

        EssentialsPlayerData data = new EssentialsHomeReader().parse("Notch.yml", config(yaml));

        assertTrue(data.homes().isEmpty());
    }

    @Test
    void reportsAFileWithoutHomesAsAnEmptyPlayer() throws Exception {
        EssentialsPlayerData data = new EssentialsHomeReader()
                .parse("Notch.yml", config("money: 100.0\n"));

        assertTrue(data.homes().isEmpty());
    }

    @Test
    void readsEveryPlayerFileOfAFolder(@TempDir Path directory) throws Exception {
        Path userData = directory.resolve("userdata");
        Files.createDirectories(userData);
        Files.writeString(userData.resolve(WORLD_UUID + ".yml"), """
                last-account-name: Notch
                homes:
                  default:
                    world: world
                    x: 1.0
                    y: 2.0
                    z: 3.0
                """, StandardCharsets.UTF_8);
        Files.writeString(userData.resolve("Jeb.yml"), """
                homes:
                  tower:
                    world: world
                    x: 4.0
                    y: 5.0
                    z: 6.0
                """, StandardCharsets.UTF_8);
        Files.writeString(userData.resolve("notes.txt"), "not a player file", StandardCharsets.UTF_8);

        EssentialsHomeReader.Scan scan = new EssentialsHomeReader().read(userData);

        assertEquals(2, scan.players().size());
        assertTrue(scan.unreadableFiles().isEmpty());
        assertNotNull(scan.players().stream()
                .filter(player -> "Jeb".equals(player.name()))
                .findFirst()
                .orElse(null));
    }

    @Test
    void reportsAFileThatIsNotValidYamlInsteadOfFailing(@TempDir Path directory) throws Exception {
        Path userData = directory.resolve("userdata");
        Files.createDirectories(userData);
        Files.writeString(userData.resolve("broken.yml"), "homes: [unclosed", StandardCharsets.UTF_8);

        EssentialsHomeReader.Scan scan = new EssentialsHomeReader().read(userData);

        assertTrue(scan.players().isEmpty());
        assertEquals(1, scan.unreadableFiles().size());
    }

    @Test
    void returnsNothingForAFolderThatDoesNotExist(@TempDir Path directory) {
        EssentialsHomeReader.Scan scan = new EssentialsHomeReader()
                .read(directory.resolve("missing"));

        assertTrue(scan.players().isEmpty());
        assertTrue(scan.unreadableFiles().isEmpty());
    }

    private static YamlConfiguration config(String yaml) throws InvalidConfigurationException {
        YamlConfiguration configuration = new YamlConfiguration();
        configuration.loadFromString(yaml);
        return configuration;
    }
}
