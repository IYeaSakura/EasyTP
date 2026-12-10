package net.sakurain.mc.easytp.util;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Guards the player-facing language files against the two failures a YAML file cannot catch.
 *
 * <p>A key that is used in code but missing from a file is not a compile error: it renders as the
 * key itself, so the player sees {@code home-set} instead of a sentence. A translation that drops
 * a placeholder such as {@code <z>} is just as bad: the sentence still renders, but the coordinate
 * is gone.</p>
 *
 * <p>The console templates have their own guard in {@code ConsoleLogKeysTest}; this one covers the
 * message files, which are the ones an operator may edit on disk.</p>
 */
class MessageKeysTest {

    private static final Path LANG = Path.of("src/main/resources/lang");
    private static final Path SOURCES = Path.of("src/main/java");

    /** Message keys sit at two spaces under the {@code messages} section. */
    private static final Pattern KEY = Pattern.compile("^ {2}([a-z0-9_-]+):");

    /**
     * Literal keys passed to the message helpers.
     *
     * <p>Only literal arguments are matched; a key chosen by a ternary or built at runtime is not
     * visible here and is therefore not checked. That is a gap, but the parity test below covers
     * those keys from the other side: every key in the file has to exist in both locales.</p>
     */
    private static final Pattern MESSAGE_CALL = Pattern.compile(
            "MessageUtil\\.(?:send|sendComponent|parse|parseNoPrefix|getRaw)\\(\\s*\"([a-z0-9_-]+)\"");

    /** MiniMessage tags that only carry styling, never data. */
    private static final Set<String> STYLE_TAGS = Set.of(
            "black", "dark_blue", "dark_green", "dark_aqua", "dark_red", "dark_purple",
            "gold", "gray", "grey", "dark_gray", "dark_grey", "blue", "green", "aqua",
            "red", "light_purple", "yellow", "white", "bold", "italic", "underlined",
            "strikethrough", "obfuscated", "reset", "newline");

    private static final Pattern TAG = Pattern.compile("<([a-zA-Z_][a-zA-Z0-9_]*)>");

    @Test
    void bothLocaleFilesDefineTheSameKeys() {
        Map<String, String> english = read("messages_en.yml");
        Map<String, String> chinese = read("messages_zh.yml");

        assertEquals(english.keySet(), chinese.keySet(),
                "messages_en.yml and messages_zh.yml must expose the same keys");
    }

    @Test
    void translationsKeepThePlaceholdersOfTheEnglishOriginal() {
        Map<String, String> english = read("messages_en.yml");
        Map<String, String> chinese = read("messages_zh.yml");

        for (Map.Entry<String, String> entry : english.entrySet()) {
            String translated = chinese.get(entry.getKey());
            if (translated == null) {
                continue;
            }
            Set<String> required = placeholders(entry.getValue());
            Set<String> present = placeholders(translated);
            assertTrue(present.containsAll(required),
                    "placeholder mismatch for messages." + entry.getKey()
                            + " — the translation is missing " + difference(required, present));
        }
    }

    @Test
    void everyKeyReferencedInSourceExists() {
        Map<String, String> english = read("messages_en.yml");
        Set<String> referenced = referencedKeys();

        assertTrue(!referenced.isEmpty(), "the source scan found no message keys — the regex is stale");
        Set<String> missing = new LinkedHashSet<>(referenced);
        missing.removeAll(english.keySet());
        assertEquals(Set.of(), missing, "message keys used in code but absent from messages_en.yml");
    }

    /**
     * Collect every message key the Java sources ask for.
     */
    private static Set<String> referencedKeys() {
        Set<String> keys = new LinkedHashSet<>();
        try (Stream<Path> files = Files.walk(SOURCES)) {
            files.filter(path -> path.toString().endsWith(".java")).forEach(path -> {
                String source = readFile(path);
                Matcher matcher = MESSAGE_CALL.matcher(source);
                while (matcher.find()) {
                    keys.add(matcher.group(1));
                }
            });
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return keys;
    }

    /** Key to raw template, in file order. */
    private static Map<String, String> read(String fileName) {
        String text = readFile(LANG.resolve(fileName));
        Map<String, String> entries = new LinkedHashMap<>();
        for (String line : text.split("\n")) {
            Matcher matcher = KEY.matcher(line);
            if (matcher.find()) {
                entries.put(matcher.group(1), line);
            }
        }
        return entries;
    }

    /**
     * The MiniMessage tags of a template that carry data rather than styling.
     */
    private static Set<String> placeholders(String template) {
        Set<String> tags = new LinkedHashSet<>();
        Matcher matcher = TAG.matcher(template);
        while (matcher.find()) {
            String tag = matcher.group(1);
            if (!STYLE_TAGS.contains(tag.toLowerCase())) {
                tags.add(tag);
            }
        }
        return tags;
    }

    private static String difference(Set<String> required, Set<String> present) {
        Set<String> missing = new LinkedHashSet<>(required);
        missing.removeAll(present);
        return String.join(", ", missing);
    }

    private static String readFile(Path path) {
        try {
            return Files.readString(path, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
