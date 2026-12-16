package net.sakurain.mc.easytp.manager;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.event.HoverEvent;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import net.sakurain.mc.easytp.EasyTPPlugin;
import net.sakurain.mc.easytp.economy.EconomyBridge;
import net.sakurain.mc.easytp.util.MessageUtil;
import org.bukkit.Location;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.NotNull;

import java.util.HashMap;
import java.util.Iterator;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * CTP — the paid "call to player" broadcast.
 *
 * <p>{@code /ctp <message>} prints one line to every player on the server:
 * <code>【点击传送】Name: message</code>. Anyone who clicks the button is teleported to <b>where
 * the sender stood when the message was sent</b>, not to wherever the sender is by then. A
 * broadcast can sit in chat for minutes, and chasing a walking target would make the promise
 * meaningless — so the location is snapshotted at send time and kept here.</p>
 *
 * <p>Snapshots are indexed by the sender's lower-case name because the click handler is a plain
 * command ({@code /ctp tp <name>}) and a name is all a click event can carry. They expire after
 * {@code ctp.broadcast-ttl-seconds} so an old chat line cannot teleport anybody to a spot that has
 * since been built over.</p>
 *
 * <p>Money is taken before the broadcast is printed. The economy is optional: when it is
 * unavailable and the price is above zero the feature refuses to run rather than giving away a
 * paid service — the same rule {@code /buyhome} follows.</p>
 */
public class CtpManager {

    /**
     * One broadcast's snapshot. {@code expiresAt} is an absolute epoch millisecond value.
     */
    private record Broadcast(@NotNull String senderName, @NotNull Location location, long expiresAt) {

        boolean isExpired(long now) {
            return now > expiresAt;
        }
    }

    private final EasyTPPlugin plugin;
    private final EconomyBridge economy;
    private final TeleportManager teleportManager;

    private final Map<String, Broadcast> broadcasts = new HashMap<>();

    public CtpManager(@NotNull EasyTPPlugin plugin, @NotNull EconomyBridge economy,
                      @NotNull TeleportManager teleportManager) {
        this.plugin = plugin;
        this.economy = economy;
        this.teleportManager = teleportManager;
    }

    /**
     * 读取广播费用；NaN / Infinity 回退默认值，避免付费广播变成免费。
     */
    private double cost() {
        double value = plugin.getConfig().getDouble("ctp.cost", 100.0D);
        return Double.isFinite(value) ? Math.max(0.0D, value) : 100.0D;
    }

    /**
     * Print the usage line. It quotes the current price and length limit, because that is exactly
     * what a player typing the bare command wants to know.
     *
     * @param player the sender
     */
    public void sendUsage(@NotNull Player player) {
        double cost = cost();
        int maxLength = Math.max(0, plugin.getConfig().getInt("ctp.max-length", 60));
        // Without an economy there is no currency marker to format with, so fall back to the number.
        String priceText = economy.isActive() ? economy.format(cost) : String.valueOf((int) cost);
        MessageUtil.send(player, "ctp-usage",
                Placeholder.unparsed("price", priceText),
                Placeholder.unparsed("max", String.valueOf(maxLength)));
    }

    /**
     * Send a broadcast on behalf of a player, charging them first.
     *
     * @param player  the sender
     * @param message everything the player typed after {@code /ctp}
     */
    public void send(@NotNull Player player, @NotNull String message) {
        String text = message.trim();
        if (text.isEmpty()) {
            sendUsage(player);
            return;
        }

        int maxLength = plugin.getConfig().getInt("ctp.max-length", 60);
        if (maxLength > 0 && text.length() > maxLength) {
            MessageUtil.send(player, "ctp-message-too-long",
                    Placeholder.unparsed("max", String.valueOf(maxLength)));
            return;
        }

        // The cooldown is checked before the money is taken: charging somebody and then telling
        // them they are on cooldown would be the worst possible order.
        if (!teleportManager.checkCooldown(player, "ctp")) {
            return;
        }

        double cost = cost();
        if (cost > 0) {
            if (!economy.isActive()) {
                MessageUtil.send(player, "ctp-economy-unavailable");
                return;
            }
            double balance = economy.balance(player.getUniqueId());
            if (balance < cost) {
                MessageUtil.send(player, "ctp-insufficient",
                        Placeholder.component("price", MessageUtil.parseRaw(economy.format(cost))),
                        Placeholder.component("balance", MessageUtil.parseRaw(economy.format(balance))));
                return;
            }
            if (!economy.withdraw(player.getUniqueId(), cost, "ctp broadcast")) {
                MessageUtil.send(player, "ctp-withdraw-failed");
                return;
            }
        }

        int ttlSeconds = Math.max(10, plugin.getConfig().getInt("ctp.broadcast-ttl-seconds", 300));
        long now = System.currentTimeMillis();
        prune(now);
        // Snapshot before printing: a player can move during the same tick, and the promise is
        // "where I was when I asked for help". Each broadcast gets its own id so that a second
        // /ctp from the same player does not overwrite an older clickable line in chat.
        String broadcastId = UUID.randomUUID().toString().replace("-", "");
        broadcasts.put(broadcastId,
                new Broadcast(player.getName(), player.getLocation().clone(), now + ttlSeconds * 1000L));

        plugin.getServer().sendMessage(broadcastLine(player.getName(), text, broadcastId));
        teleportManager.setCooldown(player, "ctp");

        if (cost > 0) {
            MessageUtil.send(player, "ctp-cost",
                    Placeholder.component("price", MessageUtil.parseRaw(economy.format(cost))),
                    Placeholder.unparsed("seconds", String.valueOf(ttlSeconds)));
        }
    }

    /**
     * Handle a click on the broadcast button: teleport the clicker to the recorded location.
     *
     * @param clicker     who clicked
     * @param broadcastId the id carried by the click command
     */
    public void handleClick(@NotNull Player clicker, @NotNull String broadcastId) {
        long now = System.currentTimeMillis();
        prune(now);

        String key = broadcastId.toLowerCase(Locale.ROOT);
        Broadcast broadcast = broadcasts.get(key);
        if (broadcast == null || broadcast.isExpired(now)) {
            broadcasts.remove(key);
            MessageUtil.send(clicker, "ctp-expired");
            return;
        }
        teleportManager.teleportToSnapshot(clicker, broadcast.location().clone(), broadcast.senderName());
    }

    /**
     * Build the one broadcast line. The message body is inserted unparsed so a player cannot forge
     * formatting, a fake prefix, or — worse — their own click events with MiniMessage tags.
     */
    @NotNull
    private Component broadcastLine(@NotNull String senderName, @NotNull String text,
                                    @NotNull String broadcastId) {
        Component button = MessageUtil.parseNoPrefix("ctp-button")
                .clickEvent(ClickEvent.runCommand("/ctp tp " + broadcastId))
                .hoverEvent(HoverEvent.showText(MessageUtil.parseNoPrefix("ctp-button-hover",
                        Placeholder.unparsed("player", senderName))));

        // No prefix: this line goes to the whole server, and a plugin tag in front of a player's
        // own words reads like an automated notice rather than somebody asking for company.
        return MessageUtil.parseNoPrefix("ctp-broadcast",
                Placeholder.component("button", button),
                Placeholder.unparsed("player", senderName),
                Placeholder.unparsed("message", text));
    }

    /**
     * Drop expired snapshots. Called on every send and click, which is enough: the map only grows
     * while broadcasts are being sent, and those calls are exactly when it can be pruned.
     */
    private void prune(long now) {
        Iterator<Map.Entry<String, Broadcast>> iterator = broadcasts.entrySet().iterator();
        while (iterator.hasNext()) {
            Map.Entry<String, Broadcast> entry = iterator.next();
            if (entry.getValue().isExpired(now)) {
                iterator.remove();
            }
        }
    }
}
