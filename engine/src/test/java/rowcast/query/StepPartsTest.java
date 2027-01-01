package rowcast.query;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import rowcast.sql.Span;
import rowcast.storage.MemoryStorage;
import rowcast.trace.Trace;
import rowcast.trace.TraceEvent;
import rowcast.trace.TraceEvent.PlanStep.Kind;

/** Every step of a query says which words of the SQL it comes from, so the site can mark them. */
class StepPartsTest {
    private final List<TraceEvent> events = new ArrayList<>();
    private Database database;

    @BeforeEach
    void makeTables() {
        database = new Database(new MemoryStorage(), 20, Trace.to(events::add));
        database.run("CREATE TABLE books (code INT PRIMARY KEY, title TEXT, topic TEXT)");
        database.run("CREATE TABLE loans (id INT PRIMARY KEY, book INT, days INT)");
        database.run("INSERT INTO books VALUES (1, 'Chaos', 'Science'), (2, 'Emma', 'Fiction')");
        database.run("INSERT INTO loans VALUES (1, 1, 5), (2, 1, 9), (3, 2, 7)");
    }

    @AfterEach
    void close() {
        database.close();
    }

    private List<TraceEvent.PlanStep> plan(String sql) {
        events.clear();
        database.run(sql);
        List<TraceEvent.PlanStep> plan = plan(events);
        for (TraceEvent.PlanStep step : plan) check(sql, step);
        return plan;
    }

    static List<TraceEvent.PlanStep> plan(List<TraceEvent> events) {
        return events.stream()
                .filter(event -> event instanceof TraceEvent.PlanStep)
                .map(event -> (TraceEvent.PlanStep) event)
                .toList();
    }

    /** True for every step of every query: it has parts, in order, and they do not overlap. */
    static void check(String sql, TraceEvent.PlanStep step) {
        assertTrue(!step.parts().isEmpty(), () -> "no part for " + step + " in " + sql);
        int end = 0;
        for (Span part : step.parts()) {
            boolean fits = part.start() >= end && part.start() < part.end();
            assertTrue(fits && part.end() <= sql.length(), () -> step + " in " + sql);
            end = part.end();
        }
    }

    /** One line for each step: its kind, and its words of the SQL. */
    private String parts(String sql) {
        return plan(sql).stream()
                .map(step -> step.kind() + ": " + words(sql, step))
                .collect(Collectors.joining("\n"));
    }

    private static String words(String sql, TraceEvent.PlanStep step) {
        return step.parts().stream()
                .map(part -> sql.substring(part.start(), part.end()))
                .collect(Collectors.joining(" | "));
    }

    @Test
    void joinFilterSortColumnsAndLimit() {
        database.joinWith(JoinMethod.HASH);
        assertEquals(
                """
                SCAN: loans l
                SCAN: books AS b
                JOIN: LEFT JOIN books AS b ON b.code = l.book AND l.days > 1
                FILTER: l.days > 5 | b.topic = 'Science'
                SORT: days DESC | 1
                COLUMNS: l.id | title AS name
                LIMIT: LIMIT 2\
                """,
                parts(
                        "SELECT l.id, title AS name FROM loans l LEFT JOIN books AS b ON b.code ="
                                + " l.book AND l.days > 1 WHERE (l.days > 5) AND b.topic = 'Science'"
                                + " ORDER BY days DESC, 1 LIMIT 2"));
    }

    @Test
    void anIndexAlsoComesFromTheConditionItAnswers() {
        assertEquals(
                "INDEX: loans | id = 2\nFILTER: days > 1\nCOLUMNS: *",
                parts("SELECT * FROM loans WHERE days > 1 AND id = 2"));
        database.joinWith(JoinMethod.INDEX);
        assertEquals(
                """
                SCAN: loans
                INDEX: books | code = book
                JOIN: JOIN books ON days > 1 AND code = book
                COLUMNS: title\
                """,
                parts("SELECT title FROM loans JOIN books ON days > 1 AND code = book"));
    }

    @Test
    void aGroupComesFromItsKeysAndEveryUseOfItsFunctions() {
        assertEquals(
                """
                SCAN: loans
                GROUP: COUNT(*) | SUM(days) | COUNT(*) | book | COUNT(*) | MAX(id)
                HAVING: COUNT(*) > 0 | MAX(id) > 1
                SORT: n DESC
                COLUMNS: book | COUNT(*) AS n | SUM(days) + COUNT(*)\
                """,
                parts(
                        "SELECT book, COUNT(*) AS n, SUM(days) + COUNT(*) FROM loans GROUP"
                                + " BY book HAVING COUNT(*) > 0 AND MAX(id) > 1 ORDER BY n"
                                + " DESC"));
    }

    /** A name from AS is marked where it is used, not where it was given. */
    @Test
    void namesFromAsAreMarkedWhereTheyAreUsed() {
        String sql = "SELECT book, COUNT(*) > 1 AS many FROM loans GROUP BY 1 HAVING many";
        assertEquals(
                """
                SCAN: loans
                GROUP: COUNT(*) | 1
                HAVING: many
                COLUMNS: book | COUNT(*) > 1 AS many\
                """,
                parts(sql));
        assertEquals(sql.lastIndexOf("many"), plan(sql).get(2).parts().getFirst().start());
    }

    @Test
    void aGroupWithoutKeysOrFunctionsComesFromHaving() {
        assertEquals(
                "SCAN: loans\nGROUP: HAVING 1 = 1\nHAVING: 1 = 1\nCOLUMNS: 5",
                parts("SELECT 5 FROM loans HAVING 1 = 1"));
    }

    @Test
    void changesHaveStepsToo() {
        assertEquals(
                "INDEX: loans | id = 1\nFILTER: days < 9",
                parts("UPDATE loans SET days = 1 WHERE id = 1 AND days < 9"));
        assertEquals("SCAN: loans", parts("DELETE FROM loans"));
    }

    @Test
    void stepsThatReadSayWhatTheyRead() {
        database.joinWith(JoinMethod.INDEX);
        List<TraceEvent.PlanStep> plan =
                plan("SELECT 1 FROM loans a JOIN books b ON b.code = a.book");
        assertEquals("loans", plan.get(0).table());
        assertEquals(0, plan.get(0).tree());
        assertEquals("books", plan.get(1).table());
        assertEquals(Kind.JOIN, plan.get(2).kind());
        assertEquals("books", plan.get(2).table(), "a join says which table it adds");
        assertNull(plan.get(3).table());

        int tree = database.tables().getFirst().indexes().getFirst().tree().root();
        assertEquals(tree, plan.get(1).tree());
        assertTrue(
                events.stream()
                        .anyMatch(e -> e instanceof TraceEvent.TreeVisit v && v.tree() == tree));
    }
}
