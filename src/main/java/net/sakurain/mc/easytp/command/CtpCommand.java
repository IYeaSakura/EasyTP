package net.sakurain.mc.easytp.command;

import net.sakurain.mc.easytp.manager.CtpManager;
import net.sakurain.mc.easytp.util.MessageUtil;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.NotNull;

/**
 * {@code /ctp <message>} — the paid broadcast that invites the whole server to come to you.
 *
 * <p>The same command carries the hidden sub-command the broadcast button runs:
 * {@code /ctp tp <player>}. It is only recognised when there are exactly two arguments and the
 * first one is {@code tp}, otherwise a player asking "tp me somewhere" would lose their message to
 * the button handler. Reaching this sub-command by hand is harmless: it does exactly what clicking
 * the button does, including the cooldown.</p>
 */
public class CtpCommand implements CommandExecutor {

    private final CtpManager ctpManager;

    public CtpCommand(@NotNull CtpManager ctpManager) {
        this.ctpManager = ctpManager;
    }

    @Override
    public boolean onCommand(@NotNull CommandSender sender, @NotNull Command command,
                             @NotNull String label, @NotNull String[] args) {
        if (!(sender instanceof Player player)) {
            MessageUtil.send(sender, "player-only");
            return true;
        }
        if (args.length == 0) {
            ctpManager.sendUsage(player);
            return true;
        }
        if (args.length == 2 && args[0].equalsIgnoreCase("tp") && isBroadcastId(args[1])) {
            ctpManager.handleClick(player, args[1]);
            return true;
        }
        ctpManager.send(player, String.join(" ", args));
        return true;
    }

    /**
     * 广播点击命令携带的 32 位十六进制 ID；只有符合该格式才当作点击回调，
     * 避免玩家发送以 "tp " 开头的普通广播消息时被误解析。
     */
    private boolean isBroadcastId(@NotNull String value) {
        if (value.length() != 32) {
            return false;
        }
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            boolean hex = (c >= '0' && c <= '9') || (c >= 'a' && c <= 'f') || (c >= 'A' && c <= 'F');
            if (!hex) {
                return false;
            }
        }
        return true;
    }
}
