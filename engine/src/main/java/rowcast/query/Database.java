package rowcast.query;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import rowcast.catalog.Catalog;
import rowcast.catalog.Column;
import rowcast.catalog.Index;
import rowcast.catalog.Table;
import rowcast.index.BPlusTree;
import rowcast.index.Cursor;
import rowcast.index.KeyRange;
import rowcast.row.Row;
import rowcast.row.RowAddress;
import rowcast.row.RowCursor;
import rowcast.row.Value;
import rowcast.sql.Parser;
import rowcast.sql.Span;
import rowcast.sql.Spelling;
import rowcast.sql.SqlException;
import rowcast.sql.Statement;
import rowcast.sql.SyntaxNode.Assignment;
import rowcast.sql.SyntaxNode.Join;
import rowcast.sql.SyntaxNode.Name;
import rowcast.sql.SyntaxNode.NewColumn;
import rowcast.sql.SyntaxNode.NewRow;
import rowcast.sql.SyntaxNode.TableUse;
import rowcast.sql.Tokenizer;
import rowcast.storage.BufferPool;
import rowcast.storage.PageSpace;
import rowcast.storage.Storage;
import rowcast.trace.Trace;

/**
 * The front door of the engine: SQL goes in, rows come out. One statement runs at a time and is
 * finished before the next one starts.
 *
 * <p>A statement that fails with an {@link SqlException} has changed nothing. Changes wait in
 * memory until {@link #flush} or {@link #close}, and a crash before that loses them.
 */
public final class Database implements AutoCloseable {
    private static final int MAX_NAME = 64;
    private static final int MAX_COLUMNS = 1_000;

    private final BufferPool pool;
    private final PageSpace space;
    private final Catalog catalog;
    private final Trace trace;
    private boolean useIndexes = true;
    private JoinMethod joinMethod;
    private RuntimeException failure;

    /** Opens the database in this storage, or makes one if it is empty. Closes it at the end. */
    public Database(Storage storage, int pagesInMemory, Trace trace) {
        this.trace = trace;
        pool = new BufferPool(storage, pagesInMemory, trace);
        try {
            space = new PageSpace(pool, trace);
            catalog = new Catalog(space, trace);
        } catch (RuntimeException e) {
            pool.close(); // Or the file would stay locked.
            throw e;
        }
    }

    /**
     * With false, every query reads whole tables. For comparing, as the answers must not change.
     */
    public void useIndexes(boolean yes) {
        useIndexes = yes;
    }

    /**
     * Joins in this way wherever it can be done, or with null in the way a simple rule chooses. The
     * rows of an answer do not depend on it, only the time and, without an ORDER BY, their order.
     */
    public void joinWith(JoinMethod method) {
        joinMethod = method;
    }

    /** All tables, sorted by name. */
    public List<Table> tables() {
        return catalog.tables();
    }

    /** Who owns each page in use: the first page of a table or the root of an index. */
    public Map<Integer, Integer> pageOwners() {
        return space.owners();
    }

    public Result run(String sql) {
        if (failure != null) {
            throw new IllegalStateException(
                    "storage failed in the middle of an earlier change, so the tables in memory"
                            + " may be wrong. Close the database and open it again",
                    failure);
        }
        return switch (Parser.parse(sql, trace)) {
            case Statement.CreateTable create -> createTable(sql, create);
            case Statement.CreateIndex create -> createIndex(sql, create);
            case Statement.Insert insert -> insert(sql, insert);
            case Statement.Update update -> update(sql, update);
            case Statement.Delete delete -> delete(sql, delete);
            case Statement.Select select -> select(sql, select);
        };
    }

    private Result select(String sql, Statement.Select select) {
        var uses = new ArrayList<TableUse>();
        uses.add(select.table());
        for (Join join : select.joins()) uses.add(join.table());
        Scope scope = Scope.of(sql, uses, name -> table(sql, name));
        var planner = new Planner(sql, scope, useIndexes, joinMethod, trace);
        Planner.Query query = planner.select(select);
        var rows = new ArrayList<List<Value>>();
        for (List<Value> row = query.top().next(); row != null; row = query.top().next()) {
            rows.add(row);
        }
        return new Result.Rows(query.names(), query.types(), rows);
    }

    // Making tables and indexes

    private Result createTable(String sql, Statement.CreateTable create) {
        Name name = create.table();
        checkLength(sql, name);
        Table old = catalog.table(name.text());
        if (old != null) {
            throw new SqlException(sql, name.span(), "there is already a table " + old.name());
        }
        if (create.columns().size() > MAX_COLUMNS) {
            Span tooMany = create.columns().get(MAX_COLUMNS).span();
            throw new SqlException(
                    sql, tooMany, "a table can have at most " + MAX_COLUMNS + " columns");
        }
        var columns = new ArrayList<Column>();
        var names = new TreeSet<String>();
        String key = null;
        for (NewColumn column : create.columns()) {
            String text = column.name().text();
            checkLength(sql, column.name());
            if (!names.add(Tokenizer.capitals(text))) {
                throw new SqlException(
                        sql,
                        column.name().span(),
                        "there are two columns called " + text + ". Capitals make no difference");
            }
            if (column.primaryKey() && key != null) {
                throw new SqlException(
                        sql,
                        column.span(),
                        "a table has only one primary key, and here it is " + key + " already");
            }
            if (column.primaryKey()) key = text;
            columns.add(new Column(text, column.type(), column.notNull(), column.primaryKey()));
        }
        changing(() -> catalog.createTable(name.text(), columns));
        return new Result.Created("table " + name.text());
    }

    private static void checkLength(String sql, Name name) {
        if (name.text().codePointCount(0, name.text().length()) <= MAX_NAME) return;
        throw new SqlException(
                sql, name.span(), "a name can have at most " + MAX_NAME + " characters");
    }

    private Result createIndex(String sql, Statement.CreateIndex create) {
        Name name = create.index();
        checkLength(sql, name);
        Table table = table(sql, create.table());
        int column = column(sql, table, create.column());
        if (catalog.hasIndex(name.text())) {
            throw new SqlException(sql, name.span(), "there is already an index " + name.text());
        }
        // Looks at every value first, so that a value that is too long leaves no half index.
        for (RowCursor rows = table.rows().scan(); rows.next(); ) {
            if (rows.row().deletedBy() != 0) continue;
            if (BPlusTree.canHold(rows.row().values().get(column))) continue;
            throw new SqlException(
                    sql,
                    create.column().span(),
                    "a value in the table is " + Change.tooLong(create.column().text()));
        }
        changing(() -> {
            Index index = catalog.createIndex(table, name.text(), column);
            for (RowCursor rows = table.rows().scan(); rows.next(); ) {
                if (rows.row().deletedBy() != 0) continue;
                index.tree().insert(rows.row().values().get(column), rows.address());
            }
        });
        return new Result.Created("index " + name.text());
    }

    // Changing rows

    private Result insert(String sql, Statement.Insert insert) {
        Table table = table(sql, insert.table());
        int size = table.columns().size();
        var targets = new ArrayList<Integer>(); // The column that each written value goes to.
        if (insert.columns().isEmpty()) {
            for (int i = 0; i < size; i++) targets.add(i);
        }
        for (Name name : insert.columns()) {
            int column = column(sql, table, name);
            if (targets.contains(column)) throw twice(sql, name);
            targets.add(column);
        }
        for (int i = 0; i < size; i++) {
            Column column = table.columns().get(i);
            if (!column.notNull() || targets.contains(i)) continue;
            throw new SqlException(
                    sql,
                    insert.table().span(),
                    "column " + column.name() + " needs a value, but this INSERT leaves it out");
        }

        var change = new Change(table);
        var binder = Binder.forNewRow(sql);
        for (NewRow row : insert.rows()) {
            checkCount(sql, table, targets, row);
            var values = new ArrayList<Value>();
            for (int i = 0; i < size; i++) values.add(Value.NULL);
            var places = new Place[size];
            for (int i = 0; i < targets.size(); i++) {
                int column = targets.get(i);
                var written = row.values().get(i);
                Formula value = binder.valueFor(table.columns().get(column), written);
                values.set(column, value.of(List.of()));
                places[column] = Place.of(sql, written);
            }
            change.add(values, places, Place.of(sql, row));
        }
        change.check();
        changing(change::apply);
        return new Result.Changed("added", insert.rows().size());
    }

    private static void checkCount(String sql, Table table, List<Integer> targets, NewRow row) {
        int found = row.values().size();
        int wanted = targets.size();
        if (found == wanted) return;
        Span span = found > wanted ? row.values().get(wanted).span() : row.span();
        List<String> names = targets.stream().map(i -> table.columns().get(i).name()).toList();
        throw new SqlException(
                sql,
                span,
                "this row has "
                        + found
                        + (found == 1 ? " value" : " values")
                        + ", but it needs "
                        + wanted
                        + ": "
                        + Binder.someOf(names));
    }

    private Result update(String sql, Statement.Update update) {
        Table table = table(sql, update.table());
        var planner =
                new Planner(
                        sql, Scope.of(sql, table, update.table()), useIndexes, joinMethod, trace);
        var places = new Place[table.columns().size()];
        var formulas = new Formula[places.length];
        for (Assignment assignment : update.assignments()) {
            int column = column(sql, table, assignment.column());
            if (formulas[column] != null) throw twice(sql, assignment.column());
            formulas[column] = planner.valueFor(table.columns().get(column), assignment.value());
            places[column] = Place.of(sql, assignment.value());
        }
        Planner.Picked picked = planner.pick(update.where());

        var change = new Change(table);
        long rows = 0;
        for (var row = picked.top().next(); row != null; row = picked.top().next()) {
            // All formulas see the old row, so SET a = b, b = a swaps the two.
            var values = new ArrayList<>(row);
            for (int i = 0; i < formulas.length; i++) {
                if (formulas[i] != null) values.set(i, formulas[i].of(row));
            }
            change.remove(picked.source().address());
            change.add(values, places, Place.of(sql, update.table()));
            rows++;
        }
        change.check();
        changing(change::apply);
        return new Result.Changed("changed", rows);
    }

    private Result delete(String sql, Statement.Delete delete) {
        Table table = table(sql, delete.table());
        Planner.Picked picked =
                new Planner(
                                sql,
                                Scope.of(sql, table, delete.table()),
                                useIndexes,
                                joinMethod,
                                trace)
                        .pick(delete.where());
        var change = new Change(table);
        long rows = 0;
        for (var row = picked.top().next(); row != null; row = picked.top().next()) {
            change.remove(picked.source().address());
            rows++;
        }
        changing(change::apply);
        return new Result.Changed("deleted", rows);
    }

    /** Runs the part of a statement that writes. All checks are done, so only storage can fail. */
    private void changing(Runnable change) {
        try {
            change.run();
        } catch (RuntimeException e) {
            failure = e;
            throw e;
        }
    }

    // Names

    private Table table(String sql, Name name) {
        Table table = catalog.table(name.text());
        if (table != null) return table;
        List<String> names = catalog.tables().stream().map(Table::name).toList();
        String meant = Spelling.closestName(name.text(), names);
        String advice = " The tables are " + Binder.someOf(names) + ".";
        if (names.isEmpty()) advice = " There are no tables yet.";
        if (meant != null) advice = " Did you mean " + meant + "?";
        throw new SqlException(sql, name.span(), "there is no table " + name.text() + "." + advice);
    }

    private static int column(String sql, Table table, Name name) {
        int column = table.column(name.text());
        if (column >= 0) return column;
        throw Scope.noColumn(
                sql, name.span(), name.text(), Scope.of(sql, table, name).uses(), false);
    }

    private static SqlException twice(String sql, Name name) {
        return new SqlException(sql, name.span(), "column " + name.text() + " is named twice");
    }

    // Keeping it safe

    /** Writes every change to storage and waits until it is there. */
    public void flush() {
        pool.flush();
    }

    @Override
    public void close() {
        pool.close();
    }

    /**
     * Reads everything and fails if something does not fit together: an index that misses a row or
     * points to a wrong one, a primary key that is there twice, or a page that nobody owns.
     */
    public void check() {
        for (Table table : catalog.tables()) {
            long live = 0;
            for (RowCursor rows = table.rows().scan(); rows.next(); ) {
                if (rows.row().deletedBy() == 0) live++;
            }
            for (Index index : table.indexes()) check(table, index, live);
        }
        space.checkEveryPageIsUsedOnce(catalog.pages());
    }

    private static void check(Table table, Index index, long live) {
        String name = table.name() + ", index " + index.name() + ": ";
        var seen = new TreeSet<Value>(Values::order);
        long found = 0;
        for (Cursor cursor = index.tree().scan(KeyRange.all()); cursor.next(); ) {
            RowAddress address = cursor.row();
            Row row = table.rows().read(address);
            Value value = row.values().get(index.column());
            if (!cursor.hasKey(value)) {
                throw new IllegalStateException(name + address + " is under a wrong key");
            }
            if (row.deletedBy() != 0) continue;
            found++;
            if (index.primaryKey() && !seen.add(value)) {
                throw new IllegalStateException(name + value + " is there twice");
            }
        }
        if (found != live) {
            throw new IllegalStateException(name + found + " rows, but the table has " + live);
        }
    }
}
