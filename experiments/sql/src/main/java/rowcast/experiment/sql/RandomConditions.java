package rowcast.experiment.sql;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.stream.Collectors;
import rowcast.sql.Expression;
import rowcast.sql.Expression.Operator;
import rowcast.sql.Parser;
import rowcast.sql.SqlException;
import rowcast.sql.SqlWriter;
import rowcast.sql.Statement;

/**
 * Writes random conditions without brackets, and next to each the same one with brackets where
 * Rowcast's parser puts them. SQLite then runs both. A third column groups AND and OR the wrong way
 * round, to see that SQLite's answers can tell the difference.
 */
public final class RandomConditions {
    private static final long SEED = 20261228;
    private static final int WANTED = 20_000;

    private RandomConditions() {}

    public static void main(String[] args) throws IOException {
        var random = new Random(SEED);
        List<String> lines = new ArrayList<>();
        while (lines.size() < WANTED) {
            String text = condition(random);
            try {
                String right = withBrackets(parse(text));
                String wrong = swapAndOr(withBrackets(parse(swapAndOr(text))));
                lines.add(text + "\t" + right + "\t" + wrong);
            } catch (SqlException e) {
                // Such as 1 < 2 < 3, which Rowcast refuses.
            }
        }
        Files.write(Path.of(args[0]), lines);
    }

    private static Expression parse(String condition) {
        var select = (Statement.Select) Parser.parse("SELECT * FROM t WHERE " + condition);
        return select.where().condition();
    }

    private static String condition(Random random) {
        var text = new StringBuilder();
        int operands = random.nextInt(2, 7);
        for (int i = 0; i < operands; i++) {
            if (i > 0) {
                String[] operators = {
                    "AND", "OR", "AND", "OR", "=", "<>", "<", "<=", ">", ">=", "+", "-", "*", "/",
                    "%"
                };
                text.append(" ").append(pick(random, operators)).append(" ");
            }
            if (random.nextInt(5) == 0) text.append("NOT ");
            if (random.nextInt(6) == 0) text.append("- ");
            text.append(value(random));
            switch (random.nextInt(12)) {
                case 0 -> text.append(" IS NULL");
                case 1 -> text.append(" IS NOT NULL");
                case 2 -> text.append(" IN (" + value(random) + ", " + value(random) + ")");
                case 3 -> text.append(" NOT IN (" + value(random) + ")");
                case 4 -> text.append(" BETWEEN " + value(random) + " AND " + value(random));
                case 5 -> text.append(" NOT BETWEEN " + value(random) + " AND " + value(random));
                default -> {}
            }
        }
        return text.toString();
    }

    private static String value(Random random) {
        return pick(random, "0", "1", "2", "3", "7", "NULL", "TRUE", "FALSE");
    }

    private static String pick(Random random, String... choices) {
        return choices[random.nextInt(choices.length)];
    }

    /** Leaves the AND of a BETWEEN alone, which only its own two sides can follow. */
    private static String swapAndOr(String text) {
        return text.replaceAll("(BETWEEN \\S+) AND", "$1 TO")
                .replace(" AND ", " @ ")
                .replace(" OR ", " AND ")
                .replace(" @ ", " OR ")
                .replace(" TO ", " AND ");
    }

    private static String withBrackets(Expression expression) {
        String inside =
                switch (expression) {
                    case Expression.Literal literal -> SqlWriter.write(literal);
                    case Expression.Column column -> column.name();
                    case Expression.Negate negate -> "- " + withBrackets(negate.operand());
                    case Expression.Not not -> "NOT " + withBrackets(not.operand());
                    case Expression.Binary(Operator operator, var left, var right, var span) ->
                            withBrackets(left) + " " + operator.symbol + " " + withBrackets(right);
                    case Expression.IsNull isNull ->
                            withBrackets(isNull.operand())
                                    + (isNull.negated() ? " IS NOT NULL" : " IS NULL");
                    case Expression.In in ->
                            withBrackets(in.operand())
                                    + (in.negated() ? " NOT IN " : " IN ")
                                    + in.choices().stream()
                                            .map(RandomConditions::withBrackets)
                                            .collect(Collectors.joining(", ", "(", ")"));
                    // Without brackets around the first side, so that swapAndOr can find it.
                    case Expression.Call call -> // These conditions are for single rows.
                            throw new IllegalArgumentException(SqlWriter.write(call));
                    case Expression.Between between ->
                            withBrackets(between.operand())
                                    + (between.negated() ? " NOT BETWEEN " : " BETWEEN ")
                                    + (SqlWriter.write(between.low()) + " AND ")
                                    + withBrackets(between.high());
                };
        return expression.children().isEmpty() ? inside : "(" + inside + ")";
    }
}
