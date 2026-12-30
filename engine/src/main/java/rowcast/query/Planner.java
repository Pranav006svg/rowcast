package rowcast.query;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import rowcast.catalog.Column;
import rowcast.catalog.Index;
import rowcast.catalog.Table;
import rowcast.row.Value;
import rowcast.sql.Expression;
import rowcast.sql.Expression.Operator;
import rowcast.sql.SqlException;
import rowcast.sql.SqlWriter;
import rowcast.sql.Statement;
import rowcast.sql.SyntaxNode;
import rowcast.sql.SyntaxNode.ColumnType;
import rowcast.trace.Trace;

/**
 * Checks a query and stacks up its steps, always in this order:
 *
 * <pre>
 * limit
 * work out the columns
 * sort
 * filter
 * scan or index scan, or joins of several scans
 * </pre>
 */
final class Planner {
    /** A whole query. Asking the top step for rows runs it. */
    record Query(Step top, List<String> names, List<ColumnType> types) {}

    /** The rows a WHERE picks. The source knows the address of the row that top gave last. */
    record Picked(Step top, Source source) {}

    private final String sql;
    private final Scope scope;
    private final boolean useIndexes;
    private final JoinMethod joinMethod;
    private final Plan plan;

    Planner(String sql, Scope scope, boolean useIndexes, JoinMethod joinMethod, Trace trace) {
        this.sql = sql;
        this.scope = scope;
        this.useIndexes = useIndexes;
        this.joinMethod = joinMethod;
        this.plan = new Plan(trace);
    }

    Query select(Statement.Select select) {
        var aliases = new Aliases(sql, select.items());
        var binder = new Binder(sql, scope, "SELECT", aliases);
        var outputs = new ArrayList<Formula>();
        var names = new ArrayList<String>();
        for (SyntaxNode.SelectItem item : select.items()) {
            switch (item) {
                case SyntaxNode.AllColumns all -> {
                    List<Scope.Use> uses =
                            all.table() == null ? scope.uses() : List.of(scope.use(all.table()));
                    for (Scope.Use use : uses) {
                        for (int i = 0; i < use.table().columns().size(); i++) {
                            Column column = use.table().columns().get(i);
                            outputs.add(new Formula.Field(use.first() + i, column.type()));
                            names.add(column.name());
                        }
                    }
                }
                case SyntaxNode.Named(var value, var name, var span) -> {
                    outputs.add(binder.bind(value));
                    names.add(name.text());
                }
                case Expression expression -> {
                    outputs.add(binder.bind(expression));
                    names.add(
                            expression instanceof Expression.Column column
                                    ? scope.column(scope.place(column)).name()
                                    : SqlWriter.write(expression));
                }
            }
        }
        var joins = new Joins(joinMethod, useIndexes);
        for (int i = 0; i < select.joins().size(); i++) {
            SyntaxNode.Join join = select.joins().get(i);
            var on = new Binder(sql, scope.upTo(i + 2), "ON", aliases);
            joins.add(scope.uses().get(i + 1), join.left(), conditions(join.on(), on));
        }
        List<Condition> conditions = conditions(select.where(), aliases);
        List<Sort.Key> keys = sortKeys(select.order(), outputs, names, aliases);

        // Everything is checked. From here on the steps are made, from the bottom up.
        Step top;
        if (select.joins().isEmpty()) {
            top = pick(conditions).top();
        } else {
            top = joins.over(new TableScan(scope.uses().getFirst().table(), plan), plan);
            if (!conditions.isEmpty()) top = new Filter(top, "rows", conditions, plan);
        }
        if (!keys.isEmpty()) top = new Sort(top, keys, plan);
        top = new Projection(top, outputs, names, plan);
        if (select.limit() != null) top = new Limit(top, select.limit().rows(), plan);

        var types = new ArrayList<ColumnType>();
        for (Formula output : outputs) types.add(output.type());
        return new Query(top, names, types);
    }

    private List<Sort.Key> sortKeys(
            List<SyntaxNode.SortKey> order,
            List<Formula> outputs,
            List<String> names,
            Aliases aliases) {
        var binder = new Binder(sql, scope, "ORDER BY", aliases);
        var keys = new ArrayList<Sort.Key>();
        for (SyntaxNode.SortKey key : order) {
            // As in MySQL, ORDER BY 2 means the second column of the result.
            if (key.by() instanceof Expression.Literal(Value.Int(long number), var span)) {
                if (number < 1 || number > outputs.size()) {
                    throw new SqlException(
                            sql,
                            span,
                            "ORDER BY "
                                    + number
                                    + " means a column of the result, which has "
                                    + outputs.size());
                }
                int place = (int) number - 1;
                keys.add(new Sort.Key(outputs.get(place), key.descending(), names.get(place)));
                continue;
            }
            // A name from AS wins if it stands alone: ORDER BY total. Inside of a larger
            // expression,
            // a column of a table wins. That is what SQLite does as well.
            Expression named =
                    key.by() instanceof Expression.Column column ? aliases.value(column) : null;
            Formula by = binder.bind(named != null ? named : aliases.replaceIn(key.by(), scope));
            String text = SqlWriter.write(key.by());
            if (by instanceof Formula.Constant) {
                boolean isText = by.type() == ColumnType.TEXT;
                String advice = isText ? ". To sort by a column, leave out the quotes" : "";
                throw new SqlException(
                        sql,
                        key.by().span(),
                        "ORDER BY needs a column, but "
                                + text
                                + " is the same for every row"
                                + advice);
            }
            keys.add(new Sort.Key(by, key.descending(), text));
        }
        return keys;
    }

    /** The rows of a single table that a WHERE picks. All rows, if it is null. */
    Picked pick(SyntaxNode.Where where) {
        return pick(conditions(where, Aliases.NONE));
    }

    private Picked pick(List<Condition> conditions) {
        var rest = new ArrayList<>(conditions);
        Table table = scope.uses().getFirst().table();
        Source source = useIndexes ? indexScan(table, rest) : null;
        if (source == null) source = new TableScan(table, plan);
        Step top = rest.isEmpty() ? source : new Filter(source, "rows", List.copyOf(rest), plan);
        return new Picked(top, source);
    }

    private List<Condition> conditions(SyntaxNode.Where where, Aliases aliases) {
        if (where == null) return List.of();
        return conditions(where.condition(), new Binder(sql, scope, "WHERE", aliases));
    }

    /** a AND (b AND c) AND d gives four conditions, in the order they were written. */
    private static List<Condition> conditions(Expression whole, Binder binder) {
        binder.condition(whole); // As a whole first, for the errors.
        var conditions = new ArrayList<Condition>();
        var waiting = new ArrayDeque<Expression>();
        waiting.push(whole);
        while (!waiting.isEmpty()) {
            Expression next = waiting.pop();
            if (next instanceof Expression.Binary(var operator, var left, var right, var span)
                    && operator == Operator.AND) {
                waiting.push(right);
                waiting.push(left);
            } else {
                conditions.add(new Condition(binder.condition(next), SqlWriter.write(next)));
            }
        }
        return conditions;
    }

    /**
     * Looks for column = value on a column with an index, and takes that condition off the list. A
     * primary key is best, because it has at most one row. Null if there is none.
     *
     * <p>The index skips rows that a scan would have looked at. If an earlier condition could fail
     * on one of them, the scan would report an error and the index would hide it. Then the index is
     * not used, so that how rows are found never changes the answer.
     */
    private Source indexScan(Table table, List<Condition> conditions) {
        int chosen = -1;
        Index best = null;
        for (int i = 0; i < conditions.size(); i++) {
            Formula formula = conditions.get(i).formula();
            Searched searched = searched(formula);
            Index index = searched == null ? null : table.indexOn(searched.column());
            if (index != null && (best == null || (index.primaryKey() && !best.primaryKey()))) {
                chosen = i;
                best = index;
            }
            if (formula.canFail()) break;
        }
        if (best == null) return null;
        Value value = searched(conditions.remove(chosen).formula()).value();
        return new IndexScan(table, best, value, plan);
    }

    private record Searched(int column, Value value) {}

    /** The column and value, if this is column = value or value = column. If not, null. */
    private static Searched searched(Formula formula) {
        if (!(formula instanceof Formula.Compare(var operator, var left, var right))) return null;
        if (operator != Operator.EQUAL) return null;
        if (left instanceof Formula.Field(int column, var type)
                && right instanceof Formula.Constant(Value value, var valueType)) {
            return new Searched(column, value);
        }
        if (right instanceof Formula.Field(int column, var type)
                && left instanceof Formula.Constant(Value value, var valueType)) {
            return new Searched(column, value);
        }
        return null;
    }

    /** What an UPDATE puts into a column: a formula that gives the column's own type. */
    Formula valueFor(Column column, Expression written) {
        return new Binder(sql, scope, "SET", Aliases.NONE).valueFor(column, written);
    }
}
