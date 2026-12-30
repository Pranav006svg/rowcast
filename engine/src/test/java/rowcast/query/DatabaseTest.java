package rowcast.query;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import rowcast.disk.FileStorage;
import rowcast.sql.SqlException;
import rowcast.sql.SqlWriter;
import rowcast.storage.MemoryStorage;
import rowcast.storage.Storage;
import rowcast.trace.Trace;
import rowcast.trace.TraceEvent;

class DatabaseTest {
    private static final String STUDENTS =
            "CREATE TABLE Students (id INT PRIMARY KEY, Name TEXT NOT NULL, age INT, city TEXT,"
                    + " fee DECIMAL, active BOOL, born DATE)";

    @TempDir Path folder;
    private final List<TraceEvent> events = new ArrayList<>();
    private Database database;

    @BeforeEach
    void fourStudents() {
        database = new Database(new MemoryStorage(), 8, Trace.to(events::add));
        run(STUDENTS);
        run(
                "INSERT INTO students VALUES"
                        + " (1, 'Asha', 20, 'Chennai', 1500.50, TRUE, '2006-05-01'),"
                        + " (2, 'Bala', 17, 'Delhi', 900, TRUE, '2009-01-31'),"
                        + " (3, 'Chitra', NULL, 'Chennai', NULL, FALSE, NULL),"
                        + " (4, 'Dev', 25, NULL, 1500.5, NULL, '2001-12-29')");
        events.clear();
    }

    private Result run(String sql) {
        Result result = database.run(sql);
        database.check();
        return result;
    }

    /** The rows as they would be written in SQL: 1, 'Asha' | 2, 'Bala'. */
    private String rows(String sql) {
        return written((Result.Rows) database.run(sql));
    }

    private static String written(Result.Rows result) {
        return result.rows().stream()
                .map(row -> row.stream().map(SqlWriter::write).collect(Collectors.joining(", ")))
                .collect(Collectors.joining(" | "));
    }

    private String ids(String where) {
        return rows("SELECT id FROM students WHERE " + where).replace(" | ", " ");
    }

    /** The statement must fail with exactly this message and change nothing. */
    private void fails(String sql, String message) {
        String before = everything();
        var error = assertThrows(SqlException.class, () -> database.run(sql), sql);
        assertEquals(message.stripTrailing(), error.getMessage());
        assertEquals(before, everything());
        database.check();
    }

    private void failsWith(String sql, String part) {
        String before = everything();
        var error = assertThrows(SqlException.class, () -> database.run(sql), sql);
        assertTrue(error.problem().contains(part), error::getMessage);
        assertEquals(before, everything());
        database.check();
    }

    private String everything() {
        return database.tables().stream()
                .map(t ->
                        t.name()
                                + t.columns()
                                + t.indexes().size()
                                + rows("SELECT * FROM \"" + t.name() + "\""))
                .toList()
                .toString();
    }

    // Queries

    @Test
    void aQueryWithEveryPart() {
        var result =
                (Result.Rows)
                        database.run(
                                "SELECT NAME, age + 1, fee * 2 FROM STUDENTS"
                                        + " WHERE city = 'Chennai' OR age > 18"
                                        + " ORDER BY age DESC LIMIT 2");
        assertEquals(List.of("Name", "age + 1", "fee * 2"), result.columns());
        assertEquals("'Dev', 26, 3001.0 | 'Asha', 21, 3001.00", written(result));
    }

    @ParameterizedTest
    @CsvSource(
            delimiter = '|',
            quoteCharacter = '~',
            value = {
                "age > 18                          | 1 4",
                "NOT age > 18                      | 2", // Row 3 is unknown both ways.
                "age = NULL                        | ~~",
                "NULL = NULL                       | ~~",
                "age IS NULL                       | 3",
                "age IS NOT NULL                   | 1 2 4",
                "age <> 20                         | 2 4",
                "age > 18 OR city = 'Chennai'      | 1 3 4",
                "age > 18 AND city = 'Chennai'     | 1",
                "NOT (age > 18 AND city = 'Delhi') | 1 2 3", // One false side is enough.
                "NOT (age > 18 OR city = 'Pune')   | 2",
                "age IN (20, 25)                   | 1 4",
                "age IN (20, NULL)                 | 1",
                "age NOT IN (20, 25)               | 2",
                "age NOT IN (20, NULL)             | ~~", // The famous trap.
                "age BETWEEN 17 AND 20             | 1 2",
                "age NOT BETWEEN 17 AND 20         | 4",
                "age NOT BETWEEN NULL AND 18       | 1 4", // More than 18 is outside in any case.
                "active                            | 1 2",
                "NOT active                        | 3",
                "active = FALSE                    | 3",
                "(age > 18) IS NULL                | 3",
                "fee = 1500.500                    | 1 4",
                "fee = 900                         | 2",
                "age = 20.0                        | 1",
                "age = 20.5                        | ~~",
                "age < 20.5                        | 1 2",
                "born = '2006-05-01'               | 1",
                "'2005-01-01' < born               | 1 2",
                "born BETWEEN '2001-01-01' AND '2006-12-31' | 1 4",
                "born IN ('2009-01-31', '2001-12-29')       | 2 4",
                "'2009-01-31' IN (born, '2001-12-29')       | 2",
                "'2008-01-31' BETWEEN born AND '2026-12-29' | 1 4",
                "city = 'chennai'                  | ~~", // Capitals matter in texts.
                "city < 'D'                        | 1 3",
                "age / 0 IS NULL                   | 1 2 3 4",
                "TRUE                              | 1 2 3 4",
                "NULL                              | ~~",
                "FALSE OR NULL                     | ~~",
            })
    void whereFollowsTheRulesOfNull(String condition, String ids) {
        assertEquals(ids, ids(condition));
        run("CREATE INDEX a ON students (age)");
        run("CREATE INDEX b ON students (city)");
        run("CREATE INDEX c ON students (fee)");
        run("CREATE INDEX d ON students (born)");
        run("CREATE INDEX e ON students (active)");
        assertEquals(ids, ids(condition), "with indexes");
    }

    @ParameterizedTest
    @CsvSource(
            delimiter = '|',
            quoteCharacter = '~',
            value = {
                "7 / 2                     | 3",
                "-7 / 2                    | -3",
                "-7 % 3                    | -1",
                "7 / 2.0                   | 3.5",
                "1 / 3.0                   | 0.33333333333333333333",
                "2 / 3.0                   | 0.66666666666666666667",
                "7.5 % 2                   | 1.5",
                "0.1 + 0.2                 | 0.3",
                "0.1 + 0.2 = 0.3           | TRUE",
                "1.50 * 2                  | 3.00",
                "6.00 / 2                  | 3.00",
                "1 + NULL                  | NULL",
                "1 / 0                     | NULL",
                "1.5 % 0                   | NULL",
                "- - 5                     | 5",
                "-(2 - 3)                  | 1",
                "-9223372036854775808      | -9223372036854775808",
                "-9223372036854775808 % -1 | 0",
                "NULL AND FALSE            | FALSE",
                "NULL OR TRUE              | TRUE",
                "NOT NULL                  | NULL",
                "'a' < 'B'                 | FALSE",
                "'\uffee' < '🚆'           | TRUE",
                "'a' < 'ab'                | TRUE",
                "TRUE > FALSE              | TRUE",
            })
    void sumsAndComparisons(String expression, String value) {
        assertEquals(value, rows("SELECT " + expression + " FROM students WHERE id = 1"));
    }

    @Test
    void sortingPutsNullsFirstAndKeepsTheOrderOfEqualRows() {
        assertEquals("3 | 2 | 1 | 4", rows("SELECT id FROM students ORDER BY age"));
        assertEquals("4 | 1 | 2 | 3", rows("SELECT id FROM students ORDER BY age DESC"));
        assertEquals("4 | 1 | 3 | 2", rows("SELECT id FROM students ORDER BY city"));
        assertEquals("4 | 3 | 1 | 2", rows("SELECT id FROM students ORDER BY city, id DESC"));
        assertEquals("2 | 1 | 4 | 3", rows("SELECT id FROM students ORDER BY -age DESC, 1"));
        assertEquals("'Dev', 4", rows("SELECT Name, id FROM students ORDER BY 2 DESC LIMIT 1"));
        failsWith("SELECT id FROM students ORDER BY 2", "a column of the result, which has 1");
        failsWith("SELECT id FROM students ORDER BY 0", "a column of the result");
        failsWith("SELECT id FROM students ORDER BY 'age'", "leave out the quotes");
        failsWith("SELECT id FROM students ORDER BY 1 + 1", "is the same for every row");
    }

    @Test
    void limitReadsNoFurtherThanItMust() {
        assertEquals("1 | 2", rows("SELECT id FROM students LIMIT 2"));
        assertEquals("", rows("SELECT id FROM students LIMIT 0"));
        assertEquals("1 | 2 | 3 | 4", rows("SELECT id FROM students LIMIT 9223372036854775807"));
        events.clear();
        rows("SELECT id FROM students LIMIT 2");
        long read = events.stream().filter(new TraceEvent.RowAsked(0)::equals).count();
        assertEquals(2, read, "rows read from the table");
    }

    @Test
    void theStepsOfAQueryAreReported() {
        rows("SELECT Name FROM students WHERE id = 3 AND age > 18 ORDER BY city LIMIT 1");
        assertEquals(
                List.of(
                        new TraceEvent.PlanStep(
                                0, List.of(), "read Students through its primary key where id = 3"),
                        new TraceEvent.PlanStep(1, List.of(0), "keep rows where age > 18"),
                        new TraceEvent.PlanStep(2, List.of(1), "sort by city"),
                        new TraceEvent.PlanStep(3, List.of(2), "work out Name"),
                        new TraceEvent.PlanStep(4, List.of(3), "stop after 1 row")),
                events.stream().filter(e -> e instanceof TraceEvent.PlanStep).toList());
        assertTrue(events.contains(new TraceEvent.ConditionTested(1, "age > 18", "UNKNOWN")));
        assertTrue(events.contains(new TraceEvent.RowsEnded(4)));
    }

    // The index

    private String source(String where) {
        events.clear();
        database.run("SELECT * FROM students WHERE " + where);
        return events.stream()
                .filter(e -> e instanceof TraceEvent.PlanStep step && step.step() == 0)
                .map(e -> ((TraceEvent.PlanStep) e).label())
                .collect(Collectors.joining());
    }

    @Test
    void anIndexIsUsedForColumnEqualsValueOnly() {
        run("CREATE INDEX by_city ON students (city)");
        String all = "read all of Students";
        String byCity = "read Students through index by_city where city = 'Delhi'";
        assertEquals(byCity, source("city = 'Delhi'"));
        assertEquals(byCity, source("'Delhi' = city AND age > 3"));
        assertEquals(byCity, source("age > 3 AND (active AND city = 'Delhi')"));
        assertEquals(
                "read Students through its primary key where id = 5",
                source("city = 'Delhi' AND id = 2 + 3"));
        assertEquals(all, source("city = 'Delhi' OR id = 2"));
        assertEquals(all, source("NOT city = 'Delhi'"));
        assertEquals(all, source("city > 'Delhi'"));
        assertEquals(all, source("city = Name"));
        assertEquals(all, source("age = 20"));
        database.useIndexes(false);
        assertEquals(all, source("city = 'Delhi'"));
    }

    /** With the index, the row that fails would not be looked at, and the error would be gone. */
    @Test
    void anIndexNeverHidesAnError() {
        run("INSERT INTO students (id, Name, age) VALUES (5, 'Big', 9223372036854775807)");
        failsWith("SELECT * FROM students WHERE age + 1 > 0 AND id = 1", "too large or too small");
        assertEquals("1", ids("id = 1 AND age + 1 > 0"));
        database.useIndexes(false);
        failsWith("SELECT * FROM students WHERE age + 1 > 0 AND id = 1", "too large or too small");
        assertEquals("1", ids("id = 1 AND age + 1 > 0"));
    }

    @Test
    void aTextThatIsTooLongForTheIndexIsSimplyNotThere() {
        run("CREATE INDEX by_city ON students (city)");
        assertEquals("", ids("city = '" + "x".repeat(700) + "'"));
        failsWith(
                "UPDATE students SET city = '" + "x".repeat(700) + "' WHERE id = 1",
                "too long for an index on city, where a value can take at most 650 bytes");
        run("UPDATE students SET Name = '" + "x".repeat(700) + "' WHERE id = 1");
        failsWith("CREATE INDEX by_name ON students (Name)", "too long for an index on Name");
    }

    // Changing rows

    @Test
    void insertUpdateDelete() {
        assertEquals(
                new Result.Changed("added", 2),
                run("INSERT INTO students (name, ID) VALUES ('Esha', 5), ('Farid', 2 * 3)"));
        assertEquals(
                "5, 'Esha', NULL, NULL, NULL, NULL, NULL",
                rows("SELECT * FROM students WHERE id = 5"));
        assertEquals(
                new Result.Changed("changed", 2),
                run("UPDATE students SET age = age + 1, fee = age WHERE city = 'Chennai'"));
        assertEquals(
                "1, 21, 20 | 3, NULL, NULL",
                rows("SELECT id, age, fee FROM students WHERE city = 'Chennai' ORDER BY id"));
        assertEquals(new Result.Changed("deleted", 2), run("DELETE FROM students WHERE id >= 5"));
        assertEquals(new Result.Changed("changed", 0), run("UPDATE students SET id=9 WHERE id=8"));
        assertEquals(new Result.Changed("deleted", 4), run("DELETE FROM students"));
        assertEquals("", rows("SELECT * FROM students"));
        run("INSERT INTO students (id, name) VALUES (1, 'Again')");
        assertEquals("'Again'", rows("SELECT name FROM students WHERE id = 1"));
    }

    @Test
    void anUpdateSeesOldValuesOnly() {
        run("CREATE TABLE pair (a INT, b INT)");
        run("INSERT INTO pair VALUES (1, 2), (3, 4)");
        run("UPDATE pair SET a = b, b = a");
        assertEquals("2, 1 | 4, 3", rows("SELECT * FROM pair"));
    }

    /** New versions go to the end of the table, where a scan that is still running finds them. */
    @Test
    void anUpdateNeverMeetsItsOwnNewRows() {
        run("CREATE TABLE pay (id INT PRIMARY KEY, salary INT)");
        run("CREATE INDEX by_salary ON pay (salary)");
        for (int i = 0; i < 600; i++) database.run("INSERT INTO pay VALUES (" + i + ", 100)");
        for (boolean indexes : new boolean[] {true, false}) {
            database.useIndexes(indexes);
            assertEquals(
                    new Result.Changed("changed", 600),
                    run("UPDATE pay SET salary = salary + 10 WHERE salary < 500"));
            assertEquals(new Result.Changed("changed", 600), run("UPDATE pay SET salary = salary"));
        }
        assertEquals("120", rows("SELECT salary FROM pay ORDER BY salary DESC LIMIT 1"));
        assertEquals("120", rows("SELECT salary FROM pay ORDER BY salary LIMIT 1"));
        assertEquals(new Result.Changed("deleted", 600), run("DELETE FROM pay WHERE salary=120"));
    }

    @Test
    void aPrimaryKeyIsCheckedAgainstTheTableAsItWillBe() {
        run("UPDATE students SET id = id + 1");
        assertEquals("2 | 3 | 4 | 5", rows("SELECT id FROM students ORDER BY id"));
        run("UPDATE students SET id = 7 - id"); // 5 4 3 2: every one is still taken.
        assertEquals("'Dev'", rows("SELECT name FROM students WHERE id = 2"));
        run("DELETE FROM students WHERE id = 2");
        run("INSERT INTO students (id, name) VALUES (2, 'New')");
        failsWith("UPDATE students SET id = 1 WHERE id > 2", "two rows would have the id 1");
        failsWith("UPDATE students SET id = 2 WHERE id = 3", "two rows would have the id 2");
        failsWith("UPDATE students SET id = NULL WHERE id = 3", "id is the primary key, so it");
        run("CREATE TABLE prices (price DECIMAL PRIMARY KEY)");
        failsWith("INSERT INTO prices VALUES (1.5), (2), (1.50)", "two rows would have the price");
    }

    @Test
    void aFailedStatementChangesNothing() {
        fails(
                "INSERT INTO students (id, name) VALUES (5, 'E'), (6, 'F'), (2, 'G')",
                """
                Line 1, column 61: two rows would have the id 2, but id is the primary key, so each value can be there only once
                INSERT INTO students (id, name) VALUES (5, 'E'), (6, 'F'), (2, 'G')
                                                                            ^
                """);
        failsWith("INSERT INTO students (id, name) VALUES (5, 'E'), (5, 'F')", "the id 5");
        failsWith("INSERT INTO students (id, name) VALUES (5, 'E'), (6, NULL)", "NOT NULL");
        failsWith("INSERT INTO students (id, name) VALUES (5, 'E'), (NULL, 'F')", "primary key");
        failsWith("INSERT INTO students (id) VALUES (5)", "column Name needs a value, but this");
        failsWith("UPDATE students SET name = NULL", "column Name is NOT NULL");
        // Fails at the last row, after the others were worked out.
        run("UPDATE students SET age = 9223372036854775807 WHERE id = 4");
        failsWith("UPDATE students SET age = age + 1", "9223372036854775807 + 1 is too large");
        String big = "'" + "x".repeat(4_050) + "'";
        failsWith(
                "INSERT INTO students (id, name) VALUES (8, 'small'), (9, " + big + ")",
                "a page can hold at most");
    }

    /** Every new page can be the one that does not fit on the disk any more. */
    @Test
    void aFullDiskChangesNoRow() {
        int failures = 0;
        for (int free = 0; free < 12; free++) {
            var storage = new SmallDisk();
            var small = new Database(storage, 4, Trace.OFF);
            small.run("CREATE TABLE t (id INT PRIMARY KEY, x TEXT)");
            small.run("INSERT INTO t VALUES (1, 'one'), (2, 'two')");
            storage.pagesLeft = free;
            var insert = new StringBuilder("INSERT INTO t VALUES (3, 'three')");
            for (int i = 4; i < 400; i++) {
                insert.append(", (" + i + ", '" + "x".repeat(60) + "')");
            }
            database = small;
            try {
                small.run(insert.toString());
                assertEquals(399, ((Result.Rows) small.run("SELECT * FROM t")).rows().size());
            } catch (IllegalStateException diskFull) {
                failures++;
                assertThrows(IllegalStateException.class, () -> small.run("SELECT * FROM t"));
                small.close();
                try (var again = new Database(storage.copy(), 4, Trace.OFF)) {
                    var left = (Result.Rows) again.run("SELECT * FROM t");
                    assertEquals("1, 'one' | 2, 'two'", written(left));
                }
            }
        }
        assertTrue(failures > 5 && failures < 12, "failed " + failures + " times");
    }

    private static final class SmallDisk implements Storage {
        private final MemoryStorage pages = new MemoryStorage();
        private MemoryStorage copy;
        private int pagesLeft = Integer.MAX_VALUE;

        @Override
        public int pageCount() {
            return pages.pageCount();
        }

        @Override
        public int allocate() {
            if (pagesLeft-- <= 0) throw new IllegalStateException("the disk is full");
            return pages.allocate();
        }

        @Override
        public void read(int pageId, byte[] target) {
            pages.read(pageId, target);
        }

        @Override
        public void write(int pageId, byte[] source) {
            pages.write(pageId, source);
        }

        @Override
        public void flush() {
            pages.flush();
        }

        /** What was stored, for opening it again: closed memory is gone. */
        @Override
        public void close() {
            copy = new MemoryStorage();
            var page = new byte[PAGE_SIZE];
            for (int i = 0; i < pages.pageCount(); i++) {
                pages.read(i, page);
                copy.write(copy.allocate(), page);
            }
            pages.close();
        }

        MemoryStorage copy() {
            return copy;
        }
    }

    @Test
    void everythingIsThereAfterReopening() {
        Path file = folder.resolve("students.db");
        try (var first = new Database(new FileStorage(file), 4, Trace.OFF)) {
            first.run(STUDENTS);
            first.run("CREATE INDEX by_city ON students (city)");
            first.run("INSERT INTO students (id, name, city) VALUES (1, 'Asha', 'Pune')");
        }
        try (var second = new Database(new FileStorage(file), 4, Trace.to(events::add))) {
            database = second;
            assertEquals("'Asha'", rows("SELECT name FROM students WHERE city = 'Pune'"));
            assertTrue(source("city = 'Pune'").contains("by_city"));
            failsWith("INSERT INTO students (id, name) VALUES (1, 'B')", "two rows would have");
            failsWith("INSERT INTO students (id) VALUES (2)", "column Name needs a value");
            failsWith(STUDENTS, "there is already a table Students");
            failsWith("CREATE INDEX BY_CITY ON students (age)", "already an index BY_CITY");
        }
    }

    // Errors

    @Test
    void messagesPointAtTheMistake() {
        fails(
                "SELECT name FROM studnts",
                """
                Line 1, column 18: there is no table studnts. Did you mean Students?
                SELECT name FROM studnts
                                 ^
                """);
        fails(
                "SELECT nme FROM students",
                """
                Line 1, column 8: there is no column nme in Students. Did you mean Name?
                SELECT nme FROM students
                       ^
                """);
        fails(
                "SELECT * FROM students WHERE city = \"Chennai\"",
                """
                Line 1, column 37: there is no column Chennai in Students. A text needs single quotes: 'Chennai'. The columns are id, Name, age, city, fee, active, born.
                SELECT * FROM students WHERE city = "Chennai"
                                                    ^
                """);
        fails(
                "INSERT INTO students (id, name) VALUES (5, \"Esha\")",
                """
                Line 1, column 44: VALUES cannot use a column, because the new row does not exist yet. To write a text, use single quotes: 'Esha'
                INSERT INTO students (id, name) VALUES (5, "Esha")
                                                           ^
                """);
        fails(
                "SELECT * FROM students WHERE age > '18'",
                """
                Line 1, column 36: cannot compare age (INTEGER) with '18' (TEXT). Leave out the quotes: 18
                SELECT * FROM students WHERE age > '18'
                                                   ^
                """);
        fails(
                "SELECT * FROM students WHERE city = 'Chennai' OR 'Delhi'",
                """
                Line 1, column 50: OR needs something that is true or false, but 'Delhi' is TEXT. Each side needs its own comparison: a = 1 OR a = 2, or a IN (1, 2)
                SELECT * FROM students WHERE city = 'Chennai' OR 'Delhi'
                                                                 ^
                """);
        fails(
                "INSERT INTO students (id, name) VALUES (5, 'Esha', 20)",
                """
                Line 1, column 52: this row has 3 values, but it needs 2: id, Name
                INSERT INTO students (id, name) VALUES (5, 'Esha', 20)
                                                                   ^
                """);
    }

    @ParameterizedTest
    @CsvSource(
            delimiter = '|',
            quoteCharacter = '~',
            value = {
                "SELECT * FROM students WHERE age            | 29 | WHERE needs something that is true",
                "SELECT * FROM students WHERE NOT age        | 33 | NOT needs something that is true",
                "SELECT * FROM students WHERE active = 1     | 38 | Write TRUE or FALSE",
                "SELECT * FROM students WHERE city = 5       | 36 | A text needs quotes: '5'",
                "SELECT * FROM students WHERE 5 = city       | 29 | A text needs quotes: '5'",
                "SELECT * FROM students WHERE age IN (1, 'a') | 40 | cannot compare age (INTEGER)",
                "SELECT * FROM students WHERE age BETWEEN 1 AND 'b' | 47 | cannot compare age",
                "SELECT * FROM students WHERE born = '2026-02-30' | 36 | '2026-02-30' is not a date",
                "SELECT * FROM students WHERE born = '1.1.2026' | 36 | written like '2026-12-29'",
                "SELECT * FROM students WHERE born = city    | 36 | cannot compare born (DATE)",
                "SELECT city + 1 FROM students               | 7  | + needs numbers, but city is TEXT",
                "SELECT -city FROM students                  | 8  | - needs numbers",
                "SELECT born + 1 FROM students               | 7  | + needs numbers, but born is DATE",
                "SELECT 9223372036854775807 + 1 FROM students | 7 | is too large or too small",
                "SELECT x FROM students                      | 7  | The columns are id, Name",
                "SELECT * FROM nothing                       | 14 | The tables are Students.",
                "SELECT * FROM students ORDER BY x           | 32 | there is no column x",
                "INSERT INTO students VALUES (5)             | 28 | this row has 1 value, but it needs 7",
                "INSERT INTO students (id, x) VALUES (5, 1)  | 26 | there is no column x in Students.",
                "INSERT INTO students (id, ID) VALUES (5, 1) | 26 | column ID is named twice",
                "INSERT INTO students (id, name) VALUES ('5', 'E') | 40 | Leave out the quotes: 5",
                "INSERT INTO students (id, name) VALUES (5.5, 'E') | 40 | column id holds INTEGER",
                "UPDATE students SET x = 1                   | 20 | there is no column x",
                "UPDATE students SET age = 1, AGE = 2        | 29 | column AGE is named twice",
                "UPDATE students SET age = fee               | 26 | column age holds INTEGER, but fee",
                "UPDATE students SET active = 1 AND id = 2   | 29 | AND needs something that is true",
                "UPDATE students SET born = city             | 27 | column born holds DATE",
                "DELETE FROM student                         | 12 | Did you mean Students?",
                "CREATE TABLE STUDENTS (a INT)               | 13 | there is already a table Students",
                "CREATE TABLE t (a INT, b INT, A TEXT)       | 30 | two columns called A",
                "CREATE TABLE t (a INT PRIMARY KEY, b INT PRIMARY KEY) | 35 | only one primary key",
                "CREATE INDEX i ON students (x)              | 28 | there is no column x",
                "CREATE INDEX i ON nothing (x)               | 18 | there is no table nothing",
            })
    void mistakesAreFoundBeforeAnythingRuns(String sql, int position, String part) {
        run("DELETE FROM students"); // So no row can be the reason.
        failsWith(sql, part);
        var error = assertThrows(SqlException.class, () -> database.run(sql));
        assertEquals(position, error.span().start(), error::getMessage);
    }

    @Test
    void namesAndTablesHaveLimits() {
        String longest = "ப".repeat(64);
        run("CREATE TABLE " + longest + " (" + longest + " INT PRIMARY KEY)");
        failsWith("CREATE TABLE " + longest + "x (a INT)", "at most 64 characters");
        failsWith("CREATE TABLE t (" + longest + "x INT)", "at most 64 characters");
        var columns = new ArrayList<String>();
        for (int i = 0; i < 1_000; i++) columns.add("c" + i + " INT");
        run("CREATE TABLE wide (" + String.join(", ", columns) + ")");
        columns.add("d INT");
        failsWith("CREATE TABLE w (" + String.join(", ", columns) + ")", "at most 1000 columns");
    }

    /** As deep and as long as the parser allows, on a thread with Java's normal stack. */
    @Test
    void theLongestExpressionsHaveEnoughStack() throws InterruptedException {
        var problems = new ArrayList<Throwable>();
        var thread =
                new Thread(
                        null,
                        () -> {
                            ids("id" + " + 1".repeat(398) + " > 0");
                            ids("id = 1" + " AND id = 1".repeat(398));
                            ids("NOT ".repeat(200) + "active");
                            ids("(".repeat(200) + "active" + ")".repeat(200));
                            ids("(age IN (1, ".repeat(99) + "age" + "))".repeat(99));
                        },
                        "small stack",
                        1 << 20);
        thread.setUncaughtExceptionHandler((t, e) -> problems.add(e));
        thread.start();
        thread.join();
        // The last one compares a number with true or false, which is a clean error.
        assertTrue(problems.stream().allMatch(e -> e instanceof SqlException), problems::toString);
        assertFalse(problems.isEmpty());
    }

    @Test
    void decimalsHaveALimit() {
        run("CREATE TABLE d (x DECIMAL)");
        run("INSERT INTO d VALUES (0.0001)");
        for (int i = 0; i < 7; i++) run("UPDATE d SET x = x * x"); // 512 digits after the point.
        failsWith("UPDATE d SET x = x * x", "more than 1000 digits");
    }
}
