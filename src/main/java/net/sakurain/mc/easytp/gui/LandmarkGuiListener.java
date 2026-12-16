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
import org.bukkit.event.inventory.InventoryDragEvent;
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
    private static final Map<UUID, Integer> blacklistPage = new ConcurrentHashMap<>();
    private static final Map<UUID, String> blacklistEditing = new ConcurrentHashMap<>();
    private static final Map<UUID, String> editing = new ConcurrentHashMap<>();
    private static final Map<UUID, String> iconPicker = new ConcurrentHashMap<>();
    private static final Map<UUID, PendingInput> pendingInput = new ConcurrentHashMap<>();

    /**
     * Players whose open inventory is one of ours.
     *
     * <p>The click handler used to act only on items carrying a landmark marker, which left
     * shift-clicks from the player's own inventory unhandled: the item was pushed into a virtual
     * chest that is discarded on close, so it was destroyed. Knowing that a landmark screen is open
     * lets every click be cancelled, which is the only way to stop an insertion the marker cannot
     * see.</p>
     */
    private static final java.util.Set<UUID> openViews = ConcurrentHashMap.newKeySet();

    private final EasyTPPlugin plugin;
    private final LandmarkManager landmarkManager;
    private final LandmarkConfirmGui confirmGui;

    public LandmarkGuiListener(@NotNull EasyTPPlugin plugin, @NotNull LandmarkManager landmarkManager) {
        this.plugin = plugin;
        this.landmarkManager = landmarkManager;
        this.confirmGui = new LandmarkConfirmGui(plugin);
    }

    static void markOpen(@NotNull UUID uuid) {
        openViews.add(uuid);
    }

    static void setPage(@NotNull UUID uuid, int value) {
        page.put(uuid, value);
    }

    static void setBlacklistPage(@NotNull UUID uuid, int value) {
        blacklistPage.put(uuid, value);
    }

    static void setBlacklistEditing(@NotNull UUID uuid, @NotNull String landmark) {
        blacklistEditing.put(uuid, landmark);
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

        // Same reason, for the list, editor, help and confirmation screens: an item shift-clicked
        // out of the player's inventory would land in a virtual chest nobody can reopen.
        if (!openViews.contains(uuid)) {
            return;
        }
        event.setCancelled(true);

        ItemStack clicked = event.getCurrentItem();
        if (clicked == null || clicked.getType().isAir()) {
            return;
        }
        String guiType = LandmarkIcon.readGuiType(plugin, clicked);
        if (guiType == null) {
            return;
        }

        if (LandmarkIcon.GUI_TYPE_LIST.equals(guiType)) {
            handleListClick(player, clicked, event);
        } else if (LandmarkIcon.GUI_TYPE_EDIT.equals(guiType)) {
            handleEditClick(player, clicked);
        } else if (LandmarkIcon.GUI_TYPE_HELP.equals(guiType)) {
            handleHelpClick(player, clicked);
        } else if (LandmarkIcon.GUI_TYPE_CONFIRM.equals(guiType)) {
            handleConfirmClick(player, clicked);
        } else if (LandmarkIcon.GUI_TYPE_BLACKLIST.equals(guiType)) {
            handleBlacklistClick(player, clicked);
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
                // Deleting used to happen right here. It is now one screen away: the entry stays
                // clickable, but the destructive click asks first.
                confirmGui.openDelete(player, name);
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
        } else if (LandmarkIcon.hasAction(plugin, clicked, "create")) {
            // The name is the one thing a GUI cannot supply, so the click hands off to chat and
            // comes back to the editor once the row is written.
            player.closeInventory();
            pendingInput.put(player.getUniqueId(), new PendingInput("", InputKind.CREATE, 0));
            MessageUtil.send(player, "swarp-prompt-create",
                    net.kyori.adventure.text.minimessage.tag.resolver.Placeholder.unparsed(
                            "max", String.valueOf(net.sakurain.mc.easytp.util.NameValidator.MAX_LENGTH)));
            MessageUtil.send(player, "swarp-prompt-cancel");
        } else if (LandmarkIcon.hasAction(plugin, clicked, "help")) {
            landmarkManager.openHelp(player);
        }
    }

    /**
     * 黑名单管理界面的点击：条目为逐个移出，底部按钮为翻页、添加、清空与关闭。
     */
    private void handleBlacklistClick(@NotNull Player player, @NotNull ItemStack clicked) {
        String landmark = blacklistEditing.get(player.getUniqueId());
        if (landmark == null || landmark.isBlank()) {
            player.closeInventory();
            return;
        }
        String key = LandmarkIcon.readName(plugin, clicked);
        if (key != null && !key.isBlank() && LandmarkIcon.hasAction(plugin, clicked, "remove_blacklist")) {
            int current = blacklistPage.getOrDefault(player.getUniqueId(), 0);
            landmarkManager.removeBlacklist(player, landmark, key,
                    () -> landmarkManager.openBlacklist(player, landmark, current));
            return;
        }
        int current = blacklistPage.getOrDefault(player.getUniqueId(), 0);
        if (LandmarkIcon.hasAction(plugin, clicked, "prev_page")) {
            landmarkManager.openBlacklist(player, landmark, Math.max(0, current - 1));
        } else if (LandmarkIcon.hasAction(plugin, clicked, "next_page")) {
            landmarkManager.openBlacklist(player, landmark, current + 1);
        } else if (LandmarkIcon.hasAction(plugin, clicked, "close")) {
            player.closeInventory();
        } else if (LandmarkIcon.hasAction(plugin, clicked, "blacklist_add")) {
            player.closeInventory();
            pendingInput.put(player.getUniqueId(), new PendingInput(landmark, InputKind.BLACKLIST_ADD, 0));
            MessageUtil.send(player, "swarp-prompt-blacklist-add");
            MessageUtil.send(player, "swarp-prompt-cancel");
        } else if (LandmarkIcon.hasAction(plugin, clicked, "blacklist_clear")) {
            player.closeInventory();
            pendingInput.put(player.getUniqueId(), new PendingInput(landmark, InputKind.BLACKLIST_CLEAR, 0));
            MessageUtil.send(player, "swarp-prompt-blacklist-clear");
            MessageUtil.send(player, "swarp-prompt-cancel");
        }
    }

    private void handleHelpClick(@NotNull Player player, @NotNull ItemStack clicked) {
        if (LandmarkIcon.hasAction(plugin, clicked, "help_back")) {
            landmarkManager.openList(player, page.getOrDefault(player.getUniqueId(), 0));
        }
    }

    private void handleConfirmClick(@NotNull Player player, @NotNull ItemStack clicked) {
        String name = LandmarkIcon.readName(plugin, clicked);
        if (LandmarkIcon.hasAction(plugin, clicked, "confirm_delete")) {
            player.closeInventory();
            if (name != null && !name.isBlank()) {
                landmarkManager.delete(player, name);
            }
        } else if (LandmarkIcon.hasAction(plugin, clicked, "confirm_cancel")) {
            landmarkManager.openList(player, page.getOrDefault(player.getUniqueId(), 0));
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
            confirmGui.openDelete(player, landmark);
        } else if (LandmarkIcon.hasAction(plugin, clicked, "set_coords")) {
            player.closeInventory();
            landmarkManager.resetLocation(player, landmark,
                    () -> landmarkManager.openEdit(player, landmark));
        } else if (LandmarkIcon.hasAction(plugin, clicked, "transfer")) {
            player.closeInventory();
            pendingInput.put(player.getUniqueId(), new PendingInput(landmark, InputKind.TRANSFER, 0));
            MessageUtil.send(player, "swarp-prompt-transfer");
            MessageUtil.send(player, "swarp-prompt-cancel");
        } else if (LandmarkIcon.hasAction(plugin, clicked, "blacklist")) {
            player.closeInventory();
            landmarkManager.openBlacklist(player, landmark, 0);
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
    public void onInventoryDrag(@NotNull InventoryDragEvent event) {
        if (!(event.getWhoClicked() instanceof Player player)) {
            return;
        }
        UUID uuid = player.getUniqueId();
        // 地标系列界面全是虚拟箱子：拖拽同样会把背包物品放进关闭即丢弃的容器里。
        if (iconPicker.containsKey(uuid) || openViews.contains(uuid)) {
            event.setCancelled(true);
        }
    }

    @EventHandler
    public void onInventoryClose(@NotNull InventoryCloseEvent event) {
        if (!(event.getPlayer() instanceof Player player)) {
            return;
        }
        // The icon picker is keyed by its own map; closing it without choosing simply ends the
        // selection. The edit GUI keeps its landmark so a chat prompt can still resolve it.
        iconPicker.remove(player.getUniqueId());
        openViews.remove(player.getUniqueId());
        // Closing a chat-prompt flow (or opening another GUI while one was pending) must not leave
        // the next public chat line to be swallowed as a landmark name.
        pendingInput.remove(player.getUniqueId());
    }

    @EventHandler
    public void onPlayerQuit(@NotNull PlayerQuitEvent event) {
        UUID uuid = event.getPlayer().getUniqueId();
        page.remove(uuid);
        blacklistPage.remove(uuid);
        blacklistEditing.remove(uuid);
        editing.remove(uuid);
        iconPicker.remove(uuid);
        pendingInput.remove(uuid);
        openViews.remove(uuid);
    }

    @EventHandler
    public void onPlayerChat(@NotNull AsyncChatEvent event) {
        Player player = event.getPlayer();
        PendingInput input = pendingInput.remove(player.getUniqueId());
        if (input == null || input.isExpired()) {
            // Expired prompt: let the message through as ordinary chat.
            return;
        }
        event.setCancelled(true);
        String text = PlainTextComponentSerializer.plainText().serialize(event.message()).trim();

        player.getScheduler().run(plugin, task -> {
            if (text.equalsIgnoreCase("cancel")) {
                MessageUtil.send(player, "swarp-prompt-cancelled");
                // A cancelled create has no landmark to go back to, so it returns to the list.
                if (input.kind() == InputKind.CREATE) {
                    landmarkManager.openList(player, 0);
                } else if (input.kind() == InputKind.BLACKLIST_ADD
                        || input.kind() == InputKind.BLACKLIST_CLEAR) {
                    landmarkManager.openBlacklist(player, input.landmark(), 0);
                } else {
                    landmarkManager.openEdit(player, input.landmark());
                }
                return;
            }
            switch (input.kind()) {
                case CREATE -> {
                    if (!net.sakurain.mc.easytp.util.NameValidator.isValidLocationName(text)) {
                        MessageUtil.send(player, "swarp-invalid-name");
                        landmarkManager.openList(player, 0);
                        return;
                    }
                    // Straight into the editor on success: a landmark with no icon, description or
                    // fee is the default state, and the player is already in a menu frame of mind.
                    landmarkManager.create(player, text, () -> landmarkManager.openEdit(player, text));
                }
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
                case TRANSFER -> landmarkManager.transfer(player, input.landmark(), text,
                        () -> landmarkManager.openList(player, 0));
                case BLACKLIST_ADD -> landmarkManager.addBlacklist(player, input.landmark(), text,
                        () -> landmarkManager.openBlacklist(player, input.landmark(), 0));
                case BLACKLIST_CLEAR -> {
                    if (!text.equalsIgnoreCase("confirm")) {
                        MessageUtil.send(player, "swarp-prompt-cancelled");
                        landmarkManager.openBlacklist(player, input.landmark(), 0);
                        return;
                    }
                    landmarkManager.clearBlacklist(player, input.landmark(),
                            () -> landmarkManager.openBlacklist(player, input.landmark(), 0));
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
        CREATE,
        LORE,
        PRICE,
        HEAT,
        TRANSFER,
        BLACKLIST_ADD,
        BLACKLIST_CLEAR
    }

    private record PendingInput(@NotNull String landmark, @NotNull InputKind kind, int line, long expiresAt) {
        PendingInput(@NotNull String landmark, @NotNull InputKind kind, int line) {
            // Chat prompts time out so a forgotten prompt cannot swallow public chat indefinitely.
            this(landmark, kind, line, System.currentTimeMillis() + 60_000L);
        }

        boolean isExpired() {
            return System.currentTimeMillis() > expiresAt;
        }
    }
}
