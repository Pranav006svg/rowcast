package rowcast.query;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import rowcast.sql.SqlException;
import rowcast.sql.SqlWriter;
import rowcast.storage.MemoryStorage;
import rowcast.trace.Trace;
import rowcast.trace.TraceEvent;

/** GROUP BY, HAVING and the functions over groups, with answers written by hand. */
class GroupTest {
    private final List<TraceEvent> events = new ArrayList<>();
    private Database database;

    @BeforeEach
    void fiveStudents() {
        database = new Database(new MemoryStorage(), 8, Trace.to(events::add));
        database.run(
                "CREATE TABLE students (id INT PRIMARY KEY, name TEXT, city TEXT, age INT,"
                        + " fee DECIMAL, born DATE, active BOOL)");
        database.run(
                "INSERT INTO students VALUES"
                        + " (1, 'Asha', 'Chennai', 20, 1.5, '2006-05-01', TRUE),"
                        + " (2, 'Bala', 'Delhi', 17, 2.25, '2009-01-31', FALSE),"
                        + " (3, 'Chitra', 'Chennai', NULL, 1.50, NULL, NULL),"
                        + " (4, 'Dev', NULL, 25, NULL, '2001-12-29', FALSE),"
                        + " (5, 'Esha', NULL, 18, 4, '2008-02-29', TRUE)");
        database.run("CREATE TABLE none (id INT, x TEXT, d DECIMAL)");
        events.clear();
    }

    private static String written(Result.Rows result) {
        return result.rows().stream()
                .map(row -> row.stream().map(SqlWriter::write).collect(Collectors.joining(", ")))
                .collect(Collectors.joining(" | "));
    }

    private String rows(String sql) {
        return written((Result.Rows) database.run(sql));
    }

    private void fails(String sql, int position, String part) {
        var error = assertThrows(SqlException.class, () -> database.run(sql), sql);
        assertTrue(error.problem().contains(part), error::getMessage);
        assertEquals(position, error.span().start(), error::getMessage);
    }

    @Test
    void oneRowForEachGroup() {
        assertEquals(
                "NULL, 2, 25 | 'Chennai', 2, 20 | 'Delhi', 1, 17",
                rows("SELECT city, COUNT(*), MAX(age) FROM students GROUP BY city ORDER BY city"));
        var result =
                (Result.Rows)
                        database.run(
                                "SELECT City AS town, count(*) AS n, Sum(age) FROM students"
                                        + " WHERE id <> 5 GROUP BY city HAVING n > 1 ORDER BY n");
        assertEquals(List.of("town", "n", "SUM(age)"), result.columns());
        assertEquals("'Chennai', 2, 20", written(result));
    }

    @ParameterizedTest
    @CsvSource(
            delimiter = '|',
            quoteCharacter = '~',
            value = {
                "COUNT(*)              | 5 | 0",
                "COUNT(age)            | 4 | 0", // Nulls are not counted.
                "COUNT(NULL)           | 0 | 0",
                "COUNT(1)              | 5 | 0",
                "SUM(age)              | 80 | NULL",
                "AVG(age)              | 20 | NULL", // 80 / 4 and not 80 / 5.
                "AVG(id)               | 3 | NULL",
                "AVG(id + age)         | 23 | NULL",
                "AVG(age / 7)          | 2.25 | NULL", // 2, 2, 3, 2: the average is not cut off.
                "SUM(fee)              | 9.25 | NULL",
                "AVG(fee)              | 2.3125 | NULL",
                "MIN(fee)              | 1.5 | NULL",
                "MAX(fee)              | 4 | NULL",
                "MIN(name)             | 'Asha' | NULL",
                "MAX(name)             | 'Esha' | NULL",
                "MIN(born)             | '2001-12-29' | NULL",
                "MAX(active)           | TRUE | NULL",
                "SUM(NULL)             | NULL | NULL",
                "MAX(NULL)             | NULL | NULL",
                "SUM(2)                | 10 | NULL",
                "COUNT(*) + COUNT(age) | 9 | 0",
                "MAX(age) - MIN(age) > 7 | TRUE | NULL",
                "1 + 1                 | 2 | 2",
            })
    void functions(String function, String ofFive, String ofNone) {
        String and = ", COUNT(*) FROM students";
        assertEquals(ofFive + ", 5", rows("SELECT " + function + and));
        // No rows and no GROUP BY: still one answer.
        assertEquals(ofNone + ", 0", rows("SELECT " + function + and + " WHERE id > 9"));
        assertEquals("", rows("SELECT " + function + and + " WHERE id > 9 GROUP BY city"));
    }

    @Test
    void anEmptyTable() {
        assertEquals(
                "0, 0, NULL, NULL", rows("SELECT COUNT(*), COUNT(x), MAX(x), SUM(d) FROM none"));
        assertEquals("", rows("SELECT COUNT(*) FROM none GROUP BY x"));
        assertEquals("", rows("SELECT COUNT(*) FROM none HAVING COUNT(*) > 0"));
        assertEquals("0", rows("SELECT COUNT(*) FROM none HAVING COUNT(*) = 0"));
        assertEquals("", rows("SELECT COUNT(*) FROM none HAVING MAX(id) > 0")); // Unknown.
    }

    @Test
    void groupsOfALeftJoin() {
        // COUNT(*) counts the row of nulls that stands for no partner, and COUNT(column) does not.
        String from = " FROM students s LEFT JOIN students o ON s.city = o.city AND s.id <> o.id";
        assertEquals(
                "1, 1, 1 | 2, 1, 0 | 3, 1, 1 | 4, 1, 0 | 5, 1, 0",
                rows("SELECT s.id, COUNT(*), COUNT(o.id)" + from + " GROUP BY s.id ORDER BY s.id"));
    }

    @Test
    void whatCanBeAKey() {
        assertEquals(
                "TRUE, 2 | FALSE, 2 | NULL, 1",
                rows("SELECT age > 18, COUNT(*) FROM students GROUP BY age > 18 ORDER BY 1 DESC"));
        // The same expression, though written another way. And one that is built on top of it.
        assertEquals(
                "18 | 19 | 21 | 26",
                rows(
                        "SELECT (students.age + 1) FROM students WHERE age > 0 GROUP BY age + 1"
                                + " ORDER BY age + 1"));
        assertEquals(
                "36, 1 | 38, 1 | 42, 1 | 52, 1",
                rows(
                        "SELECT (age + 1) * 2 AS x, COUNT(*) FROM students GROUP BY age + 1"
                                + " HAVING age + 1 IS NOT NULL ORDER BY x"));
        assertEquals(
                "'Chennai', 2 | 'Delhi', 1",
                rows(
                        "SELECT city AS town, COUNT(*) FROM students WHERE city > '' GROUP BY 1"
                                + " ORDER BY town"));
        assertEquals(
                "1, 2 | 2, 3",
                rows("SELECT id % 2 + 1 AS p, COUNT(*) FROM students GROUP BY p ORDER BY p"));
    }

    /** A written 'city' is probably a mistake, but the name of a column of the result is not. */
    @Test
    void aConstantColumnCanBeUsedByItsName() {
        String select = "SELECT 'all' AS what, COUNT(*) FROM students ";
        for (String how :
                new String[] {"GROUP BY what", "GROUP BY 1", "ORDER BY what", "ORDER BY 1"}) {
            assertEquals("'all', 5", rows(select + how));
        }
    }

    /** 1.5 and 1.50 are equal. Which one is shown must not depend on which came first. */
    @Test
    void equalNumbersAreOneGroup() {
        for (String order : new String[] {"id", "-id"}) {
            assertEquals(
                    "NULL, 1 | 1.5, 2 | 2.25, 1 | 4, 1",
                    rows("SELECT fee, COUNT(*) FROM students GROUP BY fee ORDER BY fee"));
            database.run("UPDATE students SET id = 6 - id"); // Writes the rows in the same order.
        }
        database.run("UPDATE students SET fee = 1.500 WHERE fee < 2"); // Now they come last.
        database.run("INSERT INTO students (id, fee) VALUES (9, 1.5)");
        assertEquals(
                "1.5, 1.5, 1.5",
                rows("SELECT fee, MIN(fee), MAX(fee) FROM students WHERE fee < 2 GROUP BY fee"));
    }

    /** In between, the sum is too large. Whether that happens depends on the order of the rows. */
    @Test
    void onlyTheEndOfASumHasToFit() {
        database.run("CREATE TABLE big (id INT, x INT)");
        database.run(
                "INSERT INTO big VALUES (1, 9223372036854775807), (2, 9223372036854775807),"
                        + " (3, -9223372036854775807), (4, -9223372036854775807), (5, 7)");
        assertEquals("7, 1.4", rows("SELECT SUM(x), AVG(x) FROM big"));
        assertEquals("9223372036854775807", rows("SELECT AVG(x) FROM big WHERE id < 3"));
        fails("SELECT SUM(x) FROM big WHERE id < 3", 7, "this sum is 18446744073709551614");
        fails(
                "SELECT 1, SUM(x) FROM big WHERE id IN (3, 4)",
                10,
                "this sum is -18446744073709551614");
        // Found even if a LIMIT would have stopped before that group.
        String two =
                "SELECT id > 2, SUM(x) FROM big WHERE id IN (1, 2, 5) GROUP BY id > 2 ORDER BY 1 DESC";
        fails(
                "SELECT id < 3, SUM(x) FROM big WHERE id <> 4 GROUP BY id = 3, id < 3 LIMIT 1",
                15,
                "this sum");
        fails(two + " LIMIT 1", 15, "this sum");
    }

    @ParameterizedTest
    @CsvSource(
            delimiter = '|',
            quoteCharacter = '~',
            value = {
                "SELECT name, COUNT(*) FROM students GROUP BY city | 7 | different values in name",
                "SELECT name, COUNT(*) FROM students          | 7 | Add it to GROUP BY, or use a function",
                "SELECT COUNT(*), age + 1 FROM students GROUP BY age + 2 | 17 | such as MAX(age)",
                "SELECT * FROM students GROUP BY id           | 7 | different values in name",
                "SELECT city FROM students GROUP BY city HAVING age > 1 | 47 | different values in age",
                "SELECT city FROM students GROUP BY city ORDER BY age | 49 | different values in age",
                "SELECT city FROM students HAVING city = 'x'  | 7 | different values in city",
                "SELECT id FROM students WHERE COUNT(*) > 1   | 30 | WHERE picks rows before they are"
                        + " grouped. Use HAVING",
                "SELECT COUNT(*) AS n FROM students WHERE n > 1 | 41 | Write COUNT(*) here too",
                "SELECT MAX(COUNT(*)) FROM students           | 11 | COUNT(*) cannot stand inside of MAX",
                "SELECT 1 FROM students GROUP BY MAX(id)      | 32 | GROUP BY cannot use MAX(id)",
                "SELECT 1 FROM students s JOIN none n ON MAX(s.id) = 1 | 40 | ON cannot use MAX(s.id)",
                "SELECT SUM(name) FROM students               | 11 | SUM needs numbers, but name is TEXT",
                "SELECT AVG(active) FROM students             | 11 | AVG needs numbers",
                "SELECT MAX(nme) FROM students                | 11 | Did you mean name?",
                "SELECT MAX(id) FROM students HAVING MAX(id)  | 36 | HAVING needs something that is true",
                "SELECT COUNT(*) FROM students GROUP BY 'city' | 39 | leave out the quotes",
                "SELECT city FROM students GROUP BY 2         | 35 | a column of the result, which has 1",
                "SELECT * FROM students GROUP BY 1            | 32 | does not work with *",
                "SELECT COUNT(*) FROM students GROUP BY 1     | 7 | GROUP BY cannot use COUNT(*)",
                "INSERT INTO none (id) VALUES (COUNT(*))      | 30 | VALUES cannot use COUNT(*)",
                "UPDATE none SET id = MAX(id)                 | 21 | SET cannot use MAX(id)",
                "DELETE FROM none WHERE MAX(id) = 1           | 23 | WHERE cannot use MAX(id)",
            })
    void mistakesAreExplained(String sql, int position, String part) {
        fails(sql, position, part);
    }

    @Test
    void theStepsOfAGroupedQueryAreReported() {
        rows(
                "SELECT city, SUM(age) + COUNT(*) FROM students WHERE id > 1 GROUP BY city"
                        + " HAVING COUNT(*) > 1 ORDER BY SUM(age)");
        assertEquals(
                List.of(
                        new TraceEvent.PlanStep(0, List.of(), "read all of students"),
                        new TraceEvent.PlanStep(1, List.of(0), "keep rows where id > 1"),
                        new TraceEvent.PlanStep(
                                2,
                                List.of(1),
                                "group by city and work out SUM(age), COUNT(*)"), // Each once.
                        new TraceEvent.PlanStep(3, List.of(2), "keep groups where COUNT(*) > 1"),
                        new TraceEvent.PlanStep(4, List.of(3), "sort by SUM(age)"),
                        new TraceEvent.PlanStep(
                                5, List.of(4), "work out city, SUM(age) + COUNT(*)")),
                events.stream().filter(e -> e instanceof TraceEvent.PlanStep).toList());
        assertEquals(
                List.of("'Delhi' true", "'Chennai' true", "NULL true", "NULL false"),
                events.stream()
                        .filter(e -> e instanceof TraceEvent.RowGrouped)
                        .map(e -> (TraceEvent.RowGrouped) e)
                        .map(e -> e.keys().getFirst() + " " + e.isNew())
                        .toList());
        events.clear();
        rows("SELECT COUNT(*) FROM students");
        assertTrue(
                events.contains(
                        new TraceEvent.PlanStep(
                                1, List.of(0), "all rows in one group and work out COUNT(*)")));
    }
}
