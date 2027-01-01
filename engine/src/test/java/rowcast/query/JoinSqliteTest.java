package rowcast.query;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.TreeMap;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import rowcast.sql.SqlException;
import rowcast.storage.MemoryStorage;
import rowcast.trace.Trace;
import rowcast.trace.TraceEvent;

/**
 * Runs random joins and groups in SQLite and in Rowcast, there once with its own choice and once
 * with each way to join. All five answers must be the same.
 */
class JoinSqliteTest {
    private static final long SEED = 20261230;
    private static final int DATABASES = 20;
    private static final int QUERIES = 50;

    private int queries;
    private int withRows;
    private int threeTables;
    private int grouped;
    private final Map<String, Integer> joins = new TreeMap<>();

    @ParameterizedTest
    @ValueSource(ints = {1, 2, 3, 4, 5, 6, 7, 8})
    void randomJoinsGiveTheSameAnswers(int part) throws SQLException {
        var random = new Random(SEED * 100 + part);
        for (int i = 0; i < DATABASES; i++) oneDatabase(random);
        System.out.printf(
                "part %d: %d queries, %d with rows, %d with three tables, %d grouped; joins %s%n",
                part, queries, withRows, threeTables, grouped, joins);
        assertTrue(withRows >= queries * 0.7, "too many queries found nothing: " + withRows);
        assertTrue(threeTables > queries / 5, "few with three tables: " + threeTables);
        assertEquals(3, joins.size(), "every way to join must be used: " + joins);
        for (int count : joins.values()) assertTrue(count > queries / 2, joins::toString);
    }

    private final List<TraceEvent.PlanStep> steps = new ArrayList<>(); // Of the last query.

    private void oneDatabase(Random random) throws SQLException {
        var make = new RandomJoins(random);
        var trace =
                Trace.to(event -> {
                    if (event instanceof TraceEvent.PlanStep step) steps.add(step);
                    if (event instanceof TraceEvent.JoinChosen(int step, var method, var why)) {
                        joins.merge(method, 1, Integer::sum);
                    }
                });
        try (var sqlite = DriverManager.getConnection("jdbc:sqlite::memory:");
                var database = new Database(new MemoryStorage(), 6, trace)) {
            for (RandomJoins.Table table : make.tables) {
                SqliteTest.execute(sqlite, RandomJoins.create(table, true));
                database.run(RandomJoins.create(table, false));
                String insert = make.insert(table);
                if (insert != null) {
                    SqliteTest.execute(sqlite, insert);
                    database.run(insert);
                }
                for (var field : table.fields().subList(1, table.fields().size())) {
                    String name = table.name() + "_" + field.name();
                    database.run(
                            "CREATE INDEX "
                                    + name
                                    + " ON "
                                    + table.name()
                                    + " ("
                                    + field.name()
                                    + ")");
                }
                // So that the tables and indexes hold old versions, which must not be found.
                for (String change :
                        List.of(
                                "UPDATE " + table.name() + " SET k = k + 1 WHERE id % 4 = 1",
                                "DELETE FROM " + table.name() + " WHERE id % 7 = 5")) {
                    SqliteTest.execute(sqlite, change);
                    database.run(change);
                }
            }
            for (int i = 0; i < QUERIES; i++) query(sqlite, database, make, random);
        }
    }

    private void query(Connection sqlite, Database database, RandomJoins make, Random random)
            throws SQLException {
        RandomJoins.Query query = make.query();
        boolean found = findsRows(sqlite, query);
        // An empty answer proves little, so most of them are thrown away. Some have to stay.
        for (int tries = 0; !found && tries < 5 && random.nextInt(5) > 0; tries++) {
            query = make.query();
            found = findsRows(sqlite, query);
        }
        String sql = query.sql();
        List<List<Object>> expected = rounded(SqliteTest.rows(sqlite, sql));
        for (int i = -1; i < JoinMethod.values().length; i++) {
            JoinMethod method = i < 0 ? null : JoinMethod.values()[i];
            database.joinWith(method);
            List<List<Object>> rows;
            try {
                steps.clear();
                rows = rounded(SqliteTest.rows(database, sql));
                for (var step : steps) StepPartsTest.check(sql, step);
            } catch (SqlException e) {
                throw new AssertionError(method + ": " + e.getMessage(), e);
            }
            int sorted = query.sortedBy();
            assertEquals(
                    SqliteTest.firsts(expected, sorted),
                    SqliteTest.firsts(rows, sorted),
                    () -> method + ": " + sql);
            if (!query.exact()) {
                assertEquals(
                        SqliteTest.anyOrder(expected),
                        SqliteTest.anyOrder(rows),
                        () -> method + ": " + sql);
            }
        }
        queries++;
        if (found) withRows++;
        if (query.tables() == 3) threeTables++;
        if (query.grouped()) grouped++;
    }

    /** COUNT(*) has an answer even if no rows were joined. That does not count here. */
    private static boolean findsRows(Connection sqlite, RandomJoins.Query query)
            throws SQLException {
        if (SqliteTest.rows(sqlite, query.sql()).isEmpty()) return false;
        var joined = SqliteTest.rows(sqlite, "SELECT COUNT(*)" + query.core());
        return !joined.equals(List.of(List.of(0L)));
    }

    /** An average has 20 digits after the point in Rowcast and about 16 in all in SQLite. */
    private static List<List<Object>> rounded(List<List<Object>> rows) {
        for (List<Object> row : rows) {
            row.replaceAll(value ->
                    value instanceof Double number
                            ? (Object) (Math.rint(number * 1e9) / 1e9 + 0.0)
                            : value);
        }
        return rows;
    }

    /**
     * Numbers so large that sums often fail. Whether they do must not depend on how the tables are
     * joined. SQLite has no such errors, so here Rowcast is compared with itself.
     */
    @Test
    void errorsDoNotDependOnTheWayToJoin() {
        var random = new Random(SEED);
        int failed = 0;
        int answered = 0;
        for (int i = 0; i < 300; i++) {
            try (var database = new Database(new MemoryStorage(), 6, Trace.OFF)) {
                for (String table : List.of("a", "b", "c")) {
                    database.run("CREATE TABLE " + table + " (k INT, x INT)");
                    database.run("CREATE INDEX " + table + "k ON " + table + " (k)");
                    for (int n = random.nextInt(1, 5); n > 0; n--) {
                        String x = pick(random, "9223372036854775807", "1", "2", "-3", "NULL");
                        String k = pick(random, "1", "2", "3", "NULL");
                        database.run("INSERT INTO " + table + " VALUES (" + k + ", " + x + ")");
                    }
                }
                for (int q = 0; q < 10; q++) {
                    String sql =
                            "SELECT "
                                    + pick(random, "*", "COUNT(*), SUM(b.x)", "a.x - b.x")
                                    + " FROM a"
                                    + pick(random, " JOIN", " LEFT JOIN")
                                    + (" b ON " + conditions(random, "a", "b"))
                                    + pick(random, " JOIN", " LEFT JOIN")
                                    + (" c ON " + conditions(random, "b", "c"))
                                    + pick(random, "", " WHERE a.x + c.x > 0");
                    String first = outcome(database, null, sql);
                    for (JoinMethod method : JoinMethod.values()) {
                        assertEquals(first, outcome(database, method, sql), method + ": " + sql);
                    }
                    if (first.equals("error")) failed++;
                    else answered++;
                }
            }
        }
        System.out.println("large numbers: " + failed + " errors, " + answered + " answers");
        assertTrue(failed > 300 && answered > 300, failed + " and " + answered);
    }

    private static String conditions(Random random, String left, String right) {
        String equal = left + ".k = " + right + ".k";
        String sum = left + ".x + " + right + ".x > 0";
        String own = right + ".x + 1 > 0";
        return switch (random.nextInt(5)) {
            case 0 -> equal;
            case 1 -> equal + " AND " + sum;
            case 2 -> sum + " AND " + equal;
            case 3 -> left + ".x > 0 AND " + equal + " AND " + own;
            default -> own + " AND " + equal;
        };
    }

    private static String outcome(Database database, JoinMethod method, String sql) {
        database.joinWith(method);
        try {
            return SqliteTest.anyOrder(SqliteTest.rows(database, sql)).toString();
        } catch (SqlException e) {
            assertTrue(e.problem().contains("too large"), e::getMessage);
            return "error";
        }
    }

    private static String pick(Random random, String... all) {
        return all[random.nextInt(all.length)];
    }
}
