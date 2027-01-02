package rowcast.browser;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.LongSupplier;
import rowcast.catalog.Column;
import rowcast.catalog.Index;
import rowcast.catalog.Table;
import rowcast.query.Database;
import rowcast.query.JoinMethod;
import rowcast.query.Result;
import rowcast.sql.SqlException;
import rowcast.sql.SqlWriter;
import rowcast.storage.MemoryStorage;
import rowcast.storage.Storage;
import rowcast.trace.Trace;
import rowcast.trace.TraceEvent;

/**
 * One visitor with their own copy of the library. Runs a statement and gives back JSON with
 * everything the page needs to draw it: what was there before, and every event that followed.
 *
 * <p>A statement that reaches a limit is stopped wherever it is, even in the middle of a change. So
 * the pages are copied before each statement, and then the copy takes their place. A real database
 * does this with a log, which Rowcast does not have yet.
 *
 * <p>The recordings of the site are made here too, so a recording is what a visitor would have got.
 */
final class Session {
    /** Few places, so that a query has to read pages and give them up, as with a large table. */
    private static final int FRAMES = 12;

    /** As many rows of a result as the page shows. */
    static final int ROWS_SHOWN = 100;

    private static byte[] library;

    private final Limits limits;
    private final LongSupplier clock;
    private MemoryStorage storage;
    private Database database;
    private Watch watch;

    /** Opens these pages, or a fresh library if they are null. */
    Session(byte[] pages, Limits limits, LongSupplier clock) {
        this.limits = limits;
        this.clock = clock;
        open(pages == null ? library() : pages);
    }

    private static byte[] library() {
        if (library == null) {
            var storage = new MemoryStorage();
            var database = new Database(storage, 1_000, Trace.OFF);
            Library.fill(database);
            database.flush();
            library = copy(storage);
        }
        return library;
    }

    private void open(byte[] pages) {
        storage = storageWith(pages);
        watch = new Watch(limits, clock);
        watch.begin();
        database = new Database(storage, FRAMES, Trace.to(watch::happened));
    }

    private static MemoryStorage storageWith(byte[] pages) {
        var storage = new MemoryStorage();
        byte[] page = new byte[Storage.PAGE_SIZE];
        for (int at = 0; at < pages.length; at += page.length) {
            System.arraycopy(pages, at, page, 0, page.length);
            storage.write(storage.allocate(), page);
        }
        return storage;
    }

    /** All pages one after another. Every change is in them, so they can be opened again. */
    byte[] pages() {
        return copy(storage);
    }

    private static byte[] copy(Storage storage) {
        byte[] pages = new byte[storage.pageCount() * Storage.PAGE_SIZE];
        byte[] page = new byte[Storage.PAGE_SIZE];
        for (int id = 0; id < storage.pageCount(); id++) {
            storage.read(id, page);
            System.arraycopy(page, 0, pages, id * page.length, page.length);
        }
        return pages;
    }

    /** A second look at pages, so that looking does not change what the visitor's pool keeps. */
    private static Database look(Storage storage) {
        return new Database(storage, FRAMES, Trace.OFF);
    }

    /** Runs one statement, with this way to join or the usual one if it is null. */
    String run(String sql, JoinMethod method) {
        return Json.write(answer(sql, method));
    }

    Map<String, Object> answer(String sql, JoinMethod method) {
        if (sql.length() > limits.letters()) {
            return problem(
                    "refused",
                    "This is too long. A statement may have 5,000 characters here, and it has "
                            + sql.length()
                            + ".");
        }
        byte[] before = pages();
        Database look = look(storageWith(before));
        var answer = new LinkedHashMap<String, Object>();
        answer.put("outcome", "rows");
        answer.put("message", null);
        answer.put("sql", sql);
        answer.put("frames", FRAMES);
        answer.put("tables", null); // Known only afterwards, but it reads better here.
        answer.put("owners", look.pageOwners());
        answer.put("pool", watch.pool());

        List<String> columns = List.of();
        List<List<String>> rows = List.of();
        long rowCount = 0;
        watch.begin();
        Watch watched = watch;
        try {
            database.joinWith(method);
            switch (database.run(sql)) {
                case Result.Rows result -> {
                    columns = result.columns();
                    rowCount = result.rows().size();
                    rows =
                            result.rows().stream()
                                    .limit(ROWS_SHOWN)
                                    .map(row -> row.stream().map(SqlWriter::write).toList())
                                    .toList();
                }
                case Result.Changed changed -> {
                    answer.put("outcome", "changed");
                    String noun = changed.rows() == 1 ? " row " : " rows ";
                    answer.put("message", changed.rows() + noun + changed.how() + ".");
                }
                case Result.Created created -> {
                    answer.put("outcome", "changed");
                    answer.put("message", "Made " + created.what() + ".");
                }
            }
            database.flush(); // There is no log, so this is what keeps a change.
        } catch (SqlException e) {
            var problem = problem("error", e.problem());
            problem.put("place", e.place());
            problem.put("start", e.span().start());
            problem.put("end", e.span().end());
            return problem;
        } catch (Limits.Reached e) {
            open(before);
            answer.put("outcome", "stopped");
            answer.put("message", "Stopped, because " + e.getMessage() + ". Nothing was changed.");
        } catch (RuntimeException e) {
            open(before);
            return problem(
                    "broken",
                    "Something inside Rowcast broke. That is a mistake in the engine, not in your"
                            + " SQL. It said: "
                            + e.getMessage());
        }
        List<TraceEvent> events = watched.kept();
        answer.put("tables", tables(database.tables()));
        answer.put("nodes", nodes(look.tables(), events));
        answer.put("columns", columns);
        answer.put("rows", rows);
        answer.put("rowCount", rowCount);
        answer.put("total", watched.total());
        answer.put("fields", fields(events));
        answer.put("events", events.stream().map(Session::listed).toList());
        return answer;
    }

    private Map<String, Object> problem(String outcome, String message) {
        var answer = new LinkedHashMap<String, Object>();
        answer.put("outcome", outcome);
        answer.put("message", message);
        answer.put("tables", tables(database.tables()));
        return answer;
    }

    /** The nodes of the indexes that the plan searches, as they were before. */
    private static List<TraceEvent.TreeNode> nodes(List<Table> tables, List<TraceEvent> events) {
        var searched = new ArrayList<Integer>();
        for (TraceEvent event : events) {
            if (event instanceof TraceEvent.PlanStep step) searched.add(step.tree());
        }
        var nodes = new TreeMap<Integer, TraceEvent.TreeNode>();
        for (Table table : tables) {
            for (Index index : table.indexes()) {
                if (!searched.contains(index.tree().root())) continue;
                for (var node : index.tree().nodes()) nodes.put(node.page(), node);
            }
        }
        return List.copyOf(nodes.values());
    }

    private static List<Object> tables(List<Table> tables) {
        var all = new ArrayList<Object>();
        for (Table table : tables) {
            var one = new LinkedHashMap<String, Object>();
            one.put("name", table.name());
            one.put("columns", table.columns().stream().map(Column::name).toList());
            one.put("types", table.columns().stream().map(Column::type).toList());
            one.put("page", table.rows().firstPage());
            var indexes = new ArrayList<Object>();
            for (Index index : table.indexes()) {
                var tree = new LinkedHashMap<String, Object>();
                tree.put("column", table.columns().get(index.column()).name());
                tree.put("primaryKey", index.primaryKey());
                tree.put("root", index.tree().root());
                indexes.add(tree);
            }
            one.put("indexes", indexes);
            all.add(one);
        }
        return all;
    }

    /** The names of the parts of each kind of event, so that they are not repeated every time. */
    private static Map<String, List<String>> fields(List<TraceEvent> events) {
        var fields = new TreeMap<String, List<String>>();
        for (TraceEvent event : events) {
            EventParts parts = EventParts.of(event);
            fields.putIfAbsent(parts.kind(), parts.names());
        }
        return fields;
    }

    /** The kind of an event and then its parts, in the order of {@link #fields}. */
    private static List<Object> listed(TraceEvent event) {
        EventParts parts = EventParts.of(event);
        var list = new ArrayList<Object>();
        list.add(parts.kind());
        list.addAll(parts.values());
        return list;
    }
}
