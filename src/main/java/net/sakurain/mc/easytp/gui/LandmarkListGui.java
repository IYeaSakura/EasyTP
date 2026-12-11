package net.sakurain.mc.easytp.gui;

import net.kyori.adventure.text.Component;
import net.sakurain.mc.easytp.EasyTPPlugin;
import net.sakurain.mc.easytp.storage.LandmarkData;
import net.sakurain.mc.easytp.util.MessageUtil;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.jetbrains.annotations.NotNull;

import java.util.List;

/**
 * The double-chest landmark browser, hottest first.
 *
 * <p>Ordering is the feature: heat is the only thing that moves a landmark up the list, and heat can
 * only be earned by other players travelling there. A landmark nobody visits sinks to the bottom on
 * its own.</p>
 */
public class LandmarkListGui {

    public static final int GUI_SIZE = 54;
    public static final int ENTRIES_PER_PAGE = 45;

    private final EasyTPPlugin plugin;

    public LandmarkListGui(@NotNull EasyTPPlugin plugin) {
        this.plugin = plugin;
    }

    /**
     * Open the list at a page.
     *
     * @param player    the viewer
     * @param landmarks every landmark, already sorted by heat
     * @param page      zero-based page index
     */
    public void open(@NotNull Player player, @NotNull List<LandmarkData> landmarks, int page) {
        Component title = MessageUtil.parseNoPrefix("swarp-gui-title");
        Inventory inventory = Bukkit.createInventory(null, GUI_SIZE, title);

        int totalPages = Math.max(1, (landmarks.size() + ENTRIES_PER_PAGE - 1) / ENTRIES_PER_PAGE);
        int safePage = Math.min(Math.max(0, page), totalPages - 1);

        int start = safePage * ENTRIES_PER_PAGE;
        int end = Math.min(landmarks.size(), start + ENTRIES_PER_PAGE);
        for (int i = start; i < end; i++) {
            inventory.setItem(i - start, LandmarkIcon.createEntry(plugin, landmarks.get(i), player));
        }

        inventory.setItem(GUI_SIZE - 9, navButton(Material.ARROW, "home-gui-prev-page", "prev_page", safePage > 0));
        inventory.setItem(GUI_SIZE - 5, navButton(Material.BARRIER, "home-gui-close", "close", true));
        inventory.setItem(GUI_SIZE - 1, navButton(Material.ARROW, "home-gui-next-page", "next_page",
                safePage < totalPages - 1));

        player.openInventory(inventory);
        LandmarkGuiListener.setPage(player.getUniqueId(), safePage);
    }

    @NotNull
    private ItemStack navButton(@NotNull Material material, @NotNull String nameKey,
                                @NotNull String actionId, boolean enabled) {
        Component name = enabled
                ? MessageUtil.parseNoPrefix(nameKey)
                : MessageUtil.parseRaw("<gray>" + MessageUtil.getRaw(nameKey));
        // Nav buttons carry no landmark name: the click handler treats an empty name as "page action".
        return LandmarkIcon.createControl(plugin,
                enabled ? material : Material.GRAY_STAINED_GLASS_PANE,
                name, List.of(), LandmarkIcon.GUI_TYPE_LIST, actionId, "");
    }
}
