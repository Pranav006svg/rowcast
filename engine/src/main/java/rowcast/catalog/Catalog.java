package rowcast.catalog;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import rowcast.index.BPlusTree;
import rowcast.index.TreeChecker;
import rowcast.row.RowStore;
import rowcast.row.Value;
import rowcast.sql.SyntaxNode.ColumnType;
import rowcast.sql.Tokenizer;
import rowcast.storage.PageSpace;
import rowcast.trace.Trace;

/**
 * Remembers which tables, columns and indexes exist. Without it, a file is only numbered pages. It
 * keeps them in a table of its own, whose first page is written in page 0:
 *
 * <pre>
 * 'table'   first page, name
 * 'column'  table's first page, place, name, type, not null, primary key
 * 'index'   table's first page, name, column's place, root page, primary key
 * </pre>
 *
 * <p>Everything is read once, when the file is opened. The caller checks new names first.
 */
public final class Catalog {
    private static final String TABLE = "table";
    private static final String COLUMN = "column";
    private static final String INDEX = "index";

    private final PageSpace space;
    private final Trace trace;
    private final RowStore rows;

    /** By their names in capitals, because capitals do not matter in a name. */
    private final Map<String, Table> tables = new TreeMap<>();

    public Catalog(PageSpace space, Trace trace) {
        this.space = space;
        this.trace = trace;
        int first = space.catalogPage();
        if (first == 0) {
            rows = RowStore.create(space, trace);
            space.setCatalogPage(rows.firstPage());
        } else {
            rows = new RowStore(space, first, trace);
            load();
        }
    }

    private void load() {
        var names = new TreeMap<Integer, String>(); // By the table's first page, as all of these.
        var columns = new TreeMap<Integer, TreeMap<Integer, Column>>();
        var indexes = new ArrayList<List<Value>>();
        rows.forEach((address, row) -> {
            List<Value> values = row.values();
            int table = number(values.get(1));
            switch (text(values.get(0))) {
                case TABLE -> names.put(table, text(values.get(2)));
                case COLUMN -> {
                    var column =
                            new Column(
                                    text(values.get(3)),
                                    ColumnType.valueOf(text(values.get(4))),
                                    yes(values.get(5)),
                                    yes(values.get(6)));
                    columns.computeIfAbsent(table, id -> new TreeMap<>())
                            .put(number(values.get(2)), column);
                }
                case INDEX -> indexes.add(values);
                default -> throw new IllegalStateException("not a catalog row: " + row);
            }
        });
        var byPage = new TreeMap<Integer, Table>();
        names.forEach((page, name) -> {
            var store = new RowStore(space, page, trace);
            var table = new Table(name, List.copyOf(columns.get(page).values()), store);
            byPage.put(page, table);
            tables.put(Tokenizer.capitals(name), table);
        });
        for (List<Value> values : indexes) {
            var tree = new BPlusTree(space, number(values.get(4)), trace);
            byPage.get(number(values.get(1)))
                    .add(
                            new Index(
                                    text(values.get(2)),
                                    number(values.get(3)),
                                    yes(values.get(5)),
                                    tree));
        }
    }

    /** The table with this name, or null. Capitals do not matter. */
    public Table table(String name) {
        return tables.get(Tokenizer.capitals(name));
    }

    /** All tables, sorted by name. */
    public List<Table> tables() {
        return List.copyOf(tables.values());
    }

    /** Whether an index has this name, on any table. The one of a primary key does not count. */
    public boolean hasIndex(String name) {
        String wanted = Tokenizer.capitals(name);
        for (Table table : tables.values()) {
            for (Index index : table.indexes()) {
                boolean same = Tokenizer.capitals(index.name()).equals(wanted);
                if (same && !index.primaryKey()) return true;
            }
        }
        return false;
    }

    /** Makes an empty table, and an index if a column is its primary key. */
    public Table createTable(String name, List<Column> columns) {
        var table = new Table(name, columns, RowStore.create(space, trace));
        var page = new Value.Int(table.rows().firstPage());
        write(new Value.Text(TABLE), page, new Value.Text(name));
        for (int i = 0; i < columns.size(); i++) {
            Column column = columns.get(i);
            write(
                    new Value.Text(COLUMN),
                    page,
                    new Value.Int(i),
                    new Value.Text(column.name()),
                    new Value.Text(column.type().name()),
                    new Value.Bool(column.notNull()),
                    new Value.Bool(column.primaryKey()));
        }
        tables.put(Tokenizer.capitals(name), table);
        for (int i = 0; i < columns.size(); i++) {
            if (columns.get(i).primaryKey()) createIndex(table, "primary key", i, true);
        }
        return table;
    }

    /** Makes an empty index. The caller fills it with the rows that are already there. */
    public Index createIndex(Table table, String name, int column) {
        return createIndex(table, name, column, false);
    }

    private Index createIndex(Table table, String name, int column, boolean primaryKey) {
        var index = new Index(name, column, primaryKey, BPlusTree.create(space, trace));
        write(
                new Value.Text(INDEX),
                new Value.Int(table.rows().firstPage()),
                new Value.Text(name),
                new Value.Int(column),
                new Value.Int(index.tree().root()),
                new Value.Bool(primaryKey));
        table.add(index);
        return index;
    }

    private void write(Value... values) {
        rows.insert(RowStore.NO_TRANSACTIONS_YET, List.of(values));
    }

    /**
     * Every page that belongs to the catalog, a table or an index. Fails if an index is broken, so
     * this also checks them all.
     */
    public List<Integer> pages() {
        var pages = new ArrayList<>(rows.pages());
        for (Table table : tables.values()) {
            pages.addAll(table.rows().pages());
            for (Index index : table.indexes()) {
                pages.addAll(TreeChecker.check(index.tree()).pages());
            }
        }
        return pages;
    }

    private static int number(Value value) {
        return Math.toIntExact(((Value.Int) value).value());
    }

    private static String text(Value value) {
        return ((Value.Text) value).value();
    }

    private static boolean yes(Value value) {
        return ((Value.Bool) value).value();
    }
}
