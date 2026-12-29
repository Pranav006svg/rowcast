package rowcast.shell;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;
import rowcast.sql.Letters;
import rowcast.storage.MemoryStorage;
import rowcast.storage.Storage;

class ShellTest {
    private final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
    private final PrintStream out = new PrintStream(bytes, true, StandardCharsets.UTF_8);
    private final Shell shell = new Shell(new MemoryStorage(), out);

    private String type(String... lines) {
        return type(shell, lines);
    }

    private String type(Shell shell, String... lines) {
        bytes.reset();
        for (String line : lines) shell.line(line);
        return bytes.toString(StandardCharsets.UTF_8).replace("\r\n", "\n");
    }

    @Test
    void answersAreDrawnAsTables() {
        assertEquals("Made table t.\n\n", type("CREATE TABLE t (Id INT, name TEXT, fee DECIMAL);"));
        assertEquals(
                "3 rows added.\n\n",
                type(
                        "INSERT INTO t VALUES (1, 'Asha', 1.50), (20, 'அ🚆', NULL),",
                        "(3, 'a\tb', 2);"));
        assertEquals(
                """
                +----+------+------+
                | Id | name |  fee |
                +----+------+------+
                |  1 | Asha | 1.50 |
                | 20 | அ🚆  | NULL |
                |  3 | a b  |    2 |
                +----+------+------+
                3 rows (1 page visited)

                """,
                type("SELECT * FROM t;"));
        assertTrue(type("SELECT * FROM t WHERE Id = 5;").startsWith("0 rows ("));
        String longText =
                type("UPDATE t SET name = '" + "x".repeat(300) + "';", "SELECT * FROM t;");
        assertTrue(longText.contains("x... |"), longText);
        assertFalse(shell.failed());
    }

    @Test
    void aStatementEndsAtItsSemicolon() {
        assertEquals("", type("CREATE TABLE t", "", "(a TEXT)"));
        assertTrue(shell.waiting());
        assertEquals("Made table t.\n\n", type("; "));
        assertFalse(shell.waiting());
        String two = type("INSERT INTO t VALUES ('a;b'); DELETE FROM t; -- done;", ";;");
        assertEquals("1 row added.\n\n1 row deleted.\n\n", two);
        type("INSERT INTO t VALUES ('two", "lines');");
        assertTrue(type("SELECT a FROM t;").contains("| two lines |"));
        type("DELETE FROM t");
        bytes.reset();
        shell.end();
        assertEquals(
                "1 row deleted.\n\n", bytes.toString(StandardCharsets.UTF_8).replace("\r", ""));
    }

    @Test
    void mistakesAreShownAndTheShellGoesOn() {
        type("CREATE TABLE t (city TEXT);");
        assertEquals(
                """
                Line 1, column 30: there is no column Chennai in t. A text needs single quotes: 'Chennai'. The columns are city.
                SELECT * FROM t WHERE city = "Chennai";
                                             ^

                """,
                type("SELECT * FROM t WHERE city = \"Chennai\";"));
        assertTrue(shell.failed());
        assertTrue(type("SELECT 'a FROM t;").contains("this text has no closing '"));
        assertFalse(shell.waiting());
        assertTrue(type(".help me").contains("no command .help me"));
        assertTrue(type("SELECT * FROM t;").startsWith("0 rows"));
    }

    /** Escape starts a command to the terminal, and so does U+009B. U+202E turns text around. */
    @Test
    void nothingInTheDataCanControlTheTerminal() {
        String evil = "a\u001b[2J\u009b2J\u202eb\u007f";
        String all = type("CREATE TABLE \"" + evil + "\" (\"" + evil + "\" TEXT);", ".tables");
        type("CREATE INDEX \"i" + evil + "\" ON \"" + evil + "\" (\"" + evil + "\");");
        all += type("INSERT INTO \"" + evil + "\" VALUES ('" + evil + "');", ".steps on");
        all += type("SELECT * FROM \"" + evil + "\" WHERE \"" + evil + "\" = '" + evil + "';");
        all += type("SELECT \"x" + evil + "\" FROM \"" + evil + "\";", "." + evil, ".tables");
        assertTrue(all.contains("[2J"));
        assertTrue(all.codePoints().allMatch(c -> c == '\n' || Letters.canBeShown(c)), all);
        for (int c : new int[] {0x1b, 0x9b, 0x7f, 0x202e, 0x2066, 0x2028}) {
            assertFalse(Letters.canBeShown(c), Integer.toHexString(c));
        }
    }

    @Test
    void theStepsOfAQueryCanBeSeen() {
        type("CREATE TABLE t (id INT PRIMARY KEY, a INT);");
        type("INSERT INTO t VALUES (1, 5), (2, NULL);", ".steps on");
        String shown = type("SELECT id FROM t WHERE a = 5;");
        assertTrue(
                shown.startsWith(
                        """
                        2  work out id
                        1    keep rows where a = 5
                        0      read all of t

                        2  next?
                        1    next?
                        0      next?
                        0      -> 1, 5
                        1       a = 5 is TRUE
                        1    -> 1, 5
                        2  -> 1
                        2  next?
                        1    next?
                        0      next?
                        0      -> 2, NULL
                        1       a = 5 is UNKNOWN
                        0      next?
                        0      -> no more
                        1    -> no more
                        2  -> no more

                        +\
                        """),
                shown);
        assertTrue(type("SELECT id FROM t WHERE id = 2;").contains("through its primary key"));
        type(".indexes off");
        assertTrue(type("SELECT id FROM t WHERE id = 2;").contains("read all of t"));
        type(".steps off");
        assertTrue(type("SELECT id FROM t WHERE id = 2;").startsWith("+"));
    }

    @Test
    void tablesAreListedAndChecked() {
        assertEquals("There are no tables yet.\n", type(".tables"));
        type(
                "CREATE TABLE t (id INT PRIMARY KEY, a TEXT NOT NULL, b DATE); CREATE INDEX i ON t (b);");
        assertEquals(
                "t\n  id INTEGER PRIMARY KEY\n  a TEXT NOT NULL\n  b DATE\n  index i on b\n",
                type(".tables"));
        assertEquals("Everything fits together.\n", type(".check"));
        type(".quit");
        assertTrue(shell.finished());
    }

    /** Closing the window kills the program without closing the database. */
    @Test
    void changesAreInTheFileBeforeTheShellSaysSo() throws Exception {
        var saved = new MemoryStorage();
        var storage = new SavesOnFlush(saved);
        try (var first = new Shell(storage, out)) {
            type(first, "CREATE TABLE t (a INT);", "INSERT INTO t VALUES (7);");
            try (var second = new Shell(saved, out)) {
                assertTrue(type(second, "SELECT * FROM t;").contains("| 7 |"));
            }
        }
    }

    /** Copies its pages at each flush, as only those would survive. */
    private static final class SavesOnFlush implements Storage {
        private final MemoryStorage pages = new MemoryStorage();
        private final MemoryStorage saved;

        SavesOnFlush(MemoryStorage saved) {
            this.saved = saved;
        }

        @Override
        public int pageCount() {
            return pages.pageCount();
        }

        @Override
        public int allocate() {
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
            var page = new byte[PAGE_SIZE];
            for (int i = 0; i < pages.pageCount(); i++) {
                pages.read(i, page);
                if (i == saved.pageCount()) saved.allocate();
                saved.write(i, page);
            }
        }

        @Override
        public void close() {
            pages.close();
        }
    }
}
