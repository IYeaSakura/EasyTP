package net.sakurain.mc.easytp.migration;

import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * A snapshot of the player names the server knows, used to give a UUID to the EssentialsX files
 * that were named after a player instead of after their UUID.
 *
 * <p>Only EssentialsX up to 2.19 wrote those files; from 2.20 on the file name is the UUID and no
 * lookup is needed. The index is built from the server's own player records rather than from a
 * network call, so the import never blocks on Mojang's API.</p>
 */
public final class NameIndex {

    private final Map<String, UUID> byName;

    private NameIndex(@NotNull Map<String, UUID> byName) {
        this.byName = byName;
    }

    /**
     * Build an index from the known players.
     *
     * @param byName the player name to UUID mapping
     * @return the index
     */
    @NotNull
    public static NameIndex of(@NotNull Map<String, UUID> byName) {
        Map<String, UUID> index = new HashMap<>();
        for (Map.Entry<String, UUID> entry : byName.entrySet()) {
            if (entry.getKey() != null && entry.getValue() != null) {
                index.put(entry.getKey().toLowerCase(Locale.ROOT), entry.getValue());
            }
        }
        return new NameIndex(Map.copyOf(index));
    }

    /**
     * Look up the UUID of a player name.
     *
     * @param name the player name
     * @return the UUID, or empty when the name is unknown
     */
    @NotNull
    public Optional<UUID> lookup(@Nullable String name) {
        if (name == null || name.isBlank()) {
            return Optional.empty();
        }
        return Optional.ofNullable(byName.get(name.trim().toLowerCase(Locale.ROOT)));
    }

    /**
     * Whether a player name is known.
     *
     * @param name the player name
     * @return true if the name is known
     */
    public boolean contains(@Nullable String name) {
        return lookup(name).isPresent();
    }
}
