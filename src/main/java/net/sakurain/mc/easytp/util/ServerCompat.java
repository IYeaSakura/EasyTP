package net.sakurain.mc.easytp.util;

import org.bukkit.Material;
import org.bukkit.Particle;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Set;

/**
 * Runtime resolution of Bukkit constants whose names changed between Minecraft releases.
 *
 * <p>EasyTP is built once, against the oldest API in its supported range (Paper 1.20.1), and that
 * single JAR must run on 1.20.1 through 1.21.11 and on 26.1.2 through 26.2. Referencing a renamed
 * constant directly would either fail to compile against 1.20.1 or throw
 * {@link NoSuchFieldError} on servers that use the other name, because enum constants are resolved
 * by name when the class is loaded, not by the API version the plugin was compiled against.</p>
 *
 * <p>So the names are resolved here at runtime instead: the modern name is tried first, then the
 * pre-1.20.5 name. Callers get {@code null} only when neither exists, which lets them degrade
 * gracefully instead of failing the whole plugin.</p>
 *
 * <p>The renames covered here are the ones this plugin actually touches:</p>
 * <ul>
 *   <li>{@code Material.GRASS} → {@code Material.SHORT_GRASS} (1.20.3)</li>
 *   <li>{@code Particle.ENCHANTMENT_TABLE} → {@code Particle.ENCHANT} (1.20.5)</li>
 *   <li>{@code Particle.SMOKE_NORMAL} → {@code Particle.SMOKE} (1.20.5)</li>
 *   <li>{@code Particle.FIREWORKS_SPARK} → {@code Particle.FIREWORK} (1.20.5)</li>
 *   <li>{@code Particle.VILLAGER_HAPPY} → {@code Particle.HAPPY_VILLAGER} (1.20.5)</li>
 * </ul>
 */
public final class ServerCompat {

    private ServerCompat() {
        // utility class
    }

    /**
     * Resolve a material by name, accepting the modern constant name first and legacy aliases
     * second.
     *
     * @param name the material name as written in the configuration, in any case
     * @return the material, or {@code null} when no version of this server knows the name
     */
    @Nullable
    @SuppressWarnings("deprecation")
    public static Material material(@NotNull String name) {
        String trimmed = name.trim();
        try {
            return Material.valueOf(trimmed.toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ignored) {
            // Not a constant on this server; try the legacy alias table below.
        }
        try {
            // Paper keeps the pre-flattening aliases (GRASS, ...) and maps the names that were
            // renamed later, so this also resolves "GRASS" on a server where the constant is now
            // SHORT_GRASS.
            return Material.matchMaterial(trimmed);
        } catch (RuntimeException ignored) {
            return null;
        }
    }

    /**
     * Resolve the first particle name this server knows.
     *
     * @param candidates the modern name followed by its historical aliases
     * @return the particle, or {@code null} when no candidate exists on this server
     */
    @Nullable
    public static Particle particle(@NotNull String... candidates) {
        for (String candidate : candidates) {
            try {
                return Particle.valueOf(candidate.trim().toUpperCase(Locale.ROOT));
            } catch (IllegalArgumentException ignored) {
                // Try the next alias.
            }
        }
        return null;
    }

    /**
     * Resolve a group of material names, silently skipping the ones this server does not know.
     *
     * <p>Used for sets whose members were renamed over time: supplying both the modern and the
     * historical name yields the right set on every supported version.</p>
     *
     * @param names the material names, in any case
     * @return the materials that exist on this server
     */
    @NotNull
    public static Set<Material> materials(@NotNull String... names) {
        Set<Material> resolved = new LinkedHashSet<>();
        for (String name : names) {
            Material material = material(name);
            if (material != null) {
                resolved.add(material);
            }
        }
        return Set.copyOf(resolved);
    }
}
