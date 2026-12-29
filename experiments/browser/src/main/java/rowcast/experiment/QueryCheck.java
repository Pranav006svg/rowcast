package rowcast.experiment;

import java.util.ArrayList;
import java.util.List;
import rowcast.query.Database;
import rowcast.query.Result;
import rowcast.sql.SqlException;
import rowcast.storage.MemoryStorage;
import rowcast.trace.Trace;
import rowcast.trace.TraceEvent;

/** Runs whole statements on both platforms: same rows, same steps, same error messages. */
final class QueryCheck {
    private static final int ROWS = 3_000;
    private static final String[] VALUES = {
        "id", "age", "fee", "20", "2.50", "NULL", "0", "-7", "id % 10", "fee * 2", "(age - 3)"
    };
    private static final String[] COMPARISONS = {" = ", " <> ", " < ", " >= "};

    private final Database database;
    private final List<String> events = new ArrayList<>();
    private final List<String> out = new ArrayList<>();
    private int seed = 20261229;

    private QueryCheck() {
        var trace =
                Trace.to(event -> {
                    boolean step =
                            event instanceof TraceEvent.PlanStep
                                    || event instanceof TraceEvent.RowAsked
                                    || event instanceof TraceEvent.RowGiven
                                    || event instanceof TraceEvent.ConditionTested;
                    if (step) events.add(event.toString());
                });
        database = new Database(new MemoryStorage(), 8, trace);
    }

    static List<String> results() {
        var check = new QueryCheck();
        check.examples();
        check.manyRows();
        return check.out;
    }

    private void examples() {
        run("CREATE TABLE Students (id INT PRIMARY KEY, name TEXT NOT NULL, age INT, born DATE)");
        run(
                "INSERT INTO students VALUES (1, 'Asha', 20, '2006-05-01'),"
                        + " (2, 'பாலா 🚆', 17, '2009-01-31'), (3, '\uffee', NULL, NULL)");
        events.clear();
        run(
                "SELECT NAME, age + 1 FROM students WHERE age > 18 OR id = 3 ORDER BY name DESC LIMIT 5");
        out.add("query events " + events);
        run("SELECT * FROM students WHERE id = 2");
        run(
                "SELECT 1 / 3.0, 7 / 2, 0.1 + 0.2, NULL AND FALSE, born FROM students WHERE born < '2008-01-01'");
        run("UPDATE students SET id = id + 1");
        run("DELETE FROM students WHERE age IS NULL");
        run("SELECT * FROM students ORDER BY id DESC");
        for (String wrong :
                List.of(
                        "SELECT nme FROM students",
                        "SELECT * FROM students WHERE name = \"Asha\"",
                        "SELECT * FROM students WHERE age = '20'",
                        "SELECT * FROM students WHERE born = '2026-02-30'",
                        "INSERT INTO students VALUES (9, 'Z', 1, NULL), (2, 'twice', 1, NULL)",
                        "UPDATE students SET age = age + 9223372036854775807",
                        "SELECT -(-9223372036854775807 - 1) FROM students",
                        "SELECT * FROM students WHERE id" + " + 1".repeat(398) + " > 0",
                        "SELECT * FROM students WHERE " + "NOT ".repeat(200) + "age = 1",
                        "SELECT * FROM students WHERE id = 2.0" + " AND id = 2".repeat(398))) {
            run(wrong);
        }
    }

    private void run(String sql) {
        String answer;
        try {
            answer = text(database.run(sql));
        } catch (SqlException e) {
            answer = e.getMessage();
        }
        out.add("query " + answer.replace("\n", " | "));
    }

    /** By hand, because a record's own text shows a decimal in Java's way. */
    private static String text(Result result) {
        return switch (result) {
            case Result.Created(String what) -> "created " + what;
            case Result.Changed(String how, long rows) -> how + " " + rows;
            case Result.Rows rows -> rows.columns() + " " + rows.types() + " " + rows.rows();
        };
    }

    private int next(int below) {
        seed = Work.next(seed);
        return (seed >>> 8) % below;
    }

    /** Random conditions with and without the indexes, on a table larger than the memory. */
    private void manyRows() {
        run("CREATE TABLE many (id INT PRIMARY KEY, age INT, fee DECIMAL, city TEXT)");
        run("CREATE INDEX by_age ON many (age)");
        for (int i = 0; i < ROWS; i += 100) {
            var insert = new StringBuilder("INSERT INTO many VALUES ");
            for (int j = i; j < i + 100; j++) {
                String age = next(9) == 0 ? "NULL" : "" + next(60);
                insert.append(j == i ? "" : ", ")
                        .append("(" + (j * 7 % ROWS) + ", " + age + ", " + next(900) + ".")
                        .append((char) ('0' + next(10)))
                        .append(", 'city-" + next(50) + "')");
            }
            database.run(insert.toString());
        }
        database.run("UPDATE many SET age = age + 1, fee = fee * 1.1 WHERE city < 'city-3'");
        database.run("DELETE FROM many WHERE age = 30 OR fee < 20");
        int hash = 17;
        int found = 0;
        int different = 0;
        for (int i = 0; i < 300; i++) {
            events.clear();
            String sql = "SELECT id, fee, city FROM many WHERE age = " + next(60);
            sql += next(2) == 0 ? " AND " : " OR ";
            sql += VALUES[next(VALUES.length)] + COMPARISONS[next(4)] + VALUES[next(VALUES.length)];
            sql += " ORDER BY fee DESC, id LIMIT 20";
            database.useIndexes(true);
            String with = text(database.run(sql));
            database.useIndexes(false);
            if (!with.equals(text(database.run(sql)))) different++;
            if (with.contains("[[")) found++;
            hash = 31 * hash + with.hashCode();
        }
        database.check();
        out.add(
                "query random 300, with rows "
                        + found
                        + ", different without index "
                        + different
                        + ", all answers "
                        + hash);
    }
}
