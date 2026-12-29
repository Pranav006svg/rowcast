package rowcast.query;

import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;
import rowcast.catalog.Column;
import rowcast.catalog.Table;
import rowcast.row.Value;
import rowcast.sql.Expression;
import rowcast.sql.Expression.Operator;
import rowcast.sql.Span;
import rowcast.sql.Spelling;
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
    private final Table table;

    /** Table is null where no row exists yet, in the VALUES of an INSERT. */
    Binder(String sql, Table table) {
        this.sql = sql;
        this.table = table;
    }

    /** For WHERE. The answer for a row must be true, false or unknown. */
    Formula condition(Expression expression) {
        return truth(expression, "WHERE needs");
    }

    Formula bind(Expression expression) {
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
        if (table == null) {
            String text = "'" + column.name().replace("'", "''") + "'";
            throw error(
                    column,
                    "VALUES cannot use a column, because the new row does not exist yet. To write a"
                            + " text, use single quotes: "
                            + text);
        }
        int place = table.column(column.name());
        if (place >= 0) return new Formula.Field(place, table.columns().get(place).type());
        throw noColumn(sql, column.span(), column.name(), table, true);
    }

    /**
     * MySQL reads "Chennai" as a text, and Rowcast reads it as a name, so that mistake gets its own
     * advice. Where only a name can stand, the advice would be wrong.
     */
    static SqlException noColumn(
            String sql, Span span, String name, Table table, boolean canBeText) {
        var problem = new StringBuilder("there is no column ").append(name);
        problem.append(" in ").append(table.name()).append(".");
        List<String> names = table.columns().stream().map(Column::name).toList();
        String meant = Spelling.closestName(name, names);
        boolean quoted = sql.charAt(span.start()) == '"';
        if (meant != null) problem.append(" Did you mean ").append(meant).append("?");
        if (canBeText && (quoted || meant == null)) {
            String text = "'" + name.replace("'", "''") + "'";
            problem.append(" A text needs single quotes: ").append(text).append(".");
        }
        if (meant == null) problem.append(" The columns are ").append(someOf(names)).append(".");
        return new SqlException(sql, span, problem.toString());
    }

    /** A list for a message, cut off if it is long. */
    static String someOf(List<String> names) {
        String some = names.stream().limit(12).collect(Collectors.joining(", "));
        return names.size() > 12 ? some + " and " + (names.size() - 12) + " more" : some;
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
                Formula left = bind(binary.left());
                Formula right = bind(binary.right());
                left = like(right, left, binary.left());
                right = like(left, right, binary.right());
                checkComparable(binary.left(), left, binary.right(), right);
                yield new Formula.Compare(operator, left, right);
            }
        };
    }

    private Formula in(Expression.In in) {
        Formula value = bind(in.operand());
        var choices = new ArrayList<Formula>();
        for (Expression choice : in.choices()) {
            Formula bound = like(value, bind(choice), choice);
            checkComparable(in.operand(), value, choice, bound);
            choices.add(bound);
        }
        return new Formula.In(value, choices, in.negated());
    }

    private Formula between(Expression.Between between) {
        Formula value = bind(between.operand());
        Formula low = like(value, bind(between.low()), between.low());
        Formula high = like(value, bind(between.high()), between.high());
        checkComparable(between.operand(), value, between.low(), low);
        checkComparable(between.operand(), value, between.high(), high);
        return new Formula.Between(value, low, high, between.negated());
    }

    /** If the other side is a date and this one a written text, reads the text as a date. */
    private Formula like(Formula other, Formula formula, Expression written) {
        return other.type() == ColumnType.DATE ? asDate(formula, written) : formula;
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
