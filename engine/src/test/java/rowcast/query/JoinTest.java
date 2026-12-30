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

/** Joins, with answers written by hand. */
class JoinTest {
    private final List<TraceEvent> events = new ArrayList<>();
    private Database database;

    /** Chitra has no marks, Dev has no town, and one mark belongs to nobody. */
    @BeforeEach
    void studentsAndMarks() {
        database = new Database(new MemoryStorage(), 8, Trace.to(events::add));
        database.run("CREATE TABLE students (id INT PRIMARY KEY, name TEXT, town INT)");
        database.run("CREATE TABLE marks (student INT, subject TEXT, mark DECIMAL)");
        database.run("CREATE TABLE towns (id INT PRIMARY KEY, name TEXT)");
        database.run(
                "INSERT INTO students VALUES (1, 'Asha', 10), (2, 'Bala', 20), (3, 'Chitra', 10),"
                        + " (4, 'Dev', NULL)");
        database.run(
                "INSERT INTO marks VALUES (1, 'Maths', 91.5), (2, 'Maths', 60), (1, 'Physics', 78),"
                        + " (4, 'Maths', 45), (NULL, 'Physics', 99)");
        database.run("INSERT INTO towns VALUES (10, 'Chennai'), (20, 'Delhi'), (30, 'Pune')");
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
    void aJoinKeepsThePairsThatFit() {
        assertEquals(
                "'Asha', 'Maths' | 'Asha', 'Physics' | 'Bala', 'Maths' | 'Dev', 'Maths'",
                rows(
                        "SELECT name, subject FROM students JOIN marks ON students.id = student"
                                + " ORDER BY 1, 2"));
    }

    @Test
    void aLeftJoinKeepsRowsWithoutAPartner() {
        assertEquals(
                "'Asha', 78 | 'Asha', 91.5 | 'Bala', 60 | 'Chitra', NULL | 'Dev', 45",
                rows(
                        "SELECT s.name, m.mark FROM students s LEFT JOIN marks AS m"
                                + " ON s.id = m.student ORDER BY s.name, m.mark"));
        // A condition in ON decides what is a partner. The same one in WHERE drops the row.
        assertEquals(
                "'Asha', 91.5 | 'Bala', NULL | 'Chitra', NULL | 'Dev', NULL",
                rows(
                        "SELECT s.name, m.mark FROM students s LEFT JOIN marks m"
                                + " ON s.id = m.student AND m.mark > 80 ORDER BY 1"));
        assertEquals(
                "'Asha', 91.5",
                rows(
                        "SELECT s.name, m.mark FROM students s LEFT JOIN marks m"
                                + " ON s.id = m.student WHERE m.mark > 80 ORDER BY 1"));
        // Who has no marks? The usual question for a LEFT JOIN.
        assertEquals(
                "'Chitra'",
                rows(
                        "SELECT name FROM students LEFT JOIN marks ON id = student"
                                + " WHERE student IS NULL"));
        // A condition on the left table alone does not remove its rows either.
        assertEquals(
                "1, 'Asha' | 2, NULL | 3, NULL | 4, NULL",
                rows(
                        "SELECT a.id, b.name FROM students a LEFT JOIN students b"
                                + " ON a.id = b.id AND a.id = 1 ORDER BY a.id"));
    }

    @Test
    void nullNeverMatchesNull() {
        // Dev has no town, and with NULL = NULL he would live with himself.
        String same = " FROM students a JOIN students b ON a.town = b.town ORDER BY 1, 2";
        assertEquals("1, 1 | 1, 3 | 2, 2 | 3, 1 | 3, 3", rows("SELECT a.id, b.id" + same));
        assertEquals(
                "4, NULL",
                rows(
                        "SELECT a.id, b.id FROM students a LEFT JOIN students b"
                                + " ON a.town = b.town WHERE a.id = 4"));
    }

    @Test
    void threeTables() {
        String from =
                " FROM students s JOIN marks m ON m.student = s.id"
                        + " LEFT JOIN towns t ON t.id = s.town";
        assertEquals(
                "'Asha', 78, 'Chennai' | 'Asha', 91.5, 'Chennai' | 'Bala', 60, 'Delhi' | 'Dev', 45,"
                        + " NULL",
                rows("SELECT s.name, mark, t.name" + from + " ORDER BY 1, 2"));
        assertEquals(
                "4, 'Dev', NULL, 4, 'Maths', 45, NULL, NULL",
                rows("SELECT *" + from + " WHERE t.id IS NULL"));
        assertEquals("NULL, NULL, 'Dev'", rows("SELECT t.*, s.name" + from + " WHERE s.id = 4"));
        // The nulls that the first join made do not find a partner in the second.
        assertEquals(
                "'Chitra', NULL, NULL",
                rows(
                        "SELECT s.name, m.mark, t.name FROM students s"
                                + " LEFT JOIN marks m ON m.student = s.id"
                                + " LEFT JOIN towns t ON t.id = m.student * 10 WHERE s.id = 3"));
    }

    @Test
    void anyConditionCanJoin() {
        assertEquals(
                "1, 2 | 1, 3 | 1, 4 | 2, 3 | 2, 4 | 3, 4",
                rows(
                        "SELECT a.id, b.id FROM students a JOIN students b ON a.id < b.id"
                                + " ORDER BY 1, 2"));
        assertEquals("12", "" + pairs("ON TRUE"));
        assertEquals("0", "" + pairs("ON NULL"));
        assertEquals("0", "" + pairs("ON s.town = t.id AND FALSE"));
        assertEquals("6", "" + pairs("ON s.town = t.id OR t.id = 30 AND s.id < 4"));
        assertEquals(
                "6",
                ""
                        + pairs(
                                "ON s.town = t.id JOIN marks m ON t.id = 10 AND m.mark > 90"
                                        + " OR s.id = m.student AND s.id = 2 AND m.mark = 60.0 OR FALSE AND m.mark > 1"
                                        + " OR m.mark = 78 AND s.id = 1"));
    }

    private int pairs(String on) {
        var result = (Result.Rows) database.run("SELECT * FROM students s JOIN towns t " + on);
        return result.rows().size();
    }

    @Test
    void emptyTables() {
        database.run("CREATE TABLE none (id INT PRIMARY KEY, x TEXT)");
        assertEquals("", rows("SELECT * FROM students s JOIN none n ON s.id = n.id"));
        assertEquals("", rows("SELECT * FROM none n LEFT JOIN students s ON s.id = n.id"));
        assertEquals(
                "1, NULL | 2, NULL | 3, NULL | 4, NULL",
                rows("SELECT s.id, x FROM students s LEFT JOIN none n ON s.id = n.id"));
    }

    // Names

    @Test
    void namesOfResults() {
        var result =
                (Result.Rows)
                        database.run(
                                "SELECT S.NAME, t.name, t.name AS \"Home town\", s.id + 1, s.id + 1"
                                        + " AS next FROM students s JOIN towns t ON s.town = t.id"
                                        + " ORDER BY next DESC, \"home TOWN\" LIMIT 1");
        // Two columns may have the same name in a result, as in MySQL. Their order tells them
        // apart.
        assertEquals(List.of("name", "name", "Home town", "s.id + 1", "next"), result.columns());
        assertEquals("'Chitra', 'Chennai', 'Chennai', 4, 4", written(result));
    }

    @Test
    void anAliasCanBeUsedInOrderBy() {
        // Alone, the new name wins over the column id. Inside of a sum, the column does.
        assertEquals(
                "-3 | -2 | -1", rows("SELECT -id AS id FROM students WHERE id < 4 ORDER BY id"));
        assertEquals(
                "-1 | -2 | -3",
                rows("SELECT -id AS id FROM students WHERE id < 4 ORDER BY id + 0"));
        assertEquals(
                "3 | 2", rows("SELECT id AS n FROM students ORDER BY n IN (1, 4), -n LIMIT 2"));
        fails("SELECT id AS n FROM students WHERE n = 1", 35, "WHERE cannot use the name n");
        fails("SELECT id AS n, n + 1 FROM students", 16, "Write id here too");
        fails("SELECT id AS n, name AS n FROM students ORDER BY n", 49, "several columns");
    }

    @ParameterizedTest
    @CsvSource(
            delimiter = '|',
            quoteCharacter = '~',
            value = {
                "SELECT name FROM students s JOIN towns t ON s.town = t.id | 7"
                        + " | two tables have a column name, so say which one you mean: s.name or t.name",
                "SELECT s.name FROM students s JOIN towns t ON town = id | 53 | s.id or t.id",
                "SELECT s.id FROM students s JOIN towns t ON s.town = t.id ORDER BY name | 67 | say which",
                "SELECT s.id FROM students s JOIN towns t ON TRUE JOIN towns u ON s.id = name | 72"
                        + " | several tables have a column name, so say which one you mean: s.name, t.name or u.name",
                "SELECT students.name FROM students s | 7 | students is called s in this query",
                "SELECT x.name FROM students s        | 7 | there is no table x in this query. The table is s.",
                "SELECT x.* FROM students s           | 7 | there is no table x in this query",
                "SELECT s.nme FROM students s         | 7 | no column nme in s. Did you mean name?",
                "SELECT subjet FROM students JOIN marks ON id = student | 7"
                        + " | no column subjet in students or marks. Did you mean subject?",
                "SELECT 1 FROM students s JOIN marks m ON s.id = t.id JOIN towns t ON TRUE | 48"
                        + " | t is joined later, so this ON cannot use it yet",
                "SELECT 1 FROM towns a JOIN towns b ON subject = 'x' JOIN marks m ON TRUE | 38"
                        + " | subject belongs to m, which is joined later",
                "SELECT 1 FROM towns JOIN TOWNS ON TRUE | 25 | Give one a short name: towns AS other",
                "SELECT 1 FROM towns t JOIN marks T ON TRUE | 27 | two tables called T",
                "SELECT 1 FROM towns JOIN mark ON TRUE  | 25 | Did you mean marks?",
                "SELECT 1 FROM towns JOIN marks ON mark | 34 | ON needs something that is true or false",
                "SELECT 1 FROM towns t JOIN marks m ON t.name = mark | 47 | cannot compare t.name (TEXT) with mark",
                "UPDATE students SET town = marks.mark  | 27 | there is no table marks in this query",
            })
    void unclearNamesAreExplained(String sql, int position, String part) {
        fails(sql, position, part);
    }

    @Test
    void theTableCanBeNamedInEveryStatement() {
        database.run("UPDATE students SET town = students.town + 1 WHERE students.id = 1");
        assertEquals("11", rows("SELECT students.town FROM students WHERE STUDENTS.id = 1"));
        database.run("DELETE FROM students WHERE students.id = 1");
        assertEquals("", rows("SELECT * FROM students WHERE id = 1"));
    }

    @Test
    void joinsHaveALimit() {
        var sql = new StringBuilder("SELECT a.id FROM students a");
        for (int i = 1; i < 60; i++) {
            sql.append(" JOIN students s" + i + " ON s" + i + ".id = a.id");
        }
        assertEquals("1 | 2 | 3 | 4", rows(sql + " ORDER BY 1"));
        String more = sql + " JOIN students z ON TRUE";
        fails(more, more.indexOf("students z"), "a query can join at most 60 tables");
    }

    // The steps

    private List<TraceEvent> plan() {
        return events.stream().filter(event -> event instanceof TraceEvent.PlanStep).toList();
    }

    @Test
    void theStepsOfAJoinAreATree() {
        rows(
                "SELECT s.id FROM students s LEFT JOIN marks m ON s.id > m.student AND m.mark > 5"
                        + " WHERE s.id < 3");
        assertEquals(
                List.of(
                        new TraceEvent.PlanStep(0, List.of(), "read all of students"),
                        new TraceEvent.PlanStep(1, List.of(), "read all of marks"),
                        new TraceEvent.PlanStep(
                                2,
                                List.of(0, 1),
                                "left join with a nested loop on s.id > m.student AND m.mark > 5"),
                        new TraceEvent.PlanStep(3, List.of(2), "keep rows where s.id < 3"),
                        new TraceEvent.PlanStep(4, List.of(3), "work out id")),
                plan());
        // Read once, then again for each of the other three students.
        assertEquals(3, count(new TraceEvent.StepRestarted(1)));
        assertEquals(1, count(new TraceEvent.JoinAlone(2, true)));
        assertEquals(4 * 5, given(1));
    }

    private long count(TraceEvent wanted) {
        return events.stream().filter(wanted::equals).count();
    }

    /** How many rows this step gave to the one above it. */
    private long given(int number) {
        return events.stream()
                .filter(e -> e instanceof TraceEvent.RowGiven(int step, var row) && step == number)
                .count();
    }
}
