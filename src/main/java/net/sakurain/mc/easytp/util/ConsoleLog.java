package net.sakurain.mc.easytp.util;

import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.plugin.java.JavaPlugin;
import org.jetbrains.annotations.NotNull;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Console output in the language selected by {@code language}.
 *
 * <p>Until this class existed, every console line was a hard-coded English string with the values
 * concatenated on the spot. That is fine for an English-only plugin, but it meant a Chinese server
 * owner read Chinese player messages and English diagnostics in the same log file. Lines now go
 * through a template looked up in {@code lang/console_<locale>.yml}, so switching {@code language}
 * switches the whole plugin, not just what players see.</p>
 *
 * <p>Three things are deliberately <em>not</em> translated:</p>
 * <ul>
 *   <li>{@code [RTP-PERF]} — a {@code key=value} record, documented field by field and parsed with
 *       {@code grep}/{@code awk} in bug reports. Translating its labels would break every existing
 *       search.</li>
 *   <li>The {@code key=value} lines of the periodic {@code [DEBUG][rtp]} summary, for the same
 *       reason.</li>
 *   <li>Exception messages and stack traces, which belong to the JDK and the server.</li>
 * </ul>
 *
 * <p>Templates are read from the plugin JAR only. They are not copied to the data folder: unlike
 * {@code messages_*.yml}, which a server owner may legitimately want to reword, console text is a
 * developer surface, and a stale copy on disk would silently hide new keys added by an update.</p>
 */
public final class ConsoleLog {

    private static final String PREFIX = "console.";
    private static final String DEFAULT_LOCALE = "en";

    private static final Map<String, String> TEMPLATES = new ConcurrentHashMap<>();
    private static final Set<String> REPORTED_MISSING = ConcurrentHashMap.newKeySet();

    private static volatile Logger logger = Logger.getLogger("EasyTP");
    private static volatile String locale = DEFAULT_LOCALE;

    private ConsoleLog() {
        // utility class
    }

    /**
     * Resolve the templates for a locale: English first, then the selected locale on top, so a key
     * that has not been translated yet still renders as English instead of as its own key.
     *
     * @param plugin the plugin instance, used to read the bundled resources
     * @param newLocale the locale code, e.g. {@code en} or {@code zh}
     */
    public static void load(@NotNull JavaPlugin plugin, @NotNull String newLocale) {
        load(plugin.getClass().getClassLoader(), plugin.getLogger(), newLocale);
    }

    /**
     * Same as {@link #load(JavaPlugin, String)}, but from an explicit class loader.
     *
     * <p>Exists so the storage tests can load the real templates without a server: they only have
     * the compiled resources on their class path, and would otherwise render every line as its key.</p>
     *
     * @param loader    class loader that can see {@code lang/console_<locale>.yml}
     * @param log       where to report a missing or unreadable file
     * @param newLocale the locale code
     */
    public static void load(@NotNull ClassLoader loader, @NotNull Logger log, @NotNull String newLocale) {
        logger = log;
        locale = newLocale;

        Map<String, String> resolved = new LinkedHashMap<>();
        readBundled(loader, DEFAULT_LOCALE, resolved);
        if (!DEFAULT_LOCALE.equals(newLocale)) {
            if (!readBundled(loader, newLocale, resolved)) {
                logger.warning("[EasyTP] lang/console_" + newLocale
                        + ".yml is missing from the JAR; console messages fall back to English.");
            }
        }

        TEMPLATES.clear();
        TEMPLATES.putAll(resolved);
        REPORTED_MISSING.clear();
    }

    /**
     * Read one bundled console file into {@code target}.
     *
     * @return {@code true} when the file existed and was readable
     */
    private static boolean readBundled(@NotNull ClassLoader loader, @NotNull String fileLocale,
                                       @NotNull Map<String, String> target) {
        String resourcePath = "lang/console_" + fileLocale + ".yml";
        InputStream resource = loader.getResourceAsStream(resourcePath);
        if (resource == null) {
            return false;
        }
        try (InputStreamReader reader = new InputStreamReader(resource, StandardCharsets.UTF_8)) {
            FileConfiguration config = YamlConfiguration.loadConfiguration(reader);
            if (config.isConfigurationSection("console")) {
                for (String key : config.getConfigurationSection("console").getKeys(true)) {
                    if (config.isString(PREFIX + key)) {
                        target.put(key, config.getString(PREFIX + key, key));
                    }
                }
            }
            return true;
        } catch (IOException e) {
            logger.log(Level.WARNING, "[EasyTP] Could not read " + resourcePath + ": " + e.getMessage());
            return false;
        }
    }

    /**
     * Render a template with {@link String#format} semantics.
     *
     * @param key  the key inside the {@code console} section, e.g. {@code storage.save-failed}
     * @param args formatter arguments
     * @return the rendered line, or the key itself when it is missing
     */
    @NotNull
    public static String format(@NotNull String key, @NotNull Object... args) {
        String template = TEMPLATES.get(key);
        if (template == null) {
            reportMissing(key);
            return key;
        }
        if (args.length == 0) {
            return template;
        }
        try {
            return String.format(Locale.ROOT, template, args);
        } catch (RuntimeException e) {
            // Console output must never take down the caller — this runs inside the RTP pipeline.
            return template + " [log format error: " + e.getMessage() + "]";
        }
    }

    public static void info(@NotNull String key, @NotNull Object... args) {
        logger.info(format(key, args));
    }

    public static void warn(@NotNull String key, @NotNull Object... args) {
        logger.warning(format(key, args));
    }

    public static void severe(@NotNull String key, @NotNull Object... args) {
        logger.severe(format(key, args));
    }

    /**
     * The locale currently in use, for callers that want to pass it on.
     *
     * @return the locale code
     */
    @NotNull
    public static String locale() {
        return locale;
    }

    /**
     * Report a missing key once per load. A missing key is a bug in the plugin, not in the server's
     * configuration, so the note is English and prefixed so it can be quoted in an issue report.
     */
    private static void reportMissing(@NotNull String key) {
        if (REPORTED_MISSING.add(key)) {
            logger.warning("[EasyTP] Missing console message key '" + key
                    + "'; the key text is used instead. This is a plugin bug.");
        }
    }
}
