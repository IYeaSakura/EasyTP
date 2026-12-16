package net.sakurain.mc.easytp.gui;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import net.sakurain.mc.easytp.EasyTPPlugin;
import net.sakurain.mc.easytp.storage.LandmarkBlacklistRepository;
import net.sakurain.mc.easytp.util.MessageUtil;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.jetbrains.annotations.NotNull;

import java.util.List;

/**
 * 单个地标的黑名单管理界面（由地标所有者设置）。
 *
 * <p>逐个点击条目可移出黑名单，底部提供添加（聊天输入玩家名或 UUID）与清空（聊天输入 confirm）入口。</p>
 */
public class LandmarkBlacklistGui {

    public static final int GUI_SIZE = 54;
    public static final int ENTRIES_PER_PAGE = 45;

    private final EasyTPPlugin plugin;

    public LandmarkBlacklistGui(@NotNull EasyTPPlugin plugin) {
        this.plugin = plugin;
    }

    public void open(@NotNull Player player, @NotNull String landmarkName,
                     @NotNull List<LandmarkBlacklistRepository.Entry> entries, int page) {
        Component title = MessageUtil.parseNoPrefix("swarp-gui-blacklist-title",
                Placeholder.unparsed("name", landmarkName));
        Inventory inventory = Bukkit.createInventory(null, GUI_SIZE, title);

        int totalPages = Math.max(1, (entries.size() + ENTRIES_PER_PAGE - 1) / ENTRIES_PER_PAGE);
        int safePage = Math.min(Math.max(0, page), totalPages - 1);
        int start = safePage * ENTRIES_PER_PAGE;
        int end = Math.min(entries.size(), start + ENTRIES_PER_PAGE);
        if (entries.isEmpty()) {
            inventory.setItem(22, LandmarkIcon.createControl(plugin, Material.PAPER,
                    MessageUtil.parseNoPrefix("swarp-gui-blacklist-empty"),
                    List.of(), LandmarkIcon.GUI_TYPE_BLACKLIST, "noop", ""));
        } else {
            for (int i = start; i < end; i++) {
                LandmarkBlacklistRepository.Entry entry = entries.get(i);
                inventory.setItem(i - start, LandmarkIcon.createControl(plugin, Material.PAPER,
                        MessageUtil.parseNoPrefix("swarp-gui-blacklist-entry",
                                Placeholder.unparsed("player", entry.displayName())),
                        List.of(MessageUtil.parseNoPrefix("swarp-gui-blacklist-entry-lore"),
                                MessageUtil.parseNoPrefix("swarp-gui-blacklist-entry-key",
                                        Placeholder.unparsed("key", entry.key()))),
                        LandmarkIcon.GUI_TYPE_BLACKLIST, "remove_blacklist", entry.key()));
            }
        }

        inventory.setItem(45, navButton(Material.ARROW, "home-gui-prev-page", "prev_page", safePage > 0));
        inventory.setItem(47, LandmarkIcon.createControl(plugin, Material.EMERALD,
                MessageUtil.parseNoPrefix("swarp-gui-blacklist-add"),
                List.of(MessageUtil.parseNoPrefix("swarp-gui-blacklist-add-lore")),
                LandmarkIcon.GUI_TYPE_BLACKLIST, "blacklist_add", ""));
        inventory.setItem(49, navButton(Material.BARRIER, "home-gui-close", "close", true));
        inventory.setItem(51, LandmarkIcon.createControl(plugin, Material.TNT,
                MessageUtil.parseNoPrefix("swarp-gui-blacklist-clear"),
                List.of(MessageUtil.parseNoPrefix("swarp-gui-blacklist-clear-lore")),
                LandmarkIcon.GUI_TYPE_BLACKLIST, "blacklist_clear", ""));
        inventory.setItem(53, navButton(Material.ARROW, "home-gui-next-page", "next_page",
                safePage < totalPages - 1));

        player.openInventory(inventory);
        LandmarkGuiListener.setBlacklistEditing(player.getUniqueId(), landmarkName);
        LandmarkGuiListener.setBlacklistPage(player.getUniqueId(), safePage);
        LandmarkGuiListener.markOpen(player.getUniqueId());
    }

    @NotNull
    private ItemStack navButton(@NotNull Material material, @NotNull String nameKey,
                                @NotNull String actionId, boolean enabled) {
        Component name = enabled
                ? MessageUtil.parseNoPrefix(nameKey)
                : MessageUtil.parseRaw("<gray>" + MessageUtil.getRaw(nameKey));
        return LandmarkIcon.createControl(plugin,
                enabled ? material : Material.GRAY_STAINED_GLASS_PANE,
                name, List.of(), LandmarkIcon.GUI_TYPE_BLACKLIST, actionId, "");
    }
}
