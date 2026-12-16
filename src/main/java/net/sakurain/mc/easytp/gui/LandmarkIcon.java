package net.sakurain.mc.easytp.gui;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.TextDecoration;
import net.sakurain.mc.easytp.EasyTPPlugin;
import net.sakurain.mc.easytp.storage.LandmarkData;
import net.sakurain.mc.easytp.util.MessageUtil;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;

/**
 * Item factory and persistent-data keys for the landmark GUIs.
 *
 * <p>Separate from {@link HomeIcon} rather than generalised into it: the two GUIs share a look but
 * not a contract, and the home keys are load-bearing for {@code GuiListener}'s click routing. A
 * shared key space would let a landmark item be mistaken for a home entry, which is click-to-delete
 * on shift-right-click.</p>
 */
public final class LandmarkIcon {

    public static final String GUI_TYPE_LIST = "landmark_list";
    public static final String GUI_TYPE_EDIT = "landmark_edit";
    public static final String GUI_TYPE_ICON = "landmark_icon";
    public static final String GUI_TYPE_HELP = "landmark_help";
    public static final String GUI_TYPE_CONFIRM = "landmark_confirm";
    public static final String GUI_TYPE_BLACKLIST = "landmark_blacklist";

    private static final String KEY_NAME = "landmark_name";
    private static final String KEY_GUI_TYPE = "landmark_gui_type";
    private static final String KEY_LINE = "landmark_lore_line";

    private LandmarkIcon() {
        // utility class
    }

    /**
     * One landmark entry in the list.
     *
     * @param plugin   the plugin
     * @param landmark the landmark
     * @param viewer   the player looking at it, used to decide which hints to show
     * @return the icon item
     */
    @NotNull
    public static ItemStack createEntry(@NotNull EasyTPPlugin plugin, @NotNull LandmarkData landmark,
                                        @NotNull org.bukkit.entity.Player viewer) {
        Material material = landmark.iconMaterial();
        ItemStack item = new ItemStack(material == null ? Material.COMPASS : material);
        ItemMeta meta = item.getItemMeta();
        if (meta == null) {
            return item;
        }

        meta.displayName(MessageUtil.parseNoPrefix("swarp-gui-entry-name",
                        Placeholder.unparsed("name", landmark.name()))
                .decoration(TextDecoration.ITALIC, false));

        List<Component> lore = new ArrayList<>();
        lore.add(MessageUtil.parseNoPrefix("swarp-gui-entry-owner",
                Placeholder.unparsed("owner", landmark.ownerName() == null ? "?" : landmark.ownerName())));
        lore.add(MessageUtil.parseNoPrefix("swarp-gui-entry-heat",
                Placeholder.unparsed("heat", String.valueOf(Math.round(landmark.heat())))));
        if (landmark.price() <= 0) {
            lore.add(MessageUtil.parseNoPrefix("swarp-gui-entry-free"));
        } else {
            lore.add(MessageUtil.parseNoPrefix("swarp-gui-entry-price",
                    Placeholder.unparsed("price", plugin.getEconomy().format(landmark.price()))));
        }
        for (String line : landmark.loreLines()) {
            lore.add(MessageUtil.parseRaw("<gray>" + line));
        }
        lore.add(MessageUtil.parseNoPrefix("swarp-gui-entry-location",
                MessageUtil.coord("x", landmark.x()),
                MessageUtil.coord("y", landmark.y()),
                MessageUtil.coord("z", landmark.z())));
        lore.add(Component.empty());
        lore.add(MessageUtil.parseNoPrefix("swarp-gui-entry-teleport"));
        if (landmark.isOwnedBy(viewer.getUniqueId())) {
            lore.add(MessageUtil.parseNoPrefix("swarp-gui-entry-edit"));
            lore.add(MessageUtil.parseNoPrefix("swarp-gui-entry-delete"));
        }
        meta.lore(lore.stream().map(line -> line.decoration(TextDecoration.ITALIC, false)).toList());

        PersistentDataContainer pdc = meta.getPersistentDataContainer();
        pdc.set(key(plugin, KEY_NAME), PersistentDataType.STRING, landmark.name());
        pdc.set(key(plugin, KEY_GUI_TYPE), PersistentDataType.STRING, GUI_TYPE_LIST);
        item.setItemMeta(meta);
        return item;
    }

    /**
     * A control button.
     *
     * @param plugin   the plugin
     * @param material the material
     * @param name     the display name
     * @param lore     the lore lines
     * @param guiType  which GUI the click belongs to
     * @param actionId the action key
     * @param landmark the landmark the button acts on
     * @return the button item
     */
    @NotNull
    public static ItemStack createControl(@NotNull EasyTPPlugin plugin, @NotNull Material material,
                                          @NotNull Component name, @NotNull List<Component> lore,
                                          @NotNull String guiType, @NotNull String actionId,
                                          @NotNull String landmark) {
        ItemStack item = new ItemStack(material);
        ItemMeta meta = item.getItemMeta();
        if (meta == null) {
            return item;
        }
        meta.displayName(name.decoration(TextDecoration.ITALIC, false));
        if (!lore.isEmpty()) {
            meta.lore(lore.stream().map(line -> line.decoration(TextDecoration.ITALIC, false)).toList());
        }
        PersistentDataContainer pdc = meta.getPersistentDataContainer();
        pdc.set(key(plugin, KEY_GUI_TYPE), PersistentDataType.STRING, guiType);
        pdc.set(key(plugin, KEY_NAME), PersistentDataType.STRING, landmark);
        pdc.set(key(plugin, actionId), PersistentDataType.BYTE, (byte) 1);
        item.setItemMeta(meta);
        return item;
    }

    /**
     * Attach the lore line number to a lore button, so the click knows which line it edits.
     *
     * @param plugin the plugin
     * @param item   the item to tag
     * @param line   the lore line, 1-3
     * @return the same item
     */
    @NotNull
    public static ItemStack withLoreLine(@NotNull EasyTPPlugin plugin, @NotNull ItemStack item, int line) {
        ItemMeta meta = item.getItemMeta();
        if (meta == null) {
            return item;
        }
        meta.getPersistentDataContainer().set(key(plugin, KEY_LINE), PersistentDataType.INTEGER, line);
        item.setItemMeta(meta);
        return item;
    }

    /**
     * Read the landmark name carried by an item.
     *
     * @param plugin the plugin
     * @param item   the item
     * @return the name, or {@code null}
     */
    @Nullable
    public static String readName(@NotNull EasyTPPlugin plugin, @NotNull ItemStack item) {
        if (!item.hasItemMeta()) {
            return null;
        }
        return item.getItemMeta().getPersistentDataContainer().get(key(plugin, KEY_NAME), PersistentDataType.STRING);
    }

    /**
     * Read the GUI type marker.
     *
     * @param plugin the plugin
     * @param item   the item
     * @return the GUI type, or {@code null}
     */
    @Nullable
    public static String readGuiType(@NotNull EasyTPPlugin plugin, @NotNull ItemStack item) {
        if (!item.hasItemMeta()) {
            return null;
        }
        return item.getItemMeta().getPersistentDataContainer()
                .get(key(plugin, KEY_GUI_TYPE), PersistentDataType.STRING);
    }

    /**
     * Read the lore line number.
     *
     * @param plugin the plugin
     * @param item   the item
     * @return the line, or {@code -1}
     */
    public static int readLoreLine(@NotNull EasyTPPlugin plugin, @NotNull ItemStack item) {
        if (!item.hasItemMeta()) {
            return -1;
        }
        Integer line = item.getItemMeta().getPersistentDataContainer()
                .get(key(plugin, KEY_LINE), PersistentDataType.INTEGER);
        return line == null ? -1 : line;
    }

    /**
     * Whether an item carries an action key.
     *
     * @param plugin   the plugin
     * @param item     the item
     * @param actionId the action key
     * @return {@code true} when present
     */
    public static boolean hasAction(@NotNull EasyTPPlugin plugin, @NotNull ItemStack item, @NotNull String actionId) {
        if (!item.hasItemMeta()) {
            return false;
        }
        return item.getItemMeta().getPersistentDataContainer()
                .has(key(plugin, actionId), PersistentDataType.BYTE);
    }

    @NotNull
    private static NamespacedKey key(@NotNull EasyTPPlugin plugin, @NotNull String name) {
        return new NamespacedKey(plugin, name);
    }
}
