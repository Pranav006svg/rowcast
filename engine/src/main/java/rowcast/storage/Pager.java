package rowcast.storage;

import rowcast.trace.Trace;
import rowcast.trace.TraceEvent;

/**
 * Moves pages between storage and memory. Every page gets a fresh checksum on the way out and is
 * checked on the way in, so no other code can see a damaged page. Only the buffer pool uses this:
 * outside this package, a page cannot be read or written any other way.
 */
final class Pager implements AutoCloseable {
    private final Storage storage;
    private final Trace trace;

    Pager(Storage storage, Trace trace) {
        this.storage = storage;
        this.trace = trace;
    }

    int pageCount() {
        return storage.pageCount();
    }

    /** Adds an empty page to storage and leaves it in the given buffer. */
    void allocate(Page page) {
        page.format(storage.allocate());
        write(page);
    }

    void read(int pageId, Page page) {
        storage.read(pageId, page.bytes());
        page.verify(pageId);
        if (trace.on()) trace.emit(new TraceEvent.PageRead(pageId));
    }

    void write(Page page) {
        page.stampChecksum();
        storage.write(page.number(), page.bytes());
        if (trace.on()) trace.emit(new TraceEvent.PageWrite(page.number()));
    }

    void flush() {
        storage.flush();
    }

    @Override
    public void close() {
        storage.close();
    }
}
