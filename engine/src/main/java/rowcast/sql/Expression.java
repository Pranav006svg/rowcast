package rowcast.sql;

import java.util.ArrayList;
import java.util.List;
import rowcast.row.Value;

/** Something that has a value for each row: a column, a number, a sum or a condition. */
public sealed interface Expression extends SyntaxNode.SelectItem {
    /** A value that is written out. -5 is one of these, and -age is not. */
    record Literal(Value value, Span span) implements Expression {}

    /** Table is null if only the column was written. */
    record Column(Name table, String name, Span span) implements Expression {}

    record Negate(Expression operand, Span span) implements Expression {}

    record Not(Expression operand, Span span) implements Expression {}

    record Binary(Operator operator, Expression left, Expression right, Span span)
            implements Expression {}

    record IsNull(Expression operand, boolean negated, Span span) implements Expression {}

    record In(Expression operand, List<Expression> choices, boolean negated, Span span)
            implements Expression {}

    /** Low and high belong to the range. */
    record Between(Expression operand, Expression low, Expression high, boolean negated, Span span)
            implements Expression {}

    /** A function over all rows of a group. The argument is null for the star in COUNT(*). */
    record Call(Function function, Expression argument, Span span) implements Expression {}

    enum Function {
        COUNT,
        SUM,
        AVG,
        MIN,
        MAX
    }

    enum Operator {
        OR("OR"),
        AND("AND"),
        EQUAL("="),
        NOT_EQUAL("<>"),
        LESS("<"),
        LESS_OR_EQUAL("<="),
        GREATER(">"),
        GREATER_OR_EQUAL(">="),
        ADD("+"),
        SUBTRACT("-"),
        MULTIPLY("*"),
        DIVIDE("/"),
        REMAINDER("%");

        public final String symbol;

        Operator(String symbol) {
            this.symbol = symbol;
        }
    }

    /** The expressions directly below this one, from left to right. */
    default List<Expression> children() {
        return switch (this) {
            case Literal literal -> List.of();
            case Column column -> List.of();
            case Negate negate -> List.of(negate.operand);
            case Not not -> List.of(not.operand);
            case Binary binary -> List.of(binary.left, binary.right);
            case IsNull isNull -> List.of(isNull.operand);
            case In in -> {
                var all = new ArrayList<Expression>();
                all.add(in.operand);
                all.addAll(in.choices);
                yield all;
            }
            case Between between -> List.of(between.operand, between.low, between.high);
            case Call call -> call.argument == null ? List.of() : List.of(call.argument);
        };
    }
}
