package rowcast.browser;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import java.util.Random;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import rowcast.query.Database;
import rowcast.query.JoinMethod;
import rowcast.storage.MemoryStorage;
import rowcast.storage.Storage;
import rowcast.trace.Trace;

class SessionTest {
    private static final Limits VISITOR = Limits.VISITOR;

    private long now;
    private Session session = new Session(null, VISITOR, () -> now);

    private Map<String, Object> run(String sql) {
        return session.answer(sql, null);
    }

    private static Limits with(int events, int rows, int rowLetters, int pages) {
        return new Limits(5_000, events, VISITOR.keptLetters(), rows, rowLetters, pages, 5);
    }

    private static List<?> list(Map<String, Object> answer, String part) {
        return (List<?>) answer.get(part);
    }

    /** Nothing leaked, no index is broken, and no half of a change is there. */
    private void checkPages() {
        var storage = new MemoryStorage();
        byte[] pages = session.pages();
        for (int at = 0; at < pages.length; at += Storage.PAGE_SIZE) {
            byte[] page = new byte[Storage.PAGE_SIZE];
            System.arraycopy(pages, at, page, 0, page.length);
            storage.write(storage.allocate(), page);
        }
        new Database(storage, 50, Trace.OFF).check();
    }

    @Test
    void aQueryGivesItsRowsAndItsEvents() {
        var answer = run("SELECT name FROM members WHERE id = 788");
        assertEquals("rows", answer.get("outcome"));
        assertNull(answer.get("message"));
        assertEquals(List.of(List.of("'Latha Nair'")), answer.get("rows"));
        assertEquals(1L, answer.get("rowCount"));
        assertEquals((long) list(answer, "events").size(), answer.get("total"));
        assertEquals(44, ((Map<?, ?>) answer.get("owners")).size());
    }

    @Test
    void aChangeStaysAndIsInThePages() {
        assertEquals(
                "1 row changed.",
                run("UPDATE members SET name = 'Zoë' WHERE id = 788").get("message"));
        assertEquals("Made table pets.", run("CREATE TABLE pets (name TEXT)").get("message"));
        assertEquals(
                "2 rows added.", run("INSERT INTO pets VALUES ('Rex'), ('Mia')").get("message"));
        session = new Session(session.pages(), VISITOR, () -> now);
        assertEquals(
                List.of(List.of("'Zoë'")),
                run("SELECT name FROM members WHERE id = 788").get("rows"));
        assertEquals(List.of(List.of("2")), run("SELECT COUNT(*) FROM pets").get("rows"));
        checkPages();
    }

    @Test
    void everyVisitorHasTheirOwnCopy() {
        var other = new Session(null, VISITOR, () -> now);
        run("DELETE FROM members");
        assertEquals(List.of(List.of("0")), run("SELECT COUNT(*) FROM members").get("rows"));
        var answer = other.answer("SELECT COUNT(*) FROM members", null);
        assertEquals(List.of(List.of("1200")), answer.get("rows"));
    }

    @Test
    void whatWasThereBeforeAChangeIsToldAsItWas() {
        int pages = ((Map<?, ?>) run("SELECT id FROM cities").get("owners")).size();
        var answer = run("UPDATE members SET name = 'A'");
        assertEquals(pages, ((Map<?, ?>) answer.get("owners")).size());
        assertEquals("1200 rows changed.", answer.get("message"));
        int more = ((Map<?, ?>) run("SELECT id FROM cities").get("owners")).size();
        assertTrue(more > pages, more + " pages");
    }

    @Test
    void aMistakeSaysWhereItIs() {
        var answer = run("SELECT name\nFORM members");
        assertEquals("error", answer.get("outcome"));
        assertEquals("Line 2, column 1", answer.get("place"));
        assertEquals(12, answer.get("start"));
        assertEquals(16, answer.get("end"));
        assertTrue(answer.get("message").toString().contains("Did you mean FROM?"));
        assertEquals("rows", run("SELECT name FROM members LIMIT 1").get("outcome"));
    }

    @Test
    void aQueryThatTakesTooLongIsStopped() {
        session = new Session(null, VISITOR, () -> now += 1_000_000); // A millisecond each look.
        var answer =
                session.answer(
                        "SELECT COUNT(*) FROM members a JOIN members b ON a.id < b.id", null);
        assertEquals("stopped", answer.get("outcome"));
        assertEquals(
                "Stopped, because it took too long. A statement may run for 5 seconds here. Nothing"
                        + " was changed.",
                answer.get("message"));
        assertEquals(12_000, list(answer, "events").size());
        long total = (long) answer.get("total");
        assertTrue(total > 12_000 && total < 1_400_000, total + " events");
        assertEquals("rows", run("SELECT id FROM cities").get("outcome"));
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "SELECT a.id FROM members a JOIN members b ON a.id <> b.id",
                "SELECT COUNT(*) FROM members a ORDER BY COUNT(*)",
                "SELECT id FROM members ORDER BY name LIMIT 1",
                "SELECT COUNT(*) FROM loans l JOIN members m ON m.id = l.member",
                "SELECT id, COUNT(*) FROM members GROUP BY id LIMIT 1",
            })
    void aQueryMayHoldOnlySoManyRows(String sql) {
        session = new Session(null, with(12_000, 1_000, 1_000_000, 1_000), () -> now);
        boolean small = sql.contains("FROM members a ORDER"); // One group is all it holds.
        var answer = run(sql);
        assertEquals(small ? "rows" : "stopped", answer.get("outcome"));
        if (!small) assertTrue(answer.get("message").toString().contains("hold 1,000 rows here"));
    }

    @Test
    void longRowsCountMore() {
        session = new Session(null, with(12_000, 50_000, 20_000, 1_000), () -> now);
        var answer = run("SELECT * FROM members");
        assertEquals("stopped", answer.get("outcome"));
        assertTrue(answer.get("message").toString().contains("10 MB of rows"));
    }

    /** Stops an UPDATE at many places, also in the middle of writing. Nothing of it may stay. */
    @Test
    void aStoppedChangeLeavesNothingBehind() {
        byte[] before = session.pages();
        String sql = "UPDATE members SET id = id + 5000, name = 'X'";
        var random = new Random(20270102);
        int inTheMiddle = 0;
        for (int i = 0; i < 40; i++) {
            long looks = 1 + random.nextInt(60);
            now = 0;
            long[] left = {looks};
            session = new Session(before, VISITOR, () -> left[0]-- > 0 ? 0 : 6_000_000_000L);
            var answer = session.answer(sql, null);
            if (answer.get("outcome").equals("changed")) continue;
            assertEquals("stopped", answer.get("outcome"));
            if ((long) answer.get("total") > 3_700) inTheMiddle++; // After the last row was read.
            assertArrayEquals(before, session.pages());
            assertEquals("rows", session.answer("SELECT id FROM cities", null).get("outcome"));
        }
        assertTrue(inTheMiddle > 5, inTheMiddle + " times while writing");
        checkPages();
    }

    @Test
    void theFileMayNotGrowForever() {
        session = new Session(null, with(12_000, 50_000, 10_000_000, 120), () -> now);
        Map<String, Object> answer = Map.of();
        int changes = 0;
        for (; changes < 20; changes++) {
            answer = run("UPDATE members SET name = 'A'");
            if (!answer.get("outcome").equals("changed")) break;
        }
        assertTrue(changes > 0 && changes < 20, changes + " changes");
        assertEquals(
                "Stopped, because your copy is full. It may have 120 pages of 4 KB. Reset gives you"
                        + " a fresh one. Nothing was changed.",
                answer.get("message"));
        assertTrue(session.pages().length <= 120 * Storage.PAGE_SIZE);
        assertEquals(List.of(List.of("1200")), run("SELECT COUNT(*) FROM members").get("rows"));
        checkPages();
    }

    @Test
    void aStatementThatIsTooLongIsRefused() {
        var answer = run("SELECT name FROM members -- " + "x".repeat(5_000));
        assertEquals("refused", answer.get("outcome"));
        assertTrue(answer.get("message").toString().contains("may have 5,000 characters"));
    }

    /** All rows are counted, but a page with 50,000 rows would be as slow as the query. */
    @Test
    void aLongResultIsCut() {
        var answer = run("SELECT id FROM members");
        assertEquals(Session.ROWS_SHOWN, list(answer, "rows").size());
        assertEquals(1_200L, answer.get("rowCount"));
    }

    @Test
    void aJoinCanBeAskedFor() {
        String sql = "SELECT COUNT(*) FROM loans l JOIN members m ON m.id = l.member";
        for (JoinMethod method : JoinMethod.values()) {
            var answer = session.answer(sql, method);
            assertEquals(List.of(List.of("400")), answer.get("rows"));
            assertTrue(Json.write(answer).contains(method.words));
        }
    }

    /** The library is made once and then copied, so this is the same file each time. */
    @Test
    void aFreshCopyIsAlwaysTheSame() {
        byte[] first = session.pages();
        run("DELETE FROM loans");
        assertArrayEquals(first, new Session(null, VISITOR, () -> now).pages());
    }
}
