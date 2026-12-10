package net.sakurain.mc.easytp.util;

import org.jetbrains.annotations.NotNull;

/**
 * Rules for the names a player may give to a stored location.
 *
 * <p>Home names and main city names share the same constraints, so the rule lives in one place
 * instead of being copied into two managers that would eventually disagree about what a valid
 * name is.</p>
 */
public final class NameValidator {

    /** The longest name that still fits in a chat message without wrapping awkwardly. */
    public static final int MAX_LENGTH = 16;

    private NameValidator() {
        // utility class
    }

    /**
     * Whether a name may be used for a home or a main city.
     *
     * <p>Blank names, names longer than {@link #MAX_LENGTH} characters and names containing a dot,
     * a slash or whitespace are rejected. The last group matters because these names end up in
     * commands, file paths and tab-completion lists, where a space or a slash would be ambiguous.</p>
     *
     * @param name the name to check
     * @return {@code true} when the name is acceptable
     */
    public static boolean isValidLocationName(@NotNull String name) {
        if (name.isBlank() || name.length() > MAX_LENGTH) {
            return false;
        }
        return name.chars().noneMatch(c -> c == '.' || c == '/' || Character.isWhitespace(c));
    }

    /**
     * Turn a name that EasyTP does not accept into one it does.
     *
     * <p>Used when importing homes from another plugin: those names were written under different
     * rules, and a folder home such as {@code base/room} would become {@code base_room} rather than
     * being dropped. The result is never blank and never longer than {@link #MAX_LENGTH}.</p>
     *
     * @param name the name to clean up
     * @return a name that passes {@link #isValidLocationName(String)}
     */
    @NotNull
    public static String sanitizeLocationName(@NotNull String name) {
        StringBuilder builder = new StringBuilder(name.length());
        for (char c : name.trim().toCharArray()) {
            if (c == '.' || c == '/' || Character.isWhitespace(c)) {
                builder.append('_');
            } else {
                builder.append(c);
            }
        }
        String cleaned = builder.toString();
        if (cleaned.isBlank()) {
            return "home";
        }
        if (cleaned.length() > MAX_LENGTH) {
            cleaned = cleaned.substring(0, MAX_LENGTH);
        }
        return cleaned;
    }
}
