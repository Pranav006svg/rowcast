package rowcast.query;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import rowcast.sql.Expression;
import rowcast.sql.SqlException;
import rowcast.sql.SyntaxNode;
import rowcast.sql.Tokenizer;

/**
 * The names that SELECT gives to its columns with AS. What comes after SELECT may use them, and
 * then the name is replaced by the expression it stands for before anything else is checked.
 */
final class Aliases {
    static final Aliases NONE = new Aliases("", List.of());

    private final String sql;
    private final Map<String, List<Expression>> values = new HashMap<>();

    Aliases(String sql, List<SyntaxNode.SelectItem> items) {
        this.sql = sql;
        for (SyntaxNode.SelectItem item : items) {
            if (!(item instanceof SyntaxNode.Named named)) continue;
            values.computeIfAbsent(
                            Tokenizer.capitals(named.name().text()), name -> new ArrayList<>())
                    .add(named.value());
        }
    }

    /** What this name stands for, or null if it is not one of these names. */
    Expression value(Expression.Column column) {
        if (column.table() != null) return null;
        List<Expression> found = values.get(Tokenizer.capitals(column.name()));
        if (found == null) return null;
        if (found.size() == 1) return found.getFirst();
        throw new SqlException(
                sql,
                column.span(),
                "several columns of the result are called "
                        + column.name()
                        + ", so it is not clear");
    }

    /** The expression with all these names replaced. A column of a table with that name wins. */
    Expression replaceIn(Expression expression, Scope scope) {
        if (values.isEmpty()) return expression;
        return switch (expression) {
            case Expression.Literal literal -> literal;
            case Expression.Column column -> {
                Expression value = scope.lacks(column.name()) ? value(column) : null;
                yield value == null ? column : value;
            }
            case Expression.Negate(var operand, var span) ->
                    new Expression.Negate(replaceIn(operand, scope), span);
            case Expression.Not(var operand, var span) ->
                    new Expression.Not(replaceIn(operand, scope), span);
            case Expression.Binary(var operator, var left, var right, var span) ->
                    new Expression.Binary(
                            operator, replaceIn(left, scope), replaceIn(right, scope), span);
            case Expression.IsNull(var operand, var negated, var span) ->
                    new Expression.IsNull(replaceIn(operand, scope), negated, span);
            case Expression.In(var operand, var choices, var negated, var span) -> {
                var replaced = new ArrayList<Expression>();
                for (Expression choice : choices) replaced.add(replaceIn(choice, scope));
                yield new Expression.In(replaceIn(operand, scope), replaced, negated, span);
            }
            case Expression.Between(var operand, var low, var high, var negated, var span) ->
                    new Expression.Between(
                            replaceIn(operand, scope),
                            replaceIn(low, scope),
                            replaceIn(high, scope),
                            negated,
                            span);
            case Expression.Call(var function, var argument, var span) ->
                    new Expression.Call(
                            function, argument == null ? null : replaceIn(argument, scope), span);
        };
    }
}
