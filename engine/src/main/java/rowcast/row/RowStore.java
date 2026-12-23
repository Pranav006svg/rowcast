package rowcast.row;

import java.util.List;
import java.util.function.BiConsumer;
import rowcast.storage.Page;
import rowcast.storage.Pager;
import rowcast.trace.Trace;
import rowcast.trace.TraceEvent;

/**
 * Rows in no particular order, spread over all pages of one storage. New rows go into the last
 * page, or a new one when it is full. Deleting only marks a row, because an older transaction may
 * still need to see it.
 */
public final class RowStore {
    private final Pager pager;
    private final Trace trace;
    private final Page page = new Page();

    public RowStore(Pager pager, Trace trace) {
        this.pager = pager;
        this.trace = trace;
    }

    public RowAddress insert(long transaction, List<Value> values) {
        checkTransaction(transaction);
        byte[] row = RowFormat.encode(new Row(transaction, 0, values));
        int slot = -1;
        if (pager.pageCount() > 0) {
            pager.read(pager.pageCount() - 1, page);
            slot = page.insert(row);
        }
        if (slot < 0) {
            pager.allocate(page);
            slot = page.insert(row);
        }
        pager.write(page);
        if (trace.on()) {
            trace.emit(new TraceEvent.RowInsert(page.number(), slot, row.length, transaction));
        }
        return new RowAddress(page.number(), slot);
    }

    /** Returns the row even if it is marked as deleted. Who may see it is decided elsewhere. */
    public Row read(RowAddress address) {
        pager.read(address.page(), page);
        return RowFormat.decode(page.row(address.slot()));
    }

    public void delete(long transaction, RowAddress address) {
        checkTransaction(transaction);
        pager.read(address.page(), page);
        var row = page.row(address.slot());
        long earlier = RowFormat.deletedBy(row);
        if (earlier != 0) {
            throw new IllegalStateException(address + " was already deleted by " + earlier);
        }
        RowFormat.markDeleted(row, transaction);
        pager.write(page);
        if (trace.on()) {
            trace.emit(new TraceEvent.RowDelete(address.page(), address.slot(), transaction));
        }
    }

    /** Visits every row, page by page, including rows marked as deleted. */
    public void forEach(BiConsumer<RowAddress, Row> visitor) {
        // Its own page, so the visitor may call this store without disturbing the walk.
        var current = new Page();
        for (int id = 0; id < pager.pageCount(); id++) {
            pager.read(id, current);
            for (int slot = 0; slot < current.slotCount(); slot++) {
                if (!current.hasRow(slot)) continue;
                visitor.accept(new RowAddress(id, slot), RowFormat.decode(current.row(slot)));
            }
        }
    }

    private static void checkTransaction(long transaction) {
        if (transaction < 1) {
            throw new IllegalArgumentException("transactions are numbered from 1: " + transaction);
        }
    }
}
