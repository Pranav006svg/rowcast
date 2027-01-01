package rowcast.experiment.sql;

import java.io.IOException;
import java.lang.reflect.RecordComponent;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.TreeMap;
import rowcast.catalog.Column;
import rowcast.catalog.Index;
import rowcast.catalog.Table;
import rowcast.disk.FileStorage;
import rowcast.query.Database;
import rowcast.query.JoinMethod;
import rowcast.query.Result;
import rowcast.sql.SqlWriter;
import rowcast.trace.Trace;
import rowcast.trace.TraceEvent;

/**
 * Runs one query on a small library and writes every event of it to a JSON file, for the website to
 * play. The events say what changes, so the file also holds what was there before: who owns each
 * page, what each tree node contains and what the pool kept. All of that comes from events too.
 *
 * <p>The people and loans are made up, from a fixed seed. Science books are lent more often and
 * come back later than others.
 */
public final class RecordTrace {
    private static final long SEED = 20270101;
    private static final int MEMBERS = 1_200;
    private static final int LOANS = 400;
    private static final int FRAMES = 12;

    private static final String QUERY =
            """
            SELECT m.name, b.title, l.due
            FROM loans l
            JOIN members m ON m.id = l.member
            JOIN books b ON b.code = l.book
            WHERE l.returned IS NULL
              AND b.topic = 'Science'
            ORDER BY l.due
            LIMIT 8\
            """;

    private static final String[] FIRST = {
        "Asha", "Bala", "Charu", "Dev", "Esha", "Farid", "Gita", "Hari", "Isha", "Jai", "Kavya",
        "Latha", "Mohan", "Nila", "Omar", "Priya", "Ravi", "Sana", "Tara", "Uma", "Vikram", "Zoya"
    };
    private static final String[] LAST = {
        "Rao", "Iyer", "Khan", "Das", "Nair", "Bose", "Shah", "Reddy", "Joshi", "Menon", "Gill"
    };
    private static final String[] TOPICS = {
        "Science", "History", "Fiction", "Poetry", "Travel", "Art", "Cooking", "Music"
    };
    private static final String[] SCIENCE = {
        "Cosmos",
        "The Selfish Gene",
        "Silent Spring",
        "Chaos",
        "The Double Helix",
        "On the Origin of Species",
        "A Brief History of Time",
        "The Periodic Table",
        "Relativity",
        "The Sixth Extinction"
    };

    private RecordTrace() {}

    public static void main(String[] args) throws IOException {
        Path target = Path.of(args[0]);
        Files.createDirectories(target.toAbsolutePath().getParent());
        Path file = Files.createTempFile("rowcast-trace", ".db");
        try {
            Files.delete(file); // The storage wants to make the file itself.
            Files.writeString(target, record(file));
        } finally {
            Files.deleteIfExists(file);
        }
        System.out.println("wrote " + target + ", " + Files.size(target) + " bytes");
    }

    private static String record(Path file) {
        var owners = new TreeMap<Integer, Integer>();
        var nodes = new TreeMap<Integer, TraceEvent.TreeNode>();
        var making =
                Trace.to(event -> {
                    switch (event) {
                        case TraceEvent.PageTaken taken -> owners.put(taken.page(), taken.owner());
                        case TraceEvent.PageFreed freed -> owners.remove(freed.page());
                        case TraceEvent.TreeNode node -> nodes.put(node.page(), node);
                        default -> {}
                    }
                });
        try (var database = new Database(new FileStorage(file), 1_000, making)) {
            fill(database);
        }

        // Opened again with a small pool, so that the query has to read pages and give some up.
        var events = new ArrayList<TraceEvent>();
        try (var database = new Database(new FileStorage(file), FRAMES, Trace.to(events::add))) {
            var pool = pool(events);
            var tables = tables(database.tables());
            events.clear();
            database.joinWith(JoinMethod.INDEX); // Where there is one. Books has none on its code.
            var result = (Result.Rows) database.run(QUERY);

            var before = new LinkedHashMap<String, Object>();
            before.put("owners", owners);
            before.put("nodes", nodes.values());
            before.put("pool", pool);
            var all = new LinkedHashMap<String, Object>();
            all.put("sql", QUERY);
            all.put("frames", FRAMES);
            all.put("tables", tables);
            all.put("before", before);
            all.put("columns", result.columns());
            all.put(
                    "rows",
                    result.rows().stream()
                            .map(row -> row.stream().map(SqlWriter::write).toList())
                            .toList());
            all.put("events", List.copyOf(events));
            return json(all) + "\n";
        }
    }

    private static void fill(Database database) {
        var random = new Random(SEED);
        database.run("CREATE TABLE members (id INT PRIMARY KEY, name TEXT NOT NULL, joined DATE)");
        database.run("CREATE TABLE books (code TEXT NOT NULL, title TEXT NOT NULL, topic TEXT)");
        database.run(
                "CREATE TABLE loans (id INT PRIMARY KEY, member INT, book TEXT, due DATE,"
                        + " returned DATE)");

        var members = new ArrayList<String>();
        for (int id = 1; id <= MEMBERS; id++) {
            String name = pick(FIRST, random) + " " + pick(LAST, random);
            LocalDate joined = LocalDate.of(2020, 1, 1).plusDays(random.nextInt(2_000));
            members.add("(%d, '%s', '%s')".formatted(id, name, joined));
        }
        insert(database, "members", members);

        var books = new ArrayList<String>();
        for (int i = 0; i < TOPICS.length * SCIENCE.length; i++) {
            String topic = TOPICS[i % TOPICS.length];
            int number = i / TOPICS.length;
            String title = i % TOPICS.length == 0 ? SCIENCE[number] : topic + " " + (number + 1);
            books.add("('B%02d', '%s', '%s')".formatted(i + 1, title, topic));
        }
        insert(database, "books", books);

        var loans = new ArrayList<String>();
        for (int id = 1; id <= LOANS; id++) {
            boolean science = random.nextInt(100) < 30;
            int book = random.nextInt(SCIENCE.length) * TOPICS.length;
            if (!science) book += 1 + random.nextInt(TOPICS.length - 1);
            LocalDate due = LocalDate.of(2026, 9, 1).plusDays(random.nextInt(120));
            boolean out = random.nextInt(100) < (science ? 40 : 15);
            String returned = out ? "NULL" : "'" + due.minusDays(random.nextInt(12)) + "'";
            loans.add(
                    "(%d, %d, 'B%02d', '%s', %s)"
                            .formatted(id, 1 + random.nextInt(MEMBERS), book + 1, due, returned));
        }
        insert(database, "loans", loans);
    }

    private static String pick(String[] words, Random random) {
        return words[random.nextInt(words.length)];
    }

    private static void insert(Database database, String table, List<String> rows) {
        for (int i = 0; i < rows.size(); i += 100) {
            List<String> some = rows.subList(i, Math.min(i + 100, rows.size()));
            database.run("INSERT INTO " + table + " VALUES " + String.join(", ", some));
        }
    }

    /** Which page is in each used frame after these events. */
    private static Map<Integer, Integer> pool(List<TraceEvent> events) {
        var frames = new TreeMap<Integer, Integer>();
        for (TraceEvent event : events) {
            switch (event) {
                case TraceEvent.PoolMiss(int page, int frame) -> frames.put(frame, page);
                case TraceEvent.PoolNew(int page, int frame) -> frames.put(frame, page);
                case TraceEvent.PoolEvict(int page, int frame) -> frames.remove(frame);
                default -> {}
            }
        }
        return frames;
    }

    private static List<Object> tables(List<Table> tables) {
        var all = new ArrayList<Object>();
        for (Table table : tables) {
            var one = new LinkedHashMap<String, Object>();
            one.put("name", table.name());
            one.put("columns", table.columns().stream().map(Column::name).toList());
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

    /** Writes lists, maps, records, numbers, booleans and texts. An event also gets its name. */
    private static String json(Object value) {
        return switch (value) {
            case null -> "null";
            case Number number -> number.toString();
            case Boolean bool -> bool.toString();
            case Collection<?> list ->
                    "[" + String.join(",", list.stream().map(RecordTrace::json).toList()) + "]";
            case Map<?, ?> map -> {
                var parts = new ArrayList<String>();
                map.forEach((key, item) -> parts.add(quoted(key.toString()) + ":" + json(item)));
                yield "{" + String.join(",", parts) + "}";
            }
            case TraceEvent event -> {
                var parts = new LinkedHashMap<String, Object>();
                parts.put("event", event.getClass().getSimpleName());
                for (RecordComponent part : event.getClass().getRecordComponents()) {
                    try {
                        parts.put(part.getName(), part.getAccessor().invoke(event));
                    } catch (ReflectiveOperationException e) {
                        throw new IllegalStateException("cannot read " + part, e);
                    }
                }
                yield json(parts);
            }
            default -> quoted(value.toString());
        };
    }

    private static String quoted(String text) {
        var out = new StringBuilder("\"");
        for (char c : text.toCharArray()) {
            switch (c) {
                case '"' -> out.append("\\\"");
                case '\\' -> out.append("\\\\");
                default -> {
                    if (c < 0x20) out.append(String.format("\\u%04x", (int) c));
                    else out.append(c);
                }
            }
        }
        return out.append('"').toString();
    }
}
