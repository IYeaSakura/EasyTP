package net.sakurain.mc.easytp.util;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Guards the console templates against the two failures a YAML file cannot catch on its own.
 *
 * <p>A key that is used in code but missing from a file is not a compile error: it renders as the
 * key itself, which looks like a broken console line and nothing else. A translation that drops a
 * {@code %s} is worse — {@link String#format} throws, and the line is emitted from inside the RTP
 * pipeline. Both are cheap to assert here and expensive to notice in production.</p>
 */
class ConsoleLogKeysTest {

    private static final Path LANG = Path.of("src/main/resources/lang");
    private static final Path SOURCES = Path.of("src/main/java");

    /** Section headers sit at two spaces, leaf keys at four. */
    private static final Pattern SECTION = Pattern.compile("^ {2}([a-z][a-z0-9-]*):");
    private static final Pattern LEAF = Pattern.compile("^ {4}([a-z][a-z0-9-]*):");

    private static final Pattern CONSOLE_CALL =
            Pattern.compile("ConsoleLog\\.(?:info|warn|severe|format)\\(\\s*\"([a-z][a-z0-9.-]+)\"");

    private static final Pattern DEBUG_CALL =
            Pattern.compile("DebugLog\\.log\\(\\s*\"[^\"]*\",\\s*\"([a-z][a-z0-9.-]+)\"");

    private static final Pattern PLACEHOLDER =
            Pattern.compile("%(?:\\d+\\$)?[-#+ 0,(]*\\d*(?:\\.\\d+)?[a-zA-Z]");

    @Test
    void bothLocaleFilesDefineTheSameKeys() {
        Map<String, String> english = read("console_en.yml");
        Map<String, String> chinese = read("console_zh.yml");

        assertEquals(english.keySet(), chinese.keySet(),
                "console_en.yml and console_zh.yml must expose the same keys");
    }

    @Test
    void translationsKeepThePlaceholdersOfTheEnglishOriginal() {
        Map<String, String> english = read("console_en.yml");
        Map<String, String> chinese = read("console_zh.yml");

        for (Map.Entry<String, String> entry : english.entrySet()) {
            String translated = chinese.get(entry.getKey());
            if (translated == null) {
                continue;
            }
            assertEquals(placeholders(entry.getValue()), placeholders(translated),
                    "placeholder mismatch for console." + entry.getKey()
                            + " — a dropped %s makes String.format throw at runtime");
        }
    }

    @Test
    void everyKeyReferencedInSourceExists() {
        Map<String, String> english = read("console_en.yml");
        Set<String> referenced = referencedKeys();

        assertTrue(!referenced.isEmpty(), "the source scan found no console keys — the regex is stale");
        Set<String> missing = new LinkedHashSet<>(referenced);
        missing.removeAll(english.keySet());
        assertEquals(Set.of(), missing, "console keys used in code but absent from console_en.yml");
    }

    @Test
    void everyDefinedKeyIsUsedSomewhere() {
        Set<String> referenced = referencedKeys();
        Set<String> unused = new LinkedHashSet<>(read("console_en.yml").keySet());
        unused.removeAll(referenced);

        assertEquals(Set.of(), unused, "console keys defined but never used");
    }

    /**
     * Collect every template key the Java sources ask for. Keys contain dots
     * ({@code storage.save-failed}); the key=value metric lines passed to {@code DebugLog.metric}
     * contain spaces and are therefore not matched.
     */
    private static Set<String> referencedKeys() {
        Set<String> keys = new LinkedHashSet<>();
        try (Stream<Path> files = Files.walk(SOURCES)) {
            files.filter(path -> path.toString().endsWith(".java")).forEach(path -> {
                String source = readFile(path);
                collect(CONSOLE_CALL, source, keys);
                collect(DEBUG_CALL, source, keys);
            });
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return keys;
    }

    private static void collect(Pattern pattern, String source, Set<String> keys) {
        Matcher matcher = pattern.matcher(source);
        while (matcher.find()) {
            keys.add(matcher.group(1));
        }
    }

    /** Key to raw template, in file order, with the section prefixed back onto the leaf name. */
    private static Map<String, String> read(String fileName) {
        String text = readFile(LANG.resolve(fileName));
        Map<String, String> entries = new LinkedHashMap<>();
        String section = null;
        String current = null;
        for (String line : text.split("\n")) {
            Matcher header = SECTION.matcher(line);
            if (header.find()) {
                section = header.group(1);
                current = null;
                continue;
            }
            Matcher leaf = LEAF.matcher(line);
            if (leaf.find() && section != null) {
                current = section + "." + leaf.group(1);
                entries.put(current, line);
                continue;
            }
            // A value may wrap onto a continuation line; join it so a placeholder cannot hide there.
            if (current != null && line.startsWith("      ") && !line.trim().isEmpty()) {
                entries.merge(current, line, String::concat);
            } else {
                current = null;
            }
        }
        return entries;
    }

    private static String readFile(Path path) {
        try {
            return Files.readString(path, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /**
     * The conversion characters of a template, in order. Comparing the sequence rather than the
     * count also catches a translation that turns a {@code %d} into a {@code %s} or swaps a number
     * for a string — both throw at runtime, and the order is what {@link String#format} binds to.
     */
    private static List<String> placeholders(String template) {
        List<String> conversions = new ArrayList<>();
        Matcher matcher = PLACEHOLDER.matcher(template);
        while (matcher.find()) {
            String spec = matcher.group();
            conversions.add(spec.substring(spec.length() - 1));
        }
        return conversions;
    }
}
