package rowcast.query;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import rowcast.disk.FileStorage;
import rowcast.row.Value;
import rowcast.sql.SqlException;
import rowcast.storage.MemoryStorage;
import rowcast.trace.Trace;
import rowcast.trace.TraceEvent;

/** Runs the same statements in Rowcast and in SQLite, which has to agree. */
class SqliteTest {
    private static final long SEED = 20261229;
    private static final int TABLES = 12;
    private static final int STATEMENTS = 150;

    @TempDir Path folder;

    private int queries;
    private int withRows;
    private int throughIndex;
    private int changes;
    private int refused;
    private int reopened;

    // Random statements

    /**
     * One Rowcast database has indexes on every column, the other never uses one. After every
     * change all three must hold the same rows. The seeds run side by side.
     */
    @ParameterizedTest
    @ValueSource(ints = {1, 2, 3, 4, 5, 6, 7, 8})
    void randomStatementsGiveTheSameAnswers(int part) throws SQLException {
        var random = new Random(SEED * 100 + part);
        for (int table = 0; table < TABLES; table++) oneTable(random, "p" + part + "t" + table);
        System.out.printf(
                "part %d: %d queries, %d with rows, %d index searches; %d changes, %d refused;"
                        + " reopened %d times%n",
                part, queries, withRows, throughIndex, changes, refused, reopened);
        assertTrue(withRows > queries / 3, "most queries found nothing: " + withRows);
        assertTrue(throughIndex > queries / 5, "hardly any index was used: " + throughIndex);
        assertTrue(refused > 20 && refused < changes / 2, "refused " + refused);
    }

    private void oneTable(Random random, String name) throws SQLException {
        var make = new RandomQueries(random);
        Path indexedFile = folder.resolve(name + "-indexed.db");
        Path plainFile = folder.resolve(name + "-plain.db");
        try (var sqlite = DriverManager.getConnection("jdbc:sqlite::memory:")) {
            var indexed = open(indexedFile, true);
            var plain = open(plainFile, false);
            try {
                execute(sqlite, make.createTable(true));
                indexed.run(make.createTable(false));
                plain.run(make.createTable(false));
                boolean indexFirst = random.nextBoolean();
                if (indexFirst) addIndexes(indexed, make);
                for (int i = random.nextInt(12); i > 0; i--) {
                    change(sqlite, List.of(indexed, plain), make.insert(random.nextInt(1, 9)));
                }
                if (!indexFirst) addIndexes(indexed, make);

                for (int i = 0; i < STATEMENTS; i++) {
                    if (random.nextInt(20) == 0) {
                        indexed.close();
                        plain.close();
                        indexed = open(indexedFile, true);
                        plain = open(plainFile, false);
                        reopened++;
                    }
                    var both = List.of(indexed, plain);
                    switch (random.nextInt(12)) {
                        case 0 -> change(sqlite, both, make.insert(random.nextInt(1, 5)));
                        case 1 -> update(sqlite, both, make.update());
                        case 2 -> {
                            if (random.nextInt(3) == 0) change(sqlite, both, make.delete());
                        }
                        default -> query(sqlite, both, make.select());
                    }
                }
            } finally {
                indexed.close();
                plain.close();
            }
        }
    }

    private final List<TraceEvent.PlanStep> steps = new ArrayList<>(); // Of the last statement.

    private Database open(Path file, boolean useIndexes) {
        var trace =
                Trace.to(event -> {
                    if (event instanceof TraceEvent.PlanStep step) steps.add(step);
                    if (event instanceof TraceEvent.PlanStep step
                            && step.kind() == TraceEvent.PlanStep.Kind.INDEX) throughIndex++;
                });
        var database = new Database(new FileStorage(file), 6, trace);
        database.useIndexes(useIndexes);
        return database;
    }

    private static void addIndexes(Database database, RandomQueries make) {
        for (var field : make.fields) {
            if (field == make.key()) continue;
            database.run("CREATE INDEX by_" + field.name() + " ON t (" + field.name() + ")");
        }
    }

    private void query(Connection sqlite, List<Database> both, RandomQueries.Select select)
            throws SQLException {
        List<List<Object>> expected = rows(sqlite, select.sql());
        for (Database database : both) {
            steps.clear();
            List<List<Object>> found = rows(database, select.sql());
            for (var step : steps) StepPartsTest.check(select.sql(), step);
            int sorted = select.sortedBy();
            assertEquals(firsts(expected, sorted), firsts(found, sorted), select::sql);
            if (select.exact()) assertEquals(expected, found, select::sql);
            else assertEquals(anyOrder(expected), anyOrder(found), select::sql);
        }
        queries++;
        if (!expected.isEmpty()) withRows++;
    }

    static List<List<Object>> firsts(List<List<Object>> rows, int columns) {
        return rows.stream().map(row -> row.subList(0, columns)).toList();
    }

    static List<String> anyOrder(List<List<Object>> rows) {
        return rows.stream().map(String::valueOf).sorted().toList();
    }

    private void change(Connection sqlite, List<Database> both, String sql) throws SQLException {
        change(sqlite, both, sql, List.of(sql));
    }

    private void update(Connection sqlite, List<Database> both, RandomQueries.Update update)
            throws SQLException {
        var steps = new ArrayList<>(List.of(update.first()));
        if (update.second() != null) steps.add(update.second());
        change(sqlite, both, update.sql(), steps);
    }

    /** Both must accept the change, or both must refuse it and keep every row as it was. */
    private void change(Connection sqlite, List<Database> both, String sql, List<String> inSqlite)
            throws SQLException {
        long expected = -1;
        execute(sqlite, "BEGIN");
        try (var statement = sqlite.createStatement()) {
            long count = 0;
            for (String step : inSqlite) {
                int rows = statement.executeUpdate(step);
                if (step.equals(inSqlite.getFirst())) count = rows;
            }
            expected = count;
        } catch (SQLException e) {
            assertTrue(e.getMessage().contains("CONSTRAINT"), e.getMessage() + "\n" + sql);
        }
        execute(sqlite, expected < 0 ? "ROLLBACK" : "COMMIT");
        changes++;
        if (expected < 0) refused++;

        for (Database database : both) {
            long found = -1;
            try {
                steps.clear();
                found = ((Result.Changed) database.run(sql)).rows();
                for (var step : steps) StepPartsTest.check(sql, step);
            } catch (SqlException e) {
                boolean rule = e.problem().contains("two rows") || e.problem().contains("needs a");
                assertTrue(rule, () -> e.getMessage());
            }
            assertEquals(expected, found, sql);
            String all = "SELECT * FROM t ORDER BY id";
            assertEquals(rows(sqlite, all), rows(database, all), sql);
            database.check();
        }
    }

    // Answers in one form: whole numbers, fractions, texts and nulls, as SQLite has them

    static List<List<Object>> rows(Database database, String sql) {
        var rows = new ArrayList<List<Object>>();
        for (List<Value> row : ((Result.Rows) database.run(sql)).rows()) {
            var values = new ArrayList<Object>();
            for (Value value : row) {
                values.add(
                        switch (value) {
                            case Value.Null none -> null;
                            case Value.Int(long number) -> number;
                            case Value.Decimal(BigDecimal number) -> exact(number.doubleValue());
                            case Value.Text(String text) -> text;
                            case Value.Bool(boolean yes) -> yes ? 1L : 0L;
                            case Value.Date(var day) -> day.toString();
                        });
            }
            rows.add(values);
        }
        return rows;
    }

    static List<List<Object>> rows(Connection sqlite, String sql) throws SQLException {
        var rows = new ArrayList<List<Object>>();
        try (var statement = sqlite.createStatement();
                ResultSet result = statement.executeQuery(sql)) {
            int columns = result.getMetaData().getColumnCount();
            while (result.next()) {
                var values = new ArrayList<Object>();
                for (int i = 1; i <= columns; i++) {
                    Object value = result.getObject(i);
                    if (value instanceof Integer number) value = number.longValue();
                    if (value instanceof Double number) value = exact(number);
                    values.add(value);
                }
                rows.add(values);
            }
        }
        return rows;
    }

    /** SQLite can answer minus zero, which decimals do not have. */
    private static Double exact(double number) {
        return number == 0 ? 0.0 : number;
    }

    static void execute(Connection sqlite, String sql) throws SQLException {
        try (var statement = sqlite.createStatement()) {
            statement.execute(sql);
        }
    }

    // Where the rules differ on purpose

    /**
     * Every known place where the same SQL gives something else. Each line is tried in both, so the
     * list cannot become wrong without a test failing.
     */
    @ParameterizedTest
    @CsvSource(
            delimiter = '|',
            quoteCharacter = '~',
            value = {
                // Numbers
                "SELECT 0.1 + 0.2 = 0.3 FROM t      | TRUE                   | 0",
                "SELECT 1 / 3.0 FROM t              | 0.33333333333333333333 | 0.33333333333333332",
                "SELECT 1.50 FROM t                 | 1.50                   | 1.5",
                "SELECT 7.5 % 2 FROM t              | 1.5                    | 1.0",
                "SELECT 9223372036854775807 + 1 FROM t | error               | 9.2233720368547758e+18",
                "SELECT 9223372036854775808 FROM t  | error                  | 9.2233720368547758e+18",
                "SELECT -(-9223372036854775807 - 1) FROM t | error           | 9.2233720368547758e+18",
                // SQLite sees a comment.
                "SELECT 5--3 FROM t                 | 8                      | 5",
                // Types
                "SELECT a = 1 FROM t                | TRUE                   | 1",
                "SELECT a = '1' FROM t              | error                  | 1",
                "SELECT a + '1' FROM t              | error                  | 2",
                "SELECT a FROM t WHERE a            | error                  | 1",
                "SELECT a FROM t WHERE 'x'          | error                  | none",
                "SELECT a FROM t WHERE a = TRUE     | error                  | 1",
                "INSERT INTO t (a) VALUES ('x')     | error                  | done",
                "INSERT INTO t (a) VALUES (1.5)     | error                  | done",
                "INSERT INTO t (day) VALUES ('2026-02-30') | error           | done",
                "SELECT a < 2 < 3 FROM t            | error                  | 1",
                // Names and quotes
                "SELECT a FROM t WHERE c = \"x\"    | error                  | 1",
                "SELECT rowid FROM t                | error                  | 1",
                "CREATE INDEX t ON t (a)            | done                   | error",
                // Keys
                "INSERT INTO k VALUES (NULL)        | error                  | done",
                "UPDATE n SET id = id + 1           | done                   | error",
                // Things that Rowcast takes for a mistake
                "UPDATE t SET a = 1, a = 2          | error                  | done",
                "SELECT a FROM t ORDER BY 'a'       | error                  | 1",
                "SELECT a FROM t LIMIT -1           | error                  | 1",
                "SELECT a FROM t WHERE a == 1       | error                  | 1",
                // Joins and groups
                "SELECT c FROM t GROUP BY a         | error                  | x",
                "SELECT id, COUNT(*) FROM n         | error                  | 1",
                "SELECT id FROM n GROUP BY 'id'     | error                  | 1",
                "SELECT a AS b FROM t WHERE b = 1   | error                  | 1",
                "SELECT a b FROM t                  | error                  | 1",
                "SELECT n.id FROM n, t              | error                  | 1",
                "SELECT n.id FROM n CROSS JOIN t    | error                  | 1",
                "SELECT id FROM n JOIN t            | error                  | 1",
                "SELECT n.id FROM t RIGHT JOIN n ON a = n.id | error         | 1",
                "SELECT SUM(c) FROM t               | error                  | 0.0",
                "SELECT AVG(id) FROM n              | 2                      | 2.0",
                "SELECT MAX(a, 2) FROM t            | error                  | 2",
                "SELECT COUNT(DISTINCT a) FROM t    | error                  | 1",
            })
    void knownDifferences(String sql, String inRowcast, String inSqlite) throws SQLException {
        String[] tables = {
            "CREATE TABLE t (a INT, c TEXT, day DATE)",
            "INSERT INTO t (a, c) VALUES (1, 'x')",
            "CREATE TABLE k (word TEXT PRIMARY KEY)",
            "CREATE TABLE n (id INT PRIMARY KEY)",
            "INSERT INTO n VALUES (1), (2), (3)"
        };
        var database = new Database(new MemoryStorage(), 8, Trace.OFF);
        for (String table : tables) database.run(table);
        assertEquals(inRowcast, answer(database, sql), "Rowcast");
        try (var sqlite = DriverManager.getConnection("jdbc:sqlite::memory:")) {
            for (String table : tables) execute(sqlite, table);
            assertEquals(inSqlite, answer(sqlite, sql), "SQLite");
        }
    }

    private static String answer(Database database, String sql) {
        try {
            if (!(database.run(sql) instanceof Result.Rows result)) return "done";
            if (result.rows().isEmpty()) return "none";
            return rowcast.sql.SqlWriter.write(result.rows().getFirst().getFirst());
        } catch (SqlException e) {
            return "error";
        }
    }

    private static String answer(Connection sqlite, String sql) {
        try (var statement = sqlite.createStatement()) {
            if (!statement.execute(sql)) return "done";
            ResultSet result = statement.getResultSet();
            return result.next() ? result.getString(1) : "none";
        } catch (SQLException e) {
            return "error";
        }
    }

    /** The comparison means nothing if both sides were empty files. */
    @Test
    void theComparedFilesAreReal() throws Exception {
        Path file = folder.resolve("real.db");
        try (var database = open(file, true)) {
            database.run("CREATE TABLE t (id INT PRIMARY KEY)");
        }
        assertTrue(Files.size(file) >= 4 * 4096);
    }
}
