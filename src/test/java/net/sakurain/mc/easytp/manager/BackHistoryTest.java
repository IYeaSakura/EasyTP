package net.sakurain.mc.easytp.manager;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The rules behind {@code /back}.
 *
 * <p>{@link BackHistory} deliberately holds no Bukkit type, so these cases run without a server:
 * which point wins, when the death spot is dropped, and that two players never share state.</p>
 */
class BackHistoryTest {

    private static final UUID PLAYER = UUID.randomUUID();
    private static final UUID OTHER = UUID.randomUUID();

    private static final BackPoint ORIGIN = new BackPoint("world", 1.5, 64.0, -3.25, 90f, 12f);
    private static final BackPoint DEATH = new BackPoint("world_nether", 10.0, 30.0, 10.0, 0f, 0f);

    private BackHistory history;

    @BeforeEach
    void setUp() {
        history = new BackHistory();
    }

    @Test
    @DisplayName("没有记录时没有可返回的位置")
    void resolvesNothingWithoutHistory() {
        assertNull(history.resolve(PLAYER));
    }

    @Test
    @DisplayName("取回传送前的位置")
    void resolvesOrigin() {
        history.recordOrigin(PLAYER, ORIGIN);

        BackHistory.Target target = history.resolve(PLAYER);

        assertNotNull(target);
        assertEquals(ORIGIN, target.point());
        assertFalse(target.fromDeath());
    }

    @Test
    @DisplayName("死亡位置优先于传送前的位置")
    void deathWinsOverOrigin() {
        history.recordOrigin(PLAYER, ORIGIN);
        history.recordDeath(PLAYER, DEATH);

        BackHistory.Target target = history.resolve(PLAYER);

        assertNotNull(target);
        assertEquals(DEATH, target.point());
        assertTrue(target.fromDeath());
    }

    @Test
    @DisplayName("传送会清掉死亡位置，但保留传送前的位置")
    void clearingDeathKeepsOrigin() {
        history.recordOrigin(PLAYER, ORIGIN);
        history.recordDeath(PLAYER, DEATH);

        history.clearDeath(PLAYER);

        BackHistory.Target target = history.resolve(PLAYER);
        assertNotNull(target);
        assertEquals(ORIGIN, target.point());
        assertFalse(target.fromDeath());
    }

    @Test
    @DisplayName("玩家之间互不干扰")
    void keepsPlayersApart() {
        history.recordOrigin(PLAYER, ORIGIN);
        history.recordDeath(PLAYER, DEATH);

        assertNull(history.resolve(OTHER));
    }

    @Test
    @DisplayName("离开服务器后记录被清空")
    void clearRemovesEverything() {
        history.recordOrigin(PLAYER, ORIGIN);
        history.recordDeath(PLAYER, DEATH);

        history.clear(PLAYER);

        assertNull(history.resolve(PLAYER));
    }
}
