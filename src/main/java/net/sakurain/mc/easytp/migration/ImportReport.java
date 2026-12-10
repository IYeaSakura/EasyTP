package net.sakurain.mc.easytp.migration;

import org.jetbrains.annotations.NotNull;

import java.util.ArrayList;
import java.util.List;

/**
 * What an EssentialsX import did.
 *
 * <p>The counters are deliberately separate instead of one "processed" number: an administrator
 * looking at the result needs to know whether a home was written, refused because it already
 * existed, or refused because its world is not on the server.</p>
 *
 * <p>The player counters answer the question the import is really asked: did it reach <em>every</em>
 * player? {@link #playersFound()} is how many player files EssentialsX had, {@link #players()} is how
 * many of them were identified and therefore imported, and {@link #playersSkipped()} is how many
 * could not be matched to a UUID at all — those players keep their homes in EssentialsX only.</p>
 */
public final class ImportReport {

    /** How many notes are kept; the rest are only counted. */
    private static final int MAX_NOTES = 50;

    /** How many unmatched player names are kept; the rest are only counted. */
    private static final int MAX_UNMATCHED_NAMES = 20;

    private int filesScanned;
    private int playersFound;
    private int players;
    private int playersSkipped;
    private int homesFound;
    private int imported;
    private int updated;
    private int skippedExisting;
    private int skippedDuplicate;
    private int skippedUnknownWorld;
    private int skippedInvalid;
    private int renamed;
    private int playersOverLimit;
    private int failed;

    private final List<String> notes = new ArrayList<>();
    private final List<String> unmatchedPlayers = new ArrayList<>();

    /**
     * Record a detail worth showing to the administrator.
     *
     * @param note the detail
     */
    public void addNote(@NotNull String note) {
        if (notes.size() < MAX_NOTES) {
            notes.add(note);
        }
    }

    /**
     * Record a player whose identity could not be established.
     *
     * <p>Only the first few names are kept; the count in {@link #playersSkipped()} is the truth, the
     * list is there so an administrator can see <em>who</em> was missed.</p>
     *
     * @param player a readable description of the player
     */
    public void addUnmatchedPlayer(@NotNull String player) {
        if (unmatchedPlayers.size() < MAX_UNMATCHED_NAMES) {
            unmatchedPlayers.add(player);
        }
    }

    /**
     * The players that could not be matched to a UUID.
     *
     * @return the names, possibly fewer than {@link #playersSkipped()}
     */
    @NotNull
    public List<String> unmatchedPlayers() {
        return List.copyOf(unmatchedPlayers);
    }

    /**
     * Whether the list of unmatched players was cut short.
     *
     * @return true when there are more unmatched players than the report names
     */
    public boolean unmatchedPlayersTruncated() {
        return playersSkipped > unmatchedPlayers.size();
    }

    /**
     * The number of homes that were not imported for any reason.
     *
     * @return the skipped count
     */
    public int skipped() {
        return skippedExisting + skippedDuplicate + skippedUnknownWorld + skippedInvalid;
    }

    /**
     * The notes collected during the import.
     *
     * @return the notes
     */
    @NotNull
    public List<String> notes() {
        return List.copyOf(notes);
    }

    /**
     * A one-line summary of the import.
     *
     * @return the summary
     */
    @NotNull
    public String summary() {
        return "files=" + filesScanned
                + " playersFound=" + playersFound
                + " players=" + players
                + " unmatched=" + playersSkipped
                + " imported=" + imported
                + " updated=" + updated
                + " skipped=" + skipped()
                + " renamed=" + renamed
                + " overLimit=" + playersOverLimit
                + " failed=" + failed;
    }

    public int filesScanned() {
        return filesScanned;
    }

    public void filesScanned(int value) {
        this.filesScanned = value;
    }

    /**
     * How many player files the EssentialsX installation had.
     *
     * @return the number of players found
     */
    public int playersFound() {
        return playersFound;
    }

    public void playersFound(int value) {
        this.playersFound = value;
    }

    /**
     * How many players were identified and therefore imported.
     *
     * @return the number of players that were synced
     */
    public int players() {
        return players;
    }

    public void players(int value) {
        this.players = value;
    }

    /**
     * How many players could not be matched to a UUID.
     *
     * @return the number of players that were skipped
     */
    public int playersSkipped() {
        return playersSkipped;
    }

    public void playersSkipped(int value) {
        this.playersSkipped = value;
    }

    public int homesFound() {
        return homesFound;
    }

    public void homesFound(int value) {
        this.homesFound = value;
    }

    public int imported() {
        return imported;
    }

    public void imported(int value) {
        this.imported = value;
    }

    public int updated() {
        return updated;
    }

    public void updated(int value) {
        this.updated = value;
    }

    public int skippedExisting() {
        return skippedExisting;
    }

    public void skippedExisting(int value) {
        this.skippedExisting = value;
    }

    public int skippedDuplicate() {
        return skippedDuplicate;
    }

    public void skippedDuplicate(int value) {
        this.skippedDuplicate = value;
    }

    public int skippedUnknownWorld() {
        return skippedUnknownWorld;
    }

    public void skippedUnknownWorld(int value) {
        this.skippedUnknownWorld = value;
    }

    public int skippedInvalid() {
        return skippedInvalid;
    }

    public void skippedInvalid(int value) {
        this.skippedInvalid = value;
    }

    public int renamed() {
        return renamed;
    }

    public void renamed(int value) {
        this.renamed = value;
    }

    public int playersOverLimit() {
        return playersOverLimit;
    }

    public void playersOverLimit(int value) {
        this.playersOverLimit = value;
    }

    public int failed() {
        return failed;
    }

    public void failed(int value) {
        this.failed = value;
    }
}
