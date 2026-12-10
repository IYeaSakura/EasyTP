package net.sakurain.mc.easytp.migration;

import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Tests for turning the world references of an EssentialsX file into a world name.
 *
 * <p>EssentialsX wrote the world name before 2.20 and the world UUID from 2.20 on, so the lookup
 * has to accept both — and it has to know which worlds are actually loaded, because a home in a
 * deleted world is a home nobody can reach.</p>
 */
class WorldIndexTest {

    private static final UUID OVERWORLD = UUID.fromString("069a79f4-44e9-4726-a5be-fca90e38aaf5");
    private static final UUID NETHER = UUID.fromString("2b0a5b47-4a0e-4a0e-8a0e-5b47a0e4a0e4");

    private static WorldIndex index() {
        Map<UUID, String> byUuid = new HashMap<>();
        byUuid.put(OVERWORLD, "world");
        byUuid.put(NETHER, "world_nether");
        return WorldIndex.of(byUuid, List.of("world", "world_nether"));
    }

    @Test
    void resolvesAWorldUuid() {
        assertEquals(Optional.of("world"), index().resolve(List.of(OVERWORLD.toString())));
    }

    @Test
    void resolvesAWorldName() {
        assertEquals(Optional.of("world"), index().resolve(List.of("world")));
    }

    @Test
    void resolvesAWorldNameRegardlessOfItsCase() {
        assertEquals(Optional.of("world_nether"), index().resolve(List.of("WORLD_NETHER")));
    }

    @Test
    void fallsBackToTheSecondReferenceWhenTheFirstIsUnknown() {
        // A world that was renamed after the home was set: the UUID is unknown, the name still is.
        List<String> refs = List.of("11111111-2222-3333-4444-555555555555", "world");

        assertEquals(Optional.of("world"), index().resolve(refs));
    }

    @Test
    void reportsAWorldThatIsNotLoaded() {
        assertEquals(Optional.empty(), index().resolve(List.of("world_the_end")));
        assertEquals(Optional.empty(), index().resolve(List.of("11111111-2222-3333-4444-555555555555")));
    }

    @Test
    void reportsNothingForAnEmptyReference() {
        assertEquals(Optional.empty(), index().resolve(List.of("")));
        assertEquals(Optional.empty(), index().resolve(List.of()));
    }

    @Test
    void knowsWhichWorldsAreLoaded() {
        assertTrue(index().contains("world"));
        assertFalse(index().contains("world_the_end"));
    }
}
