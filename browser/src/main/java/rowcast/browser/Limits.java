package rowcast.browser;

/**
 * How much one visitor may ask for. The engine runs on their own phone or laptop, so a query that
 * never ends, or that fills the memory, would hurt them and nobody else. Still, it should stop with
 * a sentence and not with a dead page.
 *
 * @param letters in one statement
 * @param events of a run that are kept for the player; the engine goes on without keeping more
 * @param keptLetters in all kept events together, because one value can be 4,000 letters long
 * @param rows that a query may hold in memory at once: in a sort, a group, a hash table or the
 *     result
 * @param rowLetters in all those rows together
 * @param pages in the file
 * @param seconds for one statement
 */
record Limits(
        int letters,
        int events,
        int keptLetters,
        int rows,
        int rowLetters,
        int pages,
        int seconds) {
    static final Limits VISITOR =
            new Limits(5_000, 12_000, 2_000_000, 50_000, 10_000_000, 1_000, 5);

    /** The engine was told to stop. Says why, in words for the visitor. */
    static final class Reached extends RuntimeException {
        Reached(String message) {
            super(message, null, false, false);
        }
    }
}
