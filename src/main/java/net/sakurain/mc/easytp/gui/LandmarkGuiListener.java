package net.sakurain.mc.easytp.gui;

import io.papermc.paper.event.player.AsyncChatEvent;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import net.sakurain.mc.easytp.EasyTPPlugin;
import net.sakurain.mc.easytp.manager.LandmarkManager;
import net.sakurain.mc.easytp.util.MessageUtil;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.ItemStack;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Click and chat handling for the landmark GUIs.
 *
 * <p>Kept apart from {@link GuiListener} rather than merged into it: the two share a listener
 * registration but not a state machine, and the icon picker has to cancel <em>every</em> click while
 * it is open — including shift-clicks from the player's own inventory, which would otherwise move
 * items into the copies on display.</p>
 */
public class LandmarkGuiListener implements Listener {

    private static final Map<UUID, Integer> page = new ConcurrentHashMap<>();
    private static final Map<UUID, String> editing = new ConcurrentHashMap<>();
    private static final Map<UUID, String> iconPicker = new ConcurrentHashMap<>();
    private static final Map<UUID, PendingInput> pendingInput = new ConcurrentHashMap<>();

    private final EasyTPPlugin plugin;
    private final LandmarkManager landmarkManager;

    public LandmarkGuiListener(@NotNull EasyTPPlugin plugin, @NotNull LandmarkManager landmarkManager) {
        this.plugin = plugin;
        this.landmarkManager = landmarkManager;
    }

    static void setPage(@NotNull UUID uuid, int value) {
        page.put(uuid, value);
    }

    static void setEditing(@NotNull UUID uuid, @NotNull String landmark) {
        editing.put(uuid, landmark);
    }

    static void openIconPicker(@NotNull UUID uuid, @NotNull String landmark) {
        iconPicker.put(uuid, landmark);
    }

    @EventHandler
    public void onInventoryClick(@NotNull InventoryClickEvent event) {
        if (!(event.getWhoClicked() instanceof Player player)) {
            return;
        }
        UUID uuid = player.getUniqueId();

        // The icon picker shows copies of the player's items. Every click is swallowed, including
        // ones on the player's own inventory, or a shift-click would deposit the real item into a
        // GUI that is about to be thrown away.
        String pickerLandmark = iconPicker.get(uuid);
        if (pickerLandmark != null) {
            event.setCancelled(true);
            handleIconPick(player, pickerLandmark, event);
            return;
        }

        ItemStack clicked = event.getCurrentItem();
        if (clicked == null || clicked.getType().isAir()) {
            return;
        }
        String guiType = LandmarkIcon.readGuiType(plugin, clicked);
        if (guiType == null) {
            return;
        }
        event.setCancelled(true);

        if (LandmarkIcon.GUI_TYPE_LIST.equals(guiType)) {
            handleListClick(player, clicked, event);
        } else if (LandmarkIcon.GUI_TYPE_EDIT.equals(guiType)) {
            handleEditClick(player, clicked);
        }
    }

    private void handleListClick(@NotNull Player player, @NotNull ItemStack clicked,
                                 @NotNull InventoryClickEvent event) {
        String name = LandmarkIcon.readName(plugin, clicked);
        if (name != null && !name.isBlank()) {
            if (event.isLeftClick()) {
                player.closeInventory();
                landmarkManager.teleport(player, name);
            } else if (event.isRightClick() && event.isShiftClick()) {
                landmarkManager.delete(player, name);
                player.closeInventory();
            } else if (event.isRightClick()) {
                landmarkManager.openEdit(player, name);
            }
            return;
        }

        int current = page.getOrDefault(player.getUniqueId(), 0);
        if (LandmarkIcon.hasAction(plugin, clicked, "prev_page")) {
            landmarkManager.openList(player, Math.max(0, current - 1));
        } else if (LandmarkIcon.hasAction(plugin, clicked, "next_page")) {
            landmarkManager.openList(player, current + 1);
        } else if (LandmarkIcon.hasAction(plugin, clicked, "close")) {
            player.closeInventory();
        }
    }

    private void handleEditClick(@NotNull Player player, @NotNull ItemStack clicked) {
        String name = LandmarkIcon.readName(plugin, clicked);
        if (name == null || name.isBlank()) {
            name = editing.get(player.getUniqueId());
        }
        if (name == null) {
            return;
        }
        final String landmark = name;

        if (LandmarkIcon.hasAction(plugin, clicked, "set_icon")) {
            LandmarkEditGui.IconPicker.open(plugin, player, landmark);
        } else if (LandmarkIcon.hasAction(plugin, clicked, "set_lore")) {
            int line = LandmarkIcon.readLoreLine(plugin, clicked);
            if (line < 1 || line > 3) {
                return;
            }
            player.closeInventory();
            pendingInput.put(player.getUniqueId(), new PendingInput(landmark, InputKind.LORE, line));
            MessageUtil.send(player, "swarp-prompt-lore",
                    net.kyori.adventure.text.minimessage.tag.resolver.Placeholder.unparsed(
                            "line", String.valueOf(line)),
                    net.kyori.adventure.text.minimessage.tag.resolver.Placeholder.unparsed(
                            "max", String.valueOf(plugin.getConfig().getInt("swarp.lore-max-length", 32))));
            MessageUtil.send(player, "swarp-prompt-cancel");
        } else if (LandmarkIcon.hasAction(plugin, clicked, "set_price")) {
            player.closeInventory();
            pendingInput.put(player.getUniqueId(), new PendingInput(landmark, InputKind.PRICE, 0));
            MessageUtil.send(player, "swarp-prompt-price");
            MessageUtil.send(player, "swarp-prompt-cancel");
        } else if (LandmarkIcon.hasAction(plugin, clicked, "buy_heat")) {
            player.closeInventory();
            pendingInput.put(player.getUniqueId(), new PendingInput(landmark, InputKind.HEAT, 0));
            MessageUtil.send(player, "swarp-prompt-heat");
            MessageUtil.send(player, "swarp-prompt-cancel");
        } else if (LandmarkIcon.hasAction(plugin, clicked, "delete")) {
            landmarkManager.delete(player, landmark);
            player.closeInventory();
        } else if (LandmarkIcon.hasAction(plugin, clicked, "back")) {
            landmarkManager.openList(player, 0);
        }
    }

    private void handleIconPick(@NotNull Player player, @NotNull String landmark,
                                @NotNull InventoryClickEvent event) {
        ItemStack clicked = event.getCurrentItem();
        if (clicked == null || clicked.getType().isAir()) {
            return;
        }
        // Only the top inventory is a choice; the player's own inventory is cancelled above and
        // ignored here.
        if (event.getClickedInventory() == null
                || !event.getClickedInventory().equals(event.getView().getTopInventory())) {
            return;
        }
        if (LandmarkIcon.hasAction(plugin, clicked, "clear_icon")) {
            iconPicker.remove(player.getUniqueId());
            player.closeInventory();
            landmarkManager.setIcon(player, landmark, null,
                    () -> landmarkManager.openEdit(player, landmark));
            return;
        }
        Material material = clicked.getType();
        if (material.isAir()) {
            return;
        }
        iconPicker.remove(player.getUniqueId());
        player.closeInventory();
        landmarkManager.setIcon(player, landmark, material,
                () -> landmarkManager.openEdit(player, landmark));
    }

    @EventHandler
    public void onInventoryClose(@NotNull InventoryCloseEvent event) {
        if (!(event.getPlayer() instanceof Player player)) {
            return;
        }
        // The icon picker is keyed by its own map; closing it without choosing simply ends the
        // selection. The edit GUI keeps its landmark so a chat prompt can still resolve it.
        iconPicker.remove(player.getUniqueId());
    }

    @EventHandler
    public void onPlayerQuit(@NotNull PlayerQuitEvent event) {
        UUID uuid = event.getPlayer().getUniqueId();
        page.remove(uuid);
        editing.remove(uuid);
        iconPicker.remove(uuid);
        pendingInput.remove(uuid);
    }

    @EventHandler
    public void onPlayerChat(@NotNull AsyncChatEvent event) {
        Player player = event.getPlayer();
        PendingInput input = pendingInput.remove(player.getUniqueId());
        if (input == null) {
            return;
        }
        event.setCancelled(true);
        String text = PlainTextComponentSerializer.plainText().serialize(event.message()).trim();

        player.getScheduler().run(plugin, task -> {
            if (text.equalsIgnoreCase("cancel")) {
                MessageUtil.send(player, "swarp-prompt-cancelled");
                landmarkManager.openEdit(player, input.landmark());
                return;
            }
            switch (input.kind()) {
                case LORE -> {
                    landmarkManager.setLore(player, input.landmark(), input.line(), text,
                            () -> landmarkManager.openEdit(player, input.landmark()));
                }
                case PRICE -> {
                    Double price = parseAmount(text);
                    if (price == null) {
                        MessageUtil.send(player, "swarp-price-invalid");
                        landmarkManager.openEdit(player, input.landmark());
                        return;
                    }
                    landmarkManager.setPrice(player, input.landmark(), price,
                            () -> landmarkManager.openEdit(player, input.landmark()));
                }
                case HEAT -> {
                    Double heat = parseAmount(text);
                    if (heat == null) {
                        MessageUtil.send(player, "swarp-heat-min");
                        landmarkManager.openEdit(player, input.landmark());
                        return;
                    }
                    landmarkManager.buyHeat(player, input.landmark(), (int) Math.round(heat),
                            () -> landmarkManager.openEdit(player, input.landmark()));
                }
            }
        }, null);
    }

    @Nullable
    private static Double parseAmount(@NotNull String text) {
        try {
            double value = Double.parseDouble(text);
            return Double.isFinite(value) && value >= 0 ? value : null;
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /** What the next chat line will be used for. */
    private enum InputKind {
        LORE,
        PRICE,
        HEAT
    }

    private record PendingInput(@NotNull String landmark, @NotNull InputKind kind, int line) {
    }
}
