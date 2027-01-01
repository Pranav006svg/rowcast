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
import rowcast.trace.TraceEvent;
import rowcast.trace.TraceEvent.PlanStep.Kind;

/**
 * Finds the rows with one value in one column through an index, and reads only those. The index
 * still points to rows that were deleted, so each row is looked at before it is passed on.
 */
final class IndexScan extends Source {
    private final RowStore rows;
    private final Index index;
    private final ColumnType type;
    private Cursor cursor; // Null if no row can have the value.

    /** Finds the rows with this value. Condition is the one that asks for it. */
    IndexScan(Scope.Use use, Index index, Value value, Condition condition, Plan plan) {
        this(use, index, " = " + SqlWriter.write(value), condition, plan);
        cursor = cursorFor(value);
    }

    /** For a join, which calls {@link #search} for each row on its left. */
    IndexScan(Scope.Use use, Index index, Condition condition, Plan plan) {
        this(use, index, " is the value from the left", condition, plan);
    }

    private IndexScan(Scope.Use use, Index index, String wanted, Condition condition, Plan plan) {
        super(about(use, index, wanted, condition), plan);
        Table table = use.table();
        this.rows = table.rows();
        this.index = index;
        this.type = table.columns().get(index.column()).type();
    }

    private static About about(Scope.Use use, Index index, String wanted, Condition condition) {
        return new About(
                Kind.INDEX,
                use.table().name(),
                index.tree().root(),
                label(use.table(), index) + wanted,
                List.of(use.span(), condition.span()));
    }

    private static String label(Table table, Index index) {
        String column = table.columns().get(index.column()).name();
        String name = index.primaryKey() ? "its primary key" : "index " + index.name();
        return "read " + table.name() + " through " + name + " where " + column;
    }

    /** Starts again with another value. */
    void search(Value value) {
        begin();
        if (trace().on()) {
            trace().emit(new TraceEvent.IndexSearched(number(), SqlWriter.write(value)));
        }
        cursor = cursorFor(value);
    }

    private Cursor cursorFor(Value value) {
        Value key = keyFor(type, value);
        return key == null ? null : index.tree().scan(KeyRange.exactly(key));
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
