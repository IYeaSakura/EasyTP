package net.sakurain.mc.easytp;

import org.junit.jupiter.api.Test;
import org.yaml.snakeyaml.Yaml;

import java.io.IOException;
import java.io.Reader;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Guards the permission declarations of {@code plugin.yml}.
 *
 * <p>Two things can go wrong here, and neither of them shows up while the plugin runs:</p>
 * <ul>
 *   <li>The command-level permission of {@code /easytp} disappears. The command then works for
 *       every player — the one thing an administrator does not want for a data import.</li>
 *   <li>A fine-grained permission stops listing the gate as its child. The administrator who may
 *       only reload the configuration then cannot run {@code /easytp} at all, because Bukkit turns
 *       them away before the sub-command is ever looked at.</li>
 * </ul>
 *
 * <p>The test pins down a subtlety that is easy to break by renaming a node: the gate must not be
 * a dotted prefix of the fine-grained permissions. Permission plugins treat {@code easytp.admin} as
 * the parent of {@code easytp.admin.migrate} and hand the child out together with the parent, so a
 * gate named after the umbrella would quietly give the whole administrator set to whoever was
 * granted a single sub-command.</p>
 *
 * <p>The file is read the way the server reads it: as a raw YAML map. A permission name contains
 * dots, and a reader that resolves dots as a path would split {@code easytp.admin.reload} into a
 * section tree instead of a node name.</p>
 */
class PermissionDeclarationsTest {

    private static final Path PLUGIN_YML = Path.of("src/main/resources/plugin.yml");
    private static final Path SOURCES = Path.of("src/main/java");

    /** The administrative command. */
    private static final String COMMAND = "easytp";

    /** The command-level gate: without it the command is invisible and unusable. */
    private static final String GATE = "easytp.admin.access";

    /** The full administrator set. */
    private static final String ADMIN = "easytp.admin";

    /** Permission for re-reading the configuration. */
    private static final String RELOAD = "easytp.admin.reload";

    /** Permission for importing the homes of another plugin. */
    private static final String MIGRATE = "easytp.admin.migrate";

    /** Permission nodes written as string literals in the sources. */
    private static final Pattern PERMISSION_LITERAL = Pattern.compile("\"(easytp\\.[a-z0-9.\\-]+)\"");

    @Test
    void theAdminCommandIsGated() {
        assertEquals(GATE, command("permission"),
                "/" + COMMAND + " must carry a command-level permission, otherwise every player can run it");
    }

    @Test
    void theGateIsNotOpenToEverybody() {
        assertEquals("op", node(GATE).get("default"),
                "the gate must not be open to every player");
    }

    @Test
    void theFineGrainedPermissionsUnlockTheCommand() {
        assertTrue(hasChild(RELOAD, GATE),
                RELOAD + " must list " + GATE + " as a child, or it cannot pass the command gate");
        assertTrue(hasChild(MIGRATE, GATE),
                MIGRATE + " must list " + GATE + " as a child, or it cannot pass the command gate");
    }

    @Test
    void theAdministratorSetUnlocksEverySubCommand() {
        assertTrue(hasChild(ADMIN, GATE), ADMIN + " must list " + GATE + " as a child");
        assertTrue(hasChild(ADMIN, RELOAD), ADMIN + " must list " + RELOAD + " as a child");
        assertTrue(hasChild(ADMIN, MIGRATE), ADMIN + " must list " + MIGRATE + " as a child");
    }

    @Test
    void theGateIsNotAParentOfTheFineGrainedPermissions() {
        for (String node : List.of(RELOAD, MIGRATE)) {
            assertFalse(node.startsWith(GATE + "."),
                    GATE + " must not be a prefix of " + node + ": permission plugins hand out the "
                            + "children of a node together with it, which would erase the split");
            assertFalse(node.equals(GATE), node + " must not be the gate itself");
        }
    }

    @Test
    void everyPermissionUsedInTheSourcesIsDeclared() {
        Set<String> declared = declaredPermissions();

        Set<String> missing = new LinkedHashSet<>(usedPermissions());
        missing.removeAll(declared);

        assertEquals(Set.of(), missing, "permission nodes used in the code but absent from plugin.yml");
    }

    /**
     * The plugin description, read the way the server reads it: as a raw YAML map.
     */
    private static Map<?, ?> raw() {
        try (Reader reader = Files.newBufferedReader(PLUGIN_YML, StandardCharsets.UTF_8)) {
            return new Yaml().loadAs(reader, Map.class);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /**
     * A property of the command declaration.
     */
    private static Object command(String key) {
        Object commands = raw().get("commands");
        assertTrue(commands instanceof Map, "the plugin declares no commands");
        Object command = ((Map<?, ?>) commands).get(COMMAND);
        assertTrue(command instanceof Map, "the plugin declares no " + COMMAND + " command");
        return ((Map<?, ?>) command).get(key);
    }

    /**
     * The declaration of a single permission node.
     */
    private static Map<?, ?> node(String permission) {
        Object permissions = raw().get("permissions");
        assertTrue(permissions instanceof Map, "the plugin declares no permissions");
        Object node = ((Map<?, ?>) permissions).get(permission);
        assertTrue(node instanceof Map, permission + " is not declared in plugin.yml");
        return (Map<?, ?>) node;
    }

    /**
     * Whether a permission node lists another one as a child.
     *
     * @param parent the node that may list the child
     * @param child  the child to look for
     * @return true when the child is granted together with the parent
     */
    private static boolean hasChild(String parent, String child) {
        Object children = node(parent).get("children");
        if (!(children instanceof Map<?, ?> map)) {
            return false;
        }
        return Boolean.TRUE.equals(map.get(child));
    }

    /**
     * The names of all declared permission nodes.
     */
    private static Set<String> declaredPermissions() {
        Object permissions = raw().get("permissions");
        assertTrue(permissions instanceof Map, "the plugin declares no permissions");
        return ((Map<?, ?>) permissions).keySet().stream()
                .map(String::valueOf)
                .collect(Collectors.toCollection(LinkedHashSet::new));
    }

    /**
     * Every permission node the sources ask for.
     */
    private static Set<String> usedPermissions() {
        Set<String> permissions = new LinkedHashSet<>();
        try (Stream<Path> files = Files.walk(SOURCES)) {
            files.filter(path -> path.toString().endsWith(".java")).forEach(path -> {
                Matcher matcher = PERMISSION_LITERAL.matcher(readFile(path));
                while (matcher.find()) {
                    permissions.add(matcher.group(1));
                }
            });
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return permissions;
    }

    private static String readFile(Path path) {
        try {
            return Files.readString(path, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
