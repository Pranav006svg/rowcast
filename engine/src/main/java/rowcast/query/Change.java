package rowcast.query;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import rowcast.catalog.Column;
import rowcast.catalog.Index;
import rowcast.catalog.Table;
import rowcast.index.BPlusTree;
import rowcast.row.RowAddress;
import rowcast.row.RowStore;
import rowcast.row.Value;
import rowcast.sql.SqlException;
import rowcast.sql.SqlWriter;
import rowcast.storage.RowTooLargeException;

/**
 * Everything one INSERT, UPDATE or DELETE is about to do to a table. It is collected first, then
 * checked as a whole, and only then done. Two things follow:
 *
 * <ul>
 *   <li>A statement that fails has changed nothing, however many rows it has.
 *   <li>An UPDATE has finished looking for rows before it writes its first one, so it cannot find
 *       and change its own new rows.
 * </ul>
 *
 * <p>The price is memory for all changed rows at once.
 */
final class Change {
    /** A row to add. Places say where each value was written; null if the statement did not. */
    private record NewRow(List<Value> values, Place[] places, Place whole) {}

    private static final long TRANSACTION = RowStore.NO_TRANSACTIONS_YET;

    private final Table table;
    private final List<RowAddress> removed = new ArrayList<>();
    private final List<NewRow> added = new ArrayList<>();

    Change(Table table) {
        this.table = table;
    }

    void remove(RowAddress address) {
        removed.add(address);
    }

    void add(List<Value> values, Place[] places, Place whole) {
        added.add(new NewRow(values, places, whole));
    }

    /** Fails if the table's rules do not allow this. Changes nothing. */
    void check() {
        for (NewRow row : added) {
            for (int i = 0; i < table.columns().size(); i++) {
                Column column = table.columns().get(i);
                if (column.notNull() && row.values.get(i) instanceof Value.Null) {
                    String rule = column.primaryKey() ? "the primary key" : "NOT NULL";
                    throw row.places[i].error(
                            "column " + column.name() + " is " + rule + ", so it needs a value");
                }
            }
            for (Index index : table.indexes()) {
                if (BPlusTree.canHold(row.values.get(index.column()))) continue;
                throw row.places[index.column()].error(
                        "this value is " + tooLong(table.columns().get(index.column()).name()));
            }
            try {
                RowStore.checkSize(row.values);
            } catch (RowTooLargeException e) {
                throw row.whole.error(e.getMessage());
            }
        }
        for (Index index : table.indexes()) if (index.primaryKey()) checkUnique(index);
    }

    static String tooLong(String column) {
        return "too long for an index on "
                + column
                + ", where a value can take at most "
                + BPlusTree.MAX_KEY
                + " bytes";
    }

    /**
     * Compares the table as it will be, not as it is halfway: UPDATE t SET id = id + 1 is fine,
     * although each new id still belongs to the next row until that has changed too.
     */
    private void checkUnique(Index index) {
        int column = index.column();
        Set<RowAddress> leaving = new HashSet<>(removed);
        Set<Value> taken = new TreeSet<>(Values::order); // 1.5 and 1.50 are the same key.
        for (NewRow row : added) {
            if (row.places[column] == null) return; // This UPDATE does not touch the key.
            Value key = row.values.get(column);
            boolean free = taken.add(key);
            for (RowAddress address : index.tree().find(key)) {
                if (leaving.contains(address)) continue;
                if (table.rows().read(address).deletedBy() == 0) free = false;
            }
            if (!free) throw duplicate(row, column);
        }
    }

    private SqlException duplicate(NewRow row, int column) {
        String name = table.columns().get(column).name();
        return row.places[column].error(
                "two rows would have the "
                        + name
                        + " "
                        + SqlWriter.write(row.values.get(column))
                        + ", but "
                        + name
                        + " is the primary key, so each value can be there only once");
    }

    /**
     * Writes the changes. Only storage can fail here, for example a full disk. The new rows are
     * then marked as deleted again, but an index may be left broken until there is a log.
     */
    void apply() {
        var written = new ArrayList<RowAddress>();
        try {
            for (NewRow row : added) {
                RowAddress address = table.rows().insert(TRANSACTION, row.values);
                written.add(address);
                for (Index index : table.indexes()) {
                    index.tree().insert(row.values.get(index.column()), address);
                }
            }
        } catch (RuntimeException e) {
            for (RowAddress address : written) {
                try {
                    table.rows().delete(TRANSACTION, address);
                } catch (RuntimeException again) {
                    e.addSuppressed(again);
                }
            }
            throw e;
        }
        // Last, so that an old row goes only when its new version is there. Its index entries stay,
        // as an older transaction will need them; whoever follows one looks at the row first.
        for (RowAddress address : removed) table.rows().delete(TRANSACTION, address);
    }
}
