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
 * scan or index scan
 * </pre>
 *
 * <p>There is only one choice, how to read the table, and a simple rule makes it: an index is used
 * if there is one for a column = value. Costs come later.
 */
final class Planner {
    /** A whole query. Asking the top step for rows runs it. */
    record Query(Step top, List<String> names, List<ColumnType> types) {}

    /** The rows a WHERE picks. The source knows the address of the row that top gave last. */
    record Picked(Step top, Source source) {}

    private final String sql;
    private final Table table;
    private final Binder binder;
    private final boolean useIndexes;
    private final Trace trace;

    Planner(String sql, Table table, boolean useIndexes, Trace trace) {
        this.sql = sql;
        this.table = table;
        this.binder = new Binder(sql, table);
        this.useIndexes = useIndexes;
        this.trace = trace;
    }

    Query select(Statement.Select select) {
        var outputs = new ArrayList<Formula>();
        var names = new ArrayList<String>();
        for (SyntaxNode.SelectItem item : select.items()) {
            switch (item) {
                case SyntaxNode.AllColumns all -> {
                    for (int i = 0; i < table.columns().size(); i++) {
                        outputs.add(new Formula.Field(i, table.columns().get(i).type()));
                        names.add(table.columns().get(i).name());
                    }
                }
                case Expression expression -> {
                    Formula output = binder.bind(expression);
                    outputs.add(output);
                    names.add(
                            output instanceof Formula.Field(int column, var type)
                                    ? table.columns().get(column).name()
                                    : SqlWriter.write(expression));
                }
            }
        }
        List<Condition> conditions = conditions(select.where());
        List<Sort.Key> keys = sortKeys(select.order(), outputs, names);

        // Everything is checked. From here on the steps are made, from the bottom up.
        Step top = pick(conditions).top();
        if (!keys.isEmpty()) top = new Sort(top, keys, trace);
        top = new Projection(top, outputs, names, trace);
        if (select.limit() != null) top = new Limit(top, select.limit().rows(), trace);

        var types = new ArrayList<ColumnType>();
        for (Formula output : outputs) types.add(output.type());
        return new Query(top, names, types);
    }

    private List<Sort.Key> sortKeys(
            List<SyntaxNode.SortKey> order, List<Formula> outputs, List<String> names) {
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
            Formula by = binder.bind(key.by());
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

    /** The rows that a WHERE picks. All rows, if it is null. */
    Picked pick(SyntaxNode.Where where) {
        return pick(conditions(where));
    }

    private Picked pick(List<Condition> conditions) {
        var rest = new ArrayList<>(conditions);
        Source source = useIndexes ? indexScan(rest) : null;
        if (source == null) source = new TableScan(table, trace);
        Step top = rest.isEmpty() ? source : new Filter(source, List.copyOf(rest), trace);
        return new Picked(top, source);
    }

    /** a AND (b AND c) AND d gives four conditions, in the order they were written. */
    private List<Condition> conditions(SyntaxNode.Where where) {
        var conditions = new ArrayList<Condition>();
        if (where == null) return conditions;
        binder.condition(where.condition()); // As a whole first, for the errors.
        var waiting = new ArrayDeque<Expression>();
        waiting.push(where.condition());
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
    private Source indexScan(List<Condition> conditions) {
        int chosen = -1;
        Index best = null;
        for (int i = 0; i < conditions.size(); i++) {
            Formula formula = conditions.get(i).formula();
            Index index = searched(formula) == null ? null : indexOn(searched(formula).column());
            if (index != null && (best == null || (index.primaryKey() && !best.primaryKey()))) {
                chosen = i;
                best = index;
            }
            if (formula.canFail()) break;
        }
        if (best == null) return null;
        Value value = searched(conditions.remove(chosen).formula()).value();
        return new IndexScan(table, best, value, trace);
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

    private Index indexOn(int column) {
        for (Index index : table.indexes()) if (index.column() == column) return index;
        return null;
    }

    /** What an UPDATE puts into a column: a formula that gives the column's own type. */
    Formula valueFor(Column column, Expression written) {
        return binder.valueFor(column, written);
    }
}
