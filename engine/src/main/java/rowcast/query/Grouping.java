package rowcast.query;

import java.util.ArrayList;
import java.util.List;
import rowcast.sql.Expression;
import rowcast.sql.Span;

/**
 * What a query with groups needs to work out, collected while its expressions are checked. After
 * grouping, a row no longer has the columns of the table. It has the keys and then the functions,
 * and {@link #find} says where in that row an expression has already been worked out.
 */
final class Grouping {
    private final Binder rows; // Reads a row as it was before it went into a group.
    private final List<Formula> keys = new ArrayList<>();
    private final List<String> names = new ArrayList<>();
    private final List<Aggregate> aggregates = new ArrayList<>();
    private final List<Span> written = new ArrayList<>(); // Of the keys and functions.
    private boolean complete;

    Grouping(Binder rows) {
        this.rows = rows;
    }

    void addKey(Formula key, String name, Span span) {
        if (complete) throw new IllegalStateException("the functions come after the keys");
        keys.add(key);
        names.add(name);
        written.add(span);
    }

    /**
     * The place of this expression in the row of a group, or null if it is not there as a whole.
     */
    Formula find(Expression expression) {
        if (expression instanceof Expression.Call call) return function(call);
        if (hasCall(expression)) return null;
        return key(rows.bind(expression));
    }

    /** The place of a key, or null if this is not one. */
    Formula key(Formula formula) {
        for (int i = 0; i < keys.size(); i++) {
            if (Formula.same(keys.get(i), formula)) return new Formula.Field(i, formula.type());
        }
        return null;
    }

    private Formula function(Expression.Call call) {
        complete = true;
        written.add(call.span());
        Aggregate aggregate = rows.aggregate(call);
        for (int i = 0; i < aggregates.size(); i++) {
            Aggregate other = aggregates.get(i);
            boolean same =
                    other.function() == aggregate.function()
                            && Formula.same(other.argument(), aggregate.argument());
            if (same) return new Formula.Field(keys.size() + i, aggregate.type());
        }
        aggregates.add(aggregate);
        return new Formula.Field(keys.size() + aggregates.size() - 1, aggregate.type());
    }

    static boolean hasCall(Expression expression) {
        if (expression instanceof Expression.Call) return true;
        for (Expression child : expression.children()) if (hasCall(child)) return true;
        return false;
    }

    /** Having is where it stands in the SQL. With nothing else, it is the reason for the group. */
    Step over(Step below, Span having, Plan plan) {
        List<Span> parts = written.isEmpty() ? List.of(having) : written;
        return new Group(below, keys, names, aggregates, parts, plan);
    }
}
