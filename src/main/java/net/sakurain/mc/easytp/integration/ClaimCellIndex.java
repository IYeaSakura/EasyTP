package net.sakurain.mc.easytp.integration;

import org.jetbrains.annotations.NotNull;

import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/**
 * A coarse, immutable "is this column claimed?" map, built once and then queried without
 * allocation.
 *
 * <p>The random-teleport pipeline asks this question for every candidate it generates, which makes
 * a per-candidate call into the claim plugin the wrong shape: it allocates a {@code Location},
 * walks the plugin's own structures and cannot be reasoned about from an asynchronous thread. This
 * class reduces the question to a binary search over a sorted {@code long[]} per world.</p>
 *
 * <p>The grid is deliberately coarse. Each cell covers {@code cellSize} blocks, and claims are
 * inflated by the configured padding before being rasterised, so a column near a claim answers
 * "claimed" too. For random teleport that is the useful direction to be wrong in: the worst case is
 * that a perfectly safe spot is skipped, not that a player lands in someone's base.</p>
 *
 * <p>Instances are immutable, so the index can be published to a {@code volatile} field and read
 * from the async validation thread while the main thread builds its replacement.</p>
 */
public final class ClaimCellIndex {

    /**
     * Cells a single claim may occupy before it is treated as corrupt and skipped.
     *
     * <p>A normal claim is bounded by claim blocks — 80 000 blocks is a 283×283 square, nine cells
     * at the default size. Anything past this cap means the data is broken, and rasterising it
     * would allocate until the server died.</p>
     */
    private static final long MAX_CELLS_PER_CLAIM = 1_000_000L;

    private static final long[] NO_CELLS = new long[0];
    private static final Map<String, long[]> NO_WORLDS = Map.of();

    private final int cellSize;
    private final Map<String, long[]> cellsByWorld;

    private ClaimCellIndex(int cellSize, @NotNull Map<String, long[]> cellsByWorld) {
        this.cellSize = cellSize;
        this.cellsByWorld = cellsByWorld;
    }

    /**
     * An index that claims nothing.
     *
     * @param cellSize the cell size later builders of this index would use
     * @return an empty index
     */
    @NotNull
    public static ClaimCellIndex empty(int cellSize) {
        return new ClaimCellIndex(Math.max(1, cellSize), NO_WORLDS);
    }

    /**
     * Start building an index.
     *
     * @param cellSize edge length of one cell, in blocks
     * @return a builder
     */
    @NotNull
    public static Builder builder(int cellSize) {
        return new Builder(Math.max(1, cellSize));
    }

    /**
     * Whether the column at {@code x,z} is claimed.
     *
     * @param worldName the world
     * @param x         block x
     * @param z         block z
     * @return {@code true} when the column falls in a claimed (or padded) cell
     */
    public boolean contains(@NotNull String worldName, int x, int z) {
        long[] cells = cellsByWorld.get(worldName);
        if (cells == null || cells.length == 0) {
            return false;
        }
        return Arrays.binarySearch(cells, cellKey(Math.floorDiv(x, cellSize), Math.floorDiv(z, cellSize))) >= 0;
    }

    /**
     * Number of occupied cells across every world. Diagnostic only.
     *
     * @return the cell count
     */
    public int cellCount() {
        int total = 0;
        for (long[] cells : cellsByWorld.values()) {
            total += cells.length;
        }
        return total;
    }

    /**
     * Pack a cell coordinate pair into one sortable key.
     *
     * <p>Both halves are stored as raw 32-bit values, so negative coordinates keep working: the
     * high half carries {@code cx} and the low half carries {@code cz} bit for bit. The packing is
     * only ever compared against itself, so the resulting ordering does not need to mean anything
     * beyond being stable.</p>
     */
    private static long cellKey(int cellX, int cellZ) {
        return ((long) cellX << 32) | (cellZ & 0xFFFFFFFFL);
    }

    /**
     * Accumulates claim rectangles, then freezes them into sorted arrays.
     *
     * <p>Not thread-safe; build on one thread and publish the finished {@link ClaimCellIndex}.</p>
     */
    public static final class Builder {

        private final int cellSize;
        private final Map<String, Set<Long>> cellsByWorld = new HashMap<>();
        private int skippedClaims;

        private Builder(int cellSize) {
            this.cellSize = cellSize;
        }

        /**
         * Mark every cell touched by a claim, inflated by {@code padding}.
         *
         * @param worldName the world the claim lives in
         * @param minX      lesser corner x
         * @param minZ      lesser corner z
         * @param maxX      greater corner x
         * @param maxZ      greater corner z
         * @param padding   blocks of clearance to keep around the claim
         */
        public void add(@NotNull String worldName, int minX, int minZ, int maxX, int maxZ, int padding) {
            int pad = Math.max(0, padding);
            int fromX = Math.min(minX, maxX) - pad;
            int toX = Math.max(minX, maxX) + pad;
            int fromZ = Math.min(minZ, maxZ) - pad;
            int toZ = Math.max(minZ, maxZ) + pad;

            int fromCellX = Math.floorDiv(fromX, cellSize);
            int toCellX = Math.floorDiv(toX, cellSize);
            int fromCellZ = Math.floorDiv(fromZ, cellSize);
            int toCellZ = Math.floorDiv(toZ, cellSize);

            long width = (long) toCellX - fromCellX + 1;
            long depth = (long) toCellZ - fromCellZ + 1;
            if (width * depth > MAX_CELLS_PER_CLAIM) {
                skippedClaims++;
                return;
            }

            Set<Long> cells = cellsByWorld.computeIfAbsent(worldName, key -> new HashSet<>());
            for (int cellX = fromCellX; cellX <= toCellX; cellX++) {
                for (int cellZ = fromCellZ; cellZ <= toCellZ; cellZ++) {
                    cells.add(cellKey(cellX, cellZ));
                }
            }
        }

        /**
         * Number of claims dropped because their rectangle was implausibly large.
         *
         * @return the count, for a one-off warning
         */
        public int skippedClaims() {
            return skippedClaims;
        }

        /**
         * Freeze the accumulated cells into an index.
         *
         * @return the immutable index
         */
        @NotNull
        public ClaimCellIndex build() {
            if (cellsByWorld.isEmpty()) {
                return new ClaimCellIndex(cellSize, NO_WORLDS);
            }
            Map<String, long[]> frozen = new HashMap<>(cellsByWorld.size());
            for (Map.Entry<String, Set<Long>> entry : cellsByWorld.entrySet()) {
                long[] keys = new long[entry.getValue().size()];
                int i = 0;
                for (Long key : entry.getValue()) {
                    keys[i++] = key;
                }
                Arrays.sort(keys);
                frozen.put(entry.getKey(), keys.length == 0 ? NO_CELLS : keys);
            }
            return new ClaimCellIndex(cellSize, Map.copyOf(frozen));
        }
    }
}
