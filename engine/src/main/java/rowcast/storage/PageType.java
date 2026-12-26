package rowcast.storage;

/** What a page is used for. Files store the position in this list, so only add at the end. */
public enum PageType {
    /** Added to the file but not given to anyone. */
    NONE,
    /** Page 0: names the file format and starts the list of free pages. */
    FILE,
    ROWS,
    TREE,
    FREE;

    private static final PageType[] ALL = values();

    static PageType of(byte stored) {
        if (stored < 0 || stored >= ALL.length) {
            throw new IllegalStateException("unknown page type " + stored);
        }
        return ALL[stored];
    }
}
