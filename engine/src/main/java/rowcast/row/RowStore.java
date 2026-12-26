package rowcast.row;

import java.util.ArrayList;
import java.util.List;
import java.util.function.BiConsumer;
import rowcast.storage.Page;
import rowcast.storage.PageSpace;
import rowcast.storage.PageType;
import rowcast.storage.PinnedPage;
import rowcast.trace.Trace;
import rowcast.trace.TraceEvent;

/**
 * One table's rows, in no particular order. Its pages form a chain from the first page, which also
 * names the last one. New rows go into the last page, or a new one when it is full. Deleting only
 * marks a row, because an older transaction may still need to see it.
 *
 * <p>Holds at most one page at a time, so it works with any pool.
 */
public final class RowStore {
    private final PageSpace space;
    private final int firstPage;
    private final Trace trace;

    /** Opens the table that starts at this page. */
    public RowStore(PageSpace space, int firstPage, Trace trace) {
        this.space = space;
        this.firstPage = firstPage;
        this.trace = trace;
        pin(firstPage).close(); // Fails now, not at the first row, if this is not a table.
    }

    /** Makes an empty table. Its first page is how to find it again. */
    public static RowStore create(PageSpace space, Trace trace) {
        int first = space.take(PageType.ROWS, 0);
        try (var pinned = space.pin(first, PageType.ROWS, first)) {
            pinned.page().setLink(first);
            pinned.markDirty();
        }
        return new RowStore(space, first, trace);
    }

    public int firstPage() {
        return firstPage;
    }

    private PinnedPage pin(int page) {
        return space.pin(page, PageType.ROWS, firstPage);
    }

    public RowAddress insert(long transaction, List<Value> values) {
        checkTransaction(transaction);
        byte[] row = RowFormat.encode(new Row(transaction, 0, values));
        int last;
        try (var first = pin(firstPage)) {
            last = first.page().link();
        }
        try (var pinned = pin(last)) {
            int slot = pinned.page().insert(row);
            if (slot >= 0) return inserted(pinned, slot, row.length, transaction);
        }
        // The new page is filled before anything points to it. If a step fails, the table is still
        // whole and at worst one page is lost.
        int added = space.take(PageType.ROWS, firstPage);
        RowAddress address;
        try (var pinned = pin(added)) {
            address = inserted(pinned, pinned.page().insert(row), row.length, transaction);
        }
        try (var pinned = pin(last)) {
            pinned.page().setNext(added);
            pinned.markDirty();
        }
        try (var first = pin(firstPage)) {
            first.page().setLink(added);
            first.markDirty();
        }
        return address;
    }

    private RowAddress inserted(PinnedPage pinned, int slot, int bytes, long transaction) {
        pinned.markDirty();
        int page = pinned.page().number();
        if (trace.on()) trace.emit(new TraceEvent.RowInsert(page, slot, bytes, transaction));
        return new RowAddress(page, slot);
    }

    /** Returns the row even if it is marked as deleted. Who may see it is decided elsewhere. */
    public Row read(RowAddress address) {
        try (var pinned = pin(address.page())) {
            return RowFormat.decode(pinned.page().row(address.slot()));
        }
    }

    public void delete(long transaction, RowAddress address) {
        checkTransaction(transaction);
        try (var pinned = pin(address.page())) {
            var row = pinned.page().row(address.slot());
            long earlier = RowFormat.deletedBy(row);
            if (earlier != 0) {
                throw new IllegalStateException(address + " was already deleted by " + earlier);
            }
            RowFormat.markDeleted(row, transaction);
            pinned.markDirty();
        }
        if (trace.on()) {
            trace.emit(new TraceEvent.RowDelete(address.page(), address.slot(), transaction));
        }
    }

    /** Visits every row, page by page, including rows marked as deleted. */
    public void forEach(BiConsumer<RowAddress, Row> visitor) {
        // The rows of a page are copied out and the page released before the visitor sees them. It
        // may then call this store, take its time or fail, without holding a page in memory.
        var addresses = new ArrayList<RowAddress>();
        var rows = new ArrayList<Row>();
        int next;
        for (int id = firstPage; id != 0; id = next) {
            addresses.clear();
            rows.clear();
            try (var pinned = pin(id)) {
                Page page = pinned.page();
                next = page.next();
                for (int slot = 0; slot < page.slotCount(); slot++) {
                    if (!page.hasRow(slot)) continue;
                    addresses.add(new RowAddress(id, slot));
                    rows.add(RowFormat.decode(page.row(slot)));
                }
            }
            for (int i = 0; i < rows.size(); i++) visitor.accept(addresses.get(i), rows.get(i));
        }
    }

    /** The table's pages, in the order a scan reads them. */
    public List<Integer> pages() {
        var pages = new ArrayList<Integer>();
        int id = firstPage;
        while (id != 0) {
            pages.add(id);
            try (var pinned = pin(id)) {
                id = pinned.page().next();
            }
        }
        return pages;
    }

    private static void checkTransaction(long transaction) {
        if (transaction < 1) {
            throw new IllegalArgumentException("transactions are numbered from 1: " + transaction);
        }
    }
}
