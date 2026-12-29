package rowcast.query;

import java.math.BigDecimal;
import java.util.List;
import rowcast.catalog.Index;
import rowcast.catalog.Table;
import rowcast.index.BPlusTree;
import rowcast.index.Cursor;
import rowcast.index.KeyRange;
import rowcast.row.Row;
import rowcast.row.RowAddress;
import rowcast.row.RowStore;
import rowcast.row.Value;
import rowcast.sql.SqlWriter;
import rowcast.sql.SyntaxNode.ColumnType;
import rowcast.trace.Trace;

/**
 * Finds the rows with one value in one column through an index, and reads only those. The index
 * still points to rows that were deleted, so each row is looked at before it is passed on.
 */
final class IndexScan extends Source {
    private final RowStore rows;
    private final Cursor cursor; // Null if no row can have the value.

    IndexScan(Table table, Index index, Value value, Trace trace) {
        super(label(table, index, value), trace);
        rows = table.rows();
        Value key = keyFor(table.columns().get(index.column()).type(), value);
        cursor = key == null ? null : index.tree().scan(KeyRange.exactly(key));
    }

    private static String label(Table table, Index index, Value value) {
        String column = table.columns().get(index.column()).name();
        String name = index.primaryKey() ? "its primary key" : "index " + index.name();
        return "read "
                + table.name()
                + " through "
                + name
                + " where "
                + column
                + " = "
                + SqlWriter.write(value);
    }

    /**
     * What to search in the index of a column of this type, or null if no row can be equal. A null
     * is in the index too, but nothing equals it. And 2.0 equals the integer 2, which has another
     * key, while 2.5 equals no integer.
     */
    private static Value keyFor(ColumnType type, Value value) {
        if (value instanceof Value.Null) return null;
        if (type == ColumnType.DECIMAL) return new Value.Decimal(Values.decimal(value));
        if (value instanceof Value.Decimal(BigDecimal number)) {
            try {
                return new Value.Int(number.longValueExact());
            } catch (ArithmeticException notAnInteger) {
                return null;
            }
        }
        return BPlusTree.canHold(value) ? value : null;
    }

    @Override
    List<Value> produce() {
        while (cursor != null && cursor.next()) {
            Row row = rows.read(cursor.row());
            if (row.deletedBy() == 0) return row.values();
        }
        return null;
    }

    @Override
    RowAddress address() {
        return cursor.row();
    }
}
