package net.sakurain.mc.easytp.integration;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Covers the arithmetic in {@link ClaimCellIndex}, which is the part of the claim integration that
 * can be tested without a server: the grid rasterisation, the padding, negative coordinates and the
 * guard against a corrupt rectangle.
 */
class ClaimCellIndexTest {

    private static final int CELL = 32;

    @Test
    void emptyIndexClaimsNothing() {
        ClaimCellIndex index = ClaimCellIndex.empty(CELL);
        assertFalse(index.contains("world", 0, 0));
        assertFalse(index.contains("world", -1000, 5000));
        assertEquals(0, index.cellCount());
    }

    @Test
    void singleClaimCoversItsOwnCellsOnly() {
        ClaimCellIndex.Builder builder = ClaimCellIndex.builder(CELL);
        builder.add("world", 0, 0, 31, 31, 0);
        ClaimCellIndex index = builder.build();

        assertTrue(index.contains("world", 0, 0));
        assertTrue(index.contains("world", 31, 31));
        assertTrue(index.contains("world", 15, 15));
        // One block past the claim lands in the next cell, which was not marked.
        assertFalse(index.contains("world", 32, 32));
        assertFalse(index.contains("world", 0, 32));
        assertEquals(1, index.cellCount());
    }

    @Test
    void claimSpanningCellsMarksEveryCellItTouches() {
        ClaimCellIndex.Builder builder = ClaimCellIndex.builder(CELL);
        // 0..64 touches cells 0, 1 and 2 on both axes: 3 x 3. Because a cell is 32 blocks wide,
        // the marked area ends up covering 0..95 — coarser than the claim, never smaller.
        builder.add("world", 0, 0, 64, 64, 0);
        ClaimCellIndex index = builder.build();

        assertTrue(index.contains("world", 64, 64));
        assertTrue(index.contains("world", 95, 95));
        assertFalse(index.contains("world", 96, 96));
        assertEquals(9, index.cellCount());
    }

    @Test
    void paddingInflatesTheClaim() {
        ClaimCellIndex.Builder builder = ClaimCellIndex.builder(CELL);
        builder.add("world", 100, 100, 131, 131, 32);
        ClaimCellIndex index = builder.build();

        // The claim starts at 100; 32 blocks of padding reaches 68, which is inside the grid.
        assertTrue(index.contains("world", 68, 68));
        assertTrue(index.contains("world", 99, 99));
        // Cell 1 covers 32..63, below the padded rectangle.
        assertFalse(index.contains("world", 63, 63));

        ClaimCellIndex.Builder unpadded = ClaimCellIndex.builder(CELL);
        unpadded.add("world", 100, 100, 131, 131, 0);
        assertTrue(unpadded.build().cellCount() < index.cellCount());
    }

    @Test
    void negativeCoordinatesAreHandled() {
        ClaimCellIndex.Builder builder = ClaimCellIndex.builder(CELL);
        builder.add("world", -100, -100, -70, -70, 0);
        ClaimCellIndex index = builder.build();

        // Cells -4 and -3 are marked, which covers blocks -128..-65.
        assertTrue(index.contains("world", -100, -100));
        assertTrue(index.contains("world", -70, -70));
        assertTrue(index.contains("world", -128, -128));
        assertFalse(index.contains("world", -64, -64));
        assertFalse(index.contains("world", -129, -129));
    }

    @Test
    void worldsAreIsolated() {
        ClaimCellIndex.Builder builder = ClaimCellIndex.builder(CELL);
        builder.add("world", 0, 0, 31, 31, 0);
        ClaimCellIndex index = builder.build();

        assertTrue(index.contains("world", 0, 0));
        assertFalse(index.contains("world_nether", 0, 0));
    }

    @Test
    void implausiblyLargeClaimIsSkipped() {
        ClaimCellIndex.Builder builder = ClaimCellIndex.builder(CELL);
        // A whole-world rectangle would be ~1.8 million cells per axis.
        builder.add("world", -30_000_000, -30_000_000, 30_000_000, 30_000_000, 0);
        ClaimCellIndex index = builder.build();

        assertEquals(1, builder.skippedClaims());
        assertEquals(0, index.cellCount());
        assertFalse(index.contains("world", 0, 0));
    }

    @Test
    void overlappingClaimsDoNotDuplicateCells() {
        ClaimCellIndex.Builder builder = ClaimCellIndex.builder(CELL);
        builder.add("world", 0, 0, 31, 31, 0);
        builder.add("world", 16, 16, 47, 47, 0);
        ClaimCellIndex index = builder.build();

        assertTrue(index.contains("world", 16, 16));
        assertTrue(index.contains("world", 47, 47));
        assertEquals(4, index.cellCount());
    }
}
