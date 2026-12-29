package rowcast.row;

import java.util.ArrayList;
import java.util.List;
import rowcast.storage.Page;

/**
 * Walks through a table one row at a time, in the order of its pages, including rows marked as
 * deleted:
 *
 * <pre>while (cursor.next()) use(cursor.address(), cursor.row());</pre>
 *
 * <p>It copies the rows of one page and lets the page go before anyone sees them, so a slow reader
 * holds nothing in memory. Rows added to later pages during the walk will be met. Whoever changes
 * rows that it finds must therefore finish the walk first.
 */
public final class RowCursor {
    private final RowStore store;
    private final List<RowAddress> addresses = new ArrayList<>();
    private final List<Row> rows = new ArrayList<>();
    private int nextPage;
    private int at = -1;

    RowCursor(RowStore store) {
        this.store = store;
        this.nextPage = store.firstPage();
    }

    public boolean next() {
        at++;
        while (at >= rows.size()) {
            if (nextPage == 0) return false;
            copyNextPage();
            at = 0;
        }
        return true;
    }

    private void copyNextPage() {
        addresses.clear();
        rows.clear();
        try (var pinned = store.pin(nextPage)) {
            Page page = pinned.page();
            for (int slot = 0; slot < page.slotCount(); slot++) {
                if (!page.hasRow(slot)) continue;
                addresses.add(new RowAddress(nextPage, slot));
                rows.add(RowFormat.decode(page.row(slot)));
            }
            nextPage = page.next();
        }
    }

    public RowAddress address() {
        return addresses.get(at);
    }

    public Row row() {
        return rows.get(at);
    }
}
