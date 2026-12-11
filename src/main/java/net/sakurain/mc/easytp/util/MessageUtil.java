package net.sakurain.mc.easytp.util;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;
import net.sakurain.mc.easytp.EasyTPPlugin;
import org.bukkit.World;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.configuration.file.YamlConfiguration;
import org.jetbrains.annotations.NotNull;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Message utility that loads localized MiniMessage strings from language files.
 */
public final class MessageUtil {

    private static final MiniMessage MINI_MESSAGE = MiniMessage.miniMessage();
    private static final Map<String, String> MESSAGES = new HashMap<>();
    private static final String DEFAULT_LOCALE = "en";
    private static String prefix = "";

    private MessageUtil() {
        // utility class
    }

    /**
     * Load messages for the configured locale.
     *
     * <p>The three sources are layered, and later layers win:</p>
     * <ol>
     *   <li>the English file bundled in the jar, so no key can ever render as its raw name;</li>
     *   <li>the <em>same-locale</em> file bundled in the jar;</li>
     *   <li>the file on disk, which holds the operator's edits.</li>
     * </ol>
     *
     * <p>Step 2 is what makes upgrades behave. A locale file is copied to the plugin folder once and
     * never overwritten, so a server that has been running since an older version keeps a stale copy
     * that lacks every key added since. Falling straight from that stale copy to English would show
     * a Chinese GUI with an English button; falling to the bundled file of the same locale keeps the
     * language consistent, and only genuinely untranslated keys end up English.</p>
     *
     * @param plugin the plugin instance
     * @param locale the locale code, e.g. "en" or "zh"
     */
    public static void load(@NotNull EasyTPPlugin plugin, @NotNull String locale) {
        MESSAGES.clear();

        File langFolder = new File(plugin.getDataFolder(), "lang");
        if (!langFolder.exists()) {
            langFolder.mkdirs();
        }

        String fileName = "messages_" + locale + ".yml";
        File localeFile = new File(langFolder, fileName);

        // Copy from the jar on first run, so there is a file to edit.
        if (!localeFile.exists() && plugin.getResource("lang/" + fileName) != null) {
            plugin.saveResource("lang/" + fileName, false);
        }

        FileConfiguration onDisk = localeFile.exists()
                ? YamlConfiguration.loadConfiguration(localeFile)
                : null;
        FileConfiguration bundled = loadDefaultFromJar(plugin, locale);
        FileConfiguration english = DEFAULT_LOCALE.equals(locale)
                ? bundled
                : loadDefaultFromJar(plugin, DEFAULT_LOCALE);

        Map<String, String> englishMessages = new LinkedHashMap<>();
        collectMessages(english, englishMessages);
        Map<String, String> bundledMessages = new LinkedHashMap<>();
        collectMessages(bundled, bundledMessages);
        Map<String, String> diskMessages = new LinkedHashMap<>();
        collectMessages(onDisk, diskMessages);

        Map<String, String> merged = mergeLayers(englishMessages, bundledMessages, diskMessages);

        prefix = merged.getOrDefault("prefix", "");
        MESSAGES.putAll(merged);

        reportStaleLocaleFile(fileName, bundledMessages, diskMessages);
    }

    /**
     * Layer the three message sources, lowest priority first.
     *
     * <p>Separated from {@link #load(EasyTPPlugin, String)} so the precedence can be tested without a
     * running server — the precedence is the whole fix, and a regression here is invisible until a
     * player sees a half-translated menu.</p>
     *
     * @param english messages from the jar's English file, never {@code null}
     * @param bundled messages from the jar's same-locale file, may be {@code null}
     * @param onDisk  messages from the plugin folder, may be {@code null}
     * @return the merged messages, never {@code null}
     */
    @NotNull
    static Map<String, String> mergeLayers(@NotNull Map<String, String> english,
                                           @org.jetbrains.annotations.Nullable Map<String, String> bundled,
                                           @org.jetbrains.annotations.Nullable Map<String, String> onDisk) {
        Map<String, String> merged = new LinkedHashMap<>(english);
        if (bundled != null) {
            merged.putAll(bundled);
        }
        if (onDisk != null) {
            merged.putAll(onDisk);
        }
        return merged;
    }

    /**
     * Copy every string leaf of the {@code messages} section into {@code target}, overwriting what
     * earlier layers put there.
     */
    private static void collectMessages(@org.jetbrains.annotations.Nullable FileConfiguration source,
                                        @NotNull Map<String, String> target) {
        if (source == null || !source.isConfigurationSection("messages")) {
            return;
        }
        ConfigurationSection section = source.getConfigurationSection("messages");
        if (section == null) {
            return;
        }
        for (String key : section.getKeys(true)) {
            if (section.isString(key)) {
                target.put(key, section.getString(key, ""));
            }
        }
    }

    /**
     * Tell the operator when the on-disk file predates the jar, because the missing keys are then
     * supplied by the bundled file and cannot be edited without adding them by hand.
     */
    private static void reportStaleLocaleFile(@NotNull String fileName,
                                              @NotNull Map<String, String> bundled,
                                              @NotNull Map<String, String> onDisk) {
        if (bundled.isEmpty() || onDisk.isEmpty()) {
            return;
        }
        int missing = 0;
        for (String key : bundled.keySet()) {
            if (!onDisk.containsKey(key)) {
                missing++;
            }
        }
        if (missing > 0) {
            ConsoleLog.info("config.lang-keys-filled", fileName, missing);
        }
    }

    /**
     * Load a default language file directly from the plugin jar.
     *
     * @param plugin the plugin instance
     * @param locale the locale code
     * @return the file configuration, or null if not found
     */
    @org.jetbrains.annotations.Nullable
    private static FileConfiguration loadDefaultFromJar(@NotNull EasyTPPlugin plugin, @NotNull String locale) {
        String fileName = "lang/messages_" + locale + ".yml";
        InputStream resource = plugin.getResource(fileName);
        if (resource == null) {
            return null;
        }
        try (InputStreamReader reader = new InputStreamReader(resource, StandardCharsets.UTF_8)) {
            return YamlConfiguration.loadConfiguration(reader);
        } catch (IOException e) {
            ConsoleLog.warn("config.lang-read-failed", fileName, e.getMessage());
            return null;
        }
    }

    @NotNull
    public static String getRaw(@NotNull String key) {
        return MESSAGES.getOrDefault(key, key);
    }

    public static void send(@NotNull CommandSender sender, @NotNull String key, @NotNull TagResolver... resolvers) {
        String raw = getRaw(key);
        if (raw.isEmpty()) {
            return;
        }
        sender.sendMessage(MINI_MESSAGE.deserialize(prefix + raw, resolvers));
    }

    public static void send(@NotNull CommandSender sender, @NotNull String key, @NotNull String playerName) {
        send(sender, key, Placeholder.unparsed("player", playerName));
    }

    public static void send(@NotNull CommandSender sender, @NotNull String key, int value) {
        send(sender, key, Placeholder.unparsed("seconds", String.valueOf(value)));
    }

    public static void sendComponent(@NotNull CommandSender sender, @NotNull Component component) {
        sender.sendMessage(component);
    }

    @NotNull
    public static Component parse(@NotNull String key, @NotNull TagResolver... resolvers) {
        return MINI_MESSAGE.deserialize(prefix + getRaw(key), resolvers);
    }

    /**
     * Parse a raw MiniMessage string without adding the configured prefix.
     *
     * @param raw       the raw MiniMessage string
     * @param resolvers optional tag resolvers
     * @return the parsed component
     */
    @NotNull
    public static Component parseRaw(@NotNull String raw, @NotNull TagResolver... resolvers) {
        return MINI_MESSAGE.deserialize(raw, resolvers);
    }

    /**
     * Parse a message key without adding the configured prefix.
     * Useful for inventory titles and item names.
     *
     * @param key       the message key
     * @param resolvers optional tag resolvers
     * @return the parsed component
     */
    @NotNull
    public static Component parseNoPrefix(@NotNull String key, @NotNull TagResolver... resolvers) {
        return MINI_MESSAGE.deserialize(getRaw(key), resolvers);
    }

    @NotNull
    public static TagResolver.Single coord(@NotNull String name, double value) {
        return Placeholder.unparsed(name, String.valueOf(Math.round(value)));
    }

    /**
     * Localized display name for a world environment, as a component so it can be embedded in
     * another message with {@link Placeholder#component(String, Component)}.
     *
     * <p>The values in the language files are deliberately plain text (no colour tags): the
     * surrounding message template decides how the name is styled.</p>
     *
     * @param environment the world environment
     * @return the localized dimension name, or the enum name for custom environments
     */
    @NotNull
    public static Component dimensionName(@NotNull World.Environment environment) {
        String key = switch (environment) {
            case NORMAL -> "dimension-overworld";
            case NETHER -> "dimension-nether";
            case THE_END -> "dimension-the-end";
            default -> null;
        };
        if (key == null) {
            return Component.text(environment.name());
        }
        return parseNoPrefix(key);
    }
}
