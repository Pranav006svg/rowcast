package rowcast.experiment.sql;

import java.io.IOException;
import java.lang.reflect.RecordComponent;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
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
 * Runs a few queries on a small library and writes the events of each to a JSON file, for the
 * website to play. The events say what changes, so a file also holds what was there before: who
 * owns each page, what the nodes of the trees contain and what the pool kept. All of that comes
 * from events too.
 *
 * <p>The people, the loans and most books are made up, from a fixed seed, so every run writes the
 * same files. Science books are lent more often and come back later than others.
 */
public final class RecordRuns {
    private static final long SEED = 20270101;
    private static final int MEMBERS = 1_200;
    private static final int LOANS = 400;
    private static final int FRAMES = 12;

    /** A longer trace is cut off here. Its file says how many events there really were. */
    private static final int MOST_EVENTS = 12_000;

    /**
     * A query with a short name and what it asks in plain English. The method is the way to join,
     * or null for the usual rule.
     */
    private record Run(String id, String name, String question, JoinMethod method, String sql) {}

    private static final List<Run> RUNS =
            List.of(
                    new Run(
                            "science-books-out",
                            "Science books out",
                            "Which science books are still out, who has them, and when were they"
                                    + " due?",
                            JoinMethod.INDEX,
                            """
                            SELECT m.name, b.title, l.due
                            FROM loans l
                            JOIN members m ON m.id = l.member
                            JOIN books b ON b.code = l.book
                            WHERE l.returned IS NULL
                              AND b.topic = 'Science'
                            ORDER BY l.due
                            LIMIT 8\
                            """),
                    new Run(
                            "one-member",
                            "One member",
                            "Who is member 788, and when did they join?",
                            null,
                            """
                            SELECT name, joined
                            FROM members
                            WHERE id = 788\
                            """),
                    new Run(
                            "popular-topics",
                            "Popular topics",
                            "Which topics were borrowed more than 40 times?",
                            null,
                            """
                            SELECT b.topic, COUNT(*) AS times
                            FROM loans l
                            JOIN books b ON b.code = l.book
                            GROUP BY b.topic
                            HAVING COUNT(*) > 40
                            ORDER BY times DESC\
                            """),
                    new Run(
                            "who-borrowed-cosmos",
                            "Cosmos readers",
                            "Who has borrowed Cosmos, and when was it due?",
                            JoinMethod.INDEX,
                            """
                            SELECT m.name, l.due
                            FROM books b
                            JOIN loans l ON l.book = b.code
                            JOIN members m ON m.id = l.member
                            WHERE b.title = 'Cosmos'
                            ORDER BY l.due\
                            """),
                    new Run(
                            "never-borrowed",
                            "Never borrowed",
                            "Which books has nobody borrowed?",
                            JoinMethod.NESTED_LOOP,
                            """
                            SELECT b.code, b.title
                            FROM books b
                            LEFT JOIN loans l ON l.book = b.code
                            WHERE l.id IS NULL\
                            """),
                    new Run(
                            "out-in-chennai",
                            "Out in Chennai",
                            "Which books lent in Chennai are still out, who wrote them, and who"
                                    + " has them?",
                            null,
                            """
                            SELECT b.title, a.name AS author, m.name, r.name AS branch
                            FROM loans l
                            JOIN members m ON m.id = l.member
                            JOIN books b ON b.code = l.book
                            JOIN authors a ON a.id = b.author
                            JOIN branches r ON r.id = l.branch
                            JOIN cities c ON c.id = r.city
                            WHERE l.returned IS NULL
                              AND c.name = 'Chennai'
                            ORDER BY b.title
                            LIMIT 10\
                            """));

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

    private static final String[] SCIENCE_AUTHORS = {
        "Carl Sagan",
        "Richard Dawkins",
        "Rachel Carson",
        "James Gleick",
        "James Watson",
        "Charles Darwin",
        "Stephen Hawking",
        "Primo Levi",
        "Albert Einstein",
        "Elizabeth Kolbert"
    };
    private static final String[] CITIES = {"Chennai", "Delhi", "Mumbai"};
    private static final String[] BRANCHES = {"Lake Road", "Station", "Old Town", "Hill", "Port"};

    private final Map<Integer, Integer> owners = new TreeMap<>();
    private final Map<Integer, TraceEvent.TreeNode> nodes = new TreeMap<>();

    private RecordRuns() {}

    public static void main(String[] args) throws IOException {
        Path folder = Files.createDirectories(Path.of(args[0]));
        Path file = Files.createTempFile("rowcast-runs", ".db");
        try {
            Files.delete(file); // The storage wants to make the file itself.
            new RecordRuns().record(file, folder);
        } finally {
            Files.deleteIfExists(file);
        }
    }

    private void record(Path file, Path folder) throws IOException {
        try (var database = new Database(new FileStorage(file), 1_000, Trace.to(this::made))) {
            fill(database);
        }
        var index = new ArrayList<Object>();
        for (Run run : RUNS) {
            Map<String, Object> recorded = play(file, run);
            Path target = folder.resolve(run.id + ".json");
            Files.writeString(target, json(recorded) + "\n");
            System.out.printf(
                    "%s: %,d events, %,d bytes%n",
                    run.id, recorded.get("total"), Files.size(target));
            var summary = new LinkedHashMap<String, Object>();
            for (String part : List.of("id", "name", "question", "sql")) {
                summary.put(part, recorded.get(part));
            }
            index.add(summary);
        }
        Files.writeString(folder.resolve("index.json"), json(index) + "\n");
    }

    private void made(TraceEvent event) {
        switch (event) {
            case TraceEvent.PageTaken taken -> owners.put(taken.page(), taken.owner());
            case TraceEvent.PageFreed freed -> owners.remove(freed.page());
            case TraceEvent.TreeNode node -> nodes.put(node.page(), node);
            case TraceEvent.TreeInsert added -> nodes.put(added.page(), with(added));
            default -> {}
        }
    }

    /** The leaf with the new key. The engine tells all of a node only when it writes it anew. */
    private TraceEvent.TreeNode with(TraceEvent.TreeInsert added) {
        TraceEvent.TreeNode leaf = nodes.get(added.page());
        var keys = new ArrayList<>(leaf == null ? List.<String>of() : leaf.keys());
        keys.add(added.position(), added.key());
        int next = leaf == null ? 0 : leaf.next();
        return new TraceEvent.TreeNode(added.tree(), added.page(), 0, keys, List.of(), next);
    }

    /** Opens the file again with a small pool, so that the query has to read and give up pages. */
    private Map<String, Object> play(Path file, Run run) {
        var events = new ArrayList<TraceEvent>();
        try (var database = new Database(new FileStorage(file), FRAMES, Trace.to(events::add))) {
            var all = new LinkedHashMap<String, Object>();
            all.put("id", run.id);
            all.put("name", run.name);
            all.put("question", run.question);
            all.put("sql", run.sql);
            all.put("frames", FRAMES);
            all.put("tables", tables(database.tables()));
            all.put("owners", owners);
            all.put("pool", pool(events));

            events.clear();
            database.joinWith(run.method);
            var result = (Result.Rows) database.run(run.sql);
            List<Integer> trees =
                    events.stream()
                            .filter(event -> event instanceof TraceEvent.PlanStep)
                            .map(event -> ((TraceEvent.PlanStep) event).tree())
                            .toList();
            all.put(
                    "nodes",
                    nodes.values().stream().filter(node -> trees.contains(node.tree())).toList());
            all.put("columns", result.columns());
            all.put(
                    "rows",
                    result.rows().stream()
                            .map(row -> row.stream().map(SqlWriter::write).toList())
                            .toList());
            all.put("total", events.size());
            List<TraceEvent> kept =
                    List.copyOf(events.subList(0, Math.min(events.size(), MOST_EVENTS)));
            all.put("fields", fields(kept));
            all.put("events", kept.stream().map(RecordRuns::values).toList());
            return all;
        }
    }

    /** The names of the parts of each kind of event, so that they are not repeated every time. */
    private static Map<String, List<String>> fields(List<TraceEvent> events) {
        var fields = new TreeMap<String, List<String>>();
        for (TraceEvent event : events) {
            fields.computeIfAbsent(
                    event.getClass().getSimpleName(),
                    name ->
                            Arrays.stream(event.getClass().getRecordComponents())
                                    .map(RecordComponent::getName)
                                    .toList());
        }
        return fields;
    }

    /** The kind of an event and then its parts, in the order of {@link #fields}. */
    private static List<Object> values(TraceEvent event) {
        var values = new ArrayList<Object>();
        values.add(event.getClass().getSimpleName());
        values.addAll(parts((Record) event).values());
        return values;
    }

    private static Map<String, Object> parts(Record record) {
        var parts = new LinkedHashMap<String, Object>();
        for (RecordComponent part : record.getClass().getRecordComponents()) {
            try {
                parts.put(part.getName(), part.getAccessor().invoke(record));
            } catch (ReflectiveOperationException e) {
                throw new IllegalStateException("cannot read " + part, e);
            }
        }
        return parts;
    }

    private static void fill(Database database) {
        var random = new Random(SEED);
        database.run("CREATE TABLE members (id INT PRIMARY KEY, name TEXT NOT NULL, joined DATE)");
        database.run(
                "CREATE TABLE books (code TEXT NOT NULL, title TEXT NOT NULL, topic TEXT,"
                        + " author INT)");
        database.run("CREATE TABLE authors (id INT PRIMARY KEY, name TEXT NOT NULL)");
        database.run("CREATE TABLE cities (id INT PRIMARY KEY, name TEXT NOT NULL)");
        database.run("CREATE TABLE branches (id INT PRIMARY KEY, name TEXT NOT NULL, city INT)");
        database.run(
                "CREATE TABLE loans (id INT PRIMARY KEY, member INT, book TEXT, branch INT,"
                        + " due DATE,"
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
            int author = i % TOPICS.length == 0 ? number + 1 : 11 + random.nextInt(20);
            books.add("('B%02d', '%s', '%s', %d)".formatted(i + 1, title, topic, author));
        }
        insert(database, "books", books);

        var authors = new ArrayList<String>();
        for (int id = 1; id <= 30; id++) {
            String name =
                    id <= SCIENCE_AUTHORS.length
                            ? SCIENCE_AUTHORS[id - 1]
                            : pick(FIRST, random) + " " + pick(LAST, random);
            authors.add("(%d, '%s')".formatted(id, name));
        }
        insert(database, "authors", authors);
        for (int i = 0; i < CITIES.length; i++) {
            database.run("INSERT INTO cities VALUES (%d, '%s')".formatted(i + 1, CITIES[i]));
        }
        for (int i = 0; i < BRANCHES.length; i++) {
            int city = 1 + i % CITIES.length;
            database.run(
                    "INSERT INTO branches VALUES (%d, '%s', %d)"
                            .formatted(i + 1, BRANCHES[i], city));
        }

        var loans = new ArrayList<String>();
        for (int id = 1; id <= LOANS; id++) {
            boolean science = random.nextInt(100) < 30;
            int book = random.nextInt(SCIENCE.length) * TOPICS.length;
            if (!science) book += 1 + random.nextInt(TOPICS.length - 1);
            LocalDate due = LocalDate.of(2026, 9, 1).plusDays(random.nextInt(120));
            boolean out = random.nextInt(100) < (science ? 40 : 15);
            String returned = out ? "NULL" : "'" + due.minusDays(random.nextInt(12)) + "'";
            loans.add(
                    "(%d, %d, 'B%02d', %d, '%s', %s)"
                            .formatted(
                                    id,
                                    1 + random.nextInt(MEMBERS),
                                    book + 1,
                                    1 + random.nextInt(BRANCHES.length),
                                    due,
                                    returned));
        }
        insert(database, "loans", loans);
        database.run("CREATE INDEX loans_by_book ON loans (book)");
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

    /** Writes lists, maps, records, numbers, booleans and texts. */
    private static String json(Object value) {
        return switch (value) {
            case null -> "null";
            case Number number -> number.toString();
            case Boolean bool -> bool.toString();
            case Collection<?> list ->
                    "[" + String.join(",", list.stream().map(RecordRuns::json).toList()) + "]";
            case Map<?, ?> map -> {
                var parts = new ArrayList<String>();
                map.forEach((key, item) -> parts.add(quoted(key.toString()) + ":" + json(item)));
                yield "{" + String.join(",", parts) + "}";
            }
            case Record record -> json(parts(record));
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
