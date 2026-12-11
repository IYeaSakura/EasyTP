package net.sakurain.mc.easytp.util;

import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Pins the precedence used when a locale file on disk is older than the jar.
 *
 * <p>A locale file is copied to the plugin folder once and never overwritten, so a server upgraded
 * from an older build keeps a copy that lacks every key added since. The loader used to fall from
 * that stale copy straight to English, which is how a Chinese home menu ended up with an English
 * "Buy a home slot" button. The middle layer - the bundled file of the same locale - is what keeps
 * the language consistent, and this test is the only thing stopping it from being dropped again.</p>
 */
class MessageLayeringTest {

    @Test
    void bundledLocaleWinsOverEnglish() {
        Map<String, String> english = map("home-gui-buy", "Buy a home slot", "home-set", "Home set");
        Map<String, String> bundled = map("home-gui-buy", "购买家上限");

        Map<String, String> merged = MessageUtil.mergeLayers(english, bundled, null);

        assertEquals("购买家上限", merged.get("home-gui-buy"),
                "a key present in the bundled locale file must not fall back to English");
        assertEquals("Home set", merged.get("home-set"),
                "a key the bundled locale file lacks still needs the English text");
    }

    @Test
    void staleDiskFileDoesNotRevertToEnglish() {
        // The exact shape of the reported bug: the disk copy predates the buy button entirely.
        Map<String, String> english = map("home-gui-buy", "Buy a home slot", "home-title", "Your homes");
        Map<String, String> bundled = map("home-gui-buy", "购买家上限", "home-title", "你的家");
        Map<String, String> onDisk = map("home-title", "你的家");

        Map<String, String> merged = MessageUtil.mergeLayers(english, bundled, onDisk);

        assertEquals("购买家上限", merged.get("home-gui-buy"),
                "a key missing from the stale disk file must come from the bundled locale, not English");
    }

    @Test
    void diskEditsWinOverEverything() {
        Map<String, String> english = map("home-gui-buy", "Buy a home slot");
        Map<String, String> bundled = map("home-gui-buy", "购买家上限");
        Map<String, String> onDisk = map("home-gui-buy", "花钱买家");

        Map<String, String> merged = MessageUtil.mergeLayers(english, bundled, onDisk);

        assertEquals("花钱买家", merged.get("home-gui-buy"),
                "the operator's own text must survive an upgrade");
    }

    @Test
    void keysOnlyOnDiskAreKept() {
        Map<String, String> english = map("home-set", "Home set");
        Map<String, String> onDisk = map("my-own-key", "自定义");

        Map<String, String> merged = MessageUtil.mergeLayers(english, null, onDisk);

        assertEquals("自定义", merged.get("my-own-key"));
        assertEquals("Home set", merged.get("home-set"));
    }

    @Test
    void englishAloneCoversAnUnknownLocale() {
        Map<String, String> english = map("home-set", "Home set");

        Map<String, String> merged = MessageUtil.mergeLayers(english, null, null);

        assertEquals(map("home-set", "Home set"), merged,
                "with no locale file at all, every key must still render as a sentence");
    }

    private static Map<String, String> map(String... pairs) {
        Map<String, String> result = new LinkedHashMap<>();
        for (int i = 0; i + 1 < pairs.length; i += 2) {
            result.put(pairs[i], pairs[i + 1]);
        }
        return result;
    }
}
