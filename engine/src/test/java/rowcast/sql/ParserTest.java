package rowcast.sql;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static rowcast.sql.RandomSql.withoutPlaces;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Random;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import rowcast.sql.Expression.Literal;
import rowcast.sql.Token.Kind;
import rowcast.trace.Trace;
import rowcast.trace.TraceEvent;

@Timeout(value = 60, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class ParserTest {
    private static final long SEED = 20261228;

    private static Expression condition(String text) {
        var select = (Statement.Select) Parser.parse("SELECT * FROM t WHERE " + text);
        return select.where().condition();
    }

    // The right tree

    /** Written by hand. The writer could share a mistake with the parser; these cannot. */
    @ParameterizedTest
    @CsvSource(
            delimiter = '|',
            quoteCharacter = '~',
            value = {
                "a OR b AND c              | a OR (b AND c)",
                "a AND b OR c              | (a AND b) OR c",
                "a OR b AND c OR d         | (a OR (b AND c)) OR d",
                "NOT a AND b               | (NOT a) AND b",
                "NOT a OR b                | (NOT a) OR b",
                "a AND NOT b OR c          | (a AND (NOT b)) OR c",
                "NOT a = b                 | NOT (a = b)",
                "NOT NOT a                 | NOT (NOT a)",
                "NOT a IS NULL             | NOT (a IS NULL)",
                "NOT a IN (1)              | NOT (a IN (1))",
                "NOT a BETWEEN 1 AND 2     | NOT (a BETWEEN 1 AND 2)",
                "a = 1 AND b = 2           | (a = 1) AND (b = 2)",
                "a = b OR c                | (a = b) OR c",
                "a + 1 > b * 2             | (a + 1) > (b * 2)",
                "a + b * c                 | a + (b * c)",
                "a * b + c                 | (a * b) + c",
                "a - b - c                 | (a - b) - c",
                "a / b / c                 | (a / b) / c",
                "a / b * c                 | (a / b) * c",
                "a % b * c                 | (a % b) * c",
                "a - b + c                 | (a - b) + c",
                "a - b % c                 | a - (b % c)",
                "-a * b                    | (-a) * b",
                "-a + b                    | (-a) + b",
                "a * -b                    | a * (-b)",
                "a - -b                    | a - (-b)",
                "5--3                      | 5 - (-3)",
                "- -a                      | -(-a)",
                "a + 1 IS NULL             | (a + 1) IS NULL",
                "a BETWEEN 1 AND 2 AND b   | (a BETWEEN 1 AND 2) AND b",
                "a BETWEEN 1 AND 2 OR b    | (a BETWEEN 1 AND 2) OR b",
                "a BETWEEN b + 1 AND c * 2 | a BETWEEN (b + 1) AND (c * 2)",
                "a IN (1, b OR c AND d)    | a IN (1, (b OR (c AND d)))",
                "a = 'x' AND b OR c = 2    | ((a = 'x') AND b) OR (c = 2)",
            })
    void operatorsHoldTogetherAsTheyShould(String without, String with) {
        assertEquals(withoutPlaces(condition(with)), withoutPlaces(condition(without)));
    }

    @Test
    void joinsAndShortNames() {
        assertEquals(
                """
                SELECT
                  AS total
                    +
                      column s.age
                      1
                  m.*
                  table students AS s
                  JOIN
                    table marks AS m
                    =
                      column s.id
                      column m.student
                  LEFT JOIN
                    table towns
                    AND
                      TRUE
                      column town
                  WHERE
                    column x
                """,
                draw(
                        "SELECT s . age + 1 AS total, m .* FROM students s INNER JOIN marks AS m"
                                + " ON s.id = m.student LEFT OUTER JOIN towns ON true AND town"
                                + " WHERE x"));
        assertEquals(
                """
                SELECT
                  column town
                  COUNT(*)
                  +
                    MAX
                      column age
                    1
                  column count
                  table students
                  GROUP BY
                    column town
                  HAVING
                    >
                      COUNT
                        column count
                      2
                """,
                draw(
                        "SELECT town, count(*), Max (age) + 1, count FROM students"
                                + " GROUP BY town HAVING COUNT(count) > 2"));
        String quoted = "SELECT a FROM t \"right\" JOIN u AS using ON a = b";
        assertEquals(
                "SELECT a FROM t AS right JOIN u AS using ON a = b",
                SqlWriter.write(Parser.parse(quoted)));
    }

    /** They mean the same, but the tree keeps what was written. */
    @Test
    void notBetweenIsOneOperator() {
        assertEquals("NOT BETWEEN", Outline.label(condition("a NOT BETWEEN 1 AND 2")));
        assertEquals("NOT", Outline.label(condition("NOT a BETWEEN 1 AND 2")));
        assertEquals("NOT IN", Outline.label(condition("a NOT IN (1)")));
        assertEquals("IS NOT NULL", Outline.label(condition("a IS NOT NULL")));
    }

    @Test
    void theShapeOfTheTreeIsAsDrawn() {
        assertEquals(
                """
                SELECT
                  column name
                  table students
                  WHERE
                    OR
                      >
                        column age
                        18
                      AND
                        =
                          column city
                          'Chennai'
                        =
                          column active
                          TRUE
                """,
                draw(
                        "SELECT name FROM students WHERE age > 18 OR city = 'Chennai' AND active ="
                                + " true"));
        assertEquals(
                """
                INSERT
                  name t
                  name a
                  row
                    1
                  row
                    -2.50
                """,
                draw("insert into t (a) values (1), (-2.50);"));
        assertEquals(
                """
                CREATE TABLE
                  name t
                  INTEGER
                    name id
                  BOOLEAN
                    name date
                """,
                draw("create table t (id int, date bool)"));
        assertEquals(
                """
                CREATE TABLE
                  name t
                  INTEGER PRIMARY KEY
                    name id
                  TEXT NOT NULL
                    name city
                """,
                draw("create table t (id int primary key, city text not null)"));
        assertEquals(
                """
                UPDATE
                  name t
                  SET
                    name a
                    +
                      column a
                      1
                  SET
                    name b
                    NULL
                  WHERE
                    IS NULL
                      column b
                """,
                draw("UPDATE t SET a = a + 1, b = NULL WHERE b IS NULL"));
        assertEquals(
                """
                DELETE
                  name t
                """,
                draw("DELETE FROM t"));
        assertEquals(
                """
                SELECT
                  *
                  table t
                  ORDER BY
                    column a
                  ORDER BY, descending
                    minus
                      column b
                  LIMIT 10
                """,
                draw("SELECT * FROM t ORDER BY a ASC, -b DESC LIMIT 10"));
        assertEquals(
                """
                CREATE INDEX
                  name by_city
                  name students
                  name city
                """,
                draw("CREATE INDEX by_city ON students (city)"));
    }

    private static String draw(String sql) {
        var out = new StringBuilder();
        draw(Outline.of(Parser.parse(sql)), "", out);
        return out.toString();
    }

    private static void draw(Outline node, String indent, StringBuilder out) {
        out.append(indent).append(node.label()).append("\n");
        for (Outline child : node.children()) draw(child, indent + "  ", out);
    }

    @ParameterizedTest
    @CsvSource(
            delimiter = '|',
            quoteCharacter = '~',
            value = {
                "7                    | Int[value=7]",
                "-7                   | Int[value=-7]",
                "- 7                  | Int[value=-7]",
                "007                  | Int[value=7]",
                "9223372036854775807  | Int[value=9223372036854775807]",
                "-9223372036854775808 | Int[value=-9223372036854775808]",
                "1.50                 | Decimal[value=1.50]",
                "-.5                  | Decimal[value=-0.5]",
                "'it''s'              | Text[value=it's]",
                "''                   | Text[value=]",
                "'SELECT -- (;'       | Text[value=SELECT -- (;]",
                "nUlL                 | Null[]",
                "True                 | Bool[value=true]",
                "FALSE                | Bool[value=false]",
            })
    void valuesAreReadExactly(String sql, String value) {
        assertEquals(value, ((Literal) condition(sql)).value().toString());
    }

    @Test
    void namesKeepTheirSpelling() {
        assertEquals("Column(null Alter )", withoutPlaces(condition("Alter")));
        assertEquals("Column(null order )", withoutPlaces(condition("\"order\"")));
        assertEquals("Column(null a\"b )", withoutPlaces(condition("\"a\"\"b\"")));
        assertEquals("Column(null பெயர் )", withoutPlaces(condition("பெயர்")));
        // Java's toUpperCase would turn the first letter, a long s, into a normal S.
        assertEquals("Column(null ſelect )", withoutPlaces(condition("ſelect")));
    }

    // There and back

    /**
     * Each random tree is written twice, with as few brackets as possible and with brackets around
     * everything. Both must give the same tree back.
     */
    @Test
    @Tag("slow") // So that breakParser can try the quick tests first.
    void whatIsWrittenIsReadAsTheSameTree() {
        var sql = new RandomSql(new Random(SEED));
        var kinds = new HashMap<Class<?>, Integer>();
        for (int i = 0; i < 20_000; i++) {
            Statement tree = sql.statement();
            String wanted = withoutPlaces(tree);
            String shortest = SqlWriter.write(tree);
            assertEquals(wanted, withoutPlaces(Parser.parse(shortest)), shortest);
            assertEquals(shortest, SqlWriter.write(Parser.parse(shortest)));
            String messy = sql.messy(tree);
            assertEquals(wanted, withoutPlaces(Parser.parse(messy)), messy);
            kinds.merge(tree.getClass(), 1, Integer::sum);
        }
        assertEquals(6, kinds.size());
        System.out.println("20,000 random statements, each written in two ways: " + kinds.values());
    }

    @Test
    void theWriterUsesNoBracketsThatAreNotNeeded() {
        for (String sql :
                List.of(
                        "SELECT * FROM t WHERE a OR b AND NOT c = 1 + 2 * -d",
                        "SELECT (a OR b) AND c FROM t",
                        "SELECT a - (b - c), a - b - c, -(5), -5, - -a, - -5 FROM t",
                        "SELECT (NOT a) = b, (a = b) = c, (a IS NULL) IS NULL FROM \"order\"",
                        "INSERT INTO t (a, b) VALUES (1, 'it''s'), (NULL, TRUE)",
                        "SELECT a FROM t WHERE a NOT IN (1, 2) ORDER BY a DESC, b LIMIT 3")) {
            assertEquals(sql, SqlWriter.write(Parser.parse(sql)));
        }
    }

    // Places in the text

    /** The text of every expression, cut out by its span, must be that expression again. */
    @Test
    @Tag("slow") // So that breakParser can try the quick tests first.
    void everyNodeAndTokenKnowsItsPlace() {
        var sql = new RandomSql(new Random(SEED + 1));
        int checked = 0;
        for (int i = 0; i < 2_000; i++) {
            Statement tree = sql.statement();
            for (String text : List.of(sql.messy(tree), SqlWriter.write(tree))) {
                Statement parsed = Parser.parse(text);
                assertEquals(
                        withoutPlaces(parsed),
                        withoutPlaces(Parser.parse(cut(text, parsed.span()))));
                childrenAreInsideAndInOrder(Outline.of(parsed));
                if (parsed instanceof Statement.Select select) {
                    if (select.where() == null) continue;
                    assertTrue(cut(text, select.where().span()).toUpperCase().startsWith("WHERE"));
                    checked += expressionsAreWhereTheySay(text, select.where().condition());
                }
                tokensCoverTheText(text);
            }
        }
        assertTrue(checked > 10_000, "only " + checked);
    }

    private static String cut(String text, Span span) {
        return text.substring(span.start(), span.end());
    }

    private static int expressionsAreWhereTheySay(String text, Expression expression) {
        String own = cut(text, expression.span());
        assertEquals(withoutPlaces(expression), withoutPlaces(condition(own)), own);
        int count = 1;
        for (var child : expression.children()) count += expressionsAreWhereTheySay(text, child);
        return count;
    }

    private static void childrenAreInsideAndInOrder(Outline node) {
        int from = node.span().start();
        for (Outline child : node.children()) {
            assertTrue(child.span().start() >= from, node + " has a child too far left");
            assertTrue(child.span().end() > child.span().start(), child + " is empty");
            from = child.span().end();
            childrenAreInsideAndInOrder(child);
        }
        assertTrue(from <= node.span().end(), node + " has a child too far right");
    }

    private static void tokensCoverTheText(String text) {
        int at = 0;
        for (Token token : Tokenizer.tokens(text)) {
            String between = text.substring(at, token.span().start());
            if (token.kind() == Kind.END) {
                assertEquals(new Span(at, at), token.span());
                return;
            }
            String left = between.replaceAll("-- [^\n]*", "").replace('\u00a0', ' ');
            assertTrue(left.isBlank(), "not in any token: " + between);
            assertTrue(token.span().end() > token.span().start());
            at = token.span().end();
        }
    }

    @Test
    void theTraceShowsTokensAndFinishedNodesInOrder() {
        var events = new ArrayList<String>();
        var trace =
                Trace.to(event ->
                        events.add(
                                switch (event) {
                                    case TraceEvent.SqlToken token -> token.value();
                                    case TraceEvent.SqlNode node ->
                                            "[" + node.label() + " " + node.start() + "]";
                                    default -> throw new AssertionError(event);
                                }));
        Parser.parse("SELECT a FROM t WHERE a OR b AND c", trace);
        assertEquals(
                "SELECT a FROM [column a 7] t WHERE [table t 14] a OR [column a 22] b AND"
                        + " [column b 27] c  [column c 33] [AND 27] [OR 22] [WHERE 16] [SELECT 0]",
                String.join(" ", events));
    }

    // Errors

    private static void fails(String sql, String expected) {
        var error = assertThrows(SqlException.class, () -> Parser.parse(sql), sql);
        assertEquals(expected.stripTrailing(), error.getMessage());
        assertTrue(error.getMessage().startsWith(error.place() + ": " + error.problem() + "\n"));
    }

    @Test
    void misspelledKeywords() {
        fails(
                "SELCT name FROM students",
                """
                Line 1, column 1: expected CREATE, INSERT, UPDATE, DELETE or SELECT, but found SELCT. Did you mean SELECT?
                SELCT name FROM students
                ^
                """);
        fails(
                "SELECT name FORM students",
                """
                Line 1, column 13: expected an operator, AS, a comma or FROM, but found FORM. Did you mean FROM?
                SELECT name FORM students
                            ^
                """);
        fails(
                "SELECT *\nFROM students\nWEHRE age > 18",
                """
                Line 3, column 1: WEHRE would be a short name for the table. Did you mean WHERE?
                WEHRE age > 18
                ^
                """);
        fails(
                "SELECT a FROM t WHERE a > 1 ODER BY a",
                """
                Line 1, column 29: expected an operator, GROUP BY, HAVING, ORDER BY, LIMIT or the end of the statement, but found ODER. Did you mean ORDER?
                SELECT a FROM t WHERE a > 1 ODER BY a
                                            ^
                """);
        fails(
                "CREATE TABLE t (id INTEGR)",
                """
                Line 1, column 20: expected a type (INTEGER, DECIMAL, TEXT, BOOLEAN or DATE), but found INTEGR. Did you mean INTEGER?
                CREATE TABLE t (id INTEGR)
                                   ^
                """);
        for (var pair :
                List.of(
                        "CREAT TABLE t (a INT)|CREATE",
                        "CREATE TABEL t (a INT)|TABLE",
                        "CREATE INDX i ON t (a)|INDEX",
                        "INSERT INOT t VALUES (1)|INTO",
                        "INSERT INTO t VALEUS (1)|VALUES",
                        "SELECT a FROM t WHERE a BETWEN 1 AND 2|BETWEEN",
                        "SELECT a FROM t WHERE a BETWEEN 1 ADN 2|AND",
                        "SELECT a FROM t WHERE a = 1 AN b = 2|AND",
                        "SELECT a FROM t WHERE a = 1 RO b = 2|OR",
                        "SELECT a FROM t WHERE a IS NOT NUL|NULL",
                        "SELECT a FROM t ORDER YB a|BY",
                        "SELECT a FROM t ORDER BY a DECS|DESC",
                        "SELECT a FROM t LIMT 5|LIMIT",
                        "SELECT a FROM t GROPU BY a|GROUP",
                        "SELECT a FROM t WHERE a = 1 GRUOP BY a|GROUP",
                        "SELECT a FROM t GROUP BY a HAVNG a = 1|HAVING",
                        "SELECT a FROM t JION u ON a = b|JOIN",
                        "SELECT a FROM t s JION u ON a = b|JOIN",
                        "SELECT a FROM t LEFT JION u ON a = b|JOIN",
                        "SELECT a FROM t JOIN u NO a = b|ON",
                        "SELECT a FROM t JOIN u WERE a = b|WHERE",
                        "UPDAET t SET a = 1|UPDATE",
                        "UPDATE t STE a = 1|SET",
                        "DELET FROM t|DELETE",
                        "DELETE FORM t|FROM",
                        "CREATE TABLE t (a INT PRIMRY KEY)|PRIMARY")) {
            String[] parts = pair.split("\\|");
            var error = assertThrows(SqlException.class, () -> Parser.parse(parts[0]));
            assertTrue(error.problem().endsWith("Did you mean " + parts[1] + "?"), error::problem);
        }
        // Nothing is close to these, so there must be no guess.
        for (String sql :
                List.of(
                        "SELECT a b FROM t",
                        "HELLO",
                        "SELECT a FROM t x y",
                        "SELECT a FROM t \"WERE\" a = 1",
                        "SELECT a AS b c FROM t",
                        "SELECT \"FORM\" t")) {
            var error = assertThrows(SqlException.class, () -> Parser.parse(sql));
            assertFalse(error.problem().contains("Did you mean"), error::problem);
        }
    }

    @Test
    void brackets() {
        fails(
                "SELECT * FROM t WHERE (a = 1 OR b = 2",
                """
                Line 1, column 38: the statement ends too early: expected an operator or a closing bracket. The ( at line 1, column 23 is not closed.
                SELECT * FROM t WHERE (a = 1 OR b = 2
                                                     ^
                """);
        fails(
                "SELECT * FROM t WHERE (a = 1 ORDER BY a",
                """
                Line 1, column 30: expected an operator or a closing bracket, but found the keyword ORDER. The ( at line 1, column 23 is not closed.
                SELECT * FROM t WHERE (a = 1 ORDER BY a
                                             ^
                """);
        // The bracket is closed, only a word is too much.
        fails(
                "CREATE TABLE t (id INT UNIQUE)",
                """
                Line 1, column 24: expected NOT NULL, PRIMARY KEY, a comma or a closing bracket, but found UNIQUE.
                CREATE TABLE t (id INT UNIQUE)
                                       ^
                """);
        // Each can stand there once, in any order.
        fails(
                "CREATE TABLE t (id INT PRIMARY KEY NOT NULL",
                """
                Line 1, column 44: the statement ends too early: expected a comma or a closing bracket. The ( at line 1, column 16 is not closed.
                CREATE TABLE t (id INT PRIMARY KEY NOT NULL
                                                           ^
                """);
        fails(
                "SELECT * FROM t WHERE a = 1)",
                """
                Line 1, column 28: this ) has no opening bracket
                SELECT * FROM t WHERE a = 1)
                                           ^
                """);
        fails(
                "INSERT INTO t VALUES 1, 2",
                """
                Line 1, column 22: expected an opening bracket, but found the number 1.
                INSERT INTO t VALUES 1, 2
                                     ^
                """);
        fails(
                "SELECT a FROM t WHERE a IN ()",
                """
                Line 1, column 29: expected a column or a value, but found a closing bracket.
                SELECT a FROM t WHERE a IN ()
                                            ^
                """);
    }

    @Test
    void quotes() {
        fails(
                "SELECT * FROM students WHERE city = 'Chennai AND age > 18",
                """
                Line 1, column 37: this text has no closing '
                SELECT * FROM students WHERE city = 'Chennai AND age > 18
                                                    ^
                """);
        fails(
                "SELECT * FROM t WHERE a = 'it's",
                """
                Line 1, column 31: expected an operator, GROUP BY, HAVING, ORDER BY, LIMIT or the end of the statement, but found s. To write a ' inside a text, write it twice: 'it''s'.
                SELECT * FROM t WHERE a = 'it's
                                              ^
                """);
        fails(
                "SELECT \"name FROM t",
                """
                Line 1, column 8: this name has no closing "
                SELECT "name FROM t
                       ^
                """);
        fails(
                "SELECT * FROM t WHERE a = ‘x’",
                """
                Line 1, column 27: this is a curly quote. Text needs straight ones: 'Chennai'
                SELECT * FROM t WHERE a = ‘x’
                                          ^
                """);
    }

    /** What is missing when a statement stops after each of its words. */
    @ParameterizedTest
    @CsvSource(
            delimiter = '|',
            quoteCharacter = '~',
            value = {
                "~~                            | CREATE, INSERT, UPDATE, DELETE or SELECT",
                "SELECT                        | *, a column or a value",
                "SELECT a,                     | *, a column or a value",
                "SELECT a                      | an operator, AS, a comma or FROM",
                "SELECT a FROM                 | the name of a table",
                "SELECT a AS                   | a name for the column",
                "SELECT s.                     | the name of a column",
                "SELECT a FROM t AS            | a short name for the table",
                "SELECT a FROM t LEFT          | OUTER or JOIN",
                "SELECT a FROM t INNER         | JOIN",
                "SELECT a FROM t JOIN          | the name of a table",
                "SELECT a FROM t JOIN u        | AS or ON",
                "SELECT a FROM t s JOIN u v    | ON",
                "SELECT a FROM t JOIN u ON     | a column or a value",
                "SELECT a FROM t WHERE         | a column or a value",
                "SELECT a FROM t WHERE a >     | a column or a value",
                "SELECT a FROM t WHERE a = 1 AND | a column or a value",
                "SELECT a FROM t WHERE NOT     | a column or a value",
                "SELECT a FROM t WHERE a NOT   | BETWEEN or IN",
                "SELECT a FROM t WHERE a IS    | NOT or NULL",
                "SELECT a FROM t WHERE a IS NOT | NULL",
                "SELECT a FROM t WHERE a IN    | an opening bracket",
                "SELECT a FROM t WHERE a BETWEEN 1 | an operator or AND",
                "SELECT a FROM t WHERE a BETWEEN 1 AND | a column or a value",
                "SELECT a FROM t GROUP         | BY",
                "SELECT a FROM t GROUP BY      | a column or a value",
                "SELECT a FROM t HAVING        | a column or a value",
                "SELECT MAX(                   | a column or a value",
                "SELECT a FROM t ORDER         | BY",
                "SELECT a FROM t ORDER BY      | a column or a value",
                "SELECT a FROM t LIMIT         | a whole number",
                "INSERT                        | INTO",
                "INSERT INTO                   | the name of a table",
                "INSERT INTO t                 | an opening bracket or VALUES",
                "INSERT INTO t VALUES          | an opening bracket",
                "INSERT INTO t VALUES (1),     | an opening bracket",
                "CREATE                        | TABLE or INDEX",
                "CREATE TABLE                  | a name for the table",
                "CREATE TABLE t                | an opening bracket",
                "CREATE TABLE t (              | a name for a column",
                "CREATE TABLE t (a             | a type (INTEGER, DECIMAL, TEXT, BOOLEAN or DATE)",
                "CREATE TABLE t (a INT NOT     | NULL",
                "CREATE TABLE t (a INT PRIMARY | KEY",
                "UPDATE                        | the name of a table",
                "UPDATE t                      | SET",
                "UPDATE t SET                  | the name of a column",
                "UPDATE t SET a                | =",
                "UPDATE t SET a =              | a column or a value",
                "UPDATE t SET a = 1 WHERE      | a column or a value",
                "DELETE                        | FROM",
                "DELETE FROM                   | the name of a table",
                "DELETE FROM t WHERE           | a column or a value",
                "CREATE INDEX                  | a name for the index",
                "CREATE INDEX i                | ON",
                "CREATE INDEX i ON t           | an opening bracket",
                "CREATE INDEX i ON t (         | the name of a column",
            })
    void halfFinishedStatements(String sql, String missing) {
        // Spaces and a comment after the last word must not move the place.
        var error = assertThrows(SqlException.class, () -> Parser.parse(sql + "  \n-- end\n"));
        assertEquals("the statement ends too early: expected " + missing + ".", error.problem());
        assertEquals(new Span(sql.length(), sql.length()), error.span());
    }

    @ParameterizedTest
    @CsvSource(
            delimiter = '|',
            quoteCharacter = '~',
            value = {
                "SELECT FROM t                      | 7  | but found the keyword FROM.",
                "SELECT a, FROM t                   | 10 | but found the keyword FROM.",
                "SELECT a FROM order                | 14 | put it in double quotes: \"order\".",
                "SELECT a FROM t WHERE 1 < a < 5    | 28 | a comparison cannot follow another one",
                "SELECT a FROM t WHERE a = b IS NULL | 28 | a comparison cannot follow another one",
                "SELECT s.t.a FROM s                | 10 | but found a full stop.",
                "SELECT s.* + 1 FROM s              | 11 | expected a comma or FROM, but found +",
                "SELECT a FROM t WHERE t.*          | 24 | expected the name of a column, but found *",
                "SELECT a FROM t ORDER BY t.order   | 27 | put it in double quotes: \"order\".",
                "SELECT a AS 'Total' FROM t         | 12 | A name needs no quotes, or double ones.",
                "SELECT a FROM t RIGHT JOIN u ON a = b | 16 | Swap the two tables",
                "SELECT a FROM t x right JOIN u ON a = b | 18 | Swap the two tables",
                "SELECT a FROM t FULL OUTER JOIN u ON a = b | 16 | no FULL JOIN",
                "SELECT a FROM t CROSS JOIN u       | 16 | Write JOIN and ON TRUE",
                "SELECT a FROM t NATURAL JOIN u     | 16 | no NATURAL JOIN",
                "SELECT a FROM t JOIN u USING (id)  | 23 | Write ON a.id = b.id",
                "SELECT a FROM t JOIN u WHERE a = b | 23 | expected AS or ON",
                "SELECT a FROM t, u                 | 15 | To read several tables, write FROM a JOIN b ON a.id = b.id.",
                "SELECT a. FROM t WHERE 1           | 10 | but found the keyword FROM.",
                "SELECT a FROM t;;                  | 16 | but found a semicolon.",
                "SELECT total(a) FROM t             | 7  | Rowcast has COUNT, SUM, AVG, MIN, MAX",
                "SELECT cuont(*) FROM t             | 7  | Did you mean COUNT?",
                "SELECT SUM(*) FROM t               | 11 | only COUNT can take *",
                "SELECT COUNT() FROM t              | 13 | expected *, a column or a value, but",
                "SELECT COUNT(DISTINCT a) FROM t    | 13 | Rowcast has no DISTINCT yet",
                "SELECT MAX(a, b) FROM t            | 12 | expected an operator or a closing bracket",
                "SELECT a FROM t HAVING a GROUP BY a | 25 | but found the keyword GROUP",
                "SELECT a FROM t GROUP BY a WHERE a | 27 | but found the keyword WHERE",
                "SELECT a FROM t LIMIT -1           | 22 | expected a whole number, but found -.",
                "SELECT a FROM t LIMIT 1.5          | 22 | but found the number 1.5.",
                "SELECT a FROM t; SELECT b FROM t   | 17 | Rowcast runs one statement at a time.",
                "SELECT 9223372036854775808 FROM t  | 7  | whole numbers go from",
                "SELECT 12abc FROM t                | 9  | a number cannot go on with a letter",
                "SELECT 5. FROM t                   | 9  | expected a digit after the decimal point",
                "SELECT a FROM t WHERE a == 1       | 25 | expected a column or a value",
                "SELECT a ? FROM t                  | 9  | does not use the character ?",
                "SELECT `a` FROM t                  | 7  | go in double quotes",
                "SELECT \"\" FROM t                 | 7  | a name cannot be empty",
                "CREATE TABLE t (a DECIMAL(10, 2))  | 25 | types have no size here",
                "CREATE TABLE t (a VARCHAR(10))     | 18 | expected a type (INTEGER",
                "CREATE TABLE t (a INT, PRIMARY KEY (a)) | 23 | write PRIMARY KEY after the type of its",
                "CREATE TABLE t (a INT NOT NULL NOT NULL) | 31 | but found the keyword NOT.",
                "UPDATE t SET a = 1, b              | 21 | expected =",
                "DELETE t WHERE a = 1               | 7  | expected FROM, but found t.",
                "SELECT key FROM t                  | 7  | but found the keyword KEY.",
                "CREATE INDEX i ON t (a, b)         | 22 | an index has only one column",
                "INSERT INTO t VALUES (1 2)         | 24 | expected an operator, a comma or a closing bracket, but",
            })
    void otherMistakes(String sql, int position, String part) {
        var error = assertThrows(SqlException.class, () -> Parser.parse(sql));
        assertEquals(position, error.span().start(), error::getMessage);
        assertTrue(error.problem().contains(part), error::problem);
    }

    /** Letters that are wider, narrower or longer than one char must not move the ^. */
    @Test
    void theArrowPointsAtTheRightLetter() {
        fails(
                "SELECT\ta,\t? FROM t",
                "Line 1, column 11: SQL does not use the character ? here\n"
                        + "SELECT\ta,\t? FROM t\n"
                        + "      \t  \t^");
        fails(
                "SELECT '🚆', ? FROM t",
                "Line 1, column 13: SQL does not use the character ? here\n"
                        + "SELECT '🚆', ? FROM t\n"
                        + "             ^");
        // Each vowel sign and the dot are drawn on the letter before them.
        fails(
                "SELECT 'e\u0301', ? FROM t",
                "Line 1, column 14: SQL does not use the character ? here\n"
                        + "SELECT 'e\u0301', ? FROM t\n"
                        + "            ^");
        for (String newLine : List.of("\n", "\r\n", "\r")) {
            fails(
                    "SELECT a" + newLine + newLine + "FROM t WHERE ?" + newLine + "LIMIT 1",
                    "Line 3, column 14: SQL does not use the character ? here\n"
                            + "FROM t WHERE ?\n"
                            + "             ^");
        }
        String longLine = "SELECT " + "a, ".repeat(1_000) + "? " + "b".repeat(1_000);
        var error = assertThrows(SqlException.class, () -> Parser.parse(longLine));
        String[] lines = error.getMessage().split("\n");
        assertTrue(lines[1].length() < 100, "a very long line is cut");
        assertEquals('?', lines[1].charAt(lines[2].indexOf('^')));
    }

    // Anything at all

    /** Either a tree or a clean error, whatever the text. */
    private static boolean survives(String text) {
        try {
            Statement tree = Parser.parse(text);
            String again = SqlWriter.write(tree);
            assertEquals(withoutPlaces(tree), withoutPlaces(Parser.parse(again)), text);
            return true;
        } catch (SqlException e) {
            assertTrue(e.span().start() >= 0 && e.span().start() <= e.span().end(), text);
            assertTrue(e.span().end() <= text.length(), text);
            assertTrue(e.getMessage().length() < 700, "a long message: " + e.getMessage());
            assertTrue(e.getMessage().endsWith("^"));
            assertTrue(UTF_8.newEncoder().canEncode(e.getMessage()), "half an emoji: " + text);
            return false;
        }
    }

    @Test
    void randomGarbageGivesACleanError() {
        var random = new Random(SEED + 2);
        String letters = "abzAZ_09 .,;()'\"+-*/%<>=!\n\t\r\\`?#\0é🚆ச்‘\ud83d\u00a0";
        for (int i = 0; i < 200_000; i++) {
            var text = new StringBuilder(i % 2 == 0 ? "" : "SELECT * FROM t WHERE a ");
            for (int n = random.nextInt(30); n > 0; n--) {
                text.append(
                        random.nextInt(20) == 0
                                ? (char) random.nextInt(0x10000)
                                : letters.charAt(random.nextInt(letters.length())));
            }
            survives(text.toString());
        }
    }

    @Test
    void randomWordsGiveATreeOrACleanError() {
        var random = new Random(SEED + 3);
        var words = new ArrayList<>(Tokenizer.KEYWORDS.stream().sorted().toList());
        words.addAll(List.of("a", "t", "1", "-2.5", "'x'", "(", ")", "(", ")", ",", ";", "INT"));
        words.addAll(List.of("+", "-", "*", "/", "%", "=", "<>", "<", "<=", ">", ">=", "."));
        String[] starts = {
            "",
            "SELECT",
            "SELECT a FROM t WHERE",
            "INSERT INTO t VALUES (",
            "CREATE",
            "UPDATE t SET a =",
            "DELETE FROM t"
        };
        int trees = 0;
        for (int i = 0; i < 300_000; i++) {
            var text = new StringBuilder(starts[i % starts.length]);
            for (int n = random.nextInt(12); n > 0; n--) {
                text.append(" ").append(words.get(random.nextInt(words.size())));
            }
            if (survives(text.toString())) trees++;
        }
        assertTrue(trees > 1_000, "hardly any text was right: " + trees);
    }

    /** Close to right is where a parser is most easily surprised. */
    @Test
    @Tag("slow") // So that breakParser can try the quick tests first.
    void damagedStatementsGiveATreeOrACleanError() {
        var random = new Random(SEED + 4);
        var sql = new RandomSql(random);
        for (int i = 0; i < 50_000; i++) {
            Statement tree = sql.statement();
            var text = new StringBuilder(i % 2 == 0 ? SqlWriter.write(tree) : sql.messy(tree));
            for (int n = random.nextInt(1, 4); n > 0 && text.length() > 0; n--) {
                int at = random.nextInt(text.length());
                switch (random.nextInt(4)) {
                    case 0 -> text.deleteCharAt(at);
                    case 1 -> text.insert(at, text.charAt(random.nextInt(text.length())));
                    case 2 -> text.setLength(at);
                    default -> text.delete(at, Math.min(at + 10, text.length()));
                }
            }
            survives(text.toString());
        }
    }

    /** Half an emoji can come from a program that cuts a text in the wrong place. */
    @Test
    void halfAnEmojiIsNeverSentBack() {
        for (String sql :
                List.of(
                        "SELECT \ud83d",
                        "\ud83d",
                        "SELECT '\ud83d' x y",
                        "SELECT a \"\ud83d\" b")) {
            assertFalse(survives(sql));
        }
    }

    /**
     * Some characters are commands to a terminal, and U+202E turns the text after it around. The
     * whole message is checked, the words as well as the line below them.
     */
    @Test
    void anErrorCannotControlTheTerminal() {
        for (int evil : new int[] {0x1b, 0x9b, 0x07, 0x7f, 0x202e, 0x2066, 0x2028}) {
            String c = Character.toString(evil);
            for (String sql :
                    List.of(
                            "SELECT " + c + "[2J",
                            c,
                            "SELECT 'a" + c + "[2J' x y",
                            "SELECT a \"" + c + "[2J\" b",
                            "SELECT 'a" + c)) {
                String shown =
                        assertThrows(SqlException.class, () -> Parser.parse(sql)).getMessage();
                assertFalse(shown.contains(c), Integer.toHexString(evil) + " in " + shown);
            }
        }
    }

    // Very deep and very long

    @ParameterizedTest
    @ValueSource(strings = {"(", "NOT ", "- ", "a IN (", "NOT (", "-(", "MAX("})
    void deepNestingIsRefusedAndNotACrash(String part) {
        String start = "SELECT * FROM t WHERE ";
        for (int depth : new int[] {201, 10_000, 1_000_000}) {
            String text = start + part.repeat(depth) + "a";
            var error = assertThrows(SqlException.class, () -> Parser.parse(text));
            assertTrue(error.problem().startsWith("this is nested too deeply"), error::problem);
        }
        int each = part.equals("NOT (") || part.equals("-(") ? 2 : 1;
        int most = Parser.MAX_NESTING / each;
        String close = ")".repeat(part.contains("(") ? most : 0);
        assertTrue(survives(start + part.repeat(most) + "a" + close));
    }

    @Test
    void longChainsAreRefusedAndNotACrash() {
        for (String operator : List.of(" + ", " AND ", " OR ", " * ")) {
            String most = "a" + (operator + "a").repeat(Parser.MAX_HEIGHT - 1);
            assertTrue(survives("SELECT * FROM t WHERE " + most));
            Outline.of(condition(most));
            for (int more : new int[] {1, 300_000}) {
                String text = most + (operator + "a").repeat(more);
                var error = assertThrows(SqlException.class, () -> condition(text));
                assertTrue(error.problem().startsWith("this expression is too long"));
            }
        }
        // Each bracket holds a long chain, so neither limit alone would notice.
        String text = "a";
        for (int i = 0; i < 100; i++) text = "(" + text + " + a".repeat(500) + ")";
        String nested = text;
        assertThrows(SqlException.class, () -> condition(nested));
    }

    /** Half of Java's usual stack must be enough for the worst trees that the limits allow. */
    @Test
    void theLimitsLeaveStackToSpare() throws InterruptedException {
        int nesting = Parser.MAX_NESTING;
        for (String condition :
                List.of(
                        "(".repeat(nesting) + "a" + ")".repeat(nesting),
                        "a IN (".repeat(nesting) + "a" + ")".repeat(nesting),
                        "MAX(".repeat(nesting) + "a" + ")".repeat(nesting),
                        "NOT ".repeat(nesting)
                                + "a"
                                + " OR a".repeat(Parser.MAX_HEIGHT - 1 - nesting),
                        "a" + " + a".repeat(Parser.MAX_HEIGHT - 1))) {
            var done = new boolean[1];
            Runnable work =
                    () -> {
                        Statement tree = Parser.parse("SELECT * FROM t WHERE " + condition);
                        SqlWriter.write(tree);
                        Outline.of(tree);
                        done[0] = true;
                    };
            var thread = new Thread(null, work, "small stack", 512 * 1024);
            thread.start();
            thread.join();
            assertTrue(done[0], "stack overflow for " + condition.substring(0, 20));
        }
    }

    /** Closing something has to take it off the count again. */
    @Test
    void manyShallowPartsAreNotDeep() {
        for (String part : List.of("(a)", "NOT a", "a = - b", "a IN (1)")) {
            String many = part + (" OR " + part).repeat(Parser.MAX_HEIGHT - 10);
            assertTrue(survives("SELECT * FROM t WHERE " + many), part);
        }
    }

    /** Length alone is no reason to refuse: only depth needs stack. */
    @Test
    void longStatementsAreFine() {
        String many = "SELECT * FROM t WHERE a IN (1" + ", 1".repeat(200_000) + ")";
        assertDoesNotThrow(() -> Parser.parse(many));
        String rows = "INSERT INTO t VALUES (1, 'a')" + ", (1, 'a')".repeat(100_000);
        assertEquals(100_001, ((Statement.Insert) Parser.parse(rows)).rows().size());
        String longText = "SELECT * FROM t WHERE a = '" + "x".repeat(5_000_000);
        assertThrows(SqlException.class, () -> Parser.parse(longText));
        assertDoesNotThrow(() -> Parser.parse(longText + "'"));
        String number = "SELECT * FROM t WHERE a = " + "9".repeat(100_000);
        assertFalse(survives(number));
        assertFalse(survives(number + ".5"));
        assertFalse(survives("SELECT * FROM t x " + "x".repeat(5_000_000)));
    }
}
