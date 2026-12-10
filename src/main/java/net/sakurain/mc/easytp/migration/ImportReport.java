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
 */
public final class ImportReport {

    /** How many notes are kept; the rest are only counted. */
    private static final int MAX_NOTES = 50;

    private int filesScanned;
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
                + " players=" + players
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

    public int players() {
        return players;
    }

    public void players(int value) {
        this.players = value;
    }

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
