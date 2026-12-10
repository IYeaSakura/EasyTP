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
}
