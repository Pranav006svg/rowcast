package rowcast.storage;

/** One of the pool's fixed places in memory, and what the pool knows about the page in it. */
final class Frame {
    static final int EMPTY = -1;

    final int number;
    final Page page = new Page();

    int pageId = EMPTY;
    int pins;
    boolean dirty;

    /** How many pages had been loaded, counting this one, when this page came in. */
    long loadedAt;

    Frame(int number) {
        this.number = number;
    }
}
