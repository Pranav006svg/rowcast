package rowcast.experiment.sql;

import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import rowcast.sql.Outline;
import rowcast.sql.Parser;
import rowcast.sql.SqlException;
import rowcast.sql.SqlWriter;
import rowcast.sql.Statement;
import rowcast.sql.Token;
import rowcast.sql.Tokenizer;
import rowcast.trace.Trace;
import rowcast.trace.TraceEvent;

/** Follows one statement from text to tokens to a tree. */
public final class ParseExample {
    private static final String EXAMPLE =
            "SELECT name FROM students WHERE age > 18 OR city = 'Chennai' AND active = true";

    private final PrintStream out = new PrintStream(System.out, true, StandardCharsets.UTF_8);

    private ParseExample() {}

    public static void main(String[] args) {
        new ParseExample().run(args.length == 0 ? EXAMPLE : String.join(" ", args));
    }

    private void run(String sql) {
        try {
            out.println("TEXT\n" + sql + "\n\nTOKENS");
            for (Token token : Tokenizer.tokens(sql)) {
                int start = token.span().start();
                out.printf(
                        "%4d to %-4d %-8s %s%n",
                        start, token.span().end(), token.kind(), token.value());
            }
            out.println("\nPARTS OF THE TREE, in the order they are finished");
            Statement tree = Parser.parse(sql, Trace.to(event -> show(event, sql)));
            out.println("\nTREE");
            draw(Outline.of(tree), "", "");
            out.println("\nWRITTEN BACK\n" + SqlWriter.write(tree));
        } catch (SqlException e) {
            out.println("\n" + e.getMessage());
        }
    }

    private void show(TraceEvent event, String sql) {
        if (!(event instanceof TraceEvent.SqlNode(String label, int start, int end))) return;
        out.printf("%-16s from  %s%n", label, sql.substring(start, end));
    }

    private void draw(Outline node, String first, String rest) {
        out.println(first + node.label());
        List<Outline> children = node.children();
        for (int i = 0; i < children.size(); i++) {
            boolean last = i == children.size() - 1;
            draw(children.get(i), rest + (last ? "└─ " : "├─ "), rest + (last ? "   " : "│  "));
        }
    }
}
