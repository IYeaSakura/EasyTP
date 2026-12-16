package net.sakurain.mc.easytp.gui;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import net.sakurain.mc.easytp.EasyTPPlugin;
import net.sakurain.mc.easytp.storage.LandmarkData;
import net.sakurain.mc.easytp.util.MessageUtil;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.jetbrains.annotations.NotNull;

import java.util.ArrayList;
import java.util.List;

/**
 * The owner's editor for one landmark.
 *
 * <p>Everything that changes a stored string — icon, three lore lines, the fee — is reachable from
 * here, and the buttons that need free text hand off to a chat prompt rather than opening an anvil
 * GUI: an anvil input field truncates at 30 characters, silently drops colour codes, and cannot be
 * cancelled, all of which would be visible to players.</p>
 */
public class LandmarkEditGui {

    public static final int GUI_SIZE = 27;

    private final EasyTPPlugin plugin;

    public LandmarkEditGui(@NotNull EasyTPPlugin plugin) {
        this.plugin = plugin;
    }

    /**
     * Open the editor.
     *
     * @param player   the owner
     * @param landmark the landmark
     */
    public void open(@NotNull Player player, @NotNull LandmarkData landmark) {
        Component title = MessageUtil.parseNoPrefix("swarp-gui-edit-title",
                Placeholder.unparsed("name", landmark.name()));
        Inventory inventory = Bukkit.createInventory(null, GUI_SIZE, title);

        inventory.setItem(10, LandmarkIcon.createControl(plugin, Material.ITEM_FRAME,
                MessageUtil.parseNoPrefix("swarp-gui-edit-icon"),
                List.of(MessageUtil.parseNoPrefix("swarp-gui-edit-icon-current",
                                Placeholder.unparsed("material",
                                        landmark.icon() == null ? "-" : landmark.icon())),
                        MessageUtil.parseNoPrefix("swarp-gui-edit-hint")),
                LandmarkIcon.GUI_TYPE_EDIT, "set_icon", landmark.name()));

        String[] lore = {landmark.lore1(), landmark.lore2(), landmark.lore3()};
        int[] slots = {11, 12, 13};
        for (int i = 0; i < 3; i++) {
            List<Component> lines = new ArrayList<>();
            lines.add(MessageUtil.parseNoPrefix("swarp-gui-edit-lore-current",
                    Placeholder.unparsed("text", lore[i] == null || lore[i].isBlank() ? "-" : lore[i])));
            lines.add(MessageUtil.parseNoPrefix("swarp-gui-edit-hint"));
            ItemStack item = LandmarkIcon.createControl(plugin, Material.PAPER,
                    MessageUtil.parseNoPrefix("swarp-gui-edit-lore",
                            Placeholder.unparsed("line", String.valueOf(i + 1))),
                    lines, LandmarkIcon.GUI_TYPE_EDIT, "set_lore", landmark.name());
            inventory.setItem(slots[i], LandmarkIcon.withLoreLine(plugin, item, i + 1));
        }

        inventory.setItem(14, LandmarkIcon.createControl(plugin, Material.COMPASS,
                MessageUtil.parseNoPrefix("swarp-gui-edit-coords"),
                List.of(MessageUtil.parseNoPrefix("swarp-gui-edit-coords-current",
                                MessageUtil.coord("x", landmark.x()),
                                MessageUtil.coord("y", landmark.y()),
                                MessageUtil.coord("z", landmark.z())),
                        MessageUtil.parseNoPrefix("swarp-gui-edit-coords-hint")),
                LandmarkIcon.GUI_TYPE_EDIT, "set_coords", landmark.name()));

        inventory.setItem(15, LandmarkIcon.createControl(plugin, Material.GOLD_INGOT,
                MessageUtil.parseNoPrefix("swarp-gui-edit-price",
                        Placeholder.component("price", MessageUtil.parseRaw(
                                plugin.getEconomy().format(landmark.price())))),
                List.of(MessageUtil.parseNoPrefix("swarp-gui-edit-hint")),
                LandmarkIcon.GUI_TYPE_EDIT, "set_price", landmark.name()));

        inventory.setItem(16, LandmarkIcon.createControl(plugin, Material.BLAZE_POWDER,
                MessageUtil.parseNoPrefix("swarp-gui-edit-buy-heat"),
                List.of(MessageUtil.parseNoPrefix("swarp-gui-edit-heat-current",
                                Placeholder.unparsed("heat", String.valueOf(Math.round(landmark.heat())))),
                        MessageUtil.parseNoPrefix("swarp-gui-edit-buy-heat-price",
                                Placeholder.component("price", MessageUtil.parseRaw(
                                        plugin.getEconomy().format(
                                                finiteNonNegative(
                                                        plugin.getConfig().getDouble(
                                                                "swarp.heat.buy-price-per-100", 1000),
                                                        1000)))))),
                LandmarkIcon.GUI_TYPE_EDIT, "buy_heat", landmark.name()));

        inventory.setItem(21, LandmarkIcon.createControl(plugin, Material.PLAYER_HEAD,
                MessageUtil.parseNoPrefix("swarp-gui-edit-transfer"),
                List.of(MessageUtil.parseNoPrefix("swarp-gui-edit-transfer-hint")),
                LandmarkIcon.GUI_TYPE_EDIT, "transfer", landmark.name()));

        inventory.setItem(22, LandmarkIcon.createControl(plugin, Material.TNT,
                MessageUtil.parseNoPrefix("swarp-gui-edit-delete"),
                List.of(MessageUtil.parseNoPrefix("swarp-gui-edit-delete-hint")),
                LandmarkIcon.GUI_TYPE_EDIT, "delete", landmark.name()));

        inventory.setItem(23, LandmarkIcon.createControl(plugin, Material.IRON_BARS,
                MessageUtil.parseNoPrefix("swarp-gui-edit-blacklist"),
                List.of(MessageUtil.parseNoPrefix("swarp-gui-edit-blacklist-hint")),
                LandmarkIcon.GUI_TYPE_EDIT, "blacklist", landmark.name()));

        inventory.setItem(26, LandmarkIcon.createControl(plugin, Material.OAK_DOOR,
                MessageUtil.parseNoPrefix("home-gui-edit-back"),
                List.of(), LandmarkIcon.GUI_TYPE_EDIT, "back", landmark.name()));

        player.openInventory(inventory);
        LandmarkGuiListener.setEditing(player.getUniqueId(), landmark.name());
        LandmarkGuiListener.markOpen(player.getUniqueId());
    }

    /**
     * The icon picker: a copy of the player's inventory, where a click chooses a material.
     */
    public static final class IconPicker {

        public static final int GUI_SIZE = 54;

        private IconPicker() {
        }

        /**
         * Open the picker.
         *
         * @param plugin   the plugin
         * @param player   the player
         * @param landmark the landmark being edited
         */
        public static void open(@NotNull EasyTPPlugin plugin, @NotNull Player player, @NotNull String landmark) {
            Component title = MessageUtil.parseNoPrefix("swarp-gui-icon-title");
            Inventory inventory = Bukkit.createInventory(null, GUI_SIZE, title);

            ItemStack[] storage = player.getInventory().getStorageContents();
            for (int i = 0; i < Math.min(storage.length, 36); i++) {
                ItemStack stack = storage[i];
                if (stack == null || stack.getType().isAir()) {
                    continue;
                }
                // A copy of one unit: the player must not be able to take it out, and the amount is
                // irrelevant to a choice of material.
                ItemStack copy = stack.clone();
                copy.setAmount(1);
                inventory.setItem(i, copy);
            }

            inventory.setItem(49, LandmarkIcon.createControl(plugin, Material.BARRIER,
                    MessageUtil.parseNoPrefix("swarp-gui-icon-clear"),
                    List.of(MessageUtil.parseNoPrefix("swarp-gui-icon-hint")),
                    LandmarkIcon.GUI_TYPE_ICON, "clear_icon", landmark));

            player.openInventory(inventory);
            LandmarkGuiListener.openIconPicker(player.getUniqueId(), landmark);
        }
    }

    private static double finiteNonNegative(double value, double defaultValue) {
        return Double.isFinite(value) ? Math.max(0, value) : defaultValue;
    }

}
