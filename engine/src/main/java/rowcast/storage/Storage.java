package rowcast.storage;

/**
 * Where pages live. The engine only talks to this interface, so the same code can run on a disk or
 * inside a browser tab. Reads and writes copy bytes: a change is not stored until it is written.
 */
public interface Storage {
    int PAGE_SIZE = 4096;

    int pageCount();

    /** Adds an empty page at the end and returns its number. */
    int allocate();

    void read(int pageId, byte[] target);

    void write(int pageId, byte[] source);
}
