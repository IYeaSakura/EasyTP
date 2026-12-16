package net.sakurain.mc.easytp.gui;

import net.kyori.adventure.text.Component;
import net.sakurain.mc.easytp.EasyTPPlugin;
import net.sakurain.mc.easytp.util.MessageUtil;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.jetbrains.annotations.NotNull;

import java.util.List;

/**
 * The in-GUI explanation of the landmark menu.
 *
 * <p>This exists because the click rules were only ever written down as command help: a player who
 * opened the list had no way to learn that right-click edits and shift-right-click deletes without
 * leaving the inventory. Each card here describes one click, so the list GUI can stay uncluttered
 * instead of printing five hint lines on every entry.</p>
 */
public class LandmarkHelpGui {

    public static final int GUI_SIZE = 27;

    private final EasyTPPlugin plugin;

    public LandmarkHelpGui(@NotNull EasyTPPlugin plugin) {
        this.plugin = plugin;
    }

    /**
     * Open the help screen.
     *
     * @param player the player
     */
    public void open(@NotNull Player player) {
        Component title = MessageUtil.parseNoPrefix("swarp-gui-help-title");
        Inventory inventory = Bukkit.createInventory(null, GUI_SIZE, title);

        inventory.setItem(10, card(Material.COMPASS, "swarp-gui-help-teleport"));
        inventory.setItem(11, card(Material.WRITABLE_BOOK, "swarp-gui-help-edit"));
        inventory.setItem(12, card(Material.TNT, "swarp-gui-help-delete"));
        inventory.setItem(14, card(Material.EMERALD, "swarp-gui-help-create"));
        inventory.setItem(15, card(Material.GOLD_INGOT, "swarp-gui-help-money"));
        inventory.setItem(16, card(Material.BLAZE_POWDER, "swarp-gui-help-heat"));

        inventory.setItem(22, LandmarkIcon.createControl(plugin, Material.OAK_DOOR,
                MessageUtil.parseNoPrefix("swarp-gui-help-back"),
                List.of(), LandmarkIcon.GUI_TYPE_HELP, "help_back", ""));

        player.openInventory(inventory);
        LandmarkGuiListener.markOpen(player.getUniqueId());
    }

    /**
     * One explanation card: the name is the label, the lore carries the sentence.
     */
    @NotNull
    private ItemStack card(@NotNull Material material, @NotNull String key) {
        return LandmarkIcon.createControl(plugin, material,
                MessageUtil.parseNoPrefix(key),
                List.of(MessageUtil.parseNoPrefix(key + "-lore"),
                        MessageUtil.parseNoPrefix("swarp-gui-help-hint")),
                LandmarkIcon.GUI_TYPE_HELP, "help", "");
    }
}
