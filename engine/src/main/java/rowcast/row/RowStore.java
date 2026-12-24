package rowcast.row;

import java.util.ArrayList;
import java.util.List;
import java.util.function.BiConsumer;
import rowcast.storage.BufferPool;
import rowcast.storage.Page;
import rowcast.storage.PinnedPage;
import rowcast.trace.Trace;
import rowcast.trace.TraceEvent;

/**
 * Rows in no particular order, spread over all pages of one buffer pool. New rows go into the last
 * page, or a new one when it is full. Deleting only marks a row, because an older transaction may
 * still need to see it.
 */
public final class RowStore {
    private final BufferPool pool;
    private final Trace trace;

    public RowStore(BufferPool pool, Trace trace) {
        this.pool = pool;
        this.trace = trace;
    }

    public RowAddress insert(long transaction, List<Value> values) {
        checkTransaction(transaction);
        byte[] row = RowFormat.encode(new Row(transaction, 0, values));
        if (pool.pageCount() > 0) {
            try (var last = pool.pin(pool.pageCount() - 1)) {
                int slot = last.page().insert(row);
                if (slot >= 0) return inserted(last, slot, row.length, transaction);
            }
        }
        try (var added = pool.allocate()) {
            return inserted(added, added.page().insert(row), row.length, transaction);
        }
    }

    private RowAddress inserted(PinnedPage pinned, int slot, int bytes, long transaction) {
        pinned.markDirty();
        int page = pinned.page().number();
        if (trace.on()) trace.emit(new TraceEvent.RowInsert(page, slot, bytes, transaction));
        return new RowAddress(page, slot);
    }

    /** Returns the row even if it is marked as deleted. Who may see it is decided elsewhere. */
    public Row read(RowAddress address) {
        try (var pinned = pool.pin(address.page())) {
            return RowFormat.decode(pinned.page().row(address.slot()));
        }
    }

    public void delete(long transaction, RowAddress address) {
        checkTransaction(transaction);
        try (var pinned = pool.pin(address.page())) {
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
        for (int id = 0; id < pool.pageCount(); id++) {
            addresses.clear();
            rows.clear();
            try (var pinned = pool.pin(id)) {
                Page page = pinned.page();
                for (int slot = 0; slot < page.slotCount(); slot++) {
                    if (!page.hasRow(slot)) continue;
                    addresses.add(new RowAddress(id, slot));
                    rows.add(RowFormat.decode(page.row(slot)));
                }
            }
            for (int i = 0; i < rows.size(); i++) visitor.accept(addresses.get(i), rows.get(i));
        }
    }

    private static void checkTransaction(long transaction) {
        if (transaction < 1) {
            throw new IllegalArgumentException("transactions are numbered from 1: " + transaction);
        }
    }
}
