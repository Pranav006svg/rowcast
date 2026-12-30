package rowcast.query;

import java.util.List;
import rowcast.catalog.Table;
import rowcast.row.RowAddress;
import rowcast.row.RowCursor;
import rowcast.row.Value;

/** Reads every row of a table, page by page. Always works, and always reads the whole table. */
final class TableScan extends Source {
    private final Table table;
    private RowCursor cursor;

    TableScan(Table table, Plan plan) {
        super("read all of " + table.name(), plan);
        this.table = table;
        rewind();
    }

    @Override
    void rewind() {
        cursor = table.rows().scan();
    }

    @Override
    List<Value> produce() {
        while (cursor.next()) {
            if (cursor.row().deletedBy() == 0) return cursor.row().values();
        }
        return null;
    }

    @Override
    RowAddress address() {
        return cursor.address();
    }
}
