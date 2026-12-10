package net.sakurain.mc.easytp.migration;

import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * A snapshot of the worlds that are currently loaded, used to turn the world references stored by
 * EssentialsX into the world names EasyTP stores.
 *
 * <p>The snapshot is taken on the server thread and then handed to the importer, which runs on the
 * database thread. That keeps the world registry — global state on Folia — out of the importer.</p>
 */
public final class WorldIndex {

    private final Map<String, String> byName;
    private final Map<UUID, String> byUuid;

    private WorldIndex(@NotNull Map<String, String> byName, @NotNull Map<UUID, String> byUuid) {
        this.byName = byName;
        this.byUuid = byUuid;
    }

    /**
     * Build an index from the loaded worlds.
     *
     * @param byUuid the world UUID to world name mapping
     * @return the index
     */
    @NotNull
    public static WorldIndex of(@NotNull Map<UUID, String> byUuid) {
        Map<String, String> names = new HashMap<>();
        for (String name : byUuid.values()) {
            if (name != null) {
                names.put(name.toLowerCase(Locale.ROOT), name);
            }
        }
        return new WorldIndex(names, Map.copyOf(byUuid));
    }

    /**
     * Build an index from the loaded worlds and their names.
     *
     * @param byUuid the world UUID to world name mapping
     * @param names  the names of the loaded worlds
     * @return the index
     */
    @NotNull
    public static WorldIndex of(@NotNull Map<UUID, String> byUuid, @NotNull List<String> names) {
        Map<String, String> byName = new HashMap<>();
        for (String name : names) {
            if (name != null && !name.isBlank()) {
                byName.put(name.toLowerCase(Locale.ROOT), name);
            }
        }
        for (String name : byUuid.values()) {
            if (name != null) {
                byName.put(name.toLowerCase(Locale.ROOT), name);
            }
        }
        return new WorldIndex(byName, Map.copyOf(byUuid));
    }

    /**
     * Resolve a list of world references into the name of a loaded world.
     *
     * <p>The references are tried in order, so a file that carries both the world UUID and the
     * world name resolves even when only one of the two is still known to the server — a world that
     * was renamed after the home was set, for example.</p>
     *
     * @param refs the references found in the file
     * @return the name of the loaded world, or empty when none of the references matches
     */
    @NotNull
    public Optional<String> resolve(@NotNull List<String> refs) {
        for (String ref : refs) {
            String candidate = ref.trim();
            if (candidate.isEmpty()) {
                continue;
            }

            UUID uuid = tryParseUuid(candidate);
            if (uuid != null) {
                String name = byUuid.get(uuid);
                if (name != null) {
                    return Optional.of(name);
                }
                continue;
            }

            String name = byName.get(candidate.toLowerCase(Locale.ROOT));
            if (name != null) {
                return Optional.of(name);
            }
        }
        return Optional.empty();
    }

    /**
     * Whether a world with the given name is loaded.
     *
     * @param name the world name
     * @return true if the world is loaded
     */
    public boolean contains(@Nullable String name) {
        return name != null && byName.containsKey(name.toLowerCase(Locale.ROOT));
    }

    @Nullable
    private static UUID tryParseUuid(@NotNull String value) {
        try {
            return UUID.fromString(value);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }
}
