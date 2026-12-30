package rowcast.query;

import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;
import rowcast.catalog.Column;
import rowcast.row.Value;
import rowcast.sql.Expression;
import rowcast.sql.Expression.Function;
import rowcast.sql.Expression.Operator;
import rowcast.sql.SqlException;
import rowcast.sql.SqlWriter;
import rowcast.sql.SyntaxNode;
import rowcast.sql.SyntaxNode.ColumnType;

/**
 * Checks the expressions of a statement before anything runs: that their columns exist and that
 * their types fit. Turns each into a {@link Formula}.
 *
 * <p>What has no column in it is worked out here, once: 2 + 3 becomes 5. So a mistake in it is
 * found even if the table is empty, and no matter how the rows are searched later.
 */
final class Binder {
    private final String sql;
    private final Scope scope;
    private final String clause;
    private final Aliases aliases;
    private final Grouping grouping;

    /** Clause is the part of the statement, such as WHERE. Aliases are only for error messages. */
    Binder(String sql, Scope scope, String clause, Aliases aliases) {
        this(sql, scope, clause, aliases, null);
    }

    /** With a grouping, the formulas are for the rows that come out of a {@link Group}. */
    Binder(String sql, Scope scope, String clause, Aliases aliases, Grouping grouping) {
        this.sql = sql;
        this.scope = scope;
        this.clause = clause;
        this.aliases = aliases;
        this.grouping = grouping;
    }

    /** For the VALUES of an INSERT, where no row exists yet. */
    static Binder forNewRow(String sql) {
        return new Binder(sql, null, "VALUES", Aliases.NONE);
    }

    /** For WHERE and ON. The answer for a row must be true, false or unknown. */
    Formula condition(Expression expression) {
        return truth(expression, clause + " needs");
    }

    Formula bind(Expression expression) {
        if (grouping != null) {
            Formula known = grouping.find(expression);
            if (known != null) return known;
        }
        Formula formula =
                switch (expression) {
                    case Expression.Literal(Value value, var span) ->
                            new Formula.Constant(value, typeOf(value));
                    case Expression.Column column -> field(column);
                    case Expression.Negate negate -> negate(negate);
                    case Expression.Not not -> new Formula.Not(truth(not.operand(), "NOT needs"));
                    case Expression.IsNull isNull ->
                            new Formula.IsNull(bind(isNull.operand()), isNull.negated());
                    case Expression.In in -> in(in);
                    case Expression.Between between -> between(between);
                    case Expression.Binary binary -> binary(binary);
                    case Expression.Call call -> throw error(call, noFunctionHere(call));
                };
        for (Formula child : formula.children()) {
            if (!(child instanceof Formula.Constant)) return formula;
        }
        if (formula instanceof Formula.Field || formula instanceof Formula.Constant) return formula;
        return new Formula.Constant(formula.of(List.of()), formula.type());
    }

    /** The type of a written value. Null for NULL, which fits everywhere. */
    private static ColumnType typeOf(Value value) {
        return switch (value) {
            case Value.Null none -> null;
            case Value.Int whole -> ColumnType.INTEGER;
            case Value.Decimal decimal -> ColumnType.DECIMAL;
            case Value.Text text -> ColumnType.TEXT;
            case Value.Bool truth -> ColumnType.BOOLEAN;
            case Value.Date day -> ColumnType.DATE;
        };
    }

    // Names

    private Formula field(Expression.Column column) {
        if (scope == null) {
            String text = "'" + column.name().replace("'", "''") + "'";
            throw error(
                    column,
                    "VALUES cannot use a column, because the new row does not exist yet. To write a"
                            + " text, use single quotes: "
                            + text);
        }
        Expression meant = aliases.value(column);
        if (meant != null && scope.lacks(column.name())) {
            throw error(
                    column,
                    clause
                            + " cannot use the name "
                            + column.name()
                            + ", because what stands after SELECT is worked out later. Write "
                            + describe(meant)
                            + " here too");
        }
        int place = scope.place(column);
        if (grouping != null) throw notGrouped(column, column.name());
        return new Formula.Field(place, scope.column(place).type());
    }

    /** a, b or c. */
    static String either(List<String> names) {
        if (names.size() == 1) return names.getFirst();
        List<String> first = names.subList(0, names.size() - 1);
        return String.join(", ", first) + " or " + names.getLast();
    }

    /** A list for a message, cut off if it is long. */
    static String someOf(List<String> names) {
        String some = names.stream().limit(12).collect(Collectors.joining(", "));
        return names.size() > 12 ? some + " and " + (names.size() - 12) + " more" : some;
    }

    // Groups

    /** Checks a function over the rows of a group. Only for rows that are not grouped yet. */
    Aggregate aggregate(Expression.Call call) {
        String text = SqlWriter.write(call);
        Place place = Place.of(sql, call);
        if (call.argument() == null) return new Aggregate(call.function(), null, place, text);
        boolean needsNumbers = call.function() == Function.SUM || call.function() == Function.AVG;
        var inside =
                new Binder(sql, scope, call.function().name(), aliases); // Named in its errors.
        Formula argument =
                needsNumbers
                        ? inside.number(call.argument(), call.function().name())
                        : inside.bind(call.argument());
        return new Aggregate(call.function(), argument, place, text);
    }

    private String noFunctionHere(Expression.Call call) {
        String text = describe(call);
        for (Function function : Function.values()) {
            if (clause.equals(function.name())) {
                return text
                        + " cannot stand inside of "
                        + clause
                        + ", which needs a value of each row";
            }
        }
        String advice =
                switch (clause) {
                    case "WHERE" -> ". WHERE picks rows before they are grouped. Use HAVING";
                    case "GROUP BY" -> ", because the groups must exist first";
                    default -> "";
                };
        return clause + " cannot use " + text + advice;
    }

    SqlException notGrouped(SyntaxNode node, String column) {
        return error(
                node,
                "the rows of a group can have different values in "
                        + column
                        + ", so it is not clear which one to use. Add it to GROUP BY, or use a"
                        + " function such as MAX("
                        + SqlWriter.name(column)
                        + ")");
    }

    // Types

    private Formula truth(Expression expression, String who) {
        Formula formula = bind(expression);
        ColumnType type = formula.type();
        if (type == null || type == ColumnType.BOOLEAN) return formula;
        String advice = "";
        boolean hasTwoSides = who.startsWith("AND") || who.startsWith("OR");
        if (expression instanceof Expression.Literal && hasTwoSides) {
            advice = ". Each side needs its own comparison: a = 1 OR a = 2, or a IN (1, 2)";
        }
        throw error(
                expression,
                who
                        + " something that is true or false, but "
                        + describe(expression, type)
                        + advice);
    }

    private Formula number(Expression expression, String symbol) {
        Formula formula = bind(expression);
        if (formula.type() == null || isNumber(formula.type())) return formula;
        throw error(
                expression, symbol + " needs numbers, but " + describe(expression, formula.type()));
    }

    private static boolean isNumber(ColumnType type) {
        return type == ColumnType.INTEGER || type == ColumnType.DECIMAL;
    }

    private Formula negate(Expression.Negate negate) {
        Formula number = number(negate.operand(), "-");
        return new Formula.Negate(number, number.type(), Place.of(sql, negate));
    }

    private Formula binary(Expression.Binary binary) {
        Operator operator = binary.operator();
        return switch (operator) {
            case AND, OR -> {
                Formula left = truth(binary.left(), operator + " needs");
                Formula right = truth(binary.right(), operator + " needs");
                yield operator == Operator.AND
                        ? new Formula.And(left, right)
                        : new Formula.Or(left, right);
            }
            case ADD, SUBTRACT, MULTIPLY, DIVIDE, REMAINDER -> {
                Formula left = number(binary.left(), operator.symbol);
                Formula right = number(binary.right(), operator.symbol);
                ColumnType type = left.type() == null ? right.type() : left.type();
                if (right.type() == ColumnType.DECIMAL) type = ColumnType.DECIMAL;
                yield new Formula.Arithmetic(operator, left, right, type, Place.of(sql, binary));
            }
            default -> {
                List<Formula> sides = comparable(List.of(binary.left(), binary.right()));
                yield new Formula.Compare(operator, sides.get(0), sides.get(1));
            }
        };
    }

    private Formula in(Expression.In in) {
        List<Formula> all = comparable(in.children());
        return new Formula.In(all.getFirst(), all.subList(1, all.size()), in.negated());
    }

    private Formula between(Expression.Between between) {
        List<Formula> all = comparable(between.children());
        return new Formula.Between(all.get(0), all.get(1), all.get(2), between.negated());
    }

    /**
     * Binds expressions of which the first is compared with each of the others. If one of them is a
     * date, written texts are read as dates, on whichever side they stand.
     */
    private List<Formula> comparable(List<Expression> expressions) {
        var all = new ArrayList<Formula>();
        boolean dates = false;
        for (Expression expression : expressions) {
            Formula formula = bind(expression);
            all.add(formula);
            dates |= formula.type() == ColumnType.DATE;
        }
        for (int i = 0; dates && i < all.size(); i++) {
            all.set(i, asDate(all.get(i), expressions.get(i)));
        }
        for (int i = 1; i < all.size(); i++) {
            checkComparable(expressions.getFirst(), all.getFirst(), expressions.get(i), all.get(i));
        }
        return all;
    }

    /** Only a written text can become a date. A text column stays what it is. */
    private Formula asDate(Formula formula, Expression written) {
        if (!(formula instanceof Formula.Constant(Value.Text(String text), var type))) {
            return formula;
        }
        Value.Date date = Values.date(text);
        if (date == null) {
            throw error(
                    written,
                    describe(written) + " is not a date. A date is written like '2026-12-29'");
        }
        return new Formula.Constant(date, ColumnType.DATE);
    }

    private void checkComparable(Expression a, Formula left, Expression b, Formula right) {
        ColumnType x = left.type();
        ColumnType y = right.type();
        if (x == null || y == null || x == y || (isNumber(x) && isNumber(y))) return;
        boolean leftIsWritten = a instanceof Expression.Literal;
        Expression wrong = leftIsWritten ? a : b;
        String problem =
                "cannot compare " + describe(a) + " (" + x + ") with " + describe(b) + " (" + y;
        throw error(wrong, problem + ")" + advice(wrong, leftIsWritten ? y : x));
    }

    /** Makes a value fit the column it will be stored in, or fails. */
    Formula valueFor(Column column, Expression written) {
        Formula formula = bind(written);
        ColumnType type = formula.type();
        if (type == null || type == column.type()) return formula;
        if (column.type() == ColumnType.DECIMAL && type == ColumnType.INTEGER) {
            var decimal = new Formula.ToDecimal(formula);
            return formula instanceof Formula.Constant
                    ? new Formula.Constant(decimal.of(List.of()), ColumnType.DECIMAL)
                    : decimal;
        }
        if (column.type() == ColumnType.DATE && type == ColumnType.TEXT) {
            Formula date = asDate(formula, written);
            if (date.type() == ColumnType.DATE) return date;
        }
        throw error(
                written,
                "column "
                        + column.name()
                        + " holds "
                        + column.type()
                        + ", but "
                        + describe(written, type)
                        + advice(written, column.type()));
    }

    /** How to write the value in the other type, if it is easy to say. */
    private static String advice(Expression written, ColumnType wanted) {
        if (!(written instanceof Expression.Literal literal)) return "";
        return switch (literal.value()) {
            case Value.Text(String text) when isNumber(wanted) && looksLikeNumber(text) ->
                    ". Leave out the quotes: " + text;
            case Value.Text(String text) when wanted == ColumnType.BOOLEAN ->
                    ". Write TRUE or FALSE, without quotes";
            case Value.Int number when wanted == ColumnType.BOOLEAN -> ". Write TRUE or FALSE";
            case Value.Int number when wanted == ColumnType.TEXT ->
                    ". A text needs quotes: '" + number.value() + "'";
            default -> "";
        };
    }

    private static boolean looksLikeNumber(String text) {
        return text.matches("-?[0-9]+(\\.[0-9]+)?");
    }

    // Errors

    private static String describe(Expression expression) {
        String text = SqlWriter.write(expression);
        if (text.length() <= 40) return text;
        int end = Character.isLowSurrogate(text.charAt(40)) ? 39 : 40;
        return text.substring(0, end) + "...";
    }

    private static String describe(Expression expression, ColumnType type) {
        return describe(expression) + " is " + type;
    }

    private SqlException error(SyntaxNode node, String problem) {
        return new SqlException(sql, node.span(), problem);
    }
}
