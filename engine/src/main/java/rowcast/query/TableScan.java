package rowcast.query;

import java.util.List;
import rowcast.catalog.Table;
import rowcast.row.RowAddress;
import rowcast.row.RowCursor;
import rowcast.row.Value;
import rowcast.trace.TraceEvent.PlanStep.Kind;

/** Reads every row of a table, page by page. Always works, and always reads the whole table. */
final class TableScan extends Source {
    private final Table table;
    private RowCursor cursor;

    TableScan(Scope.Use use, Plan plan) {
        super(about(use), plan);
        this.table = use.table();
        rewind();
    }

    private static About about(Scope.Use use) {
        String name = use.table().name();
        return new About(Kind.SCAN, name, 0, "read all of " + name, List.of(use.span()));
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
