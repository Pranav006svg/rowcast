package rowcast.storage;

/**
 * Where pages live. The engine only talks to this interface, so the same code can run on a disk or
 * inside a browser tab. Reads and writes copy bytes: a change is not stored until it is written.
 */
public interface Storage extends AutoCloseable {
    int PAGE_SIZE = 4096;

    int pageCount();

    /** Adds an empty page at the end and returns its number. */
    int allocate();

    void read(int pageId, byte[] target);

    void write(int pageId, byte[] source);

    /** Returns only when everything written so far would survive a power cut, if storage can. */
    void flush();

    /** Flushes and lets go of the storage. Closing twice is harmless; any other use is an error. */
    @Override
    void close();

    /** The checks every storage makes before it touches a page. */
    static void check(int pageId, int pageCount, byte[] buffer) {
        if (pageId < 0 || pageId >= pageCount) {
            throw new IllegalArgumentException("no page " + pageId + ", have " + pageCount);
        }
        if (buffer.length != PAGE_SIZE) {
            throw new IllegalArgumentException("page buffer is " + buffer.length + " bytes");
        }
    }
}
