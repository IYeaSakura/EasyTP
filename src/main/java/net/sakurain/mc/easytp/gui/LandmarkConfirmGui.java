package net.sakurain.mc.easytp.gui;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import net.sakurain.mc.easytp.EasyTPPlugin;
import net.sakurain.mc.easytp.util.MessageUtil;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.inventory.Inventory;
import org.jetbrains.annotations.NotNull;

import java.util.List;

/**
 * A yes/no gate in front of the one irreversible action in the landmark menu.
 *
 * <p>Deleting a landmark was a shift-right-click on the list entry. That is easy to hit by accident
 * while paging through a chest, and it cannot be undone — the row, its heat and any fee it collected
 * are gone. Routing it through a confirmation screen costs one click and removes the class of
 * "I meant to teleport" losses entirely.</p>
 *
 * <p>The decision carries the landmark name in the item's persistent data, so the handler never has
 * to rely on a per-player map that could go stale when the player walks away mid-confirmation.</p>
 */
public class LandmarkConfirmGui {

    public static final int GUI_SIZE = 27;

    private final EasyTPPlugin plugin;

    public LandmarkConfirmGui(@NotNull EasyTPPlugin plugin) {
        this.plugin = plugin;
    }

    /**
     * Ask whether the landmark should really be deleted.
     *
     * @param player the owner, or an administrator
     * @param name   the landmark name
     */
    public void openDelete(@NotNull Player player, @NotNull String name) {
        Component title = MessageUtil.parseNoPrefix("swarp-gui-confirm-title",
                Placeholder.unparsed("name", name));
        Inventory inventory = Bukkit.createInventory(null, GUI_SIZE, title);

        inventory.setItem(13, LandmarkIcon.createControl(plugin, Material.PAPER,
                MessageUtil.parseNoPrefix("swarp-gui-confirm-target",
                        Placeholder.unparsed("name", name)),
                List.of(MessageUtil.parseNoPrefix("swarp-gui-confirm-delete-hint")),
                LandmarkIcon.GUI_TYPE_CONFIRM, "noop", name));

        inventory.setItem(11, LandmarkIcon.createControl(plugin, Material.RED_CONCRETE,
                MessageUtil.parseNoPrefix("swarp-gui-confirm-delete"),
                List.of(MessageUtil.parseNoPrefix("swarp-gui-confirm-delete-hint")),
                LandmarkIcon.GUI_TYPE_CONFIRM, "confirm_delete", name));

        inventory.setItem(15, LandmarkIcon.createControl(plugin, Material.OAK_DOOR,
                MessageUtil.parseNoPrefix("swarp-gui-confirm-cancel"),
                List.of(), LandmarkIcon.GUI_TYPE_CONFIRM, "confirm_cancel", name));

        player.openInventory(inventory);
        LandmarkGuiListener.markOpen(player.getUniqueId());
    }
}
