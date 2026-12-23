package rowcast.storage;

import rowcast.trace.Trace;
import rowcast.trace.TraceEvent;

/**
 * Moves pages between storage and memory. Every page gets a fresh checksum on the way out and is
 * checked on the way in, so no other code can see a damaged page.
 */
public final class Pager {
    private final Storage storage;
    private final Trace trace;

    public Pager(Storage storage, Trace trace) {
        this.storage = storage;
        this.trace = trace;
    }

    public int pageCount() {
        return storage.pageCount();
    }

    /** Adds an empty page to storage and leaves it in the given buffer. */
    public void allocate(Page page) {
        page.format(storage.allocate());
        write(page);
    }

    public void read(int pageId, Page page) {
        storage.read(pageId, page.bytes());
        page.verify(pageId);
        if (trace.on()) trace.emit(new TraceEvent.PageRead(pageId));
    }

    public void write(Page page) {
        page.stampChecksum();
        storage.write(page.number(), page.bytes());
        if (trace.on()) trace.emit(new TraceEvent.PageWrite(page.number()));
    }
}
