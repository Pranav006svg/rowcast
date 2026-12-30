package rowcast.query;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import rowcast.row.Value;
import rowcast.trace.TraceEvent;

/**
 * Reads the right table once and puts its rows into a hash table, under the values of the columns
 * that ON compares. Then each row on the left finds its partners with one look. The price is memory
 * for the whole right table, and that nothing comes out before all of it was read.
 *
 * <p>The right side is always the one that is stored, also when it is the larger one. A LEFT JOIN
 * needs that, and otherwise the planner will choose later.
 */
final class HashJoin extends Join {
    private final Source right;
    private final int[] leftColumns;
    private final int[] rightColumns;
    private Map<List<Value>, List<List<Value>>> table; // Null until the first row on the left.
    private Iterator<List<Value>> found;

    HashJoin(
            Parts parts,
            List<Condition> rest,
            int[] leftColumns,
            int[] rightColumns,
            Source right,
            Plan plan) {
        super(label("a hash table", parts), parts, rest, right, plan);
        this.right = right;
        this.leftColumns = leftColumns;
        this.rightColumns = rightColumns;
    }

    @Override
    void search(List<Value> leftRow) {
        if (table == null) build();
        List<Value> key = key(leftRow, leftColumns);
        List<List<Value>> rows = key == null ? List.of() : table.getOrDefault(key, List.of());
        if (trace().on()) {
            var looked = written(values(leftRow, leftColumns));
            trace().emit(new TraceEvent.HashSearched(number(), looked, rows.size()));
        }
        found = rows.iterator();
    }

    private void build() {
        table = new HashMap<>();
        for (List<Value> row = right.next(); row != null; row = right.next()) {
            List<Value> key = key(row, rightColumns);
            int rows = 0;
            if (key != null) {
                List<List<Value>> same = table.computeIfAbsent(key, k -> new ArrayList<>(1));
                same.add(row);
                rows = same.size();
            }
            if (trace().on()) {
                var stored = written(values(row, rightColumns));
                trace().emit(new TraceEvent.HashStored(number(), stored, rows));
            }
        }
    }

    private static List<Value> values(List<Value> row, int[] columns) {
        var values = new ArrayList<Value>(columns.length);
        for (int column : columns) values.add(row.get(column));
        return values;
    }

    /** Null if one of the values is: nothing equals it, so the row can have no partner. */
    private static List<Value> key(List<Value> row, int[] columns) {
        var key = new ArrayList<Value>(columns.length);
        for (int column : columns) {
            Value value = row.get(column);
            if (value instanceof Value.Null) return null;
            key.add(Values.sameForEqual(value));
        }
        return key;
    }

    @Override
    List<Value> candidate() {
        return found.hasNext() ? found.next() : null;
    }
}
