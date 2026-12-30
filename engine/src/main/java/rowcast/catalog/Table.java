package rowcast.catalog;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import rowcast.row.RowStore;
import rowcast.sql.Tokenizer;

/** A table as the engine uses it: its columns, its rows and its indexes. */
public final class Table {
    private final String name;
    private final List<Column> columns;
    private final RowStore rows;
    private final List<Index> indexes = new ArrayList<>();

    Table(String name, List<Column> columns, RowStore rows) {
        this.name = name;
        this.columns = List.copyOf(columns);
        this.rows = rows;
    }

    void add(Index index) {
        indexes.add(index);
    }

    public String name() {
        return name;
    }

    public List<Column> columns() {
        return columns;
    }

    public RowStore rows() {
        return rows;
    }

    /** In the order they were made, so the one of the primary key comes first. */
    public List<Index> indexes() {
        return Collections.unmodifiableList(indexes);
    }

    /** The first index on this column, or null. */
    public Index indexOn(int column) {
        for (Index index : indexes) if (index.column() == column) return index;
        return null;
    }

    /** The place of the column with this name, or -1. Capitals do not matter. */
    public int column(String name) {
        String wanted = Tokenizer.capitals(name);
        for (int i = 0; i < columns.size(); i++) {
            if (Tokenizer.capitals(columns.get(i).name()).equals(wanted)) return i;
        }
        return -1;
    }
}
