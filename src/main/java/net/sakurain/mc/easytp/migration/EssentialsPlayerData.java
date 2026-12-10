package net.sakurain.mc.easytp.migration;

import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.UUID;

/**
 * The contents of one EssentialsX player file.
 *
 * <p>Both identity fields are optional because EssentialsX did not always provide both: the file is
 * named after the UUID from 2.20 on, and older versions named it after the player instead. The
 * importer resolves whichever of the two it can.</p>
 *
 * @param uuid  the player UUID, if the file name or the file itself revealed it
 * @param name  the player name, if the file revealed it
 * @param homes the homes stored for this player
 */
public record EssentialsPlayerData(
        @Nullable UUID uuid,
        @Nullable String name,
        @NotNull List<EssentialsHome> homes
) {
}
