package rowcast.experiment;

import java.util.ArrayList;
import java.util.List;
import rowcast.sql.Outline;
import rowcast.sql.Parser;
import rowcast.sql.SqlException;
import rowcast.sql.SqlWriter;
import rowcast.sql.Tokenizer;
import rowcast.trace.Trace;

/** Runs the real SQL parser on both platforms: same trees, same places, same error messages. */
final class SqlCheck {
    private static final String SELECT = "SELECT * FROM t WHERE ";
    private static final String[] WORDS = {
        "SELECT",
        "FROM",
        "WHERE",
        "t",
        "a",
        "*",
        "a",
        "=",
        "AND",
        "OR",
        "NOT",
        "(",
        ")",
        "1",
        "-2.50",
        "'é சென்னை 🚆'",
        "\"my name\"",
        "IS",
        "NULL",
        "IN",
        "BETWEEN",
        ",",
        "+",
        "-",
        "/",
        "<=",
        "<>",
        "ORDER",
        "BY",
        "DESC",
        "LIMIT",
        "5",
        "JOIN",
        "LEFT",
        "ON",
        "AS",
        ".",
        "GROUP",
        "HAVING",
        "COUNT",
        "max",
        "INSERT",
        "INTO",
        "VALUES",
        "FORM",
        "'",
        "?",
        "\n",
        ";"
    };

    private SqlCheck() {}

    static List<String> results() {
        var out = new ArrayList<String>();
        for (String sql :
                List.of(
                        "SELECT name FROM students WHERE age > 18 OR city = 'Chennai' AND active = true",
                        "insert into t (\"my name\", பெயர்) values (-9223372036854775808, 'it''s 🚆'),"
                                + " (1.50, null);",
                        "CREATE TABLE t (id INT, price DECIMAL, day DATE)",
                        "CREATE INDEX i ON t (id)",
                        "SELECT *, -a FROM t WHERE NOT (a IN (1, 2) OR b NOT BETWEEN 1 AND 2 + 3)"
                                + " ORDER BY a DESC, b LIMIT 10")) {
            out.add("sql " + SqlWriter.write(Parser.parse(sql)));
            out.add("sql tree " + Outline.of(Parser.parse(sql)));
        }
        out.add("sql tokens " + Tokenizer.tokens("SELECT 'é 🚆' FROM t -- end"));
        var events = new ArrayList<String>();
        Parser.parse(SELECT + "a OR b AND c", Trace.to(event -> events.add(event.toString())));
        out.add("sql events " + events);
        for (String sql :
                List.of(
                        "SELECT name FORM students",
                        SELECT + "(a = 1",
                        SELECT + "city = 'Chennai",
                        "SELECT\t'é🚆e\u0301',\t? FROM t",
                        SELECT,
                        SELECT + "a = 9223372036854775808",
                        SELECT + "\ud83d")) {
            out.add("sql error " + answer(sql).replace("\n", " | "));
        }
        out.add("sql deepest " + answer(SELECT + "(".repeat(200) + "a" + ")".repeat(200)).length());
        out.add("sql longest " + answer(SELECT + "a" + " + a".repeat(399)).length());
        for (String part : List.of("(", "NOT ", "a IN (", "- ")) {
            String tooDeep = answer(SELECT + part.repeat(300_000));
            out.add("sql too deep " + tooDeep.replace("\n", " | "));
        }
        out.add("sql too long " + answer(SELECT + "a" + " + a".repeat(300_000)).length());
        out.add("sql random " + random());
        return out;
    }

    /** The statement written again, or the error message. */
    private static String answer(String sql) {
        try {
            var tree = Parser.parse(sql);
            Outline.of(tree);
            return SqlWriter.write(tree);
        } catch (SqlException e) {
            return e.getMessage();
        }
    }

    private static String random() {
        int seed = 20261228;
        int hash = 17;
        int right = 0;
        for (int i = 0; i < 20_000; i++) {
            var sql = new StringBuilder(i % 2 == 0 ? SELECT : "");
            seed = Work.next(seed);
            for (int n = (seed >>> 8) % 9; n > 0; n--) {
                seed = Work.next(seed);
                sql.append(WORDS[(seed >>> 8) % WORDS.length]).append(' ');
            }
            String answer = answer(sql.toString());
            if (!answer.startsWith("Line")) right++;
            hash = 31 * hash + answer.hashCode();
        }
        return right + " of 20000 are right, all answers " + hash;
    }
}
