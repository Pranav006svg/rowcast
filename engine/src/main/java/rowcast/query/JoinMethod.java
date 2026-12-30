package rowcast.query;

/**
 * The ways to join. They always give the same rows, though perhaps in another order, and differ
 * only in how long that takes.
 */
public enum JoinMethod {
    NESTED_LOOP("nested loop"),
    HASH("hash join"),
    INDEX("index join");

    public final String words;

    JoinMethod(String words) {
        this.words = words;
    }
}
